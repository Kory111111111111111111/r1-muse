package dev.cameronpak.muser1

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

/**
 * The Today page, opened by swiping left from the Muse.
 *
 * Weather and calendar are drawn here from this device alone: Open-Meteo for the sky and the
 * device's calendar provider for the day. They never ask Muse for anything. Below them is what
 * Muse writes through `display.show_briefing`, under the device's own date.
 */
@SuppressLint("ViewConstructor")
internal class SummaryPanel(
    context: Context,
    private var accent: Int,
    private val onRefresh: () -> Unit,
    private val onAskMore: (BriefingItem) -> Unit,
    private val onUpdateItem: (BriefingItem) -> Unit,
) : LinearLayout(context) {

    private var snapshot: BriefingSnapshot? = null
    private var loading: Boolean = false
    private var loadingLabel: String = "UPDATING BRIEFING…"
    private var errorText: String? = null
    private var expandedIndex: Int = -1

    private val scroller = object : ScrollView(context) {
        init {
            isVerticalScrollBarEnabled = false
            isFillViewport = true
            overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (!loading) info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                R.id.refresh_today_briefing,
                UiText.text(context, "브리핑 새로고침", "ブリーフィングを更新", "Refresh briefing"),
            ))
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean =
            if (action == R.id.refresh_today_briefing) refreshBriefing() else super.performAccessibilityAction(action, arguments)
    }
    private val weatherTile = WeatherTile(context)
    private val calendarTile = CalendarTile(context, accent)
    private val briefingList = LinearLayout(context).apply { orientation = VERTICAL }
    private var briefingDay = LocalDate.now()
    private var briefingStale = false
    private var windowVisible = false
    private var pageActive = true
    private val dayTick = object : Runnable {
        override fun run() {
            snapshot?.let {
                val stale = BriefingHeader.isStale(it.updatedAt, System.currentTimeMillis())
                if (briefingDay != LocalDate.now() || briefingStale != stale) renderBriefing()
            }
            postDelayed(this, 30_000L)
        }
    }
    private val content = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(14), dp(16), dp(14), dp(28))
        addView(LinearLayout(context).apply {
            isBaselineAligned = false
            addView(weatherTile, LayoutParams(0, -1, 1f).apply { marginEnd = dp(8) })
            addView(calendarTile, LayoutParams(0, -1, 1f))
        }, LayoutParams(-1, -2))
        addView(calendarTile.agenda, LayoutParams(-1, -2).apply { topMargin = dp(10) })
        addView(briefingList, LayoutParams(-1, -2))
    }
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var pullStartX = 0f
    private var pullStartY = 0f
    private var pullArmed = false
    private var pulling = false
    private var pullProgress = 0f
    private val pullPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun dpf(value: Float) = value * resources.displayMetrics.density
    private val zone: ZoneId get() = ZoneId.systemDefault()

    init {
        orientation = VERTICAL
        setBackgroundColor(MuseTheme.background)
        scroller.addView(content, FrameLayout.LayoutParams(-1, -2))
        addView(scroller, LayoutParams(-1, 0, 1f))
    }

    /**
     * Pull down at the top of the page to ask Muse again. The gesture is armed only by a touch
     * that starts at the top, so a scroll that ends at the top can never fire it. A short accent
     * bar at the top edge grows with the drag: feedback without a word.
     */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        var refreshOnRelease = false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetPull()
                pullArmed = !loading && !scroller.canScrollVertically(-1)
                pullStartX = event.x
                pullStartY = event.y
            }
            MotionEvent.ACTION_MOVE -> if (pullArmed) {
                val dx = abs(event.x - pullStartX)
                val dy = event.y - pullStartY
                if (!pulling && maxOf(dx, abs(dy)) > touchSlop) {
                    pulling = dy > dx
                    pullArmed = pulling
                }
                if (pulling) setPull((dy / dp(72)).coerceIn(0f, 1f))
            }
            MotionEvent.ACTION_UP -> {
                val dy = event.y - pullStartY
                refreshOnRelease = pulling && dy >= dp(72) && dy > abs(event.x - pullStartX)
            }
        }
        val handled = super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> resetPull()
        }
        return if (refreshOnRelease) refreshBriefing() || handled else handled
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean =
        pulling || super.onInterceptTouchEvent(event)

    override fun onTouchEvent(event: MotionEvent): Boolean = pulling || super.onTouchEvent(event)

    private fun refreshBriefing(): Boolean {
        if (loading) return false
        MuseTheme.haptic(this, MuseTheme.Haptic.CONFIRM)
        onRefresh()
        return true
    }

    private fun resetPull() {
        pullArmed = false
        pulling = false
        setPull(0f)
    }

    private fun setPull(value: Float) {
        if (pullProgress == value) return
        pullProgress = value
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (pullProgress <= 0f) return
        val height = 3f * resources.displayMetrics.density
        val width = this.width * .5f * pullProgress
        val left = (this.width - width) / 2f
        pullPaint.color = accent
        pullPaint.alpha = (70 + 185 * pullProgress).toInt()
        canvas.drawRoundRect(left, 0f, left + width, height, height / 2f, height / 2f, pullPaint)
    }

    fun applyTheme(value: Int) {
        if (accent != value) {
            accent = value
            calendarTile.applyTheme(value)
            renderBriefing()
        }
    }

    fun onPermissionResult(requestCode: Int) {
        when (requestCode) {
            ClockWeather.REQUEST_CODE -> weatherTile.onPermissionResult()
            CalendarToday.REQUEST_CODE -> calendarTile.onPermissionResult()
        }
    }

    fun update(
        briefing: BriefingSnapshot?,
        isLoading: Boolean,
        error: String? = null,
        statusLabel: String? = null,
    ) {
        val label = statusLabel?.takeIf { it.isNotBlank() } ?: "UPDATING BRIEFING…"
        if (briefing == snapshot && isLoading == loading && label == loadingLabel && error == errorText) return
        if (briefing != snapshot) expandedIndex = -1
        snapshot = briefing
        loading = isLoading
        loadingLabel = label
        errorText = error
        renderBriefing()
    }

    fun scrollToTop() {
        if (scroller.scrollY != 0) scroller.scrollTo(0, 0)
    }

    fun smoothScrollListBy(dy: Int) {
        scroller.smoothScrollBy(0, dy)
    }

    fun dismissDialogs(): Boolean = weatherTile.dismissDialogs()

    /** Defer live weather/calendar/briefing checks while the page is off-screen or mid-swipe. */
    fun setPageActive(active: Boolean) {
        if (pageActive == active) return
        pageActive = active
        weatherTile.setPageActive(active)
        calendarTile.setPageActive(active)
        syncDayTick()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        windowVisible = isVisible
        if (!isVisible) resetPull()
        syncDayTick()
    }

    override fun onDetachedFromWindow() {
        windowVisible = false
        removeCallbacks(dayTick)
        super.onDetachedFromWindow()
    }

    private fun syncDayTick() {
        removeCallbacks(dayTick)
        if (windowVisible && pageActive) post(dayTick)
    }

    private fun renderBriefing() {
        val now = System.currentTimeMillis()
        val updatedAt = snapshot?.updatedAt ?: 0L
        briefingDay = LocalDate.now()
        briefingStale = BriefingHeader.isStale(updatedAt, now)
        briefingList.removeAllViews()

        // Nothing from Muse yet: no label over an empty space.
        if (loading || snapshot != null) {
            val age = BriefingHeader.updateLine(updatedAt, now, zone)
            briefingList.addView(todaySectionHeader(context, "FROM MUSE", age), LayoutParams(-1, -2).apply {
                topMargin = dp(18); bottomMargin = dp(10)
            })
        }

        if (loading) {
            briefingList.addView(buildStatusPill(loadingLabel), LayoutParams(-2, -2).apply {
                bottomMargin = dp(10)
            })
        }

        val notice = errorText?.takeIf { it.isNotBlank() } ?: BriefingHeader.staleNotice(updatedAt, now, zone)
        if (notice != null) {
            briefingList.addView(buildNoticeCard(notice), LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }

        // No briefing yet: the tiles and the pull gesture are the page. No hint text.
        val current = snapshot ?: return

        val headline = BriefingHeader.headline(current.headline, briefingDay)
        if (headline.isNotBlank()) {
            briefingList.addView(TextView(context).apply {
                text = headline
                textSize = MuseTheme.Type.TITLE_LARGE
                setTextColor(MuseTheme.ink)
                typeface = MuseTheme.sans
                setLineSpacing(0f, MuseTheme.Type.LINE_TITLE)
                setPadding(dp(4), dp(2), dp(4), dp(12))
            }, LayoutParams(-1, -2))
        }

        current.items.forEachIndexed { index, item ->
            briefingList.addView(buildItemCard(index, item), LayoutParams(-1, -2).apply {
                bottomMargin = dp(10)
            })
        }
    }

    private fun buildStatusPill(label: String): TextView = TextView(context).apply {
        text = label
        textSize = MuseTheme.Type.LABEL_SMALL
        typeface = Typeface.create(MuseTheme.mono, Typeface.BOLD)
        letterSpacing = .14f
        setTextColor(MuseTheme.labelInk(accent))
        setPadding(dp(11), dp(6), dp(11), dp(6))
        background = GradientDrawable().apply {
            cornerRadius = dpf(8f)
            setColor(MuseTheme.labelFill(accent))
        }
    }

    private fun buildNoticeCard(message: String): View = object : LinearLayout(context) {
        override fun getAccessibilityClassName(): CharSequence =
            if (isClickable) android.widget.Button::class.java.name else super.getAccessibilityClassName()
    }.apply {
        orientation = VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        minimumHeight = dp(48)
        gravity = Gravity.CENTER_VERTICAL
        background = if (loading) todayCardBackground(context) else StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), todayCardBackground(
                context, fill = MuseTheme.mix(MuseTheme.panel, MuseTheme.ink, MuseTheme.State.PRESSED),
            ))
            addState(intArrayOf(), todayCardBackground(context))
        }
        isClickable = !loading
        isFocusable = !loading
        contentDescription = if (loading) message else "$message Refresh briefing"
        setOnClickListener { if (!loading) refreshBriefing() }
        addView(TextView(context).apply {
            text = message
            textSize = MuseTheme.Type.BODY_MEDIUM
            typeface = MuseTheme.sans
            setTextColor(MuseTheme.inkMuted)
            setLineSpacing(0f, 1.15f)
        }, LayoutParams(-1, -2))
    }

    private fun buildItemCard(index: Int, item: BriefingItem): View {
        val expanded = expandedIndex == index
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = todayCardBackground(
                context,
                radius = MuseTheme.Shape.EXTRA_LARGE,
                stroke = if (expanded) accent else MuseTheme.panelStroke,
                strokeWidth = if (expanded) 2 else 1,
            )
            setOnClickListener {
                MuseTheme.haptic(this, MuseTheme.Haptic.SELECT)
                expandedIndex = if (expandedIndex == index) -1 else index
                renderBriefing()
            }
        }

        val topRow = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(buildTagPill(item.tag), LayoutParams(-2, -2))
        topRow.addView(View(context), LayoutParams(0, 1, 1f))
        topRow.addView(TextView(context).apply {
            text = if (expanded) "−" else "+"
            textSize = 16f
            typeface = MuseTheme.mono
            setTextColor(if (expanded) accent else MuseTheme.inkMuted)
            includeFontPadding = false
        }, LayoutParams(-2, -2))
        card.addView(topRow, LayoutParams(-1, -2).apply {
            bottomMargin = dp(9)
        })

        card.addView(TextView(context).apply {
            text = item.title
            textSize = MuseTheme.Type.TITLE_MEDIUM
            typeface = MuseTheme.sans
            setTextColor(MuseTheme.ink)
            setLineSpacing(0f, 1.3f)
            if (!expanded) {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
        }, LayoutParams(-1, -2))

        if (item.detail.isNotBlank()) {
            card.addView(TextView(context).apply {
                text = item.detail
                textSize = MuseTheme.Type.BODY_MEDIUM
                typeface = MuseTheme.sans
                setTextColor(MuseTheme.inkMuted)
                setLineSpacing(0f, MuseTheme.Type.LINE_BODY)
                if (!expanded) {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                setPadding(0, dp(6), 0, 0)
            }, LayoutParams(-1, -2))
        }

        if (expanded) {
            card.addView(buildAccentPillButton("Ask Muse  →") {
                MuseTheme.haptic(this, MuseTheme.Haptic.CONFIRM)
                onAskMore(item)
            }, LayoutParams(-1, -2).apply {
                topMargin = dp(13)
            })
            card.addView(buildSecondaryPillButton("Update item") {
                MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
                onUpdateItem(item)
            }, LayoutParams(-1, -2).apply {
                topMargin = dp(8)
            })
        }
        return card
    }

    private fun buildTagPill(tag: String): TextView = TextView(context).apply {
        text = tag.uppercase()
        textSize = MuseTheme.Type.LABEL_SMALL
        typeface = Typeface.create(MuseTheme.mono, Typeface.BOLD)
        letterSpacing = .16f
        includeFontPadding = false
        setTextColor(MuseTheme.labelInk(accent))
        setPadding(dp(8), dp(4), dp(8), dp(4))
        background = GradientDrawable().apply {
            cornerRadius = dpf(MuseTheme.Shape.SMALL.toFloat())
            setColor(MuseTheme.labelFill(accent))
        }
    }

    private fun buildAccentPillButton(label: String, onClick: () -> Unit): TextView {
        val normal = GradientDrawable().apply {
            cornerRadius = dpf(MuseTheme.Shape.FULL.toFloat())
            setColor(accent)
        }
        val pressed = GradientDrawable().apply {
            cornerRadius = dpf(MuseTheme.Shape.FULL.toFloat())
            setColor(MuseTheme.mix(accent, MuseTheme.onAccent(accent), MuseTheme.State.PRESSED))
        }
        return TextView(context).apply {
            text = label
            textSize = MuseTheme.Type.LABEL_LARGE
            typeface = MuseTheme.sans
            gravity = Gravity.CENTER
            setTextColor(MuseTheme.onAccent(accent))
            minHeight = dp(44)
            setPadding(dp(16), dp(11), dp(16), dp(11))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), pressed)
                addState(intArrayOf(), normal)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildSecondaryPillButton(label: String, onClick: () -> Unit): TextView {
        val normal = GradientDrawable().apply {
            cornerRadius = dpf(MuseTheme.Shape.FULL.toFloat())
            setColor(MuseTheme.background)
            setStroke(dp(1).coerceAtLeast(1), MuseTheme.panelStroke)
        }
        val pressed = GradientDrawable().apply {
            cornerRadius = dpf(MuseTheme.Shape.FULL.toFloat())
            setColor(MuseTheme.mix(MuseTheme.background, MuseTheme.ink, MuseTheme.State.PRESSED))
            setStroke(dp(1).coerceAtLeast(1), MuseTheme.panelStroke)
        }
        return TextView(context).apply {
            text = label
            textSize = MuseTheme.Type.BODY_MEDIUM
            typeface = MuseTheme.sans
            gravity = Gravity.CENTER
            setTextColor(MuseTheme.ink)
            minHeight = dp(44)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), pressed)
                addState(intArrayOf(), normal)
            }
            setOnClickListener { onClick() }
        }
    }

}
