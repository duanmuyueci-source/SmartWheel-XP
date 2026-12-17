package dev.smartwheel

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.os.SystemClock
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import android.view.*
import android.view.animation.DecelerateInterpolator
import dev.smartwheel.Option.*
import kotlin.math.*

private class HapticsController(private val view: View, config: WheelOptions) {
    private val throttle = HapticThrottle()
    private val mode = config[HAPTIC]
    private val tick = config[TICK] == 1
    private val snap = config[SNAP] == 1

    fun pulse(stopped: Boolean = false) {
        if (mode == 0 || !(if (stopped) snap else tick) || !throttle.allow(SystemClock.uptimeMillis())) return
        val feedback = when {
            stopped -> HapticFeedbackConstants.CONFIRM
            mode == 1 -> HapticFeedbackConstants.CLOCK_TICK
            else -> HapticFeedbackConstants.KEYBOARD_TAP
        }
        view.performHapticFeedback(feedback)
    }
}

/** The icon track, rim and background all share the same selected bottom corner. */
@android.annotation.SuppressLint("ViewConstructor")
class WheelView(
    context: Context,
    val corner: WheelCorner,
    private val apps: List<App>,
    private val arc: ArcLayout,
    config: WheelOptions,
    private val close: () -> Unit,
    private val choose: (App?) -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private val feedback = HapticsController(this, config)
    private val size = config[ICON] * density
    private val halo = config[GLOW] == 1
    private val intensity = config[SCALE]/100f
    private val speed = config[SPEED]
    private val opacity = config[OPACITY]*255/100
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bounds = RectF()
    private val outer = arc.outer*density
    private val surface = RadialGradient(0f,0f,outer,
        intArrayOf(Color.argb(opacity,65,108,155), Color.argb(opacity,49,93,144),
            Color.argb(opacity,110,164,204)),floatArrayOf(0f,.60f,1f),Shader.TileMode.CLAMP)
    private val highlight = LinearGradient(-outer,0f,0f,-outer,0xffcbf4ff.toInt(),
        0xffdae1ff.toInt(),Shader.TileMode.CLAMP)
    private val carousel = ArcCarouselController(apps.size,arc.slots)
    private val scrollSlop = max(13f,ViewConfiguration.get(context).scaledTouchSlop / density)
    internal var dragging = false
    private val watched = IconTap()
    private var lastWindowDown = -1L
    private var lastWindowUp = -1L
    private var reveal = 0f
    private var ring = 1f
    private var expansion: ValueAnimator? = null
    private var settlement: ValueAnimator? = null
    private var edge: ValueAnimator? = null
    private var rotating = false
    private var focus = -1
    private val growth = FloatArray(apps.size)
    private var zoom: ValueAnimator? = null
    private enum class Mode { IDLE, TAP, SCROLL }
    private var mode = Mode.IDLE
    private var downX = 0f
    private var downY = 0f
    private var downIndex = -1
    private var previousPosition = 0f
    private var previousTime = 0L
    private var velocity = 0f

    init {
        isClickable = true
        isFocusable = true
        select(-1)
    }
    private fun select(index: Int) {
        if (index != focus) {
            zoom?.cancel()
            val from = growth.copyOf()
            zoom = ValueAnimator.ofFloat(0f,1f).apply {
                duration = 85
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    val t = it.animatedValue as Float
                    for (i in growth.indices) growth[i] = from[i]*(1-t) + if (i == index) t else 0f
                    invalidate()
                }
                start()
            }
        }
        focus = index
        contentDescription = when {
            apps.isEmpty() -> "添加常用应用"
            index >= 0 -> apps[index].label
            else -> "应用轮盘，滑动切换应用，点空白处收起"
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        expansion = ValueAnimator.ofFloat(.93f,1f).apply {
            duration = speed.toLong()
            interpolator = DecelerateInterpolator()
            addUpdateListener { reveal = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun animateRing(active: Boolean) {
        if (rotating == active) return
        rotating = active
        edge?.cancel()
        edge = ValueAnimator.ofFloat(ring,if (active) 1f + intensity else 1f).apply {
            duration = if (active) 90 else 80
            interpolator = DecelerateInterpolator()
            addUpdateListener { ring = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun move(to: Float) {
        val old = carousel.stop
        carousel.move(to)
        if (old != carousel.stop) {
            feedback.pulse()
            select(carousel.stop + arc.slots / 2)
        }
        invalidate()
    }

    private fun settle(speed: Float) {
        val target = carousel.target(speed)
        settlement?.cancel()
        settlement = ValueAnimator.ofFloat(carousel.offset,target).apply {
            duration = (115 + abs(target-carousel.offset)*60).toLong()
            interpolator = DecelerateInterpolator()
            addUpdateListener { move(it.animatedValue as Float) }
            addListener(object: AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) {
                    if (!cancelled) {
                        animateRing(false)
                        feedback.pulse(true)
                    }
                }
            })
            start()
        }
    }

    private fun hit(x: Float, y: Float) = arc.hit(x,y,carousel.offset,apps.size)

    // Physical, corner-relative dp from the original stroke, not replayed touch events.
    fun trackDrag(x: Float, y: Float, released: Boolean) {
        val next = hit(x,y)
        if (next != focus) {
            if (next >= 0) feedback.pulse()
            select(next)
        }
        if (released) {
            when {
                !arc.inside(x,y) -> close()
                next >= 0 -> choose(apps[next])
                else -> select(-1)
            }
        }
    }

    // The same calibrated receiver can see a tap before the panel receives it. Only
    // commit a missing tap if the exact same view is still attached after dispatch.
    internal fun monitorTap(phase: Phase,x: Float,y: Float,time: Long) {
        if (dragging || !isAttachedToWindow) return
        when (phase) {
            Phase.TAP_DOWN -> watched.begin(hit(x,y),x,y,time)
            Phase.TAP_MOVE -> watched.move(x,y)
            Phase.TAP_CANCEL -> watched.cancel()
            Phase.TAP_UP -> {
                val index = watched.release(hit(x,y),x,y,time)
                if (index < 0) return
                val serial = watched.serial
                postDelayed({
                    if (isAttachedToWindow && !dragging && watched.serial == serial &&
                        lastWindowDown <= time && lastWindowUp != time &&
                        mode != Mode.SCROLL && hit(x,y) == index) {
                        select(index)
                        performClick()
                    }
                },64)
            }
            else -> Unit
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        when {
            apps.isEmpty() -> choose(null)
            focus >= 0 -> choose(apps[focus])
            else -> close()
        }
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (apps.isNotEmpty()) {
            info.isScrollable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (apps.isNotEmpty() && (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ||
                action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            settlement?.cancel()
            animateRing(false)
            val direction = if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1
            val next = if (focus < 0 && direction < 0) apps.lastIndex
                else (focus + direction).coerceIn(apps.indices)
            carousel.move((next - arc.slots/2).toFloat())
            select(next)
            return true
        }
        return super.performAccessibilityAction(action,arguments)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (dragging) return true
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) { close(); return true }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) lastWindowDown = event.downTime
        if (event.actionMasked == MotionEvent.ACTION_UP) lastWindowUp = event.downTime
        val x = corner.inward(width,event.x)/density
        val y = (height-event.y)/density
        val time = event.eventTime
        if (event.pointerCount > 1 || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            mode = Mode.IDLE
            close()
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                settlement?.cancel()
                animateRing(false)
                carousel.move(carousel.stop.toFloat())
                downX = x
                downY = y
                downIndex = hit(x,y)
                previousPosition = arc.along(x,y)
                previousTime = time
                velocity = 0f
                mode = Mode.TAP
                select(downIndex)
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == Mode.IDLE) return true
                if (arc.distance(x,y) < .38f && arc.distance(downX,downY) > .65f) {
                    mode = Mode.IDLE
                    close()
                    return true
                }
                if (mode == Mode.TAP && hypot(x-downX,y-downY) > scrollSlop) {
                    if (apps.size <= arc.slots || hypot(downX,downY) > arc.outer) {
                        mode = Mode.IDLE
                        select(-1)
                        return true
                    }
                    mode = Mode.SCROLL
                    select(carousel.stop + arc.slots/2)
                    animateRing(true)
                }
                if (mode == Mode.SCROLL && arc.step > 0f) {
                    val position = arc.along(x.coerceAtLeast(0f),y.coerceAtLeast(0f))
                    val change = (previousPosition-position)/arc.step
                    val dt = (time-previousTime).coerceAtLeast(1)
                    velocity = .55f*velocity + .45f*change*1000/dt
                    previousPosition = position
                    previousTime = time
                    move(carousel.offset + change)
                }
            }
            MotionEvent.ACTION_UP -> {
                when (mode) {
                    Mode.TAP -> if (hypot(x-downX,y-downY) <= scrollSlop && hit(x,y)==downIndex) {
                        if (hypot(x,y) > arc.outer || (apps.isEmpty() && hypot(x-29f,y-29f) < 24)) close()
                        else performClick()
                    } else select(-1)
                    Mode.SCROLL -> settle(if (time-previousTime < 90) velocity else 0f)
                    Mode.IDLE -> Unit
                }
                mode = Mode.IDLE
            }
        }
        return true
    }

    private fun arcLine(canvas: Canvas, r: Float, stroke: Float, color: Int, start: Float = 180f, sweep: Float = 90f) {
        bounds.set(-r,-r,r,r)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = stroke*density
        paint.color = color
        canvas.drawArc(bounds,start,sweep,false,paint)
    }

    override fun onDraw(canvas: Canvas) {
        if (reveal <= 0f) return
        canvas.save()
        canvas.translate(corner.origin(width),height.toFloat())
        canvas.scale(-corner.direction*reveal,reveal)
        bounds.set(-outer,-outer,outer,outer)
        paint.shader = surface
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        canvas.drawArc(bounds,180f,90f,true,paint)
        paint.shader = null
        val edgeRadius = (outer-density)*ring
        if (halo) arcLine(canvas, edgeRadius,5f,0x207dd8ff)
        paint.shader = highlight
        arcLine(canvas,edgeRadius,1.4f,Color.WHITE)
        paint.shader = null
        if (apps.isEmpty()) {
            paint.color = sky
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2*density
            val c = -outer*.49f
            canvas.drawLine(c-9*density,c,c+9*density,c,paint)
            canvas.drawLine(c,c-9*density,c,c+9*density,paint)
            paint.textSize = 14*density
            paint.textAlign = Paint.Align.CENTER
            paint.style = Paint.Style.FILL
            paint.color = ink
            canvas.save()
            canvas.scale(-corner.direction,1f)
            canvas.drawText("添加应用",-corner.direction*c,c+30*density,paint)
            canvas.restore()
        } else {
            val inner = (arc.radius-32)*density
            arcLine(canvas,inner,1f,0x26a5cdff)
            if (apps.size > arc.slots) {
                val position = carousel.offset / (apps.size - arc.slots)
                paint.strokeCap = Paint.Cap.ROUND
                arcLine(canvas,inner,1.8f,0xb697d9ff.toInt(),202f+position*34f,12f)
                paint.strokeCap = Paint.Cap.BUTT
            }
            // Mirror the track but keep every launcher icon upright.
            canvas.save()
            canvas.scale(-corner.direction,1f)
            drawIcons(canvas)
            canvas.restore()

        }
        val c = -29*density
        val d = 4.5f*density
        paint.color = muted
        paint.strokeWidth = 1.6f*density
        paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(c-d,c-d,c+d,c+d,paint)
        canvas.drawLine(c+d,c-d,c-d,c+d,paint)
        paint.strokeCap = Paint.Cap.BUTT
        canvas.restore()
    }

    private fun drawIcons(canvas: Canvas) {
        for (i in apps.indices) {
            val slot = i-carousel.offset
            if (slot < -.45f || slot > arc.slots-.55f) continue
            val at = slot.coerceIn(0f,arc.slots-1f)
            val factor = (1f-abs(at-slot)/.45f).coerceAtLeast(0f)
            val cx = corner.direction*arc.x(at)*density
            val cy = -arc.y(at)*density
            val active = growth[i] > 0f && factor > .9f
            val half = size*.5f*(1f + .16f*growth[i])*factor
            if (active) {
                paint.style = Paint.Style.FILL
                paint.color = Color.argb((125*growth[i]).roundToInt(),192,238,255)
                canvas.drawCircle(cx,cy,26.5f*density,paint)
            }
            val icon = apps[i].icon
            val w = icon.intrinsicWidth.coerceAtLeast(1)
            val h = icon.intrinsicHeight.coerceAtLeast(1)
            val dx = half*w/max(w,h)
            val dy = half*h/max(w,h)
            icon.setBounds((cx-dx).roundToInt(),(cy-dy).roundToInt(),(cx+dx).roundToInt(),(cy+dy).roundToInt())
            icon.draw(canvas)
        }
    }

    private fun cancelAnimations() {
        expansion?.cancel()
        settlement?.cancel()
        edge?.cancel()
    }

    override fun onDetachedFromWindow() {
        watched.cancel()
        zoom?.cancel()
        cancelAnimations()
        super.onDetachedFromWindow()
    }
}