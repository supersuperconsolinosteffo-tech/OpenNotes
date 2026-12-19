package com.opennotes.app.ui

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.ink.authoring.InProgressStrokesView
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opennotes.app.MainActivity
import com.opennotes.app.data.LoadedPage
import com.opennotes.app.data.NotePage
import com.opennotes.app.data.PageTemplates
import com.opennotes.app.data.StoredObject
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic MotionEvent regressions for PageSurface dispatch; not a palm-rejection hardware test. */
@RunWith(AndroidJUnit4::class)
class PageSurfaceInputInstrumentedTest {
    private lateinit var activity: MainActivity
    private lateinit var surface: PageSurface
    private val childTouchEvents = AtomicInteger()
    private val createdObject = AtomicReference<StoredObject?>(null)
    private var downTime = 0L
    private var lastEventTime = 0L

    @Before
    fun setUp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val launch = Intent(instrumentation.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity = instrumentation.startActivitySync(launch) as MainActivity
        instrumentation.waitForIdleSync()

        onMain {
            surface = PageSurface(
                context = activity,
                renderer = CanvasStrokeRenderer.create(),
                onFinishedStrokes = { _, _ -> },
                onEraseStrokes = { _, _ -> },
                onAddObject = { _, item -> createdObject.set(item) },
                onSelectionChanged = {},
                onSavedStatus = {},
            )
            activity.setContentView(
                surface,
                ViewGroup.LayoutParams(SURFACE_SIZE_PX, SURFACE_SIZE_PX),
            )
            surface.setDocument(
                LoadedPage(
                    page = NotePage(
                        id = "touch-test-page",
                        notebookId = "touch-test-notebook",
                        pageNumber = 1,
                        template = PageTemplates.DOTS,
                        pdfPath = null,
                        pdfPageIndex = null,
                        widthPoints = 612f,
                        heightPoints = 792f,
                    ),
                    notebookTitle = "Touch test",
                    strokes = emptyList(),
                ),
            )
            surface.addView(
                View(activity).apply {
                    isClickable = true
                    setOnTouchListener { _, _ ->
                        childTouchEvents.incrementAndGet()
                        true
                    }
                },
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            surface.measure(
                View.MeasureSpec.makeMeasureSpec(SURFACE_SIZE_PX, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(SURFACE_SIZE_PX, View.MeasureSpec.EXACTLY),
            )
            surface.layout(0, 0, SURFACE_SIZE_PX, SURFACE_SIZE_PX)
        }
        instrumentation.waitForIdleSync()
        childTouchEvents.set(0)
    }

    @After
    fun tearDown() {
        if (::activity.isInitialized) {
            onMain {
                if (::surface.isInitialized) surface.dispose()
                activity.finish()
            }
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        }
    }

    @Test
    fun testRejectedFingerAndOutOfPageStylusNeverReachAnyChild() {
        val finger = Pointer(id = 4, toolType = MotionEvent.TOOL_TYPE_FINGER, x = CENTER, y = CENTER)
        dispatch(MotionEvent.ACTION_DOWN, listOf(finger), startsGesture = true)
        dispatch(MotionEvent.ACTION_MOVE, listOf(finger.copy(x = CENTER + 25f)))
        dispatch(MotionEvent.ACTION_UP, listOf(finger.copy(x = CENTER + 25f)))

        val outside = Pointer(id = 7, toolType = MotionEvent.TOOL_TYPE_STYLUS, x = 8f, y = 8f)
        dispatch(MotionEvent.ACTION_DOWN, listOf(outside), startsGesture = true)
        dispatch(MotionEvent.ACTION_MOVE, listOf(outside.copy(x = CENTER, y = CENTER)))
        dispatch(MotionEvent.ACTION_UP, listOf(outside.copy(x = CENTER, y = CENTER)))

        assertFalse(hasUnfinishedInk())
        assertEquals("rejected streams must be consumed by PageSurface", 0, childTouchEvents.get())
    }

    @Test
    fun testInBoundsStylusTakesOverRejectedFingerStreamAndTracksPointerId() {
        val finger = Pointer(id = 2, toolType = MotionEvent.TOOL_TYPE_FINGER, x = CENTER, y = CENTER)
        val stylus = Pointer(id = 9, toolType = MotionEvent.TOOL_TYPE_STYLUS, x = CENTER, y = CENTER)
        dispatch(MotionEvent.ACTION_DOWN, listOf(finger), startsGesture = true)
        assertFalse("finger-only contact should not start ink", hasUnfinishedInk())

        dispatch(
            MotionEvent.ACTION_POINTER_DOWN,
            listOf(finger, stylus),
            actionIndex = 1,
        )
        assertTrue("the in-bounds stylus should take over", hasUnfinishedInk())

        dispatch(MotionEvent.ACTION_MOVE, listOf(finger, stylus.copy(x = CENTER + 30f, y = CENTER + 20f)))
        assertTrue("move must continue tracking stylus pointer ID 9, not pointer index 1", hasUnfinishedInk())

        dispatch(
            MotionEvent.ACTION_POINTER_UP,
            listOf(finger, stylus.copy(x = CENTER + 30f, y = CENTER + 20f)),
            actionIndex = 0,
        )
        assertTrue("lifting the non-active finger must not finish the stylus stroke", hasUnfinishedInk())

        dispatch(
            MotionEvent.ACTION_POINTER_UP,
            listOf(finger, stylus.copy(x = CENTER + 35f, y = CENTER + 25f)),
            actionIndex = 1,
        )
        assertFalse("lifting the active stylus should finish the stroke", hasUnfinishedInk())
        dispatch(MotionEvent.ACTION_UP, listOf(finger))
        assertEquals(0, childTouchEvents.get())
    }

    @Test
    fun testValidStylusDownMoveUpFinishesNormally() {
        val stylus = Pointer(id = 7, toolType = MotionEvent.TOOL_TYPE_STYLUS, x = CENTER, y = CENTER)
        dispatch(MotionEvent.ACTION_DOWN, listOf(stylus), startsGesture = true)
        assertTrue("valid stylus down must start in-progress ink", hasUnfinishedInk())
        dispatch(MotionEvent.ACTION_MOVE, listOf(stylus.copy(x = CENTER + 20f, y = CENTER + 15f)))
        assertTrue(hasUnfinishedInk())
        dispatch(MotionEvent.ACTION_UP, listOf(stylus.copy(x = CENTER + 30f, y = CENTER + 25f)))
        assertFalse("valid stylus up must finish, not strand, the active stroke", hasUnfinishedInk())
        assertEquals(0, childTouchEvents.get())
    }

    @Test
    fun testActionCancelClearsInkAndANewStylusDownCanStart() {
        val stylus = Pointer(id = 12, toolType = MotionEvent.TOOL_TYPE_STYLUS, x = CENTER, y = CENTER)
        dispatch(MotionEvent.ACTION_DOWN, listOf(stylus), startsGesture = true)
        assertTrue(hasUnfinishedInk())
        dispatch(MotionEvent.ACTION_CANCEL, listOf(stylus.copy(x = CENTER + 10f)))
        assertFalse("cancel must clear the active stroke", hasUnfinishedInk())

        val finger = Pointer(id = 3, toolType = MotionEvent.TOOL_TYPE_FINGER, x = CENTER, y = CENTER)
        dispatch(MotionEvent.ACTION_DOWN, listOf(finger), startsGesture = true)
        dispatch(MotionEvent.ACTION_CANCEL, listOf(finger))
        val nextStylus = Pointer(id = 15, toolType = MotionEvent.TOOL_TYPE_STYLUS, x = CENTER, y = CENTER)
        dispatch(MotionEvent.ACTION_DOWN, listOf(nextStylus), startsGesture = true)
        assertTrue("a completed rejected/canceled stream must not leave the gate stuck", hasUnfinishedInk())
        dispatch(MotionEvent.ACTION_CANCEL, listOf(nextStylus))
        assertFalse(hasUnfinishedInk())
        assertEquals(0, childTouchEvents.get())
    }

    @Test
    fun flagCanceledActivePointerUpCancelsTheStroke() {
        val stylus = Pointer(id = 12, toolType = MotionEvent.TOOL_TYPE_STYLUS, x = CENTER, y = CENTER)
        val finger = Pointer(id = 3, toolType = MotionEvent.TOOL_TYPE_FINGER, x = CENTER + 20f, y = CENTER)
        dispatch(MotionEvent.ACTION_DOWN, listOf(stylus), startsGesture = true)
        assertTrue(hasUnfinishedInk())
        dispatch(MotionEvent.ACTION_POINTER_DOWN, listOf(stylus, finger), actionIndex = 1)
        dispatch(
            MotionEvent.ACTION_POINTER_UP,
            listOf(stylus, finger),
            actionIndex = 0,
            flags = MotionEvent.FLAG_CANCELED,
        )
        assertFalse("FLAG_CANCELED on the active pointer must cancel rather than finish", hasUnfinishedInk())
        dispatch(MotionEvent.ACTION_UP, listOf(finger))
        assertEquals(0, childTouchEvents.get())
    }

    @Test
    fun shapeToolCreatesPageSpaceObjectsFromStylusGestures() {
        onMain {
            createdObject.set(null)
            surface.setShapeType("ellipse")
            surface.setTool(PageTool.SHAPE)
        }
        val stylus = Pointer(id = 21, toolType = MotionEvent.TOOL_TYPE_STYLUS, x = CENTER, y = CENTER)
        dispatch(MotionEvent.ACTION_DOWN, listOf(stylus), startsGesture = true)
        dispatch(MotionEvent.ACTION_MOVE, listOf(stylus.copy(x = CENTER + 45f, y = CENTER + 32f)))
        dispatch(MotionEvent.ACTION_UP, listOf(stylus.copy(x = CENTER + 45f, y = CENTER + 32f)))

        val created = checkNotNull(createdObject.get())
        assertEquals("shape", created.type)
        assertEquals("ellipse", created.payload)
        assertTrue(created.width > 0f)
        assertTrue(created.height > 0f)
        assertFalse(hasUnfinishedInk())
    }

    private data class Pointer(
        val id: Int,
        val toolType: Int,
        val x: Float,
        val y: Float,
    )

    private fun dispatch(
        action: Int,
        pointers: List<Pointer>,
        actionIndex: Int = 0,
        startsGesture: Boolean = false,
        flags: Int = 0,
    ) {
        onMain {
            val now = SystemClock.uptimeMillis()
            if (startsGesture) downTime = now
            if (downTime == 0L) downTime = now
            val eventTime = max(now, lastEventTime + 1L)
            lastEventTime = eventTime
            val encodedAction = when (action) {
                MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP ->
                    action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
                else -> action
            }
            val properties = pointers.map { pointer ->
                MotionEvent.PointerProperties().apply {
                    id = pointer.id
                    toolType = pointer.toolType
                }
            }.toTypedArray()
            val coordinates = pointers.map { pointer ->
                MotionEvent.PointerCoords().apply {
                    x = pointer.x
                    y = pointer.y
                    pressure = 1f
                    size = 1f
                }
            }.toTypedArray()
            val hasStylus = pointers.any { pointer ->
                pointer.toolType == MotionEvent.TOOL_TYPE_STYLUS || pointer.toolType == MotionEvent.TOOL_TYPE_ERASER
            }
            val source = if (hasStylus) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
            val event = MotionEvent.obtain(
                downTime,
                eventTime,
                encodedAction,
                pointers.size,
                properties,
                coordinates,
                0,
                0,
                1f,
                1f,
                0,
                0,
                source,
                flags,
            )
            try {
                assertTrue("PageSurface should consume the event stream", surface.dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
    }

    private fun hasUnfinishedInk(): Boolean = onMain {
        val field = PageSurface::class.java.getDeclaredField("inkView").apply { isAccessible = true }
        (field.get(surface) as InProgressStrokesView).hasUnfinishedStrokes()
    }

    private fun <T : Any> onMain(action: () -> T): T {
        val result = AtomicReference<T?>()
        val failure = AtomicReference<Throwable?>(null)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            try {
                result.set(action())
            } catch (error: Throwable) {
                failure.set(error)
            }
        }
        failure.get()?.let { throw AssertionError("UI-thread test action failed", it) }
        return checkNotNull(result.get()) { "UI-thread action did not return a value" }
    }

    private companion object {
        const val SURFACE_SIZE_PX = 1_000
        const val CENTER = SURFACE_SIZE_PX / 2f
    }
}
