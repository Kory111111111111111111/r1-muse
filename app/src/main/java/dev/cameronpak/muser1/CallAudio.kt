package dev.cameronpak.muser1

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import dev.cameronpak.muser1.transport.VoiceLink
import java.util.concurrent.LinkedBlockingQueue

/**
 * Local addition: the device's microphone and speaker for a call, PCM16LE mono: 24 kHz for a voice call, 48 kHz for a video call.
 * The microphone uses Android's voice-communication source, which applies the device's own echo and noise
 * handling where it has any. Reply audio is played by a thread of its own, so queuing it never blocks the call.
 */
@SuppressLint("MissingPermission")
internal class CallAudio(private val rate: Int = 24000) : VoiceLink.Audio {
    /** Bytes in one frame the microphone hands over: 40 ms at 24 kHz for a voice call, 20 ms at 48 kHz for a video call. */
    private val frameBytes = 1920
    private val format = AudioFormat.ENCODING_PCM_16BIT
    private val record = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO, format,
        maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, format), 1920 * 8))
    private val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(format).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, format), 9600))
        .setTransferMode(AudioTrack.MODE_STREAM).build()
    private val queue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var open = true
    /** How loud the microphone and the speaker are now, 0 to 1, for the screen. */
    @Volatile var micLevel = 0f; private set
    @Volatile var speakerLevel = 0f; private set
    private fun level(pcm: ByteArray, from: Int, length: Int, full: Float): Float {
        var sum = 0.0; var i = from; val end = from + length - 1
        while (i < end) { val v = (pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8); sum += v.toDouble() * v; i += 2 }
        return if (length < 2) 0f else (Math.sqrt(sum / (length / 2)) / full).toFloat().coerceIn(0f, 1f)
    }
    private val player = Thread({
        try {
            while (open) {
                val pcm = queue.poll(120, java.util.concurrent.TimeUnit.MILLISECONDS)
                if (pcm == null) { speakerLevel = 0f; continue }
                // In 40 ms slices, so the level the screen reads follows what is being heard.
                var at = 0
                while (open && at < pcm.size) { val n = minOf(1920, pcm.size - at); speakerLevel = level(pcm, at, n, 5000f); track.write(pcm, at, n); at += n }
            }
        } catch (_: Exception) {}
    }, "muse-call-playback")

    /** False when the microphone or speaker could not be opened. */
    val ready get() = record.state == AudioRecord.STATE_INITIALIZED && track.state == AudioTrack.STATE_INITIALIZED

    fun start() { record.startRecording(); track.play(); player.start() }
    override fun read(): ByteArray? {
        val frame = ByteArray(frameBytes); var at = 0
        while (at < frame.size) { val n = record.read(frame, at, frame.size - at); if (n <= 0) return null; at += n }
        micLevel = level(frame, 0, frame.size, 4000f)
        return frame
    }
    override fun play(pcm: ByteArray) { if (open && queue.size < 400) queue.offer(pcm) }
    override fun flush() { queue.clear(); speakerLevel = 0f; runCatching { track.pause(); track.flush(); if (open) track.play() } }
    fun close() {
        if (!open) return
        open = false; queue.clear(); queue.offer(ByteArray(0))
        runCatching { record.stop() }; record.release()
        runCatching { track.stop() }; track.release()
    }
}
