package dev.cameronpak.muser1.gadgetapps

import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import com.dylibso.chicory.runtime.Instance
import com.dylibso.chicory.runtime.Memory
import com.dylibso.chicory.wasm.types.MemoryLimits
import com.dylibso.chicory.runtime.Store
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The `gadget` import module: the functions of the pinned API, answered by Android widgets or
 * by the Muse link. Imports run on the UI thread because they change a view tree. File and
 * state requests are asynchronous and finish with EV_DONE.
 */
internal class GadgetHost(
    private val widgetHost: GadgetWidgetHost,
    private val board: GadgetValidator.Board,
    private val manifest: GadgetManifest,
    private val api: GadgetApi,
    private val budget: GadgetBudget,
    private val services: Services,
    private val emit: (type: Int, a: Int, b: Int) -> Unit,
    private val log: (String) -> Unit,
    private val onStopRequested: () -> Unit,
) {
    /** What the host needs from the app service. */
    interface Services {
        /** Link to the VM is up. */
        fun connected(): Boolean
        /** Read a file from the app's VM folder. Finishes with EV_DONE. */
        fun fileRead(path: String, offset: Int, maxBytes: Int, opId: Int)
        /** Save app state to the VM. */
        fun stateSave(name: String, data: ByteArray, opId: Int)
        /** Load app state from the VM, or the local copy. */
        fun stateLoad(name: String, maxBytes: Int, opId: Int)
        /** Send a chat message as the app. Finishes with EV_DONE. */
        fun chatSend(text: String, opId: Int)
        /** Chat snapshot for the chat_* calls. */
        fun chatMessages(): List<ChatMessage>
        /** Muse mode, a MUSE_ constant. */
        fun museMode(): Int
        fun museCaption(): String
    }

    data class ChatMessage(
        val id: Int,
        val role: Int,
        val text: String,
        val done: Boolean,
    )

    class FatalException(message: String) : RuntimeException(message)

    private val startMs = SystemClock.elapsedRealtime()
    private val uiHandler = Handler(Looper.getMainLooper())
    private var nextOpId = 1
    private data class PendingBuffer(val memory: Memory, val pointer: Int, val size: Int)
    private val pendingBuffers = ConcurrentHashMap<Int, PendingBuffer>()
    private val pendingOps = ConcurrentHashMap.newKeySet<Int>()
    private var keepAwake = false
    private var frameRate = 0
    private var frameRateChanged: (() -> Unit)? = null
    private val timers = HashMap<Int, Timer>()
    private var chatFollowing = false

    private inner class Timer(val id: Int, var periodMs: Int, var repeat: Boolean, var scheduled: Runnable? = null)

    fun frameRate(): Int = frameRate
    fun setFrameRateCallback(callback: () -> Unit) { frameRateChanged = callback }

    /** Reserves the module's memory inside the app budget. */
    fun newMemory(limits: MemoryLimits): Memory {
        val maxBytes = limits.maximumPages().toLong() * 65536L
        if (!budget.hasBytes((maxBytes / 2).toInt())) throw FatalException("module memory exceeds the app's budget")
        budget.chargeBytes((maxBytes / 2).toInt())
        return com.dylibso.chicory.runtime.ByteArrayMemory(limits)
    }

    /** Adds every import to the store. */
    fun register(store: Store) {
        store.addFunction(*ChicoryBridge.hostFunctions(api) { name -> handler(name) }.toTypedArray())
    }

    private fun handler(name: String): com.dylibso.chicory.runtime.WasmFunctionHandle {
        return com.dylibso.chicory.runtime.WasmFunctionHandle { instance, args ->
            callOnUi { dispatch(name, instance, args) }
        }
    }

    private fun callOnUi(action: () -> LongArray): LongArray {
        if (Looper.myLooper() == Looper.getMainLooper()) return action()
        val result = AtomicReference<LongArray?>()
        val failure = AtomicReference<Exception?>()
        val active = java.util.concurrent.atomic.AtomicBoolean(true)
        val finished = CountDownLatch(1)
        val task = Runnable {
            if (!active.get()) {
                finished.countDown()
                return@Runnable
            }
                try {
                    result.set(action())
                } catch (error: Exception) {
                    failure.set(error)
                } finally {
                    finished.countDown()
                }
        }
        if (!uiHandler.post(task)) throw FatalException("Android UI thread is unavailable")
        try {
            if (!finished.await(5, TimeUnit.SECONDS)) {
                active.set(false)
                uiHandler.removeCallbacks(task)
                throw FatalException("Android UI call timed out")
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw FatalException("Android UI call was interrupted")
        }
        failure.get()?.let {
            if (it is FatalException) throw it
            throw FatalException("Android UI host call failed: ${it.message ?: "unknown host error"}")
        }
        return result.get() ?: throw FatalException("Android UI call returned no result")
    }

    /** Dispatches one import by name. */
    private fun dispatch(name: String, instance: Instance, args: LongArray): LongArray = when (name) {
        "sys_millis" -> longArrayOf((SystemClock.elapsedRealtime() - startMs).coerceAtMost(Int.MAX_VALUE.toLong()))
        "sys_time" -> longArrayOf(System.currentTimeMillis())
        "sys_log" -> { log(readString(instance, args[0].toInt())); longArrayOf() }
        "sys_info" -> longArrayOf(sysInfo(args[0].toInt()).toLong())
        "sys_random" -> longArrayOf((java.util.Random().nextInt().toLong() and 0xFFFFFFFFL))
        "sys_timer" -> longArrayOf(sysTimer(args[0].toInt(), args[1].toInt(), args[2].toInt()).toLong())
        "sys_timer_stop" -> longArrayOf(sysTimerStop(args[0].toInt()).toLong())
        "sys_frame_rate" -> {
            frameRate = args[0].toInt().coerceIn(0, api.limits.frameRate)
            frameRateChanged?.invoke()
            longArrayOf(frameRate.toLong())
        }
        "sys_keep_awake" -> { keepAwake = args[0].toInt() != 0; servicesWake(keepAwake); longArrayOf() }
        "sys_exit" -> { onStopRequested(); longArrayOf() }
        "sys_brightness" -> longArrayOf(servicesBrightness(args[0].toInt()).toLong())

        "ui_create" -> longArrayOf(widgetHost.create(args[0].toInt(), args[1].toInt()).toLong())
        "ui_delete" -> longArrayOf(widgetHost.delete(args[0].toInt()).toLong())
        "ui_clean" -> longArrayOf(widgetHost.clean(args[0].toInt()).toLong())
        "ui_set" -> longArrayOf(widgetHost.set(args[0].toInt(), args[1].toInt(), args[2].toInt()).toLong())
        "ui_get" -> longArrayOf(widgetHost.get(args[0].toInt(), args[1].toInt()).toLong())
        "ui_style" -> longArrayOf(widgetHost.style(args[0].toInt(), args[1].toInt(), args[2].toInt(), args[3].toInt()).toLong())
        "ui_set_text" -> longArrayOf(widgetHost.setText(args[0].toInt(), args[1].toInt(), readString(instance, args[2].toInt())).toLong())
        "ui_get_text" -> uiGetText(instance, args)
        "ui_on" -> longArrayOf(widgetHost.on(args[0].toInt(), args[1].toInt()).toLong())
        "ui_align" -> longArrayOf(widgetHost.align(args[0].toInt(), args[1].toInt(), args[2].toInt(), args[3].toInt()).toLong())
        "ui_align_to" -> longArrayOf(widgetHost.alignTo(args[0].toInt(), args[1].toInt(), args[2].toInt(), args[3].toInt(), args[4].toInt()).toLong())
        "ui_set_parent" -> longArrayOf(widgetHost.setParent(args[0].toInt(), args[1].toInt()).toLong())
        "ui_style_create" -> longArrayOf(widgetHost.styleCreate().toLong())
        "ui_style_set" -> longArrayOf(widgetHost.styleSet(args[0].toInt(), args[1].toInt(), args[2].toInt()).toLong())
        "ui_style_add" -> longArrayOf(widgetHost.styleAdd(args[0].toInt(), args[1].toInt(), args[2].toInt()).toLong())
        "ui_text_width" -> longArrayOf(widgetHost.textWidth(args[0].toInt(), readString(instance, args[1].toInt())).toLong())
        "ui_text_height" -> longArrayOf(widgetHost.textHeight(args[0].toInt(), args[1].toInt(), readString(instance, args[2].toInt())).toLong())
        "ui_span" -> longArrayOf(widgetHost.span(args[0].toInt(), args[1].toInt()).toLong())
        "ui_fit_text" -> longArrayOf(widgetHost.fitText(args[0].toInt(), args[1].toInt(), args[2].toInt()).toLong())
        "ui_animate" -> longArrayOf(widgetHost.animate(args[0].toInt(), args[1].toInt(), args[2].toInt(), args[3].toInt(), args[4].toInt()).toLong())
        "ui_animate_stop" -> longArrayOf(widgetHost.animateStop(args[0].toInt(), args[1].toInt()).toLong())

        // Widgets this build does not render return ERR_UNSUPPORTED.
        "ui_scroll_to", "ui_roller_select", "ui_scroll_to_view", "ui_navigation", "ui_grid", "ui_grid_cell",
        "ui_image_load", "ui_image_set", "ui_line_points", "ui_chart_series", "ui_chart_set", "ui_chart_push",
        "ui_table_cell", "ui_table_column_width", "ui_scale_needle" -> longArrayOf(Gadget.ERR_UNSUPPORTED.toLong())
        "cv_fill", "cv_opa", "cv_rect", "cv_rect_style", "cv_border", "cv_line", "cv_arc", "cv_triangle",
        "cv_text", "cv_pixels" -> longArrayOf(canvasCall(name, instance, args))

        "muse_mode" -> longArrayOf(services.museMode().toLong())
        "muse_caption" -> { writeOut(instance, args[0].toInt(), args[1].toInt(), services.museCaption()); longArrayOf() }
        "muse_talk_key" -> longArrayOf() // the side button stays Muse's

        "chat_open" -> when {
            "chat.read" !in manifest.uses -> longArrayOf(Gadget.ERR_DENIED.toLong())
            else -> { chatFollowing = true; emitChatEvents(); longArrayOf() }
        }
        "chat_close" -> { chatFollowing = false; longArrayOf() }
        "chat_latest" -> when {
            !chatFollowing -> longArrayOf(Gadget.ERR_DENIED.toLong())
            else -> {
                val message = services.chatMessages().getOrNull(args[0].toInt())
                longArrayOf(message?.id?.toLong() ?: Gadget.ERR_NOT_FOUND.toLong())
            }
        }
        "chat_info" -> when {
            !chatFollowing -> longArrayOf(Gadget.ERR_DENIED.toLong())
            else -> {
                val message = services.chatMessages().firstOrNull { it.id == args[0].toInt() }
                if (message == null) longArrayOf(Gadget.ERR_NOT_FOUND.toLong())
                else when (args[1].toInt()) {
                    Gadget.CHAT_INFO_ROLE -> longArrayOf(message.role.toLong())
                    Gadget.CHAT_INFO_LENGTH -> longArrayOf(message.text.toByteArray(Charsets.UTF_8).size.toLong())
                    Gadget.CHAT_INFO_DONE -> longArrayOf(if (message.done) 1 else 0)
                    Gadget.CHAT_INFO_TRUNCATED -> longArrayOf(if (message.text.length > api.limits.chatTextBytes) 1 else 0)
                    else -> longArrayOf(Gadget.ERR_ARG.toLong())
                }
            }
        }
        "chat_text" -> when {
            !chatFollowing -> longArrayOf(Gadget.ERR_DENIED.toLong())
            else -> {
                val message = services.chatMessages().firstOrNull { it.id == args[0].toInt() }
                if (message == null) longArrayOf(Gadget.ERR_NOT_FOUND.toLong())
                else {
                    val bytes = message.text.toByteArray(Charsets.UTF_8)
                    val offset = args[1].toInt()
                    if (offset >= bytes.size) { writeOut(instance, args[2].toInt(), args[3].toInt(), ""); longArrayOf() }
                    else {
                        val slice = bytes.copyOfRange(offset, minOf(bytes.size, offset + api.limits.chatTextBytes))
                        writeOut(instance, args[2].toInt(), args[3].toInt(), String(slice, Charsets.UTF_8))
                        longArrayOf(bytes.size.toLong())
                    }
                }
            }
        }
        "chat_send" -> when {
            "chat.send" !in manifest.uses -> longArrayOf(Gadget.ERR_DENIED.toLong())
            else -> {
                val text = readString(instance, args[0].toInt())
                if (text.isBlank()) longArrayOf(Gadget.ERR_ARG.toLong())
                else {
                    val opId = reserveOp()
                    if (opId == null) longArrayOf(Gadget.ERR_BUSY.toLong()) else {
                        services.chatSend("[${manifest.name} on the gadget] $text".take(2048), opId)
                        longArrayOf(opId.toLong())
                    }
                }
            }
        }

        "file_read" -> {
            val path = readString(instance, args[0].toInt())
            val offset = args[1].toInt()
            val requested = args[3].toInt()
            val resolved = resolvePath(path)
            when {
                offset < 0 || requested <= 0 -> longArrayOf(Gadget.ERR_ARG.toLong())
                resolved.second != 0 -> longArrayOf(resolved.second.toLong())
                else -> {
                    val capacity = minOf(requested, api.limits.readBytes)
                    val opId = reserveOp()
                    when {
                        opId == null -> longArrayOf(Gadget.ERR_BUSY.toLong())
                        !validBuffer(instance.memory(), args[2].toInt(), capacity) -> {
                            cancelOp(opId)
                            longArrayOf(Gadget.ERR_ARG.toLong())
                        }
                        else -> {
                        pendingBuffers[opId] = PendingBuffer(instance.memory(), args[2].toInt(), capacity)
                        services.fileRead(resolved.first, offset, capacity, opId)
                        longArrayOf(opId.toLong())
                        }
                    }
                }
            }
        }
        "state_save" -> {
            val name = readString(instance, args[0].toInt())
            if (!validStateName(name)) longArrayOf(Gadget.ERR_ARG.toLong())
            else {
                val (ptr, len) = bufferArgs(args)
                val data = instance.memory().readBytes(ptr, len)
                if (data.size > api.limits.stateBytes) longArrayOf(Gadget.ERR_TOO_LARGE.toLong())
                else {
                    val opId = reserveOp()
                    if (opId == null) longArrayOf(Gadget.ERR_BUSY.toLong()) else {
                        services.stateSave(name, data, opId)
                        longArrayOf(opId.toLong())
                    }
                }
            }
        }
        "state_load" -> {
            val name = readString(instance, args[0].toInt())
            if (!validStateName(name)) longArrayOf(Gadget.ERR_ARG.toLong()) else {
                val (pointer, requested) = bufferArgs(args)
                when {
                    requested <= 0 -> longArrayOf(Gadget.ERR_ARG.toLong())
                    else -> {
                        val capacity = minOf(requested, api.limits.readBytes)
                        val opId = reserveOp()
                        when {
                            opId == null -> longArrayOf(Gadget.ERR_BUSY.toLong())
                            !validBuffer(instance.memory(), pointer, capacity) -> {
                                cancelOp(opId)
                                longArrayOf(Gadget.ERR_ARG.toLong())
                            }
                            else -> {
                            pendingBuffers[opId] = PendingBuffer(instance.memory(), pointer, capacity)
                            services.stateLoad(name, capacity, opId)
                            longArrayOf(opId.toLong())
                            }
                        }
                    }
                }
            }
        }

        // No devices on this gadget, so every dev_* call fails cleanly.
        "dev_count" -> longArrayOf(0)
        "dev_name", "dev_find", "dev_describe", "dev_field", "dev_read", "dev_open", "dev_take",
        "dev_close", "dev_action", "dev_call", "dev_event" -> longArrayOf(Gadget.ERR_NOT_FOUND.toLong())

        else -> longArrayOf(Gadget.ERR_UNSUPPORTED.toLong())
    }

    private fun validStateName(name: String): Boolean =
        name.isNotEmpty() && name.length <= api.limits.nameChars &&
            name.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' || it == '.' }

    private fun uiGetText(instance: Instance, args: LongArray): LongArray {
        val handle = args[0].toInt(); val prop = args[1].toInt()
        val ptr = args[2].toInt(); val size = args[3].toInt()
        val text = widgetHost.getText(handle, prop) ?: return longArrayOf(Gadget.ERR_ARG.toLong())
        val bytes = text.toByteArray(Charsets.UTF_8)
        val fit = minOf(bytes.size, size - 1).coerceAtLeast(0)
        instance.memory().write(ptr, bytes.copyOf(fit) + byteArrayOf(0))
        return longArrayOf(bytes.size.toLong())
    }

    private fun sysInfo(key: Int): Int = when (key) {
        Gadget.INFO_API_VERSION -> api.version.split('.').let { (it[0].toIntOrNull() ?: 1) * 100 + (it[1].toIntOrNull() ?: 0) }
        Gadget.INFO_SCREEN_WIDTH -> board.width
        Gadget.INFO_SCREEN_HEIGHT -> board.height
        Gadget.INFO_ROUND -> if (board.round) 1 else 0
        Gadget.INFO_SAFE_INSET -> 0
        Gadget.INFO_TOUCH -> if (board.touch) 1 else 0
        Gadget.INFO_BUTTONS -> board.buttons.fold(0) { acc, b -> acc or (1 shl b) }
        Gadget.INFO_KNOB -> if (board.knob) 1 else 0
        Gadget.INFO_MEM_BUDGET -> budget.limit
        Gadget.INFO_MEM_USED -> budget.usedBytes
        Gadget.INFO_CONNECTED -> if (services.connected()) 1 else 0
        else -> Gadget.ERR_ARG
    }

    private fun sysTimer(id: Int, ms: Int, repeat: Int): Int {
        if (id !in 1..api.limits.timers || ms < 10) return Gadget.ERR_ARG
        if (id !in timers && timers.size >= api.limits.timers) return Gadget.ERR_LIMIT
        val timer = timers.getOrPut(id) { Timer(id, ms, repeat != 0) }
        timer.periodMs = ms
        timer.repeat = repeat != 0
        scheduleTimer(timer)
        return id
    }

    private fun sysTimerStop(id: Int): Int {
        val timer = timers.remove(id) ?: return Gadget.ERR_ARG
        timer.scheduled?.let { widgetHost.view.removeCallbacks(it) }
        return 0
    }

    private fun scheduleTimer(timer: Timer) {
        timer.scheduled?.let { widgetHost.view.removeCallbacks(it) }
        val runnable = object : Runnable {
            override fun run() {
                if (!timers.containsKey(timer.id)) return
                emit(Gadget.EV_TIMER, timer.id, 0)
                if (timer.repeat) widgetHost.view.postDelayed(this, timer.periodMs.toLong())
                else timers.remove(timer.id)
            }
        }
        timer.scheduled = runnable
        widgetHost.view.postDelayed(runnable, timer.periodMs.toLong())
    }

    private var wakeCallback: ((Boolean) -> Unit)? = null
    fun setWakeCallback(callback: (Boolean) -> Unit) { wakeCallback = callback }
    private fun servicesWake(on: Boolean) { wakeCallback?.invoke(on) }

    private var brightnessCallback: ((Int) -> Int)? = null
    fun setBrightnessCallback(callback: (Int) -> Int) { brightnessCallback = callback }
    private fun servicesBrightness(percent: Int): Int {
        if (percent != -1 && percent !in 1..100) return Gadget.ERR_ARG
        return brightnessCallback?.invoke(percent) ?: 0
    }

    private fun canvasCall(name: String, instance: Instance, args: LongArray): Long {
        val canvasHandle = args[0].toInt()
        // cv_text reads its string from app memory. Pass the text over.
        val text = if (name == "cv_text") readString(instance, args[7].toInt()) else ""
        widgetHost.canvasCall(canvasHandle, name, args, text)
        return 0L
    }

    // completions from the services

    /** Copies a finished read into its Wasm buffer, then delivers EV_DONE. */
    fun completeOp(opId: Int, result: Int, bytes: ByteArray?): Int {
        pendingOps.remove(opId)
        val pending = pendingBuffers.remove(opId) ?: return result
        if (result < 0) return result
        val data = bytes ?: ByteArray(0)
        if (data.size > pending.size) return Gadget.ERR_TOO_LARGE
        return try {
            pending.memory.write(pending.pointer, data)
            data.size
        } catch (_: com.dylibso.chicory.wasm.ChicoryException) {
            Gadget.ERR_ARG
        }
    }

    fun discardPendingBuffers() {
        pendingBuffers.clear()
        pendingOps.clear()
    }
    fun cancelOp(opId: Int) {
        pendingOps.remove(opId)
        pendingBuffers.remove(opId)
    }

    private fun reserveOp(): Int? {
        if (pendingOps.size >= api.limits.ops) return null
        val opId = nextOpId++
        return if (pendingOps.add(opId)) opId else null
    }

    /** Chat changed while the app follows it. */
    fun chatChanged(kind: Int, value: Int) {
        if (chatFollowing) emit(Gadget.EV_CHAT, kind, value)
    }

    private fun resolvePath(path: String): Pair<String, Int> {
        val clean = when {
            path.startsWith("~/") -> path.removePrefix("~/")
            path.startsWith("/") -> path.removePrefix("/")
            else -> path
        }
        if (clean.isBlank() || clean.split('/').any { it.isBlank() || it == "." || it == ".." }) {
            return "" to Gadget.ERR_ARG
        }
        return when {
            path.startsWith("/") && "files.gadget" !in manifest.uses -> "" to Gadget.ERR_DENIED
            path.startsWith("/") -> "/$clean" to 0
            path.startsWith("~/") && "files.home" !in manifest.uses -> "" to Gadget.ERR_DENIED
            path.startsWith("~/") -> "~/$clean" to 0
            else -> clean to 0
        }
    }

    private fun validBuffer(memory: Memory, pointer: Int, size: Int): Boolean {
        if (pointer < 0 || size < 0) return false
        val end = pointer.toLong() + size.toLong()
        return end <= memory.pages().toLong() * 65536L
    }

    // memory helpers

    private fun readString(instance: Instance, pointer: Int): String {
        if (pointer < 0) throw FatalException("string pointer out of range")
        val memory = instance.memory()
        val end = run {
            var p = pointer
            val limit = pointer + 4096.coerceAtMost((memory.pages() * 65536) - pointer)
            while (p < limit && memory.read(p) != 0.toByte()) p++
            p
        }
        val bytes = instance.memory().readBytes(pointer, end - pointer)
        return String(bytes, Charsets.UTF_8)
    }

    private fun writeOut(instance: Instance, pointer: Int, size: Int, text: String) {
        if (size <= 0) return
        val bytes = text.toByteArray(Charsets.UTF_8)
        val fit = minOf(bytes.size, size - 1).coerceAtLeast(0)
        instance.memory().write(pointer, bytes.copyOf(fit) + byteArrayOf(0))
    }

    private fun bufferArgs(args: LongArray): Pair<Int, Int> {
        // buffer args: pointer, then length
        val ptr = args[args.size - 2].toInt()
        val len = args[args.size - 1].toInt()
        if (len < 0) throw FatalException("negative buffer length")
        return ptr to len
    }

    private fun emitChatEvents() {
        val messages = services.chatMessages()
        for (message in messages) chatChanged(Gadget.CHAT_MESSAGE, message.id)
    }
}
