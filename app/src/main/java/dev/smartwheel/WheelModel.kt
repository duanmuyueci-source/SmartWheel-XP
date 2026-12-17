package dev.smartwheel

import kotlin.math.*

enum class Option(val title: String, val default: Int, val range: IntRange, val unit: String = "%") {
    PORTRAIT_RADIUS("竖屏半径",214,146..232," dp"),
    LANDSCAPE_RADIUS("横屏半径",181,146..232," dp"),
    ICON("图标大小",42,36..44," dp"),
    OPACITY("背景不透明度",73,40..100),
    GLOW("外圈微光",1,0..1),
    SCALE("旋转时外圈放大",4,0..8),
    SPEED("展开动画",95,80..300," ms"),
    DISTANCE("最短滑动距离",32,32..70," dp"),
    ANGLE("斜向角度容差",26,14..32,"°"),
    CORNER("底角触发区边长",96,64..128," dp"),
    TIP("尖角斜滑优先识别",1,0..1),
    OFFSET("手势起点上移",0,0..36," dp"),
    HAPTIC("反馈强度",1,0..2),
    TICK("切换卡位",1,0..1),
    SNAP("吸附确认",0,0..1),
    LIMIT("常用上限",12,8..20),
    VISIBLE("同屏数量",5,4..5);

    fun checked(raw: Int?) = raw?.takeIf { it in range && (this != LIMIT || it % 4 == 0) } ?: default
}

/** Lock the physical corner at DOWN. All gesture and icon geometry uses inward distances. */
enum class WheelCorner {
    LEFT, RIGHT;

    fun inward(width: Int, x: Float) = if (this == LEFT) x else width - x
    fun origin(width: Int) = if (this == LEFT) 0f else width.toFloat()
    val direction get() = if (this == LEFT) 1f else -1f

    companion object {
        fun nearest(width: Int, x: Float) = if (x < width * .5f) LEFT else RIGHT
    }
}

/** A quarter circle in dp. Shell size includes the animated edge and its halo. */
class ArcLayout(space: Float, target: Int, requested: Int, scalePercent: Int) {
    private val scale = 1f + scalePercent.coerceIn(0,8) / 100f
    val outer = min(target.toFloat(), (space - 5f) / scale).coerceAtLeast(0f)
    val side = ceil(outer * scale + 5f)
    val radius = (outer - 33f).coerceAtLeast(1f)
    private val minimum = asin((27f/radius).coerceAtMost(1f))
    val slots: Int
    private val pitch: Float
    private val start: Float
    val step get() = pitch * radius

    init {
        var n = if (radius < 78f) 0 else requested.coerceIn(0,5)
        while (n > 1 && 2*radius*sin((QUARTER - 2*minimum)/(2*(n-1))) < 52f) n--
        slots = n
        // Keep icons above the gesture handle while the sector itself reaches the physical edge.
        val margin = if (n < 2) minimum else min(asin(37f/radius),
            (QUARTER - (n-1)*2*asin(26f/radius))/2).coerceAtLeast(minimum)
        pitch = if (n < 2) 0f else min((QUARTER-2*margin)/(n-1),max(.58f,2*asin(26.1f/radius)))
        start = (QUARTER - (n-1)*pitch)/2
    }

    fun x(slot: Float) = radius * cos(start + pitch*slot)
    fun y(slot: Float) = radius * sin(start + pitch*slot)
    fun along(x: Float, y: Float) = (atan2(y,x).coerceIn(0f,QUARTER) - start) * radius
    fun inside(x: Float, y: Float) = x >= 0f && y >= 0f && hypot(x,y) <= outer
    fun hit(x: Float, y: Float, offset: Float, count: Int): Int {
        if (!inside(x,y)) return -1
        for (i in 0 until count) {
            val slot = i - offset
            if (slot in 0f..(slots-1f) && hypot(x-this.x(slot),y-this.y(slot)) <= 24f) return i
        }
        return -1
    }
    fun distance(x: Float, y: Float) = hypot(x,y)/radius

    companion object {
        const val QUARTER = 1.5707964f
        fun forScreen(width: Float, height: Float, requested: Int, target: Int,
                      scale: Int, offset: Int): ArcLayout {
            val space = min(width,height - offset) - 2f
            // A short list should not leave an oversized empty middle.
            val cap = when (requested) {
                0,1 -> 146
                2,3 -> 168
                4 -> 184
                else -> 232
            }
            return ArcLayout(space,min(target,cap),requested,scale)
        }
    }
}

interface WheelOptions {
    operator fun get(key: Option): Int
}

internal object FreeformLaunch {
    const val MODE = 5
    class ModeMismatch : IllegalStateException()
    fun submit(setMode: (Int) -> Unit, readMode: () -> Int, send: () -> Unit) {
        setMode(MODE)
        if (readMode() != MODE) throw ModeMismatch()
        send()
    }
}

enum class OpenMode { CLOSE, FULLSCREEN, FREEFORM, UNSUPPORTED }
fun launchMode(same: Boolean, home: Boolean, supported: Boolean) = when {
    same -> OpenMode.CLOSE
    home -> OpenMode.FULLSCREEN
    supported -> OpenMode.FREEFORM
    else -> OpenMode.UNSUPPORTED
}

/** Recognition ends at the first qualifying MOVE. Calibration also checks the release. Monitor coordinates are physical pixels on the main display.
 * The first few samples can be noisy. A clear axis swipe cannot change into a shortcut.
 */
class GestureObserver(private val corner: Int, private val distance: Int, tolerance: Int,
                      private val offset: Int = 0, private val tipEnabled: Boolean = true) {
    private val slope = tan(Math.toRadians(45.0-tolerance)).toFloat()
    private var x0 = 0f
    private var y0 = 0f
    private var time = 0L
    private var qualified = false
    private var tip = false
    private var early = false
    var pending = false
        private set

    fun begin(x: Float, y: Float, now: Long): Boolean {
        // The rounded tip can report a small sub-pixel overshoot. Never extend along a whole edge.
        tip = tipEnabled && x in -2f..32f && y in -2f..32f
        x0 = if (tip) max(0f,x) else x
        y0 = if (tip) max(0f,y) else y
        time = now
        qualified = false
        early = false
        pending = tip || (x >= 0f && x <= corner && y >= offset && y <= offset + corner)
        return pending
    }

    fun cancel() { pending = false; qualified = false; early = false }

    fun takeDrag(): Boolean {
        if (!pending || (!qualified && !early)) return false
        cancel()
        return true
    }

    fun move(x: Float, y: Float, now: Long) {
        if (!pending) return
        val dx = x - x0
        val dy = y - y0
        val elapsed = now - time
        val shorter = min(dx,dy)
        val longer = max(dx,dy)
        val length = hypot(dx,dy)
        if (!length.isFinite() || elapsed !in 0L..950L || shorter < -14 ||
            (!qualified && (elapsed > 620 || (longer >= 34 && shorter < longer*.15f))) ||
            (qualified && length < distance*.55f)) {
            cancel()
            return
        }
        // Require both axes to move clearly before navigation takes the stroke. A short
        // horizontal back swipe or vertical home swipe must remain with the system.
        early = tip && elapsed <= 260 && length >= 9f && shorter >= 5f &&
            shorter >= max(.48f,slope)*longer && length >= elapsed*.06f
        if (length >= distance && shorter >= slope*longer && length >= elapsed*.075f) qualified = true
    }

    fun finish(x: Float, y: Float, now: Long): Boolean {
        move(x,y,now)
        val dx = x-x0
        val dy = y-y0
        val trigger = pending && qualified && min(dx,dy) >= max(dx,dy)*slope &&
            hypot(dx,dy) >= distance*.85f
        cancel()
        return trigger
    }
}

class ArcCarouselController(val count: Int, val slots: Int) {
    private val end = (count - slots).coerceAtLeast(0).toFloat()
    var offset = 0f
        private set
    val stop get() = offset.roundToInt()
    fun move(to: Float) { offset = to.coerceIn(0f,end) }
    fun target(velocity: Float) = (offset + (velocity * 0.13f).coerceIn(-3f,3f))
        .roundToInt().coerceIn(0,end.toInt()).toFloat()
}

class HapticThrottle {
    private var last = -100L
    fun allow(now: Long): Boolean {
        if (now - last < 65) return false
        last = now
        return true
    }
}