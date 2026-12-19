package com.opennotes.app.data

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteConstraintException
import android.database.sqlite.SQLiteDatabase
import androidx.ink.storage.decode
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInput
import androidx.ink.strokes.StrokeInputBatch
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.opennotes.app.ink.InkBrushes
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Exercises the real SQLite schema and AndroidX Ink native codec on a device or emulator. */
@RunWith(AndroidJUnit4::class)
class NotebookRepositoryInstrumentedTest {
    private lateinit var appContext: Context
    private lateinit var repository: NotebookRepository

    @Before
    fun setUp() {
        // Use a dedicated target-app database file; the wrapper redirects the repository's default
        // opennotes.db name so these persistence tests never touch a user's notebook database.
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        appContext = TestDatabaseContext(targetContext)
        val databaseDirectory = checkNotNull(appContext.getDatabasePath(DATABASE_NAME).parentFile)
        check(databaseDirectory.isDirectory || databaseDirectory.mkdirs()) {
            "Could not create the isolated test database directory: $databaseDirectory"
        }
        synchronized(sharedRepositoryLock) {
            if (sharedRepository == null) {
                appContext.deleteDatabase(DATABASE_NAME)
                sharedRepository = NotebookRepository(appContext)
            }
            repository = checkNotNull(sharedRepository)
        }
    }

    @Test
    fun testAppendEncodesDeferredInputsAndReadBackPreservesTheInkBlob() {
        val pageId = createPage()
        val pending = newStroke(position = 7, xOffset = 11f)
        assertNull("new strokes should defer serialization", pending.encodedInputs)

        awaitResult { repository.appendStrokes(pageId, listOf(pending), it) }.getOrThrow()
        assertNull("the immutable pending model need not be mutated", pending.encodedInputs)

        val storedBytes = readInputBlob(pending.id)
        assertTrue("encoded Ink input should not be empty", storedBytes.isNotEmpty())
        val decodedBytes = StrokeInputBatch.decode(storedBytes)
        assertEquals(2, decodedBytes.size)
        assertEquals(11f, decodedBytes[0].x, 0.001f)
        assertEquals(21f, decodedBytes[1].x, 0.001f)

        val loaded = awaitResult { repository.loadPage(pageId, it) }.getOrThrow()
        assertEquals(0, loaded.skippedStrokeCount)
        assertEquals(1, loaded.strokes.size)
        assertEquals(pending.id, loaded.strokes.single().id)
        assertNotNull(loaded.strokes.single().encodedInputs)
        assertTrue(
            "read should retain the exact stored representation",
            storedBytes.contentEquals(checkNotNull(loaded.strokes.single().encodedInputs)),
        )
        assertEquals(2, loaded.strokes.single().stroke.inputs.size)
        assertEquals(11f, loaded.strokes.single().stroke.inputs[0].x, 0.001f)
    }

    @Test
    fun testReplaceReplacesAllRowsAndReadBackUsesTheReplacement() {
        val pageId = createPage()
        val oldStrokes = listOf(newStroke(position = 0, xOffset = 10f), newStroke(position = 1, xOffset = 30f))
        awaitResult { repository.appendStrokes(pageId, oldStrokes, it) }.getOrThrow()

        val replacement = newStroke(position = 99, xOffset = 70f)
        awaitResult { repository.replaceStrokes(pageId, listOf(replacement), it) }.getOrThrow()

        val loaded = awaitResult { repository.loadPage(pageId, it) }.getOrThrow()
        assertEquals(0, loaded.skippedStrokeCount)
        assertEquals(1, loaded.strokes.size)
        assertEquals(replacement.id, loaded.strokes.single().id)
        assertEquals(0, loaded.strokes.single().position)
        assertEquals(70f, loaded.strokes.single().stroke.inputs[0].x, 0.001f)
        assertEquals(1, countRowsForPage(pageId))
    }

    @Test
    fun failedAppendRollsBackAllRowsAndReportsTheFailure() {
        val pageId = createPage()
        val duplicateId = newStroke(position = 0, xOffset = 40f)
        val duplicateRows = listOf(duplicateId, duplicateId.copy(position = 1))

        val result = awaitResult { repository.appendStrokes(pageId, duplicateRows, it) }

        assertTrue("a failed append must be reported", result.isFailure)
        assertEquals("the failed transaction must leave no partial rows", 0, countRowsForPage(pageId))
    }

    @Test
    fun failedReplaceRollsBackAndReportsTheFailure() {
        val pageId = createPage()
        val original = newStroke(position = 0, xOffset = 15f)
        awaitResult { repository.appendStrokes(pageId, listOf(original), it) }.getOrThrow()

        val duplicateId = newStroke(position = 0, xOffset = 40f)
        val duplicateRows = listOf(duplicateId, duplicateId.copy(position = 1))
        val result = awaitResult { repository.replaceStrokes(pageId, duplicateRows, it) }

        assertTrue("duplicate IDs must fail instead of silently deleting the old page", result.isFailure)
        val loaded = awaitResult { repository.loadPage(pageId, it) }.getOrThrow()
        assertEquals(1, loaded.strokes.size)
        assertEquals(original.id, loaded.strokes.single().id)
        assertEquals(15f, loaded.strokes.single().stroke.inputs[0].x, 0.001f)
    }

    @Test
    fun testMissingAndCorruptInputDataAreNotAcceptedAsValidStrokeRows() {
        val (notebookId, pageId) = createNotebookWithPage()
        // fromStroke deliberately has no encoded BLOB yet; append must encode it on the storage executor.
        val pending = newStroke(position = 0, xOffset = 5f)
        assertNull(pending.encodedInputs)
        awaitResult { repository.appendStrokes(pageId, listOf(pending), it) }.getOrThrow()
        assertTrue(readInputBlob(pending.id).isNotEmpty())

        val database = openDatabase()
        try {
            val missingRejected = try {
                database.execSQL("UPDATE strokes SET input_data=NULL WHERE id=?", arrayOf(pending.id))
                false
            } catch (_: SQLiteConstraintException) {
                true
            }
            assertTrue("the durable schema must reject missing input BLOBs", missingRejected)

            val corrupt = ContentValues().apply { put("input_data", byteArrayOf(0x01, 0x02, 0x03)) }
            assertEquals(1, database.update("strokes", corrupt, "id=?", arrayOf(pending.id)))
        } finally {
            database.close()
        }

        val loaded = awaitResult { repository.loadPage(pageId, it) }.getOrThrow()
        assertTrue("corrupt rows should be surfaced through the skipped count", loaded.strokes.isEmpty())
        assertEquals(1, loaded.skippedStrokeCount)

        val export = awaitResult { repository.loadNotebookForExport(notebookId, it) }
        assertTrue("export must not silently omit damaged strokes", export.isFailure)
        assertTrue(
            checkNotNull(export.exceptionOrNull()).message.orEmpty().contains("damaged stroke"),
        )
    }

    @Test
    fun testSubmittedAppendThenReplaceAreObservedInExecutorOrder() {
        val pageId = createPage()
        val first = newStroke(position = 0, xOffset = 10f)
        val second = newStroke(position = 0, xOffset = 50f)
        val appendResult = AtomicReference<Result<Unit>?>(null)
        val replaceResult = AtomicReference<Result<Unit>?>(null)
        val loadResult = AtomicReference<Result<LoadedPage>?>(null)
        val appendLatch = CountDownLatch(1)
        val replaceLatch = CountDownLatch(1)
        val loadLatch = CountDownLatch(1)

        repository.appendStrokes(pageId, listOf(first)) {
            appendResult.set(it)
            appendLatch.countDown()
        }
        repository.replaceStrokes(pageId, listOf(second)) {
            replaceResult.set(it)
            replaceLatch.countDown()
        }
        repository.loadPage(pageId) {
            loadResult.set(it)
            loadLatch.countDown()
        }

        assertTrue(appendLatch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertTrue(replaceLatch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertTrue(loadLatch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        checkNotNull(appendResult.get()).getOrThrow()
        checkNotNull(replaceResult.get()).getOrThrow()
        val loaded = checkNotNull(loadResult.get()).getOrThrow()
        assertEquals(1, loaded.strokes.size)
        assertEquals(second.id, loaded.strokes.single().id)
    }

    @Test
    fun testFavoriteTrashAndRestoreCollectionsKeepNotebookRowsConsistent() {
        val favoriteId = awaitResult { repository.createNotebook("Favorites row", PageTemplates.DOTS, it) }.getOrThrow()
        val regularId = awaitResult { repository.createNotebook("Regular row", PageTemplates.RULED, it) }.getOrThrow()

        awaitResult { repository.setFavorite(favoriteId, true, it) }.getOrThrow()
        val favorites = awaitResult { repository.listNotebooks(LibraryCollection.FAVORITES, it) }.getOrThrow()
        assertTrue(favorites.any { it.id == favoriteId && it.isFavorite })
        assertFalse(favorites.any { it.id == regularId })

        awaitResult { repository.moveNotebookToTrash(favoriteId, it) }.getOrThrow()
        val documents = awaitResult { repository.listNotebooks(LibraryCollection.DOCUMENTS, it) }.getOrThrow()
        val trash = awaitResult { repository.listNotebooks(LibraryCollection.TRASH, it) }.getOrThrow()
        assertFalse(documents.any { it.id == favoriteId })
        assertTrue(trash.any { it.id == favoriteId && it.trashedAt != null })
        assertFalse(awaitResult { repository.listNotebooks(LibraryCollection.FAVORITES, it) }.getOrThrow().any { it.id == favoriteId })

        awaitResult { repository.restoreNotebook(favoriteId, it) }.getOrThrow()
        val restored = awaitResult { repository.listNotebooks(LibraryCollection.DOCUMENTS, it) }.getOrThrow()
        assertTrue(restored.any { it.id == favoriteId && it.isFavorite && it.trashedAt == null })
    }

    @Test
    fun testNotebookDuplicateCopiesPageInkAndEditableObjectsWithNewIds() {
        val notebookId = awaitResult {
            repository.createNotebook("Duplicate source", PageTemplates.CORNELL, 595f, 842f, it)
        }.getOrThrow()
        val sourcePageId = checkNotNull(awaitResult { repository.notebook(notebookId, it) }.getOrThrow()).firstPageId
        val stroke = newStroke(position = 0, xOffset = 22f)
        val objectRecord = StoredObject(
            type = "text",
            position = 0,
            x = 30f,
            y = 40f,
            width = 200f,
            height = 80f,
            payload = "Copied with the page",
        )
        awaitResult { repository.appendStrokes(sourcePageId, listOf(stroke), it) }.getOrThrow()
        awaitResult { repository.addObjects(sourcePageId, listOf(objectRecord), it) }.getOrThrow()
        awaitResult { repository.addPage(notebookId, PageTemplates.GRAPH, 595f, 842f, it) }.getOrThrow()

        val duplicateId = awaitResult { repository.duplicateNotebook(notebookId, it) }.getOrThrow()
        val duplicate = checkNotNull(awaitResult { repository.notebook(duplicateId, it) }.getOrThrow())
        assertEquals(2, duplicate.pageCount)
        assertEquals(PageTemplates.CORNELL, duplicate.firstTemplate)
        assertEquals(595f, awaitResult { repository.loadPage(duplicate.firstPageId, it) }.getOrThrow().page.widthPoints, 0.001f)

        val copied = awaitResult { repository.loadPage(duplicate.firstPageId, it) }.getOrThrow()
        val source = awaitResult { repository.loadPage(sourcePageId, it) }.getOrThrow()
        assertEquals(1, copied.strokes.size)
        assertNotEquals(stroke.id, copied.strokes.single().id)
        assertTrue(checkNotNull(source.strokes.single().encodedInputs).contentEquals(checkNotNull(copied.strokes.single().encodedInputs)))
        assertEquals(1, copied.objects.size)
        assertNotEquals(objectRecord.id, copied.objects.single().id)
        assertEquals(objectRecord.payload, copied.objects.single().payload)
    }

    @Test
    fun testReplacePageContentAtomicallyReplacesInkAndEditableObjects() {
        val pageId = createPage()
        val originalStroke = newStroke(position = 0, xOffset = 12f)
        val originalObject = StoredObject(
            type = "text",
            position = 0,
            x = 20f,
            y = 30f,
            width = 140f,
            height = 50f,
            payload = "Original",
        )
        awaitResult { repository.appendStrokes(pageId, listOf(originalStroke), it) }.getOrThrow()
        awaitResult { repository.addObjects(pageId, listOf(originalObject), it) }.getOrThrow()

        val replacementStroke = newStroke(position = 8, xOffset = 52f)
        val replacementObject = StoredObject(
            type = "shape",
            position = 0,
            x = 44f,
            y = 48f,
            width = 96f,
            height = 72f,
            payload = "ellipse",
        )
        awaitResult {
            repository.replacePageContent(pageId, PageContent(listOf(replacementStroke), listOf(replacementObject)), it)
        }.getOrThrow()

        val loaded = awaitResult { repository.loadPage(pageId, it) }.getOrThrow()
        assertEquals(listOf(replacementStroke.id), loaded.strokes.map { it.id })
        assertEquals(0, loaded.strokes.single().position)
        assertEquals(listOf("ellipse"), loaded.objects.map { it.payload })
        assertFalse(loaded.objects.any { it.id == originalObject.id })
        assertFalse(loaded.strokes.any { it.id == originalStroke.id })
    }

    @Test
    fun invalidShapeObjectIsRejectedWithoutPartiallyAddingValidObjects() {
        val pageId = createPage()
        val valid = StoredObject(
            type = "text",
            position = 0,
            x = 20f,
            y = 30f,
            width = 140f,
            height = 50f,
            payload = "Valid",
        )
        val invalid = StoredObject(
            type = "shape",
            position = 1,
            x = 30f,
            y = 40f,
            width = 60f,
            height = 70f,
            payload = "not-a-shape",
        )

        val result = awaitResult { repository.addObjects(pageId, listOf(valid, invalid), it) }

        assertTrue("unsupported shape records must be rejected", result.isFailure)
        assertTrue(awaitResult { repository.loadPage(pageId, it) }.getOrThrow().objects.isEmpty())
    }

    @Test
    fun testPageDuplicateDeleteBookmarkAndOrderingOperations() {
        val notebookId = awaitResult { repository.createNotebook("Page tools", PageTemplates.DOTS, it) }.getOrThrow()
        val firstId = checkNotNull(awaitResult { repository.notebook(notebookId, it) }.getOrThrow()).firstPageId
        val secondId = awaitResult { repository.addPage(notebookId, PageTemplates.RULED, 595f, 842f, it) }.getOrThrow()
        awaitResult { repository.setPageBookmark(secondId, true, it) }.getOrThrow()
        val thirdId = awaitResult { repository.duplicatePage(secondId, it) }.getOrThrow()
        awaitResult { repository.movePage(thirdId, 0, it) }.getOrThrow()

        var pages = awaitResult { repository.pages(notebookId, it) }.getOrThrow()
        assertEquals(thirdId, pages.first().id)
        assertTrue(pages.any { it.id == secondId && it.isBookmarked })
        awaitResult { repository.deletePage(secondId, it) }.getOrThrow()
        pages = awaitResult { repository.pages(notebookId, it) }.getOrThrow()
        assertEquals(2, pages.size)
        assertEquals(listOf(1, 2), pages.map { it.pageNumber })
        assertTrue(pages.any { it.id == firstId })
    }

    private fun createPage(): String = createNotebookWithPage().second

    private fun createNotebookWithPage(): Pair<String, String> {
        val notebookId = awaitResult {
            repository.createNotebook("Persistence test", PageTemplates.DOTS, it)
        }.getOrThrow()
        val pageId = checkNotNull(
            awaitResult { repository.notebook(notebookId, it) }.getOrThrow(),
        ).firstPageId
        return notebookId to pageId
    }

    private fun newStroke(position: Int, xOffset: Float): StoredStroke {
        val inputs = MutableStrokeInputBatch()
            .add(StrokeInput.create(xOffset, 25f, 0L))
            .add(StrokeInput.create(xOffset + 10f, 35f, 1L))
            .toImmutable()
        val stroke = Stroke(InkBrushes.create(InkBrushes.PEN, 0xff25314b.toInt(), 2.4f), inputs)
        return StoredStroke.fromStroke(
            stroke = stroke,
            position = position,
            brushKey = InkBrushes.PEN,
            colorArgb = 0xff25314b.toInt(),
            size = 2.4f,
        )
    }

    private fun readInputBlob(strokeId: String): ByteArray {
        val database = openDatabase()
        try {
            return database.rawQuery(
                "SELECT input_data FROM strokes WHERE id=?",
                arrayOf(strokeId),
            ).use { cursor ->
                assertTrue("the appended row should exist", cursor.moveToFirst())
                assertFalse("the BLOB should not be SQL NULL", cursor.isNull(0))
                cursor.getBlob(0)
            }
        } finally {
            database.close()
        }
    }

    private fun countRowsForPage(pageId: String): Int {
        val database = openDatabase()
        try {
            return database.rawQuery(
                "SELECT COUNT(*) FROM strokes WHERE page_id=?",
                arrayOf(pageId),
            ).use { cursor ->
                assertTrue(cursor.moveToFirst())
                cursor.getInt(0)
            }
        } finally {
            database.close()
        }
    }

    private fun openDatabase(): SQLiteDatabase =
        appContext.openOrCreateDatabase(DATABASE_NAME, Context.MODE_PRIVATE, null)

    private fun <T> awaitResult(start: (((Result<T>) -> Unit) -> Unit)): Result<T> {
        val latch = CountDownLatch(1)
        val result = AtomicReference<Result<T>?>(null)
        start {
            result.set(it)
            latch.countDown()
        }
        assertTrue("repository callback timed out", latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS))
        return checkNotNull(result.get())
    }

    private companion object {
        const val DATABASE_NAME = "opennotes.instrumentation-test.db"
        const val TIMEOUT_SECONDS = 15L
        val sharedRepositoryLock = Any()
        var sharedRepository: NotebookRepository? = null
    }

    private class TestDatabaseContext(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getDatabasePath(name: String) =
            baseContext.getDatabasePath(testDatabaseName(name))

        override fun openOrCreateDatabase(
            name: String,
            mode: Int,
            factory: SQLiteDatabase.CursorFactory?,
        ): SQLiteDatabase = baseContext.openOrCreateDatabase(testDatabaseName(name), mode, factory)

        override fun openOrCreateDatabase(
            name: String,
            mode: Int,
            factory: SQLiteDatabase.CursorFactory?,
            errorHandler: DatabaseErrorHandler?,
        ): SQLiteDatabase =
            baseContext.openOrCreateDatabase(testDatabaseName(name), mode, factory, errorHandler)

        override fun deleteDatabase(name: String): Boolean =
            baseContext.deleteDatabase(testDatabaseName(name))

        private fun testDatabaseName(name: String): String =
            if (name == "opennotes.db") "opennotes.instrumentation-test.db" else name
    }
}
