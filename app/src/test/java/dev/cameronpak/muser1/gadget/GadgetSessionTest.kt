package dev.cameronpak.muser1.gadget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Vectors from muse-gadget-sdk, protocols/test-vectors/mg-token-proof-v1.json ("basic"). */
class GadgetSessionTest {
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun text(value: ByteArray) = value.joinToString("") { "%02x".format(it) }

    @Test fun proofKeyMatchesTheVector() {
        assertEquals("7c9c28d12e5dc82cc662be493e7bed30e723ce4e10a46550980d707033eadcb0",
            text(GadgetSession.proofKey("mga_test_access_0123456789abcdef", "homelink-1a2b3c")))
    }

    @Test fun exchangeMatchesTheVector() {
        val sent = ArrayList<String>()
        val key = GadgetSession.proofKey("mga_test_access_0123456789abcdef", "homelink-1a2b3c")
        val session = GadgetSession({ key }, { 50 }, { _, bytes -> sent += text(bytes) }, nonce = { hex("f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff") })
        session.onControl(hex("2200000102030405060708090a0b0c0d0e0f"))
        assertEquals("2201f0f1f2f3f4f5f6f7f8f9fafbfcfdfeff8f66c11f1890be851fd7195fa0283fc3f484df5d74a846136e2137ca49f6ee1d", sent.last())
        session.onControl(hex("22029eabb78d6e131853e6f6900270309def6a51a35f37bb24d96e70aaed0e5d6388"))
        assertEquals("220301", sent.last())
        assertTrue(session.proved)
    }

    @Test fun wrongConfirmDoesNotProve() {
        val sent = ArrayList<String>()
        val key = GadgetSession.proofKey("mga_test_access_0123456789abcdef", "homelink-1a2b3c")
        val session = GadgetSession({ key }, { 50 }, { _, bytes -> sent += text(bytes) })
        session.onControl(hex("2200000102030405060708090a0b0c0d0e0f"))
        session.onControl(hex("2202" + "00".repeat(32)))
        assertEquals("220300", sent.last())
        assertTrue(!session.proved)
    }

    @Test fun noKeyAnswersNotFound() {
        val sent = ArrayList<String>()
        GadgetSession({ null }, { 50 }, { _, bytes -> sent += text(bytes) }).onControl(hex("2200000102030405060708090a0b0c0d0e0f"))
        assertEquals("1922010500", sent.last())
    }

    /** From protocols/test-vectors/mg-session-seal-v1.json, every entry of "vectors". */
    @Test fun sealingMatchesTheVectors() {
        val file = java.io.File("src/test/resources/mg-session-seal-v1.json").readText()
        val vectors = org.json.JSONObject(file).getJSONArray("vectors")
        assertTrue(vectors.length() > 0)
        for (i in 0 until vectors.length()) {
            val v = vectors.getJSONObject(i)
            val keys = GadgetSession.sealKeys(hex(v.getString("K")), hex(v.getString("client_nonce")), hex(v.getString("device_nonce")), v.getString("node_id"))
            assertEquals(v.getString("enc_key"), text(keys.first)); assertEquals(v.getString("mac_key"), text(keys.second))
            val plain = v.getString("plaintext").toByteArray()
            val sealed = GadgetSession.seal(keys.first, keys.second, v.getInt("direction"), v.getInt("counter"), plain)
            assertEquals(v.getString("sealed"), text(sealed))
            assertEquals(v.getString("plaintext"), String(GadgetSession.unseal(keys.first, keys.second, v.getInt("direction"), v.getInt("counter"), sealed)!!))
        }
    }

    /** A phone that proves ownership, says hello and opens the tunnel, against the device side. */
    private class Phone(val window: Int = 65536) {
        val key = GadgetSession.proofKey("mga_test_access_0123456789abcdef", "homelink-1a2b3c")
        val control = ArrayList<ByteArray>()
        val got = ArrayList<ByteArray>()
        var opened = 0; var closed = 0
        var now = 1_000_000L
        val clientNonce = ByteArray(16) { it.toByte() }; val deviceNonce = ByteArray(16) { (0xf0 + it).toByte() }
        val keys = GadgetSession.sealKeys(key, clientNonce, deviceNonce, "homelink-1a2b3c")
        val session = GadgetSession({ key }, { 50 }, { isControl, bytes -> if (isControl) control += bytes }, nonce = { deviceNonce },
            credentials = { Triple("homelink-1a2b3c", "access", "refresh") }, room = { 100 }, clock = { now }).also {
            it.listener = object : GadgetSession.Listener {
                override fun tunnelOpened() { opened++ }
                override fun tunnelClosed(state: Int) { closed++ }
                override fun tunnelMessage(message: ByteArray) { got += message }
            }
        }
        var counter = 0
        fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        fun start() {
            session.onControl(byteArrayOf(0x22, 0) + clientNonce)
            session.onControl(byteArrayOf(0x22, 2) + GadgetSession.hmac(key, "mg token proof v1 client".toByteArray() + clientNonce + deviceNonce))
            session.onControl(byteArrayOf(0x89.toByte(), 0, 1) + le32(65536) + le32(window) + byteArrayOf(3))
        }
        fun open() = session.onControl(byteArrayOf(0x89.toByte(), 1, 2, 1, 0))
        fun send(message: ByteArray, piece: Int = 90) {
            val sealed = GadgetSession.seal(keys.first, keys.second, 2, counter++, message)
            var i = 0; var first = true
            while (i < sealed.size) {
                val n = minOf(piece, sealed.size - i); val last = i + n == sealed.size
                val flags = (if (first) 1 else 0) or (if (last) 2 else 0) or 4
                session.onControl(byteArrayOf(0x89.toByte(), 3, flags.toByte()) + (if (first) le32(sealed.size) else ByteArray(0)) + sealed.copyOfRange(i, i + n))
                i += n; first = false
            }
        }
        /** The device's data fragments since [from], joined and unsealed, one entry per message. */
        fun received(from: Int): List<ByteArray> {
            val out = ArrayList<ByteArray>(); var buffer = ByteArray(0); var expect = 1
            for (frame in control.drop(from)) {
                if ((frame[0].toInt() and 255) != 0x89 || frame[1].toInt() != 3) continue
                val flags = frame[2].toInt()
                buffer += frame.copyOfRange(if (flags and 1 != 0) 7 else 3, frame.size)
                if (flags and 2 != 0) { out += GadgetSession.unseal(keys.first, keys.second, 1, expect++, buffer)!!; buffer = ByteArray(0) }
            }
            return out
        }
    }

    @Test fun tunnelCarriesMessagesBothWays() {
        val phone = Phone(); phone.start()
        phone.session.wantTunnel(true)
        assertEquals("890201", text(phone.control.last()))
        phone.open()
        assertEquals(1, phone.opened)
        val mark = phone.control.size
        val up = ByteArray(700) { (it * 7).toByte() }
        assertTrue(phone.session.tunnelSend(up))
        assertEquals(text(up), text(phone.received(mark).single()))
        // Every fragment fits one notification of the agreed size.
        assertTrue(phone.control.drop(mark).all { it.size <= 100 })
        val down = ByteArray(1500) { (it * 3).toByte() }
        phone.send(down)
        assertEquals(text(down), text(phone.got.single()))
        // The device gives back every byte of a message it has handled.
        assertEquals("8904" + text(phone.le32(down.size + 20)), text(phone.control.last()))
    }

    @Test fun tunnelWaitsForCredit() {
        val phone = Phone(window = 300); phone.start(); phone.session.wantTunnel(true); phone.open()
        val mark = phone.control.size
        assertTrue(phone.session.tunnelSend(ByteArray(1000) { it.toByte() }))
        val sentBefore = phone.control.drop(mark).sumOf { it.size - if (it[2].toInt() and 1 != 0) 7 else 3 }
        assertTrue(sentBefore <= 300)
        phone.session.onControl(byteArrayOf(0x89.toByte(), 4) + phone.le32(5000))
        assertEquals(1000, phone.received(mark).single().size)
    }

    @Test fun tunnelRefusesWhenClosedOrTooLarge() {
        val phone = Phone(); phone.start()
        assertTrue(!phone.session.tunnelSend(ByteArray(10)))
        phone.session.wantTunnel(true); phone.open()
        assertTrue(!phone.session.tunnelSend(ByteArray(70000)))
        phone.session.onControl(byteArrayOf(0x89.toByte(), 1, 0, 1, 0))
        assertEquals(1, phone.closed)
        assertTrue(!phone.session.tunnelSend(ByteArray(10)))
    }

    @Test fun tamperedTunnelMessageIsDropped() {
        val phone = Phone(); phone.start(); phone.session.wantTunnel(true); phone.open()
        val sealed = GadgetSession.seal(phone.keys.first, phone.keys.second, 2, 0, ByteArray(40))
        sealed[10] = (sealed[10].toInt() xor 1).toByte()
        phone.session.onControl(byteArrayOf(0x89.toByte(), 3, 7) + phone.le32(sealed.size) + sealed)
        assertTrue(phone.got.isEmpty())
    }

    @Test fun asksAgainAfterThePhoneRefusesTheTunnel() {
        val phone = Phone(); phone.start()
        phone.session.wantTunnel(true)
        val asks = { phone.control.count { text(it) == "890201" } }
        assertEquals(1, asks())
        phone.session.onControl(byteArrayOf(0x89.toByte(), 1, 0, 8, 0))   // closed
        phone.session.tick(); assertEquals(1, asks())
        phone.now += 1500; phone.session.tick()
        assertEquals(2, asks())
        phone.session.onControl(byteArrayOf(0x89.toByte(), 1, 0, 9, 0))
        phone.now += 1500; phone.session.tick(); assertEquals(2, asks())   // the wait doubles
        phone.now += 1000; phone.session.tick(); assertEquals(3, asks())
    }
}
