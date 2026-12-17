package com.opennotes.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.opennotes.app.data.LoadedPage
import com.opennotes.app.data.NotebookRepository
import com.opennotes.app.data.NotebookSummary
import com.opennotes.app.data.PageTemplates
import com.opennotes.app.data.PdfFiles
import java.util.LinkedHashMap
import java.util.concurrent.Executors

class LibraryScreen(
    context: Context,
    private val repository: NotebookRepository,
    private val renderer: CanvasStrokeRenderer,
    private val onCreate: () -> Unit,
    private val onImportPdf: () -> Unit,
    private val onOpen: (NotebookSummary) -> Unit,
    private val onRename: (NotebookSummary) -> Unit,
) : LinearLayout(context) {
    private val cards = verticalColumn(context)
    private val emptyState = verticalColumn(context).apply {
        gravity = Gravity.CENTER
        visibility = View.GONE
    }
    private val countLabel = bodyText(context, "", 13f)
    private var allNotebooks: List<NotebookSummary> = emptyList()
    private var searchText: String = ""
    private var renderedColumns = 0
    private val previewCache = LinkedHashMap<String, LoadedPage>(16, 0.75f, true)

    init {
        orientation = VERTICAL
        setBackgroundColor(UiColors.appBackground)
        val outerPadding = context.dp(24)
        setPadding(outerPadding, context.dp(14), outerPadding, context.dp(12))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandMark = BrandMark(context)
        header.addView(brandMark, LayoutParams(context.dp(42), context.dp(42)))
        val brandNames = verticalColumn(context).apply {
            setPadding(context.dp(12), 0, 0, 0)
            addView(titleText(context, "OpenNotes", 21f))
            addView(bodyText(context, "Your ideas, kept close.", 12f))
        }
        header.addView(brandNames, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val importButton = actionButton(context, "Import PDF", compact = true)
        val newButton = actionButton(context, "+ New notebook", primary = true, compact = true)
        header.addView(importButton, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(42)).apply {
            marginEnd = context.dp(8)
        })
        header.addView(newButton, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(42)))
        importButton.setOnClickListener { onImportPdf() }
        newButton.setOnClickListener { onCreate() }
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(58)))

        val search = EditText(context).apply {
            hint = "Search notebooks"
            textSize = 14f
            setTextColor(UiColors.text)
            setHintTextColor(UiColors.muted)
            setSingleLine(true)
            setPadding(context.dp(16), 0, context.dp(16), 0)
            background = roundedBackground(Color.WHITE, context.dp(14).toFloat(), UiColors.line, context.dp(1))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    searchText = s?.toString().orEmpty().trim()
                    renderCards()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        addView(search, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(48)).apply {
            topMargin = context.dp(22)
            bottomMargin = context.dp(18)
        })

        val section = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        section.addView(titleText(context, "Your library", 22f), LayoutParams(0, context.dp(32), 1f))
        section.addView(countLabel)
        addView(section, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(36)))

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val content = FrameLayout(context)
        content.addView(cards, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        content.addView(emptyState, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scroll.addView(
            content,
            FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = context.dp(8) })

        val footer = bodyText(context, "Saved on this device  ·  Works offline", 12f).apply {
            gravity = Gravity.CENTER
        }
        addView(footer, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(32)))
        refresh()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val widthDp = w.toFloat() / resources.displayMetrics.density
        val columns = when {
            widthDp >= 1_100f -> 3
            widthDp >= 650f -> 2
            else -> 1
        }
        if (columns != renderedColumns && allNotebooks.isNotEmpty()) post { renderCards() }
    }

    fun refresh() {
        repository.listNotebooks { result ->
            result.onSuccess {
                allNotebooks = it
                countLabel.text = if (it.size == 1) "1 notebook" else "${it.size} notebooks"
                renderCards()
            }.onFailure { failure ->
                countLabel.text = "Library unavailable"
                emptyState.removeAllViews()
                emptyState.addView(titleText(context, "Your library could not be opened", 17f))
                emptyState.addView(bodyText(context, failure.message ?: "Please try again.", 13f))
                emptyState.visibility = View.VISIBLE
            }
        }
    }

    private fun renderCards() {
        val filtered = if (searchText.isBlank()) allNotebooks else allNotebooks.filter {
            it.title.contains(searchText, ignoreCase = true)
        }
        cards.removeAllViews()
        if (filtered.isEmpty()) {
            val message = if (allNotebooks.isEmpty()) "Start with a blank page or bring in a PDF." else "No notebooks match that search."
            emptyState.removeAllViews()
            emptyState.addView(titleText(context, if (allNotebooks.isEmpty()) "A fresh page is waiting" else "No matches", 18f).apply {
                gravity = Gravity.CENTER
            })
            emptyState.addView(bodyText(context, message, 13f).apply {
                gravity = Gravity.CENTER
                setPadding(context.dp(18), context.dp(8), context.dp(18), context.dp(18))
            })
            if (allNotebooks.isEmpty()) {
                val create = actionButton(context, "+ Create a notebook", primary = true)
                create.setOnClickListener { onCreate() }
                emptyState.addView(create, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(46)))
            }
            emptyState.visibility = View.VISIBLE
            return
        }
        emptyState.visibility = View.GONE

        val widthDp = width.toFloat() / resources.displayMetrics.density
        val columns = when {
            widthDp >= 1_100f -> 3
            widthDp >= 650f -> 2
            else -> 1
        }
        renderedColumns = columns
        filtered.chunked(columns).forEach { rowItems ->
            val row = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.TOP }
            rowItems.forEach { notebook ->
                val card = NotebookCard(context, notebook, renderer, onOpen, onRename)
                row.addView(card, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(12)
                    bottomMargin = context.dp(14)
                })
                val cached = previewCache[notebook.firstPageId]
                if (cached != null) {
                    card.showPreview(cached)
                } else {
                    repository.loadPage(notebook.firstPageId) { result ->
                        result.onSuccess { preview ->
                            previewCache[notebook.firstPageId] = preview
                            while (previewCache.size > 16) {
                                val oldest = previewCache.keys.iterator()
                                if (oldest.hasNext()) { oldest.next(); oldest.remove() }
                            }
                            card.showPreview(preview)
                        }
                    }
                }
            }
            repeat(columns - rowItems.size) {
                row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            }
            cards.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
    }
}

private class NotebookCard(
    context: Context,
    private val notebook: NotebookSummary,
    renderer: CanvasStrokeRenderer,
    private val onOpen: (NotebookSummary) -> Unit,
    private val onRename: (NotebookSummary) -> Unit,
) : LinearLayout(context) {
    private val preview = PaperThumbnail(context, renderer)

    init {
        orientation = VERTICAL
        background = roundedBackground(UiColors.card, context.dp(16).toFloat(), UiColors.line, context.dp(1))
        clipToOutline = true
        isClickable = true
        isFocusable = true
        setOnClickListener { onOpen(notebook) }

        addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(192)))
        val details = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(context.dp(16), context.dp(13), context.dp(12), context.dp(14))
        }
        val nameRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameRow.addView(titleText(context, notebook.title, 15f).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }, LayoutParams(0, context.dp(28), 1f))
        val rename = actionButton(context, "Rename", compact = true).apply {
            setOnClickListener { onRename(notebook) }
        }
        nameRow.addView(rename, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(34)))
        details.addView(nameRow)
        val time = DateUtils.getRelativeTimeSpanString(
            notebook.updatedAt,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
        ).toString()
        val pageLabel = if (notebook.pageCount == 1) "1 page" else "${notebook.pageCount} pages"
        details.addView(bodyText(context, "$pageLabel  ·  $time", 12f), LayoutParams(LayoutParams.MATCH_PARENT, context.dp(22)))
        addView(details, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    fun showPreview(page: LoadedPage) = preview.show(page)
}

private class PaperThumbnail(
    context: Context,
    private val renderer: CanvasStrokeRenderer,
) : View(context) {
    private val paperPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val templatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffd7deea.toInt() }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffdfe3eb.toInt() }
    private var loadedPage: LoadedPage? = null
    private var pdfBitmap: Bitmap? = null
    private var imageToken = 0

    init { setBackgroundColor(0xffeff1f5.toInt()) }

    fun show(page: LoadedPage) {
        loadedPage = page
        val token = ++imageToken
        setPdfBitmap(null)
        val notePage = page.page
        if (notePage.pdfPath != null) {
            PdfPreviewExecutor.executor.execute {
                val bitmap = try {
                    PdfFiles.renderBackground(context.applicationContext, notePage, maxEdgePx = 1_100)
                } catch (_: Exception) {
                    null
                }
                post {
                    if (token == imageToken && loadedPage?.page?.id == notePage.id) setPdfBitmap(bitmap)
                    else bitmap?.recycle()
                }
            }
        }
        invalidate()
    }

    private fun setPdfBitmap(bitmap: Bitmap?) {
        val old = pdfBitmap
        pdfBitmap = bitmap
        if (old != null && old !== bitmap && !old.isRecycled) old.recycle()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        imageToken++
        setPdfBitmap(null)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val page = loadedPage
        val pageWidth = page?.page?.widthPoints ?: 612f
        val pageHeight = page?.page?.heightPoints ?: 792f
        val margin = context.dp(17).toFloat()
        val scale = minOf((width - margin * 2) / pageWidth, (height - margin * 2) / pageHeight)
        if (scale <= 0f) return
        val paperWidth = pageWidth * scale
        val paperHeight = pageHeight * scale
        val left = (width - paperWidth) / 2f
        val top = (height - paperHeight) / 2f
        canvas.drawRoundRect(RectF(left + 1f, top + 2f, left + paperWidth + 1f, top + paperHeight + 2f), context.dp(2).toFloat(), context.dp(2).toFloat(), shadowPaint)
        canvas.drawRect(left, top, left + paperWidth, top + paperHeight, paperPaint)
        val transform = Matrix().apply {
            setValues(floatArrayOf(scale, 0f, left, 0f, scale, top, 0f, 0f, 1f))
        }
        canvas.save()
        canvas.concat(transform)
        val pdf = pdfBitmap
        if (pdf != null && !pdf.isRecycled) {
            canvas.drawBitmap(pdf, null, RectF(0f, 0f, pageWidth, pageHeight), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            drawPageTemplate(canvas, page?.page?.template ?: PageTemplates.DOTS, pageWidth, pageHeight, templatePaint)
        }
        page?.strokes?.forEach { renderer.draw(canvas, it.stroke, transform) }
        canvas.restore()

        val label = if (page == null) "NOTEBOOK" else "PAGE ${page.page.pageNumber}"
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66707989
            textSize = context.dp(9).toFloat()
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        canvas.drawText(label, context.dp(16).toFloat(), height - context.dp(10).toFloat(), textPaint)
    }
}

internal fun drawPageTemplate(canvas: Canvas, template: String, width: Float, height: Float, paint: Paint) {
    when (template) {
        PageTemplates.DOTS -> {
            paint.color = 0xffd4dce9.toInt()
            paint.strokeWidth = 0.5f
            var y = 22f
            while (y < height) {
                var x = 22f
                while (x < width) {
                    canvas.drawCircle(x, y, 0.65f, paint)
                    x += 18f
                }
                y += 18f
            }
        }
        PageTemplates.RULED -> {
            paint.color = 0xffe1e6ee.toInt()
            paint.strokeWidth = 0.7f
            var y = 30f
            while (y < height) {
                canvas.drawLine(28f, y, width - 24f, y, paint)
                y += 28f
            }
            paint.color = 0xfff0c7c8.toInt()
            canvas.drawLine(58f, 0f, 58f, height, paint)
        }
        PageTemplates.GRAPH -> {
            paint.color = 0xffe5eaf1.toInt()
            paint.strokeWidth = 0.55f
            var x = 18f
            while (x < width) {
                canvas.drawLine(x, 0f, x, height, paint)
                x += 18f
            }
            var y = 18f
            while (y < height) {
                canvas.drawLine(0f, y, width, y, paint)
                y += 18f
            }
        }
    }
}

private class BrandMark(context: Context) : View(context) {
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UiColors.inkBlue }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = context.dp(1.8f).toFloat()
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = minOf(width, height).toFloat()
        val left = (width - side) / 2f
        val top = (height - side) / 2f
        canvas.drawRoundRect(left, top, left + side, top + side, context.dp(13).toFloat(), context.dp(13).toFloat(), backgroundPaint)
        canvas.drawLine(left + side * .28f, top + side * .28f, left + side * .71f, top + side * .28f, linePaint)
        canvas.drawLine(left + side * .28f, top + side * .43f, left + side * .67f, top + side * .43f, linePaint)
        canvas.drawLine(left + side * .28f, top + side * .58f, left + side * .59f, top + side * .58f, linePaint)
        canvas.drawLine(left + side * .28f, top + side * .73f, left + side * .65f, top + side * .73f, linePaint)
    }
}

private object PdfPreviewExecutor {
    val executor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "OpenNotes-PDF-preview").apply { isDaemon = true }
    }
}
