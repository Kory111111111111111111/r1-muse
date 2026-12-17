/* Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under Apache-2.0. Ported to Kotlin for this app; see PROVENANCE.md. */
package dev.cameronpak.muser1.transport

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Local addition: the connection a realtime voice call runs on, as the Muse gadget SDK describes it
 * (linux/src/musegadget/voice_call.py, esp32/AGENTS.md "Live voice calls"). It is a second Noise connection
 * to the same VM, opened with `app_id` in the upgrade query because the VM refuses calls on a connection
 * without one. It never opens the control stream or sends link.register: the chat connection keeps the
 * device's registration.
 */
internal class VoiceLink(private val client: OkHttpClient, private val vmId: String, private val vmToken: String,
                         private val log: (String) -> Unit) {
    private class Stream { var status = 0; val body = ByteArrayOutputStream(); val head = CompletableDeferred<Int>(); val done = CompletableDeferred<Unit>() }
    private val lock = Any()
    private val ids = AtomicLong(1)
    private val streams = mutableMapOf<Long, Stream>()
    private val ready = CompletableDeferred<Unit>()
    private var ws: WebSocket? = null
    private var handshake: NoiseHandshake? = null
    private var noise: NoiseCipherPair? = null
    @Volatile private var closed = false

    suspend fun open() {
        val url = HttpUrl.Builder().scheme("https").host("hatch.metaaivm.com").addPathSegments("v1/noise")
            .addQueryParameter("vm_id", vmId).addQueryParameter("app_id", "hatch-web").build()
        synchronized(lock) {
            handshake = NoiseHandshake()
            ws = client.newWebSocket(Request.Builder().url(url).header("Authorization", "Bearer $vmToken").build(), Listener())
        }
        withTimeout(35_000) { ready.await() }
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            log("voice: websocket_http_${response.code}")
            synchronized(lock) { if (!closed) webSocket.send(ByteString.of(*handshake!!.message1())) }
        }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            try {
                synchronized(lock) {
                    if (closed) return
                    val h = handshake
                    if (h != null) {
                        val (message3, pair) = h.message3(bytes.toByteArray())
                        noise = pair; handshake = null; h.destroy()
                        check(webSocket.send(ByteString.of(*message3)))
                        ready.complete(Unit)
                    } else {
                        val plain = noise!!.decrypt(bytes.toByteArray()) ?: return
                        handle(WireCodec.decodeResponseEnvelope(plain))
                    }
                }
            } catch (error: Exception) { fail("decode_" + error.javaClass.simpleName) }
        }
        override fun onMessage(webSocket: WebSocket, text: String) = fail("text_frame")
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { if (!closed) fail("websocket_failure_${response?.code ?: 0}_" + t.javaClass.simpleName) }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { if (!closed) fail("websocket_closed_$code") }
    }

    private fun handle(frame: ServiceFrame) {
        val stream = streams[frame.streamId] ?: return
        when (val value = frame.value) {
            is ApplicationResponse -> {
                stream.status = value.status; stream.body.write(value.body); stream.head.complete(value.status)
                if (value.end) { streams.remove(frame.streamId); stream.done.complete(Unit) }
            }
            is BodyChunk -> {
                if (stream.body.size() + value.data.size <= 2 * 1024 * 1024) stream.body.write(value.data)
                if (value.end) { streams.remove(frame.streamId); stream.done.complete(Unit) }
            }
            is Reset -> {
                streams.remove(frame.streamId)
                val error = IllegalStateException("reset ${value.code}")
                stream.head.completeExceptionally(error); stream.done.completeExceptionally(error)
            }
            else -> throw ProtocolException("unexpected response frame")
        }
    }

    private fun fail(reason: String) {
        log("voice: $reason")
        val error = IllegalStateException(reason)
        synchronized(lock) {
            ready.completeExceptionally(error)
            streams.values.forEach { it.head.completeExceptionally(error); it.done.completeExceptionally(error) }
            streams.clear()
        }
        close()
    }

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            ws?.close(1000, null); ws = null
            handshake?.destroy(); handshake = null
            noise?.destroy(); noise = null
        }
    }

    private fun send(frame: ServiceFrame) {
        synchronized(lock) {
            val cipher = noise ?: error("not connected")
            cipher.encrypt(WireCodec.requestEnvelope(frame)).forEach { check(ws?.send(ByteString.of(*it)) == true) }
        }
    }
    private fun begin(method: String, path: String, type: String, body: ByteArray, end: Boolean): Pair<Long, Stream> {
        val id = ids.getAndIncrement(); val stream = Stream()
        synchronized(lock) { check(!closed); streams[id] = stream }
        send(ServiceFrame(id, ApplicationRequest(method, path, listOf(Header("Content-Type", type)), body, end)))
        return id to stream
    }
    private fun line(id: Long, event: JSONObject) = send(ServiceFrame(id, BodyChunk((event.toString() + "\n").toByteArray(), false)))
    /** Takes the whole lines received so far off the stream and returns them. */
    private fun lines(stream: Stream): List<String> = synchronized(lock) {
        val all = stream.body.toByteArray(); val cut = all.lastIndexOf(10.toByte())
        if (cut < 0) return emptyList()
        stream.body.reset(); stream.body.write(all, cut + 1, all.size - cut - 1)
        String(all, 0, cut, Charsets.UTF_8).split('\n').filter { it.isNotBlank() }
    }

    /** One whole request and its reply's status and JSON body. */
    private suspend fun request(method: String, path: String, body: ByteArray? = null, timeoutMs: Long = 20_000): Pair<Int?, JSONObject?> {
        val id = ids.getAndIncrement(); val stream = Stream()
        synchronized(lock) { check(!closed); streams[id] = stream }
        send(ServiceFrame(id, ApplicationRequest(method, path, if (body == null) emptyList() else listOf(Header("Content-Type", "application/json")), body ?: byteArrayOf(), true)))
        val status = withTimeoutOrNull(timeoutMs) { stream.head.await() } ?: return null to null
        withTimeoutOrNull(5_000) { stream.done.await() }
        return status to runCatching { JSONObject(stream.body.toString("UTF-8")) }.getOrNull()
    }

    /**
     * A video call: Muse's live picture of the avatar, and Opus sound both ways. The app owns the microphone,
     * speaker and screen: it is handed the media session to send its microphone's packets on, each video access
     * unit and each of Muse's audio packets. Runs until hangUp(), until the app's `over()` says so, or until the
     * media stops. Returns why it ended. Blocks; call on a thread that may.
     */
    suspend fun videoCall(deviceId: String, onMedia: (CallMedia) -> Unit, onVideo: (ByteArray) -> Unit, onAudio: (ByteArray) -> Unit, over: () -> Boolean): String {
        val callId = java.util.UUID.randomUUID().toString()
        val started = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC)
        val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx")
        var admitted = false
        var media: CallMedia? = null
        var reason = "failed"
        try {
            val (_, endpointJson) = request("GET", "/voice/calls/media-endpoint")
            val endpoint = endpointJson?.takeIf { it.optBoolean("ok") }?.optJSONObject("result") ?: error("no_media_endpoint")
            val host = endpoint.optString("host"); val port = endpoint.optInt("port", 0)
            val vip = CallJoin.ENDPOINT_TYPES[endpoint.optString("vip_type")] ?: error("unknown_endpoint_type")
            require(host.isNotBlank() && port in 1..65535) { "invalid_media_endpoint" }
            val offer = CallJoin.build(null, host, port, vip, video = true)
            val body = JSONObject().put("payload_b64", android.util.Base64.encodeToString(offer.payload, android.util.Base64.NO_WRAP)).put("call_id", callId)
                .put("call_media_type", "video").put("device_id", deviceId).put("proactive_greeting_enabled", false)
                .put("enable_media_to_cosmos", endpoint.optBoolean("enable_media_to_cosmos"))
            admitted = true
            val (_, joinJson) = request("POST", "/voice/calls/join", body.toString().toByteArray(), 35_000)
            val payload = joinJson?.takeIf { it.optBoolean("ok") }?.optJSONObject("result")?.optString("payload_b64").orEmpty()
            require(payload.isNotEmpty()) { "join_refused" }
            val answer = CallJoin.parseResponse(android.util.Base64.decode(payload, android.util.Base64.DEFAULT))
            val session = CallMedia(offer, answer, host, port, onVideo, onAudio)
            media = session
            onMedia(session)
            val connected = session.run(10_000) {
                hangUp || over() || (session.connected && System.currentTimeMillis() - session.lastMedia > 10_000)
            }
            reason = when { hangUp -> "hung_up"; !connected -> "no_route"; over() -> "ended"; else -> "media_stopped" }
            log("voice: video call " + session.stats)
        } catch (error: Exception) { reason = "failed_" + (error.message?.filter { it.isLetterOrDigit() || it == '_' }?.take(40) ?: error.javaClass.simpleName) }
        media?.close()
        if (admitted) try {
            val ended = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).let { if (it.isAfter(started)) it else started.plusNanos(1_000_000) }
            val (status, _) = request("POST", "/voice/end-call", JSONObject().put("call_id", callId).put("call_started_at", started.format(stamp))
                .put("call_ended_at", ended.format(stamp)).toString().toByteArray(), 10_000)
            log("voice: end_call_http=${status ?: "timeout"}")
        } catch (_: Exception) { log("voice: end_call_not_confirmed") }
        close()
        return reason
    }
    /** The microphone and speaker of a call, supplied by the app. PCM16LE mono 24 kHz throughout. */
    interface Audio {
        /** Blocks for one 40 ms frame (1920 bytes) from the microphone; null when the microphone has failed. */
        fun read(): ByteArray?
        /** Queues reply audio for the speaker; never blocks. */
        fun play(pcm: ByteArray)
        /** Drops queued reply audio. */
        fun flush()
    }

    @Volatile private var hangUp = false
    /** Ask a running call to end. */
    fun hangUp() { hangUp = true }

    /**
     * One call, half duplex as the SDK's default is: while Muse's voice is playing, and for a short tail after,
     * the microphone sends silence, so Muse does not hear itself through the speaker. Muse decides where a
     * spoken turn ends. Returns why the call ended. Call on a thread that may block.
     */
    suspend fun call(deviceId: String, audio: Audio, onState: (String) -> Unit, onWords: (String) -> Unit): String {
        val callId = java.util.UUID.randomUUID().toString()
        val started = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC)
        val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSxxx")
        var reason = "failed"
        var admitted = false
        try {
            val (id, stream) = begin("POST", "/voice/realtime?call_id=$callId", "application/x-ndjson; charset=utf-8", byteArrayOf(), false)
            admitted = true
            line(id, JSONObject().put("type", "hatch.voice.call.start").put("call_id", callId).put("device_id", deviceId)
                .put("call_media_type", "audio").put("proactive_greeting_enabled", false))
            line(id, JSONObject().put("type", "hatch.voice.capability.offer").put("end_call_stop", 1))
            val status = withTimeoutOrNull(35_000) { stream.head.await() }
            if (status == null || status !in 200..299) return "refused_${status ?: "timeout"}".also { reason = it }
            onState("connected")
            val silence = ByteArray(1920)
            val kinds = linkedMapOf<String, Int>()      // diagnostic: how many of each event type arrived
            val begun = System.currentTimeMillis()
            var active = begun            // the last time either side made a sound
            var audibleUntil = 0L         // when the reply audio queued so far will have finished playing
            var heard = false             // reply audio has begun: from here its pauses are played too
            var held = false              // Muse asked for the microphone to be held
            var spokeAt = 0L              // the last time the owner's voice was heard
            var state = "connected"       // what the screen is told: listening, speaking or quiet
            loop@ while (true) {
                val frame = audio.read() ?: run { reason = "microphone_failed"; break@loop }
                val now = System.currentTimeMillis()
                val gated = held || now < audibleUntil + 300
                if (!gated && loud(frame, 500)) { active = now; spokeAt = now }
                val next = when { now < audibleUntil -> "speaking"; now - spokeAt < 700 -> "listening"; else -> "quiet" }
                if (next != state) { state = next; onState(next) }
                line(id, JSONObject().put("type", "input_audio_buffer.append")
                    .put("audio", android.util.Base64.encodeToString(if (gated) silence else frame, android.util.Base64.NO_WRAP)).put("send_timestamp_ms", now))
                for (text in lines(stream)) {
                    val event = runCatching { JSONObject(text) }.getOrNull() ?: continue
                    event.optString("type").filter { it.isLetterOrDigit() || it in "._-" }.take(50).let { kinds[it] = (kinds[it] ?: 0) + 1 }
                    when (val type = event.optString("type")) {
                        "continuous_audio_video.delta", "response.output_audio.delta", "response.audio.delta" -> {
                            val encoded = if (type == "continuous_audio_video.delta") event.optJSONObject("audio_delta")?.optString("audio_frames").orEmpty() else event.optString("delta")
                            if (encoded.isEmpty() || encoded.length > 260_000) continue
                            val pcm = runCatching { android.util.Base64.decode(encoded, android.util.Base64.DEFAULT) }.getOrNull() ?: continue
                            if (pcm.isEmpty() || pcm.size % 2 != 0) continue
                            val audible = loud(pcm, 60)
                            if (audible) { heard = true; active = now; audibleUntil = maxOf(audibleUntil, now) + pcm.size / 48 }   // 48 bytes a millisecond
                            if (heard) audio.play(pcm)
                        }
                        "input_audio_buffer.speech_started" -> { active = now; audio.flush(); audibleUntil = 0 }
                        "hatch.voice.switch_input_hold" -> held = event.optBoolean("held")
                        "response.output_audio_transcript.delta" -> event.optString("delta").takeIf { it.isNotEmpty() }?.let(onWords)
                        "conversation.item.added" -> event.optJSONObject("item")?.let { item ->
                            if (item.optString("type") == "session_control" && item.optString("name").trim().lowercase() == "stop") {
                                delay((audibleUntil - now).coerceIn(0, 5200)); reason = "muse_ended"; break@loop
                            }
                        }
                        "error" -> log("voice: error " + event.optJSONObject("error")?.optString("code").orEmpty().filter { it.isLetterOrDigit() || it in "._-" }.take(40))
                    }
                }
                if (hangUp) { reason = "hung_up"; log("voice: events " + kinds.entries.joinToString(",") { "${it.key}x${it.value}" }); break@loop }
                if (stream.done.isCompleted) { reason = "muse_closed"; break@loop }
                if (now - active > 45_000) { reason = "quiet"; break@loop }
                if (now - begun > 300_000) { reason = "time_limit"; break@loop }
            }
        } catch (error: Exception) { reason = "failed_" + (error.message?.filter { it.isLetterOrDigit() || it == '_' }?.take(40) ?: error.javaClass.simpleName) }
        audio.flush()
        if (admitted) try {
            val ended = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC).let { if (it.isAfter(started)) it else started.plusNanos(1_000_000) }
            val body = JSONObject().put("call_id", callId).put("call_started_at", started.format(stamp)).put("call_ended_at", ended.format(stamp))
            val (_, end) = begin("POST", "/voice/end-call", "application/json", body.toString().toByteArray(), true)
            val status = withTimeoutOrNull(10_000) { end.head.await() }
            log("voice: end_call_http=${status ?: "timeout"}")
        } catch (_: Exception) { log("voice: end_call_not_confirmed") }
        close()
        return reason
    }
    /** True when the PCM16LE samples' root mean square is above `level` (0 to 32767). */
    private fun loud(pcm: ByteArray, level: Int): Boolean {
        var sum = 0.0; var i = 0
        while (i + 1 < pcm.size) { val v = (pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8); sum += v.toDouble() * v; i += 2 }
        return pcm.size >= 2 && Math.sqrt(sum / (pcm.size / 2)) > level
    }

}
