package dev.smartwheel

import kotlin.math.hypot

/** A backup for a missing window event, never a second click. Only the visible icon counts. */
internal class IconTap {
    var serial = 0L
        private set
    private var key = -1L
    private var index = -1
    private var startX = 0f
    private var startY = 0f
    fun begin(hit: Int,x: Float,y: Float,down: Long) {
        serial++
        index = hit
        key = down
        startX = x
        startY = y
    }
    fun cancel() { serial++; index = -1; key = -1L }
    fun move(x: Float,y: Float) {
        if (hypot(x-startX,y-startY) > 13f) cancel()
    }
    fun release(hit: Int,x: Float,y: Float,down: Long): Int {
        move(x,y)
        val chosen = if (down == key && hit == index) hit else -1
        cancel()
        return chosen
    }
}

// The caller restricts candidates to the selected package in the current profile.
internal fun <T : Any> preferredEntry(saved: T, entries: List<T>, preferred: T?): T? = when {
    saved in entries -> saved
    preferred != null && preferred in entries -> preferred
    else -> entries.singleOrNull()
}

internal data class TargetTask(val id: Int,val mode: Int,val visible: Boolean)
internal enum class WindowState { WAITING, VISIBLE, FULLSCREEN, OTHER, HIDDEN, MISSING }
internal fun windowState(tasks: List<TargetTask>,expired: Boolean): WindowState = when {
    tasks.any { it.visible && it.mode == FreeformLaunch.MODE } -> WindowState.VISIBLE
    !expired -> WindowState.WAITING
    tasks.any { it.visible && it.mode == 1 } -> WindowState.FULLSCREEN
    tasks.any { it.visible } -> WindowState.OTHER
    tasks.isNotEmpty() -> WindowState.HIDDEN
    else -> WindowState.MISSING
}