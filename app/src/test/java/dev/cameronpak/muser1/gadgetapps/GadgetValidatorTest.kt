package dev.cameronpak.muser1.gadgetapps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Module validation against the unmodified upstream example fixtures and malformed modules. */
class GadgetValidatorTest {
    private val board = GadgetValidator.Board(width = 480, height = 640, touch = true, buttons = setOf(Gadget.BUTTON_PRIMARY))
    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/gadgetapps/$name")).use { it.readBytes() }

    @Test fun `the unmodified greeting module passes`() {
        val bytes = fixture("hello.wasm")
        val result = GadgetValidator.validate(bytes, board = board)
        val ok = result as GadgetValidator.Result.Ok
        assertEquals("hello", ok.manifest.name)
        assertEquals("1.0", ok.manifest.api)
        assertEquals("Hello", ok.manifest.title)
        assertEquals("smile", ok.manifest.icon)
        assertEquals("green", ok.manifest.color)
        assertTrue("on_start" in ok.structure.exports)
        assertTrue("on_event" in ok.structure.exports)
        assertTrue(ok.structure.foreignModules.isEmpty())
        assertTrue(ok.structure.importErrors.isEmpty())
    }

    @Test fun `the unmodified stopwatch module passes`() {
        val result = GadgetValidator.validate(fixture("stopwatch.wasm"), board = board)
        val ok = result as GadgetValidator.Result.Ok
        assertEquals("stopwatch", ok.manifest.name)
        assertTrue("on_frame" in ok.structure.exports)
        assertTrue("on_stop" !in ok.structure.exports)
    }

    @Test fun `an unsupported api version is refused`() {
        val manifest = GadgetManifest("2.0", "hello", "Hello", "smile", "green", emptyList(), emptyList())
        val result = GadgetValidator.validate(fixture("hello.wasm"), board = board, env = manifest)
        val error = result as GadgetValidator.Result.Error
        assertEquals("refused", error.refusal.code)
    }

    @Test fun `a bad name is refused`() {
        val manifest = GadgetManifest("1.0", "Bad Name!", "Hello", "", "", emptyList(), emptyList())
        val result = GadgetValidator.validate(fixture("hello.wasm"), board = board, env = manifest)
        assertEquals("refused", (result as GadgetValidator.Result.Error).refusal.code)
    }

    @Test fun `unmet requirements refuse the app`() {
        val manifest = GadgetManifest("1.0", "hello", "Hello", "", "", listOf("buttons2"), emptyList())
        val result = GadgetValidator.validate(fixture("hello.wasm"), board = board, env = manifest)
        assertEquals("refused", (result as GadgetValidator.Result.Error).refusal.code)
    }

    @Test fun `a manifest using an unknown feature is refused while chat send passes`() {
        val chat = GadgetManifest("1.0", "hello", "Hello", "", "", emptyList(), listOf("chat.send"))
        assertTrue(GadgetValidator.validate(fixture("hello.wasm"), board = board, env = chat) is GadgetValidator.Result.Ok)
        val unknown = GadgetManifest("1.0", "hello", "Hello", "", "", emptyList(), listOf("teleport"))
        assertEquals("refused", (GadgetValidator.validate(fixture("hello.wasm"), board = board, env = unknown) as GadgetValidator.Result.Error).refusal.code)
    }

    @Test fun `not a wasm module at all is invalid`() {
        val result = GadgetValidator.validate("definitely not wasm".toByteArray(), board = board)
        assertEquals("invalid_app", (result as GadgetValidator.Result.Error).refusal.code)
    }

    @Test fun `an oversized module is refused as fetch_failed`() {
        val api = GadgetApi.V1_3
        val bytes = fixture("hello.wasm")
        val small = GadgetApi("1.3", api.functions,
            api.limits.copy(moduleBytes = 16), api.icons, api.colors, api.permissions, api.features, 1)
        val result = GadgetValidator.validate(bytes, api = small, board = board)
        assertEquals("fetch_failed", (result as GadgetValidator.Result.Error).refusal.code)
    }

    @Test fun `id rules match the gadget`() {
        assertTrue(GadgetValidator.validId("hello"))
        assertTrue(GadgetValidator.validId("pomodoro-2"))
        assertTrue(GadgetValidator.validId("a"))
        assertFalse(GadgetValidator.validId(""))
        assertFalse(GadgetValidator.validId("Bad"))
        assertFalse(GadgetValidator.validId("with space"))
        assertFalse(GadgetValidator.validId("a".repeat(32)))
    }

    @Test fun `a manifest without a name parses but does not validate`() {
        val nameless = GadgetValidator.parseManifest("{\"api\":1.0}")
        assertNotNull(nameless)
        assertEquals("", nameless!!.name)
        val result = GadgetValidator.validate(fixture("hello.wasm"), board = board, env = nameless)
        assertEquals("refused", (result as GadgetValidator.Result.Error).refusal.code)
    }

    @Test fun `manifest parsing rejects junk`() {
        assertNull(GadgetValidator.parseManifest("not json"))
    }

    @Test fun `imports of unknown functions are caught`() {
        // hello.wasm imports only known functions; flip one import name and it must be refused.
        val bytes = fixture("hello.wasm")
        val mutated = bytes.copyOf()
        val needle = "ui_align".toByteArray()
        val at = indexOf(mutated, needle)
        assertTrue(at >= 0)
        "ui_aligX".toByteArray().copyInto(mutated, at)
        val result = GadgetValidator.validate(mutated, board = board)
        assertEquals("invalid_app", (result as GadgetValidator.Result.Error).refusal.code)
    }

    @Test fun `non-function imports are rejected before instantiation`() {
        val result = GadgetValidator.validate(
            moduleWithGlobalImport(),
            board = board,
            env = GadgetManifest("1.3", "guard", "Guard", "", "", emptyList(), emptyList()),
        )
        val error = result as GadgetValidator.Result.Error
        assertEquals("invalid_app", error.refusal.code)
        assertTrue(error.refusal.detail.contains("only function imports are supported"))
    }

    private fun moduleWithGlobalImport(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun uleb(value: Int): ByteArray {
            val bytes = ArrayList<Byte>()
            var remaining = value
            do {
                var part = remaining and 0x7f
                remaining = remaining ushr 7
                if (remaining != 0) part = part or 0x80
                bytes.add(part.toByte())
            } while (remaining != 0)
            return bytes.toByteArray()
        }
        fun section(id: Int, payload: ByteArray) {
            out.write(uleb(id))
            out.write(uleb(payload.size))
            out.write(payload)
        }
        fun name(value: String): ByteArray {
            val bytes = value.toByteArray(Charsets.UTF_8)
            return uleb(bytes.size) + bytes
        }

        out.write(byteArrayOf(0, 0x61, 0x73, 0x6d, 1, 0, 0, 0))
        section(1, byteArrayOf(1, 0x60, 0, 0))
        section(2, byteArrayOf(1) + name("gadget") + name("global") + byteArrayOf(3, 0x7f, 0))
        section(3, byteArrayOf(1, 0))
        section(7, byteArrayOf(1) + name("on_start") + byteArrayOf(0, 0))
        section(10, byteArrayOf(1, 2, 0, 0x0b))
        return out.toByteArray()
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        for (i in 0..haystack.size - needle.size) {
            var found = true
            for (j in needle.indices) if (haystack[i + j] != needle[j]) { found = false; break }
            if (found) return i
        }
        return -1
    }
}
