package com.opennotes.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

object PdfFiles {
    data class ImportedPdf(val relativePath: String, val pages: List<ImportedPdfPage>)

    fun importPdf(context: Context, uri: Uri): ImportedPdf {
        val imports = File(context.filesDir, "imports").apply { mkdirs() }
        val id = UUID.randomUUID().toString()
        val destination = File(imports, "$id.pdf")
        val temporary = File(imports, "$id.pdf.part")
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("OpenNotes could not read the selected PDF.")
            input.use { source ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        copied += read
                        if (copied > MAX_IMPORT_BYTES) throw IOException("This PDF is larger than the 512 MB import limit.")
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (temporary.length() <= 0L) throw IOException("The selected PDF is empty.")
            if (!temporary.renameTo(destination)) throw IOException("The imported PDF could not be saved locally.")

            val fd = ParcelFileDescriptor.open(destination, ParcelFileDescriptor.MODE_READ_ONLY)
            val pages = try {
                val renderer = PdfRenderer(fd)
                try {
                    if (renderer.pageCount > 2_000) throw IOException("This PDF has too many pages to import at once.")
                    buildList {
                        for (index in 0 until renderer.pageCount) {
                            val page = renderer.openPage(index)
                            try {
                                if (page.width !in 1..14_400 || page.height !in 1..14_400) {
                                    throw IOException("A PDF page is outside the supported page size.")
                                }
                                add(ImportedPdfPage(page.width.toFloat(), page.height.toFloat()))
                            } finally {
                                page.close()
                            }
                        }
                    }
                } finally {
                    renderer.close()
                }
            } finally {
                fd.close()
            }
            if (pages.isEmpty()) throw IOException("The selected PDF contains no pages.")
            return ImportedPdf("imports/${destination.name}", pages)
        } catch (failure: Exception) {
            temporary.delete()
            destination.delete()
            throw failure
        }
    }

    fun renderBackground(context: Context, page: NotePage, maxEdgePx: Int = 2_200): Bitmap? {
        val relativePath = page.pdfPath ?: return null
        val file = File(context.filesDir, relativePath)
        if (!file.isFile) return null
        val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            val renderer = PdfRenderer(fd)
            try {
                val index = page.pdfPageIndex ?: return null
                if (index !in 0 until renderer.pageCount) return null
                val sourcePage = renderer.openPage(index)
                try {
                    val scale = minOf(3f, maxEdgePx.toFloat() / max(sourcePage.width, sourcePage.height))
                    val width = max(1, (sourcePage.width * scale).roundToInt())
                    val height = max(1, (sourcePage.height * scale).roundToInt())
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(android.graphics.Color.WHITE)
                        sourcePage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        return bitmap
                    } catch (failure: Exception) {
                        bitmap.recycle()
                        throw failure
                    }
                } finally {
                    sourcePage.close()
                }
            } finally {
                renderer.close()
            }
        } finally {
            fd.close()
        }
    }

    /** Produces a shareable flattened PDF with editable stroke geometry rendered over each source page. */
    fun exportNotebook(
        context: Context,
        pages: List<LoadedPage>,
        renderer: CanvasStrokeRenderer,
    ): File {
        if (pages.isEmpty()) throw IOException("There are no pages to export.")
        val directory = File(context.cacheDir, "exports").apply { mkdirs() }
        val outputFile = File(directory, "OpenNotes-${UUID.randomUUID()}.pdf")
        val pdf = PdfDocument()
        val identity = Matrix()
        try {
            pages.forEachIndexed { index, loaded ->
                val width = loaded.page.widthPoints.roundToInt().coerceIn(1, 14_400)
                val height = loaded.page.heightPoints.roundToInt().coerceIn(1, 14_400)
                val info = PdfDocument.PageInfo.Builder(width, height, index + 1).create()
                val outputPage = pdf.startPage(info)
                val canvas = outputPage.canvas
                canvas.drawColor(android.graphics.Color.WHITE)
                if (loaded.page.pdfPath != null) {
                    val background = renderBackground(context, loaded.page, maxEdgePx = 2_200)
                        ?: throw IOException("A source PDF page is missing and cannot be exported.")
                    try {
                        canvas.drawBitmap(
                            background,
                            null,
                            RectF(0f, 0f, width.toFloat(), height.toFloat()),
                            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
                        )
                    } finally {
                        background.recycle()
                    }
                } else {
                    drawTemplate(canvas, loaded.page)
                }
                loaded.strokes.forEach { stroke -> renderer.draw(stroke.stroke, canvas, identity) }
                pdf.finishPage(outputPage)
            }
            FileOutputStream(outputFile).use(pdf::writeTo)
        } catch (failure: Exception) {
            outputFile.delete()
            throw failure
        } finally {
            pdf.close()
        }
        return outputFile
    }

    private fun drawTemplate(canvas: Canvas, page: NotePage) {
        val step = when (page.template) {
            PageTemplates.DOTS -> 18f
            PageTemplates.RULED -> 28f
            PageTemplates.GRAPH -> 18f
            else -> return
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when (page.template) {
                PageTemplates.DOTS -> 0xffd5dce8.toInt()
                else -> 0xffe0e5ed.toInt()
            }
            strokeWidth = 0.7f
        }
        when (page.template) {
            PageTemplates.DOTS -> {
                var y = 30f
                while (y < page.heightPoints) {
                    var x = 30f
                    while (x < page.widthPoints) {
                        canvas.drawCircle(x, y, 0.7f, paint)
                        x += step
                    }
                    y += step
                }
            }
            PageTemplates.RULED -> {
                var y = 30f
                while (y < page.heightPoints) {
                    canvas.drawLine(36f, y, page.widthPoints - 28f, y, paint)
                    y += step
                }
            }
            PageTemplates.GRAPH -> {
                var x = 30f
                while (x < page.widthPoints) {
                    canvas.drawLine(x, 0f, x, page.heightPoints, paint)
                    x += step
                }
                var y = 30f
                while (y < page.heightPoints) {
                    canvas.drawLine(0f, y, page.widthPoints, y, paint)
                    y += step
                }
            }
        }
    }

    private const val MAX_IMPORT_BYTES = 512L * 1024L * 1024L
}
