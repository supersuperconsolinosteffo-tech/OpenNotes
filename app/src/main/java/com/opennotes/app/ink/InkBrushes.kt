package com.opennotes.app.ink

import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes

object InkBrushes {
    const val PEN = "pressure_pen"
    const val HIGHLIGHTER = "highlighter"
    const val DEFAULT_SIZE = 2.4f
    const val DEFAULT_HIGHLIGHTER_SIZE = 16f

    fun family(key: String) = when (key) {
        HIGHLIGHTER -> StockBrushes.highlighter()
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
