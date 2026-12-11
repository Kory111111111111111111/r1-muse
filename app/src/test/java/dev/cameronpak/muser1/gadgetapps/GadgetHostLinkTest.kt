package dev.cameronpak.muser1.gadgetapps

import com.dylibso.chicory.runtime.Instance
import com.dylibso.chicory.runtime.Store
import com.dylibso.chicory.runtime.WasmFunctionHandle
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Links the stock SDK fixtures against the host table GadgetHost registers. A wrong Wasm type for
 * any advertised function — for example a void sys_log offered as returning i32 — fails here with
 * Chicory's UnlinkableException instead of on the device.
 */
class GadgetHostLinkTest {
    private val texts = mutableListOf<String>()

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/gadgetapps/$name")).use { it.readBytes() }

    private fun handle(name: String): WasmFunctionHandle = WasmFunctionHandle { instance, args ->
        when (name) {
            "ui_set_text" -> { texts.add(readString(instance, args[2].toInt())); longArrayOf(0) }
            "ui_create" -> longArrayOf(args[0] + 100)
            "sys_timer" -> longArrayOf(args[0])
            "sys_info" -> longArrayOf(
                when (args[0].toInt()) {
                    Gadget.INFO_SCREEN_WIDTH -> 480L
                    Gadget.INFO_SCREEN_HEIGHT -> 640L
                    Gadget.INFO_TOUCH -> 1L
                    Gadget.INFO_BUTTONS -> (1 shl Gadget.BUTTON_PRIMARY).toLong()
                    Gadget.INFO_MEM_BUDGET -> 2L * 1024 * 1024
                    else -> 0L
                }
            )
            else -> LongArray(ChicoryBridge.importType(GadgetApi.V1_3.parseSignature(name)!!).returns().size)
        }
    }

    private fun instantiate(bytes: ByteArray): Instance {
        val store = Store()
        store.addFunction(*ChicoryBridge.hostFunctions(GadgetApi.V1_3, ::handle).toTypedArray())
        return Instance.builder(ChicoryBridge.parse(bytes))
            .withInitialize(true).withStart(false)
            .withImportValues(store.toImportValues())
            .build()
    }

    @Test fun `the stock greeting links against the registered host table`() {
        val app = instantiate(fixture("hello.wasm"))
        app.export("on_start").apply()
        assertTrue(texts.contains("Hello from Muse"))
        assertTrue(texts.contains("0"))
        app.export("on_event").apply(Gadget.EV_TIMER.toLong(), 1, 0)
        assertTrue(texts.contains("1"))
    }

    @Test fun `the stock stopwatch links against the registered host table`() {
        instantiate(fixture("stopwatch.wasm")).export("on_start").apply()
    }

    @Test fun `void API functions are registered without a Wasm result`() {
        for ((name, signature) in GadgetApi.V1_3.functions) {
            val parsed = GadgetApi.V1_3.parseSignature(name)!!
            if (parsed.second != 'v') continue
            assertTrue("$name is $signature", ChicoryBridge.importType(parsed).returns().isEmpty())
        }
    }

    private fun readString(instance: Instance, pointer: Int): String {
        val memory = instance.memory()
        var end = pointer
        while (memory.read(end) != 0.toByte()) end++
        return String(memory.readBytes(pointer, end - pointer), Charsets.UTF_8)
    }
}
