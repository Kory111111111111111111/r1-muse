package dev.cameronpak.muser1.gadgetapps

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.dylibso.chicory.runtime.Instance
import com.dylibso.chicory.runtime.Memory
import com.dylibso.chicory.runtime.MStack
import com.dylibso.chicory.runtime.Store
import com.dylibso.chicory.wasm.ChicoryException
import com.dylibso.chicory.wasm.types.Instruction
import com.dylibso.chicory.wasm.types.MemoryLimits
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The sandboxed runtime for one gadget app, on one dedicated thread. The module is validated
 * first (see [GadgetValidator]); everything it may call is a [GadgetHost] import; every callback
 * is instruction-metered like WAMR's metering in the upstream firmware. A meter overrun, a trap
 * or a host error ends the app and is reported through [Listener].
 *
 * All app execution happens on the runtime thread; the UI thread talks to it through
 * [postEvent]/[stop], and the app's view tree lives on the UI thread (see [GadgetHost]).
 */
internal class GadgetRuntime(
    private val app: InstalledApp,
    private val host: GadgetHost,
    private val listener: Listener,
    private val api: GadgetApi = GadgetApi.V1_3,
    private val threadName: String = "gadget-app",
) {
    interface Listener {
        /** The module loaded, on_start ran, and the app is live. */
        fun onStarted(info: RunInfo)
        /** The app stopped: [reason] is a STOP_ constant, [exit] the trap message when it trapped. */
        fun onStopped(reason: Int, exit: RunInfo.Exit?)
        /** A sys_log line from the app, seconds-since-start prefixed by the host. */
        fun onLog(line: String)
    }

    data class RunInfo(
        val name: String,
        val bytes: Int,
        val loadMs: Long,
        val memoryKb: Int,
        val startedAt: Long = SystemClock.elapsedRealtime(),
        var frames: Long = 0,
        var events: Long = 0,
        var peakKb: Int = memoryKb,
    ) {
        data class Exit(val reason: String, val message: String)
        val runningS get() = (SystemClock.elapsedRealtime() - startedAt) / 1000
    }

    private val thread = Thread(this::run, threadName)
    private val main = Handler(Looper.getMainLooper())
    private val stopping = AtomicBoolean(false)
    private val stoppedSignal = CountDownLatch(1)
    @Volatile private var instance: Instance? = null
    @Volatile private var stopped = false
    private var info: RunInfo? = null
    private val pump = EventPump()
    private data class Completion(val result: Int, val bytes: ByteArray?)
    private val pendingCompletions = ConcurrentHashMap<Int, Completion>()

    /** The machine that meters each host-initiated callback against the API's instruction limits. */
    private inner class MeteredMachine(instance: Instance) :
        com.dylibso.chicory.runtime.InterpreterMachine(instance) {

        override fun call(funcId: Int, args: LongArray): LongArray {
            val top = currentMeter().depth == 0
            if (!top) return resultsFor(super.call(funcId, args))
            val limit = if (meterLimitOverride > 0) meterLimitOverride else api.limits.instructions
            beginCallback(limit)
            val result = try { super.call(funcId, args) } finally { endCallback() }
            return resultsFor(result)
        }

        /** Chicory returns null for a function with no results; a non-null Kotlin return would NPE. */
        private fun resultsFor(result: LongArray?): LongArray = result ?: LongArray(0)
    }

    /** App-visible event: touch, button, timer, done, screen. Queued, drained in order. */
    inner class EventPump {
        private val queue = ArrayDeque<Triple<Int, Int, Int>>()
        private val lock = Object()

        fun offer(type: Int, a: Int, b: Int): Boolean {
            synchronized(lock) {
                if (queue.size >= 64 - GadgetApi.V1_3.limits.ops || stopped) return false
                queue.addLast(Triple(type, a, b))
                lock.notifyAll()
                return true
            }
        }

        fun offerCompletion(type: Int, a: Int, b: Int): Boolean {
            synchronized(lock) {
                if (queue.size >= 64 || stopped) return false
                queue.addLast(Triple(type, a, b))
                lock.notifyAll()
                return true
            }
        }

        fun waitNext(timeoutMs: Long): Triple<Int, Int, Int>? = synchronized(lock) {
            if (queue.isEmpty()) lock.wait(timeoutMs)
            queue.removeFirstOrNull()
        }

        fun wake() = synchronized(lock) { lock.notifyAll() }

        fun stop(reason: Int) = synchronized(lock) {
            queue.clear()
            queue.addLast(Triple(-1, reason, 0))
            lock.notifyAll()
        }

        fun stopAfterEvent(type: Int, a: Int, b: Int, reason: Int) = synchronized(lock) {
            queue.clear()
            queue.addLast(Triple(type, a, b))
            queue.addLast(Triple(-1, reason, 0))
            lock.notifyAll()
        }

        val pending get() = synchronized(lock) { queue.size }
    }

    fun start() {
        thread.start()
    }

    /** Stops the app after its current callback; runs on_stop(STOP_USER) and frees everything. */
    fun stop(reason: Int = Gadget.STOP_USER) {
        if (!stopping.compareAndSet(false, true)) return
        pump.stop(reason)
    }

    /** Delivers the specified final event before on_stop, even when the queue is otherwise full. */
    fun stopAfterEvent(reason: Int, type: Int, a: Int, b: Int) {
        if (!stopping.compareAndSet(false, true)) return
        pump.stopAfterEvent(type, a, b, reason)
    }

    /** Queues on_event(type, a, b) for the app; dropped once stopping. */
    fun postEvent(type: Int, a: Int, b: Int) {
        pump.offer(type, a, b)
    }

    /** Queue a completion so its bytes are copied into Wasm memory on the runtime thread. */
    fun completeOp(opId: Int, result: Int, bytes: ByteArray? = null): Boolean {
        pendingCompletions[opId] = Completion(result, bytes)
        if (pump.offerCompletion(Gadget.EV_DONE, opId, result)) return true
        pendingCompletions.remove(opId)
        host.cancelOp(opId)
        return false
    }

    /** True while the module is loaded and not stopping. */
    val isRunning: Boolean get() = !stopped && instance != null

    fun awaitStopped(timeoutMs: Long): Boolean {
        if (Thread.currentThread() === thread) return false
        return try {
            stoppedSignal.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    /** Frame tick: called by the host on the UI thread while the screen is on and on_frame exists. */
    fun onFrame() {
        if (!isRunning || stopping.get()) return
        info?.let { it.frames++ }
        pump.offer(GadgetRuntimeFrameSentinel, 0, 0)
    }

    // ---- The runtime thread ----

    private class MeteredException(message: String) : ChicoryException(message)

    private class Exports(
        val onStart: com.dylibso.chicory.runtime.ExportFunction,
        val onEvent: com.dylibso.chicory.runtime.ExportFunction?,
        val onFrame: com.dylibso.chicory.runtime.ExportFunction?,
        val onStop: com.dylibso.chicory.runtime.ExportFunction?,
        val frameRate: Int,
    )

    private fun run() {
        val started = SystemClock.elapsedRealtime()
        val exports = try {
            loadModule(started)
        } catch (refusal: Refusal) {
            deliverStopped(Gadget.STOP_USER, RunInfo.Exit(refusal.code, refusal.detail)); return
        } catch (error: Exception) {
            android.util.Log.e("MuseR1", "gadget load failed", error)
            deliverStopped(Gadget.STOP_USER, RunInfo.Exit("invalid_app", error.message ?: "could not load")); return
        }
        listener.onStarted(checkNotNull(info))
        var stopReason = -1
        // The event loop: callbacks strictly one at a time, each metered.
        loop@ while (true) {
            val next = pump.waitNext(if (exports.frameRate > 0) 34L else 500L) ?: continue
            if (next.first == -1) { stopReason = next.second; break }
            if (next.first == GadgetRuntimeFrameSentinel) {
                if (exports.onFrame != null) call("on_frame", exports.onFrame, longArrayOf(SystemClock.elapsedRealtime() - started))
                continue
            }
            val event = if (next.first == Gadget.EV_DONE) {
                val completion = pendingCompletions.remove(next.second)
                if (completion == null) next
                else Triple(next.first, next.second, host.completeOp(next.second, completion.result, completion.bytes))
            } else next
            info?.let { it.events++ }
            exports.onEvent?.let { call("on_event", it, longArrayOf(event.first.toLong(), event.second.toLong(), event.third.toLong())) }
            if (stopped) break
        }
        // on_stop: state_save calls made here still run (the host keeps the pump alive for them).
        exports.onStop?.let {
            try { call("on_stop", it, longArrayOf(if (stopReason == -1) Gadget.STOP_USER.toLong() else stopReason.toLong())) }
            catch (_: ChicoryException) {}
        }
        deliverStopped(if (stopReason == -1) Gadget.STOP_USER else stopReason, lastExit)
    }

    private var lastExit: RunInfo.Exit? = null

    private fun loadModule(startedMs: Long): Exports {
        val bytes = app.module
        val parsed = ChicoryBridge.parse(bytes)
        // One bounded linear memory within the app's budget; the budget is the whole footprint.
        val budgetPages = api.limits.budgetBytes / 1024 / 32 // keep headroom for host-side bookkeeping
        val declared = ChicoryBridge.memoryLimits(parsed)
        val initialPages = declared?.first ?: 1
        val maxPages = minOf(declared?.second ?: initialPages, budgetPages)
        if (initialPages > maxPages) throw Refusal.OutOfMemory("module wants ${initialPages * 64} KiB; the budget allows ${maxPages * 64}")
        val store = Store()
        host.register(store)
        val memoryFactory: (MemoryLimits) -> Memory = { limits -> host.newMemory(limits) }
        val built = Instance.builder(parsed)
            .withInitialize(true)
            .withStart(false) // no _start; the gadget calls on_start itself
            .withMemoryLimits(MemoryLimits(initialPages, maxPages))
            .withMemoryFactory(memoryFactory)
            .withMachineFactory { instance -> MeteredMachine(instance) }
            .withImportValues(store.toImportValues())
            .withUnsafeExecutionListener { instruction, stack -> onInstruction(instruction, stack) }
            .build()
        instance = built
        // A module may have no memory section; that is not an error, but there are no pages to measure.
        val memKb = if (declared != null) built.memory().pages() * 64 else 0
        info = RunInfo(app.name, bytes.size, SystemClock.elapsedRealtime() - startedMs, memKb)
        val onStart = try { built.export("on_start") } catch (_: Exception) { throw Refusal.Invalid("on_start is not exported") }
        // on_start (and module init) get the larger meter.
        meterLimitOverride = api.limits.instructionsStart
        try { onStart.apply() } catch (error: ChicoryException) {
            throw Refusal.Trapped("on_start: ${error.message ?: "trapped"}")
        } finally { meterLimitOverride = 0 }
        val exports = built.exports()
        fun optional(name: String) = try { exports.function(name) } catch (_: Exception) { null }
        return Exports(
            onStart, optional("on_event"), optional("on_frame"), optional("on_stop"),
            host.frameRate(),
        )
    }

    /** Runs one callback under the instruction meter. Called only on the runtime thread. */
    private fun call(what: String, fn: com.dylibso.chicory.runtime.ExportFunction, args: LongArray) {
        meterLimitOverride = 0
        try {
            fn.apply(*args)
        } catch (meter: MeteredException) {
            if (lastExit == null) lastExit = RunInfo.Exit("trap", "$what ran out of instructions")
            stopped = true
            pump.wake()
        } catch (trap: ChicoryException) {
            if (lastExit == null) lastExit = RunInfo.Exit("trap", "$what: ${trap.message ?: "trapped"}")
            stopped = true
            pump.wake()
        } catch (hostError: GadgetHost.FatalException) {
            if (lastExit == null) lastExit = RunInfo.Exit("trap", "$what: ${hostError.message}")
            stopped = true
            pump.wake()
        }
    }

    // ---- Metering ----

    @Volatile var meterLimitOverride: Long = 0
    private val metered = ThreadLocal.withInitial<Meter> { Meter() }

    private fun currentMeter(): Meter = checkNotNull(metered.get())

    internal class Meter {
        var count = 0L
        var limit = 0L
        var depth = 0
    }

    /** The ExecutionListener hook: counts instructions, throws once the callback's budget is gone. */
    fun onInstruction(instruction: Instruction, stack: MStack) {
        val meter = currentMeter()
        if (meter.depth == 0) return // between callbacks
        meter.count++
        if (meter.count >= meter.limit) {
            throw MeteredException("out of instructions")
        }
    }

    private fun beginCallback(limit: Long) {
        val meter = currentMeter()
        meter.limit = limit
        meter.count = 0
        meter.depth++
    }

    private fun endCallback() {
        currentMeter().depth--
    }

    private fun deliverStopped(reason: Int, exit: RunInfo.Exit?) {
        stopped = true
        host.discardPendingBuffers()
        pendingCompletions.clear()
        instance = null
        try {
            listener.onStopped(reason, exit ?: lastExit)
        } finally {
            stoppedSignal.countDown()
        }
    }

    private companion object {
        const val GadgetRuntimeFrameSentinel = 900
    }
}
