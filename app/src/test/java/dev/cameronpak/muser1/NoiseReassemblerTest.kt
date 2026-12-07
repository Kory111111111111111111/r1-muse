package dev.cameronpak.muser1

import dev.cameronpak.muser1.transport.NoiseFrame
import dev.cameronpak.muser1.transport.NoiseReassembler
import dev.cameronpak.muser1.transport.ProtocolException
import dev.cameronpak.muser1.transport.WireCodec
import org.junit.Assert.*
import org.junit.Test

/** The reassembly contract: order restored, garbage rejected, and peer-shaped memory use bounded. */
class NoiseReassemblerTest {
    private fun frame(id: Long, index: Int, total: Int, payload: ByteArray) =
        WireCodec.encodeNoise(NoiseFrame(id, index, total, payload))
    @Test fun reassemblesChunksInOrder() {
        val r = NoiseReassembler()
        assertNull(r.add(frame(1, 0, 3, byteArrayOf(1))))
        assertNull(r.add(frame(1, 2, 3, byteArrayOf(3))))
        assertArrayEquals(byteArrayOf(1, 2, 3), r.add(frame(1, 1, 3, byteArrayOf(2))))
    }
    @Test fun rejectsDuplicatesAndResetsTheAssembly() {
        val r = NoiseReassembler()
        r.add(frame(1, 0, 2, byteArrayOf(1)))
        assertFailsWithProtocol { r.add(frame(1, 0, 2, byteArrayOf(1))) } // a duplicate discards the assembly
        assertNull(r.add(frame(1, 1, 2, byteArrayOf(2))))                // the fresh start is accepted, still incomplete
        assertArrayEquals(byteArrayOf(1, 2), r.add(frame(1, 0, 2, byteArrayOf(1)))) // completion from the rebuilt assembly
    }
    @Test fun boundsTotalPendingBytesAcrossAssemblies() {
        val r = NoiseReassembler()
        val chunk = ByteArray(65_489)
        // Declared total 256 but only 130 chunks fed: each assembly stays parked at ~8.5 MB.
        for (i in 0 until 130) r.add(frame(1, i, 256, chunk))
        var thrown = false
        for (i in 0 until 130) {
            try { r.add(frame(2, i, 256, chunk)) } // parking a second must hit the shared budget before 2x accumulates
            catch (_: ProtocolException) { thrown = true; break }
        }
        assertTrue(thrown)
    }
    private fun assertFailsWithProtocol(block: () -> Any?) {
        try { block(); fail("expected ProtocolException") } catch (_: ProtocolException) {}
    }
}
