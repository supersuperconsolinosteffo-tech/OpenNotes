package com.opennotes.app.data

import androidx.ink.storage.encode
import androidx.ink.strokes.Stroke
import java.util.UUID

object PageTemplates {
    const val BLANK = "blank"
    const val DOTS = "dots"
    const val RULED = "ruled"
    const val GRAPH = "graph"

    fun label(value: String): String = when (value) {
        BLANK -> "Blank"
        RULED -> "Ruled"
        GRAPH -> "Graph"
        else -> "Dotted"
    }
}

data class NotebookSummary(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val pageCount: Int,
    val firstPageId: String,
    val firstTemplate: String,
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
)

data class PageListItem(
    val id: String,
    val pageNumber: Int,
    val template: String,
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

data class LoadedPage(
    val page: NotePage,
    val notebookTitle: String,
    val strokes: List<StoredStroke>,
    val skippedStrokeCount: Int = 0,
)

data class ImportedPdfPage(val widthPoints: Float, val heightPoints: Float)
