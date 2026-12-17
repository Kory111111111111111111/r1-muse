package dev.cameronpak.muser1

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The ringing card for an alarm or timer: name in small capitals, time in large figures,
 * Stop and Snooze. It shakes in bursts while it rings.
 */
@SuppressLint("ViewConstructor")
internal class AlarmCard(context: Context, private val onStop: () -> Unit, private val onSnooze: () -> Unit) : View(context) {
    var title = "ALARM"
    var time = "00:00"
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val born = android.os.SystemClock.uptimeMillis()
    private var buzzed = -1L
    private fun dp(v: Float) = v * resources.displayMetrics.density
    private val card = RectF(); private val stop = RectF(); private val snooze = RectF()
    init { defaultFocusHighlightEnabled = false; isClickable = true }
    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        val t = android.os.SystemClock.uptimeMillis() - born
        // Half a second of shaking, half a second still, with a buzz at the start of each burst.
        val burst = t % 1000 < 520
        if (burst && t / 1000 != buzzed) { buzzed = t / 1000; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS) }
        val swing = if (burst) sin(t / 1000.0 * 2 * PI * 11).toFloat() * (1f - (t % 1000) / 520f) else 0f
        val pop = (t / 260f).coerceAtMost(1f).let { 1f + .08f * sin(it * PI).toFloat() }   // arrives with a small bounce
        card.set(dp(16f), height * .2f, width - dp(16f), height * .8f)
        c.save(); c.rotate(swing * 3.2f, width / 2f, height / 2f); c.translate(swing * dp(5f), 0f); c.scale(pop, pop, width / 2f, height / 2f)
        p.color = Color.rgb(255, 122, 24); c.drawRoundRect(card, dp(44f), dp(44f), p)
        text.color = Color.rgb(120, 44, 0); text.textAlign = Paint.Align.LEFT; text.letterSpacing = .18f; text.textSize = dp(13f); text.isFakeBoldText = true
        c.drawText(title.uppercase().take(22), card.left + dp(30f), card.top + dp(46f), text)
        text.letterSpacing = .04f; text.textSize = dp(86f); text.color = Color.rgb(74, 26, 0); text.textAlign = Paint.Align.CENTER
        c.drawText(time, width / 2f, card.centerY() + dp(20f), text)
        val by = card.bottom - dp(82f)
        stop.set(card.left + dp(26f), by, card.left + dp(92f), by + dp(56f)); snooze.set(card.left + dp(104f), by, card.right - dp(26f), by + dp(56f))
        p.color = Color.rgb(232, 96, 8); c.drawRoundRect(stop, dp(20f), dp(20f), p); c.drawRoundRect(snooze, dp(28f), dp(28f), p)
        p.color = Color.rgb(74, 26, 0); c.drawRoundRect(stop.centerX() - dp(10f), stop.centerY() - dp(10f), stop.centerX() + dp(10f), stop.centerY() + dp(10f), dp(4f), dp(4f), p)
        text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); text.isFakeBoldText = false; text.letterSpacing = 0f; text.textSize = dp(20f)
        c.drawText("Snooze", snooze.centerX(), snooze.centerY() + dp(7f), text); text.typeface = Typeface.MONOSPACE
        c.restore()
        postInvalidateOnAnimation()
    }
    private var downTarget = 0 // 1 stop, 2 snooze
    private fun hitButton(x: Float, y: Float): Int =
        if (y > stop.top - dp(16f) && y < stop.bottom + dp(16f)) {
            if (x < (stop.right + snooze.left) / 2f) 1 else 2
        } else 0
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> downTarget = hitButton(e.x, e.y)
            MotionEvent.ACTION_UP -> {
                val target = downTarget; downTarget = 0
                if (target != 0 && hitButton(e.x, e.y) == target) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    if (target == 1) onStop() else onSnooze()
                }
            }
            MotionEvent.ACTION_CANCEL -> downTarget = 0
        }
        return true
    }
}

/**
 * Theme page: colours on a ring around two sample bubbles. The first dot follows the Muse's
 * own colour, the others set a fixed colour for bubbles, buttons and marks.
 */
@SuppressLint("ViewConstructor")
internal class ThemePicker(context: Context, private val own: Int, private var chosen: Int?, private val onDone: (Int?) -> Unit) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private fun dp(v: Float) = v * resources.displayMetrics.density
    private val hues = floatArrayOf(350f, 20f, 40f, 75f, 130f, 165f, 195f, 215f, 255f, 285f, 320f)
    val selectedColor: Int? get() = chosen
    private fun colour(i: Int): Int = if (i == 0) own else Color.HSVToColor(floatArrayOf(hues[i - 1], .72f, 1f))
    private val current get() = chosen ?: own
    private fun spot(i: Int): FloatArray { val a = -PI / 2 + i * 2 * PI / (hues.size + 1); val r = width * .37f
        return floatArrayOf(width / 2f + (cos(a) * r).toFloat(), height * .53f + (sin(a) * r).toFloat()) }
    private fun backBox() = RectF(dp(12f), dp(10f), dp(60f), dp(58f))
    private var downSpot = -2 // -1 back, 0..hues.size swatches
    init { defaultFocusHighlightEnabled = false }
    override fun onDraw(c: Canvas) {
        c.drawColor(MuseTheme.background)
        val back = backBox()
        p.style = Paint.Style.FILL
        p.color = if (downSpot == -1) MuseTheme.mix(MuseTheme.panel, MuseTheme.ink, MuseTheme.State.PRESSED) else MuseTheme.panel
        c.drawCircle(back.centerX(), back.centerY(), back.width() / 2f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(1f); p.color = MuseTheme.panelStroke
        c.drawCircle(back.centerX(), back.centerY(), back.width() / 2f, p)
        p.strokeWidth = dp(2.4f); p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND; p.color = MuseTheme.ink
        c.drawLine(back.centerX() + dp(3f), back.centerY() - dp(7f), back.centerX() - dp(4f), back.centerY(), p)
        c.drawLine(back.centerX() - dp(4f), back.centerY(), back.centerX() + dp(3f), back.centerY() + dp(7f), p)
        p.style = Paint.Style.FILL
        text.typeface = MuseTheme.mono; text.letterSpacing = .2f; text.textSize = dp(15f); text.color = MuseTheme.ink; text.isFakeBoldText = true
        c.drawText("THEME", width / 2f, back.centerY() + dp(5f), text); text.letterSpacing = 0f; text.isFakeBoldText = false
        val hsv = FloatArray(3).also { Color.colorToHSV(current, it) }
        val cx = width / 2f; val cy = height * .53f
        p.color = Color.HSVToColor(floatArrayOf(hsv[0], .2f, 1f)); c.drawRoundRect(cx - dp(74f), cy - dp(46f), cx + dp(74f), cy - dp(6f), dp(20f), dp(20f), p)
        p.color = Color.HSVToColor(floatArrayOf(hsv[0], .78f, .96f)); c.drawRoundRect(cx - dp(50f), cy + dp(6f), cx + dp(50f), cy + dp(46f), dp(20f), dp(20f), p)
        for (i in 0..hues.size) { val s = spot(i); val picked = if (i == 0) chosen == null else chosen == colour(i)
            p.color = colour(i); c.drawCircle(s[0], s[1], dp(if (picked) 17f else 12f), p)
            if (picked) { p.style = Paint.Style.STROKE; p.strokeWidth = dp(3f); p.color = MuseTheme.ink; c.drawCircle(s[0], s[1], dp(22f), p); p.style = Paint.Style.FILL }
            if (i == 0) {
                p.color = Color.argb(200, 0, 0, 0); c.drawCircle(s[0], s[1], dp(4f), p)
                text.typeface = MuseTheme.mono; text.textSize = dp(10f); text.letterSpacing = .16f; text.color = MuseTheme.inkMuted
                c.drawText("AUTO", s[0], s[1] - dp(26f), text); text.letterSpacing = 0f
            } }
        text.typeface = MuseTheme.sans; text.textSize = dp(13f); text.color = MuseTheme.inkMuted
        c.drawText(if (chosen == null) "Muse's colour" else "Custom", width / 2f, height - dp(24f), text)
    }
    internal fun stepTheme(direction: Int) {
        val currentIdx = if (chosen == null) 0 else (1..hues.size).firstOrNull { colour(it) == chosen } ?: 0
        val next = (currentIdx + direction).mod(hues.size + 1)
        chosen = if (next == 0) null else colour(next)
        MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
        invalidate()
    }
    private fun hitSpot(x: Float, y: Float): Int {
        if (backBox().contains(x, y)) return -1
        for (i in 0..hues.size) { val s = spot(i); if (hypot(x - s[0], y - s[1]) < dp(26f)) return i }
        return -2
    }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downSpot = hitSpot(e.x, e.y); if (downSpot == -1) invalidate() }
            MotionEvent.ACTION_MOVE -> {
                if (downSpot != -2 && hitSpot(e.x, e.y) != downSpot) {
                    val wasBack = downSpot == -1
                    downSpot = -2
                    if (wasBack) invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                val hit = downSpot; downSpot = -2
                if (hit != -2 && hitSpot(e.x, e.y) == hit) {
                    MuseTheme.haptic(this, if (hit == -1) MuseTheme.Haptic.TAP else MuseTheme.Haptic.SELECT)
                    if (hit == -1) onDone(chosen)
                    else { chosen = if (hit == 0) null else colour(hit); invalidate() }
                } else invalidate()
            }
            MotionEvent.ACTION_CANCEL -> if (downSpot != -2) { downSpot = -2; invalidate() }
        }
        return true
    }
}

/**
 * Full-screen cards for display.show_weather, show_score and show_card: weather over a drawn
 * sky, a score with both teams, or a briefing with a label. A tap closes it, and it closes
 * on its own after 20 s.
 */
@SuppressLint("ViewConstructor")
internal class AnswerCard(context: Context, private val kind: String, private val data: org.json.JSONObject, private val accent: Int,
                          private val picture: android.graphics.Bitmap?, private val onDone: () -> Unit) : View(context) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; color = Color.WHITE }
    private val born = android.os.SystemClock.uptimeMillis()
    private fun dp(v: Float) = v * resources.displayMetrics.density
    private fun word(key: String) = data.optString(key).let { if (it == "null") "" else it.trim() }
    init { defaultFocusHighlightEnabled = false; postDelayed({ if (isAttachedToWindow) onDone() }, 20_000) }
    private fun fit(s: String, room: Float) = android.text.TextUtils.ellipsize(s, android.text.TextPaint(text), room, android.text.TextUtils.TruncateAt.END).toString()
    private fun cloud(c: Canvas, x: Float, y: Float, s: Float, alpha: Int) {
        p.shader = null; p.color = Color.argb(alpha, 255, 255, 255)
        c.drawCircle(x, y, s * .5f, p); c.drawCircle(x - s * .55f, y + s * .12f, s * .36f, p); c.drawCircle(x + s * .55f, y + s * .1f, s * .4f, p)
        c.drawCircle(x + s * .2f, y - s * .25f, s * .38f, p); c.drawRoundRect(x - s * .9f, y + s * .1f, x + s * .95f, y + s * .5f, s * .2f, s * .2f, p)
    }
    private fun weather(c: Canvas) {
        val t = (android.os.SystemClock.uptimeMillis() - born) / 1000f
        val sky = word("condition").lowercase(); val night = data.optBoolean("night", false)
        val wet = Regex("rain|drizzle|shower|storm|thunder").containsMatchIn(sky); val snow = sky.contains("snow") || sky.contains("sleet")
        val grey = wet || snow || Regex("cloud|overcast|fog|mist|haze").containsMatchIn(sky)
        val top = when { night -> Color.rgb(8, 14, 44); wet -> Color.rgb(58, 70, 92); snow -> Color.rgb(150, 164, 186); grey -> Color.rgb(88, 132, 190); else -> Color.rgb(34, 122, 232) }
        val low = when { night -> Color.rgb(34, 44, 96); wet -> Color.rgb(112, 124, 144); snow -> Color.rgb(214, 222, 234); grey -> Color.rgb(176, 202, 232); else -> Color.rgb(132, 198, 255) }
        p.alpha = 255; p.shader = android.graphics.LinearGradient(0f, 0f, 0f, height.toFloat(), top, low, android.graphics.Shader.TileMode.CLAMP); c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p); p.shader = null
        if (night) { p.color = Color.argb(200, 255, 255, 255); val r = java.util.Random(7); repeat(40) { c.drawCircle(r.nextFloat() * width, r.nextFloat() * height * .6f, dp(1f) + r.nextFloat() * dp(1.2f), p) }
            p.color = Color.rgb(244, 240, 214); c.drawCircle(width * .76f, height * .17f, dp(30f), p); p.color = top; c.drawCircle(width * .76f + dp(13f), height * .17f - dp(8f), dp(27f), p) }
        else if (!grey) { p.alpha = 255; p.shader = android.graphics.RadialGradient(width * .78f, height * .16f, dp(120f), Color.argb(255, 255, 244, 190), Color.argb(0, 255, 244, 190), android.graphics.Shader.TileMode.CLAMP); c.drawCircle(width * .78f, height * .16f, dp(120f), p); p.shader = null
            p.color = Color.rgb(255, 236, 150); c.drawCircle(width * .78f, height * .16f, dp(34f), p) }
        if (grey || !night) { val drift = (t * dp(5f)) % (width * 1.6f)
            val many = if (grey) 7 else 3
            for (i in 0 until many) { val x = ((i * width * .37f + drift) % (width * 1.6f)) - width * .3f; val y = height * (.10f + (i * 37 % 60) / 100f); cloud(c, x, y, dp(46f + (i * 13 % 30)), if (grey) 150 else 110) } }
        if (wet) { p.color = Color.argb(150, 220, 232, 255); p.strokeWidth = dp(2f); val r = java.util.Random(3)
            repeat(46) { val x = r.nextFloat() * width; val y = ((r.nextFloat() * height + t * dp(520f)) % height); c.drawLine(x, y, x - dp(5f), y + dp(18f), p) } }
        if (snow) { p.color = Color.argb(230, 255, 255, 255); val r = java.util.Random(5)
            repeat(50) { val x = r.nextFloat() * width + (sin(t * 1.3 + it) * dp(8f)).toFloat(); val y = ((r.nextFloat() * height + t * dp(60f)) % height); c.drawCircle(x, y, dp(2f) + r.nextFloat() * dp(2.4f), p) } }
        text.setShadowLayer(dp(8f), 0f, dp(2f), Color.argb(90, 0, 0, 40))
        text.typeface = Typeface.create("sans-serif", Typeface.NORMAL); text.color = Color.WHITE; text.textSize = dp(26f)
        c.drawText(fit(word("condition").ifBlank { "Weather" }, width - dp(60f)), width / 2f, height * .30f, text)
        word("location").takeIf { it.isNotBlank() }?.let { text.textSize = dp(15f); text.alpha = 210; c.drawText(fit(it, width - dp(60f)), width / 2f, height * .30f - dp(34f), text); text.alpha = 255 }
        text.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL); text.textSize = dp(128f)
        val degrees = word("temperature").substringBefore(".").ifBlank { "--" }
        c.drawText("$degrees°", width / 2f + dp(14f), height * .58f, text)
        text.typeface = Typeface.MONOSPACE; text.textSize = dp(17f); text.letterSpacing = .1f
        val rain = word("rain_percent"); val wind = word("wind")
        if (rain.isNotBlank()) { val x = width * .26f; val y = height * .80f
            val drop = android.graphics.Path().apply { moveTo(x, y - dp(40f)); cubicTo(x + dp(14f), y - dp(22f), x + dp(12f), y - dp(8f), x, y - dp(8f)); cubicTo(x - dp(12f), y - dp(8f), x - dp(14f), y - dp(22f), x, y - dp(40f)) }
            p.color = Color.WHITE; c.drawPath(drop, p); c.drawText(rain.substringBefore(".") + "%", x, y + dp(22f), text) }
        if (wind.isNotBlank()) { val x = width * .72f; val y = height * .80f
            p.style = Paint.Style.STROKE; p.strokeWidth = dp(3f); p.strokeCap = Paint.Cap.ROUND; p.color = Color.WHITE
            for (i in 0..2) c.drawLine(x - dp(20f), y - dp(34f) + i * dp(9f), x + dp(if (i == 1) 22f else 12f), y - dp(34f) + i * dp(9f), p); p.style = Paint.Style.FILL
            c.drawText(fit(wind.uppercase(), width * .5f), x, y + dp(22f), text) }
        text.letterSpacing = 0f; text.clearShadowLayer()
    }
    private fun badge(c: Canvas, x: Float, y: Float, name: String, seed: Int) {
        val hue = ((name.hashCode() % 360) + 360 + seed) % 360
        p.shader = null; p.color = Color.HSVToColor(floatArrayOf(hue.toFloat(), .62f, .9f)); c.drawRoundRect(x - dp(34f), y - dp(34f), x + dp(34f), y + dp(34f), dp(18f), dp(18f), p)
        p.color = Color.argb(60, 255, 255, 255); c.drawRoundRect(x - dp(34f), y - dp(34f), x + dp(34f), y, dp(18f), dp(18f), p)
        text.typeface = Typeface.create("sans-serif-black", Typeface.NORMAL); text.textSize = dp(24f); text.color = Color.WHITE
        c.drawText(name.take(3).uppercase(), x, y + dp(9f), text)
    }
    private fun score(c: Canvas) {
        c.drawColor(Color.BLACK)
        text.typeface = Typeface.MONOSPACE; text.color = Color.WHITE; text.textSize = dp(17f); text.letterSpacing = .14f
        c.drawText(fit(word("league").uppercase(), width - dp(60f)), width / 2f, height * .17f, text)
        text.alpha = 190; c.drawText(fit(word("status"), width - dp(60f)), width / 2f, height * .17f + dp(28f), text); text.alpha = 255; text.letterSpacing = 0f
        val xs = floatArrayOf(width * .28f, width * .72f); val names = arrayOf(word("away_team"), word("home_team")); val points = arrayOf(word("away_score"), word("home_score"))
        val lead = (points[0].toIntOrNull() ?: 0).compareTo(points[1].toIntOrNull() ?: 0)
        for (i in 0..1) {
            badge(c, xs[i], height * .42f, names[i].ifBlank { "?" }, i * 140)
            text.typeface = Typeface.MONOSPACE; text.textSize = dp(19f); text.letterSpacing = .12f; text.color = Color.WHITE
            c.drawText(fit(names[i].uppercase(), width * .42f), xs[i], height * .42f + dp(66f), text); text.letterSpacing = 0f
            text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); text.textSize = dp(58f)
            text.alpha = if ((i == 0 && lead < 0) || (i == 1 && lead > 0)) 150 else 255
            c.drawText(points[i].ifBlank { "-" }, xs[i], height * .42f + dp(134f), text); text.alpha = 255
        }
        word("detail").takeIf { it.isNotBlank() }?.let { text.typeface = Typeface.DEFAULT; text.textSize = dp(15f); text.color = Color.rgb(170, 172, 184); c.drawText(fit(it, width - dp(50f)), width / 2f, height * .88f, text) }
    }
    private fun briefing(c: Canvas) {
        c.drawColor(Color.BLACK)
        val hsv = FloatArray(3).also { Color.colorToHSV(accent, it) }
        var y = height * .16f
        word("label").takeIf { it.isNotBlank() }?.let { tag ->
            text.typeface = Typeface.MONOSPACE; text.letterSpacing = .2f; text.textSize = dp(15f)
            val w = text.measureText(tag.uppercase()) + dp(26f)
            p.shader = null; p.color = Color.HSVToColor(floatArrayOf(hsv[0], .7f, .5f)); c.drawRoundRect(width / 2f - w / 2, y - dp(22f), width / 2f + w / 2, y + dp(10f), dp(9f), dp(9f), p)
            text.color = Color.HSVToColor(floatArrayOf(hsv[0], .3f, 1f)); c.drawText(tag.uppercase(), width / 2f, y, text); text.letterSpacing = 0f; y += dp(50f) }
        text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); text.textSize = dp(27f); text.color = Color.WHITE
        c.drawText(fit(word("title"), width - dp(44f)), width / 2f, y, text); y += dp(40f)
        val body = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(214, 216, 226); textSize = dp(20f) }
        val block = android.text.StaticLayout.Builder.obtain(word("body"), 0, word("body").length, body, (width - dp(56f)).toInt())
            .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setMaxLines(6).setEllipsize(android.text.TextUtils.TruncateAt.END).setLineSpacing(dp(4f), 1f).build()
        c.save(); c.translate(dp(28f), y - dp(20f)); block.draw(c); c.restore()
        picture?.let { b -> val r = dp(48f); val cx = width / 2f; val cy = height - r - dp(22f)
            val clip = android.graphics.Path().apply { addCircle(cx, cy, r, android.graphics.Path.Direction.CW) }
            c.save(); c.clipPath(clip); val s = maxOf(2 * r / b.width, 2 * r / b.height)
            p.color = Color.WHITE; c.drawBitmap(b, null, RectF(cx - b.width * s / 2, cy - b.height * s / 2, cx + b.width * s / 2, cy + b.height * s / 2), p); c.restore() }
    }
    override fun onDraw(c: Canvas) {
        when (kind) { "weather" -> { weather(c); postInvalidateOnAnimation() }; "score" -> score(c); else -> briefing(c) }
    }
    private var downX = 0f; private var downY = 0f
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { downX = e.x; downY = e.y }
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            val tap = hypot(e.x - downX, e.y - downY) < dp(24f)
            val swipeDown = e.y - downY > dp(60f) && e.y - downY > kotlin.math.abs(e.x - downX)
            if (tap || swipeDown) { MuseTheme.haptic(this, MuseTheme.Haptic.TAP); onDone() }
        }
        return true
    }
}
/**
 * Local addition: how tight the circle around a pale avatar clip is. Shows a frame of the owner's own clip
 * inside the circle, as the main screen will, and a slider for how much of the clip the circle leaves out.
 * The value is the share of the clip's side left out, in percent (0 to 50).
 */
@SuppressLint("ViewConstructor")
internal class CutPicker(context: Context, private var shape: Int, private var value: Int, private val accent: Int, private val frame: android.graphics.Bitmap?,
                         private val pale: Boolean, private val onChange: (Int, Int) -> Unit, private val onDone: () -> Unit) : View(context) {
    /** The shapes on offer, as corner radius in percent of the side: circle, squircle, rounded, square. */
    private val shapes = intArrayOf(50, 35, 20, 0)
    private val chipY get() = trackY - dp(64f)
    private fun chipX(i: Int) = width / 2f + (i - 1.5f) * dp(58f)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val circle = android.graphics.Path()
    private fun dp(v: Float) = v * resources.displayMetrics.density
    private val trackLeft get() = dp(44f); private val trackRight get() = width - dp(44f); private val trackY get() = height - dp(78f)
    init { defaultFocusHighlightEnabled = false }
    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        text.typeface = Typeface.MONOSPACE; text.letterSpacing = .2f; text.textSize = dp(15f); text.color = Color.WHITE; text.isFakeBoldText = true
        c.drawText(UiText.translate(context, "AVATAR SHAPE"), width / 2f, dp(46f), text); text.letterSpacing = 0f; text.isFakeBoldText = false
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(3f); p.strokeCap = Paint.Cap.ROUND; p.color = Color.WHITE
        c.drawLine(dp(38f), dp(30f), dp(28f), dp(40f), p); c.drawLine(dp(28f), dp(40f), dp(38f), dp(50f), p); p.style = Paint.Style.FILL
        // The owner's own clip inside the circle; a tighter cut shows less of it, larger.
        val top = dp(66f); val bottom = chipY - dp(34f)
        val diameter = min(width * .8f, bottom - top); val cx = width / 2f; val cy = (top + bottom) / 2
        circle.rewind(); circle.addRoundRect(cx - diameter / 2, cy - diameter / 2, cx + diameter / 2, cy + diameter / 2, diameter * shape / 100f, diameter * shape / 100f, android.graphics.Path.Direction.CW)
        c.save(); c.clipPath(circle)
        val side = diameter / (1f - value / 100f)
        if (frame != null) c.drawBitmap(frame, null, RectF(cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2), p)
        else { p.color = Color.rgb(232, 236, 244); c.drawRect(cx - side / 2, cy - side / 2, cx + side / 2, cy + side / 2, p) }
        c.restore()
        // The shapes.
        for (i in shapes.indices) {
            val half = dp(17f); val x = chipX(i); val picked = shapes[i] == shape
            p.style = if (picked) Paint.Style.FILL else Paint.Style.STROKE; p.strokeWidth = dp(2.5f); p.color = if (picked) accent else Color.rgb(130, 132, 144)
            c.drawRoundRect(x - half, chipY - half, x + half, chipY + half, half * 2 * shapes[i] / 100f, half * 2 * shapes[i] / 100f, p)
        }
        // The slider.
        p.color = Color.rgb(54, 56, 66); p.style = Paint.Style.STROKE; p.strokeWidth = dp(6f); c.drawLine(trackLeft, trackY, trackRight, trackY, p)
        val knob = trackLeft + (trackRight - trackLeft) * value / 50f
        p.color = accent; c.drawLine(trackLeft, trackY, knob, trackY, p); p.style = Paint.Style.FILL
        c.drawCircle(knob, trackY, dp(13f), p)
        text.typeface = Typeface.DEFAULT; text.textSize = dp(12f); text.color = Color.rgb(150, 152, 164)
        text.textAlign = Paint.Align.LEFT; c.drawText(UiText.translate(context, "Cut less"), trackLeft - dp(8f), trackY + dp(34f), text)
        text.textAlign = Paint.Align.RIGHT; c.drawText(UiText.translate(context, "Cut more"), trackRight + dp(8f), trackY + dp(34f), text); text.textAlign = Paint.Align.CENTER
        text.color = Color.WHITE; c.drawText("$value%", width / 2f, trackY + dp(34f), text); text.color = Color.rgb(150, 152, 164)
        if (!pale) c.drawText(UiText.translate(context, "Your avatar sits on black, so nothing is cut"), width / 2f, height - dp(12f), text)
    }
    private var dragging = false
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> dragging = abs(e.y - trackY) < dp(30f)
            MotionEvent.ACTION_UP -> if (!dragging) {
                if (e.x < dp(80f) && e.y < dp(80f)) { onDone(); return true }
                if (abs(e.y - chipY) < dp(30f)) for (i in shapes.indices) if (abs(e.x - chipX(i)) < dp(29f) && shapes[i] != shape) {
                    shape = shapes[i]; performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); onChange(shape, value); invalidate()
                }
            }
        }
        if (dragging) {
            parent?.requestDisallowInterceptTouchEvent(true)
            val next = (((e.x - trackLeft) / (trackRight - trackLeft)).coerceIn(0f, 1f) * 50).toInt()
            if (next != value) { value = next; onChange(shape, next); invalidate() }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) dragging = false
        }
        return true
    }
}
