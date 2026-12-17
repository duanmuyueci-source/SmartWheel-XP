package dev.smartwheel

import android.app.*
import android.content.*
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.*
import android.hardware.display.DisplayManager
import android.os.*
import android.view.*
import android.view.WindowManager.LayoutParams as LP
import android.widget.Toast
import dev.smartwheel.Option.*
import java.util.concurrent.Executors
import kotlin.math.*

internal class Snapshot(source: Intent) : WheelOptions {
    private val values = Option.entries.associateWith { it.checked(source.getIntExtra(it.name,it.default)) }
    override fun get(key: Option) = values.getValue(key)
}

/** Only attached while visible. The first stroke is read from the original receiver. */
internal class WheelPanel(private val context: Context, private val type: Int, private val system: Boolean) {
    private val windows = context.getSystemService(WindowManager::class.java)
    private var view: WheelView? = null
    fun monitor(phase: Phase,x: Float,y: Float,time: Long) { view?.monitorTap(phase,x,y,time) }
    val activeCorner get() = view?.corner
    val visible get() = activeCorner != null

    @android.annotation.SuppressLint("RtlHardcoded")
    fun show(apps: List<App>, config: WheelOptions, dragging: Boolean, close: () -> Unit,
             corner: WheelCorner = WheelCorner.RIGHT, choose: (App?) -> Unit) {
        if (visible) return
        val b = windows.maximumWindowMetrics.bounds
        val density = context.resources.displayMetrics.density
        val radius = config[if (b.width() > b.height()) LANDSCAPE_RADIUS else PORTRAIT_RADIUS]
        val arc = ArcLayout.forScreen(b.width()/density,b.height()/density,min(apps.size,config[VISIBLE]),
            radius,config[SCALE],0)
        require(arc.outer >= 111 && (apps.isEmpty() || arc.slots > 0))
        val side = ceil(arc.side*density).toInt()
        val flags = LP.FLAG_NOT_FOCUSABLE or LP.FLAG_NOT_TOUCH_MODAL or LP.FLAG_WATCH_OUTSIDE_TOUCH or
            LP.FLAG_LAYOUT_IN_SCREEN or LP.FLAG_HARDWARE_ACCELERATED
        val lp = LP(side,side,type,flags,PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.BOTTOM or (if (corner == WheelCorner.LEFT) Gravity.LEFT else Gravity.RIGHT)
            setFitInsetsTypes(0)
            layoutInDisplayCutoutMode = LP.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            title = "SmartWheel"
            if (context is Activity) token = context.window.decorView.windowToken
            // The ongoing stroke already belongs to the gesture receiver. Keep the panel
            // touchable from its first frame so subsequent taps have a live input channel.
        }
        val wheel = WheelView(context,corner,apps,arc,config,close,choose)
        windows.addView(wheel,lp)
        view = wheel
        wheel.dragging = dragging
        if (system) {
            // Clip input to the visible quadrant, leaving its transparent corners untouched.
            val region = Region()
            region.setPath(Path().apply { addCircle(corner.origin(side),side.toFloat(),arc.outer*density,Path.Direction.CW) },
                Region(0,0,side,side))
            val root = checkNotNull(wheel.parent)
            root.javaClass.getMethod("setTouchableRegion",Region::class.java).invoke(root,region)
        }
    }

    fun track(x: Float, y: Float, up: Boolean) {
        val wheel = view ?: return
        if (up) wheel.dragging = false
        wheel.trackDrag(x,y,up)
    }

    fun hide() {
        val old = view ?: return
        view = null
        runCatching { windows.removeViewImmediate(old) }
    }
}

/** Launch only the selected, exported launcher activity in the current profile. */
internal object LauncherWindow {
    fun resolve(context: Context, saved: ComponentName): ComponentName {
        val launcher = context.getSystemService(android.content.pm.LauncherApps::class.java)
        val user = android.os.Process.myUserHandle()
        val pkg = saved.packageName
        val entries = launcher.getActivityList(pkg,user)
            .filter { it.user == user && it.componentName.packageName == pkg }
            .map { it.componentName }.distinct()
        val preferred = if (saved !in entries && entries.size > 1)
            context.packageManager.getLaunchIntentForPackage(pkg)?.component else null
        return preferredEntry(saved,entries,preferred)
            ?: throw ActivityNotFoundException("No active launcher entry")
    }

    fun start(context: Context, target: ComponentName, bundle: Bundle) {
        if (bundle.getInt("android.activity.windowingMode") != FreeformLaunch.MODE)
            throw FreeformLaunch.ModeMismatch()
        val launcher = context.getSystemService(android.content.pm.LauncherApps::class.java)
        val user = android.os.Process.myUserHandle()
        launcher.startMainActivity(target,user,null,bundle)
    }
}

private class MagicWindow {
    private val task = Class.forName("com.hihonor.android.app.HwActivityTaskManager")
    private val allowed = task.getMethod("isSupportsHwFreeForm",ActivityInfo::class.java)
    private val disabled = task.getMethod("getMultiWindowDisabled")
    private val setter = ActivityOptions::class.java.getMethod("setLaunchWindowingMode",Integer.TYPE)
    private val getter = ActivityOptions::class.java.getMethod("getLaunchWindowingMode")
    private val bounds = runCatching {
        Class.forName("android.app.HnFreeformManager")
            .getMethod("getDefaultFreeformTaskBounds",Rect::class.java)
    }.getOrNull()
    private val mode = TaskInfo::class.java.getMethod("getWindowingMode")
    private val display = TaskInfo::class.java.getField("displayId")
    private val user = TaskInfo::class.java.getField("userId")
    private val profile = UserHandle::class.java.getMethod("getIdentifier")
        .invoke(android.os.Process.myUserHandle()) as Int

    init {
        check(Class.forName("android.app.WindowConfiguration").getMethod("isHnFreeFormWindowingMode",
            Integer.TYPE).invoke(null,FreeformLaunch.MODE) == true)
    }
    fun enabled() = disabled.invoke(null) == false
    fun supports(info: ActivityInfo) = allowed.invoke(null,info) == true

    @Suppress("DEPRECATION")
    fun matching(tasks: ActivityManager, pkg: String): List<TargetTask> =
        tasks.getRunningTasks(32).mapNotNull { t ->
            if (t.taskId < 0 || !t.isRunning || t.topActivity?.packageName != pkg ||
                (t.baseActivity?.packageName ?: t.baseIntent?.component?.packageName) != pkg ||
                user.getInt(t) != profile || display.getInt(t) != Display.DEFAULT_DISPLAY) null
            else TargetTask(t.taskId,mode.invoke(t) as Int,t.isVisible)
        }

    // Both launches and resumes use the exported launcher entry. Android decides
    // how to reuse the target's tasks. Never submit a privileged task-ID request.
    fun launch(app: Application, entry: ComponentName, beforeStart: () -> Unit) {
        val options = ActivityOptions.makeBasic()
        val area = Rect()
        // Size is just a hint. If it is unavailable let the system position the window.
        if (runCatching { bounds?.invoke(null,area) }.getOrNull() == true && !area.isEmpty)
            options.launchBounds = area
        FreeformLaunch.submit(
            setMode = { setter.invoke(options,it) },
            readMode = { getter.invoke(options) as Int },
            send = {
                val bundle = options.toBundle()
                beforeStart()
                LauncherWindow.start(app,entry,bundle)
            }
        )
    }
}

@Suppress("DEPRECATION")
internal class SystemWheel(private val app: Application) {
    private val main = Handler(Looper.getMainLooper())
    private val pm = app.packageManager
    private val tasks = app.getSystemService(ActivityManager::class.java)
    private val keyguard = app.getSystemService(KeyguardManager::class.java)
    private val power = app.getSystemService(PowerManager::class.java)
    private val magic by lazy { runCatching { MagicWindow() }.getOrNull() }
    private val worker = Executors.newSingleThreadExecutor()
    private val display = checkNotNull(app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY))
    private val panel by lazy {
        val type = LP::class.java.getField("TYPE_NAVIGATION_BAR_PANEL").getInt(null)
        WheelPanel(app.createWindowContext(display,type,null),type,true)
    }
    private data class Entry(val app: App,val launch: PendingIntent)
    var lastOutcome: String? = null
        private set
    private var attempt = 0L
    private var source: Intent? = null
    private var entries = emptyList<Entry>()
    private var options: Snapshot? = null
    private var ready = false
    private var previous: ComponentName? = null
    private var rotation = 0
    private var tracking = false
    // Only the main looper opens/closes the single panel. Receivers read one atomic snapshot.
    @Volatile var activeCorner: WheelCorner? = null
        private set
    private val visible get() = activeCorner != null
    private val timeout = Runnable { if (tracking) close() }
    private val checkTask = object : Runnable {
        override fun run() {
            if (!visible) return
            if (!runCatching { previous == foreground() }.getOrDefault(false)) close()
            else main.postDelayed(this,600)
        }
    }

    fun reset() {
        attempt++
        close()
        source = null
        options = null
        entries = emptyList()
        ready = false
    }

    fun close() {
        main.removeCallbacks(checkTask)
        main.removeCallbacks(timeout)
        if (visible) runCatching { panel.hide() }
        activeCorner = null
        previous = null
        tracking = false
    }

    fun configure(message: Intent, manual: Boolean = false) {
        val ids = message.getStringArrayExtra("apps").orEmpty().distinct().take(20)
        val reuse = ready && ids == entries.map { it.app.id }
        close()
        source = message
        options = Snapshot(message)
        // Prepare the window context at configuration time, without attaching a view.
        if (!manual) panel
        if (reuse) {
            if (manual) showManual()
            return
        }
        ready = false
        worker.execute {
            val loaded = ids.mapIndexedNotNull { index,id ->
                runCatching {
                    val name = ComponentName.unflattenFromString(id) ?: return@runCatching null
                    val info = valid(name)
                    val target = message.getParcelableExtra("launch$index",PendingIntent::class.java)
                        ?: return@runCatching null
                    check(target.creatorPackage == ModuleLink.PACKAGE && target.isActivity && target.isImmutable)
                    val icon = info.loadIcon(pm)
                    val size = app.dp(54).coerceIn(64,256)
                    val bitmap = Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888)
                    icon.setBounds(0,0,size,size)
                    icon.draw(Canvas(bitmap))
                    Entry(App(id,info.loadLabel(pm).toString(),
                        android.graphics.drawable.BitmapDrawable(app.resources,bitmap)),target)
                }.getOrNull()
            }
            main.post {
                if (source === message) {
                    entries = loaded
                    ready = true
                    if (manual) showManual()
                }
            }
        }
    }

    private fun valid(name: ComponentName): ActivityInfo {
        val info = pm.getActivityInfo(name,0)
        check(info.enabled && info.exported && info.applicationInfo.enabled && info.permission.isNullOrEmpty())
        check(name.packageName !in setOf("android",ModuleLink.SYSTEM,ModuleLink.PACKAGE))
        return info
    }

    private fun foreground(): ComponentName? {
        if (keyguard.isKeyguardLocked || !power.isInteractive) return null
        val top = tasks.getRunningTasks(1).firstOrNull()?.topActivity ?: return null
        val pkg = top.packageName
        if (pkg in source?.getStringArrayExtra("exclude").orEmpty() ||
            pkg == ModuleLink.SYSTEM || pkg == "android" || pkg.endsWith(".permissioncontroller") ||
            (pkg == ModuleLink.PACKAGE && top.className !in
                listOf("dev.smartwheel.SettingsActivity","dev.smartwheel.TuningActivity"))) return null
        return top
    }

    private fun showManual() {
        runCatching { if (foreground()?.packageName == ModuleLink.PACKAGE) open(false) }
            .onFailure { close(); note("暂时无法显示轮盘") }
    }

    fun open(dragging: Boolean, corner: WheelCorner = WheelCorner.RIGHT, accept: () -> Boolean = { true }): Boolean {
        if (!ready || visible) return false
        previous = foreground() ?: return false
        val surface = panel
        if (!accept()) { previous = null; return false }
        rotation = display.rotation
        tracking = dragging
        activeCorner = corner
        try {
            surface.show(entries.map { it.app },checkNotNull(options),dragging,::close,corner,::select)
            if (dragging) main.postDelayed(timeout,15000)
            main.postDelayed(checkTask,600)
            return true
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    fun monitor(phase: Phase,x: Float,y: Float,time: Long) {
        if (visible && !tracking && rotation == display.rotation) panel.monitor(phase,x,y,time)
    }

    fun track(x: Float,y: Float,up: Boolean) {
        if (!tracking) return
        if (rotation != display.rotation || (up && (keyguard.isKeyguardLocked || !power.isInteractive))) {
            close()
            return
        }
        if (up) {
            tracking = false
            main.removeCallbacks(timeout)
        }
        panel.track(x,y,up)
    }

    private fun note(message: String) {
        runCatching { Toast.makeText(app,message,Toast.LENGTH_SHORT).show() }
    }

    private fun failed(reason: String) {
        lastOutcome = reason
        note(reason)
    }

    private fun verifyWindow(window: MagicWindow,pkg: String,path: String,id: Long) {
        val until = SystemClock.uptimeMillis()+2800L
        val poll = object : Runnable {
            override fun run() {
                if (id != attempt) return
                if (!power.isInteractive || keyguard.isKeyguardLocked) {
                    lastOutcome = "屏幕已锁定，停止核对小窗"
                    return
                }
                worker.execute {
                    val result = runCatching { window.matching(tasks,pkg) }
                    main.post {
                        if (id != attempt) return@post
                        val state = result.getOrNull()
                        if (state == null) { failed("无法核对小窗状态"); return@post }
                        when (windowState(state,SystemClock.uptimeMillis() >= until)) {
                            WindowState.VISIBLE -> lastOutcome = "已确认小窗可见 · $path"
                            WindowState.WAITING -> main.postDelayed(this,310)
                            WindowState.FULLSCREEN -> failed("系统将目标应用显示为全屏")
                            WindowState.OTHER -> failed("目标应用已显示，但未进入小窗")
                            WindowState.HIDDEN -> failed("小窗未显示 · 目标仍在后台")
                            WindowState.MISSING -> failed("小窗未显示 · 系统未返回目标任务")
                        }
                    }
                }
            }
        }
        main.postDelayed(poll,220)
    }

    private fun select(item: App?) {
        val old = previous ?: return
        close()
        val id = ++attempt
        var step = "核对前台应用"
        var failure = "启动入口不可用，请重新选择应用"
        runCatching {
            if (foreground()?.packageName != old.packageName) return failed("前台已切换，已取消启动")
            val options = ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
            if (item == null) {
                val pick = source?.getParcelableExtra("pick",PendingIntent::class.java) ?: return
                if (pick.creatorPackage == ModuleLink.PACKAGE && pick.isActivity && pick.isImmutable)
                    pick.send(app,0,null,null,null,null,options.toBundle())
                return
            }
            val action = entries.firstOrNull { it.app.id == item.id } ?: return failed("应用入口已更新，请重新选择")
            val component = checkNotNull(ComponentName.unflattenFromString(item.id))
            step = "识别桌面"
            val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            val desktop = pm.resolveActivity(home,PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
            val full = old.packageName == desktop && desktop != "android"
            if (old.packageName == item.pkg) return failed("目标应用已在前台")
            val window = if (full) null else magic ?: return failed("当前系统的小窗接口不可用")
            step = "查询桌面入口"
            val entry = if (full) component else LauncherWindow.resolve(app,component)
            val target = valid(entry)
            failure = "无法读取荣耀多窗状态"
            step = "读取多窗开关"
            if (window != null && !window.enabled()) return failed("系统多窗功能已关闭")
            step = "检查应用小窗支持"
            when (launchMode(false,full,window?.supports(target) == true)) {
                OpenMode.CLOSE -> return
                OpenMode.UNSUPPORTED -> failed("该应用暂不支持荣耀小窗")
                OpenMode.FREEFORM -> {
                    step = "查询目标窗口"
                    failure = "未能读取目标任务"
                    val adapter = checkNotNull(window)
                    val matches = adapter.matching(tasks,item.pkg)
                    if (matches.any { it.visible && it.mode == FreeformLaunch.MODE })
                        return failed("目标小窗已在屏幕上")
                    if (matches.any { it.visible && it.mode == 6 }) return failed("请先退出目标应用的分屏模式")
                    val path = if (matches.isEmpty()) "桌面入口" else "桌面入口 · 后台已有任务"
                    step = "设置荣耀小窗参数"
                    failure = "无法设置小窗参数"
                    adapter.launch(app,entry) {
                        step = "打开应用桌面入口"
                        failure = "无法从桌面入口打开小窗"
                    }
                    lastOutcome = "正在核对小窗 · $path"
                    verifyWindow(adapter,item.pkg,path,id)
                }
                OpenMode.FULLSCREEN -> {
                    step = "桌面全屏启动"
                    failure = "桌面启动失败"
                    action.launch.send(app,0,null,null,null,null,options.toBundle())
                }
            }
        }.onFailure { error ->
            val cause = (error as? java.lang.reflect.InvocationTargetException)?.targetException ?: error
            failed(when (cause) {
                is PendingIntent.CanceledException -> "应用入口已失效，请重新添加"
                is SecurityException -> "系统拒绝 · $step"
                is ActivityNotFoundException -> "找不到可用桌面入口，请重新添加应用"
                is FreeformLaunch.ModeMismatch -> "系统未接受小窗模式，已取消打开"
                else -> failure
            })
        }
    }
}