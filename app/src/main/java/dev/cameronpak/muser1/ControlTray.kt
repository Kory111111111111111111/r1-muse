package dev.cameronpak.muser1

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Pure tray button geometry: scales button size and gap so buttons never overlap at high display density. */
internal object TrayLayout {
    data class Metrics(val size: Float, val gap: Float, val left: Float, val top: Float)

    fun compute(width: Int, height: Int, count: Int, density: Float): Metrics {
        if (count <= 0 || width <= 0 || height <= 0 || density <= 0f) return Metrics(0f, 0f, 0f, 0f)
        val pad = 12f * density
        val minGap = 8f * density
        val maxGap = 18f * density
        val maxSize = 60f * density
        val minSize = 16f * density
        val avail = (width - 2f * pad).coerceAtLeast(minSize)
        val size = if (count == 1) min(maxSize, avail)
            else min(maxSize, (avail - (count - 1) * minGap) / count).coerceAtLeast(minSize)
        val gap = if (count <= 1) 0f else ((avail - count * size) / (count - 1)).coerceIn(0f, maxGap)
        val total = count * size + (count - 1) * gap
        val left = ((width - total) / 2f).coerceAtLeast(0f)
        val top = (height - size - 18f * density).coerceAtLeast(0f)
        return Metrics(size, gap, left, top)
    }

    fun leftAt(m: Metrics, index: Int): Float = m.left + index * (m.size + m.gap)
}

/**
 * Local addition: the controls that rise from the bottom on a swipe up, modelled on the Muse Charm
 * as seen in owners' videos: a shade over the lower part of the avatar, a status line (battery,
 * clock, Wi-Fi) and a row of accent-coloured blob buttons.
 */
internal class ControlTray(context: Context) : View(context) {
    class Item(val icon: String, val action: () -> Unit)

    var items: List<Item> = emptyList()
    var accent = Color.rgb(120, 100, 255)
    var soundOn: () -> Boolean = { true }
    var onDismiss: () -> Unit = {}
    /** 0 hidden, 1 fully shown; buttons pop in as it grows. */
    var shown = 0f
        set(value) { field = value; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(226, 226, 232); typeface = Typeface.MONOSPACE; textAlign = Paint.Align.CENTER }
    private val shape = Path()
    private val pop = OvershootInterpolator(2.4f)
    private var chargeLevel = -1
    private var chargeReadAt = 0L
    private fun dp(value: Float) = value * resources.displayMetrics.density
    init { defaultFocusHighlightEnabled = false }

    private fun metrics() = TrayLayout.compute(width, height, items.size, resources.displayMetrics.density)
    private fun button(index: Int, m: TrayLayout.Metrics = metrics()): RectF {
        val left = TrayLayout.leftAt(m, index)
        return RectF(left, m.top, left + m.size, m.top + m.size)
    }

    override fun onDraw(canvas: Canvas) {
        if (shown <= 0f) return
        val m = metrics()
        // Shade: black rising from the bottom so the buttons read over the avatar.
        fill.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), intArrayOf(Color.TRANSPARENT, Color.argb((235 * shown).toInt(), 0, 0, 0), Color.argb((255 * shown).toInt(), 0, 0, 0)),
            floatArrayOf(0f, .42f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        fill.shader = null
        drawStatus(canvas, m)
        items.forEachIndexed { index, item ->
            val grow = pop.getInterpolation(((shown - index * .09f) / .6f).coerceIn(0f, 1f))
            if (grow <= 0f) return@forEachIndexed
            val r = button(index, m)
            canvas.save(); canvas.scale(grow, grow, r.centerX(), r.centerY())
            fill.color = accent
            if (index % 2 == 0) blob(canvas, r) else canvas.drawCircle(r.centerX(), r.centerY(), r.width() * .47f, fill)
            icon(canvas, item.icon, r)
            canvas.restore()
        }
    }

    /** A soft wavy-edged shape, as the Charm's buttons have. */
    private fun blob(canvas: Canvas, r: RectF) {
        shape.rewind()
        val steps = 72; val base = r.width() * .47f
        for (i in 0..steps) {
            val a = i * 2 * PI / steps
            val radius = base * (1f + .085f * cos(a * 4).toFloat())
            val x = r.centerX() + (cos(a) * radius).toFloat(); val y = r.centerY() + (sin(a) * radius).toFloat()
            if (i == 0) shape.moveTo(x, y) else shape.lineTo(x, y)
        }
        shape.close(); canvas.drawPath(shape, fill)
    }

    private fun icon(canvas: Canvas, name: String, r: RectF) {
        val cx = r.centerX(); val cy = r.centerY(); val u = r.width() / 60f
        ink.strokeWidth = 2.6f * u; ink.style = Paint.Style.STROKE; ink.color = Color.WHITE
        when (name) {
            "camera" -> {
                canvas.drawRoundRect(cx - 13 * u, cy - 8 * u, cx + 13 * u, cy + 10 * u, 4 * u, 4 * u, ink)
                canvas.drawCircle(cx, cy + 1 * u, 4.6f * u, ink)
                canvas.drawLine(cx - 5 * u, cy - 11 * u, cx + 5 * u, cy - 11 * u, ink)
            }
            "notes" -> {
                ink.style = Paint.Style.FILL
                val heights = floatArrayOf(6f, 13f, 20f, 11f, 16f, 7f)
                for (i in heights.indices) {
                    val x = cx - 12.5f * u + i * 5f * u
                    canvas.drawRoundRect(x - 1.5f * u, cy - heights[i] * u / 2, x + 1.5f * u, cy + heights[i] * u / 2, 1.5f * u, 1.5f * u, ink)
                }
            }
            "chat" -> {
                canvas.drawRoundRect(cx - 13 * u, cy - 10 * u, cx + 13 * u, cy + 6 * u, 6 * u, 6 * u, ink)
                shape.rewind(); shape.moveTo(cx - 6 * u, cy + 6 * u); shape.lineTo(cx - 8 * u, cy + 12 * u); shape.lineTo(cx, cy + 6 * u)
                canvas.drawPath(shape, ink)
            }
            "toys" -> {
                repeat(3) { lobe ->
                    val a = (lobe * 120.0 - 90.0) * PI / 180.0
                    canvas.drawCircle(cx + (cos(a) * 8.5 * u).toFloat(), cy + (sin(a) * 8.5 * u).toFloat(), 5.2f * u, ink)
                }
                ink.style = Paint.Style.FILL; canvas.drawCircle(cx, cy, 2.6f * u, ink)
            }
            "sound" -> {
                shape.rewind(); shape.moveTo(cx - 12 * u, cy - 4 * u); shape.lineTo(cx - 6 * u, cy - 4 * u); shape.lineTo(cx, cy - 10 * u)
                shape.lineTo(cx, cy + 10 * u); shape.lineTo(cx - 6 * u, cy + 4 * u); shape.lineTo(cx - 12 * u, cy + 4 * u); shape.close()
                canvas.drawPath(shape, ink)
                if (soundOn()) {
                    canvas.drawArc(cx - 4 * u, cy - 7 * u, cx + 8 * u, cy + 7 * u, -50f, 100f, false, ink)
                    canvas.drawArc(cx - 4 * u, cy - 12 * u, cx + 14 * u, cy + 12 * u, -45f, 90f, false, ink)
                } else {
                    canvas.drawLine(cx + 5 * u, cy - 5 * u, cx + 13 * u, cy + 5 * u, ink); canvas.drawLine(cx + 13 * u, cy - 5 * u, cx + 5 * u, cy + 5 * u, ink)
                }
            }
            else -> { // settings: a gear
                canvas.drawCircle(cx, cy, 4.4f * u, ink)
                shape.rewind()
                for (i in 0 until 16) {
                    val a = i * 2 * PI / 16
                    val radius = (if (i % 2 == 0) 12.5f else 9.2f) * u
                    val x = cx + (cos(a) * radius).toFloat(); val y = cy + (sin(a) * radius).toFloat()
                    if (i == 0) shape.moveTo(x, y) else shape.lineTo(x, y)
                }
                shape.close(); canvas.drawPath(shape, ink)
            }
        }
    }

    private fun drawStatus(canvas: Canvas, m: TrayLayout.Metrics) {
        val alpha = (255 * shown).toInt().coerceIn(0, 255)
        val y = (m.top - dp(22f)).coerceAtLeast(dp(24f))
        text.alpha = alpha; text.textSize = dp(20f)
        val now = java.util.Calendar.getInstance()
        val hour = now.get(java.util.Calendar.HOUR).let { if (it == 0) 12 else it }
        canvas.drawText("%d:%02d".format(hour, now.get(java.util.Calendar.MINUTE)), width / 2f, y, text)
        // Battery, left of the clock (cached to avoid sticky broadcast IPC every animation frame).
        val uptime = SystemClock.uptimeMillis()
        if (chargeLevel < 0 || uptime - chargeReadAt > 2000L) {
            val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            chargeLevel = battery?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: 0
            chargeReadAt = uptime
        }
        val level = chargeLevel
        ink.color = Color.rgb(226, 226, 232); ink.alpha = alpha; ink.strokeWidth = dp(1.6f); ink.style = Paint.Style.STROKE
        val bx = width / 2f - dp(74f); val by = y - dp(15f)
        canvas.drawRoundRect(bx, by, bx + dp(24f), by + dp(13f), dp(3f), dp(3f), ink)
        canvas.drawLine(bx + dp(26.5f), by + dp(4f), bx + dp(26.5f), by + dp(9f), ink)
        ink.style = Paint.Style.FILL
        canvas.drawRoundRect(bx + dp(2.5f), by + dp(2.5f), bx + dp(2.5f) + dp(19f) * level / 100f, by + dp(10.5f), dp(1.5f), dp(1.5f), ink)
        // Wi-Fi, right of the clock.
        ink.style = Paint.Style.STROKE
        val wx = width / 2f + dp(62f); val wy = y - dp(3f)
        for (ring in 1..3) canvas.drawArc(wx - dp(4f) * ring, wy - dp(4f) * ring, wx + dp(4f) * ring, wy + dp(4f) * ring, -135f, 90f, false, ink)
        ink.style = Paint.Style.FILL; canvas.drawCircle(wx, wy, dp(1.6f), ink)
        ink.alpha = 255
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (shown < .5f) return false
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            val m = metrics()
            val hit = items.indices.firstOrNull { button(it, m).contains(event.x, event.y) }
            if (hit != null) { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); items[hit].action(); invalidate() }
            else if (event.y < m.top - dp(32f)) onDismiss()
        }
        return true
    }
}
