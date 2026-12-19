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
import java.io.File
import com.opennotes.app.ink.InkBrushes
import java.util.UUID
import java.util.concurrent.Executors

/** Small local-first store. Stroke input bytes, not rendered previews, are the durable source of truth. */
class NotebookRepository(context: Context) {
    private val appContext = context.applicationContext
    private val helper = NotesDatabase(appContext)
    private val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "OpenNotes-Storage").apply { priority = Thread.NORM_PRIORITY }
    }
    private val main = Handler(Looper.getMainLooper())

    fun listNotebooks(done: (Result<List<NotebookSummary>>) -> Unit) =
        listNotebooks(LibraryCollection.DOCUMENTS, done)

    fun listNotebooks(
        collection: LibraryCollection,
        done: (Result<List<NotebookSummary>>) -> Unit,
    ) = submit(done) { db ->
        val collectionWhere = when (collection) {
            LibraryCollection.DOCUMENTS -> "n.trashed_at IS NULL"
            LibraryCollection.FAVORITES -> "n.trashed_at IS NULL AND n.is_favorite=1"
            LibraryCollection.TRASH -> "n.trashed_at IS NOT NULL"
        }
        val result = mutableListOf<NotebookSummary>()
        db.rawQuery(
            """SELECT n.id, n.title, n.updated_at,
                (SELECT COUNT(*) FROM pages p WHERE p.notebook_id=n.id) AS page_count,
                (SELECT p.id FROM pages p WHERE p.notebook_id=n.id ORDER BY p.page_number LIMIT 1) AS first_page_id,
                (SELECT p.template FROM pages p WHERE p.notebook_id=n.id ORDER BY p.page_number LIMIT 1) AS first_template,
                n.is_favorite, n.trashed_at
                FROM notebooks n WHERE $collectionWhere ORDER BY n.updated_at DESC""".trimIndent(),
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
                    isFavorite = cursor.getInt(6) != 0,
                    trashedAt = if (cursor.isNull(7)) null else cursor.getLong(7),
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
    ) = createNotebook(title, template, LETTER_WIDTH, LETTER_HEIGHT, done)

    fun createNotebook(
        title: String,
        template: String,
        widthPoints: Float,
        heightPoints: Float,
        done: (Result<String>) -> Unit,
    ) = submit(done) { db ->
        require(PageTemplates.all.any { it.id == template }) { "Choose a built-in paper template." }
        require(widthPoints.isFinite() && heightPoints.isFinite() && widthPoints in 100f..14_400f && heightPoints in 100f..14_400f) {
            "Page dimensions must be between 100 and 14,400 points."
        }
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
                    widthPoints = widthPoints.coerceIn(100f, 14_400f),
                    heightPoints = heightPoints.coerceIn(100f, 14_400f),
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
        require(importedPages.size <= 2_000) { "This PDF has too many pages to import at once." }
        require(importedPages.all {
            it.widthPoints.isFinite() && it.heightPoints.isFinite() &&
                it.widthPoints in 1f..14_400f && it.heightPoints in 1f..14_400f
        }) { "A PDF page is outside the supported page size." }
        val importsRoot = File(appContext.filesDir, "imports").canonicalFile
        val sourceFile = File(appContext.filesDir, appRelativePdfPath).canonicalFile
        require(sourceFile.parentFile == importsRoot && sourceFile.isFile && sourceFile.extension.equals("pdf", ignoreCase = true)) {
            "The selected PDF is not stored in the local imports folder."
        }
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
            "id=? AND trashed_at IS NULL",
            arrayOf(id),
        )
        check(changed == 1) { "This notebook could not be found." }
        Unit
    }

    fun setFavorite(id: String, favorite: Boolean, done: (Result<Unit>) -> Unit) = submit(done) { db ->
        val changed = db.update(
            "notebooks",
            ContentValues().apply {
                put("is_favorite", if (favorite) 1 else 0)
                put("updated_at", System.currentTimeMillis())
            },
            "id=? AND trashed_at IS NULL",
            arrayOf(id),
        )
        check(changed == 1) { "This notebook could not be found." }
        Unit
    }

    fun moveNotebookToTrash(id: String, done: (Result<Unit>) -> Unit) = submit(done) { db ->
        val changed = db.update(
            "notebooks",
            ContentValues().apply { put("trashed_at", System.currentTimeMillis()) },
            "id=? AND trashed_at IS NULL",
            arrayOf(id),
        )
        check(changed == 1) { "This notebook could not be found." }
        Unit
    }

    fun restoreNotebook(id: String, done: (Result<Unit>) -> Unit) = submit(done) { db ->
        val changed = db.update(
            "notebooks",
            ContentValues().apply { putNull("trashed_at"); put("updated_at", System.currentTimeMillis()) },
            "id=? AND trashed_at IS NOT NULL",
            arrayOf(id),
        )
        check(changed == 1) { "This notebook could not be found in Trash." }
        Unit
    }

    fun permanentlyDeleteNotebook(id: String, done: (Result<Unit>) -> Unit) = submit(done) { db ->
        val pdfPaths = db.rawQuery(
            "SELECT DISTINCT pdf_path FROM pages WHERE notebook_id=? AND pdf_path IS NOT NULL",
            arrayOf(id),
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        db.beginTransaction()
        try {
            check(db.delete("notebooks", "id=? AND trashed_at IS NOT NULL", arrayOf(id)) == 1) {
                "This notebook could not be found in Trash."
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        pdfPaths.forEach { path ->
            val stillUsed = db.rawQuery("SELECT 1 FROM pages WHERE pdf_path=? LIMIT 1", arrayOf(path)).use { it.moveToFirst() }
            if (!stillUsed) deleteImportedPdfIfUnreferenced(path)
        }
        Unit
    }

    fun duplicateNotebook(id: String, done: (Result<String>) -> Unit) = submit(done) { db ->
        val source = checkNotNull(notebookSummary(db, id)) { "This notebook could not be found." }
        val newNotebookId = UUID.randomUUID().toString()
        db.beginTransaction()
        try {
            db.insertOrThrow(
                "notebooks",
                null,
                ContentValues().apply {
                    put("id", newNotebookId)
                    put("title", "${source.title} copy")
                    put("created_at", System.currentTimeMillis())
                    put("updated_at", System.currentTimeMillis())
                },
            )
            val sourcePages = queryPages(db, id)
            sourcePages.forEach { sourcePage ->
                val newPageId = UUID.randomUUID().toString()
                insertPage(db, sourcePage.copy(id = newPageId, notebookId = newNotebookId))
                db.rawQuery(
                    "SELECT position, brush_key, color_argb, size, input_data FROM strokes WHERE page_id=? ORDER BY position, rowid",
                    arrayOf(sourcePage.id),
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        db.insertOrThrow(
                            "strokes", null,
                            ContentValues().apply {
                                put("id", UUID.randomUUID().toString())
                                put("page_id", newPageId)
                                put("position", cursor.getInt(0))
                                put("brush_key", cursor.getString(1))
                                put("color_argb", cursor.getInt(2))
                                put("size", cursor.getFloat(3))
                                put("input_data", cursor.getBlob(4))
                            },
                        )
                    }
                }
                db.rawQuery(
                    "SELECT position, type, x, y, width, height, rotation, color_argb, fill_color_argb, size, payload, asset_path, font_size FROM page_objects WHERE page_id=? ORDER BY position, rowid",
                    arrayOf(sourcePage.id),
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        db.insertOrThrow(
                            "page_objects", null,
                            ContentValues().apply {
                                put("id", UUID.randomUUID().toString())
                                put("page_id", newPageId)
                                put("position", cursor.getInt(0))
                                put("type", cursor.getString(1))
                                put("x", cursor.getFloat(2))
                                put("y", cursor.getFloat(3))
                                put("width", cursor.getFloat(4))
                                put("height", cursor.getFloat(5))
                                put("rotation", cursor.getFloat(6))
                                put("color_argb", cursor.getInt(7))
                                put("fill_color_argb", cursor.getInt(8))
                                put("size", cursor.getFloat(9))
                                put("payload", cursor.getString(10))
                                put("asset_path", cursor.getString(11))
                                put("font_size", cursor.getFloat(12))
                            },
                        )
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        newNotebookId
    }

    fun pages(notebookId: String, done: (Result<List<PageListItem>>) -> Unit) = submit(done) { db ->
        db.rawQuery(
            "SELECT id, page_number, template, is_bookmarked FROM pages WHERE notebook_id=? ORDER BY page_number",
            arrayOf(notebookId),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(PageListItem(cursor.getString(0), cursor.getInt(1), cursor.getString(2), cursor.getInt(3) != 0))
                }
            }
        }
    }

    fun duplicatePage(pageId: String, done: (Result<String>) -> Unit) = submit(done) { db ->
        val source = db.rawQuery(
            "SELECT id, notebook_id, page_number, template, pdf_path, pdf_page_index, width_points, height_points, background_color FROM pages WHERE id=?",
            arrayOf(pageId),
        ).use { cursor -> check(cursor.moveToFirst()) { "This page could not be found." }; cursor.toPage() }
        val duplicateId = UUID.randomUUID().toString()
        db.beginTransaction()
        try {
            val nextPageNumber = db.rawQuery(
                "SELECT COALESCE(MAX(page_number),0)+1 FROM pages WHERE notebook_id=?",
                arrayOf(source.notebookId),
            ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
            insertPage(db, source.copy(id = duplicateId, pageNumber = nextPageNumber))
            db.rawQuery(
                "SELECT position, brush_key, color_argb, size, input_data FROM strokes WHERE page_id=? ORDER BY position, rowid",
                arrayOf(pageId),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    db.insertOrThrow("strokes", null, ContentValues().apply {
                        put("id", UUID.randomUUID().toString())
                        put("page_id", duplicateId)
                        put("position", cursor.getInt(0))
                        put("brush_key", cursor.getString(1))
                        put("color_argb", cursor.getInt(2))
                        put("size", cursor.getFloat(3))
                        put("input_data", cursor.getBlob(4))
                    })
                }
            }
            copyObjects(db, pageId, duplicateId)
            touchNotebookForPage(db, pageId)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        duplicateId
    }

    fun deletePage(pageId: String, done: (Result<Unit>) -> Unit) = submit(done) { db ->
        val notebookId = db.rawQuery("SELECT notebook_id FROM pages WHERE id=?", arrayOf(pageId)).use {
            check(it.moveToFirst()) { "This page could not be found." }
            it.getString(0)
        }
        db.beginTransaction()
        try {
            val count = db.rawQuery("SELECT COUNT(*) FROM pages WHERE notebook_id=?", arrayOf(notebookId)).use {
                it.moveToFirst(); it.getInt(0)
            }
            require(count > 1) { "A notebook must keep at least one page." }
            check(db.delete("pages", "id=?", arrayOf(pageId)) == 1) { "This page could not be found." }
            renumberPages(db, notebookId)
            db.update("notebooks", ContentValues().apply { put("updated_at", System.currentTimeMillis()) }, "id=?", arrayOf(notebookId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        Unit
    }

    fun movePage(pageId: String, newIndex: Int, done: (Result<Unit>) -> Unit) = submit(done) { db ->
        val notebookId = db.rawQuery("SELECT notebook_id FROM pages WHERE id=?", arrayOf(pageId)).use {
            check(it.moveToFirst()) { "This page could not be found." }
            it.getString(0)
        }
        db.beginTransaction()
        try {
            val ordered = db.rawQuery("SELECT id FROM pages WHERE notebook_id=? ORDER BY page_number", arrayOf(notebookId)).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }.toMutableList()
            val oldIndex = ordered.indexOf(pageId)
            check(oldIndex >= 0) { "This page could not be found." }
            val target = newIndex.coerceIn(0, ordered.lastIndex)
            if (oldIndex != target) {
                ordered.removeAt(oldIndex)
                ordered.add(target, pageId)
                ordered.forEachIndexed { index, id ->
                    db.update("pages", ContentValues().apply { put("page_number", -(index + 1)) }, "id=?", arrayOf(id))
                }
                ordered.forEachIndexed { index, id ->
                    db.update("pages", ContentValues().apply { put("page_number", index + 1) }, "id=?", arrayOf(id))
                }
                db.update("notebooks", ContentValues().apply { put("updated_at", System.currentTimeMillis()) }, "id=?", arrayOf(notebookId))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        Unit
    }

    fun updatePageTemplate(pageId: String, template: String, done: (Result<Unit>) -> Unit) = submit(done) { db ->
        require(PageTemplates.all.any { it.id == template }) { "Choose a built-in paper template." }
        val changed = db.update("pages", ContentValues().apply { put("template", template) }, "id=? AND pdf_path IS NULL", arrayOf(pageId))
        check(changed == 1) { "This page is missing or belongs to an imported PDF." }
        touchNotebookForPage(db, pageId)
        Unit
    }

    fun setPageBookmark(pageId: String, bookmarked: Boolean, done: (Result<Unit>) -> Unit) = submit(done) { db ->
        val changed = db.update("pages", ContentValues().apply { put("is_bookmarked", if (bookmarked) 1 else 0) }, "id=?", arrayOf(pageId))
        check(changed == 1) { "This page could not be found." }
        Unit
    }

    fun addPage(
        notebookId: String,
        template: String,
        done: (Result<String>) -> Unit,
    ) = addPage(notebookId, template, LETTER_WIDTH, LETTER_HEIGHT, done)

    fun addPage(
        notebookId: String,
        template: String,
        widthPoints: Float,
        heightPoints: Float,
        done: (Result<String>) -> Unit,
    ) = submit(done) { db ->
        require(PageTemplates.all.any { it.id == template }) { "Choose a built-in paper template." }
        require(widthPoints.isFinite() && heightPoints.isFinite() && widthPoints in 100f..14_400f && heightPoints in 100f..14_400f) {
            "Page dimensions must be between 100 and 14,400 points."
        }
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
                    widthPoints = widthPoints.coerceIn(100f, 14_400f),
                    heightPoints = heightPoints.coerceIn(100f, 14_400f),
                ),
            )
            db.update("notebooks", ContentValues().apply { put("updated_at", now) }, "id=?", arrayOf(notebookId))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        pageId
    }

    fun addObjects(pageId: String, objects: List<StoredObject>, done: (Result<Unit>) -> Unit) = submit(done) { db ->
        if (objects.isNotEmpty()) {
            db.beginTransaction()
            try {
                check(db.rawQuery("SELECT 1 FROM pages WHERE id=?", arrayOf(pageId)).use { it.moveToFirst() }) {
                    "This page could not be found."
                }
                objects.forEach { insertObject(db, pageId, it) }
                touchNotebookForPage(db, pageId)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        Unit
    }

    fun deleteObjects(pageId: String, ids: Set<String>, done: (Result<Unit>) -> Unit) = submit(done) { db ->
        if (ids.isNotEmpty()) {
            db.beginTransaction()
            try {
                ids.toList().chunked(400).forEach { chunk ->
                    val placeholders = List(chunk.size) { "?" }.joinToString(",")
                    db.delete("page_objects", "page_id=? AND id IN ($placeholders)", arrayOf(pageId) + chunk)
                }
                touchNotebookForPage(db, pageId)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        Unit
    }

    fun replacePageContent(pageId: String, content: PageContent, done: (Result<Unit>) -> Unit) = submit(done) { db ->
        val encoded = content.strokes.map { it.withEncodedInputs() }
        db.beginTransaction()
        try {
            check(db.rawQuery("SELECT 1 FROM pages WHERE id=?", arrayOf(pageId)).use { it.moveToFirst() }) {
                "This page could not be found."
            }
            db.delete("strokes", "page_id=?", arrayOf(pageId))
            db.delete("page_objects", "page_id=?", arrayOf(pageId))
            encoded.forEachIndexed { index, stroke -> insertStroke(db, pageId, stroke, index) }
            content.objects.forEachIndexed { index, objectRecord -> insertObject(db, pageId, objectRecord.copy(position = index)) }
            touchNotebookForPage(db, pageId)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        Unit
    }

    fun loadPage(pageId: String, done: (Result<LoadedPage>) -> Unit) = submit(done) { db ->
        val pageAndTitle = db.rawQuery(
            """SELECT p.id, p.notebook_id, p.page_number, p.template, p.pdf_path,
                p.pdf_page_index, p.width_points, p.height_points, p.background_color, n.title
                FROM pages p JOIN notebooks n ON n.id=p.notebook_id WHERE p.id=?""".trimIndent(),
            arrayOf(pageId),
        ).use { cursor ->
            check(cursor.moveToFirst()) { "This page could not be found." }
            val page = cursor.toPage()
            page to cursor.getString(9)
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
        val objects = loadObjects(db, pageId)
        LoadedPage(pageAndTitle.first, pageAndTitle.second, strokes, skipped, objects)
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
                (SELECT p.template FROM pages p WHERE p.notebook_id=n.id ORDER BY p.page_number LIMIT 1),
                n.is_favorite, n.trashed_at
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
                isFavorite = cursor.getInt(6) != 0,
                trashedAt = if (cursor.isNull(7)) null else cursor.getLong(7),
            )
        }

    private fun queryPages(db: SQLiteDatabase, notebookId: String): List<NotePage> =
        db.rawQuery(
            "SELECT id, notebook_id, page_number, template, pdf_path, pdf_page_index, width_points, height_points, background_color FROM pages WHERE notebook_id=? ORDER BY page_number",
            arrayOf(notebookId),
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toPage()) } }

    private fun loadPage(db: SQLiteDatabase, pageId: String, title: String): LoadedPage {
        val page = db.rawQuery(
            "SELECT id, notebook_id, page_number, template, pdf_path, pdf_page_index, width_points, height_points, background_color FROM pages WHERE id=?",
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
        return LoadedPage(page, title, strokes, skipped, loadObjects(db, pageId))
    }

    private fun loadObjects(db: SQLiteDatabase, pageId: String): List<StoredObject> =
        db.rawQuery(
            "SELECT id, type, position, x, y, width, height, rotation, color_argb, fill_color_argb, size, payload, asset_path, font_size FROM page_objects WHERE page_id=? ORDER BY position, rowid",
            arrayOf(pageId),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(
                    StoredObject(
                        id = cursor.getString(0),
                        type = cursor.getString(1),
                        position = cursor.getInt(2),
                        x = cursor.getFloat(3),
                        y = cursor.getFloat(4),
                        width = cursor.getFloat(5),
                        height = cursor.getFloat(6),
                        rotation = cursor.getFloat(7),
                        colorArgb = cursor.getInt(8),
                        fillColorArgb = cursor.getInt(9),
                        size = cursor.getFloat(10),
                        payload = cursor.getString(11).orEmpty(),
                        assetPath = if (cursor.isNull(12)) null else cursor.getString(12),
                        fontSize = cursor.getFloat(13),
                    ),
                )
            }
        }

    private fun validateObject(record: StoredObject) {
        require(record.type in setOf("shape", "text", "image")) { "Unsupported page object type." }
        require(record.position >= 0) { "Object order must be a non-negative value." }
        require(
            record.x.isFinite() && record.y.isFinite() && record.width.isFinite() && record.height.isFinite() &&
                record.rotation.isFinite() && record.size.isFinite() && record.fontSize.isFinite(),
        ) { "Object dimensions must be finite values." }
        require(
            record.x in -14_400f..14_400f && record.y in -14_400f..14_400f &&
                kotlin.math.abs(record.width) <= 14_400f && kotlin.math.abs(record.height) <= 14_400f,
        ) { "Object dimensions exceed the supported page range." }
        require(record.size in 0.5f..128f && record.fontSize in 6f..144f) { "Object style is outside the supported range." }
        require(record.payload.length <= 4_000) { "Object content is too long." }
        if (record.type == "shape") require(record.payload in setOf("rect", "ellipse", "line", "arrow")) {
            "Unsupported shape type."
        }
    }

    private fun insertObject(db: SQLiteDatabase, pageId: String, record: StoredObject, position: Int = record.position) {
        validateObject(record)
        db.insertOrThrow(
            "page_objects",
            null,
            ContentValues().apply {
                put("id", record.id)
                put("page_id", pageId)
                put("position", position)
                put("type", record.type)
                put("x", record.x)
                put("y", record.y)
                put("width", record.width)
                put("height", record.height)
                put("rotation", record.rotation)
                put("color_argb", record.colorArgb)
                put("fill_color_argb", record.fillColorArgb)
                put("size", record.size)
                put("payload", record.payload)
                put("asset_path", record.assetPath)
                put("font_size", record.fontSize)
            },
        )
    }

    private fun copyObjects(db: SQLiteDatabase, sourcePageId: String, targetPageId: String) {
        loadObjects(db, sourcePageId).forEach { source ->
            insertObject(db, targetPageId, source.copy(id = UUID.randomUUID().toString()))
        }
    }

    private fun deleteImportedPdfIfUnreferenced(path: String) {
        try {
            val importsRoot = File(appContext.filesDir, "imports").canonicalFile
            val candidate = File(appContext.filesDir, path).canonicalFile
            if (candidate.parentFile == importsRoot && candidate.extension.equals("pdf", ignoreCase = true)) {
                candidate.delete()
            }
        } catch (_: Exception) {
            // A missing or invalid attachment must not turn a completed notebook deletion into a failure.
        }
    }

    private fun renumberPages(db: SQLiteDatabase, notebookId: String) {
        val ids = db.rawQuery("SELECT id FROM pages WHERE notebook_id=? ORDER BY page_number", arrayOf(notebookId)).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        ids.forEachIndexed { index, id ->
            db.update("pages", ContentValues().apply { put("page_number", index + 1) }, "id=?", arrayOf(id))
        }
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
                put("background_color", page.backgroundColor)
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
        backgroundColor = if (columnCount > 8 && !isNull(8)) getInt(8) else 0xffffffff.toInt(),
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
                    updated_at INTEGER NOT NULL,
                    is_favorite INTEGER NOT NULL DEFAULT 0,
                    trashed_at INTEGER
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
                    background_color INTEGER NOT NULL DEFAULT -1,
                    is_bookmarked INTEGER NOT NULL DEFAULT 0,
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
            db.execSQL(
                """CREATE TABLE page_objects (
                    id TEXT PRIMARY KEY NOT NULL,
                    page_id TEXT NOT NULL REFERENCES pages(id) ON DELETE CASCADE,
                    position INTEGER NOT NULL,
                    type TEXT NOT NULL,
                    x REAL NOT NULL,
                    y REAL NOT NULL,
                    width REAL NOT NULL,
                    height REAL NOT NULL,
                    rotation REAL NOT NULL DEFAULT 0,
                    color_argb INTEGER NOT NULL,
                    fill_color_argb INTEGER NOT NULL DEFAULT 0,
                    size REAL NOT NULL DEFAULT 2,
                    payload TEXT NOT NULL DEFAULT '',
                    asset_path TEXT,
                    font_size REAL NOT NULL DEFAULT 18
                )""".trimIndent(),
            )
            db.execSQL("CREATE INDEX index_pages_notebook ON pages(notebook_id, page_number)")
            db.execSQL("CREATE INDEX index_strokes_page ON strokes(page_id, position)")
            db.execSQL("CREATE INDEX index_objects_page ON page_objects(page_id, position)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE notebooks ADD COLUMN is_favorite INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE notebooks ADD COLUMN trashed_at INTEGER")
                db.execSQL("ALTER TABLE pages ADD COLUMN background_color INTEGER NOT NULL DEFAULT -1")
                db.execSQL("ALTER TABLE pages ADD COLUMN is_bookmarked INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """CREATE TABLE page_objects (
                        id TEXT PRIMARY KEY NOT NULL,
                        page_id TEXT NOT NULL REFERENCES pages(id) ON DELETE CASCADE,
                        position INTEGER NOT NULL,
                        type TEXT NOT NULL,
                        x REAL NOT NULL,
                        y REAL NOT NULL,
                        width REAL NOT NULL,
                        height REAL NOT NULL,
                        rotation REAL NOT NULL DEFAULT 0,
                        color_argb INTEGER NOT NULL,
                        fill_color_argb INTEGER NOT NULL DEFAULT 0,
                        size REAL NOT NULL DEFAULT 2,
                        payload TEXT NOT NULL DEFAULT '',
                        asset_path TEXT,
                        font_size REAL NOT NULL DEFAULT 18
                    )""".trimIndent(),
                )
                db.execSQL("CREATE INDEX index_objects_page ON page_objects(page_id, position)")
            }
        }

        private companion object {
            const val DB_NAME = "opennotes.db"
            const val DB_VERSION = 2
        }
    }

    companion object {
        const val LETTER_WIDTH = 612f
        const val LETTER_HEIGHT = 792f
    }
}
