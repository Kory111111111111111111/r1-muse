package dev.cameronpak.muser1

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface

/** Local addition: decodes a call's H.264 access units straight onto a surface with the device's own decoder. */
internal class VideoSink(surface: Surface) {
    private val codec = MediaCodec.createDecoderByType("video/avc")
    private val info = MediaCodec.BufferInfo()
    var shown = 0; private set
    var width = 0; private set
    var height = 0; private set
    private var open = true

    init {
        // The real size comes from the stream's own parameter sets; this is only a starting point.
        codec.configure(MediaFormat.createVideoFormat("video/avc", 640, 640), surface, null, 0)
        codec.start()
    }

    /** One access unit in Annex-B form. A unit that cannot be queued is dropped, never waited for. */
    fun write(unit: ByteArray) {
        if (!open) return
        try {
            val index = codec.dequeueInputBuffer(10_000)
            if (index >= 0) {
                val buffer = codec.getInputBuffer(index) ?: return
                if (unit.size <= buffer.capacity()) { buffer.clear(); buffer.put(unit); codec.queueInputBuffer(index, 0, unit.size, System.nanoTime() / 1000, 0) }
                else codec.queueInputBuffer(index, 0, 0, 0, 0)
            }
            while (true) {
                val out = codec.dequeueOutputBuffer(info, 0)
                when {
                    out >= 0 -> { codec.releaseOutputBuffer(out, true); shown++ }
                    out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> codec.outputFormat.let { width = it.getInteger(MediaFormat.KEY_WIDTH); height = it.getInteger(MediaFormat.KEY_HEIGHT) }
                    else -> return
                }
            }
        } catch (_: Exception) {}
    }
    fun close() { if (!open) return; open = false; runCatching { codec.stop() }; runCatching { codec.release() } }
}
