package dev.smartwheel

import android.os.Bundle
import android.view.*
import android.widget.FrameLayout
import android.widget.ScrollView

class TouchTestActivity : Screen() {
    private val counters = IntArray(5)
    private val counts by lazy { label("",15,sky,true) }
    private var downX = 0f
    private var downY = 0f
    private val enableAfter by lazy { intent.getBooleanExtra("enableAfter",false) }
    private var testing = false
    private var axes = 0
    private var diagonalUp = 0L
    private var armed = false
    private val status by lazy { label("正在检测系统界面…",15,mint,true) }
    private val test by lazy { FrameLayout(this) }
    private val confirm by lazy { button("重新检测连接",blue) { if (armed) verify() else begin() } }

    private fun render() {
        val missing = buildList {
            if (counters[3] < 3) add("点按 ${3-counters[3]} 次")
            if (counters[4] < 1) add("长按")
            if ((axes and 1) == 0) add("左滑")
            if ((axes and 2) == 0) add("上滑")
            if ((axes and 4) == 0) add("左上斜滑")
        }
        counts.text = when {
            counters[2] != 0 -> "操作被中断，请点重新开始"
            missing.isEmpty() -> if (armed) "动作已完成，请点下方按钮确认" else "等待系统界面连接"
            else -> "还需完成 " + missing.joinToString("、")
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        header("手势校准")
        test.setBackgroundColor(panel)
        root.put(test,-1,0,0,1f)
        val steps = column().apply {
            pad(18,12)
            put(counts)
            put(label("在右下角蓝色按钮中心点 3 次、长按 1 次，再从中心向左、向上、向左上各滑约 3 厘米并松手。",14,muted),gap=8)
            put(status,gap=8)
            put(confirm,gap=10)
        }
        test.addView(ScrollView(this).apply { addView(steps) },
            FrameLayout.LayoutParams(-1,-1).apply { bottomMargin = dp(72) })
        test.addView(button("从这里滑动",blue) {
            counters[3]++
            render()
        }.apply {
            setOnLongClickListener {
                counters[4]++
                render()
                true
            }
        },FrameLayout.LayoutParams(dp(112),dp(64),Gravity.BOTTOM or Gravity.END))
        test.addView(button("重新开始") {
            begin()
        },FrameLayout.LayoutParams(dp(104),dp(56),Gravity.BOTTOM or Gravity.START))
        test.isClickable = true
        render()
    }

    override fun onResume() {
        super.onResume()
        begin()
    }
    private fun begin() {
        armed = false
        axes = 0
        diagonalUp = 0L
        counters.fill(0)
        render()
        confirm.isEnabled = false
        ModuleLink.send(this,ModuleLink.TEST) {
            if (isFinishing || isDestroyed) return@send
            armed = it == ModuleLink.TEST
            confirm.isEnabled = true
            confirm.text = when {
                !armed -> "重新检测连接"
                enableAfter -> "确认并启用全局斜滑"
                else -> "确认校准"
            }
            render()
            status.text = if (armed) "请在两分钟内完成，校准时不会弹出轮盘" else "请先在 LSPosed 启用模块并重启系统界面"
        }
    }
    private fun verify() {
        if (!armed) return
        if (counters[3] < 3 || counters[4] < 1 || counters[2] != 0 ||
            counters[0] != counters[1] || axes != 7) {
            render()
            return
        }
        ModuleLink.exchange(this,ModuleLink.CHECK,diagonalUp) { code, info ->
            if (isFinishing || isDestroyed || !armed) return@exchange
            if (code == ModuleLink.PASSED && info in listOf("0","1")) {
                ModuleLink.prefs(this).edit().putString("tested3",android.os.Build.FINGERPRINT)
                    .putInt("channel",info!!.toInt()).also {
                        if (enableAfter) it.putBoolean("dragEnabled",true)
                    }.apply()
                note("手势校准成功")
                finish()
            } else status.text = info ?: "系统界面未连接，请确认已重载新版"
        }
    }
    override fun onPause() {
        armed = false
        ModuleLink.send(this)
        super.onPause()
    }

    // Observe Activity dispatch without replacing the target's own event handling.
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            testing = e.y >= test.bottom-dp(64) && e.y < test.bottom && e.x >= test.right-dp(112)
            downX = e.x
            downY = e.y
        }
        if (testing) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> counters[0]++
                MotionEvent.ACTION_UP -> {
                    counters[1]++
                    val dx = downX-e.x
                    val dy = downY-e.y
                    axes = axes or when {
                        dx > dp(42) && kotlin.math.abs(dy) < dx*.25 -> 1
                        dy > dp(42) && kotlin.math.abs(dx) < dy*.25 -> 2
                        dx > dp(38) && dy > dp(38) -> { diagonalUp = e.eventTime; 4 }
                        else -> 0
                    }
                }
                MotionEvent.ACTION_CANCEL -> counters[2]++
                MotionEvent.ACTION_POINTER_DOWN -> counters[2]++
            }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) render()
        }
        return super.dispatchTouchEvent(e)
    }

}