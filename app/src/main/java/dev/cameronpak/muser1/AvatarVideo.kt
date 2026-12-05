package dev.cameronpak.muser1

import android.content.Context
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import java.io.File

/** Local addition: loops one of the paired Muse's own animation clips, muted, inside a rounded square. */
internal class AvatarVideo(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var file: File? = null
    /** Told when frames start or stop, so the still underneath can hide or show. */
    var onPlaying: (Boolean) -> Unit = {}

    init {
        surfaceTextureListener = this
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, view.width * .24f)
        }
        clipToOutline = true
    }

    private var oneShot: File? = null
    private var afterOneShot: (() -> Unit)? = null
    /** Play a clip once over the looping one, then return to it. */
    fun playOnce(clip: File, done: () -> Unit = {}) {
        if (surface == null) { done(); return }
        oneShot = clip; afterOneShot = done; restart()
    }
    private fun endOneShot() {
        if (oneShot == null) return
        oneShot = null
        val done = afterOneShot; afterOneShot = null
        restart(); done?.invoke()
    }

    private var fileStamp = 0L
    fun play(next: File?) {
        // The same path with a newer file is a refreshed avatar: reload it.
        val stamp = next?.lastModified() ?: 0L
        if (next?.path == file?.path && stamp == fileStamp && (player != null || next == null)) return
        file = next; fileStamp = stamp
        restart()
    }

    private fun restart() {
        release()
        val source = oneShot ?: file
        val target = surface
        if (source == null || target == null) { onPlaying(false); return }
        try {
            player = MediaPlayer().apply {
                setDataSource(source.path)
                setSurface(target)
                isLooping = oneShot == null
                setOnCompletionListener { post { endOneShot() } }
                setVolume(0f, 0f)
                setOnPreparedListener { it.start() }
                setOnInfoListener { _, what, _ ->
                    if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) onPlaying(true)
                    false
                }
                setOnErrorListener { _, what, extra ->
                    Log.w("MuseR1", "avatar: video error $what/$extra for ${source.name}")
                    release(); if (oneShot != null) post { endOneShot() } else onPlaying(false); true
                }
                prepareAsync()
            }
        } catch (error: Exception) {
            Log.w("MuseR1", "avatar: cannot play ${source.name}", error)
            release(); onPlaying(false)
        }
    }

    private fun release() {
        player?.let { try { it.release() } catch (_: Exception) {} }
        player = null
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture); restart()
    }
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        release(); surface?.release(); surface = null; onPlaying(false); return true
    }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
}
