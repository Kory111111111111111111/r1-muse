package dev.cameronpak.muser1.transport

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Checked against the Muse gadget SDK's reference (linux/src/musegadget/rtc/srtp.py) on fixed inputs. */
class SrtpTest {
    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private val key = hex("0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e")
    private val rtp = hex("807ffffe0012d687000000c9000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f2021222324252627")
    private val protected1 = hex("807ffffe0012d687000000c9a6422dd5abf139b552cee49c8f235a69c4ee81566b2a56b72ab6c488ea9d05279f3758bedc296a538dbd5126c5eb2f73d5db")
    private val rtp2 = hex("807f00030012d837000000c9000102030405060708090a0b0c0d0e0f10")
    private val protected2 = hex("807f00030012d837000000c9b894ca43b0b6212f303e77d4b219a5b3ddacf7ee925043c209d615")

    @Test fun protectsRtpAsTheReferenceDoes() {
        val srtp = Srtp(key)
        assertArrayEquals(protected1, srtp.protectRtp(rtp))
        assertArrayEquals(protected2, srtp.protectRtp(rtp2))      // after the sequence number wraps
    }
    @Test fun unprotectsWhatTheReferenceProtected() {
        val srtp = Srtp(key)
        assertArrayEquals(rtp, srtp.unprotectRtp(protected1))
        assertArrayEquals(rtp2, srtp.unprotectRtp(protected2))
    }
    @Test(expected = SrtpError::class) fun refusesAReplayedPacket() { val srtp = Srtp(key); srtp.unprotectRtp(protected1); srtp.unprotectRtp(protected1) }
    @Test(expected = SrtpError::class) fun refusesATamperedPacket() { Srtp(key).unprotectRtp(protected1.copyOf().also { it[20] = (it[20] + 1).toByte() }) }
    @Test fun protectsRtcpAsTheReferenceDoes() {
        assertArrayEquals(hex("81ce00020000006521046ed780000001ed082fdc74d0affc5a2e"), Srtp(key).protectRtcp(hex("81ce000200000065000000c9")))
    }
    @Test fun reassemblesAFragmentedFrame() {
        val h264 = H264Depacketizer()
        fun packet(seq: Int, marker: Boolean, payload: ByteArray) = RtpPacket(127, marker, seq, 0, 201, payload)
        // An IDR slice (type 5) split in two FU-A fragments.
        assertEquals(null, h264.push(packet(1, false, byteArrayOf(0x7C, 0x85.toByte(), 1, 2))))
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 0x65, 1, 2, 3, 4), h264.push(packet(2, true, byteArrayOf(0x7C, 0x45, 3, 4))))
    }
}
