package com.opennotes.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import androidx.ink.brush.Brush
import androidx.ink.storage.decode
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInputBatch
import com.opennotes.app.ink.InkBrushes
import java.util.UUID
import java.util.concurrent.Executors

/** Small local-first store. Stroke input bytes, not rendered previews, are the durable source of truth. */
class NotebookRepository(context: Context) {
    private val helper = NotesDatabase(context.applicationContext)
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "OpenNotes-Storage").apply { priority = Thread.NORM_PRIORITY }
    }
    private val main = Handler(Looper.getMainLooper())

    fun listNotebooks(done: (Result<List<NotebookSummary>>) -> Unit) = submit(done) { db ->
        val result = mutableListOf<NotebookSummary>()
        db.rawQuery(
            """SELECT n.id, n.title, n.updated_at,
                (SELECT COUNT(*) FROM pages p WHERE p.notebook_id=n.id) AS page_count,
                (SELECT p.id FROM pages p WHERE p.notebook_id=n.id ORDER BY p.page_number LIMIT 1) AS first_page_id,
                (SELECT p.template FROM pages p WHERE p.notebook_id=n.id ORDER BY p.page_number LIMIT 1) AS first_template
                FROM notebooks n ORDER BY n.updated_at DESC""".trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val firstPageId = cursor.getString(4) ?: continue
                result += NotebookSummary(
                    id = cursor.getString(0),
                    title = cursor.getString(1),
                    updatedAt = cursor.getLong(2),
                    pageCount = cursor.getInt(3),
                    firstPageId = firstPageId,
                    firstTemplate = cursor.getString(5) ?: PageTemplates.DOTS,
                )
            }
        }
        result
    }

    fun notebook(id: String, done: (Result<NotebookSummary?>) -> Unit) = submit(done) { db ->
        notebookSummary(db, id)
    }

    fun createNotebook(
        title: String,
        template: String,
        done: (Result<String>) -> Unit,
    ) = submit(done) { db ->
        val now = System.currentTimeMillis()
        val notebookId = UUID.randomUUID().toString()
        val pageId = UUID.randomUUID().toString()
        db.beginTransaction()
        try {
            db.insertOrThrow(
                "notebooks",
                null,
                ContentValues().apply {
                    put("id", notebookId)
                    put("title", title.trim().ifBlank { "Untitled notebook" })
                    put("created_at", now)
                    put("updated_at", now)
                },
            )
            insertPage(
                db,
                NotePage(
                    id = pageId,
                    notebookId = notebookId,
                    pageNumber = 1,
                    template = template,
                    pdfPath = null,
                    pdfPageIndex = null,
                    widthPoints = LETTER_WIDTH,
                    heightPoints = LETTER_HEIGHT,
                ),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notebookId
    }

    fun createImportedPdfNotebook(
        title: String,
        appRelativePdfPath: String,
        importedPages: List<ImportedPdfPage>,
        done: (Result<String>) -> Unit,
    ) = submit(done) { db ->
        require(importedPages.isNotEmpty()) { "The selected PDF contains no pages." }
        val now = System.currentTimeMillis()
        val notebookId = UUID.randomUUID().toString()
        db.beginTransaction()
        try {
            db.insertOrThrow(
                "notebooks",
                null,
                ContentValues().apply {
                    put("id", notebookId)
                    put("title", title.trim().ifBlank { "Imported PDF" })
                    put("created_at", now)
                    put("updated_at", now)
                },
            )
            importedPages.forEachIndexed { index, imported ->
                insertPage(
                    db,
                    NotePage(
                        id = UUID.randomUUID().toString(),
                        notebookId = notebookId,
                        pageNumber = index + 1,
                        template = PageTemplates.BLANK,
                        pdfPath = appRelativePdfPath,
                        pdfPageIndex = index,
                        widthPoints = imported.widthPoints.coerceAtLeast(1f),
                        heightPoints = imported.heightPoints.coerceAtLeast(1f),
                    ),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        notebookId
    }

    fun renameNotebook(id: String, title: String, done: (Result<Unit>) -> Unit) = submit(done) { db ->
        val cleaned = title.trim()
        require(cleaned.isNotEmpty()) { "A notebook name cannot be empty." }
        val changed = db.update(
            "notebooks",
            ContentValues().apply {
                put("title", cleaned)
                put("updated_at", System.currentTimeMillis())
            },
            "id=?",
            arrayOf(id),
        )
        check(changed == 1) { "This notebook could not be found." }
        Unit
    }

    fun pages(notebookId: String, done: (Result<List<PageListItem>>) -> Unit) = submit(done) { db ->
        queryPages(db, notebookId).map { PageListItem(it.id, it.pageNumber, it.template) }
    }

    fun addPage(
        notebookId: String,
        template: String,
        done: (Result<String>) -> Unit,
    ) = submit(done) { db ->
        val pageId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            val exists = db.rawQuery("SELECT 1 FROM notebooks WHERE id=?", arrayOf(notebookId)).use {
                it.moveToFirst()
            }
            check(exists) { "This notebook could not be found." }
            val nextNumber = db.rawQuery(
                "SELECT COALESCE(MAX(page_number), 0) + 1 FROM pages WHERE notebook_id=?",
                arrayOf(notebookId),
            ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
            insertPage(
                db,
                NotePage(
                    id = pageId,
                    notebookId = notebookId,
                    pageNumber = nextNumber,
                    template = template,
                    pdfPath = null,
                    pdfPageIndex = null,
                    widthPoints = LETTER_WIDTH,
                    heightPoints = LETTER_HEIGHT,
                ),
            )
            db.update("notebooks", ContentValues().apply { put("updated_at", now) }, "id=?", arrayOf(notebookId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        pageId
    }

    fun loadPage(pageId: String, done: (Result<LoadedPage>) -> Unit) = submit(done) { db ->
        val pageAndTitle = db.rawQuery(
            """SELECT p.id, p.notebook_id, p.page_number, p.template, p.pdf_path,
                p.pdf_page_index, p.width_points, p.height_points, n.title
                FROM pages p JOIN notebooks n ON n.id=p.notebook_id WHERE p.id=?""".trimIndent(),
            arrayOf(pageId),
        ).use { cursor ->
            check(cursor.moveToFirst()) { "This page could not be found." }
            val page = cursor.toPage()
            page to cursor.getString(8)
        }
        val strokes = mutableListOf<StoredStroke>()
        var skipped = 0
        db.rawQuery(
            "SELECT id, position, brush_key, color_argb, size, input_data FROM strokes WHERE page_id=? ORDER BY position, rowid",
            arrayOf(pageId),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                try {
                    strokes += cursor.toStroke()
                } catch (_: Exception) {
                    // A single damaged row should not make the rest of an offline notebook inaccessible.
                    skipped++
                }
            }
        }
        LoadedPage(pageAndTitle.first, pageAndTitle.second, strokes, skipped)
    }

    fun loadNotebookForExport(
        notebookId: String,
        done: (Result<Pair<NotebookSummary, List<LoadedPage>>>) -> Unit,
    ) = submit(done) { db ->
        val summary = checkNotNull(notebookSummary(db, notebookId)) { "This notebook could not be found." }
        val loaded = queryPages(db, notebookId).map { page -> loadPage(db, page.id, summary.title) }
        val damagedStrokeCount = loaded.sumOf { it.skippedStrokeCount }
        check(damagedStrokeCount == 0) {
            "PDF export stopped because $damagedStrokeCount damaged stroke(s) could not be restored."
        }
        summary to loaded
    }

    fun appendStrokes(
        pageId: String,
        strokes: List<StoredStroke>,
        done: (Result<Unit>) -> Unit,
    ) = submit(done) { db ->
        if (strokes.isNotEmpty()) {
            val encoded = strokes.map { it.withEncodedInputs() }
            db.beginTransaction()
            try {
                encoded.forEach { insertStroke(db, pageId, it) }
                touchNotebookForPage(db, pageId)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        Unit
    }

    fun deleteStrokes(
        pageId: String,
        strokeIds: Set<String>,
        done: (Result<Unit>) -> Unit,
    ) = submit(done) { db ->
        if (strokeIds.isNotEmpty()) {
            db.beginTransaction()
            try {
                strokeIds.toList().chunked(400).forEach { chunk ->
                    val placeholders = List(chunk.size) { "?" }.joinToString(",")
                    db.delete("strokes", "page_id=? AND id IN ($placeholders)", arrayOf(pageId) + chunk)
                }
                touchNotebookForPage(db, pageId)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        Unit
    }

    /** Replaces one page's stroke rows atomically; used by undo/redo to avoid partial snapshots. */
    fun replaceStrokes(
        pageId: String,
        strokes: List<StoredStroke>,
        done: (Result<Unit>) -> Unit,
    ) = submit(done) { db ->
        val encoded = strokes.map { it.withEncodedInputs() }
        db.beginTransaction()
        try {
            val exists = db.rawQuery("SELECT 1 FROM pages WHERE id=?", arrayOf(pageId)).use { it.moveToFirst() }
            check(exists) { "This page could not be found." }
            db.delete("strokes", "page_id=?", arrayOf(pageId))
            encoded.forEachIndexed { index, stroke -> insertStroke(db, pageId, stroke, index) }
            touchNotebookForPage(db, pageId)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        Unit
    }

    private fun <T> submit(done: (Result<T>) -> Unit, operation: (SQLiteDatabase) -> T) {
        io.execute {
            val result = try {
                Result.success(operation(helper.writableDatabase))
            } catch (failure: Exception) {
                Result.failure(failure)
            }
            main.post { done(result) }
        }
    }

    private fun notebookSummary(db: SQLiteDatabase, id: String): NotebookSummary? =
        db.rawQuery(
            """SELECT n.id, n.title, n.updated_at,
                (SELECT COUNT(*) FROM pages p WHERE p.notebook_id=n.id),
                (SELECT p.id FROM pages p WHERE p.notebook_id=n.id ORDER BY p.page_number LIMIT 1),
                (SELECT p.template FROM pages p WHERE p.notebook_id=n.id ORDER BY p.page_number LIMIT 1)
                FROM notebooks n WHERE n.id=?""".trimIndent(),
            arrayOf(id),
        ).use { cursor ->
            if (!cursor.moveToFirst()) null else NotebookSummary(
                id = cursor.getString(0),
                title = cursor.getString(1),
                updatedAt = cursor.getLong(2),
                pageCount = cursor.getInt(3),
                firstPageId = cursor.getString(4) ?: "",
                firstTemplate = cursor.getString(5) ?: PageTemplates.DOTS,
            )
        }

    private fun queryPages(db: SQLiteDatabase, notebookId: String): List<NotePage> =
        db.rawQuery(
            "SELECT id, notebook_id, page_number, template, pdf_path, pdf_page_index, width_points, height_points FROM pages WHERE notebook_id=? ORDER BY page_number",
            arrayOf(notebookId),
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toPage()) } }

    private fun loadPage(db: SQLiteDatabase, pageId: String, title: String): LoadedPage {
        val page = db.rawQuery(
            "SELECT id, notebook_id, page_number, template, pdf_path, pdf_page_index, width_points, height_points FROM pages WHERE id=?",
            arrayOf(pageId),
        ).use { cursor -> check(cursor.moveToFirst()) { "This page could not be found." }; cursor.toPage() }
        val strokes = mutableListOf<StoredStroke>()
        var skipped = 0
        db.rawQuery(
            "SELECT id, position, brush_key, color_argb, size, input_data FROM strokes WHERE page_id=? ORDER BY position, rowid",
            arrayOf(pageId),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                try {
                    strokes += cursor.toStroke()
                } catch (_: Exception) {
                    skipped++
                }
            }
        }
        return LoadedPage(page, title, strokes, skipped)
    }

    private fun insertPage(db: SQLiteDatabase, page: NotePage) {
        db.insertOrThrow(
            "pages",
            null,
            ContentValues().apply {
                put("id", page.id)
                put("notebook_id", page.notebookId)
                put("page_number", page.pageNumber)
                put("template", page.template)
                put("pdf_path", page.pdfPath)
                page.pdfPageIndex?.let { put("pdf_page_index", it) } ?: putNull("pdf_page_index")
                put("width_points", page.widthPoints)
                put("height_points", page.heightPoints)
                put("created_at", System.currentTimeMillis())
            },
        )
    }

    private fun insertStroke(db: SQLiteDatabase, pageId: String, stroke: StoredStroke, position: Int = stroke.position) {
        val durableStroke = stroke.withEncodedInputs()
        db.insertOrThrow(
            "strokes",
            null,
            ContentValues().apply {
                put("id", durableStroke.id)
                put("page_id", pageId)
                put("position", position)
                put("brush_key", durableStroke.brushKey)
                put("color_argb", durableStroke.colorArgb)
                put("size", durableStroke.size)
                put("input_data", checkNotNull(durableStroke.encodedInputs))
            },
        )
    }

    private fun touchNotebookForPage(db: SQLiteDatabase, pageId: String) {
        db.execSQL(
            "UPDATE notebooks SET updated_at=? WHERE id=(SELECT notebook_id FROM pages WHERE id=?)",
            arrayOf(System.currentTimeMillis(), pageId),
        )
    }

    private fun Cursor.toPage(): NotePage = NotePage(
        id = getString(0),
        notebookId = getString(1),
        pageNumber = getInt(2),
        template = getString(3),
        pdfPath = if (isNull(4)) null else getString(4),
        pdfPageIndex = if (isNull(5)) null else getInt(5),
        widthPoints = getFloat(6),
        heightPoints = getFloat(7),
    )

    private fun Cursor.toStroke(): StoredStroke {
        val brushKey = getString(2)
        val color = getInt(3)
        val size = getFloat(4)
        check(!isNull(5)) { "Stroke input data is missing." }
        val encoded = getBlob(5)
        val inputs = StrokeInputBatch.decode(encoded)
        val brush: Brush = InkBrushes.create(brushKey, color, size)
        val stroke = Stroke(brush, inputs)
        return StoredStroke(
            id = getString(0),
            position = getInt(1),
            brushKey = brushKey,
            colorArgb = color,
            size = size,
            encodedInputs = encoded,
            stroke = stroke,
        )
    }

    private class NotesDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
        init {
            setWriteAheadLoggingEnabled(true)
        }

        override fun onConfigure(db: SQLiteDatabase) {
            super.onConfigure(db)
            db.setForeignKeyConstraintsEnabled(true)
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE notebooks (
                    id TEXT PRIMARY KEY NOT NULL,
                    title TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )""".trimIndent(),
            )
            db.execSQL(
                """CREATE TABLE pages (
                    id TEXT PRIMARY KEY NOT NULL,
                    notebook_id TEXT NOT NULL REFERENCES notebooks(id) ON DELETE CASCADE,
                    page_number INTEGER NOT NULL,
                    template TEXT NOT NULL,
                    pdf_path TEXT,
                    pdf_page_index INTEGER,
                    width_points REAL NOT NULL,
                    height_points REAL NOT NULL,
                    created_at INTEGER NOT NULL,
                    UNIQUE(notebook_id, page_number)
                )""".trimIndent(),
            )
            db.execSQL(
                """CREATE TABLE strokes (
                    id TEXT PRIMARY KEY NOT NULL,
                    page_id TEXT NOT NULL REFERENCES pages(id) ON DELETE CASCADE,
                    position INTEGER NOT NULL,
                    brush_key TEXT NOT NULL,
                    color_argb INTEGER NOT NULL,
                    size REAL NOT NULL,
                    input_data BLOB NOT NULL
                )""".trimIndent(),
            )
            db.execSQL("CREATE INDEX index_pages_notebook ON pages(notebook_id, page_number)")
            db.execSQL("CREATE INDEX index_strokes_page ON strokes(page_id, position)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // Version 1 is the initial released schema. Future migrations must be additive so local notes survive.
        }

        private companion object {
            const val DB_NAME = "opennotes.db"
            const val DB_VERSION = 1
        }
    }

    companion object {
        const val LETTER_WIDTH = 612f
        const val LETTER_HEIGHT = 792f
    }
}
