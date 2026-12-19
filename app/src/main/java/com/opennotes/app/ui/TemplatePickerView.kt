package com.opennotes.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.opennotes.app.data.PageTemplates
import com.opennotes.app.data.PaperTemplateRenderer

/** A scrollable, categorized picker shared by notebook creation and page-template changes. */
class TemplatePickerView(
    context: Context,
    initialTemplate: String = PageTemplates.DOTS,
    private val onTemplateSelected: (String) -> Unit = {},
) : LinearLayout(context) {
    private val categoryNames = listOf("All") + PageTemplates.all.map { it.category }.distinct()
    private val categoryButtons = mutableListOf<Pair<String, TextView>>()
    private val grid = GridLayout(context).apply {
        columnCount = 3
        alignmentMode = GridLayout.ALIGN_BOUNDS
        useDefaultMargins = false
        setPadding(context.dp(2), context.dp(2), context.dp(2), context.dp(2))
    }
    private var selectedCategory = "All"
    var selectedTemplate: String = initialTemplate
        private set

    init {
        orientation = VERTICAL
        val categoryScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val categoryRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            setPadding(0, context.dp(2), 0, context.dp(8))
        }
        categoryNames.forEach { name ->
            val button = TextView(context).apply {
                text = name
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding(context.dp(14), 0, context.dp(14), 0)
                minHeight = context.dp(34)
                isClickable = true
                isFocusable = true
                contentDescription = "Show $name templates"
                setOnClickListener { selectCategory(name) }
            }
            categoryButtons += name to button
            categoryRow.addView(button, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(34)).apply {
                marginEnd = context.dp(7)
            })
        }
        categoryScroll.addView(categoryRow)
        addView(categoryScroll, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(44)))

        addView(TextView(context).apply {
            text = "Choose a paper template"
            textSize = 12f
            setTextColor(0xff777c87.toInt())
            setPadding(context.dp(2), 0, 0, context.dp(5))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val gridScroll = ScrollView(context).apply {
            isFillViewport = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            clipToPadding = false
            setPadding(0, 0, 0, context.dp(6))
        }
        gridScroll.addView(
            grid,
            android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
        addView(gridScroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        selectCategory("All")
    }

    private fun selectCategory(category: String) {
        selectedCategory = category
        categoryButtons.forEach { (name, button) ->
            val selected = name == category
            button.setTextColor(if (selected) Color.WHITE else 0xff505663.toInt())
            button.background = roundedBackground(
                if (selected) 0xff385bc9.toInt() else 0xffeceff4.toInt(),
                context.dp(17).toFloat(),
            )
        }
        rebuildGrid()
    }

    private fun rebuildGrid() {
        grid.removeAllViews()
        val templates = PageTemplates.all.filter { selectedCategory == "All" || it.category == selectedCategory }
        val horizontalSpacing = context.dp(8)
        val verticalSpacing = context.dp(9)
        templates.forEach { definition ->
            val card = TemplateCard(context, definition.id, definition.name, definition.subtitle, definition.id == selectedTemplate) {
                selectedTemplate = definition.id
                rebuildGrid()
                onTemplateSelected(definition.id)
            }
            val params = GridLayout.LayoutParams().apply {
                width = 0
                height = context.dp(148)
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(horizontalSpacing / 2, verticalSpacing / 2, horizontalSpacing / 2, verticalSpacing / 2)
            }
            grid.addView(card, params)
        }
    }
}

private class TemplateCard(
    context: Context,
    private val template: String,
    title: String,
    subtitle: String,
    selected: Boolean,
    private val onChoose: () -> Unit,
) : LinearLayout(context) {
    private val templateTitle = TextView(context)
    private val preview = TemplatePreview(context, template)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(context.dp(6), context.dp(6), context.dp(6), context.dp(5))
        isClickable = true
        isFocusable = true
        contentDescription = "$title. $subtitle"
        setOnClickListener { onChoose() }
        addView(preview, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        templateTitle.text = title
        templateTitle.textSize = 11f
        templateTitle.setTextColor(0xff2f3440.toInt())
        templateTitle.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        templateTitle.gravity = Gravity.CENTER
        templateTitle.maxLines = 1
        templateTitle.ellipsize = android.text.TextUtils.TruncateAt.END
        templateTitle.setPadding(0, context.dp(5), 0, 0)
        addView(templateTitle, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(25)))
        updateSelected(selected)
    }

    fun updateSelected(selected: Boolean) {
        background = GradientDrawable().apply {
            setColor(if (selected) 0xffeaf0ff.toInt() else 0xfff1f2f5.toInt())
            cornerRadius = context.dp(11).toFloat()
            setStroke(context.dp(if (selected) 2 else 1), if (selected) 0xff385bc9.toInt() else 0xffe1e3e8.toInt())
        }
    }
}

private class TemplatePreview(context: Context, private val template: String) : View(context) {
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x180d1830 }
    private val paperOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = context.dp(.6f).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pageWidth = 612f
        val pageHeight = 792f
        val pad = context.dp(3).toFloat()
        val scale = minOf((width - pad * 2) / pageWidth, (height - pad * 2) / pageHeight)
        if (scale <= 0f) return
        val left = (width - pageWidth * scale) / 2f
        val top = (height - pageHeight * scale) / 2f
        val save = canvas.save()
        canvas.translate(left + context.dp(1).toFloat(), top + context.dp(1).toFloat())
        canvas.scale(scale, scale)
        canvas.drawRoundRect(RectF(3f, 4f, pageWidth + 3f, pageHeight + 4f), 6f, 6f, shadow)
        PaperTemplateRenderer.draw(canvas, template, pageWidth, pageHeight)
        canvas.drawRect(0f, 0f, pageWidth, pageHeight, paperOutline)
        canvas.restoreToCount(save)
    }
}

/** Notebook creation dialog with template previews and common page-size presets. */
object NotebookCreationDialog {
    data class PageSize(val label: String, val width: Float, val height: Float)

    val pageSizes = listOf(
        PageSize("Letter · 8.5 × 11 in", 612f, 792f),
        PageSize("A4 · 210 × 297 mm", 595f, 842f),
        PageSize("A5 · 148 × 210 mm", 420f, 595f),
        PageSize("Letter landscape", 792f, 612f),
    )

    fun show(
        context: Context,
        onCreate: (title: String, template: String, width: Float, height: Float) -> Unit,
    ) {
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(20), context.dp(6), context.dp(20), 0)
        }
        val title = android.widget.EditText(context).apply {
            hint = "Notebook name"
            setText("My notebook")
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(true)
            setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
            background = roundedBackground(0xfff4f5f8.toInt(), context.dp(10).toFloat())
        }
        content.addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(48)))
        content.addView(TextView(context).apply {
            text = "Page size"
            textSize = 12f
            setTextColor(0xff727783.toInt())
            setPadding(context.dp(2), context.dp(9), 0, context.dp(4))
        })
        val sizeSpinner = android.widget.Spinner(context).apply {
            adapter = android.widget.ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                pageSizes.map { it.label },
            )
            setSelection(0)
        }
        content.addView(sizeSpinner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(42)))
        val picker = TemplatePickerView(context, PageTemplates.DOTS)
        content.addView(picker, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(345)).apply {
            topMargin = context.dp(4)
        })

        val dialog = android.app.AlertDialog.Builder(context)
            .setTitle("New notebook")
            .setView(content)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Create", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = title.text?.toString()?.trim().orEmpty()
                if (name.isBlank()) {
                    title.error = "Enter a notebook name"
                    return@setOnClickListener
                }
                val size = pageSizes.getOrElse(sizeSpinner.selectedItemPosition) { pageSizes.first() }
                dialog.dismiss()
                onCreate(name, picker.selectedTemplate, size.width, size.height)
            }
        }
        dialog.show()
    }
}
