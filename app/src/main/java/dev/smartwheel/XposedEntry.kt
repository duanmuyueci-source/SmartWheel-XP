package dev.smartwheel

import android.app.*
import android.content.*
import android.os.*
import android.util.Log
import android.view.*
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.*
import java.util.concurrent.atomic.AtomicBoolean

class XposedEntry : XposedModule() {
    private var eligible = false
    private val started = AtomicBoolean()
    override fun onModuleLoaded(param: ModuleLoadedParam) {
        eligible = !param.isSystemServer && param.processName == ModuleLink.SYSTEM &&
            Build.MODEL == "AAP-AN00" && Build.VERSION.SDK_INT == 37 &&
            Build.VERSION.INCREMENTAL == "11DLDLD110SP5C00E110"
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!eligible || !param.isFirstPackage || param.packageName != ModuleLink.SYSTEM ||
            !started.compareAndSet(false,true)) return
        try {
            if (apiVersion < 102 || param.applicationInfo.className != "com.android.systemui.HwSystemUIApplication") return
            val loader = param.classLoader
            val type = Class.forName(param.applicationInfo.className,false,loader)
            if (!Application::class.java.isAssignableFrom(type)) return
            val method = type.getDeclaredMethod("onCreate")
            if (method.returnType != Void.TYPE) return
            val bound = AtomicBoolean()
            hook(method).intercept { chain ->
                val result = chain.proceed()
                runCatching {
                    val app = chain.thisObject as Application
                    if (bound.compareAndSet(false,true)) {
                        Handler(Looper.getMainLooper()).post {
                            runCatching { SystemUIAdapter(app,this,loader).attach() }
                                .onFailure { Log.w(TAG,"Control unavailable") }
                        }
                    }
                }
                result
            }
            Log.i(TAG,"API 102, SystemUI lifecycle ready")
        } catch (_: Throwable) {
            Log.w(TAG,"Unsupported lifecycle, disabled")
        }
    }
}

private const val TAG = "SmartWheelXP"
private const val TARGET = "com.android.systemui.statusbar.navigationListener.HandleNavigationActionListener\$SysUiInputEventReceiver"

private class SystemUIAdapter(
    private val app: Application, private val module: XposedEntry, private val loader: ClassLoader
) : BroadcastReceiver() {
    private val main = Handler(Looper.getMainLooper())
    private val handles = mutableMapOf<Int,XposedInterface.HookHandle>()
    @Volatile private var sessions = emptyMap<Int,Session>()
    private val targets = listOf(TARGET,
        "com.android.wm.shell.hnmultiwindow.HnMultiWindowController\$HnMultiWindowInputEventReceiver")
    private val wheel = SystemWheel(app)
    private val tasks = app.getSystemService(ActivityManager::class.java)
    private var failed = false

    fun attach() {
        if (app.packageManager.getPackageInfo(ModuleLink.SYSTEM,0).longVersionCode != 1700000001L) return
        app.registerReceiver(this,IntentFilter(ModuleLink.ACTION),ModuleLink.PERMISSION,main,Context.RECEIVER_EXPORTED)
        app.registerReceiver(object: BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { wheel.close() }
        },IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            addAction(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)
            addAction(Intent.ACTION_USER_BACKGROUND)
        },Context.RECEIVER_NOT_EXPORTED)
        runCatching { SystemUiRestartReceiver(app).attach() }
            .onFailure { Log.w(TAG,"SystemUI restart unavailable") }
        Log.i(TAG,"Control ready, input off")
        if (app.getSystemService(UserManager::class.java).isUserUnlocked) {
            app.sendBroadcast(Intent(ModuleLink.ACTION).setClassName(ModuleLink.PACKAGE,"dev.smartwheel.RestoreReceiver"),
                ModuleLink.PERMISSION)
        } else {
            app.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    runCatching {
                        c.unregisterReceiver(this)
                        app.sendBroadcast(Intent(ModuleLink.ACTION).setClassName(ModuleLink.PACKAGE,"dev.smartwheel.RestoreReceiver"),
                            ModuleLink.PERMISSION)
                    }
                }
            },IntentFilter(Intent.ACTION_USER_UNLOCKED),Context.RECEIVER_NOT_EXPORTED)
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ModuleLink.ACTION || !isOrderedBroadcast) return
        try {
            val mode = intent.getIntExtra("mode",0)
            when (mode) {
                ModuleLink.STATUS -> {
                    resultData = wheel.lastOutcome
                    resultCode = mode
                }
                ModuleLink.SHOW -> {
                    check(!failed)
                    wheel.configure(intent,true)
                    resultCode = mode
                }
                ModuleLink.CHECK -> verify(intent.getLongExtra("up",-1))
                ModuleLink.LIVE,ModuleLink.TEST -> {
                    check(!failed)
                    val ids = if (mode == ModuleLink.TEST) targets.indices.toList()
                        else listOf(intent.getIntExtra("channel",-1))
                    check(ids.all { it in targets.indices })
                    sessions = emptyMap()
                    for (index in handles.keys.toList()) if (index !in ids) handles.remove(index)?.unhook()
                    val current = mutableMapOf<Int,Session>()
                    for (index in ids) {
                        val s = Session(mode,intent,app)
                        if (handles[index] == null) {
                            val bound = runCatching { bindInput(index) }.getOrNull() ?: continue
                            handles[index] = bound
                        }
                        current[index] = s
                    }
                    check(current.isNotEmpty())
                    if (mode == ModuleLink.LIVE) wheel.configure(intent) else wheel.reset()
                    sessions = current
                    if (mode == ModuleLink.TEST) main.postDelayed({
                        if (sessions === current) stop()
                    },120000)
                    resultCode = mode
                }
                else -> { stop(); resultCode = ModuleLink.OFF }
            }
        } catch (_: Throwable) {
            fault()
            resultCode = ModuleLink.FAILED
        }
    }

    @Suppress("DEPRECATION")
    private fun verify(up: Long) {
        resultCode = ModuleLink.FAILED
        val probes = sessions.filterValues { it.mode == ModuleLink.TEST }
        if (probes.isEmpty()) { resultData = "校准已超时，请点重新开始"; return }
        val top = tasks.getRunningTasks(1).firstOrNull()?.topActivity
        if (top?.packageName != ModuleLink.PACKAGE || top.className != "dev.smartwheel.TouchTestActivity") {
            resultData = "请在全屏模式重新开始校准"
            return
        }
        val selected = probes.entries.firstOrNull { it.value.matches(up) }
        if (selected == null) {
            resultData = if (probes.values.none { it.observedCorner() }) "系统未收到角落手势，请检查右下角范围并重新开始"
                else "请从蓝色按钮中心向左上快速滑动，再点确认"
            return
        }
        resultData = selected.key.toString()
        resultCode = ModuleLink.PASSED
    }

    private fun bindInput(index: Int): XposedInterface.HookHandle {
        val type = Class.forName(targets[index],false,loader)
        val parent = if (index == 0) "android.view.InputEventReceiver" else "android.view.BatchedInputEventReceiver"
        check(type.superclass?.name == parent)
        val method = type.getDeclaredMethod("onInputEvent",InputEvent::class.java)
        check(method.returnType == Void.TYPE)
        val claim = Claim(app,type,index)
        return module.hook(method).intercept { chain ->
            try {
                val current = sessions[index]
                val event = chain.getArg(0)
                if (current != null && event is MotionEvent) {
                    current.observe(event,wheel.activeCorner) { phase,x,y,time ->
                        // Capture before posting. Another DOWN may arrive on the input thread.
                        val corner = current.corner
                        val receiver = chain.thisObject
                        val perform = Runnable {
                            if (sessions[index] !== current) return@Runnable
                            if (phase != Phase.START && wheel.activeCorner != corner) return@Runnable
                            try {
                                when (phase) {
                                    Phase.START -> {
                                        if (current.dragTime == time) wheel.open(true,corner) {
                                            if (current.dragTime != time) false else {
                                                claim.take(checkNotNull(receiver))
                                                true
                                            }
                                        }
                                    }
                                    Phase.MOVE -> wheel.track(x,y,false)
                                    Phase.UP -> wheel.track(x,y,true)
                                    Phase.CANCEL -> wheel.close()
                                    Phase.TAP_DOWN,Phase.TAP_MOVE,Phase.TAP_UP,Phase.TAP_CANCEL ->
                                        wheel.monitor(phase,x,y,time)
                                }
                            } catch (_: Throwable) { fault() }
                        }
                        if (Looper.myLooper() === main.looper) perform.run() else main.post(perform)
                    }
                }
            } catch (_: Throwable) {
                sessions = emptyMap()
                main.post { fault() }
            }
            chain.proceed()
        }
    }

    private fun stop() {
        wheel.reset()
        sessions = emptyMap()
        for (h in handles.values) runCatching { h.unhook() }.onFailure { failed = true }
        handles.clear()
    }
    private fun fault() {
        failed = true
        stop()
        Log.w(TAG,"Gesture disabled after error")
    }
}

// Only a user-enabled, qualified single-finger diagonal reaches this point.
// Use the owner of this exact display-0 event stream; no extra monitor or input injection.
private class Claim(private val app: Application, private val type: Class<*>,private val index: Int) {
    private val owner by lazy { type.getDeclaredField("this\$0").apply { isAccessible = true } }
    private val monitor by lazy { owner.type.getDeclaredField("mInputMonitor").apply { isAccessible = true } }
    private val input by lazy { owner.type.getDeclaredField("mInputEventReceiver").apply { isAccessible = true } }
    private val pilfer by lazy { monitor.type.getMethod("pilferPointers") }
    private val token by lazy { Class.forName("android.view.InputEventReceiver").getMethod("getToken") }
    private val manager by lazy { app.getSystemService(android.hardware.input.InputManager::class.java) }
    private val byToken by lazy { manager.javaClass.getMethod("pilferPointers",IBinder::class.java) }

    fun take(receiver: Any) {
        if (index == 0) {
            val host = checkNotNull(owner.get(receiver))
            check(input.get(host) === receiver)
            pilfer.invoke(checkNotNull(monitor.get(host)))
        } else {
            byToken.invoke(manager,checkNotNull(token.invoke(receiver)))
        }
    }
}

internal enum class Phase { START, MOVE, UP, CANCEL, TAP_DOWN, TAP_MOVE, TAP_UP, TAP_CANCEL }

@Suppress("DEPRECATION")
internal class Session(val mode: Int, private val options: Intent, app: Application) {
    private fun read(option: Option, key: String) = option.checked(options.getIntExtra(key,option.default))
    private val screen = checkNotNull(app.getSystemService(android.hardware.display.DisplayManager::class.java)
        .getDisplay(Display.DEFAULT_DISPLAY))
    private val metrics = android.util.DisplayMetrics().also { screen.getRealMetrics(it) }
    private val observer = GestureObserver(read(Option.CORNER,"corner"),read(Option.DISTANCE,"distance"),
        read(Option.ANGLE,"angle"), read(Option.OFFSET,"offset"),read(Option.TIP,"tip") == 1)
    @Volatile var dragTime = -1L
        private set
    private var rotation = screen.rotation
    private var lastMetricsRotation = rotation
    private var downs = 0
    private var corners = 0
    private var ups = 0
    private var matchTime = -1L
    private var tapTime = -1L
    var corner = WheelCorner.RIGHT
        private set

    @Synchronized fun observedCorner() = corners >= 3 && ups >= 3

    @Synchronized fun matches(up: Long) = up > 0 && matchTime == up && downs >= 7 &&
        corners >= 3 && ups >= 3 && SystemClock.uptimeMillis() - up in 0..120000L

    // Both receivers are attached to display 0 only on this verified build.
    @Synchronized fun observe(e: MotionEvent,active: WheelCorner?,emit: (Phase,Float,Float,Long)->Unit) {
        val action = e.actionMasked
        if (action != MotionEvent.ACTION_DOWN && !observer.pending && dragTime < 0 && tapTime < 0) return
        if (e.pointerCount != 1 || !e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) ||
            e.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER ||
            action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_UP ||
            (action != MotionEvent.ACTION_DOWN && rotation != screen.rotation)) {
            observer.cancel()
            if (tapTime >= 0) emit(Phase.TAP_CANCEL,0f,0f,tapTime)
            tapTime = -1L
            if (dragTime >= 0) emit(Phase.CANCEL,0f,0f,dragTime)
            dragTime = -1L
            return
        }
        if (action == MotionEvent.ACTION_DOWN) {
            if (dragTime >= 0) emit(Phase.CANCEL,0f,0f,dragTime)
            dragTime = -1L
            observer.cancel()
            tapTime = -1L
            if (mode == ModuleLink.TEST) downs++
            rotation = screen.rotation
            if (rotation != lastMetricsRotation) {
                screen.getRealMetrics(metrics)
                lastMetricsRotation = rotation
            }
            // Calibration uses the original right-hand pad for both sides.
            corner = active ?: if (mode == ModuleLink.TEST) WheelCorner.RIGHT
                else WheelCorner.nearest(metrics.widthPixels,e.rawX)
        }
        val x = corner.inward(metrics.widthPixels,e.rawX) / metrics.density
        val y = (metrics.heightPixels - e.rawY) / metrics.density
        if (action == MotionEvent.ACTION_DOWN && active != null) {
            if (mode == ModuleLink.LIVE && x in 0f..238f && y in 0f..238f) {
                tapTime = e.downTime
                emit(Phase.TAP_DOWN,x,y,tapTime)
            }
            return
        }
        if (tapTime >= 0) {
            if (active != corner || e.downTime != tapTime) {
                emit(Phase.TAP_CANCEL,0f,0f,tapTime)
                tapTime = -1L
            } else if (action == MotionEvent.ACTION_MOVE) emit(Phase.TAP_MOVE,x,y,tapTime)
            else if (action == MotionEvent.ACTION_UP) {
                emit(Phase.TAP_UP,x,y,tapTime)
                tapTime = -1L
            }
            return
        }
        if (dragTime >= 0) {
            if (action == MotionEvent.ACTION_MOVE) emit(Phase.MOVE,x,y,dragTime)
            if (action == MotionEvent.ACTION_UP) {
                val time = dragTime
                dragTime = -1L
                emit(Phase.UP,x,y,time)
            }
            return
        }
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                if (observer.begin(x,y,e.eventTime) && mode == ModuleLink.TEST) corners++
            }
            MotionEvent.ACTION_MOVE -> {
                // Honor can batch the first edge movements. Inspect the initial direction
                // before a later sample reaches the outer rim or turns into a drag.
                var start = false
                if (mode == ModuleLink.LIVE && e.historySize > 0) {
                    val dx = e.rawX-e.x
                    val dy = e.rawY-e.y
                    for (i in 0 until e.historySize) {
                        if (!observer.pending) break
                        observer.move(corner.inward(metrics.widthPixels,dx+e.getHistoricalX(i))/metrics.density,
                            (metrics.heightPixels-dy-e.getHistoricalY(i))/metrics.density,
                            e.getHistoricalEventTime(i))
                        if (observer.takeDrag()) { start = true; break }
                    }
                }
                if (!start) observer.move(x,y,e.eventTime)
                if (mode == ModuleLink.LIVE && (start || observer.takeDrag())) {
                    dragTime = e.downTime
                    emit(Phase.START,x,y,dragTime)
                    emit(Phase.MOVE,x,y,dragTime)
                }
            }
            MotionEvent.ACTION_UP -> {
                val accepted = observer.finish(x,y,e.eventTime)
                if (mode == ModuleLink.TEST) {
                    ups++
                    if (accepted) matchTime = e.eventTime
                }
            }
        }
    }
}