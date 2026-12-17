package com.opennotes.app.ink

/**
 * App-local pointer policy. This only arbitrates events delivered to OpenNotes; Android does not
 * expose an API for disabling touch input outside this window, and no in-app filter is perfect.
 */
class InputArbiter(
    private var stylusOnly: Boolean = true,
    private val palmGuardMs: Long = 320L,
) {
    private var lastStylusEventAt = Long.MIN_VALUE

    fun setStylusOnly(value: Boolean) {
        stylusOnly = value
    }

    fun accept(toolType: Int, stylus: Int, eraser: Int, finger: Int, nowMs: Long): Boolean {
        return when (toolType) {
            stylus, eraser -> {
                lastStylusEventAt = nowMs
                true
            }
            finger -> !stylusOnly &&
                (lastStylusEventAt == Long.MIN_VALUE || nowMs - lastStylusEventAt > palmGuardMs)
            else -> false
        }
    }
}
