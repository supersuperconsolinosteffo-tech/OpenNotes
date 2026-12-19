package com.opennotes.app.data

import androidx.ink.storage.encode
import androidx.ink.strokes.Stroke
import java.util.UUID

/** Built-in vector paper presets. All templates are generated at page-space scale. */
object PageTemplates {
    const val BLANK = "blank"
    const val DOTS = "dots"
    const val RULED = "ruled"
    const val GRAPH = "graph"
    const val CORNELL = "cornell"
    const val NARROW_RULED = "narrow_ruled"
    const val WIDE_RULED = "wide_ruled"
    const val DOTS_LARGE = "dots_large"
    const val GRAPH_LARGE = "graph_large"
    const val ISOMETRIC = "isometric"
    const val MUSIC = "music"
    const val CHECKLIST = "checklist"
    const val MEETING = "meeting"
    const val DAILY = "daily"
    const val WEEKLY = "weekly"
    const val MONTHLY = "monthly"
    const val WEEKLY_PLANNER = "weekly_planner"
    const val HABIT_TRACKER = "habit_tracker"
    const val TO_DO = "to_do"
    const val PROJECT = "project"
    const val READING = "reading"
    const val STUDY = "study"
    const val SKETCH = "sketch"
    const val STORYBOARD = "storyboard"
    const val FINANCE = "finance"
    const val RECIPE = "recipe"
    const val JOURNAL = "journal"
    const val CALENDAR = "calendar"
    const val CHESS = "chess"
    const val ENGINEERING = "engineering"
    const val GRID_5MM = "grid_5mm"
    const val GRID_10MM = "grid_10mm"

    data class Definition(val id: String, val name: String, val category: String, val subtitle: String)

    val all: List<Definition> = listOf(
        Definition(BLANK, "Blank", "Basics", "Clean white paper"),
        Definition(DOTS, "Dotted", "Basics", "Soft dotted guide"),
        Definition(RULED, "Ruled", "Basics", "College ruled lines"),
        Definition(NARROW_RULED, "Narrow ruled", "Basics", "Compact writing lines"),
        Definition(WIDE_RULED, "Wide ruled", "Basics", "Open writing lines"),
        Definition(GRAPH, "Graph", "Basics", "Fine square grid"),
        Definition(GRID_5MM, "5 mm grid", "Basics", "Metric graph paper"),
        Definition(GRID_10MM, "10 mm grid", "Basics", "Large graph paper"),
        Definition(DOTS_LARGE, "Large dots", "Basics", "Wide-spaced dots"),
        Definition(GRAPH_LARGE, "Large grid", "Basics", "Wide-spaced squares"),
        Definition(CORNELL, "Cornell notes", "Study", "Cue column and summary"),
        Definition(STUDY, "Study notes", "Study", "Topic and key points"),
        Definition(READING, "Reading notes", "Study", "Quote, idea and page"),
        Definition(MEETING, "Meeting notes", "Planning", "Agenda and action items"),
        Definition(CHECKLIST, "Checklist", "Planning", "Simple task list"),
        Definition(TO_DO, "To-do list", "Planning", "Prioritized tasks"),
        Definition(DAILY, "Daily planner", "Planning", "Schedule and priorities"),
        Definition(WEEKLY, "Weekly notes", "Planning", "Seven-day overview"),
        Definition(WEEKLY_PLANNER, "Weekly planner", "Planning", "Week at a glance"),
        Definition(MONTHLY, "Monthly planner", "Planning", "Monthly calendar grid"),
        Definition(CALENDAR, "Calendar", "Planning", "Undated calendar"),
        Definition(HABIT_TRACKER, "Habit tracker", "Planning", "Track daily habits"),
        Definition(PROJECT, "Project brief", "Planning", "Goals, notes and next steps"),
        Definition(FINANCE, "Budget planner", "Planning", "Income and expenses"),
        Definition(JOURNAL, "Journal", "Planning", "Date and reflection"),
        Definition(RECIPE, "Recipe notes", "Planning", "Ingredients and method"),
        Definition(MUSIC, "Music manuscript", "Creative", "Five-line staff paper"),
        Definition(SKETCH, "Sketchbook", "Creative", "Open canvas with margin"),
        Definition(STORYBOARD, "Storyboard", "Creative", "Six-frame storyboard"),
        Definition(ISOMETRIC, "Isometric", "Creative", "Three-axis drafting grid"),
        Definition(CHESS, "Chess", "Creative", "Chessboard and notation"),
        Definition(ENGINEERING, "Engineering", "Creative", "Drafting grid and title block"),
    )

    fun label(value: String): String = all.firstOrNull { it.id == value }?.name ?: "Dotted"

    fun categoryOf(value: String): String = all.firstOrNull { it.id == value }?.category ?: "Basics"
}

data class NotebookSummary(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val pageCount: Int,
    val firstPageId: String,
    val firstTemplate: String,
    val isFavorite: Boolean = false,
    val trashedAt: Long? = null,
)

data class NotePage(
    val id: String,
    val notebookId: String,
    val pageNumber: Int,
    val template: String,
    val pdfPath: String?,
    val pdfPageIndex: Int?,
    val widthPoints: Float,
    val heightPoints: Float,
    val backgroundColor: Int = 0xffffffff.toInt(),
)

data class PageListItem(
    val id: String,
    val pageNumber: Int,
    val template: String,
    val isBookmarked: Boolean = false,
)

data class StoredStroke(
    val id: String,
    val position: Int,
    val brushKey: String,
    val colorArgb: Int,
    val size: Float,
    val encodedInputs: ByteArray?,
    val stroke: Stroke,
) {
    /** Serialization is performed by the repository's storage executor, not the input callback. */
    fun withEncodedInputs(): StoredStroke =
        if (encodedInputs != null) this else copy(encodedInputs = stroke.inputs.encode())

    companion object {
        fun fromStroke(
            stroke: Stroke,
            position: Int,
            brushKey: String,
            colorArgb: Int,
            size: Float,
        ): StoredStroke = StoredStroke(
            id = UUID.randomUUID().toString(),
            position = position,
            brushKey = brushKey,
            colorArgb = colorArgb,
            size = size,
            encodedInputs = null,
            stroke = stroke,
        )
    }
}

/** Page-space object; text and shapes remain editable and are not flattened into ink pixels. */
data class StoredObject(
    val id: String = UUID.randomUUID().toString(),
    val type: String,
    val position: Int,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val rotation: Float = 0f,
    val colorArgb: Int = 0xff20242d.toInt(),
    val fillColorArgb: Int = 0x00000000,
    val size: Float = 2f,
    val payload: String = "",
    val assetPath: String? = null,
    val fontSize: Float = 18f,
)

data class LoadedPage(
    val page: NotePage,
    val notebookTitle: String,
    val strokes: List<StoredStroke>,
    val skippedStrokeCount: Int = 0,
    val objects: List<StoredObject> = emptyList(),
)

data class ImportedPdfPage(val widthPoints: Float, val heightPoints: Float)

data class PageContent(
    val strokes: List<StoredStroke>,
    val objects: List<StoredObject>,
)

enum class LibraryCollection { DOCUMENTS, FAVORITES, TRASH }

enum class InputMode(val title: String) {
    AUTO("Auto"),
    STYLUS_ONLY("S Pen only"),
    FINGER_NAVIGATION("Finger navigation"),
    FINGER_DRAW("Finger draw"),
}

enum class EraserMode(val title: String) {
    STROKE("Stroke"),
    SEGMENT("Segment"),
}
