package com.opennotes.app.data

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.max

/** Vector paper generator shared by the editor, notebook covers, and flattened PDF export. */
object PaperTemplateRenderer {
    private const val GRID = 0xffe6e9ef.toInt()
    private const val DOT = 0xffd8dde6.toInt()
    private const val ACCENT = 0xff9db5df.toInt()
    private const val INK = 0xff6e7787.toInt()
    private const val MARGIN = 0xffe8b6bc.toInt()

    fun draw(canvas: Canvas, template: String, width: Float, height: Float, backgroundColor: Int = Color.WHITE) {
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = backgroundColor }
        canvas.drawRect(0f, 0f, width, height, bg)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = GRID
            strokeWidth = .65f
            style = Paint.Style.STROKE
        }
        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = DOT; style = Paint.Style.FILL }
        val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ACCENT
            strokeWidth = .8f
            style = Paint.Style.STROKE
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = INK
            textSize = 10f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val left = 28f
        val right = width - 26f
        val top = 26f
        val bottom = height - 26f

        when (template) {
            PageTemplates.BLANK, PageTemplates.SKETCH -> Unit
            PageTemplates.DOTS -> drawDots(canvas, width, height, 18f, dot)
            PageTemplates.DOTS_LARGE -> drawDots(canvas, width, height, 27f, dot)
            PageTemplates.RULED -> drawRuled(canvas, width, height, 28f, line, margin = true)
            PageTemplates.NARROW_RULED -> drawRuled(canvas, width, height, 21f, line, margin = true)
            PageTemplates.WIDE_RULED -> drawRuled(canvas, width, height, 36f, line, margin = false)
            PageTemplates.GRAPH, PageTemplates.GRID_5MM -> drawGrid(canvas, width, height, 18f, line)
            PageTemplates.GRID_10MM, PageTemplates.GRAPH_LARGE -> drawGrid(canvas, width, height, 30f, line)
            PageTemplates.ISOMETRIC -> drawIsometric(canvas, width, height, line)
            PageTemplates.CORNELL -> {
                drawRuled(canvas, width, height, 27f, line, margin = false)
                canvas.drawLine(width * .29f, top, width * .29f, height * .7f, accent)
                canvas.drawLine(left, height * .72f, right, height * .72f, accent)
                canvas.drawText("CUES", left, top - 7f, text)
                canvas.drawText("NOTES", width * .29f + 10f, top - 7f, text)
                canvas.drawText("SUMMARY", left, height * .72f + 15f, text)
            }
            PageTemplates.STUDY -> {
                drawRuled(canvas, width, height, 27f, line, margin = false)
                canvas.drawLine(left, 82f, right, 82f, accent)
                canvas.drawText("TOPIC", left, 47f, text)
                canvas.drawText("KEY POINTS", left, 76f, text)
            }
            PageTemplates.READING -> {
                drawRuled(canvas, width, height, 28f, line, margin = false)
                drawSection(canvas, RectF(left, top, right, top + 52f), "TITLE / AUTHOR", line, text)
                drawSection(canvas, RectF(left, top + 68f, right, bottom - 52f), "NOTES", line, text)
                drawSection(canvas, RectF(left, bottom - 36f, right, bottom), "PAGE / QUOTE", line, text)
            }
            PageTemplates.MEETING -> {
                drawRuled(canvas, width, height, 29f, line, margin = false)
                drawSection(canvas, RectF(left, top, right, top + 62f), "MEETING  ·  DATE  ·  ATTENDEES", accent, text)
                drawSection(canvas, RectF(left, top + 76f, right * .66f, bottom), "AGENDA & NOTES", line, text)
                drawSection(canvas, RectF(right * .69f, top + 76f, right, bottom), "ACTIONS", line, text)
            }
            PageTemplates.CHECKLIST, PageTemplates.TO_DO -> {
                val title = if (template == PageTemplates.CHECKLIST) "CHECKLIST" else "TO DO"
                canvas.drawText(title, left, top + 12f, text)
                var y = top + 42f
                while (y < bottom) {
                    canvas.drawRoundRect(RectF(left, y - 8f, left + 12f, y + 4f), 2f, 2f, accent)
                    canvas.drawLine(left + 24f, y, right, y, line)
                    y += 34f
                }
            }
            PageTemplates.DAILY -> {
                drawSection(canvas, RectF(left, top, right, top + 55f), "DATE  ·  PRIORITIES", accent, text)
                val hours = (bottom - top - 75f) / 12f
                for (i in 0..11) {
                    val y = top + 76f + i * hours
                    canvas.drawText("${(7 + i) % 12 + 1}:00", left, y + 2f, text)
                    canvas.drawLine(left + 42f, y + 4f, right, y + 4f, line)
                }
                drawSection(canvas, RectF(left, bottom - 58f, right, bottom), "NOTES", accent, text)
            }
            PageTemplates.WEEKLY, PageTemplates.WEEKLY_PLANNER -> {
                val names = listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")
                val gap = 8f
                val column = (right - left - gap * 6) / 7f
                names.forEachIndexed { index, day ->
                    val x = left + index * (column + gap)
                    drawSection(canvas, RectF(x, top, x + column, bottom), day, line, text)
                }
            }
            PageTemplates.MONTHLY, PageTemplates.CALENDAR -> {
                canvas.drawText("MONTH  ____________________", left, top + 10f, text)
                val y0 = top + 34f
                val cellW = (right - left) / 7f
                val cellH = (bottom - y0) / 6f
                val days = listOf("M", "T", "W", "T", "F", "S", "S")
                days.forEachIndexed { i, day ->
                    canvas.drawText(day, left + i * cellW + 5f, y0 - 6f, text)
                }
                for (r in 0..5) for (c in 0..6) {
                    canvas.drawRect(left + c * cellW, y0 + r * cellH, left + (c + 1) * cellW, y0 + (r + 1) * cellH, line)
                }
            }
            PageTemplates.HABIT_TRACKER -> {
                canvas.drawText("HABIT TRACKER", left, top + 12f, text)
                val cols = 8
                val rows = 10
                val cellW = (right - left) / cols
                val cellH = (bottom - top - 30f) / rows
                for (r in 0 until rows) {
                    canvas.drawText("Habit ${r + 1}", left, top + 48f + r * cellH + cellH * .65f, text)
                    for (c in 0 until cols) {
                        val x = left + 92f + c * cellW
                        canvas.drawRect(x, top + 34f + r * cellH, x + cellW, top + 34f + (r + 1) * cellH, line)
                    }
                }
            }
            PageTemplates.PROJECT -> {
                drawSection(canvas, RectF(left, top, right, top + 62f), "PROJECT  ·  OWNER  ·  DUE DATE", accent, text)
                drawSection(canvas, RectF(left, top + 76f, right, top + 150f), "GOALS", line, text)
                drawSection(canvas, RectF(left, top + 164f, right, top + 300f), "NOTES", line, text)
                drawSection(canvas, RectF(left, top + 314f, right, bottom), "NEXT STEPS", line, text)
            }
            PageTemplates.FINANCE -> {
                canvas.drawText("MONTHLY BUDGET", left, top + 12f, text)
                drawSection(canvas, RectF(left, top + 28f, right, top + 170f), "INCOME", line, text)
                drawSection(canvas, RectF(left, top + 184f, right, top + 470f), "EXPENSES", line, text)
                drawSection(canvas, RectF(left, top + 484f, right, bottom), "TOTAL  ____________________", accent, text)
            }
            PageTemplates.JOURNAL -> {
                canvas.drawText("DATE  ____________________", left, top + 12f, text)
                drawRuled(canvas, width, height, 30f, line, margin = false, startY = top + 36f)
                drawSection(canvas, RectF(left, bottom - 88f, right, bottom), "REFLECTION", accent, text)
            }
            PageTemplates.RECIPE -> {
                drawSection(canvas, RectF(left, top, right, top + 60f), "RECIPE  ·  SERVES  ·  TIME", accent, text)
                drawSection(canvas, RectF(left, top + 74f, width * .38f, bottom), "INGREDIENTS", line, text)
                drawSection(canvas, RectF(width * .42f, top + 74f, right, bottom), "METHOD", line, text)
            }
            PageTemplates.MUSIC -> drawMusic(canvas, width, height, line)
            PageTemplates.STORYBOARD -> drawStoryboard(canvas, width, height, left, right, top, bottom, line, text)
            PageTemplates.CHESS -> drawChess(canvas, width, height, left, top, line)
            PageTemplates.ENGINEERING -> {
                drawGrid(canvas, width, height, 18f, line)
                canvas.drawRect(left, bottom - 76f, right, bottom, accent)
                canvas.drawLine(width * .63f, bottom - 76f, width * .63f, bottom, accent)
                canvas.drawLine(width * .82f, bottom - 76f, width * .82f, bottom, accent)
                canvas.drawText("TITLE", left + 8f, bottom - 51f, text)
                canvas.drawText("SCALE", width * .64f, bottom - 51f, text)
                canvas.drawText("DATE", width * .83f, bottom - 51f, text)
            }
            else -> drawDots(canvas, width, height, 18f, dot)
        }
    }

    private fun drawDots(canvas: Canvas, width: Float, height: Float, spacing: Float, paint: Paint) {
        var y = 22f
        while (y < height) {
            var x = 22f
            while (x < width) {
                canvas.drawCircle(x, y, if (spacing > 22f) .8f else .65f, paint)
                x += spacing
            }
            y += spacing
        }
    }

    private fun drawRuled(canvas: Canvas, width: Float, height: Float, spacing: Float, paint: Paint, margin: Boolean, startY: Float = 30f) {
        var y = startY
        while (y < height - 18f) {
            canvas.drawLine(28f, y, width - 24f, y, paint)
            y += spacing
        }
        if (margin) {
            paint.color = MARGIN
            canvas.drawLine(64f, 0f, 64f, height, paint)
            paint.color = GRID
        }
    }

    private fun drawGrid(canvas: Canvas, width: Float, height: Float, spacing: Float, paint: Paint) {
        var x = 18f
        while (x < width) { canvas.drawLine(x, 0f, x, height, paint); x += spacing }
        var y = 18f
        while (y < height) { canvas.drawLine(0f, y, width, y, paint); y += spacing }
    }

    private fun drawIsometric(canvas: Canvas, width: Float, height: Float, paint: Paint) {
        val spacing = 22f
        var y = -height
        while (y < height * 2) {
            canvas.drawLine(0f, y, width, y + width * .577f, paint)
            canvas.drawLine(0f, y, width, y - width * .577f, paint)
            y += spacing * 1.5f
        }
        var x = 0f
        while (x < width) { canvas.drawLine(x, 0f, x, height, paint); x += spacing }
    }

    private fun drawMusic(canvas: Canvas, width: Float, height: Float, paint: Paint) {
        val groupHeight = 110f
        var y = 72f
        while (y < height - 40f) {
            for (i in 0..4) canvas.drawLine(32f, y + i * 11f, width - 32f, y + i * 11f, paint)
            y += groupHeight
        }
    }

    private fun drawSection(canvas: Canvas, bounds: RectF, label: String, paint: Paint, text: Paint) {
        canvas.drawRoundRect(bounds, 3f, 3f, paint)
        canvas.drawText(label, bounds.left + 7f, bounds.top + 15f, text)
    }

    private fun drawStoryboard(canvas: Canvas, width: Float, height: Float, left: Float, right: Float, top: Float, bottom: Float, paint: Paint, text: Paint) {
        val gap = 14f
        val cellW = (right - left - gap * 2) / 3f
        val cellH = (bottom - top - gap) / 2f
        for (r in 0..1) for (c in 0..2) {
            val x = left + c * (cellW + gap)
            val y = top + r * (cellH + gap)
            canvas.drawRect(x, y, x + cellW, y + cellH - 18f, paint)
            canvas.drawText("${r * 3 + c + 1}", x + 4f, y + cellH, text)
        }
    }

    private fun drawChess(canvas: Canvas, width: Float, height: Float, left: Float, top: Float, line: Paint) {
        val side = max(220f, minOf(width - left * 2, height - top * 2))
        val cell = side / 8f
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffe8edf5.toInt() }
        for (row in 0..7) for (col in 0..7) {
            val bounds = RectF(left + col * cell, top + row * cell, left + (col + 1) * cell, top + (row + 1) * cell)
            if ((row + col) % 2 == 0) canvas.drawRect(bounds, fill)
            canvas.drawRect(bounds, line)
        }
    }
}
