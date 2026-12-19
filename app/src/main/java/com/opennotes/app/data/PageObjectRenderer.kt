package com.opennotes.app.data

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.max

/** Draws editable page objects onto the same page-space canvas used by ink and PDF export. */
object PageObjectRenderer {
    fun draw(canvas: Canvas, item: StoredObject) {
        if (kotlin.math.abs(item.width) + kotlin.math.abs(item.height) <= 0f) return
        val centerX = item.x + item.width / 2f
        val centerY = item.y + item.height / 2f
        canvas.save()
        if (item.rotation != 0f) canvas.rotate(item.rotation, centerX, centerY)
        when (item.type) {
            "shape" -> drawShape(canvas, item)
            "text" -> drawText(canvas, item)
            "image" -> drawImagePlaceholder(canvas, item)
        }
        canvas.restore()
    }

    private fun drawShape(canvas: Canvas, item: StoredObject) {
        val bounds = RectF(item.x, item.y, item.x + item.width, item.y + item.height)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = item.colorArgb
            style = Paint.Style.STROKE
            strokeWidth = item.size.coerceAtLeast(.5f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = item.fillColorArgb
            style = Paint.Style.FILL
        }
        if (Color.alpha(item.fillColorArgb) > 0 && item.payload != "line") {
            when (item.payload) {
                "ellipse" -> canvas.drawOval(bounds, fill)
                else -> canvas.drawRect(bounds, fill)
            }
        }
        when (item.payload) {
            "ellipse" -> canvas.drawOval(bounds, paint)
            "line" -> canvas.drawLine(item.x, item.y, item.x + item.width, item.y + item.height, paint)
            "arrow" -> {
                canvas.drawLine(item.x, item.y, item.x + item.width, item.y + item.height, paint)
                val angle = kotlin.math.atan2(item.height.toDouble(), item.width.toDouble())
                val arrowLength = max(8f, item.size * 4f).toDouble()
                val endX = item.x + item.width
                val endY = item.y + item.height
                val path = Path().apply {
                    moveTo(endX, endY)
                    lineTo(
                        (endX - arrowLength * kotlin.math.cos(angle - .45)).toFloat(),
                        (endY - arrowLength * kotlin.math.sin(angle - .45)).toFloat(),
                    )
                    moveTo(endX, endY)
                    lineTo(
                        (endX - arrowLength * kotlin.math.cos(angle + .45)).toFloat(),
                        (endY - arrowLength * kotlin.math.sin(angle + .45)).toFloat(),
                    )
                }
                canvas.drawPath(path, paint)
            }
            else -> canvas.drawRect(bounds, paint)
        }
    }

    private fun drawText(canvas: Canvas, item: StoredObject) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = item.colorArgb
            style = Paint.Style.FILL
            textSize = item.fontSize.coerceIn(6f, 144f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val maxWidth = item.width.coerceAtLeast(1f)
        val lineHeight = paint.fontSpacing
        var baseline = item.y + paint.textSize
        item.payload.split('\n').forEach { paragraph ->
            var remaining = paragraph
            if (remaining.isBlank()) {
                baseline += lineHeight
                return@forEach
            }
            while (remaining.isNotEmpty() && baseline <= item.y + item.height + paint.textSize) {
                val count = paint.breakText(remaining, true, maxWidth, null).coerceAtLeast(1)
                val line = remaining.take(count).trimEnd()
                canvas.drawText(line, item.x, baseline, paint)
                remaining = remaining.drop(count).trimStart()
                baseline += lineHeight
            }
        }
    }

    private fun drawImagePlaceholder(canvas: Canvas, item: StoredObject) {
        val bounds = RectF(item.x, item.y, item.x + item.width, item.y + item.height)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffeef1f6.toInt() }
        val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xff9aa4b4.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }
        canvas.drawRect(bounds, fill)
        canvas.drawRect(bounds, edge)
        edge.style = Paint.Style.FILL
        canvas.drawCircle(bounds.centerX(), bounds.centerY(), minOf(bounds.width(), bounds.height()) * .16f, edge)
        canvas.drawText("Image", bounds.left + 8f, bounds.bottom - 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xff626d7d.toInt()
            textSize = 12f
        })
    }
}
