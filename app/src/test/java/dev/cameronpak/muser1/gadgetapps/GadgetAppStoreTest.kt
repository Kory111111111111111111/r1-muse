package dev.cameronpak.muser1.gadgetapps

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The app store and the documented command payloads, without Android: the store's logic runs on
 * plain files, so these tests drive it through a temp-dir root.
 */
class GadgetAppStoreTest {
    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/gadgetapps/$name")).use { it.readBytes() }

    private fun manifestOf(bytes: ByteArray): GadgetManifest =
        GadgetValidator.parseManifest(checkNotNull(WasmEnvelope.manifest(bytes)))!!

    private fun newStore(): Pair<GadgetAppStore, File> {
        val root = File(System.getProperty("java.io.tmpdir"), "gadget-store-${System.nanoTime()}").apply { mkdirs() }
        return GadgetAppStore(File(root, "store")) to root
    }

    @Test fun `install list load and remove round-trip`() {
        val (store, root) = newStore()
        try {
            val bytes = fixture("hello.wasm")
            val result = store.install(bytes, manifestOf(bytes))
            val installed = result as GadgetAppStore.Result.Installed
            assertEquals("hello", installed.entry.id)
            assertFalse(installed.changed)
            assertTrue(store.list().any { it.id == "hello" })
            val loaded = store.load("hello")
            assertNotNull(loaded)
            assertEquals(bytes.size, loaded!!.bytes)
            assertTrue(loaded.module.contentEquals(bytes))
            assertEquals("hello", loaded.name)
            assertTrue(store.remove("hello"))
            assertNull(store.load("hello"))
            assertFalse(store.remove("hello"))
        } finally { root.deleteRecursively() }
    }

    @Test fun `reinstall replaces with changed=true`() {
        val (store, root) = newStore()
        try {
            val bytes = fixture("hello.wasm")
            store.install(bytes, manifestOf(bytes))
            val second = store.install(bytes, manifestOf(bytes)) as GadgetAppStore.Result.Installed
            assertTrue(second.changed)
            assertEquals(1, store.list().size)
        } finally { root.deleteRecursively() }
    }

    @Test fun `install overrides shape the launcher entry`() {
        val (store, root) = newStore()
        try {
            val bytes = fixture("hello.wasm")
            val result = store.install(bytes, manifestOf(bytes), id = "hello", name = "hi", icon = "timer", color = "teal") as GadgetAppStore.Result.Installed
            assertEquals("timer", result.entry.icon)
            assertEquals("teal", result.entry.color)
            assertEquals("hi", result.entry.name)
        } finally { root.deleteRecursively() }
    }

    @Test fun `bad ids icons colors and hashes are refused`() {
        val (store, root) = newStore()
        try {
            val bytes = fixture("hello.wasm")
            val manifest = manifestOf(bytes)
            val badId = store.install(bytes, manifest, id = "Bad Id") as GadgetAppStore.Result.Error
            assertEquals("bad_id", badId.refusal.code)
            assertEquals("bad_icon", (store.install(bytes, manifest, id = "ok1", icon = "rocket") as GadgetAppStore.Result.Error).refusal.code)
            assertEquals("bad_color", (store.install(bytes, manifest, id = "ok1", color = "neon") as GadgetAppStore.Result.Error).refusal.code)
            assertEquals("hash_mismatch", (store.install(bytes, manifest, id = "ok1", sha256 = "deadbeef") as GadgetAppStore.Result.Error).refusal.code)
        } finally { root.deleteRecursively() }
    }

    @Test fun `oversized modules are refused`() {
        val (store, root) = newStore()
        try {
            val bytes = fixture("hello.wasm")
            val manifest = manifestOf(bytes)
            val big = ByteArray(GadgetAppStore.MAX_MODULE_BYTES + 1)
            val refused = store.install(big, manifest, id = "big")
            assertEquals("fetch_failed", (refused as GadgetAppStore.Result.Error).refusal.code)
        } finally { root.deleteRecursively() }
    }

    @Test fun `state files are bounded, isolated and validated`() {
        val (store, root) = newStore()
        try {
            assertTrue(store.saveState("hello", "counter", byteArrayOf(1, 2, 3)))
            assertEquals(byteArrayOf(1, 2, 3).toList(), store.loadState("hello", "counter")!!.toList())
            assertTrue(store.saveState("other", "counter", byteArrayOf(9)))
            assertEquals(byteArrayOf(9).toList(), store.loadState("other", "counter")!!.toList())
            assertFalse(store.saveState("hello", "../escape", byteArrayOf(1)))
            assertFalse(store.saveState("hello", "", byteArrayOf(1)))
            assertNull(store.loadState("hello", "../escape"))
        } finally { root.deleteRecursively() }
    }

    @Test fun `removal clears the app's state`() {
        val (store, root) = newStore()
        try {
            val bytes = fixture("hello.wasm")
            store.install(bytes, manifestOf(bytes))
            store.saveState("hello", "keep", byteArrayOf(7))
            assertTrue(store.remove("hello"))
            assertNull(store.loadState("hello", "keep"))
        } finally { root.deleteRecursively() }
    }

    @Test fun `gadget files round-trip with bounds`() {
        val (store, root) = newStore()
        try {
            assertTrue(store.saveFile("apps/hello.wasm", byteArrayOf(0, 1, 2)))
            assertTrue(store.readFile("apps/hello.wasm")!!.contentEquals(byteArrayOf(0, 1, 2)))
            assertTrue(store.listFiles().any { it.first == "apps/hello.wasm" })
            assertEquals(3, store.totalFileBytes())
            assertTrue(store.removeFile("apps/hello.wasm"))
            assertNull(store.readFile("apps/hello.wasm"))
            assertFalse(store.saveFile("../escape", byteArrayOf(1)))
            assertFalse(store.saveFile("", byteArrayOf(1)))
            assertFalse(store.saveFile("apps/ok", ByteArray(0)))
        } finally { root.deleteRecursively() }
    }

    @Test fun `nested file paths do not collide and replacements respect the quota`() {
        val (store, root) = newStore()
        try {
            assertTrue(store.saveFile("a/b_c", byteArrayOf(1)))
            assertTrue(store.saveFile("a_b/c", byteArrayOf(2)))
            assertTrue(store.readFile("a/b_c")!!.contentEquals(byteArrayOf(1)))
            assertTrue(store.readFile("a_b/c")!!.contentEquals(byteArrayOf(2)))
            assertEquals(2, store.totalFileBytes())
            assertTrue(store.saveFile("a/b_c", byteArrayOf(3, 4)))
            assertEquals(3, store.totalFileBytes())
            assertTrue(store.listFiles().map { it.first }.containsAll(listOf("a/b_c", "a_b/c")))
        } finally { root.deleteRecursively() }
    }

    @Test fun `same module bytes remain installed until their last app is removed`() {
        val (store, root) = newStore()
        try {
            val bytes = fixture("hello.wasm")
            val manifest = manifestOf(bytes)
            store.install(bytes, manifest, id = "hello")
            store.install(bytes, manifest, id = "hello2")
            assertTrue(store.remove("hello"))
            assertNotNull(store.load("hello2"))
        } finally { root.deleteRecursively() }
    }

    @Test fun `corrupt catalog is surfaced instead of silently appearing empty`() {
        val (store, root) = newStore()
        try {
            File(File(root, "store"), "catalog.json").writeText("{broken")
            org.junit.Assert.assertThrows(GadgetAppStore.StoreException::class.java) { store.list() }
        } finally { root.deleteRecursively() }
    }

    @Test fun `free bytes track installs`() {
        val (store, root) = newStore()
        try {
            val before = store.freeBytes()
            val bytes = fixture("hello.wasm")
            store.install(bytes, manifestOf(bytes))
            assertEquals(before - bytes.size, store.freeBytes())
            store.remove("hello")
            assertEquals(before, store.freeBytes())
        } finally { root.deleteRecursively() }
    }

    @Test fun `the app api payload advertises the supported catalog`() {
        val part = JSONObject(GadgetApi.V1_3.capabilitiesJson())
        assertEquals("1.3", part.getString("api"))
        assertTrue(part.getJSONObject("functions").has("ui_style"))
        assertFalse(part.getJSONObject("functions").has("ui_grid"))
    }
}
