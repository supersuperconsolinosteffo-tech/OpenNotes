package com.opennotes.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.authoring.InProgressStrokesFinishedListener
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.brush.Brush
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.ink.strokes.Stroke
import com.opennotes.app.data.LoadedPage
import com.opennotes.app.data.NotePage
import com.opennotes.app.data.PageObjectRenderer
import com.opennotes.app.data.PaperTemplateRenderer
import com.opennotes.app.data.StoredObject
import com.opennotes.app.data.StoredStroke
import com.opennotes.app.data.PdfFiles
import com.opennotes.app.ink.InkBrushes
import com.opennotes.app.ink.InputArbiter
import com.opennotes.app.ink.PagePoint
import com.opennotes.app.ink.StrokeGeometry
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

internal enum class PageTool { PEN, HIGHLIGHTER, ERASER, LASSO, SHAPE }

internal class PageSurface(
    context: Context,
    private val renderer: CanvasStrokeRenderer,
    private val onFinishedStrokes: (String, List<StoredStroke>) -> Unit,
    private val onEraseStrokes: (String, Set<String>) -> Unit,
    private val onAddObject: (String, StoredObject) -> Unit,
    private val onSelectionChanged: (Set<String>) -> Unit,
    private val onSavedStatus: (String) -> Unit,
) : FrameLayout(context) {
    private val paperView = PaperCanvasView(context, renderer)
    private val inkView = InProgressStrokesView(context)
    private val inputArbiter = InputArbiter(stylusOnly = true)
    private val pointerContexts = mutableMapOf<InProgressStrokeId, StrokeContext>()
    private val imageExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "OpenNotes-PDF-page").apply { isDaemon = true }
    }

    private var page: NotePage? = null
    private var strokes: List<StoredStroke> = emptyList()
    private var objects: List<StoredObject> = emptyList()
    private var shapeType = "rect"
    private var selection: Set<String> = emptySet()
    private var currentTool: PageTool = PageTool.PEN
    private var currentColor = 0xff25314b.toInt()
    private var currentSize = InkBrushes.DEFAULT_SIZE
    private var currentBrushKey = InkBrushes.PEN
    private var fingerInkEnabled = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var nextStrokePosition = 0
    private var activeOwner = ActiveOwner.NONE
    private var activeStrokeId: InProgressStrokeId? = null
    private var rejectedTouchStream = false
    private var activeGestureTool: PageTool? = null
    private val gesturePoints = mutableListOf<PagePoint>()
    private var geometry: PageGeometry? = null
    private var pdfLoadToken = 0

    internal enum class ActiveOwner { NONE, INK, ERASER, LASSO, SHAPE }
    internal data class PageGeometry(
        val widthPoints: Float,
        val heightPoints: Float,
        val left: Float,
        val top: Float,
        val scale: Float,
        val worldToView: Matrix,
        val viewToWorld: Matrix,
    ) {
        fun containsScreenPoint(point: PagePoint): Boolean =
            point.x >= left && point.x <= left + widthPoints * scale &&
                point.y >= top && point.y <= top + heightPoints * scale

        fun toWorld(point: PagePoint): PagePoint {
            val coordinates = floatArrayOf(point.x, point.y)
            viewToWorld.mapPoints(coordinates)
            return PagePoint(coordinates[0], coordinates[1])
        }
    }

    private data class StrokeContext(
        val pageId: String,
        val position: Int,
        val brushKey: String,
        val color: Int,
        val size: Float,
    )

    init {
        clipChildren = true
        clipToPadding = true
        setBackgroundColor(UiColors.canvas)
        addView(paperView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        inkView.setBackgroundColor(Color.TRANSPARENT)
        inkView.isClickable = false
        inkView.isFocusable = false
        addView(inkView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        inkView.addFinishedStrokesListener(object : InProgressStrokesFinishedListener {
            override fun onStrokesFinished(strokesById: Map<InProgressStrokeId, Stroke>) {
                val grouped = linkedMapOf<String, MutableList<StoredStroke>>()
                strokesById.forEach { (strokeId, stroke) ->
                    val context = pointerContexts.remove(strokeId) ?: return@forEach
                    val stored = StoredStroke.fromStroke(
                        stroke = stroke,
                        position = context.position,
                        brushKey = context.brushKey,
                        colorArgb = context.color,
                        size = context.size,
                    )
                    grouped.getOrPut(context.pageId) { mutableListOf() }.add(stored)
                }
                // Keep wet-to-dry handoff in this same UI callback to avoid a gap or double draw.
                inkView.removeFinishedStrokes(strokesById.keys)
                grouped.forEach { (pageId, finished) -> onFinishedStrokes(pageId, finished) }
            }
        })
        // The Ink overlay matches this view, so forwarded MotionEvents are already in view space.
        inkView.motionEventToViewTransform = Matrix()
        inkView.eagerInit()
        isFocusable = true
    }

    fun setDocument(loaded: LoadedPage) {
        rejectedTouchStream = false
        cancelActive(null)
        inkView.cancelUnfinishedStrokes()
        selection = emptySet()
        page = loaded.page
        strokes = loaded.strokes
        objects = loaded.objects
        paperView.setDocument(loaded.page, loaded.strokes, loaded.objects)
        nextStrokePosition = (loaded.strokes.maxOfOrNull { it.position } ?: -1) + 1
        onSelectionChanged(selection)
        loadPdfBackground(loaded.page)
        recalculateGeometry()
    }

    fun updateStrokes(updated: List<StoredStroke>) {
        strokes = updated
        paperView.setStrokes(updated, selection)
    }

    fun updateObjects(updated: List<StoredObject>) {
        objects = updated
        paperView.setObjects(updated)
    }

    fun setShapeType(value: String) {
        shapeType = value.takeIf { it in SHAPE_TYPES } ?: "rect"
    }

    fun setTool(tool: PageTool) {
        currentTool = tool
        activeGestureTool = tool
        paperView.setActiveTool(tool)
        if (tool != PageTool.LASSO && selection.isNotEmpty()) {
            selection = emptySet()
            paperView.setSelection(selection)
            onSelectionChanged(selection)
        }
    }

    fun setBrush(
        colorArgb: Int = currentColor,
        size: Float = currentSize,
        brushKey: String = currentBrushKey,
    ) {
        currentColor = colorArgb
        currentSize = size.coerceIn(0.5f, 64f)
        currentBrushKey = brushKey
    }

    fun setFingerInkEnabled(enabled: Boolean) {
        fingerInkEnabled = enabled
        inputArbiter.setStylusOnly(!enabled)
    }

    fun isFingerInkEnabled(): Boolean = fingerInkEnabled

    fun clearSelection() {
        selection = emptySet()
        paperView.setSelection(selection)
        onSelectionChanged(selection)
    }

    fun selectedStrokeIds(): Set<String> = selection

    fun activePageId(): String? = page?.id

    fun cancelForNavigation() {
        rejectedTouchStream = false
        cancelActive(null)
        inkView.cancelUnfinishedStrokes()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recalculateGeometry()
    }

    private fun recalculateGeometry() {
        val current = page ?: return
        val margin = context.dp(22).toFloat()
        val usableWidth = (width - margin * 2).coerceAtLeast(1f)
        val usableHeight = (height - margin * 2).coerceAtLeast(1f)
        val scale = min(usableWidth / current.widthPoints, usableHeight / current.heightPoints)
            .coerceAtLeast(0.001f)
        val left = (width - current.widthPoints * scale) / 2f
        val top = (height - current.heightPoints * scale) / 2f
        val worldToView = Matrix().apply {
            setValues(floatArrayOf(scale, 0f, left, 0f, scale, top, 0f, 0f, 1f))
        }
        val viewToWorld = Matrix()
        if (!worldToView.invert(viewToWorld)) return
        geometry = PageGeometry(current.widthPoints, current.heightPoints, left, top, scale, worldToView, viewToWorld)
        paperView.setGeometry(geometry)
    }

    private fun loadPdfBackground(current: NotePage) {
        val token = ++pdfLoadToken
        paperView.setPdfBackground(null)
        if (current.pdfPath == null) return
        imageExecutor.execute {
            val bitmap = try {
                PdfFiles.renderBackground(context, current)
            } catch (_: Exception) {
                null
            }
            post {
                if (token == pdfLoadToken && page?.id == current.id) {
                    paperView.setPdfBackground(bitmap)
                    if (bitmap == null) onSavedStatus("PDF background unavailable")
                } else {
                    bitmap?.recycle()
                }
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (activeOwner != ActiveOwner.NONE) cancelActive(event)
            rejectedTouchStream = false
            if (beginFromPointer(event, event.actionIndex)) return true
            // Do not dispatch rejected pointers to InProgressStrokesView: that would bypass
            // the stylus-only and page-bounds checks above.
            rejectedTouchStream = true
            return true
        }
        if (rejectedTouchStream) {
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                val pointerIndex = event.actionIndex
                val toolType = event.getToolType(pointerIndex)
                if ((toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) &&
                    beginFromPointer(event, pointerIndex)
                ) {
                    rejectedTouchStream = false
                    return true
                }
            }
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                rejectedTouchStream = false
            }
            return true
        }
        if (activeOwner == ActiveOwner.NONE) return true

        if (isCanceled(event)) {
            cancelActive(event)
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val pointerIndex = event.findPointerIndex(activePointerId)
                if (pointerIndex < 0) {
                    cancelActive(event)
                    return true
                }
                when (activeOwner) {
                    ActiveOwner.INK -> activeStrokeId?.let { inkView.addToStroke(event, activePointerId, it) }
                    ActiveOwner.ERASER, ActiveOwner.LASSO, ActiveOwner.SHAPE -> appendGesturePoints(event, pointerIndex)
                    ActiveOwner.NONE -> Unit
                }
                return true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val pointerIndex = event.actionIndex
                val tool = event.getToolType(pointerIndex)
                if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) {
                    // If finger ink was explicitly enabled, a newly arriving stylus takes over safely.
                    cancelActive(event)
                    if (beginFromPointer(event, pointerIndex)) return true
                }
                return true
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val pointerIndex = event.actionIndex
                val liftedId = event.getPointerId(pointerIndex)
                if (liftedId == activePointerId) {
                    if (activeOwner == ActiveOwner.ERASER || activeOwner == ActiveOwner.LASSO || activeOwner == ActiveOwner.SHAPE) {
                        appendGesturePoints(event, pointerIndex)
                    }
                    finishActive(event)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelActive(event)
                return true
            }
        }
        return true
    }

    private fun beginFromPointer(event: MotionEvent, pointerIndex: Int): Boolean {
        val currentPage = page ?: return false
        val currentGeometry = geometry ?: return false
        if (pointerIndex !in 0 until event.pointerCount) return false
        val screenPoint = PagePoint(event.getX(pointerIndex), event.getY(pointerIndex))
        if (!currentGeometry.containsScreenPoint(screenPoint)) return false
        val toolType = event.getToolType(pointerIndex)
        if (!inputArbiter.accept(
                toolType = toolType,
                stylus = MotionEvent.TOOL_TYPE_STYLUS,
                eraser = MotionEvent.TOOL_TYPE_ERASER,
                finger = MotionEvent.TOOL_TYPE_FINGER,
                nowMs = SystemClock.uptimeMillis(),
            )
        ) return false

        activePointerId = event.getPointerId(pointerIndex)
        activeGestureTool = when {
            toolType == MotionEvent.TOOL_TYPE_ERASER -> PageTool.ERASER
            else -> currentTool
        }
        val logicalPoint = currentGeometry.toWorld(screenPoint)
        when (activeGestureTool) {
            PageTool.ERASER -> {
                activeOwner = ActiveOwner.ERASER
                gesturePoints.clear()
                gesturePoints += logicalPoint
                paperView.setGesture(activeOwner, gesturePoints)
                requestUnbufferedDispatch(event)
            }
            PageTool.LASSO -> {
                activeOwner = ActiveOwner.LASSO
                gesturePoints.clear()
                gesturePoints += logicalPoint
                paperView.setGesture(activeOwner, gesturePoints)
                requestUnbufferedDispatch(event)
            }
            PageTool.SHAPE -> {
                activeOwner = ActiveOwner.SHAPE
                gesturePoints.clear()
                gesturePoints += logicalPoint
                paperView.setGesture(activeOwner, gesturePoints, shapeType)
                requestUnbufferedDispatch(event)
            }
            PageTool.PEN, PageTool.HIGHLIGHTER -> {
                val key = if (activeGestureTool == PageTool.HIGHLIGHTER) InkBrushes.HIGHLIGHTER else currentBrushKey
                val size = when (activeGestureTool) {
                    PageTool.HIGHLIGHTER -> max(currentSize, InkBrushes.DEFAULT_HIGHLIGHTER_SIZE)
                    else -> currentSize
                }
                val color = if (activeGestureTool == PageTool.HIGHLIGHTER && currentColor ushr 24 == 0xff) {
                    (currentColor and 0x00ffffff) or 0x66000000
                } else currentColor
                val brush: Brush = InkBrushes.create(key, color, size)
                // Ink alpha14 maps events into page-world coordinates here, then derives the
                // inverse world-to-view transform for wet-stroke rendering in the overlay.
                val id = inkView.startStroke(event, activePointerId, brush, currentGeometry.viewToWorld)
                activeStrokeId = id
                activeOwner = ActiveOwner.INK
                pointerContexts[id] = StrokeContext(
                    pageId = currentPage.id,
                    position = nextStrokePosition++,
                    brushKey = key,
                    color = color,
                    size = size,
                )
                requestUnbufferedDispatch(event)
            }
            null -> return false
        }
        return true
    }

    private fun appendGesturePoints(event: MotionEvent, pointerIndex: Int) {
        val currentGeometry = geometry ?: return
        for (historyIndex in 0 until event.historySize) {
            gesturePoints += currentGeometry.toWorld(
                PagePoint(event.getHistoricalX(pointerIndex, historyIndex), event.getHistoricalY(pointerIndex, historyIndex)),
            )
        }
        gesturePoints += currentGeometry.toWorld(PagePoint(event.getX(pointerIndex), event.getY(pointerIndex)))
        paperView.setGesture(activeOwner, gesturePoints, shapeType)
    }

    private fun finishActive(event: MotionEvent) {
        when (activeOwner) {
            ActiveOwner.INK -> {
                val id = activeStrokeId
                if (id != null) inkView.finishStroke(event, activePointerId, id)
            }
            ActiveOwner.ERASER -> finishErase()
            ActiveOwner.LASSO -> finishLasso()
            ActiveOwner.SHAPE -> finishShape()
            ActiveOwner.NONE -> Unit
        }
        resetActive()
    }

    private fun cancelActive(event: MotionEvent?) {
        val id = activeStrokeId
        if (id != null) {
            inkView.cancelStroke(id, event)
            pointerContexts.remove(id)
        }
        resetActive()
    }

    private fun resetActive() {
        activeOwner = ActiveOwner.NONE
        activePointerId = MotionEvent.INVALID_POINTER_ID
        activeStrokeId = null
        activeGestureTool = null
        gesturePoints.clear()
        paperView.setGesture(ActiveOwner.NONE, emptyList())
    }

    private fun finishErase() {
        val currentPage = page ?: return
        if (gesturePoints.isEmpty()) return
        val erased = strokes.asSequence().filter { record ->
            val inkPoints = strokePoints(record.stroke)
            val hitRadius = record.size / 2f + ERASER_RADIUS_POINTS
            StrokeGeometry.polylineHitsPolyline(inkPoints, gesturePoints, hitRadius)
        }.map { it.id }.toSet()
        if (erased.isNotEmpty()) onEraseStrokes(currentPage.id, erased)
    }

    private fun finishLasso() {
        if (gesturePoints.size < 3) return
        selection = strokes.asSequence().filter { record ->
            StrokeGeometry.strokeTouchesLasso(strokePoints(record.stroke), gesturePoints)
        }.map { it.id }.toSet()
        paperView.setSelection(selection)
        onSelectionChanged(selection)
    }

    private fun finishShape() {
        val currentPage = page ?: return
        if (gesturePoints.size < 2) return
        val start = gesturePoints.first()
        val end = gesturePoints.last()
        val dx = end.x - start.x
        val dy = end.y - start.y
        if (kotlin.math.abs(dx) + kotlin.math.abs(dy) < 6f) return
        val lineLike = shapeType == "line" || shapeType == "arrow"
        val item = StoredObject(
            type = "shape",
            position = objects.size,
            x = if (lineLike) start.x else min(start.x, end.x),
            y = if (lineLike) start.y else min(start.y, end.y),
            width = if (lineLike) dx else kotlin.math.abs(dx),
            height = if (lineLike) dy else kotlin.math.abs(dy),
            colorArgb = currentColor,
            size = currentSize,
            payload = shapeType,
        )
        onAddObject(currentPage.id, item)
    }

    private fun strokePoints(stroke: Stroke): List<PagePoint> = buildList(stroke.inputs.size) {
        for (index in 0 until stroke.inputs.size) {
            val input = stroke.inputs[index]
            add(PagePoint(input.x, input.y))
        }
    }

    private fun isCanceled(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) return true
        if (event.flags and MotionEvent.FLAG_CANCELED == 0) return false
        if (event.actionMasked == MotionEvent.ACTION_POINTER_UP) {
            return event.getPointerId(event.actionIndex) == activePointerId
        }
        return true
    }

    override fun onDetachedFromWindow() {
        rejectedTouchStream = false
        cancelActive(null)
        super.onDetachedFromWindow()
    }

    fun dispose() {
        pdfLoadToken++
        rejectedTouchStream = false
        cancelActive(null)
        inkView.cancelUnfinishedStrokes()
        inkView.clearFinishedStrokesListeners()
        imageExecutor.shutdownNow()
        paperView.releaseBitmap()
    }

    private companion object {
        const val ERASER_RADIUS_POINTS = 14f
        val SHAPE_TYPES = setOf("rect", "ellipse", "line", "arrow")
    }
}

private class PaperCanvasView(
    context: Context,
    private val renderer: CanvasStrokeRenderer,
) : View(context) {
    private val pagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffcfd4de.toInt() }
    private val selectedBoundsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff5274e7.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 1.2f
        pathEffect = DashPathEffect(floatArrayOf(4f, 3f), 0f)
    }
    private var page: NotePage? = null
    private var strokes: List<StoredStroke> = emptyList()
    private var objects: List<StoredObject> = emptyList()
    private var selection: Set<String> = emptySet()
    private var geometry: PageSurface.PageGeometry? = null
    private var pdfBitmap: Bitmap? = null
    private var activeOwner: PageSurface.ActiveOwner = PageSurface.ActiveOwner.NONE
    private var gesture: List<PagePoint> = emptyList()
    private var gestureShapeType = "rect"

    fun setDocument(page: NotePage, strokes: List<StoredStroke>, objects: List<StoredObject>) {
        this.page = page
        this.strokes = strokes
        this.objects = objects
        invalidate()
    }

    fun setObjects(objects: List<StoredObject>) {
        this.objects = objects
        invalidate()
    }

    fun setStrokes(strokes: List<StoredStroke>, selection: Set<String>) {
        this.strokes = strokes
        this.selection = selection
        invalidate()
    }

    fun setSelection(selection: Set<String>) {
        this.selection = selection
        invalidate()
    }

    fun setGeometry(value: PageSurface.PageGeometry?) {
        geometry = value
        invalidate()
    }

    fun setActiveTool(tool: PageTool) = invalidate()

    fun setGesture(owner: PageSurface.ActiveOwner, points: List<PagePoint>, shapeType: String = "rect") {
        activeOwner = owner
        gesture = points.toList()
        gestureShapeType = shapeType
        invalidate()
    }

    fun setPdfBackground(bitmap: Bitmap?) {
        val previous = pdfBitmap
        pdfBitmap = bitmap
        if (previous != null && previous !== bitmap && !previous.isRecycled) previous.recycle()
        invalidate()
    }

    fun releaseBitmap() {
        pdfBitmap?.let { if (!it.isRecycled) it.recycle() }
        pdfBitmap = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(UiColors.canvas)
        val document = page ?: return
        val transform = geometry ?: return
        val paper = RectF(0f, 0f, document.widthPoints, document.heightPoints)
        canvas.save()
        canvas.concat(transform.worldToView)
        canvas.drawRect(RectF(2f, 3f, paper.right + 2f, paper.bottom + 3f), shadowPaint)
        canvas.drawRect(paper, pagePaint)
        val background = pdfBitmap
        if (background != null && !background.isRecycled) {
            canvas.drawBitmap(background, null, paper, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else if (document.pdfPath == null) {
            PaperTemplateRenderer.draw(canvas, document.template, document.widthPoints, document.heightPoints, document.backgroundColor)
        }
        strokes.forEach { stroke -> renderer.draw(canvas, stroke.stroke, transform.worldToView) }
        objects.forEach { PageObjectRenderer.draw(canvas, it) }
        drawSelectedBounds(canvas)
        drawGesture(canvas)
        canvas.restore()
    }

    private fun drawSelectedBounds(canvas: Canvas) {
        if (selection.isEmpty()) return
        strokes.asSequence().filter { it.id in selection }.forEach { record ->
            if (record.stroke.inputs.isEmpty()) return@forEach
            var minX = Float.POSITIVE_INFINITY
            var minY = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            var maxY = Float.NEGATIVE_INFINITY
            for (i in 0 until record.stroke.inputs.size) {
                val input = record.stroke.inputs[i]
                minX = min(minX, input.x)
                minY = min(minY, input.y)
                maxX = max(maxX, input.x)
                maxY = max(maxY, input.y)
            }
            val inset = max(record.size, 3f)
            canvas.drawRect(minX - inset, minY - inset, maxX + inset, maxY + inset, selectedBoundsPaint)
        }
    }

    private fun drawGesture(canvas: Canvas) {
        if (gesture.isEmpty()) return
        if (activeOwner == PageSurface.ActiveOwner.SHAPE) {
            if (gesture.size < 2) return
            val start = gesture.first()
            val end = gesture.last()
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = 0xff4169e1.toInt()
                style = Paint.Style.STROKE
                strokeWidth = 2f
            }
            when (gestureShapeType) {
                "ellipse" -> canvas.drawOval(
                    min(start.x, end.x), min(start.y, end.y), max(start.x, end.x), max(start.y, end.y), paint,
                )
                "line", "arrow" -> canvas.drawLine(start.x, start.y, end.x, end.y, paint)
                else -> canvas.drawRect(
                    min(start.x, end.x), min(start.y, end.y), max(start.x, end.x), max(start.y, end.y), paint,
                )
            }
            return
        }
        val path = Path().apply {
            moveTo(gesture.first().x, gesture.first().y)
            gesture.drop(1).forEach { lineTo(it.x, it.y) }
            if (activeOwner == PageSurface.ActiveOwner.LASSO && gesture.size >= 3) close()
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (activeOwner == PageSurface.ActiveOwner.ERASER) 0x995276e8.toInt() else 0xff4169e1.toInt()
            style = Paint.Style.STROKE
            strokeWidth = if (activeOwner == PageSurface.ActiveOwner.ERASER) ERASER_RADIUS_POINTS * 2f else 1.6f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            if (activeOwner == PageSurface.ActiveOwner.LASSO) pathEffect = DashPathEffect(floatArrayOf(5f, 4f), 0f)
        }
        canvas.drawPath(path, paint)
        if (activeOwner == PageSurface.ActiveOwner.LASSO && gesture.size >= 3) {
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1e4169e1 }
            canvas.drawPath(path, fill)
        }
    }

    private companion object {
        const val ERASER_RADIUS_POINTS = 14f
    }
}
