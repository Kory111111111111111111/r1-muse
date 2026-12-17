package dev.cameronpak.muser1

import android.media.MediaCodec
import android.media.MediaFormat
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Local addition: Opus for video calls, through the device's own codecs. A video call's audio is Opus at 48 kHz
 * mono in 20 ms frames (the Muse gadget SDK's linux/src/musegadget/rtc/opus.py), not the raw PCM of a voice call.
 */
internal class OpusEncoder {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    private val info = MediaCodec.BufferInfo()
    private var time = 0L
    private var open = true
    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48000, 1)
        format.setInteger(MediaFormat.KEY_BIT_RATE, 32000)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 4 * 1920)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }
    /** Takes one 20 ms frame of PCM16 (1920 bytes) and hands on each finished Opus packet. */
    fun encode(pcm: ByteArray, packet: (ByteArray) -> Unit) {
        if (!open) return
        try {
            val index = codec.dequeueInputBuffer(20_000)
            if (index >= 0) { codec.getInputBuffer(index)?.apply { clear(); put(pcm) }; codec.queueInputBuffer(index, 0, pcm.size, time, 0); time += 20_000 }
            while (true) {
                val out = codec.dequeueOutputBuffer(info, 0)
                if (out >= 0) {
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0)
                        codec.getOutputBuffer(out)?.let { buffer -> ByteArray(info.size).also { buffer.position(info.offset); buffer.get(it) } }?.let(packet)
                    codec.releaseOutputBuffer(out, false)
                } else if (out != MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) return
            }
        } catch (_: Exception) {}
    }
    fun close() { if (!open) return; open = false; runCatching { codec.stop() }; runCatching { codec.release() } }

    companion object {
        /** How many 48 kHz samples one Opus packet holds, from its first byte (RFC 6716, section 3.1). */
        fun samples(packet: ByteArray): Int {
            if (packet.isEmpty()) return 960
            val toc = packet[0].toInt() and 0xFF; val config = toc shr 3
            val frame = when {
                config < 12 -> intArrayOf(480, 960, 1920, 2880)[config % 4]
                config < 16 -> intArrayOf(480, 960)[config % 2]
                else -> intArrayOf(120, 240, 480, 960)[config % 4]
            }
            val count = when (toc and 3) { 0 -> 1; 1, 2 -> 2; else -> if (packet.size > 1) packet[1].toInt() and 0x3F else 1 }
            return frame * count
        }
    }
}

internal class OpusDecoder {
    private val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    private val info = MediaCodec.BufferInfo()
    private var time = 0L
    private var open = true
    init {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48000, 1)
        // The identification header the decoder asks for, then its two timing values in nanoseconds.
        val head = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).put("OpusHead".toByteArray()).put(1).put(1)
            .putShort(312).putInt(48000).putShort(0).put(0)
        fun nanos(value: Long) = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(value).apply { flip() }
        format.setByteBuffer("csd-0", head.apply { flip() })
        format.setByteBuffer("csd-1", nanos(312L * 1_000_000_000L / 48000))
        format.setByteBuffer("csd-2", nanos(80_000_000L))
        codec.configure(format, null, null, 0)
        codec.start()
    }
    /** One Opus packet in, the PCM16 it decodes to out (mono 48 kHz). May return an empty array while the decoder warms up. */
    fun decode(packet: ByteArray): ByteArray {
        if (!open) return ByteArray(0)
        val pcm = java.io.ByteArrayOutputStream()
        try {
            val index = codec.dequeueInputBuffer(10_000)
            if (index >= 0) { codec.getInputBuffer(index)?.apply { clear(); put(packet) }; codec.queueInputBuffer(index, 0, packet.size, time, 0); time += 20_000 }
            while (true) {
                val out = codec.dequeueOutputBuffer(info, 0)
                if (out >= 0) {
                    if (info.size > 0) codec.getOutputBuffer(out)?.let { buffer -> ByteArray(info.size).also { buffer.position(info.offset); buffer.get(it) } }?.let { pcm.write(it) }
                    codec.releaseOutputBuffer(out, false)
                } else if (out != MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) break
            }
        } catch (_: Exception) {}
        return pcm.toByteArray()
    }
    fun close() { if (!open) return; open = false; runCatching { codec.stop() }; runCatching { codec.release() } }
}
