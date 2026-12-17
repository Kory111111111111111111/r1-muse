package dev.cameronpak.muser1.gadget

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The device side of the musegadgets Bluetooth protocol (muse-gadget-sdk, protocols/mgcommands.h): one phone
 * connection's commands on Control and audio on Data. It holds no Android types, so it runs in unit tests.
 * Multi-byte integers are little-endian.
 */
internal class GadgetSession(
    private val proofKey: () -> ByteArray?,
    private val battery: () -> Int,
    private val send: (control: Boolean, bytes: ByteArray) -> Unit,
    private val log: (String) -> Unit = {},
    private val nonce: () -> ByteArray = { ByteArray(16).also(SecureRandom()::nextBytes) },
    /** The device's own node id and token pair, handed to the owner's phone only inside a sealed session. Never logged. */
    private val credentials: () -> Triple<String, String, String>? = { null },
    private val saveTokens: (access: String, refresh: String) -> Boolean = { _, _ -> false },
    /** The most bytes one notification may carry (ATT_MTU - 3). */
    private val room: () -> Int = { 97 },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    interface Listener {
        /** The phone's view of the turn: idle, thinking, responding, done or error. */
        fun assistantState(state: Int) {}
        fun proved(matched: Boolean) {}
        fun ready() {}
        /** The phone has gone, or its session was reset. */
        fun ended() {}
        /** Open or close the microphone. While open, the owner hands LC3 frames to [audio]. */
        fun capture(on: Boolean) {}
        /** A reply stream opened: LC3 at 16 kHz, 10 ms frames of [frameBytes]. */
        fun playStart(frameBytes: Int) {}
        fun playData(frames: ByteArray) {}
        /** keep: play what is held, then call [played]. Otherwise stop now. */
        fun playStop(keep: Boolean) {}
        /** Encoded bytes held and not yet played, and the same as milliseconds. */
        fun playQueued(): Pair<Int, Int> = 0 to 0
        /** The tunnel to Muse through the phone opened: a new session, nothing carried over from an earlier one. */
        fun tunnelOpened() {}
        /** The tunnel is not open (any more). [state] is the phone's reason, see the protocol's session states. */
        fun tunnelClosed(state: Int) {}
        /** One whole message from Muse through the tunnel. */
        fun tunnelMessage(message: ByteArray) {}
    }
    var listener: Listener = object : Listener {}

    var proved = false; private set
    var pushToTalk = false; private set
    var captureCodec = LC3; private set
    var captureRate = 16000; private set
    var captureKbps = 32; private set
    var speakerVolume = 80
    var clientApp = ""; private set
    private var pending: Pair<ByteArray, ByteArray>? = null   // client nonce, device nonce
    private var sealKeys: Pair<ByteArray, ByteArray>? = null  // from the matching proof's nonces; one sealed session each
    private var sealOpen = false
    private var sealedSaved = false
    private var outCounter = 0
    private var inCounter = 0
    private var update: java.io.ByteArrayOutputStream? = null
    private var updateTotal = 0
    // The tunnel: this r1's own Muse session, carried by the phone (the protocol's device session).
    private var clientMax = 0
    private var clientWindow = 0
    private var sendCredit = 0L
    var tunnelOpen = false; private set
    private var tunnelWanted = false
    private var askAgainAt = 0L
    private var askDelay = 1000L
    private var incoming: java.io.ByteArrayOutputStream? = null
    private var incomingTotal = 0
    private val outgoing = ArrayDeque<ByteArray>()
    private var controlOn = false
    private var dataOn = false
    private var statusAsked = false
    private var pressedAt = 0L
    var capturing = false; private set
    private var buttonTurn = false
    var streaming = false; private set
    private var streamFrame = 40
    private var received = 0L

    fun reset() { val was = statusAsked
        if (capturing) { capturing = false; listener.capture(false) }; if (streaming) { streaming = false; listener.playStop(false) }
        buttonTurn = false; pressedAt = 0; sealKeys = null; sealOpen = false; update = null; endTunnel(0, tell = was); proved = false; pushToTalk = false; pending = null; controlOn = false; dataOn = false; statusAsked = false; clientApp = "" ; if (was) listener.ended() }
    fun subscribed(control: Boolean, on: Boolean) { if (control) controlOn = on else dataOn = on }
    val ready get() = controlOn && dataOn && statusAsked

    @Synchronized fun onControl(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val command = bytes[0].toInt() and 255
        val body = bytes.copyOfRange(1, bytes.size)
        // Proof messages are never logged past their kind.
        log("< " + if (command == TOKEN_PROOF) "proof ${body.firstOrNull()}" else hex(bytes))
        when (command) {
            REQUEST_STATUS -> status()
            TOKEN_PROOF -> proof(body)
            GET_SETTINGS -> getSettings(body)
            SET_SETTINGS -> setSettings(body)
            DEVICE_ACTION -> action(body)
            START_MIC -> when {
                proofKey() != null && !proved -> error(START_MIC, PROOF_REQUIRED)
                clock() - pressedAt > 5000 || pressedAt == 0L -> error(START_MIC, PRESS_REQUIRED)
                else -> beginCapture()
            }
            STOP_MIC -> endCapture()
            STREAM_AUDIO -> stream(body)
            SESSION -> session(body)
            // The phone names which stream its next Data writes belong to. Only reply audio is taken, so there is
            // nothing to switch, and the protocol says this is never answered.
            CHANGE_DATA_TYPE -> {}
            ASSISTANT_STATE -> if (body.isNotEmpty()) listener.assistantState(body[0].toInt() and 255)
            else -> { log("unhandled command $command (${bytes.size} bytes)"); error(command, UNSUPPORTED) }
        }
    }

    fun onData(bytes: ByteArray) {
        if (!streaming) return
        received += bytes.size
        val (held, _) = listener.playQueued()
        // Whole frames only, and only within the room last offered: anything else is dropped but still counted.
        if (bytes.isEmpty() || bytes.size % streamFrame != 0 || held + bytes.size > BUFFER) { log("dropped ${bytes.size} bytes of reply audio"); return }
        listener.playData(bytes)
    }

    /** The talk button went down on the r1. */
    fun talkDown() {
        pressedAt = clock()
        if (!ready) return
        if (streaming) { streaming = false; listener.playStop(false); control(byteArrayOf(STREAM_AUDIO.toByte(), 3, 1)) }
        control(byteArrayOf(GESTURE.toByte(), 0))
        buttonTurn = true
        if (pushToTalk && (proved || proofKey() == null)) beginCapture()
    }
    fun talkUp() {
        if (!ready || !buttonTurn) return
        buttonTurn = false
        control(byteArrayOf(GESTURE.toByte(), 1))
        endCapture()
    }
    /** LC3 frames from the microphone, whole frames only. */
    fun audio(frames: ByteArray) { if (capturing) { sentAudio += frames.size; send(false, frames) } }
    /** Call about every 250 ms while a reply stream is open. */
    fun tick() { if (streaming) bufferUpdate(); retryTunnel() }

    /** Ask the phone to open, or close, this r1's Muse session. Asked again with a growing wait while it stays wanted. */
    @Synchronized fun wantTunnel(on: Boolean) {
        if (tunnelWanted == on) return
        tunnelWanted = on; askDelay = 1000; askAgainAt = 0
        if (!sealOpen) return
        if (on && !tunnelOpen) askOpen()
        if (!on) { send(true, byteArrayOf(SESSION.toByte(), 2, 0)); endTunnel(0, tell = true) }
    }
    private fun askOpen() {
        log("> session open_request")
        send(true, byteArrayOf(SESSION.toByte(), 2, 1))
        askAgainAt = clock() + 15_000.coerceAtLeast(askDelay.toInt())
    }
    @Synchronized private fun retryTunnel() {
        if (tunnelWanted && sealOpen && !tunnelOpen && askAgainAt != 0L && clock() >= askAgainAt) askOpen()
    }
    private fun endTunnel(state: Int, tell: Boolean) {
        val was = tunnelOpen
        tunnelOpen = false; incoming = null; outgoing.clear(); sendCredit = clientWindow.toLong()
        if (was && tell) listener.tunnelClosed(state)
    }
    /** One whole message for Muse. False if the tunnel is not open or the message is larger than the phone takes. */
    @Synchronized fun tunnelSend(message: ByteArray): Boolean {
        val keys = sealKeys
        if (!tunnelOpen || keys == null || message.size + 20 > clientMax) return false
        outgoing += fragments(3, seal(keys.first, keys.second, 1, outCounter++, message))
        pump(); return true
    }
    /** The most bytes of one message the phone takes through the tunnel, less the sealing. */
    val tunnelMax get() = (clientMax - 20).coerceAtLeast(0)
    private fun pump() {
        while (outgoing.isNotEmpty()) {
            val next = outgoing.first()
            val payload = next.size - if (next[2].toInt() and 1 != 0) 7 else 3
            if (payload > sendCredit) return
            sendCredit -= payload; outgoing.removeFirst(); send(true, next)
        }
    }
    private fun tunnelData(body: ByteArray) {
        val keys = sealKeys
        if (!tunnelOpen || keys == null) { error(SESSION, INVALID_VALUE); return }
        if (body.size < 2) { error(SESSION, INVALID_LENGTH); return }
        val flags = body[1].toInt() and 255
        if (flags and 4 == 0) { error(SESSION, INSECURE); return }
        var at = 2
        if (flags and 1 != 0) {
            if (body.size < 6 || incoming != null) { incoming = null; error(SESSION, INVALID_VALUE); return }
            incomingTotal = ByteBuffer.wrap(body, 2, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (incomingTotal !in 20..DEVICE_MAX) { error(SESSION, INVALID_VALUE); return }
            incoming = java.io.ByteArrayOutputStream(incomingTotal); at = 6
        }
        val buffer = incoming ?: run { error(SESSION, INVALID_VALUE); return }
        if (body.size <= at || buffer.size() + body.size - at > incomingTotal) { incoming = null; error(SESSION, INVALID_VALUE); return }
        buffer.write(body, at, body.size - at)
        if (flags and 2 == 0) return
        incoming = null
        val blob = buffer.toByteArray()
        // Every byte handled is given back, so the phone may send that much again.
        send(true, byteArrayOf(SESSION.toByte(), 4) + u32(blob.size.toLong()))
        val plain = if (blob.size == incomingTotal) unsealNext(keys, blob) else null
        if (plain == null) { log("tunnel: a message failed its check"); error(SESSION, INVALID_VALUE); return }
        listener.tunnelMessage(plain)
    }
    /** The phone's messages take counters in order. One may be skipped when the phone gave a message up. */
    private fun unsealNext(keys: Pair<ByteArray, ByteArray>, blob: ByteArray): ByteArray? {
        val counter = ByteBuffer.wrap(blob, 0, 4).int
        if (counter < inCounter || counter > inCounter + 255) return null
        val plain = unseal(keys.first, keys.second, 2, counter, blob) ?: return null
        inCounter = counter + 1
        return plain
    }
    /** The reply has played to its end after a keep. */
    fun played() { if (streaming) { streaming = false; control(byteArrayOf(STREAM_AUDIO.toByte(), 3, 0)) } }

    private fun beginCapture() {
        if (capturing) return
        capturing = true; sentAudio = 0
        control(byteArrayOf(CHANGE_DATA_TYPE.toByte(), captureCodec.toByte()) + u16(captureRate) + byteArrayOf(1) + u16(frameBytes()) + u16(10000))
        listener.capture(true)
    }
    private fun endCapture() {
        if (!capturing) return
        capturing = false
        listener.capture(false)
        log("turn audio: $sentAudio bytes")
        control(byteArrayOf(STOP_MIC.toByte()))
    }

    private fun stream(body: ByteArray) {
        if (body.isEmpty()) { error(STREAM_AUDIO, INVALID_LENGTH); return }
        when (body[0].toInt() and 255) {
            0 -> control(byteArrayOf(STREAM_AUDIO.toByte(), 1, 5, 1, 1, LC3.toByte(), 2) + u32(BUFFER.toLong()) +
                byteArrayOf(3, 1) + u32(16000L) + byteArrayOf(4) + u16(64) + byteArrayOf(5, 1))
            2 -> {
                if (proofKey() != null && !proved) { error(STREAM_AUDIO, PROOF_REQUIRED); return }
                var codec = -1; var rate = 16000L; var frame = 0; var kbps = 0
                val count = if (body.size > 1) body[1].toInt() and 255 else 0
                var i = 2
                try { repeat(count) { when (body[i].toInt() and 255) {
                    1 -> { codec = body[i + 1].toInt() and 255; i += 2 }
                    2 -> { rate = ByteBuffer.wrap(body, i + 1, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL; i += 5 }
                    3 -> { kbps = ByteBuffer.wrap(body, i + 1, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff; i += 3 }
                    4 -> i += 2
                    5 -> { frame = ByteBuffer.wrap(body, i + 1, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xffff; i += 3 }
                    else -> return@repeat
                } } } catch (_: Exception) { error(STREAM_AUDIO, INVALID_LENGTH); return }
                if (codec != LC3) { error(STREAM_AUDIO, UNSUPPORTED); return }
                if (frame == 0) frame = if (kbps > 0) kbps * 10000 / 8000 else 40
                if (rate != 16000L || frame !in 20..80) { error(STREAM_AUDIO, INVALID_VALUE); return }
                log("reply stream: frame $frame bytes")
                if (streaming) { listener.playStop(false); control(byteArrayOf(STREAM_AUDIO.toByte(), 3, 1)) }
                streaming = true; streamFrame = frame; received = 0
                listener.playStart(frame)
                bufferUpdate()
            }
            3 -> {
                val keep = body.size > 1 && body[1].toInt() == 0
                if (!streaming) { control(byteArrayOf(STREAM_AUDIO.toByte(), 3, if (keep) 0 else 1)); return }
                if (keep) listener.playStop(true)
                else { streaming = false; listener.playStop(false); control(byteArrayOf(STREAM_AUDIO.toByte(), 3, 1)) }
            }
            4 -> bufferUpdate()
            else -> error(STREAM_AUDIO, UNSUPPORTED)
        }
    }
    /** The device session, credentials only: the phone asks for this r1's token pair so it can run a turn as the r1. */
    private fun session(body: ByteArray) {
        if (body.isEmpty()) { error(SESSION, INVALID_LENGTH); return }
        when (body[0].toInt() and 255) {
            0 -> {
                val keys = sealKeys; val own = credentials()
                val sealed = body.size >= 11 && (body[10].toInt() and 1) != 0
                when {
                    proofKey() == null || own == null -> error(SESSION, NOT_FOUND)
                    !proved || keys == null || (sealed && sealOpen) -> error(SESSION, PROOF_REQUIRED)
                    !sealed -> error(SESSION, INSECURE)
                    body.size < 10 || body[1].toInt() != 1 -> error(SESSION, INVALID_VALUE)
                    else -> {
                        sealOpen = true; outCounter = 0; inCounter = 0; update = null
                        clientMax = ByteBuffer.wrap(body, 2, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceIn(0, 16 * 1024 * 1024)
                        clientWindow = ByteBuffer.wrap(body, 6, 4).order(ByteOrder.LITTLE_ENDIAN).int.coerceIn(0, clientMax)
                        endTunnel(0, tell = true)
                        sealedSaved = (body[10].toInt() and 2) != 0
                        send(true, byteArrayOf(SESSION.toByte(), 0, 1) + u32(DEVICE_MAX.toLong()) + u32(DEVICE_MAX.toLong()) + byteArrayOf(if (sealedSaved) 3 else 1))
                        log("> session hello")
                        // Written by hand in the order the protocol names; the tokens hold no characters that need escaping.
                        val text = "{\"node_id\":\"${own.first}\",\"access_token\":\"${own.second}\",\"refresh_token\":\"${own.third}\"}"
                        fragments(6, seal(keys.first, keys.second, 1, outCounter++, text.toByteArray())).forEach { send(true, it) }
                        log("> session credentials (sealed)")
                        if (tunnelWanted) askOpen()
                    }
                }
            }
            7 -> {
                val keys = sealKeys
                if (!sealOpen || keys == null) { error(SESSION, PROOF_REQUIRED); return }
                if (body.size < 2) { error(SESSION, INVALID_LENGTH); return }
                val flags = body[1].toInt() and 255
                if (flags and 4 == 0) { error(SESSION, INSECURE); return }
                var at = 2
                if (flags and 1 != 0) {
                    if (body.size < 6) { error(SESSION, INVALID_LENGTH); return }
                    updateTotal = ByteBuffer.wrap(body, 2, 4).order(ByteOrder.LITTLE_ENDIAN).int
                    if (updateTotal !in 20..4096) { error(SESSION, INVALID_LENGTH); return }
                    update = java.io.ByteArrayOutputStream(); at = 6
                }
                val buffer = update ?: run { error(SESSION, INVALID_VALUE); return }
                buffer.write(body, at, body.size - at)
                if (flags and 2 == 0) return
                update = null
                val blob = buffer.toByteArray()
                val plain = if (blob.size == updateTotal) unseal(keys.first, keys.second, 2, inCounter, blob) else null
                if (plain == null) { error(SESSION, INVALID_VALUE); return }
                inCounter++
                var saved = false; var refresh = ""
                try {
                    val json = org.json.JSONObject(String(plain, Charsets.UTF_8))
                    val access = json.getString("access_token"); refresh = json.getString("refresh_token")
                    saved = access.isNotEmpty() && refresh.isNotEmpty() && saveTokens(access, refresh)
                } catch (_: Exception) {}
                log("session credentials update saved=$saved")
                if (sealedSaved) {
                    val answer = if (saved) byteArrayOf(1) + MessageDigest.getInstance("SHA-256").digest(refresh.toByteArray()).copyOf(8) else ByteArray(9)
                    fragments(8, seal(keys.first, keys.second, 1, outCounter++, answer)).forEach { send(true, it) }
                } else send(true, byteArrayOf(SESSION.toByte(), 8, if (saved) 1 else 0))
            }
            1 -> {
                if (!sealOpen) { error(SESSION, INVALID_VALUE); return }
                if (body.size < 4) { error(SESSION, INVALID_LENGTH); return }
                val state = body[1].toInt() and 255
                log("< session state $state")
                // Any state starts from nothing: partial messages, the queue and the credit all go.
                endTunnel(state, tell = state != 2)
                when (state) {
                    // The phone may open the session unasked. With a connection of its own this r1 has no use for a
                    // second one, so it asks the phone to close it again.
                    2 -> if (tunnelWanted) { tunnelOpen = true; askAgainAt = 0; askDelay = 1000; listener.tunnelOpened() }
                        else { log("> session open_request 0 (not needed)"); send(true, byteArrayOf(SESSION.toByte(), 2, 0)) }
                    1 -> askAgainAt = clock() + 20_000
                    // Not enrolled, refused or too large: asking again cannot fix these.
                    4, 5, 6 -> askAgainAt = 0
                    else -> if (tunnelWanted) { askAgainAt = clock() + askDelay; askDelay = (askDelay * 2).coerceAtMost(if (state == 3) 15_000 else 60_000) }
                }
            }
            3 -> tunnelData(body)
            4 -> { if (body.size < 5) { error(SESSION, INVALID_LENGTH); return }
                sendCredit += ByteBuffer.wrap(body, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL; pump() }
            5 -> incoming = null
            else -> { log("unhandled session command ${body[0].toInt() and 255}"); error(SESSION, UNSUPPORTED) }
        }
    }
    private fun fragments(sub: Int, payload: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>(); var i = 0; var first = true
        val max = room().coerceIn(20, 509)
        while (first || i < payload.size) {
            val n = minOf(payload.size - i, max - if (first) 7 else 3)
            val last = i + n >= payload.size
            val flags = (if (first) 1 else 0) or (if (last) 2 else 0) or 4
            out += byteArrayOf(SESSION.toByte(), sub.toByte(), flags.toByte()) + (if (first) u32(payload.size.toLong()) else ByteArray(0)) + payload.copyOfRange(i, i + n)
            i += n; first = false
        }
        return out
    }

    private fun bufferUpdate() {
        val (held, ms) = listener.playQueued()
        control(byteArrayOf(STREAM_AUDIO.toByte(), 5) + u32((BUFFER - held).coerceAtLeast(0).toLong()) + u32(received) + u16(ms.coerceIn(0, 0xfffe)))
    }

    private fun status() {
        statusAsked = true
        control(byteArrayOf(CHANGE_DATA_TYPE.toByte(), captureCodec.toByte()) + u16(captureRate) + byteArrayOf(1) + u16(frameBytes()) + u16(10000))
        control(byteArrayOf(SUPPORTED_FEATURES.toByte(), START_MIC.toByte(), STOP_MIC.toByte(), REQUEST_STATUS.toByte(), STREAM_AUDIO.toByte(),
            DEVICE_ACTION.toByte(), TOKEN_PROOF.toByte(), GET_SETTINGS.toByte(), SET_SETTINGS.toByte(), ASSISTANT_STATE.toByte(), SESSION.toByte()))
        // Sealed (1). Client refreshes (2): the phone may swap the token pair for a new one, and must write the new
        // pair back, or this r1's copy would be dead. Not "credentials only": the phone can also carry this r1's own
        // Muse session, which the r1 asks for when it has no connection of its own.
        control(byteArrayOf(SUPPORTED_FEATURES.toByte(), SUB_FEATURE.toByte(), SESSION.toByte(), 3))
        control(byteArrayOf(SUPPORTED_FEATURES.toByte(), SUB_FEATURE.toByte(), START_MIC.toByte(), LC3.toByte()))
        control(byteArrayOf(SUPPORTED_FEATURES.toByte(), SUB_FEATURE.toByte(), SET_SETTINGS.toByte(),
            SPEC_VERSION.toByte(), PUSH_TO_TALK.toByte(), AUDIO_CODEC.toByte(), SPEAKER_VOLUME.toByte(), CLIENT_APP.toByte()))
        if (ready) listener.ready()
    }

    private fun proof(body: ByteArray) {
        if (body.isEmpty()) { error(TOKEN_PROOF, INVALID_LENGTH); return }
        when (body[0].toInt()) {
            0 -> {
                val key = proofKey()
                if (key == null) { error(TOKEN_PROOF, NOT_FOUND); return }
                if (body.size != 17) { error(TOKEN_PROOF, INVALID_LENGTH); return }
                val client = body.copyOfRange(1, 17); val device = nonce()
                pending = client to device
                control(byteArrayOf(TOKEN_PROOF.toByte(), 1) + device + hmac(key, DEVICE_LABEL + client + device))
            }
            2 -> {
                val key = proofKey(); val nonces = pending
                if (key == null || nonces == null) { error(TOKEN_PROOF, INVALID_VALUE); return }
                if (body.size != 33) { error(TOKEN_PROOF, INVALID_LENGTH); return }
                pending = null
                val matched = MessageDigest.isEqual(body.copyOfRange(1, 33), hmac(key, CLIENT_LABEL + nonces.first + nonces.second))
                proved = matched
                sealOpen = false; update = null
                sealKeys = if (matched) credentials()?.let { sealKeys(key, nonces.first, nonces.second, it.first) } else null
                control(byteArrayOf(TOKEN_PROOF.toByte(), 3, if (matched) 1 else 0))
                listener.proved(matched)
            }
            // Forgetting the gadget from the phone is not taken over Bluetooth yet: it is done in the r1's settings.
            else -> error(TOKEN_PROOF, UNSUPPORTED)
        }
    }

    private fun getSettings(body: ByteArray) {
        var out = byteArrayOf(GET_SETTINGS.toByte())
        for (b in body) when (b.toInt() and 255) {
            SPEC_VERSION -> out += byteArrayOf(SPEC_VERSION.toByte(), 1)
            PUSH_TO_TALK -> out += byteArrayOf(PUSH_TO_TALK.toByte(), if (pushToTalk) 1 else 0)
            AUDIO_CODEC -> out += byteArrayOf(AUDIO_CODEC.toByte(), captureCodec.toByte())
            SPEAKER_VOLUME -> out += byteArrayOf(SPEAKER_VOLUME.toByte(), speakerVolume.toByte())
            else -> log("get_settings: unknown ${b.toInt() and 255}")
        }
        control(out)
    }

    private fun setSettings(body: ByteArray) {
        var i = 0
        while (i < body.size) {
            val parameter = body[i].toInt() and 255
            val left = body.size - i - 1
            when (parameter) {
                PUSH_TO_TALK -> { if (left < 1) break; pushToTalk = body[i + 1].toInt() != 0; i += 2 }
                AUDIO_CODEC -> { if (left < 1) break
                    // LC3 is the only codec captured here; another choice is refused and LC3 stays.
                    if ((body[i + 1].toInt() and 255) != LC3) error(SET_SETTINGS, INVALID_VALUE); i += 2 }
                SPEAKER_VOLUME -> { if (left < 1) break; speakerVolume = (body[i + 1].toInt() and 255).coerceIn(0, 100); i += 2 }
                CLIENT_APP -> {
                    if (left < 1) break
                    val nameLength = body[i + 1].toInt() and 255
                    if (left < 2 + nameLength) break
                    val versionLength = body[i + 2 + nameLength].toInt() and 255
                    if (left < 2 + nameLength + versionLength) break
                    clientApp = String(body, i + 2, nameLength, Charsets.UTF_8) + " " + String(body, i + 3 + nameLength, versionLength, Charsets.UTF_8)
                    i += 3 + nameLength + versionLength
                }
                else -> { log("set_settings: unknown $parameter"); error(SET_SETTINGS, UNSUPPORTED); return }
            }
        }
    }

    private fun action(body: ByteArray) {
        if (body.isEmpty()) { error(DEVICE_ACTION, INVALID_LENGTH); return }
        when (body[0].toInt() and 255) {
            8 -> control(byteArrayOf(DEVICE_ACTION.toByte(), 9) + u16(0) + u16(0) + byteArrayOf(battery().coerceIn(0, 100).toByte()) +
                u16(0) + u16(0) + u16(0) + u32(0) + byteArrayOf(2))
            18 -> {}   // set_unix_time: the r1 keeps its own clock
            else -> { log("unhandled device action ${body[0].toInt() and 255}"); error(DEVICE_ACTION, UNSUPPORTED) }
        }
    }

    private fun frameBytes() = captureKbps * 10000 / 8000
    private fun control(bytes: ByteArray) { log("> " + if ((bytes[0].toInt() and 255) == TOKEN_PROOF) "proof ${bytes[1]}" else hex(bytes)); send(true, bytes) }
    private fun hex(bytes: ByteArray) = bytes.take(28).joinToString("") { "%02x".format(it) } + if (bytes.size > 28) "… (${bytes.size})" else ""
    private var sentAudio = 0
    private fun error(command: Int, code: Int) = control(byteArrayOf(ERROR.toByte(), command.toByte(), 1) + u16(code))

    companion object {
        const val CHANGE_DATA_TYPE = 8; const val REQUEST_STATUS = 10; const val GESTURE = 11; const val SUPPORTED_FEATURES = 16
        const val ERROR = 25; const val STREAM_AUDIO = 29; const val DEVICE_ACTION = 30; const val TOKEN_PROOF = 34
        const val GET_SETTINGS = 63; const val SET_SETTINGS = 65; const val ASSISTANT_STATE = 0x83; const val SUB_FEATURE = 0xFE
        const val START_MIC = 1; const val STOP_MIC = 2
        const val LC3 = 19; const val PCM = 6
        const val SPEC_VERSION = 0; const val PUSH_TO_TALK = 2; const val AUDIO_CODEC = 7; const val SPEAKER_VOLUME = 10; const val CLIENT_APP = 19
        const val UNSUPPORTED = 1; const val INVALID_LENGTH = 2; const val INVALID_VALUE = 3; const val BUSY = 4; const val NOT_FOUND = 5
        const val PROOF_REQUIRED = 6; const val INSECURE = 7; const val PRESS_REQUIRED = 9
        const val SESSION = 0x89
        /** Encoded reply audio held at most: 4 s at 32 kb/s. */
        const val BUFFER = 16000
        /** The largest message, and the most unconsumed bytes, this r1 takes through the tunnel. */
        const val DEVICE_MAX = 1024 * 1024
        private val DEVICE_LABEL = "mg token proof v1 device".toByteArray()
        private val CLIENT_LABEL = "mg token proof v1 client".toByteArray()

        fun u16(value: Int): ByteArray = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort()).array()
        fun u32(value: Long): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value.toInt()).array()
        fun hmac(key: ByteArray, value: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(value) }

        private fun be32(value: Int) = ByteBuffer.allocate(4).putInt(value).array()
        /** enc_key and mac_key = HKDF-SHA256(salt "mg session seal v1", IKM K, info client nonce, device nonce, node_id, 64). */
        fun sealKeys(key: ByteArray, clientNonce: ByteArray, deviceNonce: ByteArray, nodeId: String): Pair<ByteArray, ByteArray> {
            val prk = hmac("mg session seal v1".toByteArray(), key)
            val info = clientNonce + deviceNonce + nodeId.toByteArray()
            val first = hmac(prk, info + byteArrayOf(1)); val second = hmac(prk, first + info + byteArrayOf(2))
            return first to second
        }
        private fun stream(encKey: ByteArray, direction: Int, counter: Int, size: Int): ByteArray {
            val head = "mg session seal v1 stream".toByteArray() + byteArrayOf(direction.toByte()) + be32(counter)
            var out = ByteArray(0); var i = 0
            while (out.size < size) out += hmac(encKey, head + be32(i++))
            return out.copyOf(size)
        }
        private fun tag(macKey: ByteArray, direction: Int, counter: Int, cipher: ByteArray) =
            hmac(macKey, "mg session seal v1 tag".toByteArray() + byteArrayOf(direction.toByte()) + be32(counter) + be32(cipher.size) + cipher).copyOf(16)
        /** counter (uint32, big-endian), ciphertext, tag (16 bytes). Direction 1 is device to client, 2 client to device. */
        fun seal(encKey: ByteArray, macKey: ByteArray, direction: Int, counter: Int, plain: ByteArray): ByteArray {
            val pad = stream(encKey, direction, counter, plain.size)
            val cipher = ByteArray(plain.size) { (plain[it].toInt() xor pad[it].toInt()).toByte() }
            return be32(counter) + cipher + tag(macKey, direction, counter, cipher)
        }
        fun unseal(encKey: ByteArray, macKey: ByteArray, direction: Int, expected: Int, sealed: ByteArray): ByteArray? {
            if (sealed.size < 20) return null
            val counter = ByteBuffer.wrap(sealed, 0, 4).int
            val cipher = sealed.copyOfRange(4, sealed.size - 16)
            if (counter != expected || !MessageDigest.isEqual(sealed.copyOfRange(sealed.size - 16, sealed.size), tag(macKey, direction, counter, cipher))) return null
            val pad = stream(encKey, direction, counter, cipher.size)
            return ByteArray(cipher.size) { (cipher[it].toInt() xor pad[it].toInt()).toByte() }
        }

        /** K = HKDF-SHA256(salt "mg token proof v1", IKM access token, info node_id, 32 bytes). */
        fun proofKey(accessToken: String, nodeId: String): ByteArray {
            val extracted = hmac("mg token proof v1".toByteArray(), accessToken.toByteArray())
            return hmac(extracted, nodeId.toByteArray() + byteArrayOf(1))
        }
    }
}
