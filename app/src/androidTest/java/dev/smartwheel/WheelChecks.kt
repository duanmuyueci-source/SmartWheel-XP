package dev.smartwheel

import android.app.*
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.*
import android.view.*

/** Runs only in the local AVD. MotionEvent instances are passed to Session directly. */
class WheelChecks : Instrumentation() {
    private var windowCheck = false
    override fun onCreate(arguments: Bundle?) {
        windowCheck = arguments?.getString("window") == "yes" && Build.MODEL.startsWith("sdk_gphone")
        super.onCreate(arguments)
        start()
    }

    private fun checkRetained(activity: Activity,report: Bundle,corner: WheelCorner) {
        val b = activity.windowManager.maximumWindowMetrics.bounds
        val d = activity.resources.displayMetrics.density
        val arc = ArcLayout.forScreen(b.width()/d,b.height()/d,1,146,4,0)
        val item = App("test/.Test","Test",ColorDrawable(Color.CYAN))
        val panel = WheelPanel(activity,WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,false)
        val x = arc.x(0f)
        val y = arc.y(0f)
        val results = java.util.concurrent.atomic.AtomicInteger()
        val error = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        fun retain() {
            runOnMainSync {
                panel.show(listOf(item),Snapshot(Intent()),true,panel::hide,corner) {
                    panel.hide()
                    if (it != item) error.set(IllegalStateException("unexpected choice"))
                    results.incrementAndGet()
                }
            }
            waitForIdleSync()
            SystemClock.sleep(220)
            runOnMainSync { panel.track(40f,45f,true); check(panel.visible) }
            waitForIdleSync()
        }
        fun sendTap() {
            val now = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                val ev = MotionEvent.obtain(now,SystemClock.uptimeMillis(),action,
                    if (corner == WheelCorner.LEFT) x*d else b.width()-x*d,b.height()-y*d,0)
                ev.source = InputDevice.SOURCE_TOUCHSCREEN
                try { sendPointerSync(ev) } finally { ev.recycle() }
                SystemClock.sleep(40)
            }
            waitForIdleSync()
        }
        retain()
        sendTap()
        check(results.get()==1) { "kept window missed a real tap" }
        retain()
        runOnMainSync {
            panel.monitor(Phase.TAP_DOWN,x,y,301)
            panel.monitor(Phase.TAP_UP,x,y,301)
        }
        SystemClock.sleep(175)
        waitForIdleSync()
        check(results.get()==2) { "missing tap recovery" }
        retain()
        val key = SystemClock.uptimeMillis()
        runOnMainSync { panel.monitor(Phase.TAP_DOWN,x,y,key) }
        sendTap()
        runOnMainSync { panel.monitor(Phase.TAP_UP,x,y,key) }
        SystemClock.sleep(150)
        check(results.get()==3) { "duplicate tap" }
        error.get()?.let { throw it }
        report.putString("retained_$corner","real tap, missing delivery, duplicate suppression")
        if (windowCheck && corner == WheelCorner.LEFT) {
            val target = android.content.ComponentName("com.google.android.calendar","com.android.calendar.AllInOneActivity")
            runOnMainSync {
                panel.show(listOf(item),Snapshot(Intent()),true,panel::hide,corner) {
                    panel.hide()
                    try {
                        val opts = ActivityOptions.makeBasic().setLaunchBounds(
                            android.graphics.Rect(b.width()/5,b.height()/5,b.width()*4/5,b.height()*4/5))
                        val bundle = opts.toBundle()
                        bundle.putInt("android.activity.windowingMode",FreeformLaunch.MODE)
                        val entry = LauncherWindow.resolve(activity.application,target)
                        check(entry == target)
                        val old = android.content.ComponentName(target.packageName,"old.LauncherAlias")
                        check(LauncherWindow.resolve(activity.application,old) == entry)
                        report.putString("alias","resolved obsolete entry within Calendar")
                        LauncherWindow.start(activity.application,entry,bundle)
                        results.incrementAndGet()
                    } catch (e: Throwable) { error.set(e) }
                }
            }
            SystemClock.sleep(300)
            runOnMainSync { panel.track(45f,45f,true) }
            waitForIdleSync()
            sendTap()
            error.get()?.let { throw it }
            check(results.get()==4)
            SystemClock.sleep(1200)
            val windows = ParcelFileDescriptor.AutoCloseInputStream(
                uiAutomation.executeShellCommand("dumpsys activity activities")
            ).bufferedReader().use { it.readLines().filter { line -> line.contains("Task{") && line.contains("visible=true") } }
            check(windows.any { it.contains("calendar") && it.contains("mode=freeform") }) { "No visible freeform Calendar" }
            check(windows.any { it.contains("dev.smartwheel.xp") && it.contains("mode=fullscreen") }) { "Host no longer visible" }
            report.putString("window","verified Calendar visible in freeform with host still visible fullscreen")
        }
    }

    override fun onStart() {
        val report = Bundle()
        val result = runCatching {
            val a = startActivitySync(Intent(targetContext,SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            waitForIdleSync()
            checkRestartUnavailable(a,report)
            for (corner in listOf(WheelCorner.RIGHT, WheelCorner.LEFT)) {
                checkStroke(a,report,corner)
                checkRendering(a,report,corner)
                checkRetained(a,report,corner)
            }
            runOnMainSync { a.finish() }
        }
        result.exceptionOrNull()?.let { report.putString("error",it.stackTraceToString().take(1400)) }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,report)
    }

    // This AVD has no module installed in SystemUI. A confirmed request must stop at the probe.
    private fun checkRestartUnavailable(a: Activity, report: Bundle) {
        if (!Build.MODEL.startsWith("sdk_gphone")) return
        fun find(v: View, prefix: String): android.widget.TextView? {
            if (v is android.widget.TextView && v.text.startsWith(prefix)) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) {
                find(v.getChildAt(i),prefix)?.let { return it }
            }
            return null
        }
        fun press(confirm: Boolean) {
            val deadline = SystemClock.uptimeMillis()+4000
            while (!a.hasWindowFocus() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(80)
            runOnMainSync {
                check(a.hasWindowFocus())
                checkNotNull(find(a.window.decorView,"重启系统界面")).performClick()
            }
            waitForIdleSync()
            SystemClock.sleep(300)
            runOnMainSync {
                val dialog = android.view.inspector.WindowInspector.getGlobalWindowViews()
                    .first { find(it,"只重启系统界面？") != null }
                val button = if (confirm) android.R.id.button1 else android.R.id.button2
                checkNotNull(dialog.findViewById<View>(button)).performClick()
            }
            waitForIdleSync()
            SystemClock.sleep(450)
        }
        press(false)
        runOnMainSync { checkNotNull(find(a.window.decorView,"只重启系统界面，")) }
        press(true)
        SystemClock.sleep(600)
        waitForIdleSync()
        var stopped = false
        runOnMainSync { stopped = find(a.window.decorView,"未连接重启功能") != null }
        check(stopped) { "Expected safe refusal without module" }
        report.putString("restart","cancel and unconnected guard verified")
    }

    // The test icon is deliberately asymmetric. Check rendered pixels at every
    // expected slot, so reflecting the artwork as well as its position fails.
    private fun checkRendering(a: Activity, report: Bundle, corner: WheelCorner) {
        val bounds = a.windowManager.maximumWindowMetrics.bounds
        val d = a.resources.displayMetrics.density
        val arc = ArcLayout.forScreen(bounds.width()/d,bounds.height()/d,5,
            if (bounds.width() > bounds.height()) 181 else 214,4,0)
        val bitmap = android.graphics.Bitmap.createBitmap(40,40,android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.RED)
        android.graphics.Canvas(bitmap).drawRect(20f,0f,40f,40f,android.graphics.Paint().apply { color = Color.GREEN })
        val apps = List(8) { App("demo$it/.Test","Test $it",android.graphics.drawable.BitmapDrawable(a.resources,bitmap)) }
        val panel = WheelPanel(a,WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,false)
        try {
            runOnMainSync { panel.show(apps,Snapshot(Intent()),false,panel::hide,corner) {} }
            waitForIdleSync()
            SystemClock.sleep(360)
            val shot = checkNotNull(uiAutomation.takeScreenshot())
            try {
                for (i in 0 until arc.slots) {
                    val dx = arc.x(i.toFloat())*d
                    val x = if (corner == WheelCorner.LEFT) dx.toInt() else shot.width-dx.toInt()
                    val y = shot.height-(arc.y(i.toFloat())*d).toInt()
                    val offset = (9*d).toInt()
                    val l = shot.getPixel(x-offset,y)
                    val r = shot.getPixel(x+offset,y)
                    check(Color.red(l)>210 && Color.green(l)<60 && Color.green(r)>210 && Color.red(r)<60) {
                        "$corner slot $i at $x,$y colors ${l.toUInt().toString(16)}/${r.toUInt().toString(16)}"
                    }
                }
                report.putString("pixels_$corner","${arc.slots} correctly positioned, upright icons")
            } finally { shot.recycle() }
        } finally { runOnMainSync { panel.hide() } }
    }

    private fun checkStroke(a: Activity,report: Bundle,corner: WheelCorner) {
        var problem: Throwable? = null
        runOnMainSync {
            val panel = WheelPanel(a,WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,false)
            try {
                val bounds = a.windowManager.maximumWindowMetrics.bounds
                val d = a.resources.displayMetrics.density
                val config = Snapshot(Intent())
                val session = Session(ModuleLink.LIVE,Intent(),a.application)
                val arc = ArcLayout.forScreen(bounds.width()/d,bounds.height()/d,1,146,4,0)
                val target = App("sample/.Sample","Sample",ColorDrawable(Color.CYAN))
                var selected = 0
                var closed = 0
                var starts = 0
                var tick = 0L
                var down = 0L
                fun event(code: Int, x: Float, y: Float, opposite: Boolean = false, batch: Boolean = false) {
                    tick += 24
                    if (code == MotionEvent.ACTION_DOWN) down = tick
                    val point = MotionEvent.PointerCoords().apply {
                        this.x = if ((corner == WheelCorner.LEFT) != opposite) x*d else bounds.width()-x*d
                        this.y = bounds.height()-y*d
                        pressure = 1f
                    }
                    val prop = MotionEvent.PointerProperties().apply { id=0; toolType=MotionEvent.TOOL_TYPE_FINGER }
                    val ev = MotionEvent.obtain(down,tick,code,1,arrayOf(prop),arrayOf(point),
                        0,0,1f,1f,0,0,InputDevice.SOURCE_TOUCHSCREEN,0)
                    try {
                        if (batch) {
                            tick += 16
                            ev.addBatch(tick, point.x, bounds.height()-70*d, 1f, 1f, 0)
                        }
                        session.observe(ev,panel.activeCorner) { phase,px,py,_ ->
                            when (phase) {
                                Phase.START -> {
                                    check(session.corner == corner && !panel.visible)
                                    starts++
                                    panel.show(listOf(target),config,true,{
                                        closed++
                                        panel.hide()
                                    },session.corner) {
                                        check(it == target)
                                        selected++
                                        panel.hide()
                                    }
                                }
                                Phase.MOVE -> panel.track(px,py,false)
                                Phase.UP -> panel.track(px,py,true)
                                Phase.CANCEL -> panel.hide()
                                else -> panel.monitor(phase,px,py,ev.downTime)
                            }
                        }
                    } finally { ev.recycle() }
                }
                fun begin() {
                    event(MotionEvent.ACTION_DOWN,14f,15f)
                    event(MotionEvent.ACTION_MOVE,20f,21f)
                    check(!panel.visible)
                    event(MotionEvent.ACTION_MOVE,41f,42f)
                    check(panel.visible)
                }
                begin()
                event(MotionEvent.ACTION_MOVE,arc.x(0f),arc.y(0f))
                check(selected==0)
                event(MotionEvent.ACTION_UP,arc.x(0f),arc.y(0f))
                check(selected==1 && !panel.visible)
                begin()
                event(MotionEvent.ACTION_MOVE,arc.x(0f),arc.y(0f))
                event(MotionEvent.ACTION_UP,133f,133f)
                check(closed==1 && !panel.visible && selected==1)
                begin()
                event(MotionEvent.ACTION_UP,41f,42f)
                check(panel.activeCorner == corner && selected==1)
                val other = if (corner == WheelCorner.LEFT) WheelCorner.RIGHT else WheelCorner.LEFT
                event(MotionEvent.ACTION_DOWN,8f,8f,opposite=true)
                event(MotionEvent.ACTION_MOVE,50f,50f,opposite=true)
                event(MotionEvent.ACTION_UP,arc.x(0f),arc.y(0f),opposite=true)
                panel.show(listOf(target),config,true,panel::hide,other) { error("Second window") }
                check(panel.activeCorner == corner && selected==1 && starts==3)
                panel.hide()
                begin()
                event(MotionEvent.ACTION_CANCEL,80f,80f)
                check(!panel.visible && selected==1)
                for (p in listOf(14f to 14f,15f to 140f,136f to 14f)) {
                    event(MotionEvent.ACTION_DOWN,14f,14f)
                    event(MotionEvent.ACTION_MOVE,p.first,p.second)
                    event(MotionEvent.ACTION_UP,p.first,p.second)
                }
                check(starts==4 && !panel.visible)
                for (pixels in listOf(0,1,3,25,62)) {
                    val edge = pixels/d
                    event(MotionEvent.ACTION_DOWN,edge,edge)
                    event(MotionEvent.ACTION_MOVE,edge+3,edge+4)
                    check(!panel.visible)
                    event(MotionEvent.ACTION_MOVE,edge+7,edge+7)
                    check(panel.visible)
                    event(MotionEvent.ACTION_UP,edge+7,edge+7)
                    check(panel.visible)
                    panel.hide()
                }
                check(starts==9 && selected==1)
                event(MotionEvent.ACTION_DOWN,1f,1f)
                event(MotionEvent.ACTION_MOVE,9f,9f,batch=true)
                check(panel.activeCorner == corner && starts == 10)
                event(MotionEvent.ACTION_UP,arc.x(0f),arc.y(0f))
                check(selected == 2 && !panel.visible)
                report.putString("passed_$corner","${bounds.width()}x${bounds.height()} tip 0/1/3/25/62 px, drag, select, outside, keep, cancel, tap, axes, exclusive, batch")
            } catch (e:Throwable) { problem=e }
            finally { panel.hide() }
        }
        problem?.let { throw it }
    }
}