package dev.cameronpak.muser1.gadget

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import com.musegadgets.lc3.Lc3Decoder
import com.musegadgets.lc3.Lc3Encoder
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

/**
 * The microphone and speaker of the Bluetooth gadget link: 16 kHz mono, LC3 in 10 ms frames. The microphone opens
 * only from [GadgetSession.Listener.capture], which the session calls after a press on the r1 itself.
 */
@SuppressLint("MissingPermission")
internal class GadgetAudio(private val session: GadgetSession, private val onSpeaking: (Boolean) -> Unit) {
    @Volatile private var capturing = false
    @Volatile private var playing = false
    @Volatile private var draining = false
    private var frameBytes = 40
    private val frames = LinkedBlockingQueue<ByteArray>()
    @Volatile private var micLevel = 0f
    val level get() = micLevel

    fun capture(on: Boolean) {
        if (!on) { capturing = false; return }
        if (capturing) return
        capturing = true
        thread(name = "gadget-mic") {
            val size = maxOf(AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 3200)
            val record = try { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, size) } catch (e: Exception) { android.util.Log.i("Gadget", "microphone failed to open: " + e.javaClass.simpleName); capturing = false; return@thread }
            android.util.Log.i("Gadget", "microphone state " + record.state)
            try {
                record.startRecording()
                val encoder = Lc3Encoder()
                val pcm = ShortArray(160)
                val packet = ByteArray(80); var filled = 0
                while (capturing) {
                    var got = 0
                    while (got < 160 && capturing) { val n = record.read(pcm, got, 160 - got); if (n <= 0) break; got += n }
                    if (got < 160) break
                    var peak = 0; for (s in pcm) { val a = if (s < 0) -s else s.toInt(); if (a > peak) peak = a }
                    micLevel = peak / 32768f
                    encoder.encode(pcm, 0, packet, filled, 40); filled += 40
                    // Two frames a notification: 20 ms of audio, well inside one packet.
                    if (filled == 80) { session.audio(packet.copyOf()); filled = 0 }
                }
                if (filled > 0) session.audio(packet.copyOf(filled))
            } catch (e: Exception) { android.util.Log.i("Gadget", "microphone error: " + e) } finally { try { record.stop() } catch (_: Exception) {}; record.release(); micLevel = 0f }
        }
    }

    fun playStart(bytes: Int) {
        stopNow()
        frameBytes = bytes; playing = true; draining = false
        thread(name = "gadget-speaker") {
            val track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(16000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(16000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), 6400))
                .setTransferMode(AudioTrack.MODE_STREAM).build()
            val decoder = Lc3Decoder()
            val pcm = ShortArray(160)
            var started = false
            try {
                while (playing) {
                    // Never the speaker into an open microphone: hold the reply until the turn has ended.
                    if (capturing) { Thread.sleep(40); continue }
                    val frame = frames.poll(60, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (frame == null) { if (draining) break else continue }
                    if (!started) { track.play(); started = true; onSpeaking(true) }
                    decoder.decode(frame, 0, frame.size, pcm, 0)   // a corrupt frame is concealed inside
                    track.write(pcm, 0, 160)
                }
                if (started && playing) { Thread.sleep(250) }   // let the last buffer leave the speaker
            } catch (_: Exception) {} finally {
                try { track.stop() } catch (_: Exception) {}; track.release()
                val finished = playing && draining
                playing = false; frames.clear()
                if (started) onSpeaking(false)
                if (finished) session.played()
            }
        }
    }
    fun playData(data: ByteArray) { var i = 0; while (i + frameBytes <= data.size) { frames.put(data.copyOfRange(i, i + frameBytes)); i += frameBytes } }
    fun playStop(keep: Boolean) { if (keep && playing) draining = true else stopNow() }
    fun queued(): Pair<Int, Int> { val n = frames.size; return n * frameBytes to n * 10 }
    private fun stopNow() { playing = false; draining = false; frames.clear() }
    fun close() { capturing = false; stopNow() }
}
