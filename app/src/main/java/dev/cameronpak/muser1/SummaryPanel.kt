package dev.cameronpak.muser1

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Local addition: the Today's Briefing page, opened by swiping left from the Muse.
 * Styled with MuseTheme tokens to match the Charm's dark inset cards, mono pill tags,
 * and accent-tinted actions. Tap any item to expand it and ask Muse for more details.
 */
@SuppressLint("ViewConstructor")
internal class SummaryPanel(
    context: Context,
    private var accent: Int,
    private val onBack: () -> Unit,
    private val onRefresh: () -> Unit,
    private val onAskMore: (BriefingItem) -> Unit,
    private val onUpdateItem: (BriefingItem) -> Unit,
) : LinearLayout(context) {

    private var snapshot: BriefingSnapshot? = null
    private var loading: Boolean = false
    private var loadingLabel: String = "ASKING MUSE FOR TODAY'S BRIEFING…"
    private var errorText: String? = null
    private var expandedIndex: Int = -1

    private val scroller = ScrollView(context).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_IF_CONTENT_SCROLLS
    }
    private val list = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(28))
    }
    private lateinit var subtitleView: TextView
    private lateinit var refreshButton: RefreshIconView

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun dpf(value: Float) = value * resources.displayMetrics.density

    init {
        orientation = VERTICAL
        setBackgroundColor(MuseTheme.background)
        addView(buildHeader(), LayoutParams(-1, -2))
        addView(
            View(context).apply { setBackgroundColor(MuseTheme.alpha(MuseTheme.panelStroke, 110)) },
            LayoutParams(-1, dp(1).coerceAtLeast(1)),
        )
        scroller.addView(list, FrameLayout.LayoutParams(-1, -2))
        addView(scroller, LayoutParams(-1, 0, 1f))
        rebuild()
    }

    fun applyTheme(value: Int) {
        if (accent != value) {
            accent = value
            refreshButton.accent = value
            refreshButton.invalidate()
            rebuild()
        }
    }

    fun update(
        briefing: BriefingSnapshot?,
        isLoading: Boolean,
        error: String? = null,
        statusLabel: String? = null,
    ) {
        val changedSnapshot = briefing != snapshot
        snapshot = briefing
        loading = isLoading
        loadingLabel = statusLabel?.takeIf { it.isNotBlank() } ?: "ASKING MUSE FOR TODAY'S BRIEFING…"
        errorText = error
        if (changedSnapshot) expandedIndex = -1
        refreshButton.spinning = isLoading
        refreshButton.invalidate()
        rebuild()
    }

    fun scrollToTop() {
        scroller.scrollTo(0, 0)
    }

    fun smoothScrollListBy(dy: Int) {
        scroller.smoothScrollBy(0, dy)
    }

    private fun buildHeader(): View {
        val head = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        val backNormal = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(MuseTheme.panel)
            setStroke(dp(1).coerceAtLeast(1), MuseTheme.panelStroke)
        }
        val backPressed = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.rgb(40, 41, 40))
            setStroke(dp(1).coerceAtLeast(1), MuseTheme.inkMuted)
        }
        val backBtn = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), backPressed)
                addState(intArrayOf(), backNormal)
            }
            addView(BackChevron(context, MuseTheme.ink), LayoutParams(dp(16), dp(16)))
            setOnClickListener {
                MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
                onBack()
            }
        }
        head.addView(backBtn, LayoutParams(dp(40), dp(40)))

        val titleCol = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        titleCol.addView(TextView(context).apply {
            text = "TODAY"
            textSize = 14f
            setTextColor(MuseTheme.ink)
            typeface = Typeface.create(MuseTheme.mono, Typeface.BOLD)
            letterSpacing = .22f
            maxLines = 1
            includeFontPadding = false
        }, LayoutParams(-1, -2))

        subtitleView = TextView(context).apply {
            text = formatSubtitle()
            textSize = 11f
            setTextColor(MuseTheme.inkMuted)
            typeface = MuseTheme.mono
            letterSpacing = .08f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(0, dp(3), 0, 0)
        }
        titleCol.addView(subtitleView, LayoutParams(-1, -2))
        head.addView(titleCol, LayoutParams(0, -2, 1f))

        refreshButton = RefreshIconView(context, accent).apply {
            setOnClickListener {
                if (loading) return@setOnClickListener
                MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
                onRefresh()
            }
        }
        head.addView(refreshButton, LayoutParams(dp(40), dp(40)))
        return head
    }

    private fun formatSubtitle(): String {
        val today = LocalDate.now().format(DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault())).uppercase()
        val updated = snapshot?.updatedAt ?: 0L
        if (updated <= 0L) return today
        val time = Instant.ofEpochMilli(updated)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault()))
            .uppercase()
        return "$today · $time"
    }

    private fun rebuild() {
        subtitleView.text = formatSubtitle()
        list.removeAllViews()

        if (loading) {
            list.addView(buildStatusPill(loadingLabel), LayoutParams(-2, -2).apply {
                bottomMargin = dp(12)
            })
        }

        errorText?.takeIf { it.isNotBlank() }?.let { err ->
            list.addView(buildNoticeCard(err), LayoutParams(-1, -2).apply {
                bottomMargin = dp(12)
            })
        }

        val current = snapshot
        if (current == null) {
            if (!loading) {
                list.addView(buildEmptyState(), LayoutParams(-1, -2).apply {
                    topMargin = dp(18)
                })
            }
            return
        }

        if (current.headline.isNotBlank()) {
            list.addView(TextView(context).apply {
                text = current.headline
                textSize = 18f
                setTextColor(MuseTheme.ink)
                typeface = MuseTheme.sans
                setLineSpacing(0f, 1.15f)
                setPadding(dp(4), dp(2), dp(4), dp(14))
            }, LayoutParams(-1, -2))
        }

        current.items.forEachIndexed { index, item ->
            list.addView(buildItemCard(index, item), LayoutParams(-1, -2).apply {
                bottomMargin = dp(10)
            })
        }
    }

    private fun buildStatusPill(label: String): TextView = TextView(context).apply {
        text = label
        textSize = 10.5f
        typeface = Typeface.create(MuseTheme.mono, Typeface.BOLD)
        letterSpacing = .14f
        setTextColor(MuseTheme.labelInk(accent))
        setPadding(dp(11), dp(6), dp(11), dp(6))
        background = GradientDrawable().apply {
            cornerRadius = dpf(8f)
            setColor(MuseTheme.labelFill(accent))
        }
    }

    private fun buildNoticeCard(message: String): View = LinearLayout(context).apply {
        orientation = VERTICAL
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = GradientDrawable().apply {
            cornerRadius = dpf(16f)
            setColor(MuseTheme.panel)
            setStroke(dp(1).coerceAtLeast(1), MuseTheme.panelStroke)
        }
        addView(TextView(context).apply {
            text = message
            textSize = 13f
            typeface = MuseTheme.sans
            setTextColor(MuseTheme.inkMuted)
            setLineSpacing(0f, 1.15f)
        }, LayoutParams(-1, -2))
    }

    private fun buildEmptyState(): View = LinearLayout(context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(20), dp(26), dp(20), dp(24))
        background = GradientDrawable().apply {
            cornerRadius = dpf(22f)
            setColor(MuseTheme.panel)
            setStroke(dp(1).coerceAtLeast(1), MuseTheme.panelStroke)
        }
        addView(buildTagPill("TODAY'S BRIEFING"), LayoutParams(-2, -2).apply {
            bottomMargin = dp(14)
        })
        addView(TextView(context).apply {
            text = "Get a quiet summary of your day from Muse."
            textSize = 17f
            typeface = MuseTheme.sans
            setTextColor(MuseTheme.ink)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.18f)
        }, LayoutParams(-1, -2).apply {
            bottomMargin = dp(8)
        })
        addView(TextView(context).apply {
            text = "Updates silently without reading aloud. Tap any item to ask Muse for more."
            textSize = 13f
            typeface = MuseTheme.sans
            setTextColor(MuseTheme.inkMuted)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.18f)
        }, LayoutParams(-1, -2).apply {
            bottomMargin = dp(20)
        })
        addView(buildAccentPillButton("Generate Briefing") {
            MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
            onRefresh()
        }, LayoutParams(-1, -2))
    }

    private fun buildItemCard(index: Int, item: BriefingItem): View {
        val expanded = expandedIndex == index
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(15), dp(13), dp(15), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dpf(20f)
                setColor(MuseTheme.panel)
                setStroke(
                    dp(if (expanded) 2 else 1).coerceAtLeast(1),
                    if (expanded) accent else MuseTheme.panelStroke,
                )
            }
            setOnClickListener {
                MuseTheme.haptic(this, MuseTheme.Haptic.SELECT)
                expandedIndex = if (expandedIndex == index) -1 else index
                rebuild()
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
            textSize = 16f
            typeface = MuseTheme.sans
            setTextColor(MuseTheme.ink)
            setLineSpacing(0f, 1.12f)
            if (!expanded) {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }
        }, LayoutParams(-1, -2))

        if (item.detail.isNotBlank()) {
            card.addView(TextView(context).apply {
                text = item.detail
                textSize = 13.5f
                typeface = MuseTheme.sans
                setTextColor(MuseTheme.inkMuted)
                setLineSpacing(0f, 1.18f)
                if (!expanded) {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                setPadding(0, dp(6), 0, 0)
            }, LayoutParams(-1, -2))
        }

        if (expanded) {
            card.addView(buildAccentPillButton("Ask Muse for more  →") {
                MuseTheme.haptic(this, MuseTheme.Haptic.CONFIRM)
                onAskMore(item)
            }, LayoutParams(-1, -2).apply {
                topMargin = dp(13)
            })
            card.addView(buildSecondaryPillButton("Update or correct item") {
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
        textSize = 10f
        typeface = Typeface.create(MuseTheme.mono, Typeface.BOLD)
        letterSpacing = .16f
        includeFontPadding = false
        setTextColor(MuseTheme.labelInk(accent))
        setPadding(dp(8), dp(4), dp(8), dp(4))
        background = GradientDrawable().apply {
            cornerRadius = dpf(6f)
            setColor(MuseTheme.labelFill(accent))
        }
    }

    private fun buildAccentPillButton(label: String, onClick: () -> Unit): TextView {
        val normal = GradientDrawable().apply {
            cornerRadius = dpf(14f)
            setColor(accent)
        }
        val pressed = GradientDrawable().apply {
            cornerRadius = dpf(14f)
            setColor(MuseTheme.tone(accent, .75f, .82f))
        }
        return TextView(context).apply {
            text = label
            textSize = 14.5f
            typeface = MuseTheme.sans
            gravity = Gravity.CENTER
            setTextColor(MuseTheme.onAccent(accent))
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
            cornerRadius = dpf(14f)
            setColor(MuseTheme.background)
            setStroke(dp(1).coerceAtLeast(1), MuseTheme.panelStroke)
        }
        val pressed = GradientDrawable().apply {
            cornerRadius = dpf(14f)
            setColor(Color.rgb(34, 35, 34))
            setStroke(dp(1).coerceAtLeast(1), MuseTheme.inkMuted)
        }
        return TextView(context).apply {
            text = label
            textSize = 13.5f
            typeface = MuseTheme.sans
            gravity = Gravity.CENTER
            setTextColor(MuseTheme.ink)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), pressed)
                addState(intArrayOf(), normal)
            }
            setOnClickListener { onClick() }
        }
    }

    private class BackChevron(context: Context, color: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            paint.strokeWidth = 2.4f * resources.displayMetrics.density
            val cx = width / 2f
            val cy = height / 2f
            val s = width * .24f
            path.rewind()
            path.moveTo(cx + s * .5f, cy - s)
            path.lineTo(cx - s * .6f, cy)
            path.lineTo(cx + s * .5f, cy + s)
            canvas.drawPath(path, paint)
        }
    }

    private class RefreshIconView(context: Context, var accent: Int) : View(context) {
        var spinning: Boolean = false
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val arcBox = RectF()
        private val arrow = Path()

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            val cx = width / 2f
            val cy = height / 2f
            val r = minOf(width, height) / 2f - d

            fill.color = if (spinning) MuseTheme.panel else accent
            canvas.drawCircle(cx, cy, r, fill)
            if (spinning) {
                stroke.strokeWidth = 1.5f * d
                stroke.color = accent
                canvas.drawCircle(cx, cy, r, stroke)
            }

            val iconColor = if (spinning) accent else MuseTheme.onAccent(accent)
            stroke.color = iconColor
            stroke.strokeWidth = 2.2f * d
            val ir = r * .44f
            arcBox.set(cx - ir, cy - ir, cx + ir, cy + ir)

            canvas.save()
            if (spinning) {
                val angle = ((android.os.SystemClock.uptimeMillis() % 1100L) / 1100f) * 360f
                canvas.rotate(angle, cx, cy)
                canvas.drawArc(arcBox, -40f, 290f, false, stroke)
                // Small arrowhead at the -40° end of the arc.
                val ax = cx + ir * kotlin.math.cos(Math.toRadians(-40.0)).toFloat()
                val ay = cy + ir * kotlin.math.sin(Math.toRadians(-40.0)).toFloat()
                arrow.rewind()
                arrow.moveTo(ax - 4.2f * d, ay - 0.8f * d)
                arrow.lineTo(ax + 0.6f * d, ay + 0.4f * d)
                arrow.lineTo(ax - 0.6f * d, ay - 4.8f * d)
                canvas.drawPath(arrow, stroke)
            } else {
                canvas.drawArc(arcBox, -40f, 290f, false, stroke)
                // Small arrowhead at the -40° end of the arc.
                val ax = cx + ir * kotlin.math.cos(Math.toRadians(-40.0)).toFloat()
                val ay = cy + ir * kotlin.math.sin(Math.toRadians(-40.0)).toFloat()
                arrow.rewind()
                arrow.moveTo(ax - 4.2f * d, ay - 0.8f * d)
                arrow.lineTo(ax + 0.6f * d, ay + 0.4f * d)
                arrow.lineTo(ax - 0.6f * d, ay - 4.8f * d)
                canvas.drawPath(arrow, stroke)
            }
            canvas.restore()

            if (spinning) postInvalidateOnAnimation()
        }
    }
}
