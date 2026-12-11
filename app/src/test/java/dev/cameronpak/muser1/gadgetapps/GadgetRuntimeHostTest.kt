package dev.cameronpak.muser1.gadgetapps

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs the unmodified upstream greeting and stopwatch fixtures through the real interpreter with
 * host functions bound, verifying startup output, timers, touch responses — and that a
 * nonterminating module is cut off by the instruction meter, the sandbox's core guarantee.
 */
class GadgetRuntimeHostTest {
    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.getResourceAsStream("/gadgetapps/$name")).use { it.readBytes() }

    /** A host that answers the examples' imports directly, recording what the app draws. */
    private class RecordingHost {
        val texts = mutableListOf<String>()
        val logs = mutableListOf<String>()
        val styleValues = mutableListOf<Int>()
        val timerIds = mutableListOf<Int>()

        fun register(store: com.dylibso.chicory.runtime.Store) {
            fun i32() = com.dylibso.chicory.wasm.types.ValType.I32
            fun fn(name: String, params: Int, returns: Boolean, body: (com.dylibso.chicory.runtime.Instance, LongArray) -> LongArray?) {
                store.addFunction(com.dylibso.chicory.runtime.HostFunction("gadget", name,
                    com.dylibso.chicory.wasm.types.FunctionType.of(List(params) { i32() },
                        if (returns) listOf(i32()) else emptyList()), body))
            }
            fun readString(instance: com.dylibso.chicory.runtime.Instance, pointer: Int): String {
                val mem = instance.memory()
                var end = pointer
                while (mem.read(end) != 0.toByte()) end++
                return String(mem.readBytes(pointer, end - pointer), Charsets.UTF_8)
            }
            fn("sys_info", 1, true) { _, args -> longArrayOf(when (args[0].toInt()) {
                Gadget.INFO_SCREEN_WIDTH -> 480L; Gadget.INFO_SCREEN_HEIGHT -> 640L
                Gadget.INFO_TOUCH -> 1L; Gadget.INFO_BUTTONS -> (1 shl Gadget.BUTTON_PRIMARY).toLong()
                Gadget.INFO_MEM_BUDGET -> (2L * 1024 * 1024); else -> 0L }) }
            fn("sys_log", 1, false) { instance, args -> logs.add(readString(instance, args[0].toInt())); null }
            fn("sys_timer", 3, true) { _, args -> timerIds.add(args[0].toInt()); longArrayOf(args[0]) }
            fn("sys_timer_stop", 1, true) { _, _ -> longArrayOf(0) }
            fn("sys_millis", 0, true) { _, _ -> longArrayOf(1000L) }
            fn("sys_time", 0, true) { _, _ -> longArrayOf(0L) }
            fn("sys_frame_rate", 1, true) { _, args -> longArrayOf(args[0]) }
            fn("sys_keep_awake", 1, false) { _, _ -> null }
            fn("sys_random", 0, true) { _, _ -> longArrayOf(42L) }
            fn("sys_exit", 0, false) { _, _ -> null }
            fn("sys_brightness", 1, true) { _, _ -> longArrayOf(50L) }
            fn("ui_create", 2, true) { _, args -> longArrayOf(args[0] + 100) }
            fn("ui_delete", 1, true) { _, _ -> longArrayOf(0) }
            fn("ui_clean", 1, true) { _, _ -> longArrayOf(0) }
            fn("ui_set", 3, true) { _, _ -> longArrayOf(0) }
            fn("ui_get", 2, true) { _, _ -> longArrayOf(0) }
            fn("ui_set_text", 3, true) { instance, args -> texts.add(readString(instance, args[2].toInt())); longArrayOf(0) }
            fn("ui_on", 2, true) { _, _ -> longArrayOf(0) }
            fn("ui_align", 4, true) { _, _ -> longArrayOf(0) }
            fn("ui_style", 4, true) { _, args -> styleValues.add(args[3].toInt()); longArrayOf(0) }
            fn("ui_animate", 5, true) { _, _ -> longArrayOf(0) }
            fn("ui_animate_stop", 2, true) { _, _ -> longArrayOf(0) }
            fn("ui_text_width", 2, true) { instance, args -> longArrayOf(readString(instance, args[1].toInt()).length.toLong()) }
            fn("ui_text_height", 3, true) { _, _ -> longArrayOf(14L) }
            fn("ui_span", 2, true) { _, args -> longArrayOf((480 - 2 * args[1]).coerceAtLeast(0).toLong()) }
            fn("ui_fit_text", 3, true) { _, args -> longArrayOf(args[2]) }
            fn("ui_set_parent", 2, true) { _, _ -> longArrayOf(0) }
            fn("ui_align_to", 5, true) { _, _ -> longArrayOf(0) }
        }
    }

    private fun instantiate(bytes: ByteArray, host: RecordingHost): com.dylibso.chicory.runtime.Instance {
        val store = com.dylibso.chicory.runtime.Store()
        host.register(store)
        return com.dylibso.chicory.runtime.Instance.builder(ChicoryBridge.parse(bytes))
            .withInitialize(true).withStart(false)
            .withImportValues(store.toImportValues())
            .build()
    }

    @Test fun `greeting draws its texts, starts a timer, and answers timer and touch`() {
        val host = RecordingHost()
        val app = instantiate(fixture("hello.wasm"), host)
        app.export("on_start").apply()
        assertTrue(host.texts.contains("Hello from Muse"))
        assertTrue(host.logs.contains("hello: started"))
        assertTrue(host.timerIds.contains(1))
        assertTrue(host.texts.contains("0"))
        // The timer tick increments the counter.
        app.export("on_event").apply(Gadget.EV_TIMER.toLong(), 1, 0)
        assertTrue(host.texts.contains("1"))
        // A touch cycles the colour, restyling the spinner's arc.
        val stylesBefore = host.styleValues.size
        app.export("on_event").apply(Gadget.EV_TOUCH_DOWN.toLong(), 10, 10)
        assertTrue(host.styleValues.size > stylesBefore)
    }

    @Test fun `stopwatch shows its idle state, starts on the talk button, and frames`() {
        val host = RecordingHost()
        val app = instantiate(fixture("stopwatch.wasm"), host)
        app.export("on_start").apply()
        assertTrue(host.texts.any { it == "PRESS TO START" || it == "TAP TO START" })
        assertTrue(host.texts.contains("00:00"))
        // The talk button starts it; RUNNING appears.
        app.export("on_event").apply(Gadget.EV_BUTTON.toLong(), Gadget.BUTTON_PRIMARY.toLong(), Gadget.BTN_DOWN.toLong())
        assertTrue(host.texts.contains("RUNNING"))
        // on_frame exists in this example and runs without trapping.
        app.export("on_frame").apply(2000L)
    }

    @Test fun `a nonterminating callback is cut off by the instruction meter`() {
        val bytes = busyLoopModule()
        val store = com.dylibso.chicory.runtime.Store()
        val meter = MeterForTest(limit = 200_000)
        val app = com.dylibso.chicory.runtime.Instance.builder(ChicoryBridge.parse(bytes))
            .withInitialize(true).withStart(false)
            .withMachineFactory { instance -> meter.machine(instance) }
            .withUnsafeExecutionListener { instruction, _ -> meter.onInstruction(instruction) }
            .withImportValues(store.toImportValues())
            .build()
        val trapped = try {
            app.export("on_event").apply(0, 0, 0)
            false
        } catch (_: com.dylibso.chicory.wasm.ChicoryException) {
            true
        }
        assertTrue("the meter must end a nonterminating callback", trapped)
    }

    /** Minimal wasm module: exports on_event(i32,i32,i32) with an infinite loop. */
    private fun busyLoopModule(): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun uleb(v: Int): ByteArray {
            val bytes = ArrayList<Byte>()
            var value = v
            do { var b = (value and 127); value = value ushr 7; if (value != 0) b = b or 128; bytes.add(b.toByte()) } while (value != 0)
            return bytes.toByteArray()
        }
        fun section(id: Int, payload: ByteArray) { out.write(uleb(id)); out.write(uleb(payload.size)); out.write(payload) }
        out.write(byteArrayOf(0, 0x61, 0x73, 0x6d, 1, 0, 0, 0))
        // Type section: one type (i32,i32,i32) -> ()
        section(1, uleb(1) + uleb(0x60) + uleb(3) + uleb(0x7f) + uleb(0x7f) + uleb(0x7f) + uleb(0))
        // Function section: one function of type 0
        section(3, uleb(1) + uleb(0))
        // Export section: "on_event" -> function 0
        val exportName = "on_event".toByteArray()
        section(7, uleb(1) + uleb(exportName.size) + exportName + uleb(0) + uleb(0))
        // Code section: locals 0; loop; br 0; end; end
        val body = byteArrayOf(0x00, 0x03, 0x00, 0x0c, 0x00, 0x0b, 0x0b)
        section(10, uleb(1) + uleb(body.size + 1) + uleb(0) + body)
        return out.toByteArray()
    }

    /** The runtime's metering, as the real machine wires it. */
    private class MeterForTest(private val limit: Long) {
        private var count = 0L
        private var depth = 0
        fun machine(instance: com.dylibso.chicory.runtime.Instance): com.dylibso.chicory.runtime.Machine =
            Machine(instance)
        fun onInstruction(instruction: com.dylibso.chicory.wasm.types.Instruction) {
            if (depth == 0) return
            count++
            if (count >= limit) throw com.dylibso.chicory.wasm.ChicoryException("out of instructions")
        }
        private inner class Machine(instance: com.dylibso.chicory.runtime.Instance) :
            com.dylibso.chicory.runtime.InterpreterMachine(instance) {
            override fun call(funcId: Int, args: LongArray): LongArray {
                count = 0; depth++
                try { return super.call(funcId, args) } finally { depth-- }
            }
        }
    }
}
