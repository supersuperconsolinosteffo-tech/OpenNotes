package com.opennotes.app

import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import com.opennotes.app.data.NotebookRepository
import com.opennotes.app.data.NotebookSummary
import com.opennotes.app.data.PageTemplates
import com.opennotes.app.data.PdfFiles
import com.opennotes.app.ui.EditorScreen
import com.opennotes.app.ui.LibraryScreen
import com.opennotes.app.ui.UiColors
import com.opennotes.app.ui.bodyText
import com.opennotes.app.ui.dp
import com.opennotes.app.ui.titleText
import com.opennotes.app.ui.verticalColumn
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private val repository: NotebookRepository
        get() = (application as OpenNotesApp).repository
    private val mainHandler = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "OpenNotes-Documents").apply { isDaemon = true }
    }

    private lateinit var pdfImportLauncher: ActivityResultLauncher<Array<String>>
    private lateinit var pdfCreateLauncher: ActivityResultLauncher<String>
    private var libraryScreen: LibraryScreen? = null
    private var editorScreen: EditorScreen? = null
    private var exportReadyFile: File? = null
    private val inkRenderer by lazy { CanvasStrokeRenderer.create() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pdfImportLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) importPdf(uri)
        }
        pdfCreateLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
            writeExportTo(uri)
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = UiColors.appBackground
        window.navigationBarColor = UiColors.appBackground
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (editorScreen != null) showLibrary() else finish()
            }
        })
        showLibrary()
    }

    override fun onResume() {
        super.onResume()
        if (editorScreen == null) libraryScreen?.refresh()
    }

    private fun showLibrary() {
        editorScreen?.dispose()
        editorScreen = null
        val library = LibraryScreen(
            context = this,
            repository = repository,
            renderer = inkRenderer,
            onCreate = ::showCreateNotebookDialog,
            onImportPdf = { pdfImportLauncher.launch(arrayOf("application/pdf")) },
            onOpen = { openNotebook(it.id) },
            onRename = ::showRenameDialog,
        )
        libraryScreen = library
        setRoot(library)
    }

    private fun setRoot(view: View) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiColors.appBackground)
            addView(view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { target, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            target.setPadding(
                maxOf(bars.left, cutout.left),
                maxOf(bars.top, cutout.top),
                maxOf(bars.right, cutout.right),
                maxOf(bars.bottom, cutout.bottom),
            )
            insets
        }
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    private fun showCreateNotebookDialog() {
        val content = verticalColumn(this).apply {
            setPadding(dp(20), dp(6), dp(20), 0)
        }
        val title = EditText(this).apply {
            hint = "Notebook name"
            setText("My notebook")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        content.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48)))
        content.addView(bodyText(this, "Choose a page style", 13f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38)).apply {
            topMargin = dp(8)
        })
        val radioGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val templates = listOf(
            "Dotted" to PageTemplates.DOTS,
            "Ruled" to PageTemplates.RULED,
            "Graph" to PageTemplates.GRAPH,
            "Blank" to PageTemplates.BLANK,
        )
        templates.forEachIndexed { index, (label, value) ->
            radioGroup.addView(RadioButton(this).apply {
                text = label
                tag = value
                isChecked = index == 0
                setTextColor(UiColors.text)
                textSize = 14f
                minHeight = dp(40)
            })
        }
        content.addView(radioGroup)

        val dialog = AlertDialog.Builder(this)
            .setTitle("New notebook")
            .setView(content)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = title.text?.toString()?.trim().orEmpty()
                if (name.isEmpty()) {
                    title.error = "Enter a notebook name"
                    return@setOnClickListener
                }
                val template = radioGroup.findViewById<RadioButton>(radioGroup.checkedRadioButtonId)
                    ?.tag as? String ?: PageTemplates.DOTS
                dialog.dismiss()
                repository.createNotebook(name, template) { result ->
                    result.onSuccess(::openNotebook)
                        .onFailure { showToast("Could not create the notebook: ${it.message ?: "storage error"}") }
                }
            }
        }
        dialog.show()
    }

    private fun showRenameDialog(notebook: NotebookSummary) {
        val input = EditText(this).apply {
            setText(notebook.title)
            setSelection(text.length)
            hint = "Notebook name"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Rename notebook")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = input.text?.toString()?.trim().orEmpty()
                if (name.isBlank()) {
                    input.error = "Enter a name"
                    return@setOnClickListener
                }
                repository.renameNotebook(notebook.id, name) { result ->
                    result.onSuccess { libraryScreen?.refresh(); dialog.dismiss() }
                        .onFailure { showToast(it.message ?: "Could not rename the notebook.") }
                }
            }
        }
        dialog.show()
    }

    private fun openNotebook(notebookId: String) {
        repository.notebook(notebookId) { summaryResult ->
            summaryResult.onSuccess { summary ->
                if (summary == null) {
                    showToast("This notebook could not be found.")
                    libraryScreen?.refresh()
                    return@onSuccess
                }
                repository.loadPage(summary.firstPageId) { pageResult ->
                    pageResult.onSuccess { showEditor(summary, it) }
                        .onFailure { showToast(it.message ?: "Could not open this notebook.") }
                }
            }.onFailure { showToast(it.message ?: "Could not open this notebook.") }
        }
    }

    private fun showEditor(summary: NotebookSummary, page: com.opennotes.app.data.LoadedPage) {
        libraryScreen = null
        editorScreen?.dispose()
        val editor = EditorScreen(
            context = this,
            repository = repository,
            renderer = inkRenderer,
            initialNotebook = summary,
            initialPage = page,
            onBack = ::showLibrary,
            onImportPdf = { pdfImportLauncher.launch(arrayOf("application/pdf")) },
            onExportPdf = { title -> requestExport(summary.id, title) },
            onSharePdf = { title -> shareNotebook(summary.id, title) },
            onError = ::showToast,
        )
        editorScreen = editor
        setRoot(editor)
    }

    private fun importPdf(uri: Uri) {
        showToast("Importing PDF…")
        work.execute {
            try {
                val sourceName = displayName(uri)
                val titleFromUri = sourceName.substringBeforeLast('.', sourceName).ifBlank { "Imported PDF" }
                val imported = PdfFiles.importPdf(this, uri)
                repository.createImportedPdfNotebook(titleFromUri, imported.relativePath, imported.pages) { result ->
                    result.onSuccess { notebookId ->
                        libraryScreen?.refresh()
                        openNotebook(notebookId)
                        showToast("PDF imported and ready to annotate")
                    }.onFailure { failure ->
                        File(filesDir, imported.relativePath).delete()
                        showToast("Could not save the imported PDF: ${failure.message ?: "storage error"}")
                    }
                }
            } catch (failure: Exception) {
                mainHandler.post { showToast("Could not import this PDF: ${failure.message ?: "file error"}") }
            }
        }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) return cursor.getString(index).orEmpty()
            }
        }
        return "Imported PDF"
    }

    private fun requestExport(notebookId: String, title: String) {
        showToast("Preparing PDF…")
        exportNotebook(notebookId, title, share = false)
    }

    private fun shareNotebook(notebookId: String, title: String) {
        showToast("Preparing PDF…")
        exportNotebook(notebookId, title, share = true)
    }

    private fun exportNotebook(notebookId: String, title: String, share: Boolean) {
        repository.loadNotebookForExport(notebookId) { result ->
            result.onSuccess { (summary, pages) ->
                work.execute {
                    val export = try {
                        PdfFiles.exportNotebook(this, pages, CanvasStrokeRenderer.create())
                    } catch (failure: Exception) {
                        mainHandler.post { showToast("PDF export failed: ${failure.message ?: "render error"}") }
                        return@execute
                    }
                    mainHandler.post {
                        if (share) {
                            shareFile(export)
                        } else {
                            exportReadyFile = export
                            pdfCreateLauncher.launch("${safeFileName(title.ifBlank { summary.title })}.pdf")
                        }
                    }
                }
            }.onFailure { showToast("Could not prepare the PDF: ${it.message ?: "storage error"}") }
        }
    }

    private fun writeExportTo(destination: Uri?) {
        val source = exportReadyFile
        exportReadyFile = null
        if (source == null) return
        if (destination == null) {
            source.delete()
            return
        }
        work.execute {
            try {
                val output = contentResolver.openOutputStream(destination, "w")
                    ?: throw IOException("The chosen destination could not be opened.")
                source.inputStream().use { input -> output.use { input.copyTo(it) } }
                mainHandler.post { showToast("PDF exported") }
            } catch (failure: Exception) {
                mainHandler.post { showToast("Could not write the PDF: ${failure.message ?: "file error"}") }
            } finally {
                source.delete()
            }
        }
    }

    private fun shareFile(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(contentResolver, "OpenNotes PDF", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.share_chooser)))
        } catch (failure: Exception) {
            showToast("Could not share the PDF: ${failure.message ?: "sharing error"}")
        }
    }

    private fun safeFileName(value: String): String = value
        .replace(Regex("[^A-Za-z0-9 _-]"), "")
        .trim()
        .replace(Regex("\\s+"), "-")
        .take(64)
        .ifBlank { "OpenNotes" }

    private fun showToast(message: String) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        } else {
            mainHandler.post { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
        }
    }

    override fun onDestroy() {
        editorScreen?.dispose()
        work.shutdown()
        super.onDestroy()
    }
}
