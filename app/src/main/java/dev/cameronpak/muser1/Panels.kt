package dev.cameronpak.muser1

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min

/** Visual affordance for a settings row's trailing control. */
internal enum class RowKind { NAV, TOGGLE, CHOICE, STATUS, ACTION }

/** One line of the settings list. `value` is shown at the right and read again after each tap. */
internal class SettingsRow(
    val group: String,
    val title: String,
    val value: () -> String = { "" },
    val icon: String = "",
    val kind: RowKind = RowKind.NAV,
    val checked: (() -> Boolean)? = null,
    val swatch: (() -> Int)? = null,
    val action: () -> Unit,
)

/**
 * The settings list: inset cards under a pinned header, one control per row
 * (toggle, choice, status or navigation).
 */
@SuppressLint("ViewConstructor")
internal class SettingsPanel(
    context: Context,
    private var accent: Int,
    private val rows: () -> List<SettingsRow>,
    private val onBack: () -> Unit,
    private val heading: String = "Settings",
) : LinearLayout(context) {
    private val scroller = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
    }
    private val list = LinearLayout(context).apply { orientation = VERTICAL }
    private var pendingScrollRestore: android.view.ViewTreeObserver.OnPreDrawListener? = null
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun dpf(value: Float) = value * resources.displayMetrics.density

    init {
        orientation = VERTICAL
        setBackgroundColor(MuseTheme.background)
        addView(buildHeader(), LayoutParams(-1, -2))
        addView(View(context).apply { setBackgroundColor(MuseTheme.alpha(MuseTheme.panelStroke, 110)) }, LayoutParams(-1, dp(1).coerceAtLeast(1)))
        scroller.addView(list, FrameLayoutParams(-1, -2))
        addView(scroller, LayoutParams(-1, 0, 1f))
        rebuild()
    }

    private fun FrameLayoutParams(w: Int, h: Int) = android.widget.FrameLayout.LayoutParams(w, h)

    private fun clearPendingScrollRestore() {
        pendingScrollRestore?.let {
            if (scroller.viewTreeObserver.isAlive) scroller.viewTreeObserver.removeOnPreDrawListener(it)
        }
        pendingScrollRestore = null
    }

    override fun onDetachedFromWindow() {
        clearPendingScrollRestore()
        super.onDetachedFromWindow()
    }

    fun applyTheme(value: Int) { if (accent != value) { accent = value; rebuild() } }
    fun scrollToTop() { scroller.scrollTo(0, 0) }
    fun smoothScrollListBy(dy: Int) { scroller.smoothScrollBy(0, dy) }

    private fun buildHeader(): View {
        val head = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(16), dp(10))
        }
        val backNormal = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(MuseTheme.panel)
            setStroke(dp(1).coerceAtLeast(1), MuseTheme.panelStroke)
        }
        val backPressed = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(MuseTheme.mix(MuseTheme.panel, MuseTheme.ink, MuseTheme.State.PRESSED))
            setStroke(dp(1).coerceAtLeast(1), MuseTheme.panelStroke)
        }
        val backBtn = object : LinearLayout(context) {
            override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name
        }.apply {
            gravity = Gravity.CENTER
            contentDescription = "Back"
            isFocusable = true
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), backPressed)
                addState(intArrayOf(), backNormal)
            }
            addView(ChevronView(context, left = true, color = MuseTheme.ink), LayoutParams(dp(16), dp(16)))
            setOnClickListener {
                MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
                onBack()
            }
        }
        head.addView(backBtn, LayoutParams(dp(48), dp(48)))
        head.addView(TextView(context).apply {
            text = heading.uppercase()
            textSize = MuseTheme.Type.LABEL_LARGE
            setTextColor(MuseTheme.ink)
            setPadding(dp(14), 0, 0, 0)
            typeface = Typeface.create(MuseTheme.mono, Typeface.BOLD)
            letterSpacing = .22f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LayoutParams(0, -2, 1f))
        return head
    }

    fun rebuild() {
        val kept = scroller.scrollY
        list.removeAllViews()
        list.setPadding(dp(16), dp(8), dp(16), dp(24))

        val groups = ArrayList<Pair<String, MutableList<SettingsRow>>>()
        for (row in rows()) {
            val last = groups.lastOrNull()
            if (last != null && last.first == row.group) last.second.add(row)
            else groups.add(row.group to mutableListOf(row))
        }

        groups.forEachIndexed { groupIndex, (groupName, groupRows) ->
            if (groupName.isNotBlank()) {
                val section = LinearLayout(context).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(6), dp(if (groupIndex == 0) 10 else 16), dp(6), dp(7))
                }
                section.addView(View(context).apply {
                    background = GradientDrawable().apply {
                        cornerRadius = dpf(2f)
                        setColor(accent)
                    }
                }, LayoutParams(dp(5), dp(5)).apply { rightMargin = dp(8) })
                section.addView(TextView(context).apply {
                    text = groupName
                    textSize = MuseTheme.Type.LABEL_SMALL
                    typeface = Typeface.create(MuseTheme.mono, Typeface.BOLD)
                    letterSpacing = .18f
                    isAllCaps = true
                    setTextColor(MuseTheme.inkMuted)
                    isAccessibilityHeading = true
                })
                list.addView(section)
            }

            val cardRadius = dpf(MuseTheme.Shape.EXTRA_LARGE.toFloat())
            val card = LinearLayout(context).apply {
                orientation = VERTICAL
                background = GradientDrawable().apply {
                    cornerRadius = cardRadius
                    setColor(MuseTheme.panel)
                    setStroke(dp(1).coerceAtLeast(1), MuseTheme.panelStroke)
                }
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, cardRadius)
                    }
                }
                clipToOutline = true
            }

            groupRows.forEachIndexed { index, row ->
                if (index > 0) {
                    val divider = View(context).apply { setBackgroundColor(MuseTheme.alpha(MuseTheme.panelStroke, 95)) }
                    card.addView(divider, LayoutParams(-1, dp(1).coerceAtLeast(1)).apply {
                        leftMargin = dp(if (row.icon.isNotEmpty()) 60 else 16)
                        rightMargin = dp(14)
                    })
                }
                card.addView(buildRow(row), LayoutParams(-1, -2))
            }

            list.addView(card, LayoutParams(-1, -2))
        }

        clearPendingScrollRestore()
        if (kept > 0) {
            val listener = object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    clearPendingScrollRestore()
                    if (isAttachedToWindow) scroller.scrollTo(0, kept)
                    return true
                }
            }
            pendingScrollRestore = listener
            scroller.viewTreeObserver.addOnPreDrawListener(listener)
        }
    }

    private fun buildRow(row: SettingsRow): View {
        val valueText = row.value().trim()
        val isToggle = row.kind == RowKind.TOGGLE
        val toggleOn = isToggle && (row.checked?.invoke() ?: valueText.equals("On", ignoreCase = true))
        val line = object : LinearLayout(context) {
            override fun getAccessibilityClassName(): CharSequence =
                if (isToggle) android.widget.Switch::class.java.name else android.widget.Button::class.java.name
            override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(info)
                if (isToggle) {
                    info.isCheckable = true
                    if (android.os.Build.VERSION.SDK_INT >= 36) {
                        info.checked = if (toggleOn) android.view.accessibility.AccessibilityNodeInfo.CHECKED_STATE_TRUE
                            else android.view.accessibility.AccessibilityNodeInfo.CHECKED_STATE_FALSE
                    } else {
                        @Suppress("DEPRECATION")
                        info.isChecked = toggleOn
                    }
                }
            }
        }.apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isFocusable = true
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply {
                    setColor(MuseTheme.alpha(MuseTheme.ink, (MuseTheme.State.PRESSED * 255).toInt()))
                })
                addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT) })
            }
            setOnClickListener {
                MuseTheme.haptic(this, if (isToggle) MuseTheme.Haptic.SELECT else MuseTheme.Haptic.TAP)
                row.action()
                if (row.kind == RowKind.TOGGLE || row.kind == RowKind.CHOICE) {
                    post { if (isAttachedToWindow) rebuild() }
                } else {
                    postDelayed({ if (isAttachedToWindow) rebuild() }, 180)
                }
            }
        }

        if (row.icon.isNotEmpty()) {
            val iconTint = if (toggleOn) accent else MuseTheme.ink
            val wellColor = if (toggleOn) MuseTheme.alpha(accent, 34) else MuseTheme.panelHigh
            line.addView(
                SettingsIconView(context, row.icon, iconTint, wellColor),
                LayoutParams(dp(32), dp(32)).apply { rightMargin = dp(12) },
            )
        }

        line.addView(TextView(context).apply {
            text = row.title
            textSize = MuseTheme.Type.BODY_LARGE
            typeface = MuseTheme.sans
            setTextColor(MuseTheme.ink)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })

        when (row.kind) {
            RowKind.TOGGLE -> {
                line.addView(TogglePillView(context, toggleOn, accent), LayoutParams(dp(52), dp(32)))
            }
            RowKind.CHOICE -> {
                if (valueText.isNotEmpty()) {
                    line.addView(TextView(context).apply {
                        text = valueText
                        textSize = MuseTheme.Type.LABEL_MEDIUM
                        typeface = MuseTheme.mono
                        setTextColor(MuseTheme.ink)
                        setPadding(dp(10), dp(4), dp(10), dp(4))
                        maxLines = 1
                        background = GradientDrawable().apply {
                            cornerRadius = dpf(MuseTheme.Shape.SMALL.toFloat())
                            setColor(MuseTheme.panelHigh)
                            setStroke(dp(1).coerceAtLeast(1), MuseTheme.alpha(MuseTheme.panelStroke, 170))
                        }
                    })
                }
            }
            RowKind.STATUS -> {
                if (valueText.isNotEmpty()) {
                    val statusColor = statusDotColor(valueText)
                    val badge = LinearLayout(context).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(9), dp(4), dp(9), dp(4))
                        background = GradientDrawable().apply {
                            cornerRadius = dpf(MuseTheme.Shape.SMALL.toFloat())
                            setColor(MuseTheme.panelHighest)
                            setStroke(dp(1).coerceAtLeast(1), MuseTheme.alpha(MuseTheme.panelStroke, 140))
                        }
                    }
                    badge.addView(View(context).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(statusColor)
                        }
                    }, LayoutParams(dp(6), dp(6)).apply { rightMargin = dp(6) })
                    badge.addView(TextView(context).apply {
                        text = valueText
                        textSize = MuseTheme.Type.LABEL_SMALL
                        typeface = MuseTheme.mono
                        setTextColor(if (statusColor == MuseTheme.inkMuted) MuseTheme.inkMuted else MuseTheme.ink)
                        maxLines = 1
                    })
                    line.addView(badge)
                } else {
                    line.addView(ChevronView(context, left = false, color = MuseTheme.inkMuted), LayoutParams(dp(14), dp(14)))
                }
            }
            RowKind.NAV, RowKind.ACTION -> {
                row.swatch?.invoke()?.let { swatchColor ->
                    line.addView(SwatchView(context, swatchColor), LayoutParams(dp(14), dp(14)).apply { rightMargin = dp(8) })
                }
                if (valueText.isNotEmpty() && valueText != "\u203A") {
                    line.addView(TextView(context).apply {
                        text = valueText
                        textSize = MuseTheme.Type.BODY_MEDIUM
                        typeface = MuseTheme.sans
                        setTextColor(MuseTheme.inkMuted)
                        maxLines = 1
                    }, LayoutParams(-2, -2).apply { rightMargin = dp(6) })
                }
                line.addView(ChevronView(context, left = false, color = MuseTheme.inkMuted), LayoutParams(dp(14), dp(14)))
            }
        }
        return line
    }

    private fun statusDotColor(label: String): Int {
        val lower = label.lowercase()
        return when {
            lower == "ok" || lower == "on" || lower == "connected" || lower == "up to date" || lower == "paired" -> Color.rgb(74, 222, 128)
            lower.contains("check") || lower.contains("pair") || lower.contains("search") -> Color.rgb(251, 191, 36)
            lower == "off" || lower.contains("could not") || lower.contains("issue") || lower.contains("fix") || lower.contains("missing") -> Color.rgb(248, 113, 113)
            else -> MuseTheme.inkMuted
        }
    }
}

@SuppressLint("ViewConstructor")
private class ChevronView(context: Context, private val left: Boolean, color: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        paint.strokeWidth = 2.1f * d
        val cx = width / 2f
        val cy = height / 2f
        val dx = width * .18f
        val dy = height * .30f
        path.rewind()
        if (left) {
            path.moveTo(cx + dx, cy - dy)
            path.lineTo(cx - dx, cy)
            path.lineTo(cx + dx, cy + dy)
        } else {
            path.moveTo(cx - dx, cy - dy)
            path.lineTo(cx + dx, cy)
            path.lineTo(cx - dx, cy + dy)
        }
        canvas.drawPath(path, paint)
    }
}

@SuppressLint("ViewConstructor")
private class TogglePillView(context: Context, private val on: Boolean, private val accent: Int) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val outline = RectF()
    // M3 switch: a 52 x 32 track, a 24 dp thumb when on and 16 dp when off, 2 dp outline when off.
    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        val r = rect.height() / 2f
        fill.color = if (on) accent else MuseTheme.mix(MuseTheme.panel, MuseTheme.panelStroke, .55f)
        canvas.drawRoundRect(rect, r, r, fill)
        if (!on) {
            // Keep the 2 dp outline inside the 52 x 32 box instead of clipping it on the edge.
            outline.set(d, d, width - d, height - d)
            val outlineR = outline.height() / 2f
            stroke.color = MuseTheme.panelStroke
            stroke.strokeWidth = 2f * d
            canvas.drawRoundRect(outline, outlineR, outlineR, stroke)
        }
        val thumbR = rect.height() * (if (on) .375f else .25f)
        val thumbX = if (on) rect.right - r else rect.left + r
        fill.color = if (on) MuseTheme.onAccent(accent) else MuseTheme.inkMuted
        canvas.drawCircle(thumbX, rect.centerY(), thumbR, fill)
    }
}

@SuppressLint("ViewConstructor")
private class SwatchView(context: Context, private val swatchColor: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        val r = min(width, height) / 2f - 1.2f * d
        paint.style = Paint.Style.FILL
        paint.color = swatchColor
        canvas.drawCircle(width / 2f, height / 2f, r, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.2f * d
        paint.color = MuseTheme.alpha(MuseTheme.ink, 180)
        canvas.drawCircle(width / 2f, height / 2f, r, paint)
    }
}

@SuppressLint("ViewConstructor")
private class SettingsIconView(
    context: Context,
    private val icon: String,
    private val tint: Int,
    private val wellColor: Int,
) : View(context) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = wellColor }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = tint
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val d = resources.displayMetrics.density
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(rect, MuseTheme.Shape.MEDIUM * d, MuseTheme.Shape.MEDIUM * d, fill)

        val cx = width / 2f
        val cy = height / 2f
        val u = min(width, height) / 30f
        ink.strokeWidth = 1.75f * u
        ink.style = Paint.Style.STROKE
        ink.color = tint

        when (icon) {
            "sound" -> {
                path.rewind()
                path.moveTo(cx - 6.2f * u, cy - 2.2f * u)
                path.lineTo(cx - 3.2f * u, cy - 2.2f * u)
                path.lineTo(cx + 0.4f * u, cy - 5.4f * u)
                path.lineTo(cx + 0.4f * u, cy + 5.4f * u)
                path.lineTo(cx - 3.2f * u, cy + 2.2f * u)
                path.lineTo(cx - 6.2f * u, cy + 2.2f * u)
                path.close()
                canvas.drawPath(path, ink)
                canvas.drawArc(cx - 1.5f * u, cy - 3.8f * u, cx + 4.4f * u, cy + 3.8f * u, -48f, 96f, false, ink)
                canvas.drawArc(cx - 1.5f * u, cy - 6.4f * u, cx + 7.2f * u, cy + 6.4f * u, -44f, 88f, false, ink)
            }
            "wifi" -> {
                for (ring in 1..3) {
                    val r = 2.6f * u * ring
                    canvas.drawArc(cx - r, cy + 4.5f * u - r, cx + r, cy + 4.5f * u + r, -135f, 90f, false, ink)
                }
                ink.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy + 4.5f * u, 1.2f * u, ink)
            }
            "bluetooth" -> {
                path.rewind()
                path.moveTo(cx - 3.4f * u, cy - 3.4f * u)
                path.lineTo(cx + 3.8f * u, cy + 3.2f * u)
                path.lineTo(cx, cy + 6.6f * u)
                path.lineTo(cx, cy - 6.6f * u)
                path.lineTo(cx + 3.8f * u, cy - 3.2f * u)
                path.lineTo(cx - 3.4f * u, cy + 3.4f * u)
                canvas.drawPath(path, ink)
            }
            "music" -> {
                canvas.drawLine(cx - 2.2f * u, cy + 4.2f * u, cx - 2.2f * u, cy - 4.4f * u, ink)
                canvas.drawLine(cx + 4.4f * u, cy + 2.8f * u, cx + 4.4f * u, cy - 5.6f * u, ink)
                canvas.drawLine(cx - 2.2f * u, cy - 4.4f * u, cx + 4.4f * u, cy - 5.6f * u, ink)
                ink.style = Paint.Style.FILL
                canvas.drawCircle(cx - 4.0f * u, cy + 4.4f * u, 2.0f * u, ink)
                canvas.drawCircle(cx + 2.6f * u, cy + 3.0f * u, 2.0f * u, ink)
            }
            "theme" -> {
                canvas.drawCircle(cx, cy, 6.2f * u, ink)
                ink.style = Paint.Style.FILL
                canvas.drawCircle(cx - 2.2f * u, cy - 1.8f * u, 1.25f * u, ink)
                canvas.drawCircle(cx + 2.2f * u, cy - 1.8f * u, 1.25f * u, ink)
                canvas.drawCircle(cx, cy + 2.2f * u, 1.25f * u, ink)
            }
            "timeout" -> {
                canvas.drawCircle(cx, cy, 6.4f * u, ink)
                canvas.drawLine(cx, cy, cx, cy - 3.6f * u, ink)
                canvas.drawLine(cx, cy, cx + 2.8f * u, cy + 1.8f * u, ink)
            }
            "button" -> {
                canvas.drawRoundRect(cx - 4.2f * u, cy - 6.4f * u, cx + 4.2f * u, cy + 6.4f * u, 3.6f * u, 3.6f * u, ink)
                ink.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy, 1.6f * u, ink)
            }
            "tap" -> {
                canvas.drawCircle(cx, cy, 5.6f * u, ink)
                ink.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy, 2.2f * u, ink)
            }
            "double_tap" -> {
                canvas.drawCircle(cx - 3.0f * u, cy, 3.2f * u, ink)
                canvas.drawCircle(cx + 3.0f * u, cy, 3.2f * u, ink)
            }
            "check" -> {
                canvas.drawCircle(cx, cy, 6.4f * u, ink)
                path.rewind()
                path.moveTo(cx - 3.0f * u, cy + 0.2f * u)
                path.lineTo(cx - 0.8f * u, cy + 2.6f * u)
                path.lineTo(cx + 3.4f * u, cy - 2.4f * u)
                canvas.drawPath(path, ink)
            }
            "voice" -> {
                val heights = floatArrayOf(4.2f, 8.6f, 12.2f, 7.6f, 4.4f)
                for (i in heights.indices) {
                    val x = cx - 5.6f * u + i * 2.8f * u
                    canvas.drawLine(x, cy - heights[i] * u / 2f, x, cy + heights[i] * u / 2f, ink)
                }
            }
            "link" -> {
                canvas.drawRoundRect(cx - 6.6f * u, cy - 2.8f * u, cx + 0.8f * u, cy + 2.8f * u, 2.8f * u, 2.8f * u, ink)
                canvas.drawRoundRect(cx - 0.8f * u, cy - 2.8f * u, cx + 6.6f * u, cy + 2.8f * u, 2.8f * u, 2.8f * u, ink)
            }
            "refresh" -> {
                canvas.drawArc(cx - 5.8f * u, cy - 5.8f * u, cx + 5.8f * u, cy + 5.8f * u, -60f, 290f, false, ink)
                path.rewind()
                path.moveTo(cx + 2.2f * u, cy - 6.8f * u)
                path.lineTo(cx + 5.8f * u, cy - 4.6f * u)
                path.lineTo(cx + 3.2f * u, cy - 1.6f * u)
                canvas.drawPath(path, ink)
            }
            "pair" -> {
                canvas.drawCircle(cx - 2.8f * u, cy, 3.2f * u, ink)
                canvas.drawLine(cx + 0.4f * u, cy, cx + 6.4f * u, cy, ink)
                canvas.drawLine(cx + 4.0f * u, cy, cx + 4.0f * u, cy + 2.4f * u, ink)
                canvas.drawLine(cx + 6.2f * u, cy, cx + 6.2f * u, cy + 2.4f * u, ink)
            }
            "apps" -> {
                val s = 4.2f * u; val g = 1.4f * u; val r = 1.2f * u
                canvas.drawRoundRect(cx - s - g / 2f, cy - s - g / 2f, cx - g / 2f, cy - g / 2f, r, r, ink)
                canvas.drawRoundRect(cx + g / 2f, cy - s - g / 2f, cx + s + g / 2f, cy - g / 2f, r, r, ink)
                canvas.drawRoundRect(cx - s - g / 2f, cy + g / 2f, cx - g / 2f, cy + s + g / 2f, r, r, ink)
                canvas.drawRoundRect(cx + g / 2f, cy + g / 2f, cx + s + g / 2f, cy + s + g / 2f, r, r, ink)
            }
            "sliders" -> {
                canvas.drawLine(cx - 6f * u, cy - 3.2f * u, cx + 6f * u, cy - 3.2f * u, ink)
                canvas.drawLine(cx - 6f * u, cy + 3.2f * u, cx + 6f * u, cy + 3.2f * u, ink)
                ink.style = Paint.Style.FILL
                canvas.drawCircle(cx - 2.0f * u, cy - 3.2f * u, 2.0f * u, ink)
                canvas.drawCircle(cx + 2.2f * u, cy + 3.2f * u, 2.0f * u, ink)
            }
            "phone" -> {
                canvas.drawRoundRect(cx - 4.0f * u, cy - 6.4f * u, cx + 4.0f * u, cy + 6.4f * u, 1.8f * u, 1.8f * u, ink)
                ink.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy + 4.0f * u, 0.9f * u, ink)
            }
            "speaker" -> {
                canvas.drawRoundRect(cx - 4.4f * u, cy - 6.4f * u, cx + 4.4f * u, cy + 6.4f * u, 2.0f * u, 2.0f * u, ink)
                canvas.drawCircle(cx, cy + 1.8f * u, 2.2f * u, ink)
                ink.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy - 3.4f * u, 1.0f * u, ink)
            }
            "search" -> {
                canvas.drawCircle(cx - 1.2f * u, cy - 1.2f * u, 4.4f * u, ink)
                canvas.drawLine(cx + 2.0f * u, cy + 2.0f * u, cx + 5.8f * u, cy + 5.8f * u, ink)
            }
            "forget" -> {
                canvas.drawLine(cx - 4.4f * u, cy - 4.4f * u, cx + 4.4f * u, cy + 4.4f * u, ink)
                canvas.drawLine(cx + 4.4f * u, cy - 4.4f * u, cx - 4.4f * u, cy + 4.4f * u, ink)
            }
            else -> {
                canvas.drawCircle(cx, cy, 4.2f * u, ink)
            }
        }
    }
}

/**
 * Voice notes: waveform, the Muse in a circle, a timer and one button. A note stops at 60 s,
 * the most Muse takes in one upload, and goes to `onDone` as a WAV.
 */
internal class VoiceNotes(context: Context) : View(context) {
    var onBack: () -> Unit = {}
    var onDone: (ByteArray) -> Unit = {}
    var onDiscardQueued: () -> Unit = {}
    var picture: Bitmap? = null
    var queuedCount: Int = 0
        set(value) { if (field != value) { field = value; invalidate() } }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val clip = Path()
    private val yellow = Color.rgb(248, 204, 70); private val amber = Color.rgb(226, 170, 36); private val ink = Color.rgb(48, 36, 8)
    private fun dp(value: Float) = value * resources.displayMetrics.density
    private val active = AtomicBoolean(false)
    private var recorder: AudioRecord? = null
    private var thread: Thread? = null
    private val pcm = ByteArrayOutputStream()
    private val levels = FloatArray(7)
    @Volatile private var level = 0f
    private var started = 0L
    private val limitBytes = 16000 * 2 * 60
    private var notice = ""
    private var noticeUntil = 0L
    private var pressedTarget = 0 // 1 back, 2 discard, 3 record/stop
    init { defaultFocusHighlightEnabled = false }

    private fun flashNotice(label: String) {
        notice = label
        noticeUntil = android.os.SystemClock.uptimeMillis() + 2200L
        invalidate()
    }

    private fun start() {
        if (active.get()) return
        val size = maxOf(4096, AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT))
        val audio = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        } catch (_: Exception) { null }
        if (audio == null || audio.state != AudioRecord.STATE_INITIALIZED) {
            audio?.release()
            MuseTheme.haptic(this, MuseTheme.Haptic.WARN)
            flashNotice("MIC UNAVAILABLE")
            return
        }
        notice = ""; noticeUntil = 0L
        synchronized(pcm) { pcm.reset() }
        recorder = audio; audio.startRecording(); active.set(true); started = android.os.SystemClock.uptimeMillis()
        thread = Thread({
            val buffer = ByteArray(size)
            try {
                while (active.get()) {
                    val read = audio.read(buffer, 0, buffer.size)
                    if (read <= 0) break
                    var peak = 0
                    var i = 0
                    while (i + 1 < read) { val s = abs((buffer[i].toInt() and 255) or (buffer[i + 1].toInt() shl 8)); if (s > peak) peak = s; i += 2 }
                    level = (peak / 9000f).coerceIn(0f, 1f)
                    val full = synchronized(pcm) { pcm.write(buffer, 0, minOf(read, limitBytes - pcm.size()) and -2); pcm.size() >= limitBytes }
                    if (full) { post { stop(true) }; break }
                }
            } catch (_: Exception) {}
        }, "voice-note").also { it.start() }
        MuseTheme.haptic(this, MuseTheme.Haptic.CONFIRM)
        invalidate()
    }

    fun stop(send: Boolean) {
        if (!active.getAndSet(false)) return
        try { recorder?.stop() } catch (_: Exception) {}
        thread?.join(1500)
        recorder?.release(); recorder = null; thread = null
        val bytes = synchronized(pcm) { pcm.toByteArray() }
        MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
        invalidate()
        if (send && bytes.size >= 16000) onDone(Wave.encode(bytes)) // at least half a second
        else if (send) flashNotice("TOO SHORT")
    }
    override fun onDetachedFromWindow() { stop(false); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changed: View, visibility: Int) { super.onVisibilityChanged(changed, visibility); if (!isShown) stop(false) }

    private fun button() = RectF(dp(22f), height - dp(96f), width - dp(22f), height - dp(26f))
    private fun back() = RectF(dp(12f), dp(10f), dp(60f), dp(58f))
    private fun discardPill() = RectF(maxOf(back().right + dp(8f), width - dp(164f)), dp(10f), width - dp(12f), dp(58f))

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(yellow)
        val now = android.os.SystemClock.uptimeMillis()
        val recording = active.get()
        val b = back(); paint.style = Paint.Style.FILL; paint.color = if (pressedTarget == 1) MuseTheme.mix(amber, ink, .16f) else amber
        canvas.drawRoundRect(b, b.height() / 2, b.height() / 2, paint)
        text.color = ink; text.typeface = Typeface.DEFAULT_BOLD; text.textSize = dp(22f)
        canvas.drawText("‹", b.centerX(), b.centerY() + dp(8f), text)
        if (!recording && queuedCount > 0) {
            val q = discardPill()
            paint.color = if (pressedTarget == 2) MuseTheme.mix(amber, ink, .16f) else amber
            canvas.drawRoundRect(q.left, q.centerY() - dp(18f), q.right, q.centerY() + dp(18f), dp(18f), dp(18f), paint)
            text.color = ink; text.typeface = Typeface.DEFAULT_BOLD; text.textSize = dp(12f)
            canvas.drawText("$queuedCount queued · Clear", q.centerX(), q.centerY() + dp(4f), text)
        }
        val r = min(width * .21f, dp(82f)); val cy = height * .32f
        val left = width / 2f - r - dp(8f); val right = width / 2f + r + dp(8f)
        paint.color = amber; canvas.drawCircle(left, cy, r, paint)
        for (i in levels.indices.reversed()) levels[i] = if (i == 0) level else levels[i - 1] * .86f + levels[i] * .14f
        paint.color = ink
        val gap = r * 1.2f / (levels.size - 1)
        for (i in levels.indices) {
            val h = r * (.18f + .9f * (if (recording) levels[(i + 3) % levels.size].coerceAtLeast(.05f) else .08f))
            val x = left - r * .6f + i * gap
            canvas.drawRoundRect(x - dp(4f), cy - h / 2, x + dp(4f), cy + h / 2, dp(4f), dp(4f), paint)
        }
        paint.color = ink; canvas.drawCircle(right, cy, r, paint)
        picture?.let { image ->
            val side = min(image.width, image.height)
            clip.rewind(); clip.addCircle(right, cy, r - dp(3f), Path.Direction.CW)
            canvas.save(); canvas.clipPath(clip)
            canvas.drawBitmap(image, Rect((image.width - side) / 2, 0, (image.width + side) / 2, side),
                RectF(right - r, cy - r, right + r, cy + r), paint)
            canvas.restore()
        }
        val seconds = if (recording) ((now - started) / 1000).toInt() else 0
        val ty = cy + r + dp(52f)
        if (recording) {
            paint.color = Color.rgb(222, 62, 46)
            canvas.drawRoundRect(dp(26f), ty - dp(22f), dp(84f), ty + dp(4f), dp(6f), dp(6f), paint)
            text.color = Color.WHITE; text.typeface = Typeface.MONOSPACE; text.textSize = dp(14f)
            canvas.drawText("LIVE", dp(55f), ty - dp(4f), text)
        }
        text.color = ink; text.typeface = Typeface.MONOSPACE; text.textSize = dp(30f)
        val cx = if (recording) width / 2f + dp(34f) else width / 2f
        canvas.drawText("%02d".format(seconds / 60), cx - dp(72f), ty, text)
        canvas.drawText("%02d".format(seconds % 60), cx + dp(30f), ty, text)
        text.textSize = dp(11f)
        canvas.drawText("MIN", cx - dp(36f), ty, text); canvas.drawText("SEC", cx + dp(66f), ty, text)
        val sub = when {
            now < noticeUntil && notice.isNotEmpty() -> notice
            recording && seconds >= 50 -> "${(60 - seconds).coerceAtLeast(0)}S LEFT"
            !recording -> "1:00 MAX"
            else -> ""
        }
        if (sub.isNotEmpty()) {
            text.typeface = MuseTheme.mono; text.textSize = dp(12f); text.letterSpacing = .14f
            text.color = if (now < noticeUntil || (recording && seconds >= 50)) Color.rgb(180, 36, 24) else MuseTheme.alpha(ink, 170)
            canvas.drawText(sub, width / 2f, ty + dp(30f), text)
            text.letterSpacing = 0f
        }
        val k = button(); paint.color = if (pressedTarget == 3) MuseTheme.mix(amber, ink, .16f) else amber
        canvas.drawRoundRect(k, k.height() / 2, k.height() / 2, paint)
        paint.color = ink
        if (recording) canvas.drawRoundRect(k.centerX() - dp(11f), k.centerY() - dp(11f), k.centerX() + dp(11f), k.centerY() + dp(11f), dp(4f), dp(4f), paint)
        else { paint.color = Color.rgb(222, 62, 46); canvas.drawCircle(k.centerX(), k.centerY(), dp(13f), paint) }
        if (recording || now < noticeUntil) postInvalidateOnAnimation()
    }

    private fun hitTarget(x: Float, y: Float): Int = when {
        back().contains(x, y) -> 1
        !active.get() && queuedCount > 0 && discardPill().contains(x, y) -> 2
        button().contains(x, y) -> 3
        else -> 0
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressedTarget = hitTarget(event.x, event.y)
                if (pressedTarget != 0) invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressedTarget != 0 && hitTarget(event.x, event.y) != pressedTarget) {
                    pressedTarget = 0; invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                val target = pressedTarget
                pressedTarget = 0; invalidate()
                if (target != 0 && hitTarget(event.x, event.y) == target) {
                    when (target) {
                        1 -> { MuseTheme.haptic(this, MuseTheme.Haptic.TAP); stop(false); onBack() }
                        2 -> { MuseTheme.haptic(this, MuseTheme.Haptic.WARN); onDiscardQueued() }
                        3 -> if (active.get()) stop(true) else start()
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> if (pressedTarget != 0) { pressedTarget = 0; invalidate() }
        }
        return true
    }
}
