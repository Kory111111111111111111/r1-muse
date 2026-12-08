package dev.cameronpak.muser1.gadgetapps

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class WasmEnvelopeTest {
    private val header = byteArrayOf(0, 0x61, 0x73, 0x6d, 1, 0, 0, 0)
    private fun section(name: String, content: ByteArray): ByteArray {
        val nameBytes = name.toByteArray()
        val body = byteArrayOf(nameBytes.size.toByte()) + nameBytes + content
        return byteArrayOf(0, body.size.toByte()) + body
    }

    @Test fun extractsManifest() {
        val data = "{\"api\":\"1.0\",\"name\":\"hello\"}".toByteArray()
        assertArrayEquals(data, WasmEnvelope.manifest(header + section("gadget.manifest", data)))
        assertNull(WasmEnvelope.manifest(header + section("other", data)))
    }

    @Test fun extractsManifestsFromUpstreamExamples() {
        for (name in listOf("hello", "stopwatch")) {
            val bytes = checkNotNull(javaClass.getResourceAsStream("/gadgetapps/$name.wasm")).use { it.readBytes() }
            val manifest = checkNotNull(WasmEnvelope.manifest(bytes)).toString(Charsets.UTF_8)
            assertTrue(manifest.contains("\"name\":\"$name\""))
        }
    }

    @Test fun rejectsTruncatedAndOversizedSections() {
        assertThrows(IllegalArgumentException::class.java) { WasmEnvelope.manifest(header + byteArrayOf(0, 3, 1)) }
        assertThrows(IllegalArgumentException::class.java) { WasmEnvelope.manifest(header + byteArrayOf(0, 0x80.toByte())) }
        assertThrows(IllegalArgumentException::class.java) { WasmEnvelope.manifest(header + ByteArray(WasmEnvelope.MAX_BYTES)) }
    }

    @Test fun rejectsDuplicateManifest() {
        val section = section("gadget.manifest", byteArrayOf())
        assertThrows(IllegalArgumentException::class.java) { WasmEnvelope.manifest(header + section + section) }
    }
}
