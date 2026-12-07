package dev.cameronpak.muser1

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Local addition: the Charm's games, as seen in owners' reviews: a carousel of four (fidget spinner, tennis,
 * pinball, marble maze), each with a title card, a name in spaced capitals and page dots; a tap starts it.
 * The Charm renders them in 3D; here they are drawn with light, shade and shadow to read the same way.
 */
internal class Toys(context: Context, private val accent: Int) : View(context) {
    var onBack: () -> Unit = {}
    var onCamera: () -> Unit = {}
    var onSound: () -> Unit = {}
    var soundOn: () -> Boolean = { true }
    var onControls: () -> Unit = {}
    private var picture: Bitmap? = null
    fun setPicture(bitmap: Bitmap?) { picture = bitmap; invalidate() }

    private val names = arrayOf("FIDGET SPINNER", "TENNIS", "PINBALL", "MARBLE MAZE")
    private var index = 0
    private var slide = 0f                 // carousel offset while a page change animates, in screen widths
    private var playing = false
    private var opened = 0L                // when the game was started, for the short loading veil
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; color = Color.WHITE }
    private val path = Path()
    private val box = RectF()
    private fun dp(v: Float) = v * resources.displayMetrics.density
    private val now get() = android.os.SystemClock.uptimeMillis()
    private var last = 0L
    private val hsv = FloatArray(3).also { Color.colorToHSV(accent, it) }
    private fun tone(s: Float, v: Float) = Color.HSVToColor(floatArrayOf(hsv[0], s, v))
    init { defaultFocusHighlightEnabled = false }

    // ---------------------------------------------------------------- shared drawing
    private fun ball(c: Canvas, x: Float, y: Float, r: Float, lift: Float = 0f) {
        p.shader = null; p.style = Paint.Style.FILL; p.color = Color.argb(90, 0, 0, 0)
        c.drawOval(x - r + lift * .5f, y + r * .55f + lift, x + r + lift * .5f, y + r * 1.25f + lift, p)
        p.alpha = 255; p.shader = RadialGradient(x - r * .35f, y - r * .4f, r * 1.5f, intArrayOf(Color.WHITE, Color.rgb(196, 202, 214), Color.rgb(74, 80, 96)), floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, p); p.shader = null
        p.color = Color.argb(220, 255, 255, 255); c.drawCircle(x - r * .36f, y - r * .4f, r * .2f, p)
    }
    private fun face(c: Canvas, x: Float, y: Float, r: Float) {
        p.shader = null; p.color = Color.rgb(20, 20, 26); c.drawCircle(x, y, r, p)
        picture?.let { b ->
            path.rewind(); path.addCircle(x, y, r * .93f, Path.Direction.CW)
            c.save(); c.clipPath(path)
            val s = max(2f * r / b.width, 2f * r / b.height)
            box.set(x - b.width * s / 2, y - b.height * s / 2, x + b.width * s / 2, y + b.height * s / 2)
            p.color = Color.WHITE; c.drawBitmap(b, null, box, p); c.restore()
        }
        p.style = Paint.Style.STROKE; p.strokeWidth = r * .12f
        p.alpha = 255; p.shader = LinearGradient(x - r, y - r, x + r, y + r, Color.WHITE, Color.rgb(120, 128, 146), Shader.TileMode.CLAMP)
        c.drawCircle(x, y, r, p); p.shader = null; p.style = Paint.Style.FILL
    }
    private fun label(c: Canvas, words: String, y: Float, size: Float = 15f, color: Int = Color.WHITE) {
        text.typeface = Typeface.MONOSPACE; text.letterSpacing = .16f; text.textSize = dp(size); text.color = color; text.isFakeBoldText = true
        c.drawText(words, width / 2f, y, text); text.letterSpacing = 0f; text.isFakeBoldText = false
    }

    // ---------------------------------------------------------------- spinner
    private var angle = 0f; private var speed = 0f; private var grab = false
    private var touchAngle = 0f; private var touchTime = 0L; private var tick = 0f
    private fun spinner(c: Canvas, cx: Float, cy: Float, r: Float, turn: Float, blur: Float) {
        fun body(at: Float, alpha: Int) {
            c.save(); c.rotate(at, cx, cy)
            path.rewind()
            for (i in 0..2) { val a = i * 2 * PI / 3 - PI / 2; path.addCircle(cx + (cos(a) * r * .62f).toFloat(), cy + (sin(a) * r * .62f).toFloat(), r * .4f, Path.Direction.CW) }
            path.addCircle(cx, cy, r * .46f, Path.Direction.CW)
            for (i in 0..2) { val a = i * 2 * PI / 3 - PI / 2 + PI / 3      // fill the waist between lobes
                path.addCircle(cx + (cos(a) * r * .3f).toFloat(), cy + (sin(a) * r * .3f).toFloat(), r * .26f, Path.Direction.CW) }
            p.alpha = 255; p.shader = LinearGradient(cx - r, cy - r, cx + r, cy + r, intArrayOf(Color.argb(alpha, 250, 250, 255), Color.argb(alpha, 178, 184, 198), Color.argb(alpha, 236, 238, 246), Color.argb(alpha, 120, 126, 142)), null, Shader.TileMode.CLAMP)
            c.drawPath(path, p); p.shader = null
            if (alpha == 255) for (i in 0..2) { val a = i * 2 * PI / 3 - PI / 2
                val x = cx + (cos(a) * r * .62f).toFloat(); val y = cy + (sin(a) * r * .62f).toFloat()
                p.alpha = 255; p.shader = RadialGradient(x - r * .08f, y - r * .08f, r * .34f, intArrayOf(Color.rgb(252, 252, 255), Color.rgb(150, 156, 172), Color.rgb(226, 230, 240)), floatArrayOf(0f, .7f, 1f), Shader.TileMode.CLAMP)
                c.drawCircle(x, y, r * .27f, p); p.shader = null
                p.style = Paint.Style.STROKE; p.strokeWidth = r * .025f; p.color = Color.argb(120, 60, 66, 84); c.drawCircle(x, y, r * .27f, p); c.drawCircle(x, y, r * .15f, p); p.style = Paint.Style.FILL }
            c.restore()
        }
        p.style = Paint.Style.FILL; p.shader = null; p.color = Color.argb(70, 0, 0, 0); c.drawOval(cx - r * .9f, cy + r * .75f, cx + r * .9f, cy + r * 1.1f, p)
        val ghosts = (blur * 7).toInt().coerceIn(0, 7)
        for (g in ghosts downTo 1) body(turn - g * blur * 9f, 46)
        body(turn, 255)
        p.alpha = 255; p.shader = RadialGradient(cx - r * .08f, cy - r * .1f, r * .34f, intArrayOf(Color.WHITE, Color.rgb(170, 176, 192), Color.rgb(232, 236, 244)), floatArrayOf(0f, .75f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r * .26f, p); p.shader = null
        p.color = tone(.7f, 1f); path.rewind(); path.moveTo(cx - r * .07f, cy - r * .05f); path.lineTo(cx + r * .07f, cy - r * .05f); path.lineTo(cx, cy + r * .08f); path.close(); c.drawPath(path, p)
    }
    private fun stepSpinner(dt: Float) {
        if (!grab) { angle += speed * dt; speed *= (1f - .32f * dt); if (abs(speed) < 4f) speed = 0f }
        if (abs(angle - tick) > 120f) { tick = angle; if (abs(speed) > 200f) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    }

    // ---------------------------------------------------------------- tennis
    private var bx = 0f; private var bz = .5f; private var by = .3f      // ball: across (-1..1), depth (0 near .. 1 far), height
    private var vx = 0f; private var vz = 0f; private var vy = 0f
    private var me = 0f; private var foe = 0f                            // racket positions across the court
    private var mine = 0; private var theirs = 0; private var gamesMine = 0; private var gamesTheirs = 0
    private var serveAt = 0L; private var quip = ""; private var quipUntil = 0L
    private val points = arrayOf("0", "15", "30", "40")
    private fun scale(z: Float) = 1f / (1f + 1.9f * z)
    private fun courtX(x: Float, z: Float) = width / 2f + x * width * .46f * scale(z)
    private fun courtY(z: Float): Float { val far = scale(1f); return height * .30f + (height * .88f - height * .30f) * (scale(z) - far) / (1f - far) }
    private fun serve(toMe: Boolean) { bx = 0f; bz = if (toMe) .9f else .1f; by = .35f; vx = (Math.random().toFloat() - .5f) * .5f; vz = if (toMe) -.62f else .62f; vy = .5f; serveAt = now + 700 }
    private fun point(forMe: Boolean) {
        performHapticFeedback(if (forMe) HapticFeedbackConstants.KEYBOARD_TAP else HapticFeedbackConstants.LONG_PRESS)
        if (forMe) mine++ else theirs++
        quip = if (forMe) listOf("Nice shot!", "Too good!", "You got me").random() else listOf("I got that one", "Mine!", "Try again").random(); quipUntil = now + 1500
        if ((mine >= 4 || theirs >= 4) && abs(mine - theirs) >= 2 || mine > 5 || theirs > 5) { if (mine > theirs) gamesMine++ else gamesTheirs++; mine = 0; theirs = 0 }
        serve(!forMe)
    }
    private fun stepTennis(dt: Float) {
        if (now < serveAt) return
        val rally = 1f + min(.9f, (gamesMine + gamesTheirs) * .12f)
        bx += vx * dt; bz += vz * dt * rally; by += vy * dt; vy -= 1.5f * dt
        if (by < 0f) { by = 0f; vy = -vy * .72f }
        if (abs(bx) > 1.05f) { vx = -vx; bx = bx.coerceIn(-1.05f, 1.05f) }
        foe += ((bx * .85f) - foe).coerceIn(-1.5f * dt, 1.5f * dt)
        if (vz < 0f && bz <= .06f) {
            if (abs(bx - me) < .34f) { vz = .66f; vx = (bx - me) * 1.6f + (Math.random().toFloat() - .5f) * .3f; vy = .62f; bz = .06f; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
            else if (bz < -.08f) point(false)
        }
        if (vz > 0f && bz >= .94f) {
            val reach = .30f - min(.12f, (mine + theirs) * .012f)
            if (abs(bx - foe) < reach) { vz = -.66f; vx = (Math.random().toFloat() - .5f) * 1.1f; vy = .62f; bz = .94f }
            else if (bz > 1.08f) point(true)
        }
    }
    private fun racket(c: Canvas, x: Float, z: Float, mineOne: Boolean) { val s = scale(z); racketAt(c, courtX(x, z), courtY(z) - height * .05f * s, s, mineOne) }
    private fun racketAt(c: Canvas, sx: Float, sy: Float, s: Float, mineOne: Boolean) {
        val w = width * .11f * s; val h = width * .14f * s
        p.shader = null; p.alpha = 255; p.style = Paint.Style.STROKE; p.strokeWidth = w * .2f; p.color = if (mineOne) tone(.75f, 1f) else Color.rgb(226, 230, 240)
        c.drawLine(sx, sy + h, sx, sy + h * 1.9f, p); c.drawOval(sx - w, sy - h, sx + w, sy + h, p)
        p.strokeWidth = w * .04f; p.color = Color.argb(150, 255, 255, 255)
        for (i in -2..2) { c.drawLine(sx + i * w * .32f, sy - h * .86f, sx + i * w * .32f, sy + h * .86f, p); c.drawLine(sx - w * .86f, sy + i * h * .32f, sx + w * .86f, sy + i * h * .32f, p) }
        p.style = Paint.Style.FILL
    }
    private fun drawTennis(c: Canvas) {
        // The hall: a pale wall with columns, then the court running away from the player.
        p.alpha = 255; p.shader = LinearGradient(0f, 0f, 0f, height * .34f, Color.rgb(196, 204, 220), Color.rgb(238, 242, 250), Shader.TileMode.CLAMP); c.drawRect(0f, 0f, width.toFloat(), height * .34f, p); p.shader = null
        p.color = Color.rgb(170, 178, 198); for (i in 0..6) c.drawRect(width * (i / 6f) - dp(5f), height * .06f, width * (i / 6f) + dp(5f), height * .31f, p)
        p.color = Color.rgb(150, 158, 180); c.drawRect(0f, height * .285f, width.toFloat(), height * .31f, p)
        p.alpha = 255; p.shader = LinearGradient(0f, height * .30f, 0f, height.toFloat(), Color.rgb(214, 220, 234), Color.rgb(246, 248, 252), Shader.TileMode.CLAMP); c.drawRect(0f, height * .30f, width.toFloat(), height.toFloat(), p); p.shader = null
        path.rewind(); path.moveTo(courtX(-1f, 0f), courtY(0f)); path.lineTo(courtX(1f, 0f), courtY(0f)); path.lineTo(courtX(1f, 1f), courtY(1f)); path.lineTo(courtX(-1f, 1f), courtY(1f)); path.close()
        p.color = tone(.16f, .97f); c.drawPath(path, p)
        p.style = Paint.Style.STROKE; p.color = Color.WHITE; p.strokeWidth = dp(3f); c.drawPath(path, p)
        c.drawLine(courtX(0f, .25f), courtY(.25f), courtX(0f, .75f), courtY(.75f), p)
        for (z in floatArrayOf(.25f, .75f)) c.drawLine(courtX(-1f, z), courtY(z), courtX(1f, z), courtY(z), p)
        p.style = Paint.Style.FILL
        racket(c, foe, .97f, false)
        // The net at half depth.
        val ny = courtY(.5f); val nh = height * .07f * scale(.5f) * 1.6f
        p.color = Color.argb(150, 40, 46, 60); c.drawRect(courtX(-1.05f, .5f), ny - nh, courtX(1.05f, .5f), ny, p)
        p.color = Color.WHITE; c.drawRect(courtX(-1.05f, .5f), ny - nh - dp(3f), courtX(1.05f, .5f), ny - nh, p)
        val s = scale(bz); val sx = courtX(bx, bz); val ground = courtY(bz); val r = width * .028f * s + dp(3f)
        p.color = Color.argb(70, 0, 0, 0); c.drawOval(sx - r, ground - r * .3f, sx + r, ground + r * .3f, p)
        val y = ground - by * height * .42f * s - r
        p.alpha = 255; p.shader = RadialGradient(sx - r * .3f, y - r * .3f, r * 1.3f, Color.rgb(236, 255, 120), Color.rgb(120, 170, 20), Shader.TileMode.CLAMP); c.drawCircle(sx, y, r, p); p.shader = null
        racket(c, me, .03f, true)
        text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); text.textSize = dp(22f); text.color = Color.rgb(60, 66, 86)
        c.drawText(points[min(mine, 3)] + " - " + points[min(theirs, 3)], width / 2f, dp(52f), text)
        text.textSize = dp(12f); c.drawText("GAMES $gamesMine - $gamesTheirs", width / 2f, dp(72f), text)
        if (now < quipUntil) { text.textSize = dp(18f); text.color = Color.rgb(80, 88, 112); c.drawText(quip, width / 2f, height * .56f, text) }
    }

    // ---------------------------------------------------------------- pinball (table units: 0..1 across, 0..1.42 down)
    private var px = .93f; private var py = 1.2f; private var pvx = 0f; private var pvy = 0f
    private var inLane = true; private var score = 0; private var balls = 3; private var over = false
    private var leftUp = false; private var rightUp = false; private var leftA = 0f; private var rightA = 0f   // 0 rest .. 1 raised
    private val tableH = 1.42f; private val pr = .028f
    private val bumpers = arrayOf(floatArrayOf(.27f, .34f, .105f), floatArrayOf(.68f, .30f, .045f), floatArrayOf(.52f, .52f, .045f), floatArrayOf(.20f, .68f, .04f), floatArrayOf(.74f, .70f, .04f))
    private val flash = FloatArray(5)
    private fun flipper(left: Boolean): FloatArray {
        val a = if (left) leftA else rightA
        val px0 = if (left) .25f else .71f; val py0 = 1.20f
        val ang = if (left) (.50f - a * 1.0f) else (PI.toFloat() - .50f + a * 1.0f)
        return floatArrayOf(px0, py0, px0 + cos(ang) * .2f, py0 + sin(ang) * .2f)
    }
    private fun hitSegment(x1: Float, y1: Float, x2: Float, y2: Float, kick: Float) {
        val dx = x2 - x1; val dy = y2 - y1; val len2 = dx * dx + dy * dy
        val t = (((px - x1) * dx + (py - y1) * dy) / len2).coerceIn(0f, 1f)
        val cx = x1 + dx * t; val cy = y1 + dy * t; val d = hypot(px - cx, py - cy)
        val reach = pr + .012f
        if (d >= reach || d == 0f) return
        val nx = (px - cx) / d; val ny = (py - cy) / d
        px = cx + nx * reach; py = cy + ny * reach
        val dot = pvx * nx + pvy * ny
        if (dot < 0f) { pvx -= 1.6f * dot * nx; pvy -= 1.6f * dot * ny }
        if (kick > 0f) { pvx += nx * kick * (.4f + t); pvy += ny * kick * (.4f + t) - kick * .5f }
    }
    private fun launch() { if (inLane && !over) { pvy = -(2.5f + Math.random().toFloat() * .5f); pvx = 0f; performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) } }
    private fun newBall() { px = .93f; py = 1.2f; pvx = 0f; pvy = 0f; inLane = true }
    private fun stepPinball(frame: Float) {
        val wasL = leftA; val wasR = rightA
        leftA = (leftA + (if (leftUp) 1 else -1) * frame * 12f).coerceIn(0f, 1f); rightA = (rightA + (if (rightUp) 1 else -1) * frame * 12f).coerceIn(0f, 1f)
        for (i in flash.indices) flash[i] = max(0f, flash[i] - frame * 4f)
        if (over) return
        val steps = 6; val dt = frame / steps
        repeat(steps) {
            pvy += 1.5f * dt; px += pvx * dt; py += pvy * dt
            if (inLane) {
                px = .93f; if (py > 1.2f) { py = 1.2f; pvy = 0f }
                if (py < .14f) { inLane = false; pvx = -1.0f; pvy = .15f }       // out of the lane over the top arch
                return@repeat
            }
            if (px < pr + .03f) { px = pr + .03f; pvx = abs(pvx) * .8f }
            if (px > .87f - pr && py > .22f) { px = .87f - pr; pvx = -abs(pvx) * .8f }   // the lane's inner wall
            if (px > .97f - pr) { px = .97f - pr; pvx = -abs(pvx) * .8f }
            if (py < pr + .03f) { py = pr + .03f; pvy = abs(pvy) * .8f }
            for ((i, b) in bumpers.withIndex()) {
                val d = hypot(px - b[0], py - b[1]); val reach = pr + b[2]
                if (d < reach && d > 0f) { val nx = (px - b[0]) / d; val ny = (py - b[1]) / d
                    px = b[0] + nx * reach; py = b[1] + ny * reach
                    val sp = max(1.1f, hypot(pvx, pvy) * 1.02f); pvx = nx * sp; pvy = ny * sp
                    score += if (i == 0) 25 else 10; flash[i] = 1f; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
            }
            hitSegment(.03f, .96f, .25f, 1.20f, 0f); hitSegment(.87f, 1.02f, .71f, 1.20f, 0f)      // the guides down to the flippers
            val l = flipper(true); hitSegment(l[0], l[1], l[2], l[3], if (leftA > wasL) 2.2f else 0f)
            val r = flipper(false); hitSegment(r[0], r[1], r[2], r[3], if (rightA > wasR) 2.2f else 0f)
            val sp = hypot(pvx, pvy); if (sp > 3.4f) { pvx *= 3.4f / sp; pvy *= 3.4f / sp }
            if (py > tableH + .05f) { balls--; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); if (balls <= 0) over = true else newBall() }
        }
    }
    private fun drawPinball(c: Canvas, left: Float, top: Float, w: Float, small: Boolean = false) {
        val u = w
        fun X(x: Float): Float = left + x * u
        fun Y(y: Float): Float = top + y * u
        // Brushed-metal frame, then the pale playfield.
        box.set(left - u * .04f, top - u * .04f, left + u * 1.04f, top + tableH * u + u * .04f)
        p.alpha = 255; p.shader = LinearGradient(box.left, box.top, box.right, box.bottom, intArrayOf(Color.rgb(252, 252, 255), Color.rgb(176, 182, 198), Color.rgb(240, 242, 248), Color.rgb(150, 156, 174)), null, Shader.TileMode.CLAMP)
        c.drawRoundRect(box, u * .16f, u * .16f, p)
        box.set(left, top, left + u, top + tableH * u)
        p.alpha = 255; p.shader = LinearGradient(0f, box.top, 0f, box.bottom, tone(.10f, 1f), tone(.38f, .98f), Shader.TileMode.CLAMP); c.drawRoundRect(box, u * .13f, u * .13f, p); p.shader = null
        p.color = Color.argb(60, 255, 255, 255); c.drawCircle(X(.45f), Y(.75f), u * .34f, p)
        // Launch lane with its spring.
        p.color = Color.argb(70, 60, 70, 100); c.drawRoundRect(X(.885f), Y(.2f), X(.975f), Y(tableH - .04f), u * .03f, u * .03f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = u * .012f; p.color = Color.rgb(120, 126, 146)
        path.rewind(); path.moveTo(X(.905f), Y(1.25f)); for (i in 1..6) path.lineTo(X(if (i % 2 == 0) .905f else .955f), Y(1.25f + i * .022f)); c.drawPath(path, p)
        // Guides and flippers.
        p.strokeCap = Paint.Cap.ROUND; p.strokeWidth = u * .028f; p.color = Color.rgb(226, 230, 240)
        c.drawLine(X(.03f), Y(.96f), X(.25f), Y(1.20f), p); c.drawLine(X(.87f), Y(1.02f), X(.71f), Y(1.20f), p)
        for (side in 0..1) { val f = flipper(side == 0); p.strokeWidth = u * .05f; p.color = Color.rgb(70, 76, 96); c.drawLine(X(f[0]), Y(f[1]) + u * .012f, X(f[2]), Y(f[3]) + u * .012f, p)
            p.color = Color.WHITE; c.drawLine(X(f[0]), Y(f[1]), X(f[2]), Y(f[3]), p) }
        p.style = Paint.Style.FILL; p.strokeCap = Paint.Cap.BUTT
        // Bumpers: the Muse's face in the big one, small blue domes elsewhere.
        for ((i, b) in bumpers.withIndex()) {
            p.color = Color.argb(80, 0, 0, 0); c.drawCircle(X(b[0]) + u * .012f, Y(b[1]) + u * .018f, b[2] * u, p)
            if (i == 0) face(c, X(b[0]), Y(b[1]), b[2] * u * (1f + flash[i] * .06f))
            else { p.alpha = 255; p.shader = RadialGradient(X(b[0]) - b[2] * u * .3f, Y(b[1]) - b[2] * u * .3f, b[2] * u * 1.3f, if (flash[i] > 0f) Color.WHITE else tone(.35f, 1f), tone(.9f, .8f), Shader.TileMode.CLAMP)
                c.drawCircle(X(b[0]), Y(b[1]), b[2] * u * (1f + flash[i] * .15f), p); p.shader = null }
        }
        // The mechanical score counter with an arrow each side.
        val digits = "%04d".format(score.coerceAtMost(9999)); val cw = u * .07f; val cy = Y(.92f); val start = X(.5f) - cw * 2
        p.color = Color.rgb(226, 230, 240); c.drawRoundRect(start - u * .012f, cy - cw * .78f, start + cw * 4 + u * .012f, cy + cw * .78f, u * .012f, u * .012f, p)
        for (i in 0..3) { p.color = Color.rgb(250, 248, 240); c.drawRect(start + i * cw + u * .004f, cy - cw * .64f, start + (i + 1) * cw - u * .004f, cy + cw * .64f, p) }
        text.typeface = Typeface.MONOSPACE; text.isFakeBoldText = true; text.textSize = cw * .95f; text.color = Color.rgb(40, 40, 50)
        for (i in 0..3) c.drawText(digits[i].toString(), start + (i + .5f) * cw, cy + cw * .34f, text)
        text.isFakeBoldText = false
        p.color = Color.argb(200, 255, 255, 255)
        path.rewind(); path.moveTo(start - u * .09f, cy); path.lineTo(start - u * .035f, cy - cw * .6f); path.lineTo(start - u * .035f, cy + cw * .6f); path.close(); c.drawPath(path, p)
        path.rewind(); path.moveTo(start + cw * 4 + u * .09f, cy); path.lineTo(start + cw * 4 + u * .035f, cy - cw * .6f); path.lineTo(start + cw * 4 + u * .035f, cy + cw * .6f); path.close(); c.drawPath(path, p)
        if (!small) {
            if (!over) ball(c, X(px), Y(py), pr * u)
            for (i in 0 until balls - (if (over) 0 else 1)) ball(c, X(.08f + i * .07f), Y(tableH - .06f), pr * u * .8f)
            if (inLane && !over) label(c, "TAP TO LAUNCH", Y(1.08f), 12f, Color.rgb(70, 78, 104))
            if (over) { label(c, "GAME OVER", Y(.62f), 20f, Color.rgb(50, 56, 80)); label(c, "TAP TO PLAY AGAIN", Y(.70f), 12f, Color.rgb(70, 78, 104)) }
        }
    }

    // ---------------------------------------------------------------- marble maze
    private val cells = 6
    private var wallsRight = Array(cells) { BooleanArray(cells) { true } }
    private var wallsDown = Array(cells) { BooleanArray(cells) { true } }
    private var holes = listOf<Int>()
    private var mx = .5f; private var my = .5f; private var mvx = 0f; private var mvy = 0f
    private var tiltX = 0f; private var tiltY = 0f; private var wins = 0
    private val sensors = context.getSystemService(android.hardware.SensorManager::class.java)
    private val tilt = object : android.hardware.SensorEventListener {
        override fun onSensorChanged(event: android.hardware.SensorEvent) {
            val turned = if ((parent as? View)?.rotation == 180f) -1f else 1f // the screen is turned over with the device
            tiltX = -event.values[0] * turned; tiltY = event.values[1] * turned
        }
        override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) = Unit
    }
    private var listening = false
    private fun listen(on: Boolean) {
        if (on == listening) return
        listening = on
        if (on) sensors.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(tilt, it, android.hardware.SensorManager.SENSOR_DELAY_GAME) }
        else sensors.unregisterListener(tilt)
    }
    override fun onDetachedFromWindow() { listen(false); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changed: View, visibility: Int) { super.onVisibilityChanged(changed, visibility); listen(playing && index == 3 && isShown); last = 0L }
    private fun open(r: Int, c: Int): Int {
        var n = 0
        if (r > 0 && !wallsDown[r - 1][c]) n += 1
        if (r < cells - 1 && !wallsDown[r][c]) n += 1
        if (c > 0 && !wallsRight[r][c - 1]) n += 1
        if (c < cells - 1 && !wallsRight[r][c]) n += 1
        return n
    }
    private fun newMaze() {
        wallsRight = Array(cells) { BooleanArray(cells) { true } }; wallsDown = Array(cells) { BooleanArray(cells) { true } }
        val seen = Array(cells) { BooleanArray(cells) }
        val stack = ArrayDeque<Int>(); stack.addLast(0); seen[0][0] = true
        while (stack.isNotEmpty()) {            // depth-first carve: every cell reachable, one route between any two
            val at = stack.last(); val r = at / cells; val c = at % cells
            val next = listOf(r - 1 to c, r + 1 to c, r to c - 1, r to c + 1).filter { (nr, nc) -> nr in 0 until cells && nc in 0 until cells && !seen[nr][nc] }
            if (next.isEmpty()) { stack.removeLast(); continue }
            val (nr, nc) = next[(Math.random() * next.size).toInt()]
            when { nr == r - 1 -> wallsDown[nr][nc] = false; nr == r + 1 -> wallsDown[r][c] = false
                nc == c - 1 -> wallsRight[nr][nc] = false; else -> wallsRight[r][c] = false }
            seen[nr][nc] = true; stack.addLast(nr * cells + nc)
        }
        // Pits sit only in dead ends, so the way through is never blocked.
        holes = (1 until cells * cells - 1).filter { open(it / cells, it % cells) == 1 }.shuffled().take(min(3, 1 + wins / 2))
        mx = .5f; my = .5f; mvx = 0f; mvy = 0f
    }
    private fun stepMaze(dt: Float) {
        mvx = (mvx + tiltX * 2.6f * dt) * (1f - 1.6f * dt); mvy = (mvy + tiltY * 2.6f * dt) * (1f - 1.6f * dt)
        val radius = .26f
        repeat(2) { axis ->                      // move one axis at a time so the ball slides along walls
            val row = my.toInt().coerceIn(0, cells - 1); val col = mx.toInt().coerceIn(0, cells - 1)
            if (axis == 0) {
                var nx = mx + mvx * dt
                if ((col == cells - 1 || wallsRight[row][col]) && nx > col + 1 - radius) { nx = col + 1 - radius; mvx = -mvx * .25f }
                if ((col == 0 || wallsRight[row][col - 1]) && nx < col + radius) { nx = col + radius; mvx = -mvx * .25f }
                mx = nx
            } else {
                var ny = my + mvy * dt
                if ((row == cells - 1 || wallsDown[row][col]) && ny > row + 1 - radius) { ny = row + 1 - radius; mvy = -mvy * .25f }
                if ((row == 0 || wallsDown[row - 1][col]) && ny < row + radius) { ny = row + radius; mvy = -mvy * .25f }
                my = ny
            }
        }
        for (hole in holes) if (hypot(mx - (hole % cells + .5f), my - (hole / cells + .5f)) < .2f) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); mx = .5f; my = .5f; mvx = 0f; mvy = 0f }
        if (mx.toInt() == cells - 1 && my.toInt() == cells - 1) { wins++; performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); newMaze() }
    }
    private fun drawMaze(c: Canvas, cx: Float, cy: Float, size: Float, small: Boolean = false) {
        val left = cx - size / 2; val top = cy - size / 2; val cell = size / cells
        // A glowing rim, a metal tray, then the pale floor.
        p.style = Paint.Style.FILL
        for (i in 3 downTo 1) { p.color = Color.argb(34, Color.red(accent), Color.green(accent), Color.blue(accent)); c.drawRoundRect(left - cell * .34f - i * dp(4f), top - cell * .34f - i * dp(4f), left + size + cell * .34f + i * dp(4f), top + size + cell * .34f + i * dp(4f), cell * .7f, cell * .7f, p) }
        box.set(left - cell * .34f, top - cell * .34f, left + size + cell * .34f, top + size + cell * .34f)
        p.alpha = 255; p.shader = LinearGradient(box.left, box.top, box.right, box.bottom, intArrayOf(Color.rgb(70, 76, 94), Color.rgb(28, 30, 40), Color.rgb(84, 90, 110)), null, Shader.TileMode.CLAMP); c.drawRoundRect(box, cell * .6f, cell * .6f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(2.5f); p.shader = null; p.color = tone(.45f, 1f); c.drawRoundRect(box, cell * .6f, cell * .6f, p); p.style = Paint.Style.FILL
        box.set(left, top, left + size, top + size)
        p.alpha = 255; p.shader = LinearGradient(left, top, left + size, top + size, Color.rgb(226, 230, 240), Color.rgb(176, 182, 200), Shader.TileMode.CLAMP); c.drawRoundRect(box, cell * .32f, cell * .32f, p); p.shader = null
        // The goal glows; pits are dark wells with a lit lower lip.
        val gx = left + (cells - .5f) * cell; val gy = top + (cells - .5f) * cell; val pulse = .5f + .5f * sin(now / 300.0).toFloat()
        p.alpha = 255; p.shader = RadialGradient(gx, gy, cell * .5f, tone(.6f, 1f), Color.argb(0, 255, 255, 255), Shader.TileMode.CLAMP); p.alpha = (140 + 100 * pulse).toInt(); c.drawCircle(gx, gy, cell * .5f, p); p.shader = null; p.alpha = 255
        p.color = tone(.75f, 1f); c.drawCircle(gx, gy, cell * .2f, p); p.color = Color.argb(200, 255, 255, 255); c.drawCircle(gx - cell * .06f, gy - cell * .06f, cell * .07f, p)
        for (hole in holes) { val hx = left + (hole % cells + .5f) * cell; val hy = top + (hole / cells + .5f) * cell
            p.color = Color.argb(150, 255, 255, 255); c.drawCircle(hx, hy + cell * .03f, cell * .27f, p)
            p.alpha = 255; p.shader = RadialGradient(hx, hy - cell * .06f, cell * .3f, Color.rgb(4, 4, 8), Color.rgb(50, 54, 70), Shader.TileMode.CLAMP); c.drawCircle(hx, hy, cell * .25f, p); p.shader = null }
        // Walls stand up from the floor: a shadow cast down-right, a dark side, a light top.
        val t = cell * .13f
        fun wall(x1: Float, y1: Float, x2: Float, y2: Float, pass: Int) {
            val o = when (pass) { 0 -> t * .9f; 1 -> t * .35f; else -> 0f }
            p.color = when (pass) { 0 -> Color.argb(60, 0, 0, 0); 1 -> Color.rgb(36, 40, 56); else -> Color.rgb(66, 72, 96) }
            c.drawRoundRect(min(x1, x2) - t / 2 + o, min(y1, y2) - t / 2 + o, max(x1, x2) + t / 2 + o, max(y1, y2) + t / 2 + o, t / 2, t / 2, p)
        }
        for (pass in 0..2) for (r in 0 until cells) for (col in 0 until cells) {
            if (wallsRight[r][col] && col < cells - 1) wall(left + (col + 1) * cell, top + r * cell, left + (col + 1) * cell, top + (r + 1) * cell, pass)
            if (wallsDown[r][col] && r < cells - 1) wall(left + col * cell, top + (r + 1) * cell, left + (col + 1) * cell, top + (r + 1) * cell, pass)
        }
        if (!small) ball(c, left + mx * cell, top + my * cell, cell * .2f)
    }

    // ---------------------------------------------------------------- frame, carousel, touch
    private fun closeChip() = RectF(dp(10f), dp(10f), dp(58f), dp(58f))
    private fun title(c: Canvas, which: Int, offset: Float) {
        val cx = width / 2f + offset; val cy = height * .40f
        when (which) {
            0 -> spinner(c, cx, cy, width * .30f, now / 40f % 360f, 0f)
            1 -> { face(c, cx - width * .08f, cy - height * .03f, width * .19f)
                c.save(); c.rotate(24f, cx + width * .2f, cy); racketAt(c, cx + width * .2f, cy - height * .02f, .95f, true); c.restore()
                p.alpha = 255; p.shader = RadialGradient(cx - width * .25f, cy + height * .12f, dp(22f), Color.rgb(236, 255, 120), Color.rgb(120, 170, 20), Shader.TileMode.CLAMP); c.drawCircle(cx - width * .24f, cy + height * .13f, dp(14f), p); p.shader = null }
            2 -> { c.save(); c.rotate(-8f, cx, cy); val w = width * .36f; drawPinball(c, cx - w / 2, cy - w * tableH / 2, w, small = true); c.restore() }
            else -> { drawMaze(c, cx, cy, width * .5f, small = true); ball(c, cx - width * .2f, cy - width * .2f, width * .034f) }
        }
        label(c, names[which], height * .80f + 0f * offset)
    }
    override fun onDraw(c: Canvas) {
        val t = now; val dt = if (last == 0L) 0f else (t - last).coerceAtMost(40) / 1000f; last = t
        c.drawColor(Color.BLACK)
        if (!playing) {
            if (index == 0 || slide != 0f) stepSpinner(0f)
            if (slide != 0f) { val step = dt * 5.5f; slide = if (abs(slide) <= step) 0f else slide - step * Math.signum(slide) }
            // During a slide the page that is leaving is still drawn beside the one arriving.
            if (slide != 0f) { val from = (index - Math.signum(slide).toInt()).mod(4); c.save(); title(c, from, (slide - Math.signum(slide)) * width); c.restore() }
            title(c, index, slide * width)
            for (i in 0..3) { val x = width / 2f + (i - 1.5f) * dp(16f); p.shader = null; p.color = if (i == index) Color.WHITE else Color.argb(90, 255, 255, 255)
                if (i == index) c.drawRoundRect(x - dp(9f), height * .86f - dp(2.5f), x + dp(9f), height * .86f + dp(2.5f), dp(2.5f), dp(2.5f), p) else c.drawCircle(x, height * .86f, dp(2.5f), p) }
            p.style = Paint.Style.STROKE; p.strokeWidth = dp(3f); p.strokeCap = Paint.Cap.ROUND; p.color = Color.argb(200, 255, 255, 255)
            c.drawLine(dp(38f), dp(26f), dp(28f), dp(36f), p); c.drawLine(dp(28f), dp(36f), dp(38f), dp(46f), p); p.style = Paint.Style.FILL; p.strokeCap = Paint.Cap.BUTT
            postInvalidateOnAnimation(); return
        }
        when (index) {
            0 -> { stepSpinner(dt); spinner(c, width / 2f, height / 2f, width * .40f, angle, min(1f, abs(speed) / 1400f))
                label(c, if (abs(speed) > 30f) "${(abs(speed) / 6f).toInt()} RPM" else "FLICK TO SPIN", height * .92f, 13f, Color.argb(170, 255, 255, 255)) }
            1 -> { stepTennis(dt); drawTennis(c) }
            2 -> { stepPinball(dt); val w = min(width * .86f, (height - dp(40f)) / tableH); drawPinball(c, (width - w) / 2f, (height - w * tableH) / 2f, w) }
            else -> { stepMaze(dt); drawMaze(c, width / 2f, height / 2f, min(width, height) * .80f)
                label(c, "TILT TO ROLL  ·  SOLVED $wins", height - dp(18f), 11f, Color.argb(150, 255, 255, 255)) }
        }
        // Close chip, top left.
        val chip = closeChip(); p.shader = null; p.color = Color.argb(150, 20, 20, 26); c.drawCircle(chip.centerX(), chip.centerY(), dp(19f), p)
        p.style = Paint.Style.STROKE; p.strokeWidth = dp(2.6f); p.strokeCap = Paint.Cap.ROUND; p.color = Color.WHITE
        c.drawLine(chip.centerX() - dp(6f), chip.centerY() - dp(6f), chip.centerX() + dp(6f), chip.centerY() + dp(6f), p); c.drawLine(chip.centerX() - dp(6f), chip.centerY() + dp(6f), chip.centerX() + dp(6f), chip.centerY() - dp(6f), p)
        p.style = Paint.Style.FILL; p.strokeCap = Paint.Cap.BUTT
        // A short veil while the game "loads", with the name and a bar, as on the Charm.
        val since = t - opened
        if (since < 650) { p.color = Color.argb((255 * (1f - (since / 650f) * (since / 650f))).toInt().coerceIn(0, 255), 0, 0, 0); c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
            if (since < 480) { label(c, names[index], height * .80f); p.color = Color.argb(70, 255, 255, 255); c.drawRoundRect(width / 2f - dp(34f), height * .86f - dp(2.5f), width / 2f + dp(34f), height * .86f + dp(2.5f), dp(2.5f), dp(2.5f), p)
                p.color = Color.WHITE; c.drawRoundRect(width / 2f - dp(34f), height * .86f - dp(2.5f), width / 2f - dp(34f) + dp(68f) * since / 480f, height * .86f + dp(2.5f), dp(2.5f), dp(2.5f), p) } }
        postInvalidateOnAnimation()
    }
    private var downX = 0f; private var downY = 0f; private var downAt = 0L
    private fun start() {
        playing = true; opened = now; last = 0L
        when (index) { 0 -> { angle = 0f; speed = 0f }
            1 -> { mine = 0; theirs = 0; gamesMine = 0; gamesTheirs = 0; me = 0f; foe = 0f; serve(true) }
            2 -> { score = 0; balls = 3; over = false; newBall() }
            else -> { wins = 0; newMaze() } }
        listen(index == 3)
        performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }
    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val action = e.actionMasked
        if (action == MotionEvent.ACTION_DOWN) { downX = e.x; downY = e.y; downAt = e.eventTime }
        val tap = action == MotionEvent.ACTION_UP && hypot(e.x - downX, e.y - downY) < dp(14f) && e.eventTime - downAt < 350
        if (!playing) {
            if (action == MotionEvent.ACTION_UP) {
                val dx = e.x - downX; val dy = e.y - downY
                when {
                    tap && e.x < dp(70f) && e.y < dp(70f) -> onBack()
                    tap -> start()
                    abs(dx) > dp(50f) && abs(dx) > abs(dy) -> { index = (index + if (dx < 0) 1 else -1).mod(4); slide = if (dx < 0) 1f else -1f; last = 0L; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
                    dy > dp(70f) -> onBack()
                }
            }
            invalidate(); return true
        }
        if (tap && closeChip().contains(e.x, e.y)) { playing = false; listen(false); leftUp = false; rightUp = false; invalidate(); return true }
        when (index) {
            0 -> { val a = Math.toDegrees(atan2((e.y - height / 2f).toDouble(), (e.x - width / 2f).toDouble())).toFloat()
                when (action) {
                    MotionEvent.ACTION_DOWN -> { grab = true; touchAngle = a; touchTime = e.eventTime; speed = 0f }
                    MotionEvent.ACTION_MOVE -> { var d = a - touchAngle; if (d > 180) d -= 360; if (d < -180) d += 360
                        val ms = (e.eventTime - touchTime).coerceAtLeast(1); angle += d; speed = speed * .5f + (d / ms * 1000f) * .5f; touchAngle = a; touchTime = e.eventTime }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { grab = false; speed = speed.coerceIn(-2600f, 2600f) }
                } }
            1 -> if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) me = ((e.x - width / 2f) / (width * .46f)).coerceIn(-1f, 1f)
            2 -> {
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                    if (over) { score = 0; balls = 3; over = false; newBall() } else if (inLane) launch()
                    val x = e.getX(e.actionIndex); if (x < width / 2f) leftUp = true else rightUp = true
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                if (action == MotionEvent.ACTION_POINTER_UP) { if (e.getX(e.actionIndex) < width / 2f) leftUp = false else rightUp = false }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) { leftUp = false; rightUp = false }
            }
        }
        return true
    }
}
