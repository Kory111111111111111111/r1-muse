package dev.cameronpak.muser1

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min

/** One line of the settings list. `value` is shown at the right and read again after each tap. */
internal class SettingsRow(val group: String, val title: String, val value: () -> String = { "" }, val action: () -> Unit)

/**
 * Local addition: the settings list, grouped as on the Muse Charm (Device, Agent, Security).
 * Plain rows; a tap runs the row's action and refreshes the values.
 */
@SuppressLint("ViewConstructor")
internal class SettingsPanel(context: Context, private var accent: Int, private val rows: () -> List<SettingsRow>,
                             private val onBack: () -> Unit, private val heading: String = "Settings") : ScrollView(context) {
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    init {
        setBackgroundColor(MuseTheme.background); isVerticalScrollBarEnabled = false
        addView(list, LayoutParams(-1, -2))
        rebuild()
    }
    fun applyTheme(value: Int) { if (accent != value) { accent = value; rebuild() } }
    fun rebuild() {
        val kept = scrollY
        list.removeAllViews()
        val head = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(14), dp(12), dp(6)) }
        head.addView(TextView(context).apply {
            text = "‹"; textSize = 26f; setTextColor(MuseTheme.ink); gravity = Gravity.CENTER
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(MuseTheme.panel) }
            setOnClickListener { onBack() }
        }, LinearLayout.LayoutParams(dp(52), dp(44)))
        head.addView(TextView(context).apply {
            // The Charm heads its settings pages in spaced capitals.
            text = heading.uppercase(); textSize = 15f; setTextColor(MuseTheme.ink); setPadding(dp(18), 0, 0, 0)
            typeface = Typeface.create(MuseTheme.mono, Typeface.BOLD); letterSpacing = .2f
        })
        list.addView(head)
        var group = ""
        for (row in rows()) {
            if (row.group != group) {
                group = row.group
                list.addView(TextView(context).apply {
                    text = group; textSize = 11f; typeface = MuseTheme.mono; letterSpacing = .18f; isAllCaps = true
                    setTextColor(accent); setPadding(dp(22), dp(18), dp(22), dp(6))
                })
            }
            val line = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(16), 0)
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(MuseTheme.panel) }
                setOnClickListener {
                    MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
                    row.action(); postDelayed({ if (isAttachedToWindow) rebuild() }, 200)
                }
            }
            line.addView(View(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(accent) }
            }, LinearLayout.LayoutParams(dp(12), dp(12)))
            line.addView(TextView(context).apply {
                text = row.title; textSize = 17f; setTextColor(MuseTheme.ink); setPadding(dp(14), 0, 0, 0); maxLines = 1
            }, LinearLayout.LayoutParams(0, -2, 1f))
            line.addView(TextView(context).apply { text = row.value(); textSize = 15f; setTextColor(MuseTheme.inkMuted) })
            list.addView(line, LinearLayout.LayoutParams(-1, dp(54)).apply { leftMargin = dp(12); rightMargin = dp(12); topMargin = dp(6) })
        }
        list.addView(View(context), LinearLayout.LayoutParams(-1, dp(24)))
        post { if (isAttachedToWindow) scrollTo(0, kept) }
    }
}

/**
 * Local addition: the voice-notes recorder, modelled on the Charm's yellow screen: a waveform, the Muse
 * in a circle, a LIVE timer and one big button. A note runs up to 60 seconds, the size Muse accepts in
 * one upload, and is handed to `onDone` as a WAV when stopped.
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
    init { defaultFocusHighlightEnabled = false }

    val isRecording get() = active.get()

    private fun start() {
        if (active.get()) return
        val size = maxOf(4096, AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT))
        val audio = try {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        } catch (_: Exception) { null }
        if (audio == null || audio.state != AudioRecord.STATE_INITIALIZED) { audio?.release(); return }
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
    }
    override fun onDetachedFromWindow() { stop(false); super.onDetachedFromWindow() }
    override fun onVisibilityChanged(changed: View, visibility: Int) { super.onVisibilityChanged(changed, visibility); if (!isShown) stop(false) }

    private fun button() = RectF(dp(22f), height - dp(96f), width - dp(22f), height - dp(26f))
    private fun back() = RectF(dp(12f), dp(12f), dp(64f), dp(52f))
    private fun discardPill() = RectF(maxOf(back().right + dp(8f), width - dp(164f)), dp(14f), width - dp(12f), dp(48f))

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(yellow)
        val recording = active.get()
        // Back.
        val b = back(); paint.style = Paint.Style.FILL; paint.color = amber
        canvas.drawRoundRect(b, b.height() / 2, b.height() / 2, paint)
        text.color = ink; text.typeface = Typeface.DEFAULT_BOLD; text.textSize = dp(22f)
        canvas.drawText("‹", b.centerX(), b.centerY() + dp(8f), text)
        if (!recording && queuedCount > 0) {
            val q = discardPill()
            paint.color = amber
            canvas.drawRoundRect(q, q.height() / 2, q.height() / 2, paint)
            text.color = ink; text.typeface = Typeface.DEFAULT_BOLD; text.textSize = dp(12f)
            canvas.drawText("$queuedCount queued · Clear", q.centerX(), q.centerY() + dp(4f), text)
        }
        // Waveform circle and the Muse beside it.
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
        // LIVE and the timer.
        val seconds = if (recording) ((android.os.SystemClock.uptimeMillis() - started) / 1000).toInt() else 0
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
        text.typeface = Typeface.DEFAULT; text.textSize = dp(13f)
        canvas.drawText(if (recording) "Tap to stop and send to Muse" else "Tap to record a note, up to a minute", width / 2f, ty + dp(30f), text)
        // The one big button: record, or stop.
        val k = button(); paint.color = amber
        canvas.drawRoundRect(k, k.height() / 2, k.height() / 2, paint)
        paint.color = ink
        if (recording) canvas.drawRoundRect(k.centerX() - dp(11f), k.centerY() - dp(11f), k.centerX() + dp(11f), k.centerY() + dp(11f), dp(4f), dp(4f), paint)
        else { paint.color = Color.rgb(222, 62, 46); canvas.drawCircle(k.centerX(), k.centerY(), dp(13f), paint) }
        if (recording) postInvalidateOnAnimation()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked != MotionEvent.ACTION_DOWN) return true
        when {
            back().contains(event.x, event.y) -> { stop(false); onBack() }
            !active.get() && queuedCount > 0 && discardPill().contains(event.x, event.y) -> {
                MuseTheme.haptic(this, MuseTheme.Haptic.WARN); onDiscardQueued()
            }
            button().contains(event.x, event.y) -> if (active.get()) stop(true) else start()
        }
        return true
    }
}
