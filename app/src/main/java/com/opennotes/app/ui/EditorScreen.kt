package com.opennotes.app.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.opennotes.app.data.LoadedPage
import com.opennotes.app.data.NotebookRepository
import com.opennotes.app.data.NotebookSummary
import com.opennotes.app.data.PageContent
import com.opennotes.app.data.PageListItem
import com.opennotes.app.data.PageTemplates
import com.opennotes.app.data.StoredObject
import com.opennotes.app.data.StoredStroke
import com.opennotes.app.ink.InkBrushes
import java.util.ArrayDeque

internal class EditorScreen(
    context: Context,
    private val repository: NotebookRepository,
    private val renderer: CanvasStrokeRenderer,
    initialNotebook: NotebookSummary,
    initialPage: LoadedPage,
    private val onBack: () -> Unit,
    private val onImportPdf: () -> Unit,
    private val onExportPdf: (String) -> Unit,
    private val onSharePdf: (String) -> Unit,
    private val onError: (String) -> Unit,
) : LinearLayout(context) {
    private var notebook = initialNotebook
    private var currentPage = initialPage.page
    private var strokes = initialPage.strokes.toMutableList()
    private var pageObjects = initialPage.objects.toMutableList()
    private var pages: List<PageListItem> = emptyList()
    private var loadGeneration = 0
    private val undoStack = ArrayDeque<PageContent>()
    private val redoStack = ArrayDeque<PageContent>()
    private val pendingByPage = mutableMapOf<String, MutableList<StoredStroke>>()
    private val unpersistedByPage = mutableMapOf<String, MutableMap<String, StoredStroke>>()
    private val volatileContentByPage = mutableMapOf<String, PageContent>()
    private var currentColor = 0xff25314b.toInt()
    private var penSize = InkBrushes.DEFAULT_SIZE
    private var currentBrushKey = InkBrushes.PEN
    private var isFingerEnabled = false
    private var selectedCount = 0
    private var lastAdaptiveTablet: Boolean? = null

    private val heading = TextView(context)
    private val saveLabel = TextView(context)
    private val pageCountLabel = TextView(context)
    private val undoButton: TextView
    private val redoButton: TextView
    private lateinit var brushStyleChip: TextView
    private val pageRail = verticalColumn(context)
    private val railScroll = ScrollView(context)
    private val pageStrip = LinearLayout(context)
    private lateinit var toolRow: LinearLayout
    private val pageSurface = PageSurface(
        context = context,
        renderer = renderer,
        onFinishedStrokes = ::onInkFinished,
        onEraseStrokes = ::onEraseRequested,
        onAddObject = ::onObjectCreated,
        onSelectionChanged = ::onSelectionChanged,
        onSavedStatus = ::setSavedStatus,
    )

    init {
        orientation = VERTICAL
        setBackgroundColor(UiColors.canvas)
        pageSurface.setDocument(initialPage)
        if (initialPage.skippedStrokeCount > 0) {
            setSavedStatus("${initialPage.skippedStrokeCount} damaged stroke(s) could not be restored")
        } else {
            setSavedStatus("Saved locally")
        }

        val topBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12), 0, context.dp(10), 0)
            setBackgroundColor(0xff2f4fbd.toInt())
        }
        val backButton = toolbarButton("‹", "Back to library")
        backButton.setOnClickListener { pageSurface.cancelForNavigation(); onBack() }
        topBar.addView(backButton, LayoutParams(context.dp(42), context.dp(44)))

        val titleColumn = verticalColumn(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(10), 0, context.dp(10), 0)
            isClickable = true
            isFocusable = true
            contentDescription = "Rename notebook ${notebook.title}"
            setOnClickListener { showRenameDialog() }
        }
        heading.text = notebook.title
        heading.textSize = 16f
        heading.setTextColor(Color.WHITE)
        heading.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        heading.maxLines = 1
        heading.ellipsize = android.text.TextUtils.TruncateAt.END
        saveLabel.textSize = 11f
        saveLabel.setTextColor(0xffdce4ff.toInt())
        saveLabel.maxLines = 1
        titleColumn.addView(heading)
        titleColumn.addView(saveLabel)
        topBar.addView(titleColumn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        undoButton = toolbarButton("↶", "Undo")
        redoButton = toolbarButton("↷", "Redo")
        undoButton.setOnClickListener { undo() }
        redoButton.setOnClickListener { redo() }
        topBar.addView(undoButton, LayoutParams(context.dp(42), context.dp(44)))
        topBar.addView(redoButton, LayoutParams(context.dp(42), context.dp(44)).apply { marginStart = context.dp(3) })
        val moreButton = toolbarButton("⋯", "More note actions")
        moreButton.setOnClickListener { showMoreMenu(it) }
        topBar.addView(moreButton, LayoutParams(context.dp(42), context.dp(44)).apply { marginStart = context.dp(3) })
        addView(topBar, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(58)))

        addView(createToolStrip(), LayoutParams(LayoutParams.MATCH_PARENT, context.dp(54)))

        val workspace = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setBackgroundColor(UiColors.canvas)
        }
        railScroll.isFillViewport = true
        railScroll.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        railScroll.addView(
            pageRail,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        workspace.addView(railScroll, LayoutParams(context.dp(88), LayoutParams.MATCH_PARENT))
        workspace.addView(pageSurface, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(workspace, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        pageStrip.orientation = HORIZONTAL
        pageStrip.gravity = Gravity.CENTER
        pageStrip.setPadding(context.dp(10), context.dp(4), context.dp(10), context.dp(4))
        pageStrip.setBackgroundColor(Color.WHITE)
        addView(pageStrip, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(46)))
        updateSelectionControls(emptySet())
        refreshPageList()
        updateHistoryButtons()
        post { updateAdaptiveLayout() }
    }

    private fun createToolStrip(): View {
        val scroller = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setBackgroundColor(0xff385bc9.toInt())
        }
        toolRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(12), context.dp(6), context.dp(12), context.dp(6))
        }
        val row = toolRow
        fun tool(label: String, description: String, selected: Boolean, action: () -> Unit): TextView {
            val button = toolbarChip(label, selected, description)
            button.setOnClickListener { action(); refreshToolSelection(row) }
            row.addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(38)).apply {
                marginEnd = context.dp(7)
            })
            return button
        }
        tool("Pen", "Pressure-sensitive pen", true) { selectedToolLabel = "Pen"; pageSurface.setTool(PageTool.PEN) }
        tool("Highlight", "Highlighter", false) { selectedToolLabel = "Highlight"; pageSurface.setTool(PageTool.HIGHLIGHTER) }
        tool("Erase", "Whole-stroke eraser", false) { selectedToolLabel = "Erase"; pageSurface.setTool(PageTool.ERASER) }
        tool("Lasso", "Select strokes with a lasso", false) { selectedToolLabel = "Lasso"; pageSurface.setTool(PageTool.LASSO) }
        val shapeButton = tool("Shape", "Draw a geometric shape", false) {
            selectedToolLabel = "Shape"
            pageSurface.setTool(PageTool.SHAPE)
        }
        shapeButton.setOnLongClickListener { showShapeMenu(it); true }
        val textButton = toolbarChip("Text", false, "Insert a text box")
        textButton.setOnClickListener { showTextDialog() }
        row.addView(textButton, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(38)).apply { marginEnd = context.dp(7) })

        val divider = View(context).apply { setBackgroundColor(0x77ffffff) }
        row.addView(divider, LayoutParams(context.dp(1), context.dp(26)).apply {
            marginStart = context.dp(3); marginEnd = context.dp(9)
        })
        val palette = listOf(
            0xff25314b.toInt(), 0xff315de6.toInt(), 0xffc44654.toInt(),
            0xff288a65.toInt(), 0xffed9b2e.toInt(),
        )
        palette.forEachIndexed { index, color ->
            val swatch = ColorSwatch(context, color, index == 0)
            swatch.setOnClickListener {
                currentColor = color
                pageSurface.setBrush(colorArgb = color, size = penSize, brushKey = currentBrushKey)
                row.children().filterIsInstance<ColorSwatch>().forEach { it.setSelectedColor(it.color == color) }
            }
            row.addView(swatch, LayoutParams(context.dp(30), context.dp(38)).apply { marginEnd = context.dp(5) })
        }
        brushStyleChip = toolbarChip(brushLabel(currentBrushKey), false, "Choose a pen style")
        brushStyleChip.setOnClickListener { showBrushMenu(it) }
        row.addView(brushStyleChip, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(38)).apply {
            marginStart = context.dp(3); marginEnd = context.dp(7)
        })
        val sizeButton = toolbarChip("Size", false, "Adjust pen size")
        sizeButton.setOnClickListener { showSizeDialog() }
        row.addView(sizeButton, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(38)).apply {
            marginStart = context.dp(3); marginEnd = context.dp(7)
        })
        val fingerButton = toolbarChip("Finger off", false, "Toggle finger writing")
        fingerButton.setOnClickListener {
            isFingerEnabled = !isFingerEnabled
            pageSurface.setFingerInkEnabled(isFingerEnabled)
            fingerButton.text = if (isFingerEnabled) "Finger on" else "Finger off"
            fingerButton.contentDescription = if (isFingerEnabled) "Finger writing enabled" else "Finger writing disabled"
        }
        row.addView(fingerButton, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(38)).apply { marginEnd = context.dp(7) })

        val deleteSelection = toolbarChip("Delete selection", false, "Delete selected strokes").apply {
            visibility = View.GONE
            setOnClickListener { deleteSelection() }
        }
        row.addView(deleteSelection, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(38)))
        selectionDeleteChip = deleteSelection
        scroller.addView(
            row,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        return scroller
    }

    private lateinit var selectionDeleteChip: TextView

    private fun refreshToolSelection(row: LinearLayout) {
        val active = when (pageSurfaceTool()) {
            PageTool.PEN -> "Pen"
            PageTool.HIGHLIGHTER -> "Highlight"
            PageTool.ERASER -> "Erase"
            PageTool.LASSO -> "Lasso"
            PageTool.SHAPE -> "Shape"
        }
        row.children().filterIsInstance<TextView>().forEach { item ->
            if (item.text in listOf("Pen", "Highlight", "Erase", "Lasso", "Shape")) {
                val selected = item.text == active
                item.background = roundedBackground(
                    if (selected) Color.WHITE else 0x335d7cda,
                    context.dp(10).toFloat(),
                )
                item.setTextColor(if (selected) UiColors.inkBlueDark else Color.WHITE)
            }
        }
    }

    private fun pageSurfaceTool(): PageTool = when (selectedToolLabel) {
        "Highlight" -> PageTool.HIGHLIGHTER
        "Erase" -> PageTool.ERASER
        "Lasso" -> PageTool.LASSO
        "Shape" -> PageTool.SHAPE
        else -> PageTool.PEN
    }

    private var selectedToolLabel: String = "Pen"

    private fun toolbarChip(label: String, selected: Boolean, description: String): TextView = TextView(context).apply {
        text = label
        textSize = 12f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (selected) UiColors.inkBlueDark else Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(context.dp(12), 0, context.dp(12), 0)
        background = roundedBackground(if (selected) Color.WHITE else 0x335d7cda, context.dp(10).toFloat())
        contentDescription = description
        isClickable = true
        isFocusable = true
        minimumWidth = context.dp(48)
    }

    private fun toolbarButton(label: String, description: String): TextView = TextView(context).apply {
        text = label
        textSize = if (label.length > 2) 12f else 23f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = roundedBackground(0x335d7cda, context.dp(10).toFloat())
        isClickable = true
        isFocusable = true
        contentDescription = description
    }

    private fun showMoreMenu(anchor: View) {
        val bookmarked = pages.firstOrNull { it.id == currentPage.id }?.isBookmarked == true
        PopupMenu(context, anchor).apply {
            menu.add("Add page")
            menu.add("Add text box")
            menu.add("Draw a shape")
            menu.add("Change paper template")
            menu.add("Duplicate current page")
            menu.add("Bookmark page").isVisible = !bookmarked
            menu.add("Remove page bookmark").isVisible = bookmarked
            menu.add("Delete current page")
            menu.add("Import PDF as a notebook")
            menu.add("Export notebook as PDF")
            menu.add("Share PDF")
            menu.add("Rename notebook")
            setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    "Add page" -> showTemplateDialog()
                    "Add text box" -> showTextDialog()
                    "Draw a shape" -> showShapeMenu(anchor)
                    "Change paper template" -> showPaperTemplateDialog()
                    "Duplicate current page" -> duplicateCurrentPage()
                    "Bookmark page", "Remove page bookmark" -> {
                        val value = item.title.toString() == "Bookmark page"
                        repository.setPageBookmark(currentPage.id, value) { result ->
                            result.onSuccess { refreshPageList(); setSavedStatus(if (value) "Page bookmarked" else "Bookmark removed") }
                                .onFailure { onError(it.message ?: "Could not update this bookmark.") }
                        }
                    }
                    "Delete current page" -> deleteCurrentPage()
                    "Import PDF as a notebook" -> onImportPdf()
                    "Export notebook as PDF" -> onExportPdf(notebook.title)
                    "Share PDF" -> onSharePdf(notebook.title)
                    "Rename notebook" -> showRenameDialog()
                }
                true
            }
            show()
        }
    }

    private fun showShapeMenu(anchor: View) {
        PopupMenu(context, anchor).apply {
            menu.add("Rectangle")
            menu.add("Ellipse")
            menu.add("Line")
            menu.add("Arrow")
            setOnMenuItemClickListener { item ->
                val type = when (item.title.toString()) {
                    "Ellipse" -> "ellipse"
                    "Line" -> "line"
                    "Arrow" -> "arrow"
                    else -> "rect"
                }
                pageSurface.setShapeType(type)
                selectedToolLabel = "Shape"
                pageSurface.setTool(PageTool.SHAPE)
                if (::toolRow.isInitialized) refreshToolSelection(toolRow)
                true
            }
            show()
        }
    }

    private fun showTemplateDialog() {
        showTemplatePicker("Add a page", "Add page", currentPage.template) { template -> createPage(template) }
    }

    private fun showPaperTemplateDialog() {
        if (currentPage.pdfPath != null) {
            onError("Imported PDF pages keep their original paper background.")
            return
        }
        showTemplatePicker("Change paper template", "Apply", currentPage.template) { template ->
            repository.updatePageTemplate(currentPage.id, template) { result ->
                result.onSuccess {
                    currentPage = currentPage.copy(template = template)
                    pageSurface.setDocument(
                        LoadedPage(currentPage, notebook.title, strokes.toList(), objects = pageObjects.toList()),
                    )
                    setSavedStatus("Paper updated")
                    refreshPageList()
                }.onFailure { onError(it.message ?: "Could not change the paper template.") }
            }
        }
    }

    private fun showTemplatePicker(
        title: String,
        positiveLabel: String,
        initialTemplate: String,
        onChoose: (String) -> Unit,
    ) {
        val picker = TemplatePickerView(context, initialTemplate)
        val panel = verticalColumn(context).apply {
            setPadding(context.dp(12), context.dp(4), context.dp(12), 0)
            addView(picker, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(390)))
        }
        AlertDialog.Builder(context)
            .setTitle(title)
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(positiveLabel) { _, _ -> onChoose(picker.selectedTemplate) }
            .show()
    }

    private fun duplicateCurrentPage() {
        setSavedStatus("Duplicating page…")
        repository.duplicatePage(currentPage.id) { result ->
            result.onSuccess { id ->
                refreshPageList(selectAfterRefresh = id)
                setSavedStatus("Page duplicated")
            }.onFailure { onError(it.message ?: "Could not duplicate this page.") }
        }
    }

    private fun deleteCurrentPage() {
        val replacement = pages.firstOrNull { it.id != currentPage.id }
        if (replacement == null) {
            onError("A notebook must keep at least one page.")
            return
        }
        AlertDialog.Builder(context)
            .setTitle("Delete this page?")
            .setMessage("Page ${currentPage.pageNumber} and its ink will be removed. This cannot be undone.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                setSavedStatus("Deleting page…")
                repository.deletePage(currentPage.id) { result ->
                    result.onSuccess {
                        refreshPageList(selectAfterRefresh = replacement.id)
                        setSavedStatus("Page deleted")
                    }.onFailure { onError(it.message ?: "Could not delete this page.") }
                }
            }
            .show()
    }

    private fun showTextDialog() {
        val input = EditText(context).apply {
            hint = "Type something…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle("Add text")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text?.toString()?.trim().orEmpty()
                if (value.isBlank()) {
                    input.error = "Enter some text"
                    return@setOnClickListener
                }
                val x = currentPage.widthPoints * .1f
                val y = currentPage.heightPoints * .12f
                val item = StoredObject(
                    type = "text",
                    position = pageObjects.size,
                    x = x,
                    y = y,
                    width = currentPage.widthPoints * .8f,
                    height = currentPage.heightPoints * .42f,
                    colorArgb = currentColor,
                    payload = value.take(4_000),
                    fontSize = 20f,
                )
                dialog.dismiss()
                onObjectCreated(currentPage.id, item)
            }
        }
        dialog.show()
    }

    private fun createPage(template: String) {
        setSavedStatus("Creating page…")
        repository.addPage(notebook.id, template, currentPage.widthPoints, currentPage.heightPoints) { result ->
            result.onSuccess { id ->
                refreshPageList(selectAfterRefresh = id)
                setSavedStatus("Page added")
            }.onFailure { onError(it.message ?: "Could not add the page.") }
        }
    }

    private fun refreshPageList(selectAfterRefresh: String? = null) {
        repository.pages(notebook.id) { result ->
            result.onSuccess { loaded ->
                pages = loaded
                rebuildPageRail()
                if (selectAfterRefresh != null) selectPage(selectAfterRefresh)
                else updatePageControls()
            }.onFailure { onError(it.message ?: "Could not load page list.") }
        }
    }

    private fun selectPage(id: String) {
        if (id == currentPage.id) {
            updatePageControls()
            return
        }
        pageSurface.cancelForNavigation()
        val token = ++loadGeneration
        setSavedStatus("Opening page…")
        repository.loadPage(id) { result ->
            if (token != loadGeneration) return@loadPage
            result.onSuccess { loaded ->
                currentPage = loaded.page
                val recoveryContent = volatileContentByPage[currentPage.id]
                pageObjects = (recoveryContent?.objects ?: loaded.objects).toMutableList()
                val pending = pendingByPage[currentPage.id].orEmpty()
                val restored = recoveryContent?.strokes
                    ?: (loaded.strokes + pending).distinctBy { it.id }.sortedBy { it.position }
                strokes = restored.toMutableList()
                pageSurface.setDocument(loaded.copy(strokes = restored, objects = pageObjects))
                undoStack.clear()
                redoStack.clear()
                selectedCount = 0
                updateHistoryButtons()
                updatePageControls()
                setSavedStatus(when {
                    loaded.skippedStrokeCount > 0 -> "Some damaged strokes were skipped"
                    recoveryContent != null -> "Showing this session's recovery copy · save pending"
                    else -> "Saved locally"
                })
            }.onFailure { onError(it.message ?: "Could not open that page.") }
        }
    }

    private fun rebuildPageRail() {
        pageRail.removeAllViews()
        pageRail.setPadding(context.dp(8), context.dp(12), context.dp(8), context.dp(12))
        pages.forEach { page ->
            val selected = page.id == currentPage.id
            val thumb = TextView(context).apply {
                text = "${page.pageNumber}"
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(if (selected) UiColors.inkBlue else UiColors.muted)
                background = roundedBackground(
                    if (selected) UiColors.accentSoft else Color.WHITE,
                    context.dp(9).toFloat(),
                    if (selected) UiColors.inkBlue else UiColors.line,
                    context.dp(1),
                )
                isClickable = true
                isFocusable = true
                contentDescription = "Open page ${page.pageNumber}, ${PageTemplates.label(page.template)}"
                setOnClickListener { selectPage(page.id) }
            }
            pageRail.addView(thumb, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(48)).apply {
                bottomMargin = context.dp(8)
            })
        }
        updatePageControls()
    }

    private fun updatePageControls() {
        val currentIndex = pages.indexOfFirst { it.id == currentPage.id }
        val pageCount = pages.size.coerceAtLeast(1)
        val safeIndex = if (currentIndex >= 0) currentIndex else (currentPage.pageNumber - 1).coerceIn(0, pageCount - 1)
        pageCountLabel.text = "Page ${safeIndex + 1} of $pageCount"
        heading.text = notebook.title
        rebuildMobilePageStrip(safeIndex, pageCount)
        if (pages.isNotEmpty()) rebuildPageRailSelection()
    }

    private fun rebuildPageRailSelection() {
        pages.forEachIndexed { index, page ->
            (pageRail.getChildAt(index) as? TextView)?.apply {
                val selected = page.id == currentPage.id
                setTextColor(if (selected) UiColors.inkBlue else UiColors.muted)
                background = roundedBackground(
                    if (selected) UiColors.accentSoft else Color.WHITE,
                    context.dp(9).toFloat(),
                    if (selected) UiColors.inkBlue else UiColors.line,
                    context.dp(1),
                )
            }
        }
    }

    private fun rebuildMobilePageStrip(index: Int, count: Int) {
        pageStrip.removeAllViews()
        val previous = actionButton(context, "‹", compact = true).apply {
            contentDescription = "Previous page"
            isEnabled = index > 0
            setOnClickListener { if (index > 0) selectPage(pages[index - 1].id) }
        }
        val next = actionButton(context, "›", compact = true).apply {
            contentDescription = "Next page"
            isEnabled = index < count - 1
            setOnClickListener { if (index < pages.size - 1) selectPage(pages[index + 1].id) }
        }
        pageStrip.addView(previous, LayoutParams(context.dp(44), context.dp(36)))
        pageCountLabel.text = "Page ${index + 1} of $count"
        pageCountLabel.setTextColor(UiColors.muted)
        pageCountLabel.textSize = 13f
        pageStrip.addView(pageCountLabel, LayoutParams(context.dp(132), LayoutParams.MATCH_PARENT))
        pageStrip.addView(next, LayoutParams(context.dp(44), context.dp(36)))
        val add = actionButton(context, "+", primary = true, compact = true).apply {
            contentDescription = "Add page"
            setOnClickListener { showTemplateDialog() }
        }
        pageStrip.addView(add, LayoutParams(context.dp(42), context.dp(36)).apply { marginStart = context.dp(12) })
    }

    private fun updateAdaptiveLayout() {
        val tablet = width / resources.displayMetrics.density >= 760f
        if (width <= 0) return
        if (tablet == lastAdaptiveTablet) return
        lastAdaptiveTablet = tablet
        railScroll.visibility = if (tablet) View.VISIBLE else View.GONE
        pageStrip.visibility = if (tablet) View.GONE else View.VISIBLE
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { updateAdaptiveLayout() }
    }

    private fun onInkFinished(pageId: String, finished: List<StoredStroke>) {
        if (finished.isEmpty()) return
        if (pageId == currentPage.id) {
            rememberSnapshot()
            strokes.addAll(finished)
            pageSurface.updateStrokes(strokes)
            updateHistoryButtons()
        }

        val recoveryContent = volatileContentByPage[pageId]
        if (recoveryContent != null) {
            val replacement = PageContent(
                strokes = (recoveryContent.strokes + finished).distinctBy { it.id }.sortedBy { it.position },
                objects = recoveryContent.objects,
            )
            if (pageId == currentPage.id) {
                strokes = replacement.strokes.toMutableList()
                pageObjects = replacement.objects.toMutableList()
                pageSurface.updateStrokes(strokes)
                pageSurface.updateObjects(pageObjects)
            }
            persistFullContent(pageId, replacement, "This stroke could not be saved")
            return
        }

        pendingByPage.getOrPut(pageId) { mutableListOf() }.addAll(finished)
        unpersistedByPage.getOrPut(pageId) { mutableMapOf() }.putAll(finished.associateBy { it.id })
        if (pageId == currentPage.id) setSavedStatus("Saving…")
        repository.appendStrokes(pageId, finished) { result ->
            result.onSuccess {
                unpersistedByPage[pageId]?.let { unpersisted ->
                    finished.forEach { unpersisted.remove(it.id) }
                    if (unpersisted.isEmpty()) unpersistedByPage.remove(pageId)
                }
                pendingByPage[pageId]?.removeAll { pending -> finished.any { it.id == pending.id } }
                if (pendingByPage[pageId].isNullOrEmpty()) pendingByPage.remove(pageId)
                if (pageId == currentPage.id && volatileContentByPage[pageId] == null) setSavedStatus("Saved locally")
            }.onFailure {
                val stillUnpersisted = unpersistedByPage[pageId]?.keys?.any { id -> finished.any { it.id == id } } == true
                if (stillUnpersisted) {
                    if (pageId == currentPage.id) setSavedStatus("Save failed · note is still open")
                    onError("This stroke could not be saved: ${it.message ?: "storage error"}")
                }
            }
        }
    }

    private fun onEraseRequested(pageId: String, ids: Set<String>) {
        if (pageId != currentPage.id || ids.isEmpty()) return
        rememberSnapshot()
        strokes.removeAll { it.id in ids }
        pendingByPage[pageId]?.removeAll { it.id in ids }
        if (pendingByPage[pageId].isNullOrEmpty()) pendingByPage.remove(pageId)
        unpersistedByPage[pageId]?.let { unpersisted ->
            ids.forEach { unpersisted.remove(it) }
            if (unpersisted.isEmpty()) unpersistedByPage.remove(pageId)
        }
        pageSurface.updateStrokes(strokes)
        pageSurface.clearSelection()
        updateHistoryButtons()
        val content = pageContentSnapshot()
        val hadRecovery = volatileContentByPage.containsKey(pageId)
        if (hadRecovery) {
            persistFullContent(pageId, content, "The erasure could not be saved")
            return
        }

        volatileContentByPage[pageId] = content
        setSavedStatus("Saving…")
        repository.deleteStrokes(pageId, ids) { result ->
            result.onSuccess {
                if (volatileContentByPage[pageId] === content) {
                    volatileContentByPage.remove(pageId)
                    if (pageId == currentPage.id) setSavedStatus("Saved locally")
                }
            }.onFailure {
                if (volatileContentByPage[pageId] === content) {
                    if (pageId == currentPage.id) setSavedStatus("Save failed · note is still open")
                    onError("The erasure could not be saved: ${it.message ?: "storage error"}")
                }
            }
        }
    }

    private fun onObjectCreated(pageId: String, item: StoredObject) {
        if (pageId != currentPage.id) return
        rememberSnapshot()
        pageObjects.add(item)
        pageSurface.updateObjects(pageObjects)
        updateHistoryButtons()
        val content = pageContentSnapshot()
        if (volatileContentByPage.containsKey(pageId)) {
            persistFullContent(pageId, content, "This object could not be saved")
            return
        }

        volatileContentByPage[pageId] = content
        setSavedStatus("Saving…")
        repository.addObjects(pageId, listOf(item)) { result ->
            result.onSuccess {
                if (volatileContentByPage[pageId] === content) {
                    volatileContentByPage.remove(pageId)
                    if (pageId == currentPage.id) setSavedStatus("Saved locally")
                }
            }.onFailure {
                if (volatileContentByPage[pageId] === content) {
                    if (pageId == currentPage.id) setSavedStatus("Save failed · note is still open")
                    onError("This object could not be saved: ${it.message ?: "storage error"}")
                }
            }
        }
    }

    private fun persistFullContent(pageId: String, content: PageContent, failureLabel: String) {
        val frozen = PageContent(content.strokes.toList(), content.objects.toList())
        volatileContentByPage[pageId] = frozen
        if (pageId == currentPage.id) setSavedStatus("Saving…")
        repository.replacePageContent(pageId, frozen) { result ->
            result.onSuccess {
                if (volatileContentByPage[pageId] === frozen) {
                    volatileContentByPage.remove(pageId)
                    pendingByPage.remove(pageId)
                    unpersistedByPage.remove(pageId)
                    if (pageId == currentPage.id) setSavedStatus("Saved locally")
                }
            }.onFailure {
                if (volatileContentByPage[pageId] === frozen) {
                    if (pageId == currentPage.id) setSavedStatus("Save failed · recovery copy kept in this session")
                    onError("$failureLabel: ${it.message ?: "storage error"}")
                }
            }
        }
    }

    private fun onSelectionChanged(ids: Set<String>) {
        selectedCount = ids.size
        updateSelectionControls(ids)
    }

    private fun updateSelectionControls(ids: Set<String>) {
        if (!::selectionDeleteChip.isInitialized) return
        selectionDeleteChip.visibility = if (ids.isEmpty()) View.GONE else View.VISIBLE
        selectionDeleteChip.text = "Delete selection (${ids.size})"
    }

    private fun deleteSelection() {
        val ids = pageSurface.selectedStrokeIds()
        if (ids.isNotEmpty()) onEraseRequested(currentPage.id, ids)
    }

    private fun pageContentSnapshot() = PageContent(strokes.toList(), pageObjects.toList())

    private fun rememberSnapshot() {
        undoStack.addLast(pageContentSnapshot())
        while (undoStack.size > MAX_HISTORY) undoStack.removeFirst()
        redoStack.clear()
    }

    private fun undo() {
        if (undoStack.isEmpty()) return
        redoStack.addLast(pageContentSnapshot())
        val snapshot = undoStack.removeLast()
        strokes = snapshot.strokes.toMutableList()
        pageObjects = snapshot.objects.toMutableList()
        pageSurface.updateStrokes(strokes)
        pageSurface.updateObjects(pageObjects)
        pageSurface.clearSelection()
        persistHistorySnapshot()
        updateHistoryButtons()
    }

    private fun redo() {
        if (redoStack.isEmpty()) return
        undoStack.addLast(pageContentSnapshot())
        val snapshot = redoStack.removeLast()
        strokes = snapshot.strokes.toMutableList()
        pageObjects = snapshot.objects.toMutableList()
        pageSurface.updateStrokes(strokes)
        pageSurface.updateObjects(pageObjects)
        pageSurface.clearSelection()
        persistHistorySnapshot()
        updateHistoryButtons()
    }

    private fun persistHistorySnapshot() {
        persistFullContent(currentPage.id, pageContentSnapshot(), "Undo/redo could not be saved")
    }

    private fun updateHistoryButtons() {
        undoButton.alpha = if (undoStack.isEmpty()) 0.5f else 1f
        redoButton.alpha = if (redoStack.isEmpty()) 0.5f else 1f
        undoButton.isEnabled = undoStack.isNotEmpty()
        redoButton.isEnabled = redoStack.isNotEmpty()
        undoButton.contentDescription = if (undoStack.isEmpty()) "Undo unavailable" else "Undo last edit"
        redoButton.contentDescription = if (redoStack.isEmpty()) "Redo unavailable" else "Redo last edit"
    }

    private fun brushLabel(key: String): String = when (key) {
        InkBrushes.BALLPOINT -> "Ballpoint"
        InkBrushes.BRUSH_PEN -> "Brush pen"
        InkBrushes.PENCIL -> "Pencil"
        InkBrushes.DASHED -> "Dashed"
        else -> "Pen"
    }

    private fun showBrushMenu(anchor: View) {
        val choices = listOf(
            "Pressure pen" to InkBrushes.PEN,
            "Ballpoint marker" to InkBrushes.BALLPOINT,
            "Brush pen" to InkBrushes.BRUSH_PEN,
            "Pencil" to InkBrushes.PENCIL,
            "Dashed line" to InkBrushes.DASHED,
        )
        PopupMenu(context, anchor).apply {
            choices.forEach { (label, _) -> menu.add(label) }
            setOnMenuItemClickListener { item ->
                currentBrushKey = choices.first { it.first == item.title.toString() }.second
                brushStyleChip.text = brushLabel(currentBrushKey)
                pageSurface.setBrush(currentColor, penSize, currentBrushKey)
                true
            }
            show()
        }
    }

    private fun showSizeDialog() {
        val content = verticalColumn(context).apply { setPadding(context.dp(20), context.dp(4), context.dp(20), 0) }
        val label = bodyText(context, "${"%.1f".format(penSize)} pt", 14f)
        val seek = SeekBar(context).apply {
            max = 70
            progress = ((penSize - 0.5f) * 4f).toInt().coerceIn(0, max)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    penSize = 0.5f + progress / 4f
                    label.text = "${"%.1f".format(penSize)} pt"
                    pageSurface.setBrush(currentColor, penSize)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        content.addView(label, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(32)))
        content.addView(seek, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(50)))
        AlertDialog.Builder(context)
            .setTitle("Pen size")
            .setView(content)
            .setNegativeButton("Done", null)
            .show()
    }

    private fun showRenameDialog() {
        val input = EditText(context).apply {
            setText(notebook.title)
            setSelection(text.length)
            hint = "Notebook name"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(context.dp(20), context.dp(12), context.dp(20), context.dp(12))
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle("Rename notebook")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    input.error = "Enter a name"
                    return@setOnClickListener
                }
                repository.renameNotebook(notebook.id, name) { result ->
                    result.onSuccess {
                        notebook = notebook.copy(title = name, updatedAt = System.currentTimeMillis())
                        heading.text = name
                        dialog.dismiss()
                    }.onFailure { onError(it.message ?: "Could not rename the notebook.") }
                }
            }
        }
        dialog.show()
    }

    fun dispose() = pageSurface.dispose()

    private fun setSavedStatus(value: String) {
        saveLabel.text = value
    }

    private companion object {
        const val MAX_HISTORY = 80
    }
}

private fun LinearLayout.children(): List<View> = (0 until childCount).map { getChildAt(it) }

private class ColorSwatch(
    context: Context,
    val color: Int,
    selected: Boolean,
) : TextView(context) {
    private var selectedColor = selected

    init {
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        contentDescription = "Ink color"
        setPadding(context.dp(5), context.dp(5), context.dp(5), context.dp(5))
        setSelectedColor(selected)
    }

    fun setSelectedColor(selected: Boolean) {
        selectedColor = selected
        val outer = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
            if (selected) setStroke(context.dp(2), Color.WHITE)
        }
        val inner = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
        }
        val layers = android.graphics.drawable.LayerDrawable(arrayOf(outer, inner))
        val inset = if (selected) context.dp(4) else context.dp(6)
        layers.setLayerInset(1, inset, inset, inset, inset)
        background = layers
        isSelected = selectedColor
    }
}
