package dev.cameronpak.muser1.gadgetapps

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import kotlin.math.min

/**
 * The R1 launcher for installed gadget apps: a scrollable list of coloured discs with the app's
 * glyph (or its initial), the app title beside it, a Close row, and a hold-to-remove ask.
 * Touch scrolls and taps open, as the upstream launcher does; the side button's talk hold stays
 * with Muse, so an on-screen Close control is always present.
 */
@SuppressLint("ViewConstructor")
internal class GadgetLauncher(
    context: Context,
    private val accent: Int,
    private val entries: List<GadgetAppStore.CatalogEntry>,
    private val runningId: String?,
    private val onOpen: (GadgetAppStore.CatalogEntry) -> Unit,
    private val onRemoveAsk: (GadgetAppStore.CatalogEntry) -> Unit,
    private val onClose: () -> Unit,
) : View(context) {

    private class Row(val entry: GadgetAppStore.CatalogEntry?, val top: Int, val height: Int) {
        val isClose get() = entry == null
    }

    private val rows = ArrayList<Row>()
    private var scroll = 0f
    private var maxScroll = 0f
    private var downY = 0f
    private var downX = 0f
    private var downAt = 0
    private var downRow = -1
    private var dragging = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val small = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
    }

    private fun dpf(value: Float) = value * resources.displayMetrics.density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        relayout()
    }

    private fun relayout() {
        rows.clear()
        val rowHeight = dpf(64f).toInt()
        var top = dpf(12f).toInt()
        val count = entries.size
        for (i in 0 until count) {
            rows.add(Row(entries[i], top, rowHeight))
            top += rowHeight + dpf(6f).toInt()
        }
        rows.add(Row(null, top, rowHeight)) // Close
        val content = top + rowHeight + dpf(24f).toInt()
        maxScroll = (content - height).coerceAtLeast(0).toFloat()
        scroll = scroll.coerceIn(0f, maxScroll)
    }

    private fun rowAt(y: Float): Int {
        for (i in rows.indices) {
            val row = rows[i]
            if (y >= row.top - scroll && y < row.top - scroll + row.height) return i
        }
        return -1
    }

    @SuppressLint("DrawLayout")
    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        val w = width.toFloat()
        text.color = MuseAppsInk.ink
        small.color = MuseAppsInk.muted
        canvas.drawText("APPS", dpf(20f), dpf(30f), small.apply { textSize = dpf(12f) })
        if (entries.isEmpty()) {
            text.textSize = dpf(15f)
            text.color = MuseAppsInk.muted
            canvas.drawText("No apps installed", w / 2f, height / 2f, text.apply { textAlign = Paint.Align.CENTER })
            text.textAlign = Paint.Align.LEFT
        }
        stroke.color = MuseAppsInk.panelStroke
        for ((index, row) in rows.withIndex()) {
            val top = row.top - scroll
            if (top + row.height < 0 || top > height) continue
            val entry = row.entry
            if (entry == null) {
                // Close row
                val cx = w / 2f
                val cy = top + row.height / 2f
                text.textSize = dpf(15f)
                text.color = MuseAppsInk.ink
                text.textAlign = Paint.Align.CENTER
                canvas.drawText("Close", cx, cy + dpf(5f), text)
                text.textAlign = Paint.Align.LEFT
                if (downRow == index) {
                    fill.color = MuseAppsInk.press
                    canvas.drawRoundRect(dpf(12f), top, w - dpf(12f), top + row.height, dpf(14f), dpf(14f), fill)
                }
                continue
            }
            if (downRow == index) {
                fill.color = MuseAppsInk.press
                canvas.drawRoundRect(dpf(12f), top, w - dpf(12f), top + row.height, dpf(14f), dpf(14f), fill)
            }
            // The coloured disc with the glyph or the initial.
            val disc = dpf(44f)
            val dx = dpf(20f)
            val dy = top + (row.height - disc) / 2f
            fill.color = launcherColor(entry.color.ifBlank { null })
            canvas.drawCircle(dx + disc / 2, dy + disc / 2, disc / 2, fill)
            drawGlyph(canvas, entry, dx, dy, disc)
            if (entry.id == runningId) {
                fill.color = Color.WHITE
                canvas.drawCircle(dx + disc - dpf(4f), dy + dpf(4f), dpf(3.5f), fill)
            }
            text.textSize = dpf(16f)
            text.color = MuseAppsInk.ink
            val label = entry.title.ifBlank { entry.name }
            canvas.drawText(label, dx + disc + dpf(14f), dy + disc / 2 + dpf(6f), text)
        }
        // Scroll indicator
        if (maxScroll > 0) {
            fill.color = MuseAppsInk.muted
            fill.alpha = 90
            val barH = (height * height / (height + maxScroll)).coerceAtLeast(dpf(30f))
            val barY = (height - barH) * (scroll / maxScroll)
            canvas.drawRoundRect(w - dpf(4f), barY, w - dpf(2f), barY + barH, dpf(1f), dpf(1f), fill)
            fill.alpha = 255
        }
    }

    private fun drawGlyph(canvas: Canvas, entry: GadgetAppStore.CatalogEntry, x: Float, y: Float, disc: Float) {
        val inkOnDisc = Color.BLACK
        glyph.color = inkOnDisc
        val cx = x + disc / 2f
        val cy = y + disc / 2f
        val u = disc / 44f
        glyph.strokeWidth = 2.2f * u
        MuseAppsGlyphs.draw(canvas, glyph, fill, entry.icon, cx, cy, u, inkOnDisc) {
            // Fallback: the title's first letter.
            fill.color = inkOnDisc
            text.textSize = disc * .42f
            text.textAlign = Paint.Align.CENTER
            canvas.drawText(entry.title.firstOrNull()?.uppercase() ?: entry.name.first().uppercase(), cx, cy + disc * .15f, text)
            text.textAlign = Paint.Align.LEFT
            fill.color = 0
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = event.y; downX = event.x; downAt = android.os.SystemClock.uptimeMillis().toInt()
                downRow = rowAt(event.y); dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = event.y - downY
                if (dragging || kotlin.math.abs(dy) > dpf(8f)) {
                    dragging = true
                    scroll = (scroll - dy).coerceIn(0f, maxScroll)
                    downY = event.y
                    downRow = -1
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging && downRow >= 0) {
                    val row = rows[downRow]
                    val entry = row.entry
                    performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                    if (entry == null) onClose()
                    else onOpen(entry)
                }
                downRow = -1
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> { downRow = -1; invalidate() }
        }
        return true
    }
}

/** The launcher's palette, close to the SDK's Style. */
private object MuseAppsInk {
    val ink = 0xD8D5CC
    val muted = 0x8E8CA8
    val panelStroke = 0x23232B
    val press = 0x1C1C22
}

/** Simple line glyphs for the manifest's icon names; unknown names fall back to the initial. */
internal object MuseAppsGlyphs {
    fun draw(
        canvas: Canvas,
        glyph: Paint,
        fill: Paint,
        name: String,
        cx: Float,
        cy: Float,
        u: Float,
        ink: Int,
        fallback: () -> Unit,
    ) {
        when (name) {
            "timer" -> {
                canvas.drawCircle(cx, cy + 1 * u, 10 * u, glyph)
                canvas.drawLine(cx, cy - 4 * u, cx, cy + 1 * u, glyph)
                canvas.drawLine(cx, cy - 10 * u, cx - 3 * u, cy - 10 * u, glyph)
                canvas.drawLine(cx, cy - 10 * u, cx + 3 * u, cy - 10 * u, glyph)
            }
            "clock" -> {
                canvas.drawCircle(cx, cy, 10 * u, glyph)
                canvas.drawLine(cx, cy - 6 * u, cx, cy, glyph)
                canvas.drawLine(cx, cy, cx + 4 * u, cy + 3 * u, glyph)
            }
            "check" -> {
                canvas.drawCircle(cx, cy, 10 * u, glyph)
                canvas.drawLine(cx - 4.5f * u, cy + 0.5f * u, cx - 1.2f * u, cy + 4 * u, glyph)
                canvas.drawLine(cx - 1.2f * u, cy + 4 * u, cx + 5 * u, cy - 3.6f * u, glyph)
            }
            "chat" -> {
                canvas.drawRoundRect(cx - 10 * u, cy - 8 * u, cx + 10 * u, cy + 5 * u, 4 * u, 4 * u, glyph)
                canvas.drawLine(cx - 4 * u, cy + 5 * u, cx - 6 * u, cy + 10 * u, glyph)
                canvas.drawLine(cx - 6 * u, cy + 10 * u, cx, cy + 5 * u, glyph)
            }
            "music" -> {
                canvas.drawLine(cx - 2 * u, cy + 6 * u, cx - 2 * u, cy - 6 * u, glyph)
                canvas.drawLine(cx + 6 * u, cy + 4 * u, cx + 6 * u, cy - 8 * u, glyph)
                canvas.drawLine(cx - 2 * u, cy - 6 * u, cx + 6 * u, cy - 8 * u, glyph)
                glyph.style = Paint.Style.FILL
                canvas.drawCircle(cx - 4.5f * u, cy + 6 * u, 2.6f * u, glyph)
                canvas.drawCircle(cx + 3.5f * u, cy + 4 * u, 2.6f * u, glyph)
                glyph.style = Paint.Style.STROKE
            }
            "heart" -> {
                glyph.style = Paint.Style.FILL
                fill.color = ink
                canvas.drawCircle(cx - 4 * u, cy - 2 * u, 5 * u, fill)
                canvas.drawCircle(cx + 4 * u, cy - 2 * u, 5 * u, fill)
                val path = android.graphics.Path()
                path.moveTo(cx - 8.6f * u, cy)
                path.lineTo(cx, cy + 8.6f * u)
                path.lineTo(cx + 8.6f * u, cy)
                path.close()
                canvas.drawPath(path, fill)
                fill.color = 0
                glyph.style = Paint.Style.STROKE
            }
            "leaf" -> {
                canvas.drawArc(cx - 10 * u, cy - 10 * u, cx + 10 * u, cy + 10 * u, -90f, 180f, false, glyph)
                canvas.drawLine(cx, cy + 9 * u, cx, cy - 9 * u, glyph)
            }
            "bolt" -> {
                glyph.style = Paint.Style.FILL
                fill.color = ink
                val path = android.graphics.Path()
                path.moveTo(cx + 2 * u, cy - 10 * u)
                path.lineTo(cx - 6 * u, cy + 1 * u)
                path.lineTo(cx - 1 * u, cy + 1 * u)
                path.lineTo(cx - 2 * u, cy + 10 * u)
                path.lineTo(cx + 6 * u, cy - 1 * u)
                path.lineTo(cx + 1 * u, cy - 1 * u)
                path.close()
                canvas.drawPath(path, fill)
                fill.color = 0
                glyph.style = Paint.Style.STROKE
            }
            "star" -> {
                glyph.style = Paint.Style.FILL
                fill.color = ink
                val path = android.graphics.Path()
                val starPoints = 5
                for (i in 0 until starPoints * 2) {
                    val r = (if (i % 2 == 0) 10f else 4.2f) * u
                    val a = Math.toRadians(i * 180.0 / starPoints - 90)
                    val x = cx + (Math.cos(a) * r).toFloat()
                    val y = cy + (Math.sin(a) * r).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                canvas.drawPath(path, fill)
                fill.color = 0
                glyph.style = Paint.Style.STROKE
            }
            "smile" -> {
                canvas.drawCircle(cx, cy, 10 * u, glyph)
                canvas.drawArc(cx - 5 * u, cy - 3 * u, cx + 5 * u, cy + 5 * u, 20f, 140f, false, glyph)
                glyph.style = Paint.Style.FILL
                canvas.drawCircle(cx - 3.4f * u, cy - 2.6f * u, 1.5f * u, glyph)
                canvas.drawCircle(cx + 3.4f * u, cy - 2.6f * u, 1.5f * u, glyph)
                glyph.style = Paint.Style.STROKE
            }
            "game" -> {
                canvas.drawRoundRect(cx - 10 * u, cy - 6 * u, cx + 10 * u, cy + 6 * u, 6 * u, 6 * u, glyph)
                canvas.drawLine(cx - 5 * u, cy, cx - 2 * u, cy, glyph)
                canvas.drawLine(cx - 3.5f * u, cy - 1.5f * u, cx - 3.5f * u, cy + 1.5f * u, glyph)
                canvas.drawCircle(cx + 4 * u, cy - 1.5f * u, 1.2f * u, glyph)
                canvas.drawCircle(cx + 5.5f * u, cy + 1.5f * u, 1.2f * u, glyph)
            }
            "book" -> {
                canvas.drawLine(cx - 9 * u, cy - 8 * u, cx - 9 * u, cy + 8 * u, glyph)
                canvas.drawArc(cx - 9 * u, cy - 8 * u, cx + 9 * u, cy + 8 * u, -90f, 90f, false, glyph)
                canvas.drawArc(cx - 9 * u, cy - 8 * u, cx + 9 * u, cy + 8 * u, 0f, 90f, false, glyph)
            }
            "chart" -> {
                canvas.drawLine(cx - 9 * u, cy + 8 * u, cx + 9 * u, cy + 8 * u, glyph)
                canvas.drawLine(cx - 6 * u, cy + 6 * u, cx - 6 * u, cy, glyph)
                canvas.drawLine(cx, cy + 6 * u, cx, cy - 4 * u, glyph)
                canvas.drawLine(cx + 6 * u, cy + 6 * u, cx + 6 * u, cy - 8 * u, glyph)
            }
            "bell" -> {
                canvas.drawArc(cx - 8 * u, cy - 9 * u, cx + 8 * u, cy + 9 * u, 180f, 180f, false, glyph)
                canvas.drawLine(cx - 8 * u, cy, cx + 8 * u, cy, glyph)
                canvas.drawArc(cx - 3 * u, cy, cx + 3 * u, cy + 5 * u, 0f, 180f, false, glyph)
            }
            "camera" -> {
                canvas.drawRoundRect(cx - 10 * u, cy - 6 * u, cx + 10 * u, cy + 7 * u, 3 * u, 3 * u, glyph)
                canvas.drawCircle(cx, cy + 0.5f * u, 3.5f * u, glyph)
                canvas.drawLine(cx - 4 * u, cy - 8 * u, cx + 4 * u, cy - 8 * u, glyph)
            }
            "moon" -> {
                canvas.drawArc(cx - 10 * u, cy - 10 * u, cx + 10 * u, cy + 10 * u, 110f, 220f, false, glyph)
                canvas.drawArc(cx - 2 * u, cy - 10 * u, cx + 14 * u, cy + 10 * u, 180f, 160f, false, glyph)
            }
            "sun" -> {
                canvas.drawCircle(cx, cy, 5.5f * u, glyph)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    canvas.drawLine(cx + (Math.cos(a) * 7.5 * u).toFloat(), cy + (Math.sin(a) * 7.5 * u).toFloat(),
                        cx + (Math.cos(a) * 10 * u).toFloat(), cy + (Math.sin(a) * 10 * u).toFloat(), glyph)
                }
            }
            "cloud" -> {
                canvas.drawArc(cx - 11 * u, cy - 4 * u, cx + 1 * u, cy + 8 * u, 180f, 180f, false, glyph)
                canvas.drawArc(cx - 5 * u, cy - 10 * u, cx + 9 * u, cy + 4 * u, 140f, 220f, false, glyph)
                canvas.drawLine(cx - 11 * u, cy + 2 * u, cx + 9 * u, cy + 2 * u, glyph)
            }
            "drop" -> {
                canvas.drawArc(cx - 8 * u, cy - 2 * u, cx + 8 * u, cy + 10 * u, 0f, 360f, false, glyph)
                val path = android.graphics.Path()
                path.moveTo(cx - 5.6f * u, cy + 2 * u)
                path.quadTo(cx, cy - 12 * u, cx + 5.6f * u, cy + 2 * u)
                canvas.drawPath(path, glyph)
            }
            "pulse" -> {
                canvas.drawLine(cx - 10 * u, cy, cx - 4 * u, cy, glyph)
                canvas.drawLine(cx - 4 * u, cy, cx - 2 * u, cy - 5 * u, glyph)
                canvas.drawLine(cx - 2 * u, cy - 5 * u, cx + 1 * u, cy + 5 * u, glyph)
                canvas.drawLine(cx + 1 * u, cy + 5 * u, cx + 3 * u, cy, glyph)
                canvas.drawLine(cx + 3 * u, cy, cx + 10 * u, cy, glyph)
            }
            "mic" -> {
                canvas.drawRoundRect(cx - 3 * u, cy - 9 * u, cx + 3 * u, cy + 3 * u, 3 * u, 3 * u, glyph)
                canvas.drawArc(cx - 6 * u, cy - 2 * u, cx + 6 * u, cy + 8 * u, 0f, 180f, false, glyph)
                canvas.drawLine(cx, cy + 8 * u, cx, cy + 10 * u, glyph)
            }
            "list" -> {
                for (i in 0..2) {
                    canvas.drawCircle(cx - 6 * u, cy - 6 * u + i * 6 * u, 1.4f * u, glyph)
                    canvas.drawLine(cx - 2 * u, cy - 6 * u + i * 6 * u, cx + 8 * u, cy - 6 * u + i * 6 * u, glyph)
                }
            }
            "note" -> {
                canvas.drawRoundRect(cx - 8 * u, cy - 9 * u, cx + 8 * u, cy + 9 * u, 2 * u, 2 * u, glyph)
                canvas.drawLine(cx - 4 * u, cy - 3 * u, cx + 4 * u, cy - 3 * u, glyph)
                canvas.drawLine(cx - 4 * u, cy + 2 * u, cx + 4 * u, cy + 2 * u, glyph)
            }
            "calendar" -> {
                canvas.drawRoundRect(cx - 9 * u, cy - 7 * u, cx + 9 * u, cy + 9 * u, 2 * u, 2 * u, glyph)
                canvas.drawLine(cx - 9 * u, cy - 2 * u, cx + 9 * u, cy - 2 * u, glyph)
                canvas.drawLine(cx - 4 * u, cy - 9 * u, cx - 4 * u, cy - 5 * u, glyph)
                canvas.drawLine(cx + 4 * u, cy - 9 * u, cx + 4 * u, cy - 5 * u, glyph)
            }
            "compass" -> {
                canvas.drawCircle(cx, cy, 10 * u, glyph)
                val path = android.graphics.Path()
                path.moveTo(cx, cy - 6 * u)
                path.lineTo(cx + 2.5f * u, cy)
                path.lineTo(cx, cy + 6 * u)
                path.lineTo(cx - 2.5f * u, cy)
                path.close()
                canvas.drawPath(path, glyph)
            }
            "globe" -> {
                canvas.drawCircle(cx, cy, 10 * u, glyph)
                canvas.drawArc(cx - 4 * u, cy - 10 * u, cx + 4 * u, cy + 10 * u, 270f, 180f, false, glyph)
                canvas.drawLine(cx - 10 * u, cy, cx + 10 * u, cy, glyph)
            }
            "cup" -> {
                canvas.drawRoundRect(cx - 7 * u, cy - 6 * u, cx + 4 * u, cy + 8 * u, 2 * u, 2 * u, glyph)
                canvas.drawArc(cx + 2 * u, cy - 3 * u, cx + 9 * u, cy + 3 * u, -90f, 180f, false, glyph)
            }
            "home" -> {
                val path = android.graphics.Path()
                path.moveTo(cx - 9 * u, cy + 1 * u)
                path.lineTo(cx, cy - 9 * u)
                path.lineTo(cx + 9 * u, cy + 1 * u)
                path.close()
                canvas.drawPath(path, glyph)
                canvas.drawRoundRect(cx - 6 * u, cy + 1 * u, cx + 6 * u, cy + 8 * u, 1 * u, 1 * u, glyph)
            }
            "pin" -> {
                canvas.drawCircle(cx, cy - 2 * u, 6 * u, glyph)
                canvas.drawCircle(cx, cy - 2 * u, 2 * u, glyph)
                canvas.drawLine(cx, cy + 4 * u, cx, cy + 10 * u, glyph)
            }
            "flag" -> {
                canvas.drawLine(cx - 6 * u, cy - 10 * u, cx - 6 * u, cy + 10 * u, glyph)
                canvas.drawArc(cx - 6 * u, cy - 8 * u, cx + 8 * u, cy + 2 * u, -90f, 180f, false, glyph)
            }
            "wind" -> {
                canvas.drawArc(cx - 10 * u, cy - 8 * u, cx + 2 * u, cy + 2 * u, 90f, 180f, false, glyph)
                canvas.drawLine(cx - 10 * u, cy - 3 * u, cx + 9 * u, cy - 3 * u, glyph)
                canvas.drawLine(cx - 8 * u, cy + 3 * u, cx + 5 * u, cy + 3 * u, glyph)
            }
            "target" -> {
                canvas.drawCircle(cx, cy, 9 * u, glyph)
                canvas.drawCircle(cx, cy, 4.5f * u, glyph)
                canvas.drawCircle(cx, cy, 1.2f * u, glyph)
            }
            "bricks" -> {
                for (r in 0..2) for (c in 0..2) {
                    canvas.drawRoundRect(cx - 9 * u + c * 6 * u, cy - 7 * u + r * 5 * u,
                        cx - 4 * u + c * 6 * u, cy - 3 * u + r * 5 * u, 1 * u, 1 * u, glyph)
                }
            }
            "dice" -> {
                canvas.drawRoundRect(cx - 9 * u, cy - 9 * u, cx + 9 * u, cy + 9 * u, 3 * u, 3 * u, glyph)
                glyph.style = Paint.Style.FILL
                canvas.drawCircle(cx - 4 * u, cy - 4 * u, 1.4f * u, glyph)
                canvas.drawCircle(cx + 4 * u, cy + 4 * u, 1.4f * u, glyph)
                canvas.drawCircle(cx, cy, 1.4f * u, glyph)
                glyph.style = Paint.Style.STROKE
            }
            "spark" -> {
                glyph.style = Paint.Style.FILL
                fill.color = ink
                val path = android.graphics.Path()
                path.moveTo(cx, cy - 10 * u)
                path.lineTo(cx + 2.5f * u, cy - 2.5f * u)
                path.lineTo(cx + 10 * u, cy)
                path.lineTo(cx + 2.5f * u, cy + 2.5f * u)
                path.lineTo(cx, cy + 10 * u)
                path.lineTo(cx - 2.5f * u, cy + 2.5f * u)
                path.lineTo(cx - 10 * u, cy)
                path.lineTo(cx - 2.5f * u, cy - 2.5f * u)
                path.close()
                canvas.drawPath(path, fill)
                fill.color = 0
                glyph.style = Paint.Style.STROKE
            }
            else -> fallback()
        }
    }
}
