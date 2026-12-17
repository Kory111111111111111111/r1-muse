/* Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under Apache-2.0. Ported to Kotlin for this app; see PROVENANCE.md. */
package dev.cameronpak.muser1.transport

import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Local addition: the media of a video call, ported from the Muse gadget SDK (linux/src/musegadget/rtc:
 * stun.py, srtp.py, rtp.py, media.py). ICE-lite connectivity checks over UDP, SRTP with the key the JOIN
 * carried, RTP, and H.264 reassembly into Annex-B access units.
 */
internal class SrtpError(message: String) : Exception(message)

/** Minimal STUN for ICE-lite connectivity checks and consent (RFC 5389/8445). */
internal object Stun {
    private const val MAGIC = 0x2112A442
    private val random = SecureRandom()
    fun isStun(data: ByteArray, length: Int) = length >= 20 && (data[0].toInt() and 0xFF) < 2 && ByteBuffer.wrap(data, 4, 4).int == MAGIC
    private fun attr(kind: Int, value: ByteArray): ByteArray {
        val pad = (4 - value.size % 4) % 4
        return ByteBuffer.allocate(4 + value.size + pad).putShort(kind.toShort()).putShort(value.size.toShort()).put(value).array()
    }
    private fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA1").run { init(SecretKeySpec(key, "HmacSHA1")); doFinal(data) }
    private fun header(length: Int, txid: ByteArray) = ByteBuffer.allocate(20).putShort(0x0001).putShort(length.toShort()).putInt(MAGIC).put(txid).array()
    /** A controlling check, nominating the path if asked: the packet and its transaction id. */
    fun bindingRequest(username: String, password: String, priority: Int, tieBreaker: Long, nominate: Boolean): Pair<ByteArray, ByteArray> {
        val txid = ByteArray(12).also { random.nextBytes(it) }
        var attrs = attr(0x0006, username.toByteArray()) + attr(0x0024, ByteBuffer.allocate(4).putInt(priority).array()) +
            attr(0x802A, ByteBuffer.allocate(8).putLong(tieBreaker).array()) + (if (nominate) attr(0x0025, ByteArray(0)) else ByteArray(0))
        attrs += attr(0x0008, hmac(password.toByteArray(), header(attrs.size + 24, txid) + attrs))
        val head = header(attrs.size + 8, txid)
        val crc = java.util.zip.CRC32().apply { update(head + attrs) }.value xor 0x5354554EL
        attrs += attr(0x8028, ByteBuffer.allocate(4).putInt(crc.toInt()).array())
        return (head + attrs) to txid
    }
    /** True for an authenticated success response to txid. */
    fun parseResponse(data: ByteArray, txid: ByteArray, password: String): Boolean {
        if (!isStun(data, data.size) || !data.copyOfRange(8, 20).contentEquals(txid)) return false
        val buffer = ByteBuffer.wrap(data)
        val kind = buffer.getShort(0).toInt() and 0xFFFF; val length = buffer.getShort(2).toInt() and 0xFFFF
        if (kind != 0x0101 || data.size < 20 + length) return false
        var offset = 20
        while (offset + 4 <= 20 + length) {
            val attr = buffer.getShort(offset).toInt() and 0xFFFF; val size = buffer.getShort(offset + 2).toInt() and 0xFFFF
            if (attr == 0x0008) {
                if (offset + 24 > data.size) return false
                val prefix = data.copyOfRange(0, offset)
                ByteBuffer.wrap(prefix).putShort(2, (offset - 20 + 24).toShort())
                return MessageDigest.isEqual(hmac(password.toByteArray(), prefix), data.copyOfRange(offset + 4, offset + 24))
            }
            offset += 4 + size + (4 - size % 4) % 4
        }
        return false
    }
}

/** SRTP/SRTCP with AES_CM_128_HMAC_SHA1_80 (RFC 3711), keyed directly by the JOIN's 30-byte master key and salt. */
internal class Srtp(keySalt: ByteArray) {
    private class Keys(masterKey: ByteArray, masterSalt: ByteArray, baseLabel: Int) {
        val enc = derive(masterKey, masterSalt, baseLabel, 16)
        private val auth = derive(masterKey, masterSalt, baseLabel + 1, 20)
        private val salt = BigInteger(1, derive(masterKey, masterSalt, baseLabel + 2, 14))
        fun iv(ssrc: Long, index: Long): ByteArray =
            to16(salt.shiftLeft(16).xor(BigInteger.valueOf(ssrc).shiftLeft(64)).xor(BigInteger.valueOf(index).shiftLeft(16)))
        fun tag(data: ByteArray): ByteArray = Mac.getInstance("HmacSHA1").run { init(SecretKeySpec(auth, "HmacSHA1")); doFinal(data) }.copyOf(10)
    }
    private class Window {
        private var top = -1L; private var seen = 0L
        fun check(index: Long) {
            when {
                top < 0 -> { top = index; seen = 1 }
                index > top -> { val shift = index - top; seen = if (shift < 64) (seen shl shift.toInt()) or 1 else 1; top = index }
                else -> { val behind = top - index
                    if (behind >= 64 || (seen ushr behind.toInt()) and 1L == 1L) throw SrtpError("replayed or stale SRTP packet")
                    seen = seen or (1L shl behind.toInt()) }
            }
        }
    }
    private val rtp: Keys; private val rtcp: Keys
    private val txRoc = HashMap<Long, LongArray>()      // ssrc -> (roc, last seq)
    private val rxRoc = HashMap<Long, LongArray>()
    private val txRtcpIndex = HashMap<Long, Long>()
    private val rxRtpWindow = HashMap<Long, Window>(); private val rxRtcpWindow = HashMap<Long, Window>()
    init {
        if (keySalt.size != 30) throw SrtpError("SRTP master key+salt must be 30 bytes")
        val key = keySalt.copyOfRange(0, 16); val salt = keySalt.copyOfRange(16, 30)
        rtp = Keys(key, salt, 0); rtcp = Keys(key, salt, 3)
    }
    private fun window(windows: HashMap<Long, Window>, ssrc: Long): Window {
        windows[ssrc]?.let { return it }
        if (windows.size >= 16) throw SrtpError("too many SRTP streams")
        return Window().also { windows[ssrc] = it }
    }
    private fun u32(data: ByteArray, at: Int) = ByteBuffer.wrap(data, at, 4).int.toLong() and 0xFFFFFFFFL
    private fun u16(data: ByteArray, at: Int) = ByteBuffer.wrap(data, at, 2).short.toLong() and 0xFFFFL
    private fun be32(value: Long) = ByteBuffer.allocate(4).putInt(value.toInt()).array()

    @Synchronized fun protectRtp(packet: ByteArray): ByteArray {
        val headerLen = rtpHeaderLen(packet)
        val ssrc = u32(packet, 8); val seq = u16(packet, 2)
        val state = txRoc[ssrc] ?: longArrayOf(0, seq)
        var roc = state[0]; val last = state[1]
        if (seq < last && last - seq > 0x8000) roc = (roc + 1) and 0xFFFFFFFFL
        txRoc[ssrc] = longArrayOf(roc, seq)
        val index = (roc shl 16) or seq
        val body = packet.copyOf()
        crypt(rtp.enc, rtp.iv(ssrc, index), body, headerLen, body.size - headerLen)
        return body + rtp.tag(body + be32(roc))
    }
    fun unprotectRtp(packet: ByteArray): ByteArray {
        if (packet.size < 12 + 10) throw SrtpError("short SRTP packet")
        val body = packet.copyOfRange(0, packet.size - 10); val tag = packet.copyOfRange(packet.size - 10, packet.size)
        val headerLen = rtpHeaderLen(body)
        val ssrc = u32(body, 8); val seq = u16(body, 2)
        val state = rxRoc[ssrc] ?: longArrayOf(0, seq)
        val roc = state[0]; val last = state[1]
        var guess = roc
        if (last < 0x8000) { if (seq - last > 0x8000) guess = (roc - 1) and 0xFFFFFFFFL } else if (last - 0x8000 > seq) guess = (roc + 1) and 0xFFFFFFFFL
        if (!MessageDigest.isEqual(rtp.tag(body + be32(guess)), tag)) throw SrtpError("SRTP authentication failed")
        window(rxRtpWindow, ssrc).check((guess shl 16) or seq)
        if ((guess == roc && seq > last) || guess == ((roc + 1) and 0xFFFFFFFFL)) rxRoc[ssrc] = longArrayOf(guess, seq)
        else if (!rxRoc.containsKey(ssrc)) rxRoc[ssrc] = longArrayOf(guess, seq)
        crypt(rtp.enc, rtp.iv(ssrc, (guess shl 16) or seq), body, headerLen, body.size - headerLen)
        return body
    }
    @Synchronized fun protectRtcp(packet: ByteArray): ByteArray {
        if (packet.size < 8) throw SrtpError("short RTCP packet")
        val ssrc = u32(packet, 4)
        val index = ((txRtcpIndex[ssrc] ?: 0L) + 1) and 0x7FFFFFFFL      // like libsrtp, the first SRTCP index sent is 1
        txRtcpIndex[ssrc] = index
        var body = packet.copyOf()
        crypt(rtcp.enc, rtcp.iv(ssrc, index), body, 8, body.size - 8)
        body += be32(0x80000000L or index)
        return body + rtcp.tag(body)
    }

    companion object {
        private fun to16(value: BigInteger): ByteArray {
            val raw = value.toByteArray(); val out = ByteArray(16)
            val n = minOf(16, raw.size)                      // the low 128 bits, as the SDK masks them
            System.arraycopy(raw, raw.size - n, out, 16 - n, n)
            return out
        }
        /** XOR `length` bytes of `data` from `offset` with the AES counter-mode keystream. */
        private fun crypt(key: ByteArray, iv: ByteArray, data: ByteArray, offset: Int, length: Int) {
            if (length <= 0) return
            val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) }
            cipher.doFinal(data, offset, length, data, offset)
        }
        private fun derive(masterKey: ByteArray, masterSalt: ByteArray, label: Int, length: Int): ByteArray {
            val x = BigInteger(1, masterSalt).xor(BigInteger.valueOf(label.toLong()).shiftLeft(48))
            return ByteArray(length).also { crypt(masterKey, to16(x.shiftLeft(16)), it, 0, length) }
        }
        fun rtpHeaderLen(packet: ByteArray): Int {
            if (packet.size < 12) throw SrtpError("short RTP packet")
            var length = 12 + 4 * (packet[0].toInt() and 0x0F)
            if (packet[0].toInt() and 0x10 != 0) {
                if (packet.size < length + 4) throw SrtpError("short RTP extension")
                length += 4 + 4 * (ByteBuffer.wrap(packet, length + 2, 2).short.toInt() and 0xFFFF)
            }
            if (packet.size < length) throw SrtpError("short RTP header")
            return length
        }
    }
}

internal class RtpPacket(val payloadType: Int, val marker: Boolean, val seq: Int, val timestamp: Long, val ssrc: Long, val payload: ByteArray)

internal object Rtp {
    fun isRtcp(data: ByteArray, length: Int) = length >= 8 && (data[1].toInt() and 0xFF) in 192..223
    fun parse(data: ByteArray): RtpPacket {
        require(data.size >= 12 && (data[0].toInt() and 0xFF) shr 6 == 2) { "not RTP" }
        var offset = 12 + 4 * (data[0].toInt() and 0x0F)
        if (data[0].toInt() and 0x10 != 0) offset += 4 + 4 * (ByteBuffer.wrap(data, offset + 2, 2).short.toInt() and 0xFFFF)
        var end = data.size
        if (data[0].toInt() and 0x20 != 0) end -= data[data.size - 1].toInt() and 0xFF
        require(offset <= end) { "bad RTP lengths" }
        val b = ByteBuffer.wrap(data)
        return RtpPacket(data[1].toInt() and 0x7F, data[1].toInt() and 0x80 != 0, b.getShort(2).toInt() and 0xFFFF,
            b.getInt(4).toLong() and 0xFFFFFFFFL, b.getInt(8).toLong() and 0xFFFFFFFFL, data.copyOfRange(offset, end))
    }
    fun build(payloadType: Int, seq: Int, timestamp: Long, ssrc: Long, payload: ByteArray, marker: Boolean = false): ByteArray =
        ByteBuffer.allocate(12 + payload.size).put(0x80.toByte()).put((payloadType or (if (marker) 0x80 else 0)).toByte())
            .putShort(seq.toShort()).putInt(timestamp.toInt()).putInt(ssrc.toInt()).put(payload).array()
    fun pli(senderSsrc: Long, mediaSsrc: Long): ByteArray =
        ByteBuffer.allocate(12).put(0x81.toByte()).put(206.toByte()).putShort(2).putInt(senderSsrc.toInt()).putInt(mediaSsrc.toInt()).array()
}

/** Reassembles RTP H.264 (RFC 6184) into Annex-B access units; drops a unit on loss or overflow. */
internal class H264Depacketizer {
    private var nals = ArrayList<ByteArray>()
    private var bytes = 0
    private var fu: java.io.ByteArrayOutputStream? = null
    private var expectedSeq = -1
    private var broken = false
    var needsKeyframe = true; private set

    fun push(packet: RtpPacket): ByteArray? {
        if (expectedSeq >= 0 && packet.seq != expectedSeq) drop()
        expectedSeq = (packet.seq + 1) and 0xFFFF
        if (!broken) { consume(packet.payload); if (bytes > 2 * 1024 * 1024 || nals.size > 256) drop() }
        if (!packet.marker) return null
        if (fu != null) drop()                                    // a fragmented NAL left unfinished at the marker
        val done = nals; val wasBroken = broken
        nals = ArrayList(); bytes = 0; fu = null; broken = false
        if (wasBroken || done.isEmpty()) return null
        if (done.any { it[0].toInt() and 0x1F == 5 }) needsKeyframe = false
        if (needsKeyframe) return null
        val out = java.io.ByteArrayOutputStream()
        for (nal in done) { out.write(START); out.write(nal) }
        return out.toByteArray()
    }
    private fun drop() { nals = ArrayList(); bytes = 0; fu = null; broken = true; needsKeyframe = true }
    private fun consume(payload: ByteArray) {
        if (payload.isEmpty()) return
        bytes += payload.size
        val kind = payload[0].toInt() and 0x1F
        when {
            kind in 1..23 -> nals.add(payload)
            kind == 24 -> { var offset = 1                         // STAP-A
                while (offset + 2 <= payload.size) {
                    val size = ByteBuffer.wrap(payload, offset, 2).short.toInt() and 0xFFFF; offset += 2
                    if (size != 0 && offset + size <= payload.size) nals.add(payload.copyOfRange(offset, offset + size))
                    offset += size
                } }
            kind == 28 && payload.size >= 2 -> {                   // FU-A; the fragment itself may be empty
                val start = payload[1].toInt() and 0x80 != 0; val end = payload[1].toInt() and 0x40 != 0
                if (start) fu = java.io.ByteArrayOutputStream().apply { write((payload[0].toInt() and 0xE0) or (payload[1].toInt() and 0x1F)) }
                val current = fu ?: run { drop(); return }          // a fragment without its start
                current.write(payload, 2, payload.size - 2)
                if (end) { nals.add(current.toByteArray()); fu = null }
            }
        }
    }
    private companion object { val START = byteArrayOf(0, 0, 0, 1) }
}

/** One call's media path: finds a working route to Muse's media endpoint, then receives its audio and video. */
internal class CallMedia(private val offer: CallJoin.Offer, private val answer: CallJoin.Answer, private val host: String, private val port: Int,
                         private val onVideo: (ByteArray) -> Unit, private val onAudio: (ByteArray) -> Unit = {}) {
    class Stats { var transport = ""; var bytesIn = 0L; var rtpAudio = 0; var rtpVideo = 0; var rtcp = 0; var srtpErrors = 0; var videoFrames = 0; var plis = 0; var stun = 0
        override fun toString() = "transport=$transport bytes_in=$bytesIn rtp_audio=$rtpAudio rtp_video=$rtpVideo rtcp=$rtcp srtp_errors=$srtpErrors video_frames=$videoFrames plis=$plis stun_ok=$stun" }
    val stats = Stats()
    private val srtp = Srtp(offer.srtpKey)
    private val username = "${answer.serverUfrag}:${offer.clientUfrag}"
    private val tie = SecureRandom().nextLong()
    private val h264 = H264Depacketizer()
    private val socket = DatagramSocket().apply { soTimeout = 100 }
    private val pending = LinkedHashMap<String, Pair<InetSocketAddress, Long>>()      // transaction id -> (where it went, when)
    @Volatile private var selected: InetSocketAddress? = null
    private var lastPli = 0L
    private var lastConsent = 0L
    @Volatile private var closed = false

    private fun check(to: InetSocketAddress, nominate: Boolean) {
        val (packet, txid) = Stun.bindingRequest(username, offer.serverPwd, (110 shl 24) or (0xFFFF shl 8) or 255, tie, nominate)
        pending[txid.joinToString("") { "%02x".format(it) }] = to to System.currentTimeMillis()
        if (pending.size > 64) pending.remove(pending.keys.first())
        runCatching { socket.send(DatagramPacket(packet, packet.size, to)) }
    }
    private fun send(data: ByteArray) { selected?.let { to -> runCatching { socket.send(DatagramPacket(data, data.size, to)) } } }
    fun requestKeyframe() {
        val now = System.currentTimeMillis()
        if (closed || now - lastPli < 1000) return
        lastPli = now; stats.plis++
        send(srtp.protectRtcp(Rtp.pli(CLIENT_VIDEO_SSRC, SERVER_VIDEO_SSRC)))
    }
    fun close() { closed = true; runCatching { socket.close() } }
    private var audioSeq = SecureRandom().nextInt(1 shl 16)
    private var audioTime = SecureRandom().nextInt().toLong() and 0xFFFFFFFFL
    /** True once a route to the media endpoint is chosen and audio can be sent. */
    val connected get() = selected != null && !closed
    /** When media last arrived, for the caller's own watchdog. */
    @Volatile var lastMedia = System.currentTimeMillis(); private set
    /** Send one Opus packet holding `samples` samples at 48 kHz. Safe to call from the microphone's thread. */
    @Synchronized fun sendAudio(opus: ByteArray, samples: Int) {
        if (!connected) return
        val packet = Rtp.build(OPUS_PT, audioSeq, audioTime, CLIENT_AUDIO_SSRC, opus)
        audioSeq = (audioSeq + 1) and 0xFFFF; audioTime = (audioTime + samples) and 0xFFFFFFFFL
        send(srtp.protectRtp(packet))
    }

    /**
     * Runs the media until `until()` says stop: connectivity checks first, then receiving. Returns false if no
     * route to the media endpoint answered within `connectMs`. Blocks; call on a thread of its own.
     */
    fun run(connectMs: Long, until: () -> Boolean): Boolean {
        val addresses = LinkedHashSet<InetSocketAddress>()
        answer.ipv4.takeIf { it.isNotEmpty() }?.let { runCatching { addresses.add(InetSocketAddress(InetAddress.getByName(it), port)) } }
        answer.ipv6.takeIf { it.isNotEmpty() }?.let { runCatching { addresses.add(InetSocketAddress(InetAddress.getByName(it), port)) } }
        runCatching { InetAddress.getAllByName(host).forEach { addresses.add(InetSocketAddress(it, port)) } }
        if (addresses.isEmpty()) return false
        val began = System.currentTimeMillis(); var lastCheck = 0L
        val buffer = ByteArray(2048); val packet = DatagramPacket(buffer, buffer.size)
        while (!closed && !until()) {
            val now = System.currentTimeMillis()
            val route = selected
            if (route == null) {
                if (now - began > connectMs) return false
                if (now - lastCheck >= 200) { lastCheck = now; addresses.forEach { check(it, nominate = false) } }
            } else if (now - lastCheck >= 4000) {
                if (now - lastConsent > 30_000) return true                      // consent lost: stop sending
                lastCheck = now; check(route, nominate = true)
            }
            try { packet.setData(buffer); socket.receive(packet) } catch (_: SocketTimeoutException) { continue } catch (_: Exception) { break }
            val from = InetSocketAddress(packet.address, packet.port)
            val data = buffer.copyOf(packet.length)
            stats.bytesIn += data.size
            if (Stun.isStun(data, data.size)) {
                val key = data.copyOfRange(8, 20).joinToString("") { "%02x".format(it) }
                val sent = pending[key] ?: continue
                if (sent.first == from && now - sent.second <= 5000 && Stun.parseResponse(data, data.copyOfRange(8, 20), offer.serverPwd)) {
                    pending.remove(key); stats.stun++
                    if (from == selected) lastConsent = now
                    if (selected == null) {
                        selected = from; lastConsent = now; lastCheck = now
                        stats.transport = if (from.address is java.net.Inet6Address) "udp6" else "udp4"
                        check(from, nominate = true)                              // racing checks only test paths; nominate the one that won
                        requestKeyframe()
                    }
                }
                continue
            }
            if (from != selected || data.size < 12) continue
            if (Rtp.isRtcp(data, data.size)) { stats.rtcp++; continue }
            // Media comes only from the endpoint's two streams. That also drops our own packets reflected back.
            val ssrc = ByteBuffer.wrap(data, 8, 4).int.toLong() and 0xFFFFFFFFL
            if (ssrc != SERVER_AUDIO_SSRC && ssrc != SERVER_VIDEO_SSRC) continue
            val rtp = try { Rtp.parse(srtp.unprotectRtp(data)) } catch (_: Exception) { stats.srtpErrors++; continue }
            lastMedia = now
            when (rtp.payloadType) {
                OPUS_PT -> { stats.rtpAudio++; onAudio(rtp.payload) }
                H264_PT -> {
                    stats.rtpVideo++
                    val unit = h264.push(rtp)
                    if (h264.needsKeyframe) requestKeyframe()
                    if (unit != null) { stats.videoFrames++; onVideo(unit) }
                }
            }
        }
        return selected != null
    }

    private companion object {
        const val OPUS_PT = 111; const val H264_PT = 127
        const val CLIENT_AUDIO_SSRC = 100L; const val CLIENT_VIDEO_SSRC = 101L; const val SERVER_AUDIO_SSRC = 200L; const val SERVER_VIDEO_SSRC = 201L
    }
}
