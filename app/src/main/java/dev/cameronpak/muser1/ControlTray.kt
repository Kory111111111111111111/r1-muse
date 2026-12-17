package dev.cameronpak.muser1

import android.animation.ValueAnimator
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
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.SystemClock
import android.text.format.DateFormat
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Button size and spacing for the tray row, scaled to keep the row inside the screen. */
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

/** Square-button corners: 16 dp at rest, 12 dp pressed, capped at half the button. */
internal object TrayShape {
    fun corner(size: Float, pressed: Float, density: Float): Float {
        val dp = MuseTheme.Shape.SQUARE_BUTTON +
            (MuseTheme.Shape.SQUARE_BUTTON_PRESSED - MuseTheme.Shape.SQUARE_BUTTON) * pressed.coerceIn(0f, 1f)
        return min(dp * density, size / 2f)
    }
}

/** A tray button acts only when the press began on it. */
internal object TrayPress {
    data class Result(val action: Int?, val dismiss: Boolean)

    fun resolve(downIndex: Int, upIndex: Int, upY: Float, top: Float, dismissGap: Float): Result = when {
        upIndex >= 0 && upIndex == downIndex -> Result(upIndex, false)
        upIndex >= 0 -> Result(null, false)
        upY < top - dismissGap -> Result(null, true)
        else -> Result(null, false)
    }
}

/** Pure formatting and signal-tier helpers for the tray status line. */
internal object TrayStatus {
    fun formatTime(hour24: Int, minute: Int, twentyFourHour: Boolean): String {
        val h = if (twentyFourHour) hour24.coerceIn(0, 23) else (hour24 % 12).let { if (it == 0) 12 else it }
        return if (twentyFourHour) "%02d:%02d".format(h, minute.coerceIn(0, 59))
        else "%d:%02d".format(h, minute.coerceIn(0, 59))
    }

    /** Returns -1 when offline, or 0..3 lit Wi-Fi rings when connected. */
    fun wifiRings(online: Boolean, signalLevel: Int?): Int = when {
        !online -> -1
        signalLevel == null -> 3
        else -> signalLevel.coerceIn(0, 3)
    }
}

/**
 * Controls that rise on a swipe up: a shade over the lower part of the avatar, a status line
 * (battery, clock, Wi-Fi) and a row of accent-coloured square buttons.
 */
internal class ControlTray(context: Context) : View(context) {
    companion object { /** 0 no link to Muse, 1 this r1's own network, 2 through the owner's phone. Set by the main screen. */
        @Volatile var linkKind: (() -> Int)? = null
    }
    class Item(val icon: String, val action: () -> Unit)

    var items: List<Item> = emptyList()
    var accent = MuseTheme.accentBright(context)
    var soundOn: () -> Boolean = { true }
    var onDismiss: () -> Unit = {}
    /** 0 hidden, 1 fully shown; buttons pop in as it grows. */
    var shown = 0f
        set(value) {
            field = value
            if (value == 0f) { pressAnimator?.cancel(); press = 0f; pressedIndex = -1; downIndex = -1 }
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MuseTheme.ink; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MuseTheme.ink; typeface = MuseTheme.mono; textAlign = Paint.Align.CENTER }
    private val shape = Path()
    private val pop = OvershootInterpolator(2.4f)
    // Pressed: the button dips and springs back. downIndex tracks the active gesture separately so stale presses never fire.
    private var downIndex = -1
    private var pressedIndex = -1
    private var press = 0f
    private var pressAnimator: ValueAnimator? = null
    private var shadeGradient: LinearGradient? = null
    private var shadeHeight = 0
    private var chargeLevel = -1
    private var charging = false
    private var wifiRings = 3
    private var statusReadAt = 0L
    private fun dp(value: Float) = value * resources.displayMetrics.density
    init {
        defaultFocusHighlightEnabled = false
        contentDescription = "Quick controls"
    }

    private fun metrics() = TrayLayout.compute(width, height, items.size, resources.displayMetrics.density)
    private fun button(index: Int, m: TrayLayout.Metrics = metrics()): RectF {
        val left = TrayLayout.leftAt(m, index)
        return RectF(left, m.top, left + m.size, m.top + m.size)
    }

    override fun onDraw(canvas: Canvas) {
        if (shown <= 0f) return
        val m = metrics()
        // Black rises from the bottom to keep the buttons readable over the avatar.
        if (shadeGradient == null || shadeHeight != height) {
            shadeHeight = height
            shadeGradient = LinearGradient(
                0f, 0f, 0f, height.toFloat(),
                intArrayOf(Color.TRANSPARENT, Color.argb(235, 0, 0, 0), Color.BLACK),
                floatArrayOf(0f, .42f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        fill.shader = shadeGradient
        fill.alpha = (255 * shown).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
        fill.shader = null
        fill.alpha = 255
        drawStatus(canvas, m)
        items.forEachIndexed { index, item ->
            val grow = pop.getInterpolation(((shown - index * .09f) / .6f).coerceIn(0f, 1f))
            if (grow <= 0f) return@forEachIndexed
            val r = button(index, m)
            val pressed = if (index == pressedIndex) press else 0f
            val dip = grow * (1f - .08f * pressed)
            canvas.save(); canvas.scale(dip, dip, r.centerX(), r.centerY())
            buttonShape(canvas, r, pressed)
            icon(canvas, item.icon, r)
            canvas.restore()
        }
    }

    /** Pressing tightens the corners and lays the state colour over the fill. */
    private fun buttonShape(canvas: Canvas, r: RectF, pressed: Float) {
        val corner = TrayShape.corner(r.width(), pressed, resources.displayMetrics.density)
        fill.color = accent
        canvas.drawRoundRect(r, corner, corner, fill)
        if (pressed > 0f) {
            fill.color = pressedLayer(pressed)
            canvas.drawRoundRect(r, corner, corner, fill)
        }
    }

    /** The on-colour at 10% over the accent, which darkens the fill. */
    private fun pressedLayer(pressed: Float): Int = MuseTheme.alpha(
        MuseTheme.onAccent(accent), (255 * MuseTheme.State.PRESSED * pressed).toInt(),
    )

    private fun animatePress(target: Float, spec: MuseSpring.Spec) {
        pressAnimator?.cancel()
        if (!isLaidOut) { press = target; invalidate(); return }
        pressAnimator = ValueAnimator.ofFloat(press, target).apply {
            duration = spec.settleMs().toLong()
            interpolator = MuseTheme.spring(spec)
            addUpdateListener { press = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun icon(canvas: Canvas, name: String, r: RectF) {
        val cx = r.centerX(); val cy = r.centerY(); val u = r.width() / 60f
        ink.strokeWidth = 2.6f * u; ink.style = Paint.Style.STROKE; ink.color = MuseTheme.ink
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
            "spaces" -> {
                val edge = 13f * u
                val inset = 3f * u
                val corner = 2f * u
                canvas.drawRoundRect(cx - edge, cy - edge, cx - inset, cy - inset, corner, corner, ink)
                canvas.drawRoundRect(cx + inset, cy - edge, cx + edge, cy - inset, corner, corner, ink)
                canvas.drawRoundRect(cx - edge, cy + inset, cx - inset, cy + edge, corner, corner, ink)
                canvas.drawRoundRect(cx + inset, cy + inset, cx + edge, cy + edge, corner, corner, ink)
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

    @Suppress("DEPRECATION", "MissingPermission")
    private fun refreshStatus(uptime: Long) {
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        chargeLevel = battery?.let { it.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: 0
        val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        charging = plugged != 0
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = runCatching { cm?.getNetworkCapabilities(cm.activeNetwork) }.getOrNull()
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val level = if (online && caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
            val rssi = (caps.transportInfo as? WifiInfo)?.rssi
                ?: runCatching { context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo?.rssi }.getOrNull()
            rssi?.takeIf { it in -126..-1 }?.let { WifiManager.calculateSignalLevel(it, 4) }
        } else null
        wifiRings = TrayStatus.wifiRings(online, level)
        statusReadAt = uptime
    }

    private fun drawStatus(canvas: Canvas, m: TrayLayout.Metrics) {
        val alpha = (255 * shown).toInt().coerceIn(0, 255)
        val y = (m.top - dp(22f)).coerceAtLeast(dp(24f))
        text.alpha = alpha; text.textSize = dp(20f)
        val now = java.util.Calendar.getInstance()
        val timeText = TrayStatus.formatTime(
            now.get(java.util.Calendar.HOUR_OF_DAY),
            now.get(java.util.Calendar.MINUTE),
            DateFormat.is24HourFormat(context),
        )
        canvas.drawText(timeText, width / 2f, y, text)
        // Battery and network status. Read at most every 2 s, not once per frame.
        val uptime = SystemClock.uptimeMillis()
        if (chargeLevel < 0 || uptime - statusReadAt > 2000L) refreshStatus(uptime)
        val level = chargeLevel
        ink.color = MuseTheme.ink; ink.alpha = alpha; ink.strokeWidth = dp(1.6f); ink.style = Paint.Style.STROKE
        val bx = width / 2f - dp(74f); val by = y - dp(15f)
        canvas.drawRoundRect(bx, by, bx + dp(24f), by + dp(13f), dp(3f), dp(3f), ink)
        canvas.drawLine(bx + dp(26.5f), by + dp(4f), bx + dp(26.5f), by + dp(9f), ink)
        ink.style = Paint.Style.FILL
        ink.color = when {
            charging -> Color.rgb(92, 214, 134)
            level <= 15 -> Color.rgb(242, 92, 84)
            else -> MuseTheme.ink
        }
        ink.alpha = alpha
        canvas.drawRoundRect(bx + dp(2.5f), by + dp(2.5f), bx + dp(2.5f) + dp(19f) * level / 100f, by + dp(10.5f), dp(1.5f), dp(1.5f), ink)
        // Network signal, right of the clock: Wi-Fi arcs for this r1's own network, a phone while the owner's
        // phone carries it.
        ink.style = Paint.Style.STROKE
        val wx = width / 2f + dp(62f); val wy = y - dp(3f)
        if ((linkKind?.invoke() ?: 1) == 2) {
            ink.color = MuseTheme.ink; ink.alpha = alpha
            canvas.drawRoundRect(wx - dp(5f), wy - dp(12f), wx + dp(5f), wy + dp(4f), dp(2.5f), dp(2.5f), ink)
            ink.style = Paint.Style.FILL; canvas.drawCircle(wx, wy + dp(1f), dp(1.2f), ink)
        } else {
            val dimAlpha = (alpha * .30f).toInt().coerceIn(0, 255)
            for (ring in 1..3) {
                ink.color = MuseTheme.ink
                ink.alpha = if (wifiRings >= ring) alpha else dimAlpha
                canvas.drawArc(wx - dp(4f) * ring, wy - dp(4f) * ring, wx + dp(4f) * ring, wy + dp(4f) * ring, -135f, 90f, false, ink)
            }
            ink.style = Paint.Style.FILL
            ink.color = MuseTheme.ink
            ink.alpha = if (wifiRings >= 0) alpha else dimAlpha
            canvas.drawCircle(wx, wy, dp(1.6f), ink)
            if (wifiRings < 0) {
                ink.style = Paint.Style.STROKE
                ink.color = Color.rgb(242, 92, 84)
                ink.alpha = alpha
                canvas.drawLine(wx - dp(8f), wy - dp(11f), wx + dp(8f), wy + dp(1f), ink)
            }
        }
        ink.color = MuseTheme.ink
        ink.alpha = 255
    }

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (shown < .5f) return false
        val m = metrics()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hit = items.indices.firstOrNull { button(it, m).contains(event.x, event.y) }
                downIndex = hit ?: -1
                if (hit != null) {
                    pressedIndex = hit; press = 0f
                    animatePress(1f, MuseSpring.SPATIAL_FAST)
                    MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (downIndex >= 0) {
                    val inside = button(downIndex, m).contains(event.x, event.y)
                    if (inside && press < .5f) animatePress(1f, MuseSpring.SPATIAL_FAST)
                    else if (!inside && press > .5f) animatePress(0f, MuseSpring.SPATIAL_FAST)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val startedOn = downIndex
                downIndex = -1
                val hit = items.indices.firstOrNull { button(it, m).contains(event.x, event.y) } ?: -1
                val outcome = TrayPress.resolve(startedOn, hit, event.y, m.top, dp(32f))
                animatePress(0f, MuseSpring.SPATIAL_DEFAULT)
                val action = outcome.action
                if (action != null) items[action].action() else if (outcome.dismiss) onDismiss()
                return true
            }
            MotionEvent.ACTION_CANCEL -> { downIndex = -1; animatePress(0f, MuseSpring.SPATIAL_DEFAULT); return true }
        }
        return true
    }
}
