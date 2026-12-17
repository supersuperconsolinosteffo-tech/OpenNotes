package com.opennotes.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

object UiColors {
    val inkBlue = Color.rgb(52, 82, 196)
    val inkBlueDark = Color.rgb(39, 62, 158)
    val canvas = Color.rgb(232, 235, 241)
    val appBackground = Color.rgb(246, 247, 250)
    val text = Color.rgb(36, 42, 55)
    val muted = Color.rgb(111, 119, 134)
    val line = Color.rgb(225, 228, 235)
    val card = Color.WHITE
    val accentSoft = Color.rgb(235, 239, 255)
    val green = Color.rgb(40, 138, 101)
    val red = Color.rgb(194, 71, 74)
}

fun Context.dp(value: Float): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
fun Context.dp(value: Int): Int = dp(value.toFloat())

fun roundedBackground(
    color: Int,
    radiusPx: Float,
    strokeColor: Int? = null,
    strokeWidthPx: Int = 1,
): GradientDrawable = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radiusPx
    if (strokeColor != null) setStroke(strokeWidthPx.coerceAtLeast(1), strokeColor)
}

fun actionButton(
    context: Context,
    label: String,
    primary: Boolean = false,
    compact: Boolean = false,
): Button = Button(context).apply {
    text = label
    textSize = if (compact) 12f else 14f
    setTextColor(if (primary) Color.WHITE else UiColors.text)
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    isAllCaps = false
    minWidth = 0
    minimumWidth = 0
    minimumHeight = context.dp(if (compact) 38 else 44)
    setPadding(context.dp(if (compact) 10 else 15), 0, context.dp(if (compact) 10 else 15), 0)
    background = roundedBackground(
        if (primary) UiColors.inkBlue else Color.WHITE,
        context.dp(12).toFloat(),
        if (primary) null else UiColors.line,
        context.dp(1),
    )
    stateListAnimator = null
    elevation = 0f
    contentDescription = label
    gravity = Gravity.CENTER
}

fun titleText(context: Context, value: String, size: Float = 18f): TextView = TextView(context).apply {
    text = value
    textSize = size
    setTextColor(UiColors.text)
    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    gravity = Gravity.CENTER_VERTICAL
    includeFontPadding = false
}

fun bodyText(context: Context, value: String, size: Float = 14f): TextView = TextView(context).apply {
    text = value
    textSize = size
    setTextColor(UiColors.muted)
    gravity = Gravity.CENTER_VERTICAL
    includeFontPadding = false
}

fun horizontalRow(context: Context, spacingPx: Int = 0): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    if (spacingPx > 0) {
        setDividerDrawable(GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setSize(spacingPx, 1)
        })
        setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE)
    }
}

fun verticalColumn(context: Context): LinearLayout = LinearLayout(context).apply {
    orientation = LinearLayout.VERTICAL
}

fun setWeight(params: ViewGroup.LayoutParams, weight: Float = 1f): LinearLayout.LayoutParams =
    (params as? LinearLayout.LayoutParams ?: LinearLayout.LayoutParams(params)).apply {
        this.weight = weight
    }

fun View.setAccessible(label: String) {
    contentDescription = label
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
}
