package dev.cameronpak.muser1

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View

/** Exists only to hold notification access, which is how Android lets an app see and steer playback. */
class MusicListener : NotificationListenerService()

/** What is playing, from Android's media sessions. Empty until notification access is granted. */
internal class MusicWatch(private val context: Context, private val onChange: () -> Unit) {
    var title = ""; private set
    var artist = ""; private set
    var art: Bitmap? = null; private set
    var playing = false; private set
    var position = 0f; private set          // 0..1 through the track
    /** Icon of the playing app (YouTube Music, Spotify, ...) for the pill. */
    var appIcon: Bitmap? = null; private set
    private var iconFor = ""
    private fun readIcon(name: String?) {
        if (name == iconFor) return
        iconFor = name.orEmpty()
        appIcon = if (name.isNullOrBlank()) null else runCatching {
            val drawable = context.packageManager.getApplicationIcon(name)
            Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).also { drawable.setBounds(0, 0, 96, 96); drawable.draw(Canvas(it)) }
        }.getOrNull()
    }
    val active get() = title.isNotBlank()
    private var controller: MediaController? = null
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val component = ComponentName(context, MusicListener::class.java)
    private var listening = false
    val allowed get() = android.provider.Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty().contains(context.packageName + "/")
    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = read()
        override fun onPlaybackStateChanged(state: PlaybackState?) = read()
        override fun onSessionDestroyed() { pick(runCatching { manager.getActiveSessions(component) }.getOrDefault(emptyList())) }
    }
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { list -> pick(list.orEmpty()) }
    fun start() {
        if (listening || !allowed) return
        runCatching { manager.addOnActiveSessionsChangedListener(sessions, component); listening = true; pick(manager.getActiveSessions(component)) }
    }
    fun stop() { if (listening) runCatching { manager.removeOnActiveSessionsChangedListener(sessions) }; listening = false; controller?.unregisterCallback(callback); controller = null }
    private fun pick(list: List<MediaController>) {
        val next = list.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: list.firstOrNull()
        if (next?.sessionToken != controller?.sessionToken) { controller?.unregisterCallback(callback); controller = next; next?.registerCallback(callback) }
        read()
    }
    private fun read() {
        val data = controller?.metadata; val state = controller?.playbackState
        readIcon(controller?.packageName)
        title = data?.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
        artist = data?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty().ifBlank { data?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST).orEmpty() }
        art = data?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: data?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: data?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        playing = state?.state == PlaybackState.STATE_PLAYING
        val length = data?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        position = if (length > 0 && state != null) (state.position.toFloat() / length).coerceIn(0f, 1f) else 0f
        onChange()
    }
    fun toggle() { val c = controller?.transportControls; if (c == null) { playing = !playing; onChange() } else if (playing) c.pause() else c.play() }
    fun next() { controller?.transportControls?.skipToNext() }
    fun previous() { controller?.transportControls?.skipToPrevious() }
    /** Test aid: a track that is not really playing, to look at the card. */
    fun fake(name: String, by: String, picture: Bitmap?) { title = name; artist = by; art = picture; playing = true; position = .35f; onChange() }
    /** Pale ground, strong control colour and dark ink, all pulled from the cover. */
    private var cachedColoursArt: Bitmap? = null
    private var cachedColours: IntArray? = null
    fun colours(): IntArray {
        val currentArt = art
        cachedColours?.let { if (cachedColoursArt === currentArt) return it }
        val hsv = floatArrayOf(210f, .5f, 1f)
        currentArt?.let { picture ->
            val small = Bitmap.createScaledBitmap(picture, 12, 12, true)
            var best = 0f
            for (y in 0 until 12) for (x in 0 until 12) { val c = FloatArray(3); Color.colorToHSV(small.getPixel(x, y), c)
                val weight = c[1] * c[2]; if (weight > best) { best = weight; hsv[0] = c[0] } }
            if (small !== picture) small.recycle()
        }
        return intArrayOf(Color.HSVToColor(floatArrayOf(hsv[0], .26f, 1f)), Color.HSVToColor(floatArrayOf(hsv[0], .78f, .96f)), Color.HSVToColor(floatArrayOf(hsv[0], .7f, .34f))).also {
            cachedColoursArt = currentArt; cachedColours = it
        }
    }
}

/** Player card: cover, title, artist, and previous, pause and next joined in one shape. */
@SuppressLint("ViewConstructor")
internal class MusicCard(context: Context, private val music: MusicWatch, private val onBack: () -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val clip = Path(); private val box = RectF()
    private fun dp(value: Float) = value * resources.displayMetrics.density
    private var downX = 0f
    private var downY = 0f
    init { defaultFocusHighlightEnabled = false }
    private fun centres() = floatArrayOf(width / 2f - dp(104f), width / 2f, width / 2f + dp(104f))
    private val controlsY get() = height * .70f
    override fun onDraw(canvas: Canvas) {
        val c = music.colours(); val pale = c[0]; val strong = c[1]; val ink = c[2]
        canvas.drawColor(Color.BLACK)
        paint.style = Paint.Style.FILL; paint.color = pale
        canvas.drawRoundRect(dp(10f), dp(10f), width - dp(10f), height - dp(46f), dp(46f), dp(46f), paint)
        // Back chevron, top left; the cover, top centre.
        paint.color = ink; paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(3.4f); paint.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(dp(52f), dp(50f), dp(40f), dp(62f), paint); canvas.drawLine(dp(40f), dp(62f), dp(52f), dp(74f), paint)
        paint.style = Paint.Style.FILL
        val side = dp(132f); box.set(width / 2f - side / 2, dp(40f), width / 2f + side / 2, dp(40f) + side)
        clip.rewind(); clip.addRoundRect(box, dp(20f), dp(20f), Path.Direction.CW)
        canvas.save(); canvas.clipPath(clip)
        paint.color = strong; canvas.drawRect(box, paint)
        music.art?.let { picture ->
            val scale = maxOf(box.width() / picture.width, box.height() / picture.height)
            val w = picture.width * scale; val h = picture.height * scale
            paint.color = Color.WHITE
            canvas.drawBitmap(picture, null, RectF(box.centerX() - w / 2, box.centerY() - h / 2, box.centerX() + w / 2, box.centerY() + h / 2), paint)
        }
        canvas.restore()
        text.color = ink; text.textSize = dp(25f); text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        canvas.drawText(android.text.TextUtils.ellipsize(music.title.ifBlank { "Nothing playing" }, android.text.TextPaint(text), width - dp(70f), android.text.TextUtils.TruncateAt.END).toString(), width / 2f, dp(214f), text)
        text.textSize = dp(21f); text.typeface = Typeface.DEFAULT; text.alpha = 150
        canvas.drawText(android.text.TextUtils.ellipsize(music.artist, android.text.TextPaint(text), width - dp(70f), android.text.TextUtils.TruncateAt.END).toString(), width / 2f, dp(244f), text)
        text.alpha = 255
        // Three round buttons joined into one shape.
        val y = controlsY; val xs = centres(); val r = dp(46f)
        paint.color = strong
        canvas.drawRoundRect(xs[0], y - r * .62f, xs[2], y + r * .62f, r * .3f, r * .3f, paint)
        for (x in xs) canvas.drawCircle(x, y, if (x == xs[1]) r * 1.08f else r, paint)
        paint.color = ink; paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(3f)
        canvas.drawCircle(xs[1], y, r * .78f, paint)
        paint.style = Paint.Style.FILL
        val g = dp(13f)
        fun triangle(cx: Float, dir: Float) { val p = Path(); p.moveTo(cx - dir * g * .7f, y - g); p.lineTo(cx + dir * g * .8f, y); p.lineTo(cx - dir * g * .7f, y + g); p.close(); canvas.drawPath(p, paint) }
        triangle(xs[0] + g * .3f, -1f); canvas.drawRect(xs[0] - g * 1.1f, y - g, xs[0] - g * .7f, y + g, paint)
        triangle(xs[2] - g * .3f, 1f); canvas.drawRect(xs[2] + g * .7f, y - g, xs[2] + g * 1.1f, y + g, paint)
        if (music.playing) { canvas.drawRoundRect(xs[1] - g * .9f, y - g, xs[1] - g * .25f, y + g, dp(2f), dp(2f), paint); canvas.drawRoundRect(xs[1] + g * .25f, y - g, xs[1] + g * .9f, y + g, dp(2f), dp(2f), paint) }
        else triangle(xs[1] + g * .1f, 1f)
        // How far through the track, as the bar under the card.
        val barY = height - dp(24f); val barW = width * .5f
        paint.color = Color.argb(70, Color.red(pale), Color.green(pale), Color.blue(pale))
        canvas.drawRoundRect(width / 2f - barW / 2, barY - dp(7f), width / 2f + barW / 2, barY + dp(7f), dp(7f), dp(7f), paint)
        paint.color = pale
        canvas.drawRoundRect(width / 2f - barW / 2, barY - dp(7f), width / 2f - barW / 2 + barW * maxOf(.06f, music.position), barY + dp(7f), dp(7f), dp(7f), paint)
    }
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) { downX = event.x; downY = event.y }
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            if (event.y - downY > dp(70f)) { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); onBack(); return true } // swipe down
            if (kotlin.math.hypot(event.x - downX, event.y - downY) > dp(24f)) return true
            if (event.x < dp(96f) && event.y < dp(110f)) { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); onBack(); return true }
            val xs = centres()
            if (kotlin.math.abs(event.y - controlsY) < dp(60f)) {
                performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                when { event.x < (xs[0] + xs[1]) / 2 -> music.previous(); event.x > (xs[1] + xs[2]) / 2 -> music.next(); else -> music.toggle() }
                invalidate()
            }
        }
        return true
    }
}
