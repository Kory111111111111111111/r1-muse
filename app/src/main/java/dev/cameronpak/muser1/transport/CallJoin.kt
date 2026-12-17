/* Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under Apache-2.0. Ported to Kotlin for this app; see PROVENANCE.md. */
package dev.cameronpak.muser1.transport

import java.io.ByteArrayOutputStream
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/**
 * Local addition: the JOIN of a video call, ported from the Muse gadget SDK
 * (linux/src/musegadget/rtc/join.py). A JOIN is a Thrift Compact message header followed by a message body.
 * The client mints every credential: ICE fragments and passwords for both ends, a DTLS identity for each end
 * (required fields, unused because the SRTP key travels in the JOIN), and the SRTP master key.
 */
internal object CallJoin {
    const val AUDIO_TRACK_ASSISTANT = 1
    const val VIDEO_TRACK_ASSISTANT = 2
    const val VIDEO_TRACK_NONE = 8
    private const val DTLS_ACTIVE = 1
    /** The media endpoint's `vip_type`, as the JOIN's numeric code. */
    val ENDPOINT_TYPES = mapOf("META_AI" to 2, "HATCH" to 8)
    private const val ICE_CHARS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789+/"
    private val random = SecureRandom()

    class Offer(val payload: ByteArray, val clientUfrag: String, val serverUfrag: String, val clientPwd: String,
                val serverPwd: String, val srtpKey: ByteArray, val clientSessionId: String, val transactionId: Int)
    class Answer(val serverUfrag: String, val status: Int?, val ipv4: String, val ipv6: String)

    private class Writer {
        val out = ByteArrayOutputStream()
        var last = ArrayDeque(listOf(0))
        private fun varint(value: Long) { var n = value; while (true) { val b = (n and 0x7F).toInt(); n = n ushr 7; if (n != 0L) out.write(b or 0x80) else { out.write(b); return } } }
        private fun field(id: Int, kind: Int) {
            val delta = id - last.last()
            if (delta in 1..15) out.write(delta shl 4 or kind) else { out.write(kind); varint(((id shl 1) xor (id shr 31)).toLong() and 0xFFFFFFFFL) }
            last[last.size - 1] = id
        }
        fun i32(id: Int, value: Int) { field(id, 5); varint(((value shl 1) xor (value shr 31)).toLong() and 0xFFFFFFFFL) }
        fun boolean(id: Int, value: Boolean) = field(id, if (value) 1 else 2)
        fun binary(id: Int, value: ByteArray) { field(id, 8); varint(value.size.toLong()); out.write(value) }
        fun binary(id: Int, value: String) = binary(id, value.toByteArray(Charsets.UTF_8))
        fun begin(id: Int) { field(id, 12); last.addLast(0) }
        fun end() { out.write(0); last.removeLast() }
    }

    /** Thrift Compact decoder for one small message; malformed input throws. */
    private class Reader(val data: ByteArray) {
        var pos = 0; var depth = 0
        private fun byte(): Int { require(pos < data.size) { "truncated thrift message" }; return data[pos++].toInt() and 0xFF }
        private fun take(length: Int): ByteArray { require(length >= 0 && pos + length <= data.size) { "truncated thrift message" }; pos += length; return data.copyOfRange(pos - length, pos) }
        private fun varint(): Long { var shift = 0; var result = 0L; while (shift < 64) { val b = byte(); result = result or ((b and 0x7F).toLong() shl shift); if (b and 0x80 == 0) return result; shift += 7 }; error("thrift varint too long") }
        private fun count(n: Long): Int { require(n >= 0 && n <= data.size - pos) { "thrift container larger than its message" }; return n.toInt() }
        private fun enter() { depth++; require(depth <= 8) { "thrift message nested too deeply" } }
        fun struct(): Map<Int, Any?> {
            enter()
            val fields = mutableMapOf<Int, Any?>(); var last = 0
            while (true) {
                val header = byte()
                if (header == 0) { depth--; return fields }
                val delta = header shr 4; val kind = header and 0x0F
                val id = if (delta != 0) last + delta else varint().let { ((it ushr 1) xor -(it and 1)).toInt() }
                last = id
                fields[id] = value(kind, false)
            }
        }
        private fun value(kind: Int, inContainer: Boolean): Any? = when (kind) {
            1, 2 -> if (inContainer) byte() == 1 else kind == 1       // a struct field's bool lives in its type
            3 -> byte()
            4, 5, 6 -> varint().let { (it ushr 1) xor -(it and 1) }
            7 -> { take(8); null }
            8 -> take(count(varint()))
            9, 10 -> { val header = byte(); var n = (header shr 4).toLong(); val elem = header and 0x0F; if (n == 15L) n = varint()
                enter(); val items = List(count(n)) { value(elem, true) }; depth--; items }
            11 -> { val n = count(varint()); if (n == 0) emptyMap<Any?, Any?>() else { val kinds = byte(); enter()
                val items = (0 until n).associate { value(kinds shr 4, true) to value(kinds and 0x0F, true) }; depth--; items } }
            12 -> struct()
            else -> error("unsupported thrift compact type $kind")
        }
    }

    private fun iceToken(length: Int) = String(CharArray(length) { ICE_CHARS[random.nextInt(ICE_CHARS.length)] })

    // A minimal DER writer, enough for one self-signed certificate.
    private fun der(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(); out.write(tag)
        when { content.size < 128 -> out.write(content.size); content.size < 256 -> { out.write(0x81); out.write(content.size) }
            else -> { out.write(0x82); out.write(content.size shr 8); out.write(content.size and 0xFF) } }
        out.write(content); return out.toByteArray()
    }
    private fun seq(vararg parts: ByteArray) = der(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun pem(label: String, bytes: ByteArray) = "-----BEGIN $label-----\n" +
        android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP).chunked(64).joinToString("\n") + "\n-----END $label-----\n"

    /** A fresh P-256 key with a self-signed certificate: (private key PEM, certificate PEM, "sha-256 AA:BB.." fingerprint). */
    private fun dtlsIdentity(): Triple<String, String, String> {
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), random) }.generateKeyPair()
        val ecdsaSha256 = seq(byteArrayOf(0x06, 0x08, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02))
        val name = seq(der(0x31, seq(byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03), der(0x0C, "musegadget".toByteArray()))))
        val stamp = java.text.SimpleDateFormat("yyMMddHHmmss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val now = System.currentTimeMillis(); val day = 24 * 60 * 60 * 1000L
        val validity = seq(der(0x17, stamp.format(java.util.Date(now - day)).toByteArray()), der(0x17, stamp.format(java.util.Date(now + 30 * day)).toByteArray()))
        val serial = ByteArray(16).also { random.nextBytes(it); it[0] = (it[0].toInt() and 0x7F or 0x01).toByte() }     // positive, no leading zero byte
        val tbs = seq(der(0xA0, der(0x02, byteArrayOf(2))), der(0x02, serial), ecdsaSha256, name, validity, name, pair.public.encoded)
        val signature = Signature.getInstance("SHA256withECDSA").run { initSign(pair.private, random); update(tbs); sign() }
        val certificate = seq(tbs, ecdsaSha256, der(0x03, byteArrayOf(0) + signature))
        val digest = MessageDigest.getInstance("SHA-256").digest(certificate).joinToString(":") { "%02X".format(it) }
        return Triple(pem("PRIVATE KEY", pair.private.encoded), pem("CERTIFICATE", certificate), "sha-256 $digest")
    }

    /** The call's session parameters: use case, callee, entry point and thread. */
    private fun sessionParams(threadId: String?): ByteArray {
        val w = Writer()
        w.i32(1, 0); w.binary(2, ByteArray(0)); w.binary(3, ByteArray(0))
        if (!threadId.isNullOrEmpty()) w.binary(4, threadId)
        w.out.write(0)
        return w.out.toByteArray()
    }

    fun build(threadId: String?, edgeHost: String, edgePort: Int, vipType: Int, video: Boolean): Offer {
        val clientUfrag = iceToken(4); val serverUfrag = iceToken(16)
        val clientPwd = iceToken(24); val serverPwd = iceToken(24)
        val srtpKey = ByteArray(30).also { random.nextBytes(it) }
        val clientFingerprint = dtlsIdentity().third
        val (serverKeyPem, serverCertPem, _) = dtlsIdentity()
        val clientSessionId = (1_000_000_000L + (random.nextLong() and Long.MAX_VALUE) % 9_000_000_000L).toString()
        val transactionId = random.nextInt(Int.MAX_VALUE - 1) + 1

        val w = Writer()
        w.binary(1, clientSessionId)
        w.i32(3, transactionId)
        w.out.write(0)
        w.last = ArrayDeque(listOf(0))
        w.begin(1)  // body.joinRequest
        w.binary(1, clientUfrag)
        w.binary(2, serverUfrag)
        w.begin(3)
        w.binary(1, android.util.Base64.encode(srtpKey, android.util.Base64.NO_WRAP))
        w.binary(2, clientPwd)
        w.binary(3, serverPwd)
        w.binary(4, serverKeyPem)
        w.end()
        w.binary(4, clientFingerprint)
        w.binary(5, serverCertPem)
        w.binary(6, "$edgeHost:$edgePort")
        val params = sessionParams(threadId)
        w.i32(8, DTLS_ACTIVE)
        w.i32(11, AUDIO_TRACK_ASSISTANT)
        w.i32(12, if (video) VIDEO_TRACK_ASSISTANT else VIDEO_TRACK_NONE)
        w.i32(13, vipType)
        w.boolean(14, false)
        w.binary(16, params)
        w.end()
        w.out.write(0)
        return Offer(w.out.toByteArray(), clientUfrag, serverUfrag, clientPwd, serverPwd, srtpKey, clientSessionId, transactionId)
    }

    fun parseResponse(payload: ByteArray): Answer {
        require(payload.size <= 16 * 1024) { "JOIN response is too large" }
        val reader = Reader(payload)
        val header = reader.struct()
        val body = reader.struct()
        @Suppress("UNCHECKED_CAST") val answer = body[2] as? Map<Int, Any?> ?: error("JOIN response carried no joinResponse")
        fun text(id: Int): String = when (val value = answer[id]) { null -> ""; is ByteArray -> String(value, Charsets.UTF_8); else -> error("malformed joinResponse") }
        require(text(1).isNotEmpty()) { "JOIN response carried no server ufrag" }
        val status = (header[4] as? Long)?.toInt()
        require(status == null || status == 200) { "JOIN refused ($status)" }
        return Answer(text(1), status, text(2), text(3))
    }
}
