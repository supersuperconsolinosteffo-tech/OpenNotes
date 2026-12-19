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
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.opennotes.app.data.LibraryCollection
import com.opennotes.app.data.LoadedPage
import com.opennotes.app.data.NotebookRepository
import com.opennotes.app.data.NotebookSummary
import com.opennotes.app.data.PageObjectRenderer
import com.opennotes.app.data.PageTemplates
import com.opennotes.app.data.PaperTemplateRenderer
import com.opennotes.app.data.PdfFiles
import java.util.concurrent.Executors
import kotlin.math.min

private val LibraryInk = Color.rgb(94, 165, 255)
private val LibraryBackground = Color.rgb(29, 28, 30)
private val LibrarySidebar = Color.rgb(39, 38, 40)
private val LibraryCard = Color.rgb(45, 44, 47)
private val LibraryMuted = Color.rgb(169, 167, 171)

class LibraryScreen(
    context: Context,
    private val repository: NotebookRepository,
    private val renderer: CanvasStrokeRenderer,
    private val onCreate: () -> Unit,
    private val onImportPdf: () -> Unit,
    private val onOpen: (NotebookSummary) -> Unit,
    private val onRename: (NotebookSummary) -> Unit,
    private val onExport: (NotebookSummary) -> Unit,
    private val onSettings: () -> Unit,
    private val onError: (String) -> Unit,
) : LinearLayout(context) {
    private val contentColumn = LinearLayout(context)
    private lateinit var sidebarView: LinearLayout
    private val collapsedSidebar = resources.configuration.screenWidthDp < 720
    private val grid: GridView
    private val emptyState = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        visibility = View.GONE
        setPadding(context.dp(24), context.dp(24), context.dp(24), context.dp(24))
    }
    private val search = EditText(context)
    private val sectionTitle = TextView(context)
    private val countLabel = TextView(context)
    private val sortButton: TextView
    private val displayButton: TextView
    private var collection = LibraryCollection.DOCUMENTS
    private var collectionRequestGeneration = 0
    private var collectionItems: List<NotebookSummary> = emptyList()
    private var visibleItems: List<NotebookSummary> = emptyList()
    private var libraryError: String? = null
    private var searchText = ""
    private var sortByTitle = false
    private var listMode = false
    private var columns = 4
    private val adapter = NotebookAdapter(context)

    init {
        orientation = HORIZONTAL
        setBackgroundColor(LibraryBackground)
        buildSidebar()

        contentColumn.orientation = VERTICAL
        contentColumn.setPadding(context.dp(30), context.dp(18), context.dp(28), context.dp(16))
        contentColumn.setBackgroundColor(LibraryBackground)
        addView(contentColumn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val headingColumn = LinearLayout(context).apply { orientation = VERTICAL }
        sectionTitle.text = "Documents"
        sectionTitle.textSize = 27f
        sectionTitle.setTextColor(Color.WHITE)
        sectionTitle.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        headingColumn.addView(sectionTitle)
        countLabel.textSize = 12f
        countLabel.setTextColor(LibraryMuted)
        headingColumn.addView(countLabel)
        header.addView(headingColumn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val newButton = libraryButton("＋  New", primary = true).apply { setOnClickListener { showNewMenu(it) } }
        val importButton = libraryButton("Import PDF").apply { setOnClickListener { onImportPdf() } }
        val settingsButton = libraryButton("⚙").apply {
            contentDescription = "Settings"
            minWidth = context.dp(44)
            setOnClickListener { onSettings() }
        }
        header.addView(newButton, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(42)).apply { marginEnd = context.dp(8) })
        header.addView(importButton, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(42)).apply { marginEnd = context.dp(8) })
        header.addView(settingsButton, LayoutParams(context.dp(46), context.dp(42)))
        contentColumn.addView(header, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(62)))

        val controls = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        search.hint = "Search notebooks"
        search.textSize = 14f
        search.setTextColor(Color.WHITE)
        search.setHintTextColor(0xff9e9ca0.toInt())
        search.setSingleLine(true)
        search.setPadding(context.dp(16), 0, context.dp(16), 0)
        search.background = roundedBackground(0xff333235.toInt(), context.dp(12).toFloat())
        search.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchText = s?.toString()?.trim().orEmpty()
                filterItems()
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        controls.addView(search, LayoutParams(0, context.dp(44), 1f))
        sortButton = controlChip("Date")
        sortButton.setOnClickListener { showSortMenu(it) }
        displayButton = controlChip("▦")
        displayButton.contentDescription = "Toggle grid or list view"
        displayButton.setOnClickListener {
            listMode = !listMode
            displayButton.text = if (listMode) "▤" else "▦"
            updateGridColumns()
        }
        controls.addView(sortButton, LayoutParams(context.dp(82), context.dp(40)).apply { marginStart = context.dp(10) })
        controls.addView(displayButton, LayoutParams(context.dp(46), context.dp(40)).apply { marginStart = context.dp(8) })
        contentColumn.addView(controls, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(50)).apply {
            topMargin = context.dp(18)
            bottomMargin = context.dp(12)
        })

        grid = GridView(context).apply {
            adapter = this@LibraryScreen.adapter
            setBackgroundColor(LibraryBackground)
            horizontalSpacing = context.dp(16)
            verticalSpacing = context.dp(18)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            gravity = Gravity.TOP
            clipToPadding = false
            setPadding(0, context.dp(6), 0, context.dp(12))
            isVerticalScrollBarEnabled = true
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
        }
        val body = FrameLayout(context)
        body.addView(grid, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        body.addView(emptyState, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        contentColumn.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        updateGridColumns()
        refresh()
    }

    private fun buildSidebar() {
        sidebarView = LinearLayout(context).apply {
            orientation = VERTICAL
            setBackgroundColor(LibrarySidebar)
            val horizontalPadding = if (collapsedSidebar) 6 else 12
            setPadding(context.dp(horizontalPadding), context.dp(18), context.dp(horizontalPadding), context.dp(14))
        }
        val sidebar = sidebarView
        val brand = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(2), context.dp(4), context.dp(2), context.dp(24))
        }
        brand.addView(BrandMark(context), LayoutParams(context.dp(38), context.dp(38)))
        val brandText = TextView(context).apply {
            text = "OpenNotes"
            textSize = 20f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(10), 0, 0, 0)
            visibility = if (collapsedSidebar) View.GONE else View.VISIBLE
        }
        brand.gravity = if (collapsedSidebar) Gravity.CENTER else Gravity.CENTER_VERTICAL
        brand.addView(brandText)
        sidebar.addView(brand, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(54)).apply { bottomMargin = context.dp(14) })

        val navDocuments = navItem("▣", "Documents", LibraryCollection.DOCUMENTS)
        val navFavorites = navItem("☆", "Favorites", LibraryCollection.FAVORITES)
        val navTrash = navItem("▤", "Trash", LibraryCollection.TRASH)
        sidebar.addView(navDocuments, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(46)))
        sidebar.addView(navFavorites, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(46)).apply { topMargin = context.dp(5) })
        sidebar.addView(navTrash, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(46)).apply { topMargin = context.dp(5) })

        val spacer = View(context)
        sidebar.addView(spacer, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        if (!collapsedSidebar) {
            sidebar.addView(TextView(context).apply {
                text = "●  Saved on this device\n   Works offline"
                textSize = 11f
                setTextColor(LibraryMuted)
                setPadding(context.dp(10), context.dp(12), context.dp(8), context.dp(8))
            })
        }
        addView(sidebar, LayoutParams(context.dp(if (collapsedSidebar) 64 else 224), LayoutParams.MATCH_PARENT))
    }

    private fun navItem(icon: String, label: String, target: LibraryCollection): TextView = TextView(context).apply {
        text = if (collapsedSidebar) icon else "$icon   $label"
        textSize = if (collapsedSidebar) 19f else 14f
        setTextColor(Color.WHITE)
        gravity = if (collapsedSidebar) Gravity.CENTER else Gravity.CENTER_VERTICAL
        setPadding(if (collapsedSidebar) 0 else context.dp(14), 0, if (collapsedSidebar) 0 else context.dp(10), 0)
        contentDescription = label
        isClickable = true
        isFocusable = true
        setOnClickListener {
            if (collection != target) {
                collection = target
                search.setText("")
                sectionTitle.text = when (target) {
                    LibraryCollection.DOCUMENTS -> "Documents"
                    LibraryCollection.FAVORITES -> "Favorites"
                    LibraryCollection.TRASH -> "Trash"
                }
                updateSidebarSelection()
                collectionItems = emptyList()
                libraryError = null
                filterItems()
                refresh()
            }
        }
        tag = target
        background = roundedBackground(if (collection == target) 0xff283d69.toInt() else Color.TRANSPARENT, context.dp(11).toFloat())
    }

    private fun updateSidebarSelection() {
        val sidebar = if (::sidebarView.isInitialized) sidebarView else return
        fun visit(group: ViewGroup) {
            for (index in 0 until group.childCount) {
                val child = group.getChildAt(index)
                if (child is TextView && child.tag is LibraryCollection) {
                    val selected = child.tag == collection
                    child.background = roundedBackground(if (selected) 0xff283d69.toInt() else Color.TRANSPARENT, context.dp(11).toFloat())
                    child.setTextColor(Color.WHITE)
                } else if (child is ViewGroup) visit(child)
            }
        }
        visit(sidebar)
    }

    private fun showNewMenu(anchor: View) {
        PopupMenu(context, anchor).apply {
            menu.add("Notebook")
            menu.add("Import PDF")
            setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    "Notebook" -> onCreate()
                    "Import PDF" -> onImportPdf()
                }
                true
            }
            show()
        }
    }

    private fun showSortMenu(anchor: View) {
        PopupMenu(context, anchor).apply {
            menu.add("Date modified")
            menu.add("Title")
            setOnMenuItemClickListener { item ->
                sortByTitle = item.title.toString() == "Title"
                sortButton.text = if (sortByTitle) "Title" else "Date"
                filterItems()
                true
            }
            show()
        }
    }

    private fun updateGridColumns() {
        val density = resources.displayMetrics.density
        val measuredDp = (contentColumn.width / density).toInt()
        val availableDp = if (measuredDp > 0) measuredDp else {
            resources.configuration.screenWidthDp - if (collapsedSidebar) 64 else 224
        }
        columns = when {
            listMode -> 1
            availableDp >= 1_450 -> 5
            availableDp >= 1_180 -> 4
            availableDp >= 850 -> 3
            availableDp >= 590 -> 2
            else -> 1
        }
        grid.numColumns = columns
        val availablePx = if (grid.width > 0) {
            grid.width - grid.paddingLeft - grid.paddingRight - grid.horizontalSpacing * (columns - 1)
        } else {
            context.dp(availableDp.coerceAtLeast(180))
        }
        grid.columnWidth = (availablePx / columns).coerceAtLeast(context.dp(180))
        if (collectionItems.isNotEmpty()) filterItems()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { updateGridColumns() }
    }

    fun refresh() {
        val requestedCollection = collection
        val generation = ++collectionRequestGeneration
        repository.listNotebooks(requestedCollection) { result ->
            if (generation != collectionRequestGeneration || requestedCollection != collection) return@listNotebooks
            result.onSuccess {
                collectionItems = it
                libraryError = null
                filterItems()
            }.onFailure { failure ->
                collectionItems = emptyList()
                libraryError = failure.message ?: "Your library could not be opened. Please retry."
                filterItems()
            }
        }
    }

    private fun filterItems() {
        val error = libraryError
        val filtered = collectionItems.filter { it.title.contains(searchText, ignoreCase = true) }
        visibleItems = if (sortByTitle) filtered.sortedBy { it.title.lowercase() } else filtered.sortedByDescending { it.updatedAt }
        countLabel.text = when {
            error != null -> "Library unavailable"
            visibleItems.size == 1 -> "1 notebook"
            else -> "${visibleItems.size} notebooks"
        }
        adapter.notifyDataSetChanged()
        if (visibleItems.isEmpty()) {
            emptyState.removeAllViews()
            val title = when {
                error != null -> "Library unavailable"
                collection == LibraryCollection.TRASH -> "Trash is empty"
                searchText.isNotBlank() -> "No matches"
                collection == LibraryCollection.FAVORITES -> "No favorites yet"
                else -> "A fresh page is waiting"
            }
            val subtitle = when {
                error != null -> error
                collection == LibraryCollection.TRASH -> "Deleted notebooks will be kept here until you restore or remove them."
                searchText.isNotBlank() -> "Try another title or create a new notebook."
                collection == LibraryCollection.FAVORITES -> "Star a notebook to keep it close at hand."
                else -> "Start with a blank page or bring in a PDF."
            }
            emptyState.addView(TextView(context).apply {
                text = title
                textSize = 20f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            })
            emptyState.addView(TextView(context).apply {
                text = subtitle
                textSize = 13f
                setTextColor(LibraryMuted)
                gravity = Gravity.CENTER
                setPadding(0, context.dp(10), 0, context.dp(16))
            })
            if (error != null) {
                emptyState.addView(libraryButton("Retry", primary = true).apply { setOnClickListener { refresh() } })
            } else if (collection == LibraryCollection.DOCUMENTS && searchText.isBlank()) {
                emptyState.addView(libraryButton("＋  Create a notebook", primary = true).apply { setOnClickListener { onCreate() } })
                emptyState.addView(libraryButton("Import PDF").apply { setOnClickListener { onImportPdf() } })
            }
            emptyState.visibility = View.VISIBLE
            grid.visibility = View.INVISIBLE
        } else {
            emptyState.visibility = View.GONE
            grid.visibility = View.VISIBLE
        }
    }

    private fun libraryButton(label: String, primary: Boolean = false): TextView = TextView(context).apply {
        text = label
        textSize = 13f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(if (primary) Color.WHITE else Color.WHITE)
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        setPadding(context.dp(15), 0, context.dp(15), 0)
        background = roundedBackground(if (primary) LibraryInk else 0xff373639.toInt(), context.dp(11).toFloat())
    }

    private fun controlChip(label: String): TextView = libraryButton(label).apply {
        textSize = 12f
    }

    private inner class NotebookAdapter(private val context: Context) : BaseAdapter() {
        override fun getCount(): Int = visibleItems.size
        override fun getItem(position: Int): NotebookSummary = visibleItems[position]
        override fun getItemId(position: Int): Long = getItem(position).id.hashCode().toLong()
        override fun hasStableIds(): Boolean = false

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val notebook = getItem(position)
            return NotebookCard(
                context = context,
                repository = repository,
                notebook = notebook,
                renderer = renderer,
                collection = collection,
                compact = listMode,
                onOpen = onOpen,
                onRename = onRename,
                onExport = onExport,
                onRefresh = ::refresh,
                onError = onError,
            ).also { card ->
                repository.loadPage(notebook.firstPageId) { result -> result.onSuccess(card::showPreview) }
            }
        }
    }
}

private class NotebookCard(
    context: Context,
    private val repository: NotebookRepository,
    private val notebook: NotebookSummary,
    renderer: CanvasStrokeRenderer,
    private val collection: LibraryCollection,
    private val compact: Boolean,
    private val onOpen: (NotebookSummary) -> Unit,
    private val onRename: (NotebookSummary) -> Unit,
    private val onExport: (NotebookSummary) -> Unit,
    private val onRefresh: () -> Unit,
    private val onError: (String) -> Unit,
) : LinearLayout(context) {
    private val preview = PaperThumbnail(context, renderer)
    private val moreButton: TextView

    init {
        orientation = if (compact) HORIZONTAL else VERTICAL
        background = roundedBackground(LibraryCard, context.dp(14).toFloat())
        clipToOutline = true
        isClickable = true
        isFocusable = true
        contentDescription = "Open ${notebook.title}, ${notebook.pageCount} pages"
        setOnClickListener { if (collection != LibraryCollection.TRASH) onOpen(notebook) }

        val coverArea = FrameLayout(context).apply { setBackgroundColor(0xff252427.toInt()) }
        coverArea.addView(preview, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, if (compact) context.dp(122) else context.dp(154)))
        val favorite = TextView(context).apply {
            text = if (notebook.isFavorite) "★" else "☆"
            textSize = 21f
            gravity = Gravity.CENTER
            setTextColor(if (notebook.isFavorite) 0xffffcb5e.toInt() else 0xff646268.toInt())
            background = roundedBackground(0xddffffff.toInt(), context.dp(18).toFloat())
            contentDescription = if (notebook.isFavorite) "Remove from Favorites" else "Add to Favorites"
            isClickable = true
            isFocusable = true
            setOnClickListener {
                repository.setFavorite(notebook.id, !notebook.isFavorite) { result ->
                    result.onSuccess { onRefresh() }.onFailure { onError(it.message ?: "Could not update favorite.") }
                }
            }
        }
        favorite.visibility = if (collection == LibraryCollection.TRASH) View.GONE else View.VISIBLE
        coverArea.addView(favorite, FrameLayout.LayoutParams(context.dp(38), context.dp(38), Gravity.TOP or Gravity.END).apply {
            topMargin = context.dp(9); rightMargin = context.dp(9)
        })
        moreButton = TextView(context).apply {
            text = "⋯"
            textSize = 21f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = roundedBackground(0xee29282b.toInt(), context.dp(16).toFloat())
            contentDescription = "More actions for ${notebook.title}"
            isClickable = true
            isFocusable = true
            setOnClickListener { showActions(this) }
        }
        coverArea.addView(moreButton, FrameLayout.LayoutParams(context.dp(36), context.dp(34), Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = context.dp(8); rightMargin = context.dp(9)
        })
        addView(coverArea, LayoutParams(if (compact) context.dp(166) else LayoutParams.MATCH_PARENT, if (compact) context.dp(122) else context.dp(154)))

        val info = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(13), context.dp(9), context.dp(12), context.dp(12))
        }
        info.addView(TextView(context).apply {
            text = notebook.title
            textSize = 14f
            setTextColor(Color.WHITE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val relativeTime = DateUtils.getRelativeTimeSpanString(
            notebook.updatedAt,
            System.currentTimeMillis(),
            DateUtils.MINUTE_IN_MILLIS,
        ).toString()
        info.addView(TextView(context).apply {
            text = "${notebook.pageCount} pages  ·  $relativeTime"
            textSize = 11f
            setTextColor(LibraryMuted)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, context.dp(4), 0, 0)
        })
        if (compact) addView(info, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        else addView(info, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun showActions(anchor: View) {
        PopupMenu(context, anchor).apply {
            if (collection == LibraryCollection.TRASH) {
                menu.add("Restore")
                menu.add("Delete permanently")
            } else {
                menu.add(if (notebook.isFavorite) "Remove from Favorites" else "Add to Favorites")
                menu.add("Rename")
                menu.add("Duplicate")
                menu.add("Export PDF")
                menu.add("Move to Trash")
            }
            setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    "Restore" -> repository.restoreNotebook(notebook.id) { result ->
                        result.onSuccess { onRefresh() }.onFailure { onError(it.message ?: "Could not restore notebook.") }
                    }
                    "Delete permanently" -> android.app.AlertDialog.Builder(context)
                        .setTitle("Delete permanently?")
                        .setMessage("This notebook and its local pages will be removed. This cannot be undone.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Delete") { _, _ ->
                            repository.permanentlyDeleteNotebook(notebook.id) { result ->
                                result.onSuccess { onRefresh() }.onFailure { onError(it.message ?: "Could not delete notebook.") }
                            }
                        }.show()
                    "Rename" -> onRename(notebook)
                    "Duplicate" -> repository.duplicateNotebook(notebook.id) { result ->
                        result.onSuccess { onRefresh() }.onFailure { onError(it.message ?: "Could not duplicate notebook.") }
                    }
                    "Export PDF" -> onExport(notebook)
                    "Move to Trash" -> repository.moveNotebookToTrash(notebook.id) { result ->
                        result.onSuccess { onRefresh() }.onFailure { onError(it.message ?: "Could not move notebook to Trash.") }
                    }
                    "Remove from Favorites", "Add to Favorites" -> repository.setFavorite(notebook.id, !notebook.isFavorite) { result ->
                        result.onSuccess { onRefresh() }.onFailure { onError(it.message ?: "Could not update favorite.") }
                    }
                }
                true
            }
            show()
        }
    }

    fun showPreview(page: LoadedPage) = preview.show(page)
}

private class PaperThumbnail(
    context: Context,
    private val renderer: CanvasStrokeRenderer,
) : View(context) {
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffc3c5c9.toInt() }
    private var loadedPage: LoadedPage? = null
    private var pdfBitmap: Bitmap? = null
    private var imageToken = 0

    init { setBackgroundColor(0xff252427.toInt()) }

    fun show(page: LoadedPage) {
        loadedPage = page
        val token = ++imageToken
        setPdfBitmap(null)
        if (page.page.pdfPath != null) {
            PdfPreviewExecutor.executor.execute {
                val bitmap = try { PdfFiles.renderBackground(context.applicationContext, page.page, maxEdgePx = 900) }
                catch (_: Exception) { null }
                post {
                    if (token == imageToken && loadedPage?.page?.id == page.page.id) setPdfBitmap(bitmap)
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
        val margin = context.dp(18).toFloat()
        val scale = min((width - margin * 2) / pageWidth, (height - margin * 2) / pageHeight)
        if (scale <= 0f) return
        val paperWidth = pageWidth * scale
        val paperHeight = pageHeight * scale
        val left = (width - paperWidth) / 2f
        val top = (height - paperHeight) / 2f
        canvas.drawRoundRect(left + 2f, top + 3f, left + paperWidth + 2f, top + paperHeight + 3f, context.dp(3).toFloat(), context.dp(3).toFloat(), shadowPaint)
        val transform = Matrix().apply {
            setValues(floatArrayOf(scale, 0f, left, 0f, scale, top, 0f, 0f, 1f))
        }
        canvas.save()
        canvas.concat(transform)
        val notePage = page?.page
        val bitmap = pdfBitmap
        if (bitmap != null && !bitmap.isRecycled) {
            canvas.drawBitmap(bitmap, null, RectF(0f, 0f, pageWidth, pageHeight), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else if (notePage != null) {
            PaperTemplateRenderer.draw(canvas, notePage.template, pageWidth, pageHeight, notePage.backgroundColor)
        } else {
            PaperTemplateRenderer.draw(canvas, PageTemplates.DOTS, pageWidth, pageHeight)
        }
        val identity = Matrix()
        page?.strokes?.forEach { renderer.draw(canvas, it.stroke, identity) }
        page?.objects?.forEach { PageObjectRenderer.draw(canvas, it) }
        canvas.restore()

        val label = if (page == null) "OPENNOTES" else "PAGE ${page.page.pageNumber}"
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66707989
            textSize = context.dp(8).toFloat()
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        canvas.drawText(label, context.dp(15).toFloat(), height - context.dp(9).toFloat(), textPaint)
    }

}

private class BrandMark(context: Context) : View(context) {
    private val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LibraryInk }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = context.dp(1.8f).toFloat()
        strokeCap = Paint.Cap.ROUND
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = min(width, height).toFloat()
        val left = (width - side) / 2f
        val top = (height - side) / 2f
        canvas.drawRoundRect(left, top, left + side, top + side, context.dp(12).toFloat(), context.dp(12).toFloat(), backgroundPaint)
        canvas.drawLine(left + side * .27f, top + side * .27f, left + side * .73f, top + side * .27f, linePaint)
        canvas.drawLine(left + side * .27f, top + side * .43f, left + side * .67f, top + side * .43f, linePaint)
        canvas.drawLine(left + side * .27f, top + side * .59f, left + side * .60f, top + side * .59f, linePaint)
        canvas.drawLine(left + side * .27f, top + side * .75f, left + side * .69f, top + side * .75f, linePaint)
    }
}

private object PdfPreviewExecutor {
    val executor = Executors.newFixedThreadPool(2) { runnable ->
        Thread(runnable, "OpenNotes-PDF-preview").apply { isDaemon = true }
    }
}
