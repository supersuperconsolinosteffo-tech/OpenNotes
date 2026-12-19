package com.opennotes.app.ink

import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes

/** Stable brush identities stored with every stroke. */
object InkBrushes {
    const val PEN = "pressure_pen"
    const val BALLPOINT = "ballpoint"
    const val BRUSH_PEN = "brush_pen"
    const val PENCIL = "pencil"
    const val HIGHLIGHTER = "highlighter"
    const val DASHED = "dashed"
    const val DEFAULT_SIZE = 2.4f
    const val DEFAULT_HIGHLIGHTER_SIZE = 16f

    fun family(key: String) = when (key) {
        HIGHLIGHTER -> StockBrushes.highlighter()
        BALLPOINT, PENCIL -> StockBrushes.marker()
        DASHED -> StockBrushes.dashedLine()
        // The stock API exposes a pressure pen and marker family; brush pen is the pressure fallback.
        else -> StockBrushes.pressurePen()
    }

    fun create(key: String, colorArgb: Int, size: Float): Brush {
        val safeSize = size.coerceIn(0.5f, 64f)
        return Brush.createWithColorIntArgb(
            family = family(key),
            colorIntArgb = colorArgb,
            size = safeSize,
            epsilon = minOf(0.2f, safeSize / 8f),
        )
    }
}
