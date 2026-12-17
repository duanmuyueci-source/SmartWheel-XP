package dev.smartwheel

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.widget.*
import dev.smartwheel.Option.*

class SettingsActivity : Screen() {
    private val connection by lazy { label("正在核对连接…",15,sky,true) }
    private val power by lazy { button("全局斜滑") { toggle() } }
    private val outcome by lazy { label("",14,sky,true).apply { visibility = android.view.View.GONE } }
    private val restart by lazy { button("重启系统界面") { confirmRestart() } }
    private val restartInfo by lazy { label("只重启系统界面，状态栏和导航栏会短暂消失。",13,muted) }
    private var restartAttempt = 0
    private var resumed = false
    private val count by lazy { label("",14,sky) }
    private val caption by lazy { label("",14,muted) }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        scroll()
        body.put(row().apply {
            put(ImageView(context).apply { setImageResource(R.drawable.ic_wheel) },52,52)
            put(column().apply {
                put(label("智能轮盘 XP",23,ink,true))
                put(label("SMART APP WHEEL",11,sky,true).apply { letterSpacing = 0.16f })
            },0,-2,12,1f)
            put(label("API 102",12,mint,true).apply {
                background = shape(0xff16393d.toInt(),18)
                pad(12,6)
            },-2)
        },gap=10)
        body.put(card().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xff1b4366.toInt(),0xff202a51.toInt())).also { it.cornerRadius = dp(22).toFloat() }
            put(label("左右下角斜滑",21,ink,true))
            put(caption,gap=6)
            put(connection,gap=10)
            put(label("启用后，识别出斜滑才会取消前台的本次触摸。按下即触发的操作无法撤销。",13,ink),gap=8)
            put(power,gap=10)
            put(row().apply {
                put(button("打开轮盘",blue) { openWheel() },0,-2,0,1f)
                put(button("手势校准") { go<TouchTestActivity>() },0,-2,10,1f)
            },gap=16)
        },gap=20)

        fun link(name: String, value: TextView, action: () -> Unit) = row().apply {
            pad(16,2)
            background = shape(panel)
            put(label(name,16,ink,true),0,-2,0,1f)
            put(value,-2)
            put(label("›",23,muted),-2,-2,12)
            tap(action)
        }
        body.put(link("常用应用",count) { go<AppsActivity>() },-1,64,18)
        body.put(link("轮盘偏好",label("外观、手势与触感",13,muted)) { go<TuningActivity>() },-1,64,8)
        body.put(card().apply {
            put(label("系统接入",16,ink,true))
            fun status(key: String, value: String) {
                put(row().apply {
                    put(label(key,14,muted),0,-2,0,1f)
                    put(label(value,14),-2)
                },gap=11)
            }
            status("作用域","仅系统界面")
            status("全局呼出","斜滑即展开，松手选应用")
            status("启动方式","桌面全屏，应用内小窗")
            put(outcome,gap=10)
            put(restart,gap=16)
            put(restartInfo,gap=8)
            put(label("滑到图标上松手打开，扇形内空白处松手保留，扇形外松手关闭。也可以沿弧滑动查看更多应用。游戏和应用内仅请求荣耀小窗，不支持时不转全屏。",13,muted),gap=14)
            put(button("按应用禁用") {
                startActivity(android.content.Intent(context, AppsActivity::class.java).putExtra("exclude",true))
            },gap=12)
        },gap=18)
        body.put(button("恢复默认设置",Color.TRANSPARENT) {
            AlertDialog.Builder(this@SettingsActivity).setTitle("清空常用应用并重置偏好？")
                .setNegativeButton("取消",null).setPositiveButton("重置") { _,_ ->
                    config.reset()
                    sync()
                    refresh()
                }.show()
        },gap=8)
    }
    private fun confirmRestart() {
        if (!restart.isEnabled || !hasWindowFocus()) return
        AlertDialog.Builder(this)
            .setTitle("只重启系统界面？")
            .setMessage("状态栏、通知栏和导航栏会短暂消失，轮盘会收起。不会重启手机或关闭其他应用。")
            .setNegativeButton("取消",null)
            .setPositiveButton("重启系统界面") { _,_ -> requestRestart() }
            .show()
    }

    private fun requestRestart() {
        if (!restart.isEnabled || isFinishing || isDestroyed) return
        restart.isEnabled = false
        restart.alpha = .55f
        restartInfo.text = "正在检查系统界面…"
        val id = ++restartAttempt
        fun current() = !isFinishing && !isDestroyed && id == restartAttempt
        fun finishAttempt(message: String) {
            if (!current()) return
            restartAttempt++
            restart.isEnabled = true
            restart.alpha = 1f
            restartInfo.text = message
        }
        restart.postDelayed({ finishAttempt("未确认系统界面重新连接，已停止检测。不会自动重试重启。") },
            SystemUiRestart.TIMEOUT)

        fun poll(before: String) {
            restart.postDelayed({
                if (current()) SystemUiRestart.send(this,null) { code,after ->
                    if (current()) {
                        if (code == SystemUiRestart.PROBE && SystemUiRestart.reconnected(before,after)) {
                            finishAttempt("系统界面已重启并重新连接。")
                            outcome.visibility = android.view.View.GONE
                            sync()
                        } else poll(before)
                    }
                }
            },800)
        }

        SystemUiRestart.send(this,null) probe@{ code,before ->
            if (!current()) return@probe
            if (code != SystemUiRestart.PROBE || before.isNullOrBlank()) {
                finishAttempt("未连接重启功能。首次安装或从旧版升级后，请先手动重启一次系统界面。")
                return@probe
            }
            if (!resumed) {
                finishAttempt("已取消，请在轮盘首页操作。")
                return@probe
            }
            SystemUiRestart.send(this,before) request@{ result,_ ->
                if (!current()) return@request
                when (result) {
                    SystemUiRestart.REQUEST -> {
                        restartInfo.text = "已请求重启，正在等待系统界面重新连接…"
                        poll(before)
                    }
                    SystemUiRestart.TOO_SOON -> finishAttempt("系统界面刚刚启动，请等 30 秒后再试。")
                    else -> finishAttempt("系统界面未确认请求，已停止操作。")
                }
            }
        }
    }

    private fun refresh() {
        val n = pool.ids().size
        count.text = getString(R.string.pool_count,n,config[LIMIT])
        caption.text = if (n == 0) "先添加常用应用，再从任一下角向屏幕内斜滑。" else
            "已选 $n 个应用。左下角向右上滑，右下角向左上滑。拖到图标松手打开。"
    }
    private fun toggle() {
        if (ModuleLink.enabled(this)) {
            ModuleLink.prefs(this).edit().putBoolean("dragEnabled",false).apply()
        } else if (!ModuleLink.verified(this)) {
            startActivity(android.content.Intent(this,TouchTestActivity::class.java).putExtra("enableAfter",true))
            return
        } else {
            ModuleLink.prefs(this).edit().putBoolean("dragEnabled",true).apply()
        }
        sync()
    }

    private fun refreshOutcome(retry: Boolean = true) {
        ModuleLink.exchange(this,ModuleLink.STATUS,0L) { code, status ->
            if (isDestroyed || isFinishing) return@exchange
            if (code == ModuleLink.STATUS && !status.isNullOrBlank()) {
                outcome.text = getString(R.string.last_window,status)
                outcome.visibility = android.view.View.VISIBLE
                if (retry && status.startsWith("正在核对"))
                    outcome.postDelayed({ if (hasWindowFocus()) refreshOutcome(false) },3100)
            } else outcome.visibility = android.view.View.GONE
        }
    }

    private fun sync() {
        val mode = ModuleLink.savedMode(this)
        power.isEnabled = false
        ModuleLink.send(this,mode) { state ->
            if (isDestroyed) return@send
            val active = state == ModuleLink.LIVE
            val ready = state == ModuleLink.OFF
            if (state == ModuleLink.FAILED && mode == ModuleLink.LIVE)
                ModuleLink.prefs(this).edit().putBoolean("dragEnabled",false).apply()
            connection.text = when {
                active -> "系统界面已连接 · 1.2.1 斜滑已开启"
                ready -> "系统界面已连接 · 1.2.1 斜滑已关闭"
                state == ModuleLink.FAILED -> "监听器不可用，已停用"
                else -> "尚未加载新版。请在 LSPosed 勾选系统用户界面，重启系统界面后再检测。"
            }
            power.text = when {
                active -> "立即停用全局斜滑"
                !ready -> "重新检测"
                ModuleLink.verified(this) -> "启用拖选与防误触"
                else -> "首次启用 · 校准拖选"
            }
            power.setOnClickListener { if (active || ready) toggle() else sync() }
            power.isEnabled = true
            if (active || ready) refreshOutcome()
        }
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        sync()
        refresh()
        AppCatalogRepository.load(this) { apps ->
            if (apps != null) {
                val before = pool.ids()
                pool.selected(apps)
                if (pool.ids() != before && ModuleLink.enabled(this)) sync()
            }
            refresh()
        }
    }
}

class TuningActivity : Screen() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        header("轮盘偏好")
        scroll()
        fun section(title: String, vararg options: Option) {
            body.put(card().apply {
                put(label(title,17,sky,true))
                for (key in options) {
                    when (key) {
                        HAPTIC, VISIBLE -> {
                            val names = if (key == HAPTIC) listOf("关闭","轻微","标准") else listOf("4 个","5 个")
                            put(label(key.title),gap=14)
                            put(choices(names,config[key]-key.range.first) {
                                config[key] = it+key.range.first
                                true
                            },gap=8)
                        }
                        GLOW, TICK, SNAP, TIP -> put(Switch(context).apply {
                            text = key.title
                            setTextColor(ink)
                            isChecked = config[key] == 1
                            setOnCheckedChangeListener { _,on -> config[key] = if (on) 1 else 0 }
                        },-1,52,6)
                        else -> {
                            val value = label("",14,sky,true)
                            put(row().apply {
                                put(label(key.title),0,-2,0,1f)
                                put(value,-2)
                            },gap=12)
                            put(SeekBar(context).apply {
                                min = key.range.first
                                max = key.range.last
                                progress = config[key]
                                contentDescription = key.title
                                value.text = getString(R.string.measurement,progress,key.unit)
                                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                                    override fun onProgressChanged(bar: SeekBar, n: Int, user: Boolean) {
                                        value.text = getString(R.string.measurement,n,key.unit)
                                        if (user) config[key] = n
                                    }
                                    override fun onStartTrackingTouch(bar: SeekBar) = Unit
                                    override fun onStopTrackingTouch(bar: SeekBar) = Unit
                                })
                            },-1,48)
                        }
                    }
                }
            },gap=12)
        }
        body.put(button("打开轮盘",blue) { openWheel() })
        body.put(label("自动保存。两种方向均为正圆扇形。应用较少或空间不足时自动缩小，图标保留点按间距。",13,muted),gap=12)
        section("尺寸与布局",VISIBLE,PORTRAIT_RADIUS,LANDSCAPE_RADIUS,ICON)
        section("外观与动画",OPACITY,GLOW,SCALE,SPEED)
        section("手势",TIP,CORNER,DISTANCE,ANGLE,OFFSET)
        body.put(label("左右下角各有 32 × 32 dp 的尖角区域。向内斜上滑约 9 dp 即可展开。两侧共用设置，一次只显示一个轮盘。",13,muted),gap=8)
        section("触觉反馈",HAPTIC,TICK,SNAP)
    }
}