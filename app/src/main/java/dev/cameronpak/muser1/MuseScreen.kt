package dev.cameronpak.muser1

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.min
import kotlin.math.sin

/** Part of the character's box that the synced clip fills. */
private const val AVATAR_VIDEO_FILL = .92f

/** Idle companion and conversation, with no dependency on pairing or transport. */
internal class MuseScreen(
    context: Context,
    onPress: () -> Unit,
    onRelease: (Boolean) -> Unit,
    onControls: () -> Unit,
    onClearHistory: () -> Unit = {},
    onAvatarTap: () -> Unit = onControls,
) : FrameLayout(context) {
    fun setCharging(value:Boolean){avatar.charging=value;avatar.invalidate();keepScreenOn=simple}
    /** Plain gadget look. Touch the avatar to pet it; the side button talks. */
    var simple = false
        set(value) {
            field = value; shapeVideo(); keepScreenOn = value; readChatStyle()
            contentDescription = museContentDescription()
            if (value && isAttachedToWindow && !summaryPanelReady) post(warmSummary)
            requestLayout()
        }
    /** The avatar's clip has a pale backdrop of its own (no dark copy on offer): shown in a circle, not as a box. */
    var paleBackdrop = context.getSharedPreferences("avatar_sync", Context.MODE_PRIVATE).getBoolean("pale_backdrop", false)
    /** The owner's choice: how much of a pale clip's side the circle leaves out, as a fraction. */
    private val cut get() = context.getSharedPreferences("gadget_ui", Context.MODE_PRIVATE).getInt("avatar_cut", 0).coerceIn(0, 50) / 100f
    /** Pauses the avatar clip while nothing can be seen, and starts it again. */
    fun restVideo(resting: Boolean) { avatarVideo.resting = resting }
    fun shapeVideo() {
        avatarVideo.radius = if (simple && paleBackdrop) context.getSharedPreferences("gadget_ui", Context.MODE_PRIVATE).getInt("avatar_shape", 50).coerceIn(0, 50) / 100f else if (inCorner) .5f else .24f
        avatarVideo.cut = if (simple && paleBackdrop) cut else 0f
        avatarVideo.clipToOutline = !simple || paleBackdrop || inCorner
        requestLayout()
    }
    /** Conversation page as bubbles, edge to edge. */
    private fun styleConversation() {
        if (!simple) return
        message.gravity = if (sides) Gravity.START else Gravity.CENTER_HORIZONTAL
        // The first message starts under the Muse in the corner, so nothing is hidden with the page at its top.
        if (sides) message.setPadding(dp(20), maxOf(dp(54), ChatLayout.avatar(resources.displayMetrics.widthPixels, dp(16)).side + dp(26)), dp(20), dp(15))
        else message.setPadding(dp(20), dp(54), dp(20), dp(15))
        message.typeface = MuseTheme.sans
        scroll.setPadding(dp(8), 0, dp(8), if (sides) dp(12) else (min(resources.displayMetrics.widthPixels * .32f, resources.displayMetrics.heightPixels * .25f)).toInt() + dp(4))
    }
    // The conversation opens when words arrive and closes back to the Muse.
    // Overlays are full-screen pages: the music card, the Bluetooth page.
    private var overlay: View? = null
    private var overlayDismiss: (() -> Unit)? = null
    fun showOverlay(view: View, onDismiss: (() -> Unit)? = null) {
        cancelHorizontalTransition()
        hideOverlay(); closeTray(); overlay = view; overlayDismiss = onDismiss; addView(view, indexOfChild(volume)); requestLayout()
        // Pages rise in with a short settle, like the Charm's.
        view.alpha = 0f; view.translationY = dp(46).toFloat(); view.scaleX = .96f; view.scaleY = .96f
        view.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(MuseSpring.SPATIAL_DEFAULT.settleMs().toLong())
            .setInterpolator(MuseTheme.spring(MuseSpring.SPATIAL_DEFAULT)).start()
    }
    private fun rise(view: View) {
        view.animate().cancel(); view.alpha = 0f; view.translationY = dp(46).toFloat()
        view.animate().alpha(1f).translationY(0f).setDuration(MuseSpring.SPATIAL_DEFAULT.settleMs().toLong())
            .setInterpolator(MuseTheme.spring(MuseSpring.SPATIAL_DEFAULT)).start()
    }
    fun hideOverlay() {
        val current = overlay
        val dismiss = overlayDismiss
        overlay = null; overlayDismiss = null; musicCard = null
        current?.let { removeView(it) }
        dismiss?.invoke()
    }
    fun hideOverlay(view: View) { if (overlay === view) hideOverlay() }
    fun clearNotice() { if (simple) captionNote("") }
    /** Real voice levels on a call: microphone first, Muse's voice second. Null uses the drawn rhythm. */
    var voiceLevels: (() -> FloatArray)? = null
    /** Now playing, for the pill and the player card. */
    val music = MusicWatch(context) { musicChanged(); musicCard?.invalidate(); invalidate() }
    // The pill goes 20 s after a pause, or at once on a swipe. It comes back when music plays,
    // or with the next track if it was swiped away mid-song.
    private var musicPausedAt = 0L
    private var musicSwiped: String? = null
    private var musicDownX = 0f; private var musicDownY = 0f
    private fun musicChanged() {
        val now = android.os.SystemClock.uptimeMillis()
        if (music.playing) { if (musicPausedAt != 0L) musicSwiped = null; musicPausedAt = 0L }
        else if (musicPausedAt == 0L) { musicPausedAt = now; postDelayed({ invalidate() }, 20_300) }
        if (musicSwiped != null && musicSwiped != music.title) musicSwiped = null
    }
    private val musicShown get() = music.active && musicSwiped == null &&
        (music.playing || android.os.SystemClock.uptimeMillis() - musicPausedAt < 20_000)
    private var musicCard: MusicCard? = null
    private val musicPill = RectF()
    private val musicClip = Path(); private val musicIconBox = RectF()
    private val musicIconPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var musicDown = false
    fun openMusic() { val card = MusicCard(context, music) { hideOverlay() }; showOverlay(card); musicCard = card }
    private fun drawMusic(canvas: Canvas) {
        musicPill.setEmpty()
        if (!musicShown || locked || tray.parent != null && tray.visibility == View.VISIBLE) return
        // Pale pill over the Muse's lower body, track and artist in spaced capitals, like the Charm.
        val c = music.colours(); val h = dp(58).toFloat(); val w = width - dp(96).toFloat()
        // Low on the screen, under the face. The Charm keeps it in one place too.
        val top = height * .895f - h / 2; val left = (width - w) / 2f
        musicPill.set(left, top, left + w, top + h)
        pillPaint.color = c[0]; canvas.drawRoundRect(musicPill, h / 2, h / 2, pillPaint)
        // The playing app's icon in a circle, or a note mark when Android gives none.
        val r = dp(18).toFloat(); val cx = left + h / 2; val cy = top + h / 2
        val icon = music.appIcon
        if (icon != null) {
            musicClip.rewind(); musicClip.addCircle(cx, cy, r, Path.Direction.CW)
            canvas.save(); canvas.clipPath(musicClip)
            musicIconBox.set(cx - r * 1.18f, cy - r * 1.18f, cx + r * 1.18f, cy + r * 1.18f) // crop the icon's own margin
            canvas.drawBitmap(icon, null, musicIconBox, musicIconPaint); canvas.restore()
        } else {
            pillPaint.color = c[2]; canvas.drawCircle(cx, cy, r, pillPaint)
            pillPaint.color = c[0]; canvas.drawCircle(cx - dp(3), cy + dp(5), dp(5).toFloat(), pillPaint)
            canvas.drawRect(cx + dp(1), cy - dp(9), cx + dp(4), cy + dp(5), pillPaint)
        }
        pillText.typeface = MuseTheme.mono; pillText.letterSpacing = .14f; pillText.textSize = dp(14).toFloat(); pillText.color = c[2]; pillText.alpha = 255
        canvas.save(); canvas.clipRect(left + h, top, left + w - dp(16), top + h)
        canvas.drawText(music.title.uppercase(), left + h + dp(4), top + dp(25), pillText)
        pillText.alpha = 140; canvas.drawText(music.artist.uppercase(), left + h + dp(4), top + dp(45), pillText)
        canvas.restore()
        pillText.alpha = 255; pillText.letterSpacing = 0f; pillText.typeface = MuseTheme.sans; pillText.color = MuseTheme.ink
    }
    private var locked = false
    val isLocked get() = locked
    /** Locked: the Muse stands back, dim, under a small padlock. Touches do nothing. */
    fun setLocked(on: Boolean) {
        if (locked == on || !simple) return
        locked = on
        if (on) {
            closeTray(); hideOptions()
            if (page != 0) setPage(0) else if (pageDragging || pageSpringRunning) finishHorizontalTransition(0)
        }
        if (tumbleStart == 0L) for (view in listOf<View>(avatarVideo, avatar)) {
            view.animate().cancel()
            // Shrinks toward the bottom edge: the clip ends at the screen's bottom, and a centred shrink would show that cut.
            view.animate().scaleX(if (on) .62f else 1f).scaleY(if (on) .62f else 1f).alpha(if (on) .72f else 1f)
                .translationY(if (on) view.height * .19f else 0f)
                .setDuration(MuseTheme.Motion.SLOW.toLong()).setInterpolator(DecelerateInterpolator()).start()
        }
        invalidate()
    }
    private fun drawLock(canvas: Canvas) {
        if (!locked) return
        val x = width / 2f; val y = dp(40).toFloat(); val w = dp(9).toFloat()
        markPaint.color = Color.argb(230, 255, 255, 255); markPaint.style = Paint.Style.STROKE; markPaint.strokeWidth = dp(3).toFloat()
        canvas.drawArc(x - w * .62f, y - w * 1.9f, x + w * .62f, y - w * .3f, 180f, 180f, false, markPaint)
        canvas.drawLine(x - w * .62f, y - w * 1.1f, x - w * .62f, y - w * .6f, markPaint); canvas.drawLine(x + w * .62f, y - w * 1.1f, x + w * .62f, y - w * .6f, markPaint)
        markPaint.style = Paint.Style.FILL
        canvas.drawRoundRect(x - w, y - w * .75f, x + w, y + w * .85f, w * .3f, w * .3f, markPaint)
        markPaint.style = Paint.Style.STROKE
    }
    private var chatAuto = false
    private var chatMark = ""
    private val chatClose: Runnable = object : Runnable { override fun run() {
        if (!chatAuto || page != -1) return
        if (avatarPhase == Phase.SPEAKING) { postDelayed(this, 3000); return }
        chatAuto = false; setPage(0)
    } }
    private fun holdChat(millis: Long) { if (chatAuto) { removeCallbacks(chatClose); postDelayed(chatClose, millis) } }
    private fun autoChat() {
        if (locked) setLocked(false)
        if (page == 0 && tumbleStart == 0L) { chatAuto = true; setPage(-1) }
        holdChat(if (working) 7000 else 22000)
    }
    private fun chatAvatar() {
        val show = sides || page != -1 || atBottom() // in its corner the Muse does not have to make room for the text
        if (show == avatarShown) return
        avatarShown = show
        for (view in listOf<View>(avatar, avatarVideo)) { view.animate().cancel(); view.animate().alpha(if (show) 1f else 0f).setDuration(MuseTheme.Motion.QUICK.toLong()).start() }
    }
    private var avatarShown = true
    private var inCorner = false
    /** Conversation style (Settings > Display > Conversation). Charm: centred bubbles, Muse at the bottom. Sides: bubbles left and right, Muse in the top right corner. */
    private var sides = false
    fun readChatStyle() {
        sides = simple && context.getSharedPreferences("gadget_ui", Context.MODE_PRIVATE).getString("chat_style", "charm") == "sides"
        styleConversation(); requestLayout(); invalidate()
    }
    private var lastPet = 0L
    private var touchStartX = 0f
    private var touchStartY = 0f
    private var touchSwipe = false
    private var touchPetted = false

    // Simple mode: the avatar keeps the screen and the reply shows as short captions under it,
    // a few lines at a time. The whole conversation is one swipe to the right.
    private val caption = TextView(context).apply {
        textSize = MuseTheme.Type.TITLE_LARGE; setTextColor(MuseTheme.ink); gravity = Gravity.CENTER
        typeface = MuseTheme.sans
        maxLines = 4; ellipsize = android.text.TextUtils.TruncateAt.END
        setLineSpacing(0f, MuseTheme.Type.LINE_TITLE); includeFontPadding = false; visibility = View.GONE
    }
    /** Small capital label above the text ("PRICE UPDATE", "ON MONDAY"). */
    private val captionLabel = TextView(context).apply {
        textSize = 11f; typeface = MuseTheme.mono; letterSpacing = .18f; isAllCaps = true
        includeFontPadding = false; gravity = Gravity.CENTER; visibility = View.GONE
        setPadding(dp(9), dp(4), dp(9), dp(4))
    }
    private var captionTag = "MUSE"
    /** Label for the next new reply, such as a message Muse sends on its own. Cleared after use. */
    var nextTag: String? = null
    private fun styleLabel(tag: String) {
        val accent = if (tag == "YOU SAID") MuseTheme.inkMuted else themeAccent
        captionLabel.text = tag
        captionLabel.setTextColor(MuseTheme.labelInk(accent))
        captionLabel.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(MuseTheme.Shape.SMALL).toFloat()
            setColor(MuseTheme.labelFill(accent))
        }
    }
    /** 0 when the Muse fills the screen, 1 when it has moved down to make room for text. */
    private var push = 0f
    private var pushAnimator: ValueAnimator? = null
    private fun setPush(target: Float) {
        if (push == target && pushAnimator?.isRunning != true) return
        pushAnimator?.cancel()
        if (!isLaidOut) { push = target; requestLayout(); return }
        pushAnimator = ValueAnimator.ofFloat(push, target).apply {
            duration = MuseTheme.Motion.SLOW.toLong(); interpolator = DecelerateInterpolator()
            addUpdateListener { push = it.animatedValue as Float; requestLayout() }
            start()
        }
    }
    var onCamera: () -> Unit = {}
    /** Any touch. The activity uses it to bring the screen back to full brightness. */
    var onActivity: () -> Unit = {}

    // Muse's tap-to-answer choices, as outlined pills over the lower part of the screen.
    private val optionsBox = android.widget.LinearLayout(context).apply {
        orientation = android.widget.LinearLayout.VERTICAL; visibility = View.GONE
        setPadding(dp(18), dp(44), dp(18), dp(16))
        background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.TRANSPARENT, MuseTheme.alpha(MuseTheme.background, 225), MuseTheme.background))
    }
    val hasOptions get() = optionsBox.visibility == View.VISIBLE
    fun showOptions(labels: List<String>, onPick: (Int) -> Unit) {
        if (!simple) return
        closeTray()
        optionsBox.removeAllViews()
        val accent = themeAccentBright
        labels.take(8).forEachIndexed { index, label ->
            val pill = TextView(context).apply {
                text = label; textSize = MuseTheme.Type.BODY_LARGE; setTextColor(MuseTheme.ink); gravity = Gravity.CENTER
                typeface = MuseTheme.sans
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(dp(14), dp(11), dp(14), dp(11))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dp(MuseTheme.Shape.EXTRA_LARGE).toFloat(); setColor(MuseTheme.alpha(MuseTheme.panel, 215)); setStroke(dp(1), accent)
                }
                setOnClickListener {
                    MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
                    hideOptions(); onPick(index)
                }
                alpha = 0f; translationY = dp(14).toFloat()
            }
            optionsBox.addView(pill, android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            pill.animate().alpha(1f).translationY(0f).setStartDelay(120L + index * 70L).setDuration(MuseTheme.Motion.BASE.toLong())
                .setInterpolator(android.view.animation.OvershootInterpolator(1.6f)).start()
        }
        // A way out: the owner may not want to answer. A swipe down or talking does the same.
        val skip = TextView(context).apply {
            text = "✕  Not now"; textSize = MuseTheme.Type.LABEL_MEDIUM; setTextColor(MuseTheme.inkMuted); gravity = Gravity.CENTER
            setPadding(dp(18), dp(8), dp(18), dp(8))
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(MuseTheme.Shape.SMALL).toFloat(); setColor(MuseTheme.alpha(MuseTheme.panelStroke, 215)) }
            setOnClickListener { MuseTheme.haptic(this, MuseTheme.Haptic.TAP); hideOptions() }
        }
        optionsBox.addView(skip, android.widget.LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(10); gravity = Gravity.CENTER_HORIZONTAL })
        optionsBox.visibility = if (page == 0) View.VISIBLE else View.GONE
        removeCallbacks(optionsTimeout); postDelayed(optionsTimeout, 120_000)
        requestLayout()
    }
    private val optionsTimeout = Runnable { hideOptions() }
    fun hideOptions() { removeCallbacks(optionsTimeout); if (optionsBox.visibility != View.GONE) { optionsBox.visibility = View.GONE; optionsBox.removeAllViews() } }
    var onToggleSound: () -> Unit = {}
    var isSoundOn: () -> Boolean = { true }
    // Pages, like Meta's firmware: conversation, Muse, toys, settings, voice notes, briefing.
    private var page = 0
    private val toys by lazy { Toys(context, themeAccent).also {
        it.onBack = { setPage(0) }; it.onCamera = { setPage(0); onCamera() }; it.onSound = { onToggleSound() }
        it.soundOn = { isSoundOn() }; it.onControls = { onControls() }; it.visibility = View.GONE } }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    var settingsRows: () -> List<SettingsRow> = { emptyList() }
    var settingsChoices: (String) -> SettingsChoice? = { null }
    var onVoiceNote: (ByteArray) -> Unit = {}
    var onDiscardQueuedNotes: () -> Unit = {}
    private var voiceNotesReady = false
    var queuedNotesCount: Int = 0
        set(value) { if (field != value) { field = value; if (voiceNotesReady) voiceNotes.queuedCount = value; invalidate() } }
    var onOpenLink: (String) -> Unit = {}
    var onSpaces: () -> Unit = {}
    /** What Muse says it is doing now, next to the task timer. */
    var activityNote: String = ""
        set(value) { if (field != value) { field = value; invalidate() } }
    private class LinkSpan(val url: String) : android.text.style.CharacterStyle() {
        override fun updateDrawState(paint: android.text.TextPaint) { paint.isUnderlineText = true; paint.isFakeBoldText = true }
    }
    private val linkMarker = Regex("""\s*\[\[r1_link:([^|\]]+)\|([^\]]*)]]""")
    private val markdownLink = Regex("""\[([^\]\n]{1,80})]\((https?://[^)\s]+)\)""")
    private val bareLink = Regex("""https?://[^\s)\]>]+""")
    private var linkDownX = 0f; private var linkDownY = 0f; private var linkDownAt = 0L
    private var summaryPanelReady = false
    private var cachedBriefing: BriefingSnapshot? = null
    private var briefingLoading = false
    private var briefingLoadingLabel: String? = null
    private var briefingError: String? = null
    var onRefreshBriefing: () -> Unit = {}
    var onAskBriefingItem: (BriefingItem) -> Unit = {}
    var onUpdateBriefingItem: (BriefingItem) -> Unit = {}
    private val settingsPanel by lazy { SettingsPanel(context, themeAccentBright, { settingsRows() }, { setPage(0) }, paged = true, choices = { settingsChoices(it) }).also { it.visibility = View.GONE } }
    private val voiceNotes by lazy { VoiceNotes(context).also { voiceNotesReady = true; it.onBack = { setPage(0) }; it.onDone = { wav -> setPage(0); onVoiceNote(wav) }; it.onDiscardQueued = { onDiscardQueuedNotes() }; it.queuedCount = queuedNotesCount; it.visibility = View.GONE } }
    private val summaryPanel by lazy {
        SummaryPanel(
            context,
            themeAccentBright,
            onRefresh = { onRefreshBriefing() },
            onAskMore = { item ->
                chatAuto = false
                setPage(-1)
                onAskBriefingItem(item)
            },
            onUpdateItem = { item ->
                chatAuto = false
                setPage(-1)
                onUpdateBriefingItem(item)
            },
        ).also {
            summaryPanelReady = true
            it.setPageActive(false)
            it.update(cachedBriefing, briefingLoading, briefingError, briefingLoadingLabel)
            it.visibility = View.INVISIBLE
        }
    }
    private val warmSummary = Runnable {
        if (simple && isAttachedToWindow && !summaryPanelReady) ensureSummaryPanel()
    }
    private fun ensureSummaryPanel() {
        val panel = summaryPanel
        if (panel.parent == null) addView(panel, indexOfChild(volume))
    }
    fun setBriefing(snapshot: BriefingSnapshot?, loading: Boolean, error: String? = null, statusLabel: String? = null) {
        cachedBriefing = snapshot
        briefingLoading = loading
        briefingLoadingLabel = statusLabel
        briefingError = error
        if (summaryPanelReady) summaryPanel.update(snapshot, loading, error, statusLabel)
    }

    fun onTodayPermissionResult(requestCode: Int) {
        if (summaryPanelReady) summaryPanel.onPermissionResult(requestCode)
    }
    private var readerOpen = false
    private var hasHistoryNow = false
    private var captionSource = ""
    private var captionChunks = listOf<String>()
    private var captionIndex = 0
    private var captionRunning = false
    private var captionSticky = false
    private val captionStep = Runnable { stepCaption() }
    private val captionStart = Runnable { startCaptions() }

    private fun chunk(text: String): List<String> {
        val words = text.replace(Regex("\\[\\[[^\\]]*\\]\\]"), " ").replace(Regex("[*_#`]+"), "").split(Regex("\\s+")).filter { it.isNotBlank() }
        val out = mutableListOf<String>(); var line = StringBuilder()
        for (word in words) {
            if (line.isNotEmpty() && line.length + 1 + word.length > 92) { out += line.toString(); line = StringBuilder() }
            if (line.isNotEmpty()) line.append(' ')
            line.append(word)
            if (line.length > 48 && word.last() in ".!?") { out += line.toString(); line = StringBuilder() }
        }
        if (line.isNotEmpty()) out += line.toString()
        return out
    }
    private fun showCaption(text: String) {
        val changed = caption.text.toString() != text || captionLabel.text.toString() != captionTag
        caption.text = text
        val visible = text.isNotBlank() && page == 0 && !pageDragging && !pageSpringRunning
        caption.visibility = if (visible) View.VISIBLE else if (simple) View.INVISIBLE else View.GONE
        captionLabel.visibility = caption.visibility
        if (visible) styleLabel(captionTag)
        if (!pageDragging && !pageSpringRunning) setPush(if (visible) 1f else 0f)
        if (changed && visible) {
            requestLayout()
            for (view in listOf<View>(captionLabel, caption)) {
                view.animate().cancel()
                view.alpha = 0f; view.translationY = -dp(8).toFloat()
                view.animate().alpha(1f).translationY(0f).setDuration(MuseTheme.Motion.BASE.toLong()).setInterpolator(DecelerateInterpolator()).start()
            }
        }
    }
    /** Short line that stays until replaced: listening, thinking, a notice. */
    private fun captionNote(text: String, tag: String = "MUSE") {
        captionTag = tag
        removeCallbacks(captionStep); removeCallbacks(captionStart)
        captionRunning = false; captionSticky = true; captionSource = ""; captionChunks = emptyList()
        showCaption(text)
    }
    /** A reply, shown a few lines at a time and paced to the voice once it starts. */
    private fun captionReply(text: String) {
        if (text == captionSource) return
        val grows = captionSource.isNotEmpty() && text.startsWith(captionSource)
        captionSource = text; captionSticky = false
        captionChunks = chunk(text)
        if (!grows) {
            captionTag = nextTag ?: "MUSE"; nextTag = null
            removeCallbacks(captionStep); removeCallbacks(captionStart)
            captionIndex = 0; captionRunning = false; captionEnded = false
            // Wait for the voice. With the speaker off, start after a short delay instead.
            postDelayed(captionStart, if (avatarPhase == Phase.SPEAKING) 0 else 9000)
        }
        else if (captionEnded) {
            // More text for a reply whose lines had run out, such as the real answer after "one sec". Continue from here.
            captionEnded = false
            removeCallbacks(captionStart); postDelayed(captionStart, if (avatarPhase == Phase.SPEAKING) 0 else 1800)
        }
        // The first line waits for the voice; Phase.SPEAKING starts the stepping and the delays above are
        // the speaker-off fallback. Showing text on arrival put it far ahead of the audio on this device,
        // because the voice is fetched over the network before it can play.
    }
    private var captionEnded = false
    /** Long answer: open the conversation page at the top of the latest message. */
    fun openAnswer() {
        if (!simple || (page != 0 && page != -1)) return
        closeTray()
        if (page != -1) { setPage(-1); chatAuto = true }
        holdChat(45000)
        followingLatest = false
        scroll.post { scroll.post {
            val text = message.text as? android.text.Spanned ?: return@post
            val last = text.getSpans(0, text.length, Bubble::class.java).maxByOrNull { text.getSpanStart(it) } ?: return@post
            val lines = message.layout ?: return@post
            val top = lines.getLineTop(lines.getLineForOffset(text.getSpanStart(last)))
            applyingScroll = true
            scroll.scrollTo(0, (message.top + top - dp(16)).coerceAtLeast(0))
            applyingScroll = false
            updateLatestButton()
        } }
    }
    private fun startCaptions() {
        if (captionRunning || captionSticky || captionChunks.isEmpty()) return
        removeCallbacks(captionStart)
        captionRunning = true
        showCaption(captionChunks.getOrElse(captionIndex) { "" })
        postDelayed(captionStep, (captionChunks.getOrElse(captionIndex) { "" }.length * 62L).coerceIn(2200, 7000))
    }
    private fun stepCaption() {
        if (!captionRunning) return
        if (captionIndex + 1 < captionChunks.size) {
            captionIndex++
            showCaption(captionChunks[captionIndex])
            postDelayed(captionStep, (captionChunks[captionIndex].length * 62L).coerceIn(2200, 7000))
        } else {
            captionRunning = false; captionEnded = true
            postDelayed({ if (!captionRunning && !captionSticky && captionIndex + 1 >= captionChunks.size) showCaption("") }, 6000)
        }
    }
    /** Return to the Muse home page, closing any open overlay, tray, or subpage. */
    fun showHome() {
        hidePictures(); hideOverlay(); closeTray(); hideOptions()
        if (simple && (page != 0 || pageDragging || pageSpringRunning)) setPage(0)
    }

    /** Handle system Back or side-button Back by stepping up one UI layer. */
    fun handleBack(): Boolean {
        if (summaryPanelReady && summaryPanel.dismissDialogs()) return true
        if (pictureView.parent != null && pictureView.visibility == View.VISIBLE) {
            MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
            hidePictures(); return true
        }
        if (overlay != null) {
            MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
            hideOverlay(); return true
        }
        if (!simple) return false
        if (hasOptions) {
            MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
            hideOptions(); return true
        }
        if (tray.parent != null && tray.visibility == View.VISIBLE) {
            MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
            closeTray(); return true
        }
        if (page == 1 && toys.parent != null && toys.isPlaying) {
            MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
            toys.exitGame(); return true
        }
        if (page == 2 && settingsPanel.handleBack()) return true
        if (page in 1..3) {
            setPage(0); return true
        }
        if (page == -1 || page == 4 || pageDragging || pageSpringRunning) {
            animateHorizontalTo(0); return true
        }
        return false
    }

    private fun museContentDescription(): String = when {
        !simple -> "Muse. Hold the empty background for device controls."
        page == 4 -> "Today"
        page == -1 -> "Conversation"
        else -> "Muse. Swipe up for controls, left for Today, right for chat."
    }

    private fun shouldShowVoiceHint(): Boolean =
        !conversation && !preferences.getBoolean("used_voice", false) && (!simple || page == 0)

    /** Redraw the settings list in place after a row value changes. */
    fun refreshSettings() { if (page == 2 && settingsPanel.parent != null) settingsPanel.rebuild() }
    private var avatarHasClip = AvatarSync.clip(context, "idle") != null
    // Continuous horizontal pager across Chat (-1), Muse (0), and Today (+1).
    private enum class DragAxis { NONE, HORIZONTAL, VERTICAL }
    private var pagePos = 0f
    private var dragAxis = DragAxis.NONE
    private var pageDragging = false
    private var caughtMidFlight = false
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var dragDownX = 0f
    private var dragDownY = 0f
    private var dragStartX = 0f
    private var dragOriginPos = 0f
    private var dragStartSlot = 0
    private var velocityTracker: VelocityTracker? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val maxFlingVelocity = ViewConfiguration.get(context).scaledMaximumFlingVelocity
    private var pageSpringRunning = false
    private var pageSpringStartNanos = 0L
    private var pageSpringStartPos = 0f
    private var pageSpringTargetSlot = 0
    private var pageSpringVelocity = 0f
    private var chatAvatarVisibleAtRest = true
    private var avatarTransformPendingReset = false
    private var hardwareLayersActive = false

    private val pageSpringFrame: Runnable = object : Runnable {
        override fun run() {
            if (!pageSpringRunning) return
            val elapsed = (System.nanoTime() - pageSpringStartNanos) / 1_000_000_000f
            val sample = PageSwipePhysics.sampleSpring(
                elapsedSeconds = elapsed,
                start = pageSpringStartPos,
                target = pageSpringTargetSlot.toFloat(),
                initialVelocity = pageSpringVelocity,
            )
            pagePos = sample.position
            applyPageVisuals()
            if (sample.settled) {
                finishHorizontalTransition(pageSpringTargetSlot)
            } else {
                postOnAnimation(this)
            }
        }
    }

    private fun setTransitionHardwareLayers(enabled: Boolean) {
        if (hardwareLayersActive == enabled) return
        hardwareLayersActive = enabled
        val type = if (enabled && isHardwareAccelerated) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        if (summaryPanelReady && summaryPanel.parent != null) summaryPanel.setLayerType(type, null)
        scroll.setLayerType(type, null)
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun stopPageSpring() {
        pageSpringRunning = false
        removeCallbacks(pageSpringFrame)
    }

    private fun canHorizontalSwipe(): Boolean {
        if (!simple || locked || overlay != null || tumbleStart != 0L) return false
        if (PageSwipePhysics.slotForPage(page) == null) return false
        if (page == 0) {
            val trayOpen = tray.parent != null && tray.visibility == View.VISIBLE
            if (trayOpen || hasOptions || touchPetted) return false
        }
        return true
    }

    private fun beginHorizontalTransition() {
        pushAnimator?.cancel()
        transition?.cancel()
        avatarTransformPendingReset = false
        for (view in listOf<View>(avatar, avatarVideo, caption, captionLabel)) view.animate().cancel()
        ensureSummaryPanel()
        if (page != 4 && summaryPanelReady) {
            summaryPanel.setPageActive(false)
            summaryPanel.scrollToTop()
        }
        if (page != -1 && conversation) {
            val bottom = (message.height + scroll.paddingBottom - scroll.height).coerceAtLeast(0)
            if (scroll.scrollY != bottom) {
                applyingScroll = true
                scroll.scrollTo(0, bottom)
                applyingScroll = false
            }
            followingLatest = true
        }
        chatAvatarVisibleAtRest = if (page == -1 && conversation) atBottom() else true
        setTransitionHardwareLayers(true)
    }

    private fun startPageSpring(targetSlot: Int, initialVelocity: Float) {
        stopPageSpring()
        pageSpringStartPos = pagePos
        pageSpringTargetSlot = targetSlot.coerceIn(-1, 1)
        pageSpringVelocity = initialVelocity
        pageSpringStartNanos = System.nanoTime()
        pageSpringRunning = true
        val initial = PageSwipePhysics.sampleSpring(0f, pageSpringStartPos, pageSpringTargetSlot.toFloat(), pageSpringVelocity)
        if (initial.settled) {
            finishHorizontalTransition(pageSpringTargetSlot)
        } else {
            postOnAnimation(pageSpringFrame)
        }
    }

    private fun animateHorizontalTo(targetPage: Int, initialVelocity: Float = 0f) {
        val targetSlot = PageSwipePhysics.slotForPage(targetPage)
        if (!simple || !isLaidOut || width <= 0 || targetSlot == null) {
            setPage(targetPage)
            return
        }
        val currentSlot = PageSwipePhysics.slotForPage(page)
        if (currentSlot == null) {
            setPage(targetPage)
            return
        }
        if (!pageDragging && !pageSpringRunning) {
            if (page == targetPage) return
            pagePos = currentSlot.toFloat()
            beginHorizontalTransition()
        }
        if (targetSlot != currentSlot) MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
        startPageSpring(targetSlot, initialVelocity)
    }

    private fun hasMuseCanvasOverlays(): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        return hearts.isNotEmpty() || (glowStart != 0L && now - glowStart < 900L) ||
            (boltStart != 0L && now - boltStart < 950L) || now < pillUntil ||
            musicShown || statusPill != null || now < notePillUntil ||
            queuedNotesCount > 0 || working || locked || avatarPhase == Phase.LISTENING
    }

    private fun applyPageVisuals() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Today page (+1): slides smoothly in from the right edge.
        val showToday = pagePos > 0.001f
        if (summaryPanelReady && summaryPanel.parent != null) {
            val targetVis = if (showToday) View.VISIBLE else View.INVISIBLE
            if (summaryPanel.visibility != targetVis) summaryPanel.visibility = targetVis
            summaryPanel.translationX = (1f - pagePos) * w
        }

        // Chat page (-1): slides smoothly in from the left edge.
        val showChat = pagePos < -0.001f
        val chatX = (-1f - pagePos) * w
        val scrollVis = if (showChat && conversation) View.VISIBLE else if (conversation) View.INVISIBLE else View.GONE
        if (scroll.visibility != scrollVis) scroll.visibility = scrollVis
        scroll.translationX = chatX
        val clearVis = if (showChat && hasHistoryNow && (!conversation || scroll.scrollY < dp(24))) View.VISIBLE else View.INVISIBLE
        if (clearHistory.visibility != clearVis) clearHistory.visibility = clearVis
        clearHistory.translationX = chatX
        val latestVis = if (showChat && conversation && (!atBottom() || (readingText != null && readingPaused))) View.VISIBLE else View.INVISIBLE
        if (latest.visibility != latestVis) latest.visibility = latestVis
        latest.translationX = chatX

        // Muse captions (0): glide with the Muse page.
        val showCaption = caption.text.isNotBlank() && kotlin.math.abs(pagePos) < 0.999f
        val museX = -pagePos * w
        val museAlpha = (1f - kotlin.math.abs(pagePos) * 1.4f).coerceIn(0f, 1f)
        val captionVis = if (showCaption) View.VISIBLE else View.INVISIBLE
        if (caption.visibility != captionVis) caption.visibility = captionVis
        if (captionLabel.visibility != captionVis) captionLabel.visibility = captionVis
        caption.translationX = museX; caption.alpha = museAlpha
        captionLabel.translationX = museX; captionLabel.alpha = museAlpha
        if (!conversation && !preferences.getBoolean("used_voice", false)) {
            val hintVis = if (kotlin.math.abs(pagePos) < 0.999f) View.VISIBLE else View.INVISIBLE
            if (hint.visibility != hintVis) hint.visibility = hintVis
            hint.translationX = museX; hint.alpha = museAlpha
        }

        // Avatar: slides off-screen toward Today, or smoothly morphs down into its chat perch via GPU transforms.
        val showAvatar = pagePos < 0.999f
        val avatarVis = if (showAvatar) View.VISIBLE else View.INVISIBLE
        if (avatar.visibility != avatarVis) avatar.visibility = avatarVis
        val videoVis = if (!avatarHasClip) View.GONE else avatarVis
        if (avatarVideo.visibility != videoVis) avatarVideo.visibility = videoVis

        val laidSize = avatar.width.toFloat()
        if (laidSize > 0f) {
            val laidCenterX = avatar.left + laidSize / 2f
            val laidCenterY = avatar.top + laidSize / 2f
            val musePush = if (caption.text.isNotBlank()) 1f else 0f
            val museBox = avatarBoxFor(w, h, musePush, 0f)
            val museSize = museBox[0].toFloat()
            val museCenterX = museBox[2] + museSize / 2f
            val museCenterY = museBox[1] + museSize / 2f
            val scale: Float
            val tx: Float
            val ty: Float
            val alpha: Float
            val avatarCompact: Float
            if (pagePos >= 0f) {
                scale = museSize / laidSize
                tx = -pagePos * w + museCenterX - laidCenterX
                ty = museCenterY - laidCenterY
                alpha = 1f
                avatarCompact = 0f
            } else {
                val t = (-pagePos).coerceIn(0f, 1f)
                val overX = if (pagePos < -1f) (-1f - pagePos) * w else 0f
                val targetSize: Float
                val targetCenterX: Float
                val targetCenterY: Float
                if (conversation) {
                    val chatBox = avatarBoxFor(w, h, 0f, 1f)
                    val chatSize = chatBox[0].toFloat()
                    val chatCenterX = chatBox[2] + chatSize / 2f
                    val chatCenterY = chatBox[1] + chatSize / 2f
                    targetSize = museSize + (chatSize - museSize) * t
                    targetCenterX = museCenterX + (chatCenterX - museCenterX) * t
                    targetCenterY = museCenterY + (chatCenterY - museCenterY) * t
                } else {
                    targetSize = museSize
                    targetCenterX = museCenterX
                    targetCenterY = museCenterY
                }
                scale = targetSize / laidSize
                tx = overX + targetCenterX - laidCenterX
                ty = targetCenterY - laidCenterY
                alpha = if (chatAvatarVisibleAtRest) 1f else (1f - t).coerceIn(0f, 1f)
                avatarCompact = if (conversation) t else 0f
            }
            for (view in listOf<View>(avatar, avatarVideo)) {
                view.scaleX = scale
                view.scaleY = scale
                view.translationX = tx
                view.translationY = ty
                view.alpha = alpha
            }
            if (avatar.compact != avatarCompact) {
                val wasCompact = avatar.compact > 0f
                avatar.compact = avatarCompact
                if (!avatar.videoPlaying || avatarCompact > 0f || wasCompact) avatar.invalidate()
            }
        }

        if (hasMuseCanvasOverlays() || latest.visibility == View.VISIBLE) invalidate()
    }

    private fun finishHorizontalTransition(targetSlot: Int) {
        stopPageSpring()
        pageDragging = false
        caughtMidFlight = false
        dragAxis = DragAxis.NONE
        setTransitionHardwareLayers(false)

        val targetPage = PageSwipePhysics.pageForSlot(targetSlot)
        page = targetPage
        pagePos = targetSlot.toFloat()
        readerOpen = page == -1
        contentDescription = museContentDescription()
        if (page != -1) { chatAuto = false; removeCallbacks(chatClose) }

        scroll.translationX = 0f
        clearHistory.translationX = 0f
        latest.translationX = 0f
        caption.translationX = 0f; caption.alpha = 1f
        captionLabel.translationX = 0f; captionLabel.alpha = 1f
        hint.translationX = 0f; hint.alpha = 1f
        hint.visibility = if (shouldShowVoiceHint()) View.VISIBLE else View.GONE
        if (summaryPanelReady) summaryPanel.translationX = 0f

        scroll.visibility = if (readerOpen && conversation) View.VISIBLE else if (conversation) View.INVISIBLE else View.GONE
        caption.visibility = if (page != 0 || caption.text.isBlank()) View.INVISIBLE else View.VISIBLE
        captionLabel.visibility = caption.visibility
        if (summaryPanelReady && summaryPanel.parent != null) {
            summaryPanel.visibility = if (page == 4) View.VISIBLE else View.INVISIBLE
            summaryPanel.setPageActive(page == 4)
        }
        optionsBox.visibility = if (page == 0 && optionsBox.childCount > 0) View.VISIBLE else View.GONE
        avatar.visibility = if (page >= 1) View.INVISIBLE else View.VISIBLE
        avatarVideo.visibility = if (!avatarHasClip) View.GONE else if (page >= 1) View.INVISIBLE else View.VISIBLE

        avatarShown = page != -1 || !conversation || atBottom()
        val finalAlpha = if (avatarShown) 1f else 0f
        avatar.alpha = finalAlpha
        avatarVideo.alpha = finalAlpha

        val targetPush = if (page == 0 && caption.text.isNotBlank()) 1f else 0f
        val targetCompact = if (readerOpen && conversation) 1f else 0f
        if (push != targetPush || compact != targetCompact) {
            push = targetPush
            compact = targetCompact
            avatarTransformPendingReset = true
            requestLayout()
        } else {
            avatarTransformPendingReset = false
            for (view in listOf<View>(avatar, avatarVideo)) {
                view.scaleX = 1f; view.scaleY = 1f
                view.translationX = 0f; view.translationY = 0f
            }
            avatar.compact = compact
        }
        updateLatestButton()
        invalidate()
    }

    private fun cancelHorizontalTransition() {
        val wasActive = pageDragging || pageSpringRunning || hardwareLayersActive || avatarTransformPendingReset
        stopPageSpring()
        recycleVelocityTracker()
        pageDragging = false
        caughtMidFlight = false
        dragAxis = DragAxis.NONE
        avatarTransformPendingReset = false
        setTransitionHardwareLayers(false)
        if (!wasActive) return
        scroll.translationX = 0f
        clearHistory.translationX = 0f
        latest.translationX = 0f
        caption.translationX = 0f; caption.alpha = 1f
        captionLabel.translationX = 0f; captionLabel.alpha = 1f
        hint.translationX = 0f; hint.alpha = 1f
        if (summaryPanelReady) summaryPanel.translationX = 0f
        for (view in listOf<View>(avatar, avatarVideo)) {
            view.scaleX = 1f; view.scaleY = 1f
            view.translationX = 0f; view.translationY = 0f
        }
    }

    private fun setPage(next: Int) {
        val target = next.coerceIn(-1, 4) // -1 conversation, 0 the Muse, 1 toys, 2 settings, 3 voice notes, 4 today's briefing
        if (!simple) return
        if (page == target && !pageDragging && !pageSpringRunning) return
        cancelHorizontalTransition()
        page = target
        pagePos = PageSwipePhysics.slotForPage(target)?.toFloat() ?: 0f
        // This page has no back arrow and no hold menu: say what is here instead.
        contentDescription = museContentDescription()
        readerOpen = page == -1
        if (tray.parent != null) { removeCallbacks(trayTimeout); tray.shown = 0f; tray.visibility = View.GONE }
        scroll.visibility = if (readerOpen && conversation) View.VISIBLE else if (conversation) View.INVISIBLE else View.GONE
        caption.visibility = if (page != 0 || caption.text.isBlank()) View.INVISIBLE else View.VISIBLE
        captionLabel.visibility = caption.visibility
        hint.visibility = if (shouldShowVoiceHint()) View.VISIBLE else View.GONE
        setPush(if (caption.visibility == View.VISIBLE) 1f else 0f)
        resizeCharacter(readerOpen && conversation)
        clearHistory.visibility = if (hasHistoryNow && readerOpen) View.VISIBLE else View.INVISIBLE
        if (page == 1) {
            if (toys.parent == null) addView(toys, indexOfChild(volume))
            toys.setPicture(avatar.stillBitmap())
            toys.visibility = View.VISIBLE; rise(toys)
        } else if (toys.parent != null) toys.visibility = View.GONE
        if (page == 2) {
            if (settingsPanel.parent == null) addView(settingsPanel, indexOfChild(volume))
            settingsPanel.start(); settingsPanel.scrollToTop(); settingsPanel.visibility = View.VISIBLE; rise(settingsPanel)
        } else if (settingsPanel.parent != null) settingsPanel.visibility = View.GONE
        if (page == 3) {
            if (voiceNotes.parent == null) addView(voiceNotes, indexOfChild(volume))
            voiceNotes.picture = avatar.stillBitmap(); voiceNotes.visibility = View.VISIBLE; rise(voiceNotes)
        } else if (voiceNotes.parent != null) voiceNotes.visibility = View.GONE
        if (page == 4) {
            ensureSummaryPanel()
            summaryPanel.scrollToTop(); summaryPanel.visibility = View.VISIBLE; summaryPanel.setPageActive(true)
        } else if (summaryPanelReady && summaryPanel.parent != null) {
            summaryPanel.visibility = View.INVISIBLE; summaryPanel.setPageActive(false)
        }
        optionsBox.visibility = if (page == 0 && optionsBox.childCount > 0) View.VISIBLE else View.GONE
        avatar.visibility = if (page >= 1) View.INVISIBLE else View.VISIBLE
        avatarVideo.visibility = if (!avatarHasClip) View.GONE else if (page >= 1) View.INVISIBLE else View.VISIBLE
        if (page != -1) { chatAuto = false; removeCallbacks(chatClose) }
        for (view in listOf<View>(avatar, avatarVideo)) { view.animate().cancel(); view.alpha = 1f }
        avatarShown = true
        if (readerOpen) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
        requestLayout(); invalidate()
        updateLatestButton()
    }
    private val pageGesture = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onFling(start: MotionEvent?, end: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (!simple || start == null || page != 0) return false
            val dx = end.x - start.x; val dy = end.y - start.y
            val trayOpen = tray.parent != null && tray.visibility == View.VISIBLE
            // Swipe up from the lower half for the controls, down to put them away or open chat.
            if (kotlin.math.abs(dy) < dp(60) || kotlin.math.abs(dy) < 1.5f * kotlin.math.abs(dx)) return false
            if (dy < 0 && start.y > height * .45f && !hasOptions) { openTray(); return true }
            if (dy > 0) {
                if (hasOptions) { hideOptions(); return true }
                if (trayOpen) { closeTray(); return true }
                // Swipe down from the top for the conversation history, as on the Charm.
                chatAuto = false; animateHorizontalTo(-1, initialVelocity = -2.0f); return true
            }
            return false
        }
    })

    // Flip tumble, timed from the Charm clip at 0.08 s steps: upside down, the Muse hangs for about
    // 1.4 s, tips over (0.65 s), squashes and settles (0.45 s), lies there (0.9 s), then rolls up onto
    // its feet (0.75 s) with the screen turning too. The Charm lies face down in 3D; an avatar is flat
    // video, so this is the same picture turned and squashed.
    private var inverted = false
    private var wantInverted = false
    private var tumbleStart = 0L
    private var tumbleSide = 1f
    private val body = floatArrayOf(-.3f, -.35f, .3f, .37f) // the Muse inside its square, from the centre, as fractions
    val upsideDown get() = inverted
    /** Told how the device is held. A change makes the Muse tumble to match. */
    fun orient(upsideDown: Boolean) {
        wantInverted = upsideDown
        if (tumbleStart != 0L || upsideDown == inverted || locked) return
        if (!simple) { if (inverted) turnOver(false); return }
        if (page != 0 || pageDragging || pageSpringRunning || push > .01f || working || hasOptions || !isShown) { turnOver(upsideDown); return }
        closeTray()
        measureBody()
        tumbleSide = if (android.os.SystemClock.uptimeMillis() % 2 == 0L) 1f else -1f
        tumbleStart = android.os.SystemClock.uptimeMillis()
        tumbleHit = false
        postOnAnimation(tumbleFrame)
    }
    /** Test hook: act as if the device had been turned over. */
    fun tumble() = orient(!inverted)
    private fun turnOver(value: Boolean) {
        inverted = value
        rotation = if (value) 180f else 0f
        pose(0f, 0f, 0f, 1f, 1f)
    }
    private fun pose(turn: Float, dx: Float, dy: Float, sx: Float, sy: Float) {
        for (view in listOf<View>(avatarVideo, avatar)) {
            view.animate().cancel()
            view.rotation = turn; view.translationX = dx; view.translationY = dy; view.scaleX = sx; view.scaleY = sy
        }
    }
    private fun measureBody() {
        val grid = 96
        val frame = try { if (avatarVideo.isAvailable) avatarVideo.getBitmap(grid, grid) else null } catch (_: Exception) { null } ?: return
        val pixels = IntArray(grid * grid)
        frame.getPixels(pixels, 0, grid, 0, 0, grid, grid)
        frame.recycle()
        var l = grid; var t = grid; var r = -1; var b = -1
        for (y in 0 until grid) for (x in 0 until grid) {
            val c = pixels[y * grid + x]
            if (Color.red(c) + Color.green(c) + Color.blue(c) > 84) { if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y }
        }
        if (r - l < grid / 6 || b - t < grid / 6) return
        body[0] = l / grid.toFloat() - .5f; body[1] = t / grid.toFloat() - .5f
        body[2] = (r + 1) / grid.toFloat() - .5f; body[3] = (b + 1) / grid.toFloat() - .5f
    }
    /** Distance the square's centre sits below `floor` so the turned Muse rests on it. */
    private fun rest(turn: Float, sx: Float, sy: Float, size: Float): Float {
        val a = Math.toRadians(turn.toDouble()); val sin = Math.sin(a).toFloat(); val cos = Math.cos(a).toFloat()
        var top = Float.MAX_VALUE
        for (i in 0..3) {
            val x = body[if (i % 2 == 0) 0 else 2] * size * sx; val y = body[if (i < 2) 1 else 3] * size * sy
            top = min(top, x * sin + y * cos)
        }
        return -top
    }
    private var tumbleHit = false
    private val tumbleFrame = object : Runnable {
        override fun run() {
            if (tumbleStart == 0L) return
            val hang = 1400f; val fall = 650f; val land = 450f; val lie = 900f; val up = 750f
            val t = (android.os.SystemClock.uptimeMillis() - tumbleStart).toFloat()
            val size = avatarVideo.width.toFloat()
            val centre = avatarVideo.top + size / 2f
            val edge = dp(10).toFloat()                      // the new bottom of the screen
            val feet = centre - body[3] * size               // where its feet stand once it is up again
            val side = tumbleSide
            fun smooth(v: Float) = v * v * (3 - 2 * v)
            val sag = -size * .03f
            val mid = (body[1] + body[3]) / 2f               // lying down, keep it centred across the screen
            if (t < hang) {
                if (wantInverted == inverted) {              // turned back before it let go
                    tumbleStart = 0L
                    for (view in listOf<View>(avatarVideo, avatar)) view.animate().rotation(0f).translationX(0f).translationY(0f)
                        .scaleX(1f).scaleY(1f).setDuration(MuseTheme.Motion.EXIT.toLong()).start()
                    return
                }
                val settle = 1f - Math.exp(-t / 180.0).toFloat()
                val swing = Math.exp(-t / 380.0).toFloat() * Math.sin(t / 75.0).toFloat()
                val tip = ((t - (hang - 260f)) / 260f).coerceIn(0f, 1f)
                pose(side * (4.5f * swing + 6f * tip * tip), 0f, sag * settle + size * .012f * swing, 1f - .02f * settle, 1f + .04f * settle)
            } else if (t < hang + fall) {
                val u = (t - hang) / fall
                val turn = side * (6f + 84f * smooth((u / .78f).coerceAtMost(1f)))
                val target = edge + rest(side * 90f, 1f, 1f, size) - centre
                pose(turn, side * size * mid * u, sag + (target - sag) * u * u, 1f - .02f * (1 - u), 1f + .04f * (1 - u))
            } else if (t < hang + fall + land + lie) {
                if (!tumbleHit) { tumbleHit = true; MuseTheme.haptic(this@MuseScreen, MuseTheme.Haptic.WARN) }
                val v = (t - hang - fall) / land
                val ring = Math.exp(-4.0 * v).toFloat() * Math.sin(v * 9.4).toFloat()
                val breath = if (v > 1f) .012f * Math.sin((v - 1f) * 3.0).toFloat() else 0f
                val flat = 1f - .10f * (1f - Math.exp(-6.0 * v).toFloat()) - .15f * ring + breath
                val wide = 1f + (1f - flat) * .6f
                val turn = side * (90f + 7f * ring)
                pose(turn, side * size * mid, edge + rest(turn, flat, wide, size) - centre, flat, wide)
            } else if (t < hang + fall + land + lie + up) {
                val w = (t - hang - fall - land - lie) / up
                val crouch = (w / .2f).coerceAtMost(1f)
                val r = ((w - .2f) / .8f).coerceIn(0f, 1f)
                val back = smooth(r) + .035f * Math.sin(Math.PI * ((r - .6f) / .4f).coerceIn(0f, 1f)).toFloat()   // runs a little past, then back
                val turn = side * (90f - 4f * crouch + 94f * back)
                val flat = .90f - .06f * crouch + .16f * smooth(r)
                val wide = 1.06f + .03f * crouch - .09f * smooth(r) + .05f * Math.sin(Math.PI * r).toFloat()
                val floor = edge + (feet - edge) * smooth(r)
                pose(turn, side * size * mid * (1f - smooth(r)), floor + rest(turn, flat, wide, size) - centre, flat, wide)
            } else {
                tumbleStart = 0L
                turnOver(!inverted)
                if (wantInverted != inverted) postDelayed({ orient(wantInverted) }, 400)
                return
            }
            postOnAnimation(this)
        }
    }
    // Plugged in: lightning cracks out from the Muse for a moment, then a battery pill sits over its
    // lower body for a few seconds. Drawn over the avatar, so any picture works.
    private var boltStart = 0L
    private var pillUntil = 0L
    private var boltSeed = 0L
    private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val boltPath = Path()
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MuseTheme.ink; typeface = MuseTheme.sans }
    /** Points around the Muse's outline in screen coordinates, traced from the current frame. */
    private var outline = FloatArray(0)
    private fun traceOutline() {
        val rays = 56
        val points = FloatArray(rays * 2)
        val cx = avatarVideo.left + avatarVideo.width / 2f; val cy = avatarVideo.top + avatarVideo.height / 2f
        val grid = 120
        val frame = try { if (avatarVideo.isAvailable) avatarVideo.getBitmap(grid, grid) else null } catch (_: Exception) { null }
        val pixels = IntArray(grid * grid)
        frame?.getPixels(pixels, 0, grid, 0, 0, grid, grid)
        fun solid(x: Int, y: Int): Boolean {
            if (frame == null || x !in 0 until grid || y !in 0 until grid) return false
            val c = pixels[y * grid + x]
            return Color.red(c) + Color.green(c) + Color.blue(c) > 84      // anything that is not the black backdrop
        }
        for (ray in 0 until rays) {
            val angle = ray * 6.2832 / rays
            val dx = Math.cos(angle); val dy = Math.sin(angle)
            // Walk in from outside the picture until the Muse is met.
            var reach = grid * .72
            if (frame != null) {
                var d = grid * .72
                while (d > 2 && !solid((grid / 2 + dx * d).toInt(), (grid / 2 + dy * d).toInt())) d -= 1.0
                reach = d
            } else reach = grid * .36
            val scaleX = avatarVideo.width / grid.toFloat(); val scaleY = avatarVideo.height / grid.toFloat()
            points[ray * 2] = (cx + dx * reach * scaleX).toFloat().coerceIn(dp(4).toFloat(), width - dp(4).toFloat())
            points[ray * 2 + 1] = (cy + dy * reach * scaleY).toFloat().coerceIn(dp(4).toFloat(), height - dp(4).toFloat())
        }
        frame?.recycle()
        outline = points
    }

    fun celebrate() {
        if (!simple || page != 0 || !isLaidOut) return
        closeTray()
        val now = android.os.SystemClock.uptimeMillis()
        traceOutline()
        boltStart = now; pillUntil = now + 4200
        MuseTheme.haptic(this, MuseTheme.Haptic.WARN)
        invalidate()
    }
    private fun bolt(canvas: Canvas, random: java.util.Random, x0: Float, y0: Float, x1: Float, y1: Float, width: Float, alpha: Int, forks: Int) {
        boltPath.rewind(); boltPath.moveTo(x0, y0)
        val steps = 9
        var px = x0; var py = y0
        val nx = -(y1 - y0); val ny = x1 - x0
        val length = kotlin.math.hypot(x1 - x0, y1 - y0).coerceAtLeast(1f)
        for (step in 1..steps) {
            val f = step / steps.toFloat()
            val jitter = (random.nextFloat() - .5f) * length * .16f * (1f - f * .4f)
            px = x0 + (x1 - x0) * f + nx / length * jitter; py = y0 + (y1 - y0) * f + ny / length * jitter
            boltPath.lineTo(px, py)
            if (forks > 0 && step in 3..7 && random.nextFloat() < .34f) {
                val angle = Math.atan2((y1 - y0).toDouble(), (x1 - x0).toDouble()) + (random.nextFloat() - .5f) * 1.5
                val reach = length * (.18f + random.nextFloat() * .22f)
                val fx = px + (Math.cos(angle) * reach).toFloat(); val fy = py + (Math.sin(angle) * reach).toFloat()
                val saved = Path(boltPath)
                bolt(canvas, random, px, py, fx, fy, width * .55f, alpha * 7 / 10, forks - 1)
                boltPath.set(saved)
            }
        }
        boltPaint.strokeWidth = width * 4.2f; boltPaint.color = Color.argb(alpha * 28 / 100, 60, 130, 255); canvas.drawPath(boltPath, boltPaint)   // glow
        boltPaint.strokeWidth = width * 1.9f; boltPaint.color = Color.argb(alpha * 75 / 100, 110, 175, 255); canvas.drawPath(boltPath, boltPaint)
        boltPaint.strokeWidth = width; boltPaint.color = Color.argb(alpha, 225, 240, 255); canvas.drawPath(boltPath, boltPaint)                    // core
    }
    private fun drawCharge(canvas: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        val t = (now - boltStart) / 950f
        if (boltStart != 0L && t < 1f) {
            // The charge follows the Muse's outline: a glowing edge, arcs along it, short sparks off it.
            // Nothing is drawn across the rest of the screen.
            if (now - boltSeed > 55) boltSeed = now
            val random = java.util.Random(boltSeed)
            val strength = (255 * (if (t < .1f) t / .1f else if (t > .55f) (1f - t) / .45f else 1f)).toInt().coerceIn(0, 255)
            val count = outline.size / 2
            if (count >= 8) {
                val cx = avatarVideo.left + avatarVideo.width / 2f; val cy = avatarVideo.top + avatarVideo.height / 2f
                boltPaint.blendMode = BlendMode.SCREEN
                // The glowing edge.
                boltPath.rewind()
                for (k in 0..count) { val x = outline[(k % count) * 2]; val y = outline[(k % count) * 2 + 1]; if (k == 0) boltPath.moveTo(x, y) else boltPath.lineTo(x, y) }
                boltPaint.strokeWidth = dp(16).toFloat(); boltPaint.color = Color.argb(strength * 22 / 100, 50, 120, 255); canvas.drawPath(boltPath, boltPaint)
                boltPaint.strokeWidth = dp(7).toFloat(); boltPaint.color = Color.argb(strength * 40 / 100, 90, 160, 255); canvas.drawPath(boltPath, boltPaint)
                // Arcs along the edge, a little outside it, jagged and re-formed every few frames.
                repeat(4) { arc ->
                    val from = (random.nextInt(count) + (t * count * (if (arc % 2 == 0) 1.6f else -1.3f)).toInt()).mod(count)
                    val span = count / 5 + random.nextInt(count / 4)
                    boltPath.rewind()
                    for (k in 0..span) {
                        val at = (from + k) % count
                        val ox = outline[at * 2] - cx; val oy = outline[at * 2 + 1] - cy
                        val len = kotlin.math.hypot(ox, oy).coerceAtLeast(1f)
                        val lift = dp(4) + random.nextFloat() * dp(16)
                        val x = outline[at * 2] + ox / len * lift + (random.nextFloat() - .5f) * dp(8)
                        val y = outline[at * 2 + 1] + oy / len * lift + (random.nextFloat() - .5f) * dp(8)
                        if (k == 0) boltPath.moveTo(x, y) else boltPath.lineTo(x, y)
                    }
                    boltPaint.strokeWidth = dp(9).toFloat(); boltPaint.color = Color.argb(strength * 30 / 100, 60, 130, 255); canvas.drawPath(boltPath, boltPaint)
                    boltPaint.strokeWidth = dp(4).toFloat(); boltPaint.color = Color.argb(strength * 75 / 100, 110, 175, 255); canvas.drawPath(boltPath, boltPaint)
                    boltPaint.strokeWidth = dp(2).toFloat(); boltPaint.color = Color.argb(strength, 228, 242, 255); canvas.drawPath(boltPath, boltPaint)
                }
                // Sparks a short way off the edge.
                repeat(if (t < .65f) 9 else 5) {
                    val at = random.nextInt(count)
                    val ox = outline[at * 2] - cx; val oy = outline[at * 2 + 1] - cy
                    val len = kotlin.math.hypot(ox, oy).coerceAtLeast(1f)
                    val jump = dp(22) + random.nextFloat() * dp(46)
                    val swing = (random.nextFloat() - .5f) * .9f
                    val ux = ox / len * kotlin.math.cos(swing) - oy / len * kotlin.math.sin(swing)
                    val uy = ox / len * kotlin.math.sin(swing) + oy / len * kotlin.math.cos(swing)
                    bolt(canvas, random, outline[at * 2], outline[at * 2 + 1], outline[at * 2] + ux * jump, outline[at * 2 + 1] + uy * jump,
                        dp(2).toFloat() + random.nextFloat() * dp(1), strength, 1)
                }
            }
            postInvalidateOnAnimation()
        }
        if (now < pillUntil) {
            val shown = ((now - boltStart) / 260f).coerceIn(0f, 1f) * ((pillUntil - now) / 400f).coerceIn(0f, 1f)
            // Cached: the sticky battery broadcast is IPC, too costly on every frame.
            if (chargeLevel < 0 || now - chargeReadAt > 2000) {
                chargeLevel = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
                    ?.let { it.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, 0) * 100 / it.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1) } ?: 0
                chargeReadAt = now
            }
            val level = chargeLevel
            val label = "$level%"
            pillText.textSize = dp(22).toFloat(); pillText.alpha = (255 * shown).toInt()
            val textWidth = pillText.measureText(label)
            val w = dp(34) + dp(10) + textWidth + dp(28); val h = dp(44).toFloat()
            val left = (width - w) / 2f; val top = height * .76f
            pillPaint.color = Color.argb((190 * shown).toInt(), 12, 12, 16)
            canvas.drawRoundRect(left, top, left + w, top + h, h / 2, h / 2, pillPaint)
            val bx = left + dp(14); val by = top + h / 2 - dp(9)
            pillPaint.color = Color.argb((255 * shown).toInt(), 52, 211, 96)
            canvas.drawRoundRect(bx, by, bx + dp(32), by + dp(18), dp(5).toFloat(), dp(5).toFloat(), pillPaint)
            canvas.drawRoundRect(bx + dp(33), by + dp(5), bx + dp(36), by + dp(13), dp(1).toFloat(), dp(1).toFloat(), pillPaint)
            // The bolt inside the battery.
            pillPaint.color = Color.argb((255 * shown).toInt(), 12, 60, 28)
            boltPath.rewind(); boltPath.moveTo(bx + dp(18), by + dp(3)); boltPath.lineTo(bx + dp(11), by + dp(10)); boltPath.lineTo(bx + dp(16), by + dp(10))
            boltPath.lineTo(bx + dp(14), by + dp(15)); boltPath.lineTo(bx + dp(21), by + dp(8)); boltPath.lineTo(bx + dp(16), by + dp(8)); boltPath.close()
            canvas.drawPath(boltPath, pillPaint)
            canvas.drawText(label, left + dp(34) + dp(22), top + h / 2 + dp(8), pillText)
            postInvalidateOnAnimation()
        }
    }
    /** Screen back on: play the waking clip once. */
    fun wake() {
        if (!simple || page != 0) return
        AvatarSync.clip(context, "waking")?.let { avatarVideo.playOnce(it) }
    }
    /** depth runs 0.6 (far, small, slow) to 1.4 (near, large, fast). spin is the turn about the vertical axis. */
    /**
     * A heart in 3D around the finger. `around` places it on a ring about the touch point in
     * radians: 0 right, 90 in front, 270 behind. It faces outward and keeps turning as it rises,
     * so some show a side or the back.
     */
    private class Heart(val x: Float, val y: Float, val rise: Float, val size: Float, val born: Long,
                        val around: Float, val ring: Float, val orbit: Float, val pitch: Float, val roll: Float)
    private val heartCamera = android.graphics.Camera()
    private val heartMatrix = Matrix()
    private val hearts = ArrayList<Heart>()
    private var glowStart = 0L
    private var glowX = 0f
    private var glowY = 0f
    private val heartPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val heartPath = Path()
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    /** Glossy hearts in the Muse's colour, with a soft glow, as on the Charm. */
    private fun pet(x: Float, y: Float) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastPet < 420) return
        lastPet = now
        MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
        for (view in listOf<View>(avatarVideo, avatar)) {
            if (tumbleStart != 0L) continue // mid tumble
            view.animate().cancel()
            view.animate().scaleX(1.05f).scaleY(.96f).translationY(dp(3).toFloat()).setDuration(MuseTheme.Motion.QUICK.toLong()).withEndAction {
                view.animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(MuseTheme.Motion.SLOW.toLong())
                    .setInterpolator(android.view.animation.OvershootInterpolator(3f)).start()
            }.start()
        }
        // Timed from the Charm clip (0.05 s steps, taps at 1.1 s and 3.4 s). The hearts gather round the
        // touch point, biggest nearest, one or two out over the Muse. Each swells from small over a fifth
        // of a second, a little after the one before, then drifts out and fades inside a second.
        val count = 7 + (now % 2).toInt()
        val turn = Math.random().toFloat() * 6.28f
        repeat(count) { index ->
            val far = index >= count - 2                          // the "not only around the touch" ones
            val around = turn + index * 6.28f / (count - 2) + (Math.random().toFloat() - .5f) * .7f
            val distance = min(width, height) * (if (far) .24f + Math.random().toFloat() * .12f else .09f + Math.random().toFloat() * .10f)
            val size = if (far) dp(15) + Math.random().toFloat() * dp(6) else dp(22) + Math.random().toFloat() * dp(11)
            hearts += Heart(x, y, distance, size, now + (Math.random() * 170).toLong(), around, distance,
                (Math.random().toFloat() - .5f) * 96f, (Math.random().toFloat() - .5f) * 50f, (Math.random().toFloat() - .5f) * 80f)
        }
        glowX = x; glowY = y
        glowStart = now
        invalidate()
    }
    private fun drawHearts(canvas: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        val vivid = themeAccentBright
        // Hearts take a soft, pale tint of the Muse's colour.
        val accent = MuseTheme.pale(vivid, .38f)
        val glow = (now - glowStart) / 900f
        if (glowStart != 0L && glow < 1f) {
            val cx = if (glowX == 0f) width / 2f else glowX; val cy = if (glowY == 0f) avatar.top + avatar.height * .5f else glowY
            val radius = min(width, avatar.width) * .33f
            val strength = (if (glow < .2f) glow / .2f else 1f - (glow - .2f) / .8f).coerceIn(0f, 1f)
            // A soft light on the Muse where it was touched.
            glowPaint.shader = RadialGradient(cx, cy, radius, intArrayOf(Color.argb((125 * strength).toInt(), Color.red(vivid), Color.green(vivid), Color.blue(vivid)),
                Color.argb((70 * strength).toInt(), Color.red(vivid), Color.green(vivid), Color.blue(vivid)), Color.TRANSPARENT), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
            glowPaint.blendMode = BlendMode.SCREEN
            canvas.drawCircle(cx, cy, radius, glowPaint)
        }
        val it = hearts.iterator()
        while (it.hasNext()) {
            val heart = it.next()
            val t = (now - heart.born) / 1050f
            if (t < 0f) continue
            if (t >= 1f) { it.remove(); continue }
            val ease = 1f - (1f - t) * (1f - t)
            // Swells from small, holds, then eases off as it fades.
            val swell = (t / .22f).coerceIn(0f, 1f)
            val grow = (.3f + .7f * (1f - (1f - swell) * (1f - swell))) * (if (t > .6f) 1f - (t - .6f) * .5f else 1f)
            val scale = heart.size * grow
            if (scale < 1f) continue // nothing to draw yet, and a zero-size gradient is not allowed
            val out = 1f + .42f * ease                             // easing outward from the touch
            val x = heart.x + kotlin.math.cos(heart.around) * heart.ring * out
            val y = heart.y + kotlin.math.sin(heart.around) * heart.rise * out
            val yaw = heart.orbit                                  // each one turned its own way, and it stays so
            val back = false
            val depth = 0f
            val alpha = (235 * (if (t > .62f) (1f - t) / .38f else 1f) * (.35f + .65f * swell)).toInt().coerceIn(0, 255)
            fun mix(c: Int, to: Int, f: Float) = Color.argb(alpha, (Color.red(c) + (Color.red(to) - Color.red(c)) * f).toInt(),
                (Color.green(c) + (Color.green(to) - Color.green(c)) * f).toInt(), (Color.blue(c) + (Color.blue(to) - Color.blue(c)) * f).toInt())
            fun outline(k: Float) {
                heartPath.rewind()
                heartPath.moveTo(x, y + k * .92f)
                heartPath.cubicTo(x - k * 1.75f, y + k * .05f, x - k * 1.0f, y - k * 1.45f, x, y - k * .5f)
                heartPath.cubicTo(x + k * 1.0f, y - k * 1.45f, x + k * 1.75f, y + k * .05f, x, y + k * .92f)
                heartPath.close()
            }
            fun face(shift: Float) {
                heartCamera.save()
                heartCamera.rotateZ(-heart.roll); heartCamera.rotateX(heart.pitch); heartCamera.rotateY(yaw)
                heartCamera.getMatrix(heartMatrix); heartCamera.restore()
                heartMatrix.preTranslate(-x, -y); heartMatrix.postTranslate(x + shift, y)
                canvas.concat(heartMatrix)
            }
            // The heart's edge, seen when it is turned. Slices behind the face.
            val edge = kotlin.math.sin(Math.toRadians(yaw.toDouble())).toFloat() * scale * .34f * (if (back) -1f else 1f)
            heartPaint.shader = null
            for (slice in 6 downTo 1) {
                canvas.save(); face(-edge * slice / 6f)
                heartPaint.color = mix(accent, Color.BLACK, .30f + .05f * slice)
                outline(scale); canvas.drawPath(heartPath, heartPaint)
                canvas.restore()
            }
            canvas.save(); face(0f)
            if (back) {
                // Seen from behind: the same balloon, in its own shade.
                heartPaint.color = Color.WHITE
                heartPaint.shader = RadialGradient(x + scale * .3f, y - scale * .3f, scale * 2.2f,
                    intArrayOf(mix(accent, Color.BLACK, .18f), mix(accent, Color.BLACK, .42f), mix(accent, Color.BLACK, .62f)), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
                outline(scale); canvas.drawPath(heartPath, heartPaint)
            } else {
                heartPaint.color = Color.WHITE
                heartPaint.shader = RadialGradient(x - scale * .5f, y - scale * .62f, scale * 2.25f,
                    intArrayOf(mix(accent, Color.WHITE, .62f), mix(accent, Color.WHITE, .12f), mix(accent, Color.BLACK, .28f), mix(accent, Color.BLACK, .55f)),
                    floatArrayOf(0f, .34f, .72f, 1f), Shader.TileMode.CLAMP)
                outline(scale); canvas.drawPath(heartPath, heartPaint)
                // Light bouncing back up from below, which is what makes a round shape read as round.
                heartPaint.shader = RadialGradient(x + scale * .35f, y + scale * .62f, scale * .85f,
                    intArrayOf(Color.argb(alpha * 45 / 100, 255, 255, 255), Color.TRANSPARENT), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
                canvas.save(); canvas.clipPath(heartPath); canvas.drawCircle(x + scale * .35f, y + scale * .62f, scale * .85f, heartPaint); canvas.restore()
                // Sheen on the left lobe, and a small sharp glint.
                heartPaint.shader = null; heartPaint.color = Color.argb(alpha * 70 / 100, 255, 255, 255)
                canvas.save(); canvas.rotate(-35f, x - scale * .62f, y - scale * .55f)
                canvas.drawOval(x - scale * 1.0f, y - scale * .74f, x - scale * .26f, y - scale * .36f, heartPaint)
                canvas.restore()
                heartPaint.color = Color.argb(alpha, 255, 255, 255)
                canvas.drawCircle(x + scale * .56f, y - scale * .62f, scale * .09f, heartPaint)
            }
            heartPaint.shader = null
            canvas.restore()
        }
        if (hearts.isNotEmpty() || (glowStart != 0L && glow < 1f)) postInvalidateOnAnimation()
    }

    // The controls that rise from the bottom on a swipe up.
    private val tray by lazy { ControlTray(context).also { tray ->
        tray.accent = themeAccentBright
        tray.soundOn = { isSoundOn() }
        tray.onDismiss = { closeTray() }
        trayActions = mapOf<String, () -> Unit>(
            "camera" to { closeTray(); onCamera() }, "notes" to { closeTray(); setPage(3) }, "chat" to { closeTray(); setPage(-1) },
            "spaces" to { closeTray(); onSpaces() }, "toys" to { closeTray(); setPage(1) }, "settings" to { closeTray(); setPage(2) })
        fillTray(tray)
    } }
    private var trayActions = emptyMap<String, () -> Unit>()
    /** The buttons the owner left on in Settings > Display > Tray buttons, in their order; read again each time the tray opens. */
    private fun fillTray(tray: ControlTray) {
        val prefs = context.getSharedPreferences("gadget_ui", Context.MODE_PRIVATE)
        val hidden = prefs.getStringSet("tray_hidden", emptySet()).orEmpty()
        val order = TrayItems.order(prefs.getString("tray_order", null))
        tray.items = TrayItems.shown(hidden, order).map { ControlTray.Item(it, trayActions.getValue(it)) }
    }
    private var trayAnimator: ValueAnimator? = null
    private val trayTimeout = Runnable { closeTray() }
    private fun animateTray(target: Float) {
        trayAnimator?.cancel()
        trayAnimator = ValueAnimator.ofFloat(tray.shown, target).apply {
            duration = if (target > 0f) 340 else 200
            interpolator = DecelerateInterpolator()
            addUpdateListener { tray.shown = it.animatedValue as Float; if (tray.shown <= 0f && target == 0f) tray.visibility = View.GONE }
            start()
        }
    }
    fun openNotes() = setPage(3)
    fun openTray() {
        if (!simple || page != 0 || pageDragging || pageSpringRunning) return
        fillTray(tray); tray.invalidate()
        if (tray.parent == null) { addView(tray, indexOfChild(volume)); requestLayout() }
        tray.visibility = View.VISIBLE
        animateTray(1f)
        MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
        removeCallbacks(trayTimeout); postDelayed(trayTimeout, 8000)
    }
    fun closeTray() {
        removeCallbacks(trayTimeout)
        if (tray.parent == null || tray.shown <= 0f) return
        animateTray(0f)
    }
    fun invalidateAvatar(){avatar.invalidate()}
    // True black, so the clip's own backdrop leaves no visible edge.
    private val background = MuseTheme.background
    private val cream = MuseTheme.ink
    private val muted = MuseTheme.inkMuted
    private var themeAccent = MuseTheme.accent(context)
    private var themeAccentBright = MuseTheme.accentBright(context)
    private fun readTheme() { themeAccent = MuseTheme.accent(context); themeAccentBright = MuseTheme.accentBright(context) }
    private val orange get() = themeAccentBright
    private val preferences = context.getSharedPreferences("gadget_ui", Context.MODE_PRIVATE)
    private val transcriptFade = Paint()
    private val latestFade = Paint()
    private var compact = 0f
    private var conversation = false
    private var readingText: String? = null
    private var readingOffset = 0
    private var readingPaused = false
    private var followingLatest = true

    internal fun scrollConversation(direction: Int, move: Boolean): Boolean {
        if (overlay != null) {
            if (move) {
                when (val current = overlay) {
                    is ThemePicker -> current.stepTheme(direction)
                    is SettingsPanel -> current.smoothScrollListBy(direction * dp(54))
                    is ScrollView -> current.smoothScrollBy(0, direction * dp(54))
                }
            }
            return true
        }
        if (page == 2 && settingsPanel.parent != null) {
            if (move) settingsPanel.smoothScrollListBy(direction * dp(54))
            return true
        }
        if (page == 4 && summaryPanelReady && summaryPanel.parent != null) {
            if (move) summaryPanel.smoothScrollListBy(direction * dp(54))
            return true
        }
        if (!conversation || !scroll.isShown) return false
        if (move) {
            scroll.requestFocus()
            readingPaused = true
            followingLatest = false
            applyingScroll = true
            scroll.scrollTo(0, (scroll.scrollY + direction * dp(48)).coerceIn(0,
                (message.height + scroll.paddingBottom - scroll.height).coerceAtLeast(0)))
            applyingScroll = false
            updateLatestButton()
        }
        return true // Consume both edges even at the first/last line; never focus a menu.
    }

    internal fun followSpeech(text: String, offset: Int) {
        if (readingText != text) {
            if (readingText?.let { text.startsWith(it) } != true) readingPaused = false
            readingText = text
        }
        readingOffset = offset
        followingLatest = false
        if (!readingPaused) scroll.post { scrollToSpeech() }
    }

    internal fun endSpeechFollow() { readingText = null; readingPaused = false; updateLatestButton() }

    private fun scrollToSpeech() {
        val spoken = readingText ?: return
        if (readingPaused || !conversation) return
        val start = message.text.toString().lastIndexOf(spoken)
        if (start < 0) return
        val layout = message.layout ?: return
        val line = layout.getLineForOffset((start + readingOffset).coerceIn(0, message.length()))
        val top = layout.getLineTop(line)
        applyingScroll = true
        scroll.scrollTo(0, (top - dp(36)).coerceIn(0,
            (message.height + scroll.paddingBottom - scroll.height).coerceAtLeast(0)))
        applyingScroll = false
        updateLatestButton()
    }
    private var updatingTranscript = false
    private var applyingScroll = false
    private var transition: ValueAnimator? = null
    private val avatar = Character(context)
    // The paired Muse's own avatar, once synced.
    private val avatarVideo = AvatarVideo(context)
    private var avatarPhase = Phase.QUIET
    private var voiceIndicator: VoiceIndicator? = null
    private val controlsGesture = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onLongPress(event: MotionEvent) {
            if (pageDragging || pageSpringRunning) return
            if (listOf(avatar, clearHistory, latest).none {
                it.isShown && event.x in it.left.toFloat()..it.right.toFloat() &&
                    event.y in it.top.toFloat()..it.bottom.toFloat()
            }) onControls()
        }
    })
    // Not shown as a label, but still readable by accessibility and hardware tests.
    val status = text("NOT PAIRED", 11f, muted)
    // Pictures from Muse: a grid inside the bubble once in the conversation, and full screen for a
    // while when they arrive (tap to put them away).
    private val gridCache = object : android.util.LruCache<String, android.graphics.Bitmap>(10) {}
    private var chargeLevel = -1; private var chargeReadAt = 0L
    private fun decodePicture(file: java.io.File, target: Int): android.graphics.Bitmap? = runCatching {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1; while (bounds.outWidth / (sample * 2) >= target) sample *= 2
        android.graphics.BitmapFactory.decodeFile(file.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
    }.getOrNull()
    /** One picture whole, or numbered tiles two across, so the owner can say "option 2". */
    private fun pictureGrid(files: List<java.io.File>, width: Int): android.graphics.Bitmap? {
        val listed = if (files.size > 12) files.take(12) else files // render cap: bounded decode and grid height
        val key = width.toString() + listed.joinToString { it.name }
        gridCache.get(key)?.let { return it }
        val columns = if (listed.size == 1) 1 else 2; val gap = dp(6)
        val tile = (width - gap * (columns - 1)) / columns
        val pictures = listed.map { decodePicture(it, tile) }
        if (pictures.all { it == null } || width <= 0) return null
        val heights = pictures.map { p -> if (p == null) tile else if (columns == 1) (tile.toFloat() * p.height / p.width).toInt().coerceAtMost(tile * 2) else tile }
        val rows = (listed.size + columns - 1) / columns
        val rowHeight = if (columns == 1) heights[0] else tile
        val grid = runCatching { android.graphics.Bitmap.createBitmap(width, rows * rowHeight + gap * (rows - 1), android.graphics.Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
        val canvas = Canvas(grid); val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG); val clip = android.graphics.Path()
        pictures.forEachIndexed { index, p ->
            val left = (index % columns) * (tile + gap).toFloat(); val top = (index / columns) * (rowHeight + gap).toFloat()
            val box = RectF(left, top, left + tile, top + rowHeight)
            clip.rewind(); clip.addRoundRect(box, dp(14).toFloat(), dp(14).toFloat(), android.graphics.Path.Direction.CW)
            canvas.save(); canvas.clipPath(clip)
            paint.color = Color.rgb(246, 246, 250); canvas.drawRect(box, paint)
            if (p != null) { // centre-crop into the tile
                val scale = maxOf(box.width() / p.width, box.height() / p.height)
                val w = p.width * scale; val h = p.height * scale
                canvas.drawBitmap(p, null, RectF(box.centerX() - w / 2, box.centerY() - h / 2, box.centerX() + w / 2, box.centerY() + h / 2), paint)
            }
            canvas.restore()
            if (files.size > 1) {
                paint.color = Color.argb(200, 20, 20, 26); canvas.drawCircle(left + dp(17), top + dp(17), dp(11).toFloat(), paint)
                paint.color = Color.WHITE; paint.textSize = dp(13).toFloat(); paint.textAlign = Paint.Align.CENTER; paint.typeface = Typeface.DEFAULT_BOLD
                canvas.drawText((index + 1).toString(), left + dp(17), top + dp(17) + dp(5), paint)
            }
        }
        gridCache.put(key, grid)
        return grid
    }
    private val pictureView by lazy { android.widget.ImageView(context).apply {
        setBackgroundColor(Color.BLACK); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        setPadding(dp(10), dp(10), dp(10), dp(10)); visibility = View.GONE
        setOnClickListener { hidePictures() }
    } }
    private val hidePicturesLater = Runnable { hidePictures() }
    fun hidePictures() { removeCallbacks(hidePicturesLater); if (pictureView.parent != null) pictureView.visibility = View.GONE }
    fun showPictures(files: List<java.io.File>, durationMs: Long) {
        val grid = pictureGrid(files, width - dp(20)) ?: return
        if (pictureView.parent == null) { addView(pictureView, indexOfChild(volume)); pictureView.layout(0, 0, width, height) }
        pictureView.setImageBitmap(grid); pictureView.visibility = View.VISIBLE; pictureView.bringToFront()
        removeCallbacks(hidePicturesLater); postDelayed(hidePicturesLater, durationMs)
    }
    private val mediaDir get() = java.io.File(context.filesDir, "media")
    private val pictureMarker = Regex("""\[\[r1_images:([^\]]*)]]""")
    private val photoMarker = Regex("""\[\[r1_photo:([^\]]*)]]""")
    /** An owner photo in a white instant-photo frame, as the Charm shows it. */
    private fun polaroid(name: String, width: Int): android.graphics.Bitmap? {
        if (width <= 0) return null
        val key = "photo$width$name"
        gridCache.get(key)?.let { return it }
        val wide = (width * .8f).toInt(); val edge = dp(11); val foot = dp(40)
        val picture = decodePicture(java.io.File(mediaDir, name), wide) ?: return null
        val side = wide - edge * 2
        val tall = (side.toFloat() * picture.height / picture.width).toInt().coerceIn(side * 3 / 4, side * 4 / 3)
        val card = android.graphics.Bitmap.createBitmap(wide, edge + tall + foot, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = Canvas(card); val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.color = Color.rgb(250, 250, 252)
        canvas.drawRoundRect(0f, 0f, wide.toFloat(), card.height.toFloat(), dp(20).toFloat(), dp(20).toFloat(), paint)
        val box = RectF(edge.toFloat(), edge.toFloat(), (edge + side).toFloat(), (edge + tall).toFloat())
        val clip = Path().apply { addRoundRect(box, dp(11).toFloat(), dp(11).toFloat(), Path.Direction.CW) }
        canvas.save(); canvas.clipPath(clip)
        val scale = maxOf(box.width() / picture.width, box.height() / picture.height)
        val pw = picture.width * scale; val ph = picture.height * scale
        canvas.drawBitmap(picture, null, RectF(box.centerX() - pw / 2, box.centerY() - ph / 2, box.centerX() + pw / 2, box.centerY() + ph / 2), paint)
        canvas.restore(); picture.recycle()
        // A small handwritten squiggle, bottom right.
        paint.style = Paint.Style.STROKE; paint.strokeWidth = dp(2).toFloat() * 1.2f; paint.strokeCap = Paint.Cap.ROUND; paint.color = Color.rgb(40, 40, 48)
        val x = wide - edge - dp(34).toFloat(); val y = card.height - dp(13).toFloat()
        val mark = Path().apply { moveTo(x, y); cubicTo(x + dp(4), y - dp(20), x + dp(8), y - dp(20), x + dp(9), y); cubicTo(x + dp(12), y - dp(18), x + dp(16), y - dp(18), x + dp(17), y - dp(2)); cubicTo(x + dp(20), y - dp(12), x + dp(24), y - dp(12), x + dp(27), y - dp(4)) }
        canvas.drawPath(mark, paint)
        gridCache.put(key, card)
        return card
    }
    private val hotelMarker = Regex("""\[\[r1_hotels:([^\]]*)]]""")
    /** A hotel list like the web chat: source, place, dates, then picture, name, room, price. */
    private fun hotelCard(encoded: String, dark: Boolean, width: Int): android.graphics.Bitmap? {
        if (width <= 0) return null
        val key = "hotels" + dark + width + encoded.hashCode()
        gridCache.get(key)?.let { return it }
        val data = runCatching { org.json.JSONObject(String(android.util.Base64.decode(encoded, android.util.Base64.URL_SAFE))) }.getOrNull() ?: return null
        val rows = data.optJSONArray("rows") ?: return null
        val ink = if (dark) Color.rgb(244, 244, 248) else Color.rgb(34, 36, 48); val soft = if (dark) Color.rgb(160, 162, 176) else Color.rgb(104, 108, 124)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        fun style(size: Int, color: Int, bold: Boolean) { paint.textSize = dp(size).toFloat(); paint.color = color; paint.isFakeBoldText = bold; paint.textAlign = Paint.Align.LEFT }
        fun fit(text: String, room: Float) = android.text.TextUtils.ellipsize(text, android.text.TextPaint(paint), room, android.text.TextUtils.TruncateAt.END).toString()
        val thumb = dp(84); val gap = dp(12); val head = dp(74)
        val count = rows.length().coerceAtMost(8) // render cap: guards oversized rows kept by older history entries
        val card = runCatching { android.graphics.Bitmap.createBitmap(width, head + count * (thumb + gap), android.graphics.Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
        val canvas = Canvas(card)
        style(13, soft, false); canvas.drawText(fit(data.optString("source"), width.toFloat()), 0f, dp(14).toFloat(), paint)
        style(18, ink, true); canvas.drawText(fit(data.optString("title"), width.toFloat()), 0f, dp(38).toFloat(), paint)
        style(14, soft, false); canvas.drawText(fit(data.optString("dates"), width.toFloat()), 0f, dp(58).toFloat(), paint)
        val clip = Path(); val box = RectF()
        for (i in 0 until count) {
            val row = rows.optJSONObject(i) ?: continue
            val top = head + i * (thumb + gap)
            box.set(0f, top.toFloat(), thumb.toFloat(), (top + thumb).toFloat())
            clip.rewind(); clip.addRoundRect(box, dp(14).toFloat(), dp(14).toFloat(), Path.Direction.CW)
            canvas.save(); canvas.clipPath(clip)
            paint.color = if (dark) Color.rgb(52, 52, 60) else Color.rgb(214, 216, 228); canvas.drawRect(box, paint)
            row.optString("file").takeIf { it.isNotBlank() }?.let { decodePicture(java.io.File(mediaDir, it), thumb) }?.let { picture ->
                val side = minOf(picture.width, picture.height)
                val from = android.graphics.Rect((picture.width - side) / 2, (picture.height - side) / 2, (picture.width + side) / 2, (picture.height + side) / 2)
                paint.color = Color.WHITE; canvas.drawBitmap(picture, from, box, paint); picture.recycle()
            }
            canvas.restore()
            val left = (thumb + dp(12)).toFloat(); val room = width - left
            style(16, ink, true); canvas.drawText(fit(row.optString("name"), room), left, top + dp(26).toFloat(), paint)
            style(14, soft, false); canvas.drawText(fit(row.optString("room"), room), left, top + dp(48).toFloat(), paint)
            style(14, ink, false); canvas.drawText(fit(row.optString("price"), room), left, top + dp(70).toFloat(), paint)
        }
        gridCache.put(key, card)
        return card
    }

    /** Marks a message so the conversation page can draw a bubble behind it. */
    private class Bubble(val fill: Int, val indent: Int = 0, val full: Boolean = false, val snug: Boolean = false, val sides: Boolean = true) { var wide = 0f; var measured: android.text.Layout? = null }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    val message = object : TextView(context) {
        override fun onDraw(canvas: Canvas) {
            // The Charm's conversation, from owners' videos: each message in a full-width rounded bubble,
            // the owner's in the Muse's colour, Muse's in near-white.
            val words = text as? Spanned; val lines = layout
            if (simple && words != null && lines != null) {
                val pad = dp(13).toFloat(); val round = dp(MuseTheme.Shape.LARGE_INCREASED).toFloat()
                for (bubble in words.getSpans(0, words.length, Bubble::class.java)) {
                    val first = lines.getLineForOffset(words.getSpanStart(bubble)); val last = lines.getLineForOffset(words.getSpanEnd(bubble))
                    bubblePaint.color = bubble.fill
                    // A bubble is as wide as its widest line: the owner's ends at the right edge, Muse's starts at the left.
                    if (bubble.measured !== lines) {
                        bubble.measured = lines; bubble.wide = 0f
                        for (line in first..last) bubble.wide = maxOf(bubble.wide, lines.getLineMax(line))
                    }
                    var from = if (bubble.full) 0f else bubble.indent.toFloat()
                    var to = if (bubble.full || bubble.indent > 0) width.toFloat() else minOf(width.toFloat(), bubble.wide + paddingLeft + paddingRight)
                    if (!bubble.sides) {
                        // Charm style: the owner's words sit in a centred pill only as wide as they are; Muse's bubble spans the screen.
                        var wide = width.toFloat()
                        if (bubble.snug) { var most = 0f; for (line in first..last) most = maxOf(most, lines.getLineWidth(line)); wide = minOf(width.toFloat(), most + dp(52)) }
                        from = (width - wide) / 2f; to = (width + wide) / 2f
                    }
                    canvas.drawRoundRect(from, paddingTop + lines.getLineTop(first) - pad, to,
                        paddingTop + lines.getLineBottom(last) - lineSpacingExtra + pad, round, round, bubblePaint)
                }
            }
            super.onDraw(canvas)
            if (voiceIndicator != null && isShown) postInvalidateOnAnimation()
        }
    }.apply {
        textSize = ReadingSettings.size(context)
        setTextColor(cream)
        typeface = MuseTheme.sansLight
        includeFontPadding = false
        setLineSpacing(dp(3).toFloat(), 1f)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
    private val scroll: ScrollView = ScrollView(context).apply {
        isFocusableInTouchMode = true
        descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
        isFillViewport = false
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        clipToPadding = false
        setPadding(dp(26), 0, dp(26), dp(24))
        addView(message, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        visibility = View.GONE
        setOnScrollChangeListener { _, _, _, _, _ ->
            if (!updatingTranscript && !applyingScroll) followingLatest = atBottom()
            if (simple && readerOpen && !pageDragging && !pageSpringRunning) {
                clearHistory.visibility = if (hasHistoryNow && scrollY < dp(24)) View.VISIBLE else View.INVISIBLE
            }
            if (simple && !pageDragging && !pageSpringRunning) chatAvatar()
            updateLatestButton()
            this@MuseScreen.invalidate()
        }
        setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE)
                { followingLatest = false; readingPaused = true }
            if (event.actionMasked == MotionEvent.ACTION_UP && atBottom()) followingLatest = true
            // A tap on a line that holds a link opens it.
            if (event.actionMasked == MotionEvent.ACTION_DOWN) { linkDownX = event.x; linkDownY = event.y; linkDownAt = event.eventTime; holdChat(30000) }
            if (event.actionMasked == MotionEvent.ACTION_UP && event.eventTime - linkDownAt < 400 &&
                kotlin.math.abs(event.x - linkDownX) < dp(12) && kotlin.math.abs(event.y - linkDownY) < dp(12)) {
                val words = message.text as? Spanned; val lines = message.layout
                if (words != null && lines != null) {
                    val y = (event.y + scrollY - message.top - message.totalPaddingTop).toInt()
                    if (y in 0..lines.height) {
                        val line = lines.getLineForVertical(y)
                        words.getSpans(lines.getLineStart(line), lines.getLineEnd(line), LinkSpan::class.java).firstOrNull()?.let {
                            MuseTheme.haptic(this, MuseTheme.Haptic.TAP); onOpenLink(it.url) }
                    }
                }
            }
            false
        }
    }
    private val hint = text("Hold the side button to talk", 12f, muted).apply {
        gravity = Gravity.CENTER
        visibility = if (preferences.getBoolean("used_voice", false)) View.GONE else View.VISIBLE
    }
    private val clearHistory = IconButton(context, "Clear display history", false).apply {
        visibility = View.GONE
        setOnClickListener { onClearHistory() }
    }
    private val latest = IconButton(context, "Scroll to latest message", true).apply {
        visibility = View.GONE
        setOnClickListener { jumpToLatest() }
    }
    private val volume = VolumeOverlay(context)
    private val dismissVolume = Runnable {
        volume.animate().alpha(0f).setDuration(MuseTheme.Motion.EXIT.toLong()).withEndAction { hideVolume() }.start()
    }

    init {
        setBackgroundColor(background)
        contentDescription = "Muse. Hold the empty background for device controls."
        setOnLongClickListener { onControls(); true }
        avatar.contentDescription = "Muse. Hold to talk, then release to send. Tap for pet mode."
        // The microphone opens only after a 300 ms hold, like the side button, so a tap on the
        // character no longer listens for a split second.
        var pressStarted = false
        val startPress = Runnable { pressStarted = true; onPress() }
        avatar.setOnTouchListener { view, event ->
            if (simple) {
                // A tap or a stroke pets. A swipe up from the lower half or sideways to another page must not.
                val x = view.left + event.x
                val y = view.top + event.y
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { touchStartX = x; touchStartY = y; touchSwipe = false; touchPetted = false }
                    MotionEvent.ACTION_MOVE -> {
                        // Quick travel right after touching down is a swipe; a slow stroke is petting.
                        if (event.eventTime - event.downTime <= 220 &&
                            (kotlin.math.abs(y - touchStartY) > dp(22) || kotlin.math.abs(x - touchStartX) > dp(16))) touchSwipe = true
                        if (!touchSwipe && event.eventTime - event.downTime > 220) { pet(x, y); touchPetted = true }
                    }
                    MotionEvent.ACTION_UP -> if (!touchSwipe && !touchPetted) pet(x, y)
                    MotionEvent.ACTION_CANCEL -> { touchSwipe = false; touchPetted = false }
                }
                return@setOnTouchListener true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> { pressStarted = false; view.postDelayed(startPress, 300); true }
                MotionEvent.ACTION_UP -> {
                    view.removeCallbacks(startPress)
                    if (pressStarted) onRelease(true) else view.performClick()
                    pressStarted = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    view.removeCallbacks(startPress)
                    if (pressStarted) onRelease(false)
                    pressStarted = false
                    true
                }
                else -> true
            }
        }
        avatar.setOnClickListener { onAvatarTap() }
        // No grey focus box behind the avatar after wheel or key input.
        avatar.defaultFocusHighlightEnabled = false
        // Lets invalidate() redraw the group, where the listening badge is drawn.
        setWillNotDraw(false)
        defaultFocusHighlightEnabled = false
        addView(avatar)
        avatarVideo.onPlaying = { playing -> avatar.videoPlaying = playing }
        avatarVideo.onBackdrop = { pale ->
            if (pale != paleBackdrop) {
                paleBackdrop = pale
                context.getSharedPreferences("avatar_sync", Context.MODE_PRIVATE).edit().putBoolean("pale_backdrop", pale).apply()
                shapeVideo()
            }
        }
        addView(avatarVideo)
        addView(scroll)
        addView(status)
        addView(hint)
        addView(captionLabel)
        addView(caption)
        addView(optionsBox)
        addView(clearHistory)
        addView(latest)
        addView(volume)
        refreshDisplayLanguage()
        showIdle()
    }

    fun refreshDisplayLanguage() {
        hint.text = UiText.translate(context, "Hold the side button to talk")
        clearHistory.contentDescription = UiText.translate(context, "Clear display history")
        latest.contentDescription = UiText.translate(context, "Scroll to latest message")
    }

    fun showVolume(current: Int, max: Int) {
        volume.animate().cancel()
        volume.alpha = 1f
        volume.setLevel(current, max)
        volume.visibility = View.VISIBLE
        removeCallbacks(dismissVolume)
        postDelayed(dismissVolume, 1500)
    }

    fun hideVolume() {
        removeCallbacks(dismissVolume)
        volume.animate().cancel()
        volume.visibility = View.GONE
    }

    fun showIdle() {
        conversation = false
        voiceIndicator = null
        scroll.visibility = View.GONE
        latest.visibility = if (simple) View.INVISIBLE else View.GONE
        hint.visibility = if (shouldShowVoiceHint()) View.VISIBLE else View.GONE
        if (!pageDragging && !pageSpringRunning) resizeCharacter(false)
    }

    fun showNotice(value: String) {
        voiceIndicator = null
        updatingTranscript = true
        message.contentDescription = null
        message.text = UiText.translate(context, value)
        if (simple) captionNote(UiText.translate(context, value).substringBefore("\n\n"))
        showConversationArea()
        followingLatest = false
        scroll.post { scroll.scrollTo(0, 0); updatingTranscript = false; updateLatestButton() }
    }

    fun showRecording(history: List<ConversationTurn> = emptyList()) {
        followingLatest = true
        showTranscript(history + ConversationTurn(), Phase.LISTENING)
    }

    fun refreshTextSize() { message.textSize = ReadingSettings.size(context); requestLayout() }

    fun showConversation(user: String?, answer: String, transcriptPending: Boolean = false) =
        showConversation(listOf(ConversationTurn(user, linkedMapOf("preview" to answer))), transcriptPending)

    fun showConversation(history: List<ConversationTurn>, transcriptPending: Boolean = false) =
        showTranscript(history, if (history.lastOrNull()?.user.isNullOrBlank() && transcriptPending) Phase.THINKING else null)

    fun setHistoryState(hasHistory: Boolean, canClear: Boolean) {
        hasHistoryNow = hasHistory
        // In simple mode the clear button lives on the conversation page only.
        if (!pageDragging && !pageSpringRunning) {
            clearHistory.visibility = if (hasHistory && (!simple || (readerOpen && scroll.scrollY < dp(24)))) View.VISIBLE
                else if (simple) View.INVISIBLE else View.GONE
        }
        clearHistory.isEnabled = canClear
        clearHistory.alpha = if (canClear) 1f else .35f
    }

    private fun atBottom() = scroll.scrollY >= (message.height + scroll.paddingBottom - scroll.height).coerceAtLeast(0) - dp(2)

    private fun updateLatestButton() {
        if (pageDragging || pageSpringRunning) return
        val hidden = if (simple) View.INVISIBLE else View.GONE
        latest.visibility = if (conversation && scroll.isShown && (!atBottom() || (readingText != null && readingPaused))) View.VISIBLE else hidden
        if (simple) clearHistory.visibility = if (hasHistoryNow && readerOpen && scroll.scrollY < dp(24)) View.VISIBLE else View.INVISIBLE
    }

    fun jumpToLatest() {
        if (readingText != null) { readingPaused = false; scrollToSpeech(); return }
        followingLatest = true
        scroll.post {
            if (followingLatest) {
                applyingScroll = true
                scroll.scrollTo(0, (message.height + scroll.paddingBottom - scroll.height).coerceAtLeast(0))
                applyingScroll = false
                updateLatestButton()
            }
        }
    }

    // Keep stored replies intact; render emphasis without exposing its Markdown delimiters.
    // An unfinished bold segment is also supported while the reply is streaming.
    internal fun formatMuseAnswer(value: String): CharSequence {
        val result = SpannableStringBuilder()
        var bold = false
        value.split("**").forEachIndexed { index, part ->
            if (index > 0) bold = !bold
            val start = result.length
            result.append(part)
            if (bold && result.length > start) result.setSpan(
                android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                start, result.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return result
    }

    private var freshText = ""
    private var firming = false
    private var shownHistory: List<ConversationTurn> = emptyList()
    private var shownIndicator: Phase? = null
    private val firm = Runnable { firming = true; try { showTranscript(shownHistory, shownIndicator) } finally { firming = false } }
    private fun showTranscript(history: List<ConversationTurn>, indicator: Phase?) {
        if (simple) {
            val last = history.lastOrNull()
            when {
                indicator == Phase.LISTENING -> captionNote("") // the red listening badge says it
                last == null -> captionNote("")
                // The Charm's captions: the reply appears under the avatar a few lines at a time, in step
                // with the voice. captionReply is idempotent per text, so a re-render does not restart it.
                last.answer.isNotBlank() -> captionReply(last.answer)
                else -> captionNote("")
            }
            if (locked && indicator != null) setLocked(false)
            if (indicator == Phase.LISTENING && page == -1 && chatAuto) { chatAuto = false; setPage(0) } // listening: the Muse has the screen
        }
        voiceIndicator = indicator?.let { VoiceIndicator(it) }
        val transcript = SpannableStringBuilder()
        val bubbles = MuseTheme.bubbles(themeAccent)
        val museFill = bubbles.museFill
        val museInk = bubbles.museInk
        val ownFill = bubbles.ownFill
        val ownInk = bubbles.ownInk
        fun section(name: String, body: CharSequence, color: Int, dark: Boolean = false, bare: Boolean = false) {
            if (simple) { // a bubble per message, no name labels
                val original = body
                @Suppress("NAME_SHADOWING") val body: CharSequence = if (body.contains("[[") || body.contains("](sandbox:") || body.contains("http")) SpannableStringBuilder(body).also { b ->
                    // Links: this app's marker, then Markdown links, then bare addresses. Each becomes tappable text.
                    linkMarker.findAll(b.toString()).toList().asReversed().forEach { m ->
                        val label = "\n" + m.groupValues[2] + " \u203A"
                        b.replace(m.range.first, m.range.last + 1, label)
                        b.setSpan(LinkSpan(m.groupValues[1]), m.range.first + 1, m.range.first + label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    markdownLink.findAll(b.toString()).toList().asReversed().forEach { m ->
                        b.replace(m.range.first, m.range.last + 1, m.groupValues[1])
                        b.setSpan(LinkSpan(m.groupValues[2]), m.range.first, m.range.first + m.groupValues[1].length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    bareLink.findAll(b.toString()).toList().asReversed().forEach { m ->
                        if (b.getSpans(m.range.first, m.range.first + 1, LinkSpan::class.java).isNotEmpty() || b.substring(maxOf(0, m.range.first - 9), m.range.first).contains("sandbox")) return@forEach
                        val address = m.value.trimEnd('.', ',', ';', ':', '!', '?')
                        val label = (android.net.Uri.parse(address).host ?: address).removePrefix("www.") + " \u203A"
                        b.replace(m.range.first, m.range.first + address.length, label)
                        b.setSpan(LinkSpan(address), m.range.first, m.range.first + label.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    Regex("""\s*\[\[[a-z0-9_]+:[^\]]*]]|\s*!\[[^\]]*]\(sandbox:[^)]*\)""").findAll(b.toString()).toList().asReversed().forEach { m -> b.delete(m.range.first, m.range.last + 1) } } else body
                // Pictures first: each set becomes one drawn grid inside the bubble.
                val pictures = pictureMarker.findAll(original.toString()).mapNotNull { m ->
                    pictureGrid(m.groupValues[1].split('|').filter { it.isNotBlank() }.map { java.io.File(mediaDir, it) }, (message.width.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels - dp(16))) - dp(40)) }.toList() +
                    photoMarker.findAll(original.toString()).mapNotNull { m -> polaroid(m.groupValues[1], (message.width.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels - dp(16))) - dp(40)) }.toList() +
                    hotelMarker.findAll(original.toString()).mapNotNull { m -> hotelCard(m.groupValues[1], dark, (message.width.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels - dp(16))) - dp(40)) }.toList()
                if (body.isBlank() && pictures.isEmpty()) return
                val start = transcript.length + (if (transcript.isNotEmpty()) 2 else 0)
                if (transcript.isNotEmpty()) {
                    val gap = transcript.length
                    transcript.append("\n\n")
                    transcript.setSpan(RelativeSizeSpan(1.45f), gap + 1, transcript.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) // the empty line only
                }
                pictures.forEachIndexed { index, grid ->
                    val at = transcript.length
                    transcript.append(if (index < pictures.lastIndex || body.isNotBlank()) "\uFFFC\n" else "\uFFFC")
                    transcript.setSpan(android.text.style.ImageSpan(context, grid), at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                val wordsAt = transcript.length
                val said = body.trimEnd()
                transcript.append(said)
                // An empty line between paragraphs is drawn at under half its height, so one message reads as one bubble.
                if (sides) for (gap in ChatLayout.paragraphGaps(said)) transcript.setSpan(RelativeSizeSpan(.45f), wordsAt + gap, wordsAt + gap + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                val own = color == muted
                var indent = 0
                if (sides && own && !dark) {
                    // The owner's words keep to the right: measured first, then pushed over by what is left of the line.
                    val avail = (message.width.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels - dp(16))) - message.paddingLeft - message.paddingRight
                    val trial = android.text.StaticLayout.Builder.obtain(transcript, start, transcript.length, message.paint, ChatLayout.ownMost(avail))
                        .setBreakStrategy(message.breakStrategy).setHyphenationFrequency(message.hyphenationFrequency).setIncludePad(false).build()
                    var widest = dp(24).toFloat(); for (line in 0 until trial.lineCount) widest = maxOf(widest, trial.getLineWidth(line))
                    indent = ChatLayout.ownIndent(avail, widest)
                    if (indent > 0) transcript.setSpan(android.text.style.LeadingMarginSpan.Standard(indent), start, transcript.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                if (!bare) transcript.setSpan(Bubble(if (dark) MuseTheme.panel else if (own) ownFill else museFill, indent, full = dark, snug = own, sides = sides), start, transcript.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                transcript.setSpan(ForegroundColorSpan(if (dark) MuseTheme.ink else if (own) ownInk else museInk), start, transcript.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                return
            }
            if (transcript.isNotEmpty()) transcript.append("\n\n")
            val start = transcript.length
            transcript.append(name)
            transcript.setSpan(ForegroundColorSpan(color), start, transcript.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            transcript.setSpan(RelativeSizeSpan(14.72f / message.textSize * resources.displayMetrics.scaledDensity), start, transcript.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            transcript.append("\n").append(body)
        }
        history.forEachIndexed { index, turn ->
            val active = index == history.lastIndex && indicator != null
            val snapshot = if (simple) turn.user?.let { photoMarker.find(it) } else null
            if (snapshot != null) {
                section("You", snapshot.value, muted, bare = true)
                turn.user!!.replace(snapshot.value, "").trim().takeIf { it.isNotBlank() }?.let { section("You", it, muted) }
            } else
            if (!simple || active || !turn.user.isNullOrBlank()) section(UiText.translate(context, if (turn.translationTarget != null) "원문" else "You"), turn.user?.takeIf { it.isNotBlank() } ?: if (active) "\uFFFC" else UiText.translate(context, "Transcript unavailable"), muted)
            if (active) voiceIndicator?.let { transcript.setSpan(it, transcript.length - 1, transcript.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
            if (simple) {
                // Result cards and browser entries are their own dark cards under the message, as on the Charm.
                val words = turn.replies.filterKeys { !it.startsWith("card-") && !it.startsWith("browser-") }.values.joinToString("\n\n")
                val before = transcript.length
                if (!(active && indicator == Phase.LISTENING) && (words.isNotBlank() || active || turn.replies.isEmpty()))
                    if (sides) ChatLayout.messages(turn.replies).ifEmpty { listOf("…") }.forEach { section("Muse", formatMuseAnswer(it), orange) }
                    else section("Muse", formatMuseAnswer(words.ifBlank { "…" }), orange)
                if (index == history.lastIndex && words.isNotBlank()) {
                    // Words that have only arrived are faint for a moment, then firm up.
                    val fresh = if (words.length > freshText.length && words.startsWith(freshText) && freshText.isNotEmpty()) words.length - freshText.length else 0
                    freshText = words
                    if (fresh > 0 && !firming && transcript.length - before > 4) {
                        val from = maxOf(before + 2, transcript.length - fresh)
                        transcript.setSpan(ForegroundColorSpan(MuseTheme.alpha(museInk, 120)), from, transcript.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        removeCallbacks(firm); postDelayed(firm, 520)
                    }
                }
                turn.replies.filterKeys { it.startsWith("card-") || it.startsWith("browser-") }.values.forEach { section("Muse", formatMuseAnswer(it), orange, dark = true) }
            } else
            if (!(active && indicator == Phase.LISTENING)) section(turn.translationTarget?.let { "${UiText.translate(context, "번역")} · ${UiText.translate(context, it)}" } ?: "Muse", formatMuseAnswer(turn.answer.ifBlank { "…" }), orange)
        }
        shownHistory = history; shownIndicator = indicator
        message.contentDescription = if (indicator == null) null else transcript.toString().replace("\uFFFC",
            if (indicator == Phase.LISTENING) "Recording. Release to send." else "Transcribing voice note.")
        updatingTranscript = true
        val position = scroll.scrollY
        message.text = transcript
        showConversationArea()
        if (simple) {
            val last = history.lastOrNull()
            val mark = history.size.toString() + "/" + (last?.user?.length ?: 0) + "/" + (last?.answer?.length ?: 0) + "/" + (indicator == Phase.THINKING)
            val first = chatMark.isEmpty()
            if (mark != chatMark) { chatMark = mark; if (!first && last != null && indicator != Phase.LISTENING) autoChat() }
        }
        scroll.post {
            applyingScroll = true
            if (readingText != null && !readingPaused) scrollToSpeech()
            else if (followingLatest) scroll.scrollTo(0, (message.height + scroll.paddingBottom - scroll.height).coerceAtLeast(0))
            else scroll.scrollTo(0, position)
            applyingScroll = false
            updatingTranscript = false
            updateLatestButton()
        }
    }

    private var working = false
    private var workingSince = 0L
    private var statusPill: String? = null
    private var notePill: String? = null
    private var notePillUntil = 0L
    /** A short notice over the Muse's lower body, such as "Device hot", for a few seconds. */
    fun flashPill(text: String, millis: Long = 4000) { notePill = text; notePillUntil = android.os.SystemClock.uptimeMillis() + millis; invalidate() }
    private fun pill(canvas: Canvas, label: String, centerY: Float, dot: Int?, strength: Float) {
        pillText.textSize = dp(15).toFloat(); pillText.alpha = (255 * strength).toInt()
        val textWidth = pillText.measureText(label)
        val w = textWidth + dp(30) + (if (dot != null) dp(18) else 0); val h = dp(34).toFloat()
        val left = (width - w) / 2f; val top = centerY - h / 2
        pillPaint.color = MuseTheme.alpha(MuseTheme.panel, (200 * strength).toInt())
        canvas.drawRoundRect(left, top, left + w, top + h, h / 2, h / 2, pillPaint)
        var x = left + dp(15)
        if (dot != null) {
            pillPaint.color = Color.argb((255 * strength).toInt(), Color.red(dot), Color.green(dot), Color.blue(dot))
            canvas.drawCircle(x + dp(4), centerY, dp(5).toFloat(), pillPaint); x += dp(18)
        }
        canvas.drawText(label, x, centerY + dp(5), pillText)
    }
    private fun drawPills(canvas: Canvas) {
        val now = android.os.SystemClock.uptimeMillis()
        var y = height * .70f
        statusPill?.let { pill(canvas, it, y, null, 1f); y += dp(42) }
        if (now < notePillUntil) notePill?.let {
            pill(canvas, it, y, themeAccentBright, ((notePillUntil - now) / 400f).coerceIn(0f, 1f)); y += dp(42); postInvalidateOnAnimation()
        }
        if (queuedNotesCount > 0 && page == 0 && !locked) {
            val label = if (queuedNotesCount == 1) "1 voice note waiting" else "$queuedNotesCount voice notes waiting"
            pill(canvas, label, y, themeAccentBright, 1f); y += dp(42)
        }
        if (working && avatarPhase != Phase.LISTENING && page == 0) {
            // As on the Charm: a small tool mark and plain words over the Muse's lower body ("Working"); a named
            // task rides in a pale pill, in spaced capitals that scroll when they do not fit.
            val note = activityNote.replace("\n", " ").trim()
            val centerY = if (musicShown) height * .78f else height * .88f
            val accent = themeAccentBright
            if (note.isBlank()) {
                pillText.textSize = dp(18).toFloat(); pillText.alpha = 255; pillText.typeface = MuseTheme.sans
                val label = "Working"; val wide = pillText.measureText(label)
                val left = (width - wide - dp(26)) / 2f
                toolMark(canvas, left + dp(8), centerY, dp(8).toFloat(), MuseTheme.ink)
                pillText.color = MuseTheme.ink; pillText.setShadowLayer(dp(6).toFloat(), 0f, 0f, Color.argb(160, 0, 0, 0))
                canvas.drawText(label, left + dp(26), centerY + dp(6), pillText)
                pillText.clearShadowLayer()
            } else {
                val hsv = FloatArray(3).also { Color.colorToHSV(accent, it) }
                val pale = if (hsv[1] > .12f) Color.HSVToColor(floatArrayOf(hsv[0], .22f, 1f)) else Color.rgb(232, 234, 244)
                val ink = if (hsv[1] > .12f) Color.HSVToColor(floatArrayOf(hsv[0], .75f, .42f)) else Color.rgb(60, 64, 84)
                pillText.textSize = dp(15).toFloat(); pillText.typeface = MuseTheme.mono; pillText.letterSpacing = .14f; pillText.alpha = 255
                val label = note.uppercase(); val wide = pillText.measureText(label)
                val room = width - dp(150).toFloat()
                val box = minOf(wide, room) + dp(64)
                val left = (width - box) / 2f; val h = dp(44).toFloat()
                pillPaint.color = pale
                canvas.drawRoundRect(left, centerY - h / 2, left + box, centerY + h / 2, h / 2, h / 2, pillPaint)
                toolMark(canvas, left + dp(24), centerY, dp(8).toFloat(), ink)
                canvas.save(); canvas.clipRect(left + dp(44), centerY - h / 2, left + box - dp(14), centerY + h / 2)
                pillText.color = ink
                val slide = if (wide <= room) 0f else ((now - workingSince) / 1000f * dp(42)) % (wide + dp(60))
                canvas.drawText(label, left + dp(46) - slide, centerY + dp(5), pillText)
                if (wide > room) canvas.drawText(label, left + dp(46) - slide + wide + dp(60), centerY + dp(5), pillText)
                canvas.restore()
                pillText.letterSpacing = 0f
            }
            pillText.typeface = MuseTheme.sans; pillText.color = MuseTheme.ink
            postInvalidateOnAnimation()
        }
    }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    /** Two crossed tools, drawn small. */
    private fun toolMark(canvas: Canvas, x: Float, y: Float, r: Float, color: Int) {
        markPaint.color = color; markPaint.strokeWidth = r * .34f
        canvas.drawLine(x - r, y - r, x + r, y + r, markPaint); canvas.drawLine(x - r, y + r, x + r, y - r, markPaint)
        markPaint.style = Paint.Style.FILL
        canvas.drawCircle(x - r, y - r, r * .36f, markPaint); canvas.drawCircle(x + r, y - r, r * .36f, markPaint)
        markPaint.style = Paint.Style.STROKE
    }
    /** Muse is busy: show the working clip until the reply is in. */
    fun setWorking(on: Boolean) { if (working != on) { working = on; if (on) { workingSince = android.os.SystemClock.uptimeMillis(); holdChat(6000) }; refreshAvatar(); requestLayout(); invalidate() } }

    /** Re-derive every surface from the Muse's colour without rebuilding the activity. */
    fun applyTheme() {
        readTheme()
        tray.accent = themeAccentBright
        avatar.refreshTheme()
        toys.setAccent(themeAccent)
        settingsPanel.applyTheme(themeAccentBright)
        if (summaryPanelReady) summaryPanel.applyTheme(themeAccentBright)
        hideOptions()
        if (caption.visibility == View.VISIBLE) styleLabel(captionTag)
        invalidate()
    }

    /** Show the synced still and the clip that fits the current state. */
    fun refreshAvatar() {
        readTheme()
        // The sync may have just measured a new clip's backdrop.
        context.getSharedPreferences("avatar_sync", Context.MODE_PRIVATE).getBoolean("pale_backdrop", paleBackdrop).let { if (it != paleBackdrop) { paleBackdrop = it; shapeVideo() } }
        avatar.setStill(AvatarSync.still(context))
        val idle = AvatarSync.clip(context, "idle")
        val busy = avatarPhase == Phase.THINKING || (working && avatarPhase != Phase.LISTENING && avatarPhase != Phase.SPEAKING)
        val clip = if (busy) AvatarSync.clip(context, "working") ?: idle else idle
        avatarHasClip = clip != null
        val visible = clip != null && if (pageDragging || pageSpringRunning) pagePos < 0.999f else page < 1
        avatarVideo.visibility = if (clip == null) View.GONE else if (visible) View.VISIBLE else View.INVISIBLE
        avatarVideo.play(clip)
        if (simple) avatarVideo.prepare(listOfNotNull(idle, AvatarSync.clip(context, "working"), AvatarSync.clip(context, "waking")))
    }

    fun setState(value: String) {
        status.text = UiText.translate(context, value)
        status.contentDescription = value.lowercase().replaceFirstChar { it.uppercase() }
        status.visibility = if (value in setOf("READY", "CONNECTED", "LISTENING", "SENDING VOICE NOTE",
                "REPLY RECEIVED", "MUSE IS SPEAKING")) View.GONE else View.VISIBLE
        if (simple) {
            // As on the Charm, a status is a small pill over the Muse's lower body, not a line of text.
            val shown = status.visibility == View.VISIBLE
            statusPill = if (shown) status.text.toString().lowercase().replaceFirstChar { it.uppercase() } else null
            status.visibility = View.GONE
            invalidate()
        }
        val phase = when (value) {
            "LISTENING" -> Phase.LISTENING
            "SENDING VOICE NOTE" -> Phase.THINKING
            "MUSE IS SPEAKING" -> Phase.SPEAKING
            else -> Phase.QUIET
        }
        avatar.phase = phase
        avatarPhase = phase
        if (phase == Phase.LISTENING) hideOptions()
        if (simple && phase == Phase.SPEAKING) startCaptions()
        refreshAvatar()
        avatar.contentDescription = when (phase) {
            Phase.LISTENING -> "Muse is listening. Release to send."
            Phase.THINKING -> "Muse is thinking."
            Phase.SPEAKING -> "Muse is speaking. Hold to interrupt and talk."
            Phase.QUIET -> if (simple) "Muse. Hold the side button to talk. Tap to pet." else "Muse. Hold to talk, then release to send. Tap for device controls."
        }
        if (phase != Phase.QUIET) {
            if (!simple && !conversation && message.text.isBlank()) message.text = "Speak, then release the side button."
            showConversationArea()
        }
    }

    fun markVoiceUsed() {
        preferences.edit().putBoolean("used_voice", true).apply()
        hint.visibility = View.GONE
    }

    private fun showConversationArea() {
        conversation = true
        hint.visibility = View.GONE
        if (pageDragging || pageSpringRunning) return
        scroll.visibility = if (simple && !readerOpen) View.INVISIBLE else View.VISIBLE
        resizeCharacter(!simple || readerOpen)
    }

    private fun resizeCharacter(small: Boolean) {
        val target = if (small) 1f else 0f
        transition?.cancel()
        if (compact == target) return
        if (!isLaidOut) { compact = target; requestLayout(); return }
        transition = ValueAnimator.ofFloat(compact, target).apply {
            duration = MuseTheme.Motion.SLOW.toLong()
            interpolator = DecelerateInterpolator()
            addUpdateListener { compact = it.animatedValue as Float; requestLayout() }
            start()
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (locked) return true
        if (overlay != null) return super.dispatchTouchEvent(event)
        if (page == 0 && !pageDragging && !pageSpringRunning && !musicPill.isEmpty) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN) { musicDown = musicPill.contains(event.x, event.y); musicDownX = event.x; musicDownY = event.y }
            if (musicDown) {
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    musicDown = false
                    MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
                    // A swipe in any direction puts the pill away; a tap opens the player.
                    if (kotlin.math.hypot(event.x - musicDownX, event.y - musicDownY) > dp(36)) { musicSwiped = music.title; invalidate() }
                    else if (musicPill.contains(event.x, event.y)) openMusic()
                }
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) musicDown = false
                return true
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            hideVolume()
            onActivity()
        }
        if (simple) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchPetted = false
                    dragAxis = DragAxis.NONE
                    caughtMidFlight = false
                    activePointerId = event.getPointerId(0)
                    dragDownX = event.x
                    dragDownY = event.y
                    recycleVelocityTracker()
                    velocityTracker = VelocityTracker.obtain().also { it.addMovement(event) }
                    if (pageSpringRunning) {
                        if (kotlin.math.abs(pagePos - pageSpringTargetSlot) < 0.08f) {
                            finishHorizontalTransition(pageSpringTargetSlot)
                        } else {
                            // Catch the moving page right where it is on screen.
                            stopPageSpring()
                            dragAxis = DragAxis.HORIZONTAL
                            pageDragging = true
                            caughtMidFlight = true
                            dragOriginPos = pagePos
                            dragStartX = event.x
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    velocityTracker?.addMovement(event)
                    val idx = event.findPointerIndex(activePointerId)
                    if (idx >= 0) {
                        val x = event.getX(idx)
                        val y = event.getY(idx)
                        if (dragAxis == DragAxis.NONE && canHorizontalSwipe()) {
                            val adx = kotlin.math.abs(x - dragDownX)
                            val ady = kotlin.math.abs(y - dragDownY)
                            val horizontalSlop = if (page == 0) touchSlop.toFloat() else touchSlop * 1.1f
                            val horizontalRatio = if (page == 0) 1.15f else 1.35f
                            if (adx > horizontalSlop && adx > ady * horizontalRatio) {
                                dragAxis = DragAxis.HORIZONTAL
                                pageDragging = true
                                caughtMidFlight = false
                                dragStartSlot = PageSwipePhysics.slotForPage(page) ?: 0
                                dragOriginPos = dragStartSlot.toFloat()
                                pagePos = dragOriginPos
                                dragStartX = x
                                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                                controlsGesture.onTouchEvent(cancel)
                                pageGesture.onTouchEvent(cancel)
                                super.dispatchTouchEvent(cancel)
                                cancel.recycle()
                                beginHorizontalTransition()
                            } else if (ady > touchSlop && ady >= adx) {
                                dragAxis = DragAxis.VERTICAL
                            }
                        }
                        if (dragAxis == DragAxis.HORIZONTAL) {
                            val rawPos = dragOriginPos - (x - dragStartX) / width.coerceAtLeast(1).toFloat()
                            pagePos = PageSwipePhysics.rubberBand(rawPos)
                            applyPageVisuals()
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val liftedIndex = event.actionIndex
                    if (event.getPointerId(liftedIndex) == activePointerId) {
                        val nextIndex = if (liftedIndex == 0) 1 else 0
                        activePointerId = event.getPointerId(nextIndex)
                        dragDownX = event.getX(nextIndex)
                        dragDownY = event.getY(nextIndex)
                        if (dragAxis == DragAxis.HORIZONTAL) {
                            dragStartX = event.getX(nextIndex)
                            dragOriginPos = pagePos
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragAxis == DragAxis.HORIZONTAL) {
                        velocityTracker?.addMovement(event)
                        velocityTracker?.computeCurrentVelocity(1000, maxFlingVelocity.toFloat())
                        val vx = velocityTracker?.getXVelocity(activePointerId) ?: 0f
                        val vPos = if (width > 0) -vx / width.toFloat() else 0f
                        val startSlot = PageSwipePhysics.slotForPage(page) ?: 0
                        val targetSlot = when {
                            event.actionMasked == MotionEvent.ACTION_CANCEL -> startSlot
                            caughtMidFlight -> PageSwipePhysics.resolveCaughtTarget(pagePos, vPos)
                            else -> PageSwipePhysics.resolveTarget(dragStartSlot, pagePos, vPos)
                        }
                        pageDragging = false
                        dragAxis = DragAxis.NONE
                        activePointerId = MotionEvent.INVALID_POINTER_ID
                        recycleVelocityTracker()
                        if (targetSlot != startSlot) MuseTheme.haptic(this, MuseTheme.Haptic.TAP)
                        startPageSpring(targetSlot, if (event.actionMasked == MotionEvent.ACTION_CANCEL) 0f else vPos)
                        return true
                    }
                    dragAxis = DragAxis.NONE
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    recycleVelocityTracker()
                }
            }
        }
        // The Today page owns its long presses: its cards open their own settings.
        if (page != 4) controlsGesture.onTouchEvent(event)
        if (simple && dragAxis != DragAxis.HORIZONTAL) pageGesture.onTouchEvent(event)
        return super.dispatchTouchEvent(event)
    }

    /** Size and top of the avatar's square box for the current page, text and conversation state. */
    private fun avatarBox(w: Float, h: Float): IntArray = avatarBoxFor(w, h, push, compact)

    private fun avatarBoxFor(w: Float, h: Float, pushValue: Float, compactValue: Float): IntArray {
        val small = min(w * .32f, h * .25f)
        val activeTop = h * .045f
        if (!simple) {
            val large = min(w * .88f, h * .68f)
            val idleTop = (h - large) / 2 - h * .025f
            val size = (large + (small - large) * compactValue).toInt()
            return intArrayOf(size, (idleTop + (activeTop - idleTop) * compactValue).toInt(), (w.toInt() - size) / 2)
        }
        // Standby: the square clip fills the screen's height, top to bottom; its empty sides run off the edges.
        // The working clip is a wide scene (Muse at a laptop), so it is shown whole instead of cropped at the sides.
        // Settings, Display, Avatar size: 100 fills the height (the sides run off), 0 fits the width (the whole clip shows).
        val zoom = context.getSharedPreferences("gadget_ui", Context.MODE_PRIVATE).getInt("avatar_zoom", 100).coerceIn(0, 100) / 100f
        val full = if (working) min(w, h) else min(w, h) + (maxOf(w, h) - min(w, h)) * zoom
        val fullTop = (h - full) / 2
        val down = min(w, h) * .80f                // moved down under the text
        val downTop = h - down - dp(2)
        val base = full + (down - full) * pushValue
        val baseTop = fullTop + (downTop - fullTop) * pushValue
        if (!sides) {
            // Charm style: bubbles above, the Muse small at the bottom centre.
            val chatTop = h - small - dp(6)
            val size = (base + (small - base) * compactValue).toInt()
            return intArrayOf(size, (baseTop + (chatTop - baseTop) * compactValue).toInt(), (w.toInt() - size) / 2)
        }
        // Sides style: the Muse small in the top right corner, over the bubbles.
        val chat = ChatLayout.avatar(w.toInt(), dp(16))
        val side = base + (chat.side - base) * compactValue
        return intArrayOf(side.toInt(), (baseTop + (chat.top - baseTop) * compactValue).toInt(), ((w - side) / 2 + (chat.left - (w - side) / 2) * compactValue).toInt())
    }
    /** Side of the clip's square. A cutout has to fit the screen's width to read as a shape, so it is held inside it. */
    private fun videoSide(size: Int, screenWidth: Int): Int = when {
        !simple -> (size * AVATAR_VIDEO_FILL).toInt()
        // The circle keeps its size on screen; a tighter cut makes the clip behind it larger.
        paleBackdrop -> (min(size * 1f, screenWidth * .94f) / (1f - cut)).toInt()
        else -> size
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        val size = avatarBox(w.toFloat(), h.toFloat())[0]
        fun exact(value: Int) = MeasureSpec.makeMeasureSpec(value, MeasureSpec.EXACTLY)
        avatar.measure(exact(size), exact(size))
        avatarVideo.measure(exact(videoSide(size, w)), exact(videoSide(size, w)))
        val contentTop = conversationTop(w.toFloat(), h.toFloat())
        scroll.measure(exact(w), exact(h - contentTop - dp(8)))
        status.measure(exact(w - dp(52)), exact(dp(24)))
        captionLabel.measure(MeasureSpec.makeMeasureSpec(w - dp(40), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(dp(30), MeasureSpec.AT_MOST))
        caption.measure(MeasureSpec.makeMeasureSpec(w - dp(36), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec((h * .34f).toInt(), MeasureSpec.AT_MOST))
        overlay?.measure(exact(w), exact(h))
        if (toys.parent != null) toys.measure(exact(w), exact(h))
        if (settingsPanel.parent != null) settingsPanel.measure(exact(w), exact(h))
        if (voiceNotes.parent != null) voiceNotes.measure(exact(w), exact(h))
        if (summaryPanelReady && summaryPanel.parent != null) summaryPanel.measure(exact(w), exact(h))
        if (tray.parent != null) tray.measure(exact(w), exact((h * .5f).toInt()))
        optionsBox.measure(exact(w), MeasureSpec.makeMeasureSpec((h * .62f).toInt(), MeasureSpec.AT_MOST))
        hint.measure(exact(w - dp(20)), exact(dp(36)))
        clearHistory.measure(exact(dp(48)), exact(dp(48)))
        latest.measure(exact(dp(48)), exact(dp(48)))
        volume.measure(exact(w), exact(h))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val w = width.toFloat()
        val h = height.toFloat()
        val box = avatarBox(w, h)
        val size = box[0]
        val avatarTop = box[1]
        avatar.compact = compact
        // In its corner over the conversation the Muse is a circle, so no dark square covers the words.
        val small = simple && compact > .5f
        (small && sides).let { if (it != inCorner) { inCorner = it; shapeVideo(); avatar.clipToOutline = it; avatarVideo.invalidateOutline() } }
        avatar.isClickable = !small // over the conversation, touches go to the words
        val avatarLeft = box[2]
        avatar.layout(avatarLeft, avatarTop, avatarLeft + size, avatarTop + size)
        val video = videoSide(size, width)
        val videoTop = avatarTop + (size - video) / 2
        val videoLeft = avatarLeft + (size - video) / 2
        avatarVideo.layout(videoLeft, videoTop, videoLeft + video, videoTop + video)
        val contentTop = conversationTop(w, h)
        if (simple && !readerOpen) status.layout(dp(26), height - dp(34), width - dp(26), height - dp(12))
        else status.layout(dp(26), contentTop - dp(24), width - dp(26), contentTop)
        val labelTop = dp(22)
        captionLabel.layout((width - captionLabel.measuredWidth) / 2, labelTop, (width + captionLabel.measuredWidth) / 2, labelTop + captionLabel.measuredHeight)
        val captionTop = labelTop + captionLabel.measuredHeight + dp(10)
        caption.layout((width - caption.measuredWidth) / 2, captionTop, (width + caption.measuredWidth) / 2, captionTop + caption.measuredHeight)
        overlay?.layout(0, 0, width, height)
        if (toys.parent != null) toys.layout(0, 0, width, height)
        if (pictureView.parent != null) pictureView.layout(0, 0, width, height)
        if (settingsPanel.parent != null) settingsPanel.layout(0, 0, width, height)
        if (voiceNotes.parent != null) voiceNotes.layout(0, 0, width, height)
        if (summaryPanelReady && summaryPanel.parent != null) summaryPanel.layout(0, 0, width, height)
        if (tray.parent != null) tray.layout(0, height - (height * .5f).toInt(), width, height)
        optionsBox.layout(0, height - optionsBox.measuredHeight, width, height)
        scroll.layout(0, contentTop, width, height - dp(8))
        hint.layout(dp(10), height - dp(53), width - dp(10), height - dp(17))
        if (sides) clearHistory.layout(dp(14), dp(14), dp(62), dp(62)) // top left: the Muse has the right corner
        else clearHistory.layout(width - dp(62), dp(14), width - dp(14), dp(62))
        latest.layout((width - dp(48)) / 2, height - dp(68), (width + dp(48)) / 2, height - dp(20))
        volume.layout(0, 0, width, height)
        if (pageDragging || pageSpringRunning) {
            applyPageVisuals()
        } else if (avatarTransformPendingReset) {
            avatarTransformPendingReset = false
            for (view in listOf<View>(avatar, avatarVideo)) {
                view.scaleX = 1f; view.scaleY = 1f
                view.translationX = 0f; view.translationY = 0f
            }
            avatar.compact = compact
        }
        updateLatestButton()
    }

    private fun conversationTop(w: Float, h: Float) = if (simple) dp(6) else (h * .045f + min(w * .32f, h * .25f) + dp(27)).toInt()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val contentTop = conversationTop(w.toFloat(), h.toFloat())
        transcriptFade.shader = LinearGradient(
            0f, contentTop.toFloat(), 0f, contentTop + dp(24).toFloat(),
            intArrayOf(background, background, Color.TRANSPARENT),
            floatArrayOf(0f, .17f, 1f), Shader.TileMode.CLAMP,
        )
        latestFade.shader = LinearGradient(0f, h - dp(100).toFloat(), 0f, h - dp(72).toFloat(),
            Color.TRANSPARENT, background, Shader.TileMode.CLAMP)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!simple) return
        val activeHorizontal = pageDragging || pageSpringRunning
        val drawMuse = overlay == null && (if (activeHorizontal) kotlin.math.abs(pagePos) < 0.999f else page == 0)
        if (drawMuse) {
            val shift = if (activeHorizontal) -pagePos * width else 0f
            val clipped = activeHorizontal && kotlin.math.abs(pagePos) > 0.001f
            if (clipped) {
                canvas.save()
                val clipLeft = if (pagePos < 0f && conversation) (-pagePos * width).coerceIn(0f, width.toFloat()) else 0f
                val clipRight = if (pagePos > 0f) ((1f - pagePos) * width).coerceIn(0f, width.toFloat()) else width.toFloat()
                canvas.clipRect(clipLeft, 0f, clipRight, height.toFloat())
                canvas.translate(shift, 0f)
            }
            drawHearts(canvas); drawCharge(canvas)
            if (!locked) { drawMusic(canvas); drawPills(canvas) }
            drawLock(canvas)
            if (avatarPhase == Phase.LISTENING) drawListening(canvas)
            if (clipped) canvas.restore()
        } else if (overlay != null && page == 0 && !activeHorizontal && avatarPhase == Phase.LISTENING) {
            drawListening(canvas)
        }
    }
    /** The red waveform badge and microphone the Charm shows while it listens. */
    private fun drawListening(canvas: Canvas) {
        val clock = android.os.SystemClock.uptimeMillis() / 1000.0
        val red = themeAccentBright // the badge takes the Muse's own colour
        val right = width - dp(18).toFloat(); val top = dp(20).toFloat()
        val w = dp(74).toFloat(); val h = dp(44).toFloat()
        dotPaint.color = red
        canvas.save(); canvas.rotate(-18f, right - w / 2, top + h / 2)
        canvas.drawRoundRect(right - w, top, right, top + h, h / 2, h / 2, dotPaint)
        dotPaint.color = MuseTheme.ink
        val bars = 6; val gap = (w - dp(26)) / (bars - 1)
        for (index in 0 until bars) {
            val wave = kotlin.math.abs(sin(clock * 7 + index * 1.1)).toFloat()
            val level = voiceLevels?.invoke()?.getOrNull(0)?.let { (.16f + it * (.5f + .5f * wave)).coerceAtMost(1f) } ?: (.35f + .65f * wave)
            val bar = dp(22) * level; val x = right - w + dp(13) + index * gap
            canvas.drawRoundRect(x - dp(2), top + h / 2 - bar / 2, x + dp(2), top + h / 2 + bar / 2, dp(2).toFloat(), dp(2).toFloat(), dotPaint)
        }
        canvas.restore()
        val cx = right - dp(20); val cy = top + h + dp(34); val r = dp(17).toFloat()
        dotPaint.color = red; canvas.drawCircle(cx, cy, r, dotPaint)
        dotPaint.color = MuseTheme.ink
        canvas.drawRoundRect(cx - dp(4), cy - dp(9), cx + dp(4), cy + dp(3), dp(4).toFloat(), dp(4).toFloat(), dotPaint)
        dotPaint.style = Paint.Style.STROKE; dotPaint.strokeWidth = dp(2).toFloat()
        canvas.drawArc(cx - dp(7), cy - dp(7), cx + dp(7), cy + dp(7), 20f, 140f, false, dotPaint)
        canvas.drawLine(cx, cy + dp(7), cx, cy + dp(10), dotPaint)
        dotPaint.style = Paint.Style.FILL
        postInvalidateOnAnimation()
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        val drawn = super.drawChild(canvas, child, drawingTime)
        if (child === scroll && latest.visibility == View.VISIBLE) {
            val tx = scroll.translationX
            if (tx != 0f) {
                canvas.save()
                canvas.translate(tx, 0f)
                canvas.drawRect(0f, height - dp(100).toFloat(), width.toFloat(), height.toFloat(), latestFade)
                canvas.restore()
            } else {
                canvas.drawRect(0f, height - dp(100).toFloat(), width.toFloat(), height.toFloat(), latestFade)
            }
        }
        if (child === scroll && scroll.scrollY > 0 && !simple) {
            // Cover clipped glyphs at the edge before fading into the readable transcript.
            canvas.drawRect(0f, scroll.top.toFloat(), width.toFloat(), scroll.top + dp(24).toFloat(), transcriptFade)
        }
        return drawn
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (simple && !summaryPanelReady) post(warmSummary)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(warmSummary)
        cancelHorizontalTransition()
        animate().cancel()
        translationX = 0f
        transition?.cancel()
        hideVolume()
        super.onDetachedFromWindow()
    }

    private fun text(value: String, size: Float, color: Int) = TextView(context).apply {
        text = value; textSize = size; setTextColor(color)
        typeface = MuseTheme.sansLight
        includeFontPadding = false
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private enum class Phase { QUIET, LISTENING, THINKING, SPEAKING }

    private inner class VolumeOverlay(context: Context) : View(context) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        private val speaker = Path()
        private var level = 0
        private var steps = 0

        init {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            visibility = View.GONE
        }

        fun setLevel(current: Int, max: Int) {
            level = current
            steps = max
            contentDescription = if (current == 0) "Media volume muted" else "Media volume $current of $max"
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.argb(230, 10, 11, 10))
            val cx = width / 2f
            val cy = height / 2f
            ink.style = Paint.Style.FILL
            ink.color = cream
            ink.textAlign = Paint.Align.CENTER
            ink.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics)
            ink.typeface = MuseTheme.sansLight
            canvas.drawText("V O L U M E", cx, cy - dp(100), ink)

            canvas.save()
            canvas.translate(cx - dp(6), cy - dp(10).toFloat())
            speaker.rewind()
            speaker.moveTo(-dp(42).toFloat(), -dp(14).toFloat())
            speaker.lineTo(-dp(26).toFloat(), -dp(14).toFloat())
            speaker.lineTo(0f, -dp(36).toFloat())
            speaker.lineTo(0f, dp(36).toFloat())
            speaker.lineTo(-dp(26).toFloat(), dp(14).toFloat())
            speaker.lineTo(-dp(42).toFloat(), dp(14).toFloat())
            speaker.close()
            ink.color = if (level == 0) muted else cream
            canvas.drawPath(speaker, ink)
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = dp(5).toFloat()
            ink.strokeCap = Paint.Cap.ROUND
            ink.color = orange
            if (level == 0) {
                canvas.drawLine(dp(14).toFloat(), -dp(12).toFloat(), dp(38).toFloat(), dp(12).toFloat(), ink)
                canvas.drawLine(dp(14).toFloat(), dp(12).toFloat(), dp(38).toFloat(), -dp(12).toFloat(), ink)
            } else if (steps > 0) {
                // One, two, then three sound waves across the lower, middle, and upper thirds.
                repeat((level * 3 + steps - 1) / steps) { index ->
                    val radius = dp(26 + index * 14).toFloat()
                    canvas.drawArc(-radius, -radius, radius, radius, -40f, 80f, false, ink)
                }
            }
            canvas.restore()

            if (steps > 0) {
                val gap = dp(4).toFloat()
                val cell = min(dp(28).toFloat(), (width - dp(52) - gap * (steps - 1)) / steps)
                val left = (width - cell * steps - gap * (steps - 1)) / 2
                val top = cy + dp(70)
                ink.style = Paint.Style.FILL
                repeat(steps) { index ->
                    ink.color = if (index < level) orange else MuseTheme.panelStroke
                    val x = left + index * (cell + gap)
                    canvas.drawRoundRect(x, top, x + cell, top + cell, cell * .2f, cell * .2f, ink)
                }
            }
        }
    }

    private inner class IconButton(context: Context, label: String, private val downArrow: Boolean) : View(context) {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            contentDescription = label
            isFocusable = true
            isClickable = true
        }

        override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.Button"
        }

        override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            ink.style = Paint.Style.FILL
            if (simple && downArrow) {
                ink.color = themeAccentBright; canvas.drawCircle(cx, cy, dp(17).toFloat(), ink)
                ink.style = Paint.Style.STROKE; ink.strokeWidth = dp(3).toFloat(); ink.strokeCap = Paint.Cap.ROUND; ink.strokeJoin = Paint.Join.ROUND; ink.color = MuseTheme.ink
                canvas.drawLine(cx - dp(6), cy - dp(2), cx, cy + dp(4), ink); canvas.drawLine(cx, cy + dp(4), cx + dp(6), cy - dp(2), ink)
                return
            }
            ink.color = if (isPressed) MuseTheme.alpha(themeAccent, 210)
                else if (downArrow) MuseTheme.panel else this@MuseScreen.background
            canvas.drawCircle(cx, cy, dp(22).toFloat(), ink)
            ink.style = Paint.Style.STROKE
            ink.strokeWidth = dp(1).toFloat()
            ink.color = if (downArrow) orange else muted
            if (downArrow) canvas.drawCircle(cx, cy, dp(21).toFloat(), ink)
            ink.strokeWidth = dp(2).toFloat()
            ink.strokeCap = Paint.Cap.ROUND
            ink.strokeJoin = Paint.Join.ROUND
            if (downArrow) {
                canvas.drawLine(cx, cy - dp(8), cx, cy + dp(8), ink)
                canvas.drawLine(cx - dp(6), cy + dp(2), cx, cy + dp(8), ink)
                canvas.drawLine(cx, cy + dp(8), cx + dp(6), cy + dp(2), ink)
            } else {
                canvas.drawLine(cx - dp(8), cy - dp(7), cx + dp(8), cy - dp(7), ink)
                canvas.drawLine(cx - dp(3), cy - dp(11), cx + dp(3), cy - dp(11), ink)
                canvas.drawRoundRect(cx - dp(6).toFloat(), cy - dp(4).toFloat(), cx + dp(6).toFloat(),
                    cy + dp(10).toFloat(), dp(2).toFloat(), dp(2).toFloat(), ink)
                canvas.drawLine(cx - dp(2), cy, cx - dp(2), cy + dp(6), ink)
                canvas.drawLine(cx + dp(2), cy, cx + dp(2), cy + dp(6), ink)
            }
        }
    }

    private inner class VoiceIndicator(private val phase: Phase) : ReplacementSpan() {
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = muted }

        override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?) = dp(24)

        override fun draw(canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float,
            top: Int, y: Int, bottom: Int, paint: Paint) {
            val clock = android.os.SystemClock.uptimeMillis() / 1000.0
            val center = y + (paint.ascent() + paint.descent()) / 2
            if (phase == Phase.LISTENING) {
                ink.style = Paint.Style.FILL
                repeat(4) { index ->
                    val height = dp(4) + dp(12) * ((sin(clock * 6 + index * 1.8) + 1) / 2).toFloat()
                    val left = x + index * dp(6)
                    canvas.drawRoundRect(left, center - height / 2, left + dp(3), center + height / 2,
                        dp(2).toFloat(), dp(2).toFloat(), ink)
                }
            } else {
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = dp(2).toFloat()
                ink.strokeCap = Paint.Cap.ROUND
                val radius = dp(7).toFloat()
                canvas.drawArc(x + dp(2), center - radius, x + dp(2) + radius * 2, center + radius,
                    (clock * 240 % 360).toFloat(), 250f, false, ink)
            }
        }
    }

    private inner class Character(context: Context) : View(context) {
        var charging = false
        var compact = 0f
        var phase = Phase.QUIET
            set(value) { field = value; invalidate() }
        // Only until the account's avatar is fetched: a plain soft disc, no bundled artwork.
        private val builtIn = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888).also { blank ->
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.shader = android.graphics.RadialGradient(120f, 104f, 120f, Color.rgb(96, 104, 120), Color.rgb(44, 48, 58), android.graphics.Shader.TileMode.CLAMP)
            Canvas(blank).drawCircle(120f, 120f, 96f, paint)
        }
        private var bitmap = builtIn
        private var stillPath: String? = null
        private var stillStamp = 0L
        private val stillClip = Path()
        var videoPlaying = false
            set(value) { if (field != value) { field = value; invalidate() } }
        fun stillBitmap(): Bitmap? = bitmap.takeIf { it !== builtIn }
        fun setStill(file: java.io.File?) {
            val stamp = file?.lastModified() ?: 0L
            if (file?.path == stillPath && stamp == stillStamp) return
            stillPath = file?.path; stillStamp = stamp
            bitmap = file?.let { try { BitmapFactory.decodeFile(it.path) } catch (_: Exception) { null } } ?: builtIn
            if (bitmap === builtIn) { stillPath = null; stillStamp = 0L }
            invalidate()
        }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val image = RectF()
        private val source = Rect()
        private val portraitClip = Path()
        private val lightning = Path()
        private var glow: RadialGradient? = null

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            portraitClip.rewind()
            portraitClip.addCircle(w / 2f, h / 2f, w * .38f, Path.Direction.CW)
            glow = RadialGradient(w / 2f, h / 2f, w / 2f, orange, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        }
        fun refreshTheme() {
            if (width > 0) glow = RadialGradient(width / 2f, height / 2f, width / 2f, orange, Color.TRANSPARENT, Shader.TileMode.CLAMP)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val clock = android.os.SystemClock.uptimeMillis() / 1000.0
            val pulse = ((sin(clock * 3) + 1) / 2).toFloat()
            val margin = width * .06f * compact
            image.set(margin, margin, width - margin, height - margin)
            paint.style = Paint.Style.FILL
            paint.alpha = 255
            if (compact > 0f) {
                val center = width / 2f
                val radius = width * .42f
                val glowAlpha = if (phase == Phase.QUIET) 18 else (28 + pulse * 22).toInt()
                paint.shader = glow
                paint.alpha = glowAlpha
                canvas.drawCircle(center, center, width / 2f, paint)
                paint.shader = null
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = dp(1).toFloat()
                paint.color = orange
                paint.alpha = when (phase) {
                    Phase.LISTENING -> (150 + pulse * 100).toInt()
                    Phase.THINKING -> 170
                    else -> 0
                }
                if (phase == Phase.THINKING) canvas.drawArc(center - radius, center - radius,
                    center + radius, center + radius, (clock * 140 % 360).toFloat(), 90f, false, paint)
                else canvas.drawCircle(center, center, radius, paint)
                paint.style = Paint.Style.FILL
                paint.alpha = 255
            }
            // Preserve the whole dolphin, with extra breathing room in conversation mode.
            source.set(0, 0, bitmap.width, bitmap.height)
            canvas.save()
            val animate=preferences.getBoolean("reactive_avatar",true) && ValueAnimator.areAnimatorsEnabled()
            if(animate) {
                val tilt=when(phase){Phase.LISTENING->(sin(clock*2)*5).toFloat();Phase.THINKING->(sin(clock*1.6)*3).toFloat();else->0f}
                canvas.rotate(tilt,width/2f,height/2f)
                val bob=when(phase){Phase.SPEAKING->(sin(clock*8)*height*.018).toFloat();Phase.QUIET->(sin(clock*1.5)*height*.012).toFloat();else->0f}
                canvas.translate(0f,bob)
            }
            val avatarScale = (.85f + .07f * compact) * (if(animate && phase==Phase.LISTENING)1.025f else 1f)
            canvas.scale(avatarScale, avatarScale, width / 2f, height / 2f)
            if (!videoPlaying) {
                if (bitmap !== builtIn) {
                    // A synced still is a square picture with its own backdrop: show it as a circle.
                    stillClip.rewind()
                    stillClip.addOval(image, Path.Direction.CW)
                    canvas.clipPath(stillClip)
                }
                canvas.drawBitmap(bitmap, source, image, paint)
            }
            canvas.restore()
            if (phase == Phase.SPEAKING) {
                paint.color = orange
                // Keep the larger effect inside even the compact conversation portrait.
                val barWidth = dp(5).toFloat()
                val spacing = dp(9).toFloat()
                val groupWidth = spacing * 2 + barWidth
                val left = min(width * .79f, width - groupWidth - dp(3))
                repeat(3) { index ->
                    val bar = voiceLevels?.invoke()?.getOrNull(1)?.let { dp(6) + dp(22) * it } ?: (dp(10) + (dp(16) * ((sin(clock * 7 + index * 1.8) + 1) / 2)).toFloat())
                    val x = left + index * spacing
                    canvas.drawRoundRect(x, height / 2f - bar / 2, x + barWidth, height / 2f + bar / 2,
                        barWidth / 2, barWidth / 2, paint)
                }
            }
            if(animate && charging && phase==Phase.QUIET){
                paint.color=orange;paint.alpha=(180+pulse*75).toInt()
                val boltHeight = min(dp(26).toFloat(), height * .30f)
                val boltWidth = boltHeight * .62f
                val left = min(width * .79f, width - boltWidth - dp(3))
                val top = height * .20f
                lightning.rewind()
                lightning.moveTo(left + boltWidth * .60f, top)
                lightning.lineTo(left, top + boltHeight * .58f)
                lightning.lineTo(left + boltWidth * .43f, top + boltHeight * .58f)
                lightning.lineTo(left + boltWidth * .28f, top + boltHeight)
                lightning.lineTo(left + boltWidth, top + boltHeight * .37f)
                lightning.lineTo(left + boltWidth * .55f, top + boltHeight * .37f)
                lightning.close()
                canvas.drawPath(lightning,paint);paint.alpha=255
            }
            if (isShown && windowVisibility == View.VISIBLE && (phase != Phase.QUIET || animate)) postInvalidateDelayed(33)
        }
    }
}
