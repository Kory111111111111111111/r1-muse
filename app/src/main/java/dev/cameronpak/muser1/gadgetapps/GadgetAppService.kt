package dev.cameronpak.muser1.gadgetapps

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/**
 * The gadget-app service: one running app at a time, the documented app.* commands, and the
 * launcher. Muse creates, runs, stops, installs, lists and removes apps through [handle];
 * the owner opens installed apps from the launcher.
 *
 * Only implemented commands are advertised to Muse (see [MuseConnection]); this class rejects
 * anything else with the same error shape the upstream firmware uses.
 */
internal class GadgetAppService(
    private val context: Context,
    private val board: GadgetValidator.Board,
    private val listener: Listener,
) {
    interface Listener {
        /** The app's view should be shown full screen (already on the UI thread). */
        fun showAppView(view: android.view.ViewGroup, title: String)
        /** The app stopped; show the face (or the launcher) again. */
        fun onAppStopped(name: String, reason: Int, message: String?)
        /** A sys_log line from the running app. */
        fun onLog(line: String)
        /** Keeps the screen awake while an app wants it (sys_keep_awake). */
        fun keepAwake(on: Boolean)
        /** Screen brightness override while the app runs; null restores the owner's setting. */
        fun brightness(percent: Int)
        /** The link state changed for the running app. */
        fun setLinkState(up: Boolean, notifyApp: Boolean)
        /** VM-backed requests for the running app (files, state, chat). */
        fun requestFileRead(app: String, path: String, offset: Int, maxBytes: Int, opId: Int)
        fun requestStateSave(app: String, name: String, data: ByteArray, opId: Int)
        fun requestStateLoad(app: String, name: String, maxBytes: Int, opId: Int)
        fun requestChatSend(app: String, text: String, opId: Int)
        fun chatMessages(): List<GadgetHost.ChatMessage>
        fun museMode(): Int
        fun museCaption(): String
    }

    val store = GadgetAppStore(context)
    private val main = Handler(Looper.getMainLooper())
    private var runtime: GadgetRuntime? = null
    private var running: InstalledApp? = null
    private var runningSource: String? = null // "path" for a VM run, "installed" for a launcher run
    private var widgetHost: GadgetWidgetHost? = null
    private var gadgetHost: GadgetHost? = null
    @Volatile private var runGeneration = 0
    private val logs = ArrayDeque<String>()
    private var lastExit: JSONObject? = null
    private val startRealtime = SystemClock.elapsedRealtime()

    val isRunning: Boolean get() = runtime?.isRunning == true
    val runningId: String? get() = running?.id

    // ---- The documented commands ----

    /**
     * Handles a `link.invoke` command. Returns the link.result payload to send (ok=true with
     * payload, or ok=false with error), or null when [command] is not an app command.
     */
    @Synchronized
    fun handle(command: String, params: JSONObject): JSONObject? {
        return try {
            when (command) {
                "app.run" -> runCommand(params)
                "app.stop" -> stopCommand()
                "app.install" -> installCommand(params)
                "app.list" -> listCommand()
                "app.remove" -> removeCommand(params)
                "app.status" -> statusCommand()
                "app.logs" -> logsCommand()
                "app.api" -> apiCommand(params)
                else -> null
            }
        } catch (failure: GadgetAppStore.StoreException) {
            error("storage_error", failure.message ?: "gadget app storage is unavailable")
        }
    }

    private fun ok(payload: JSONObject): JSONObject = JSONObject().put("ok", true).put("payload", payload)
    private fun error(code: String, message: String): JSONObject =
        JSONObject().put("ok", false).put("error", JSONObject().put("code", code).put("message", message))

    private fun runCommand(params: JSONObject): JSONObject {
        val path = params.optString("path", "")
        val id = params.optString("id", "")
        if (isRunning && !stopRunningAndWait(Gadget.STOP_REPLACED)) {
            return error("busy", "the previous app is still stopping")
        }
        val prepared = when {
            id.isNotBlank() -> {
                val app = store.load(id) ?: return error("not_installed", "no installed app with id \"$id\"; check app.list")
                app to "installed"
            }
            path.isNotBlank() -> return error("fetch_failed", "VM app paths must be fetched by the Muse command handler")
            else -> return error("missing_param", "give path or id")
        }
        val (app, source) = prepared
        val started = start(app, source)
        return started ?: error("busy", "another app is starting; try again")
    }

    private fun stopCommand(): JSONObject {
        val wasRunning = isRunning
        if (wasRunning && !stopRunningAndWait(Gadget.STOP_USER)) {
            return error("busy", "the app is still stopping")
        }
        return ok(JSONObject().put("stopped", wasRunning))
    }

    private fun installCommand(params: JSONObject): JSONObject {
        val path = params.optString("path", "")
        val id = params.optString("id", "")
        if (path.isBlank() && id.isBlank()) return error("missing_param", "path is required")
        val moduleName = path.ifBlank { "apps/$id.wasm" }
        val module = store.readFile(moduleName)
            ?: return error("fetch_failed", "no file \"$moduleName\" on this gadget; send it with files.put first")
        return installModule(module, params)
    }

    fun installModule(module: ByteArray, params: JSONObject): JSONObject {
        val overrides = JSONObject()
        for (key in listOf("id", "name", "icon", "color", "sha256")) params.optString(key).takeIf { it.isNotBlank() }?.let { overrides.put(key, it) }
        // The manifest comes from the module; the validator re-checks everything at run time too.
        val manifest = try {
            val raw = WasmEnvelope.manifest(module) ?: return error("refused", "no manifest: the gadget.manifest custom section is missing")
            GadgetValidator.parseManifest(raw) ?: return error("refused", "manifest is not valid JSON")
        } catch (_: Exception) {
            return error("invalid_app", "not a module this gadget can run")
        }
        when (val validated = GadgetValidator.validate(module, GadgetApi.V1_3, board, env = manifest)) {
            is GadgetValidator.Result.Error -> return error(validated.refusal.code, validated.refusal.detail)
            is GadgetValidator.Result.Ok -> Unit
        }
        return when (val result = store.install(
            module, manifest,
            id = overrides.optString("id").takeIf { it.isNotBlank() } ?: manifest.name,
            name = overrides.optString("name").takeIf { it.isNotBlank() } ?: manifest.name,
            icon = overrides.optString("icon").takeIf { it.isNotBlank() } ?: manifest.icon,
            color = overrides.optString("color").takeIf { it.isNotBlank() } ?: manifest.color,
            sha256 = overrides.optString("sha256").takeIf { it.isNotBlank() },
        )) {
            is GadgetAppStore.Result.Installed -> ok(JSONObject()
                .put("id", result.entry.id).put("name", result.entry.name)
                .put("icon", result.entry.icon).put("color", result.entry.color)
                .put("sha256", result.entry.sha256).put("bytes", result.entry.bytes)
                .put("changed", result.changed))
            is GadgetAppStore.Result.Error -> error(result.refusal.code, result.refusal.detail)
        }
    }

    /** Runs a module fetched from the VM without installing it. */
    fun runModule(module: ByteArray, fetchMs: Long = 0): JSONObject {
        val raw = try { WasmEnvelope.manifest(module) } catch (_: Exception) { null }
            ?: return error("refused", "no valid gadget.manifest section")
        val manifest = GadgetValidator.parseManifest(raw)
            ?: return error("refused", "manifest is not valid JSON")
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(module)
            .joinToString("") { "%02x".format(it) }
        val app = InstalledApp(
            id = manifest.name,
            name = manifest.name,
            title = manifest.title,
            icon = manifest.icon,
            color = manifest.color,
            sha256 = sha,
            bytes = module.size,
            module = module,
        )
        if (isRunning && !stopRunningAndWait(Gadget.STOP_REPLACED)) {
            return error("busy", "the previous app is still stopping")
        }
        val result = start(app, "path") ?: return error("busy", "another app is starting; try again")
        result.optJSONObject("payload")?.put("fetch_ms", fetchMs)
        return result
    }

    private fun listCommand(): JSONObject {
        val apps = JSONArray()
        for (entry in store.list()) apps.put(JSONObject()
            .put("id", entry.id).put("name", entry.name).put("sha256", entry.sha256)
            .put("bytes", entry.bytes).put("icon", entry.icon).put("color", entry.color))
        val runningId = runningId
        return ok(JSONObject()
            .put("apps", apps)
            .put("running", if (isRunning && runningId != null && runningSource == "installed") runningId else JSONObject.NULL)
            .put("kept_after_restart", true)
            .put("free_bytes", store.freeBytes()))
    }

    private fun removeCommand(params: JSONObject): JSONObject {
        val id = params.optString("id", "")
        if (id.isBlank()) return error("missing_param", "id is required")
        if (running?.id == id && !stopRunningAndWait(Gadget.STOP_USER)) {
            return error("busy", "the app is still stopping")
        }
        val removed = store.remove(id)
        return ok(JSONObject().put("removed", removed))
    }

    private fun statusCommand(): JSONObject {
        val out = JSONObject().put("state", if (isRunning) "running" else "idle")
        val runtimeNow = runtime
        val runningNow = running
        out.put("budget_kb", GadgetApi.V1_3.limits.budgetBytes / 1024)
        if (isRunning && runtimeNow != null && runningNow != null) {
            // RunInfo lives on the runtime thread; read through the service's snapshot instead.
            snapshot.let { info ->
                if (info != null) {
                    out.put("app", info.name)
                    if (runningSource == "installed") out.put("id", runningNow.id)
                    out.put("source", runningSource ?: "installed")
                    out.put("running_s", (SystemClock.elapsedRealtime() - info.startedAt) / 1000)
                    out.put("frames", info.frames)
                    out.put("events", info.events)
                    out.put("memory_kb", info.memoryKb)
                    out.put("peak_kb", maxOf(info.memoryKb, info.peakKb))
                }
            }
        }
        lastExit?.let { out.put("last_exit", it) }
        return ok(out)
    }

    @Volatile private var snapshot: Snapshot? = null

    data class Snapshot(
        val name: String,
        val startedAt: Long,
        val frames: Long,
        val events: Long,
        val memoryKb: Int,
        val peakKb: Int,
    )

    private fun logsCommand(): JSONObject {
        val lines = JSONArray()
        synchronized(logs) { for (line in logs) lines.put(line) }
        return ok(JSONObject().put("lines", lines))
    }

    private fun apiCommand(params: JSONObject): JSONObject {
        if (!params.has("part")) return error("missing_param", "part is required: start at 0")
        val part = params.optInt("part", -1)
        val api = GadgetApi.V1_3
        if (part < 0 || part >= api.apiParts) return error("missing_param", "part must be 0 to ${api.apiParts - 1}")
        return ok(JSONObject()
            .put("part", part)
            .put("parts", api.apiParts)
            .put("text", api.capabilitiesJson()))
    }

    // ---- Starting and stopping ----

    private fun start(app: InstalledApp, source: String): JSONObject? {
        val api = GadgetApi.V1_3
        val validated = GadgetValidator.validate(app.module, api, board)
        val manifest = when (validated) {
            is GadgetValidator.Result.Ok -> validated.manifest
            is GadgetValidator.Result.Error -> {
                recordExit(app.name, validated.refusal.code, validated.refusal.detail)
                return error(validated.refusal.code, validated.refusal.detail)
            }
        }
        val startedAt = SystemClock.elapsedRealtime()
        var startedPayload: JSONObject? = null
        val latch = Object()
        main.post {
            synchronized(latch) {
                try {
                    val budget = GadgetBudget(api.limits.budgetBytes)
                    val host = GadgetWidgetHost(context, board.width, board.height, board.round, 0, budget) { type, a, b ->
                        runtime?.postEvent(type, a, b)
                    }
                    widgetHost = host
                    val hostApi = GadgetHost(host, board, manifest, api, budget, services(app, manifest), { t, a, b -> runtime?.postEvent(t, a, b) },
                        { line -> log(app.name, line) }, { runtime?.stop(Gadget.STOP_EXIT) })
                    gadgetHost = hostApi
                    hostApi.setFrameRateCallback { main.post { scheduleFrameTicker() } }
                    hostApi.setWakeCallback { on -> main.post { listener.keepAwake(on) } }
                    hostApi.setBrightnessCallback { percent -> main.post { listener.brightness(percent) }; 0 }
                    val generation = ++runGeneration
                    val runtimeNew = GadgetRuntime(app, hostApi, runtimeListener(app.name, generation), api)
                    runtime = runtimeNew
                    running = app
                    runningSource = source
                    runtimeNew.start()
                    listener.showAppView(host.view, manifest.title.ifBlank { manifest.name })
                    startedPayload = JSONObject()
                        .put("app", manifest.name)
                        .put("id", if (source == "installed") app.id else JSONObject.NULL)
                        .put("bytes", app.bytes)
                        .put("load_ms", SystemClock.elapsedRealtime() - startedAt)
                        .put("memory_kb", snapshot?.memoryKb ?: (app.bytes / 1024))
                } catch (error: Exception) {
                    startedPayload = null
                    recordExit(manifest.name, "busy", error.message ?: "could not start")
                }
                synchronized(latch) { latch.notifyAll() }
            }
        }
        synchronized(latch) { latch.wait(5000) }
        return startedPayload?.let(::ok)
    }

    private fun services(app: InstalledApp, manifest: GadgetManifest) = object : GadgetHost.Services {
        override fun connected() = listenerLinkUp
        override fun fileRead(path: String, offset: Int, maxBytes: Int, opId: Int) {
            if (path.startsWith("/")) {
                val data = try {
                    store.readFile(path.removePrefix("/"))
                } catch (_: GadgetAppStore.StoreException) {
                    runtime?.completeOp(opId, Gadget.ERR_FAILED)
                    return
                }
                if (data == null) {
                    runtime?.completeOp(opId, Gadget.ERR_NOT_FOUND)
                } else {
                    val end = (offset.toLong() + maxBytes).coerceAtMost(data.size.toLong()).toInt()
                    val chunk = data.copyOfRange(offset.coerceAtMost(data.size), end)
                    runtime?.completeOp(opId, chunk.size, chunk)
                }
            } else {
                listener.requestFileRead(app.id, path, offset, maxBytes, opId)
            }
        }
        override fun stateSave(name: String, data: ByteArray, opId: Int) {
            // The gadget keeps a local copy too, so state survives offline; the VM write follows.
            val local = try {
                store.saveState(app.id, name, data)
            } catch (_: GadgetAppStore.StoreException) {
                runtime?.completeOp(opId, Gadget.ERR_FAILED)
                return
            }
            if (local) listener.requestStateSave(app.id, name, data, opId)
            else runtime?.completeOp(opId, Gadget.ERR_TOO_LARGE)
        }
        override fun stateLoad(name: String, maxBytes: Int, opId: Int) {
            listener.requestStateLoad(app.id, name, maxBytes, opId)
        }
        override fun chatSend(text: String, opId: Int) {
            listener.requestChatSend(app.id, text, opId)
        }
        override fun chatMessages(): List<GadgetHost.ChatMessage> = listener.chatMessages()
        override fun museMode(): Int = listener.museMode()
        override fun museCaption(): String = listener.museCaption()
    }

    @Volatile private var listenerLinkUp = true
    fun setLinkState(up: Boolean) {
        listenerLinkUp = up
        if (isRunning) main.post { runtime?.postEvent(Gadget.EV_CONNECTION, if (up) 1 else 0, 0) }
    }

    private fun runtimeListener(appName: String, generation: Int) = object : GadgetRuntime.Listener {
        override fun onStarted(info: GadgetRuntime.RunInfo) {
            if (generation != runGeneration) return
            publishSnapshot(info)
            main.post { if (generation == runGeneration) scheduleFrameTicker() }
        }

        override fun onStopped(reason: Int, exit: GadgetRuntime.RunInfo.Exit?) {
            recordExit(appName, exit?.reason ?: stopReasonName(reason), exit?.message)
            main.post {
                if (generation != runGeneration) return@post
                main.removeCallbacks(frameTicker)
                widgetHost = null
                gadgetHost = null
                runtime = null
                running = null
                runningSource = null
                listener.keepAwake(false)
                listener.brightness(-1)
                listener.onAppStopped(appName, reason, exit?.message)
            }
        }

        override fun onLog(line: String) {
            // logging already happened in the host callback
        }
    }

    private fun stopRunningAndWait(reason: Int): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return false
        val current = runtime ?: return true
        current.stop(reason)
        return current.awaitStopped(5_000)
    }

    private fun stopReasonName(reason: Int): String = when (reason) {
        Gadget.STOP_REPLACED -> "replaced"
        Gadget.STOP_CALL -> "call"
        Gadget.STOP_VIDEO -> "video"
        Gadget.STOP_EXIT -> "exit"
        Gadget.STOP_UPDATE -> "update"
        else -> "user"
    }

    private fun publishSnapshot(info: GadgetRuntime.RunInfo) {
        snapshot = Snapshot(info.name, info.startedAt, info.frames, info.events, info.memoryKb, info.peakKb)
        main.postDelayed(publishTick, 1000)
    }

    private val frameTicker = object : Runnable {
        override fun run() {
            val runtimeNow = runtime ?: return
            val frameRate = gadgetHost?.frameRate() ?: return
            if (!runtimeNow.isRunning || frameRate <= 0) return
            runtimeNow.onFrame()
            main.postDelayed(this, (1000L / frameRate).coerceAtLeast(1L))
        }
    }

    private fun scheduleFrameTicker() {
        main.removeCallbacks(frameTicker)
        val frameRate = gadgetHost?.frameRate() ?: return
        if (isRunning && frameRate > 0) main.post(frameTicker)
    }

    private val publishTick = object : Runnable {
        override fun run() {
            val runtimeNow = runtime ?: return
            if (!runtimeNow.isRunning) return
            snapshot?.let { current ->
                // The counters advance on the runtime thread; approximate through the service's view.
                snapshot = current.copy(
                    frames = current.frames, events = current.events,
                )
            }
            main.postDelayed(this, 1000)
        }
    }

    @Synchronized
    private fun stopInternal(reason: Int) {
        val runtimeNow = runtime ?: return
        runtimeNow.stop(reason)
    }

    /** Runs an installed app from the launcher. Returns the app.run-style payload, or null. */
    fun runInstalled(app: InstalledApp): JSONObject? = handle("app.run", JSONObject().put("id", app.id))

    fun stopFromUi(reason: Int) {
        stopInternal(reason)
    }

    fun stopFromUiAfterButton(button: Int, reason: Int) {
        runtime?.stopAfterEvent(reason, Gadget.EV_BUTTON, button, Gadget.BTN_LONG)
    }

    /** The app's widget host for touch/button delivery on the UI thread; null when none runs. */
    fun activeWidgetHost(): GadgetWidgetHost? = if (isRunning) widgetHost else null

    fun activeRuntime(): GadgetRuntime? = if (isRunning) runtime else null

    private fun recordExit(name: String, reason: String, message: String?) {
        // app.status is only reachable from Muse; keep the last exit visible in logcat too.
        android.util.Log.i("MuseR1", "app exit: " + name + " " + reason + (if (message == null) "" else ": " + message))
        lastExit = JSONObject()
            .put("app", name)
            .put("reason", reason)
            .put("message", message ?: JSONObject.NULL)
            .put("ago_s", 0)
    }

    @Synchronized
    private fun log(app: String, line: String) {
        val seconds = (SystemClock.elapsedRealtime() - startRealtime) / 1000
        synchronized(logs) {
            logs.addLast("%3d %s".format(seconds % 1000, line.take(GadgetApi.V1_3.limits.logLineBytes)))
            while (logs.size > 64) logs.removeFirst()
        }
        listener.onLog(line.take(200))
    }

    /** Announces link state to the app. */
    fun onLinkChanged(up: Boolean) = setLinkState(up)

    /** Announces screen on/off to the app. */
    fun onScreenChanged(on: Boolean) {
        if (isRunning) main.post {
            runtime?.postEvent(Gadget.EV_SCREEN, if (on) 1 else 0, 0)
            if (on) scheduleFrameTicker() else main.removeCallbacks(frameTicker)
        }
    }

    /** A pending VM operation finished. */
    fun completeOp(opId: Int, result: Int, bytes: ByteArray? = null) {
        runtime?.completeOp(opId, result, bytes)
    }

    /** Chat events from the connection. */
    fun onChatEvent(kind: Int, value: Int) {
        if (isRunning) main.post { runtime?.postEvent(Gadget.EV_CHAT, kind, value) }
    }

    /** Muse's mode changed. */
    fun onMuseMode(mode: Int) {
        if (isRunning) main.post { runtime?.postEvent(Gadget.EV_MUSE, mode, 0) }
    }

    /** A touch event for the running app's root (UI thread). */
    fun onTouch(event: android.view.MotionEvent): Boolean {
        val host = widgetHost ?: return false
        if (!isRunning) return false
        return host.onTouch(event)
    }

    fun onGesture(direction: Int) {
        val host = widgetHost ?: return
        if (!isRunning) return
        host.onGesture(direction)
    }

    fun onButton(button: Int, state: Int) {
        val host = widgetHost ?: return
        if (!isRunning) return
        host.onButton(button, state)
    }

    /** A physical gadget knob turn, in positive-clockwise steps. */
    fun onKnob(steps: Int) {
        if (isRunning) runtime?.postEvent(Gadget.EV_KNOB, steps, 0)
    }

    /** Frame tick while the screen is on; the host paces on_frame. */
    fun tick() {
        val runtimeNow = runtime ?: return
        if (!isRunning) return
        runtimeNow.onFrame()
    }
}
