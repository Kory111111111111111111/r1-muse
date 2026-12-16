package dev.cameronpak.muser1

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.Layout
import android.text.TextPaint
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.math.roundToInt

internal fun todayCardBackground(
    context: Context,
    fill: Int = MuseTheme.panel,
    radius: Int = MuseTheme.Shape.LARGE,
    stroke: Int = MuseTheme.panelStroke,
    strokeWidth: Int = 1,
): GradientDrawable = GradientDrawable().apply {
    val density = context.resources.displayMetrics.density
    cornerRadius = radius * density
    setColor(fill)
    setStroke((strokeWidth * density).roundToInt().coerceAtLeast(1), stroke)
}

internal fun todaySectionHeader(context: Context, title: String, trailing: String = ""): View =
    LinearLayout(context).apply {
        val inset = (4 * resources.displayMetrics.density).roundToInt()
        val gap = (10 * resources.displayMetrics.density).roundToInt()
        gravity = Gravity.CENTER_VERTICAL
        setPadding(inset, 0, inset, 0)
        addView(TextView(context).apply {
            text = title
            textSize = MuseTheme.Type.LABEL_SMALL
            typeface = android.graphics.Typeface.create(MuseTheme.mono, android.graphics.Typeface.BOLD)
            letterSpacing = .2f
            setTextColor(MuseTheme.inkMuted)
            includeFontPadding = false
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(-2, -2))
        addView(View(context).apply { setBackgroundColor(MuseTheme.alpha(MuseTheme.panelStroke, 140)) },
            LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = gap })
        if (trailing.isNotBlank()) {
            addView(TextView(context).apply {
                text = trailing
                textSize = MuseTheme.Type.LABEL_SMALL
                typeface = MuseTheme.mono
                setTextColor(MuseTheme.inkMuted)
                includeFontPadding = false
                setPaddingRelative(gap, 0, 0, 0)
            }, LinearLayout.LayoutParams(-2, -2))
        }
    }

/** One touch target with two visual lines and work scoped to the visible page. */
internal abstract class TodayTile(context: Context, figureSize: Float) : LinearLayout(context) {
    protected val label = TextView(context).apply {
        gravity = Gravity.CENTER
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    protected val figure: TextView = TileFigure(context, figureSize)
    protected var visibleScope: CoroutineScope? = null
        private set
    private var windowVisible = false
    private var pageActive = true
    protected var clickLabel: CharSequence? = null
    protected var longClickLabel: CharSequence? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        minimumHeight = dp(112)
        setPadding(dp(8), dp(6), dp(8), dp(8))
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), todayCardBackground(
                context, fill = MuseTheme.mix(MuseTheme.panel, MuseTheme.ink, MuseTheme.State.PRESSED),
            ))
            addState(intArrayOf(android.R.attr.state_focused), todayCardBackground(context, stroke = MuseTheme.inkMuted))
            addState(intArrayOf(), todayCardBackground(context))
        }
        isFocusable = true
        isScreenReaderFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        addView(label, LayoutParams(-1, -2).apply { bottomMargin = dp(2) })
        addView(figure, LayoutParams(-1, -2))
    }

    protected fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        clickLabel?.let { info.addAction(AccessibilityAction(AccessibilityAction.ACTION_CLICK.id, it)) }
        longClickLabel?.let { info.addAction(AccessibilityAction(AccessibilityAction.ACTION_LONG_CLICK.id, it)) }
    }

    fun setPageActive(active: Boolean) {
        if (pageActive == active) return
        pageActive = active
        syncActive()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        windowVisible = isVisible
        syncActive()
    }

    override fun onDetachedFromWindow() {
        windowVisible = false
        stop()
        super.onDetachedFromWindow()
    }

    private fun syncActive() {
        if (windowVisible && pageActive) {
            if (visibleScope == null) {
                visibleScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
                onShown()
            }
        } else {
            stop()
        }
    }

    protected abstract fun onShown()
    protected open fun onHidden() = Unit

    private fun stop() {
        val scope = visibleScope ?: return
        visibleScope = null
        scope.cancel()
        onHidden()
    }
}

/** Fit the width while allowing the card to grow to the measured line height. */
private class TileFigure(context: Context, private val displaySize: Float) : TextView(context) {
    private val measuringPaint = TextPaint()

    init {
        gravity = Gravity.CENTER
        includeFontPadding = false
        setSingleLine()
        typeface = MuseTheme.sans
        setTextColor(MuseTheme.ink)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val preferred = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, displaySize, resources.displayMetrics)
        measuringPaint.set(paint)
        measuringPaint.textSize = preferred
        val desiredWidth = Layout.getDesiredWidth(text, measuringPaint)
        val available = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
        val size = if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            available > 0 && desiredWidth > available
        ) {
            preferred * available / desiredWidth
        } else {
            preferred
        }
        if (textSize != size) setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
