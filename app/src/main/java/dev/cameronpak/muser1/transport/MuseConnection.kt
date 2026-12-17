/* Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under Apache-2.0. */
package dev.cameronpak.muser1.transport

import dev.cameronpak.muser1.DeviceCredentials
import dev.cameronpak.muser1.SpaceLookup
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

private const val GADGET_SERVICE = 6

internal fun uploadFrames(id: Long, path: String, body: RequestBody): List<ServiceFrame> {
    val sink = okio.Buffer()
    body.writeTo(sink)
    return listOf(
        ServiceFrame(id, ApplicationRequest("POST", path, listOf(Header("x-app-id", "hatch-web"),
            Header("content-type", body.contentType().toString())), byteArrayOf(), false)),
        ServiceFrame(id, BodyChunk(sink.readByteArray(), true))
    )
}

internal fun uploadBody(path: String, bytes: ByteArray): RequestBody =
    MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("path", path)
        .addFormDataPart("overwrite", "true")
        .addFormDataPart("file", path.substringAfterLast('/'),
            bytes.toRequestBody("application/octet-stream".toMediaType()))
        .build()

/** Logcat on the device. Silent in JVM unit tests, which have no android.util.Log. */
private fun note(message: String) { runCatching { android.util.Log.i("MuseR1", message) } }

/** The app.* and files.* commands this gadget implements. */
private fun appCommandSpecs(): JSONObject {
    fun spec(description: String, required: JSONObject = JSONObject(), optional: JSONObject = JSONObject(), timeout: Long = 30000): JSONObject =
        JSONObject().put("description", description).put("required", required).put("optional", optional).put("timeout_ms", timeout)
    return JSONObject()
        .put("app.run", spec("Run an installed gadget app by id or a module from workspace/gadgets/apps by path.",
            optional = JSONObject().put("id", JSONObject().put("type", "string").put("description", "An installed app's id, as app.list reports."))
                .put("path", JSONObject().put("type", "string").put("description", "A VM app folder or .wasm file under workspace/gadgets/apps.")),
            timeout = 60000))
        .put("app.stop", spec("Stop the running gadget app and bring the face back.", timeout = 15000))
        .put("app.install", spec("Install a gadget app from a VM app folder/file or a gadget-local file previously sent with files.put.",
            required = JSONObject().put("path", JSONObject().put("type", "string").put("description", "A VM app folder/file or a gadget-local file, e.g. apps/hello.wasm.")),
            optional = JSONObject().put("id", JSONObject().put("type", "string")).put("name", JSONObject().put("type", "string"))
                .put("icon", JSONObject().put("type", "string")).put("color", JSONObject().put("type", "string"))
                .put("sha256", JSONObject().put("type", "string")),
            timeout = 60000))
        .put("app.list", spec("List the gadget apps installed on this device, which one runs, and the room left.", timeout = 15000))
        .put("app.remove", spec("Remove an installed gadget app from this device and its launcher.",
            required = JSONObject().put("id", JSONObject().put("type", "string").put("description", "The app's id, as app.list reports.")), timeout = 15000))
        .put("app.status", spec("What runs now: the app, how long, frames and events, and the last exit reason.", timeout = 15000))
        .put("app.logs", spec("The running or last app's log lines, oldest first.", timeout = 15000))
        .put("app.api", spec("The supported machine-readable API 1.3 descriptor; this build currently serves one part.",
            required = JSONObject().put("part", JSONObject().put("type", "integer").put("description", "Use 0.")), timeout = 15000))
        .put("files.put", spec("Copy a file from this VM onto the device, for apps to read. Send the app's compiled module here, then install it with app.install.",
            required = JSONObject().put("path", JSONObject().put("type", "string").put("description", "The file's path on this VM.")),
            optional = JSONObject().put("name", JSONObject().put("type", "string").put("description", "Its device-side name; defaults to the source basename."))
                .put("sha256", JSONObject().put("type", "string").put("description", "Expected SHA-256; checked before accepting.")),
            timeout = 120000))
        .put("files.list", spec("List the files this device holds for apps, with the room left.", timeout = 15000))
        .put("files.remove", spec("Remove one file this device holds for apps.",
            required = JSONObject().put("name", JSONObject().put("type", "string")), timeout = 15000))
}

class MuseConnection(
    private var credentials: DeviceCredentials,
    private val sdkToken: String?,
    private val onCredentialsUpdated: (DeviceCredentials) -> Unit,
    private val onStatus: (String) -> Unit,
    private val onReply: (messageId: String, text: String, done: Boolean) -> Unit,
    private val onUserTranscript: (String) -> Unit = {},
    private val onDiagnostic: (String) -> Unit = {},
    private val refreshDeviceId: String,
    private val onOutside: (id: String, text: String, parent: String, messageSeq: Long) -> Unit = { _, _, _, _ -> },
    private val onOutsideCandidate: (id: String, text: String, candidate: OutsideRouting.Candidate) -> Unit = { _, _, _ -> },
    private val onUserMessage: (id: String, seq: Long) -> Unit = { _, _ -> },
    private val onUserMessageClassified: (id: String, seq: Long, own: Boolean) -> Unit = { _, _, _ -> },
    private val onOptions: (messageId: String, widgetId: String, labels: List<String>) -> Unit = { _, _, _ -> },
    private val onActivity: (String) -> Unit = {},
    private val onImages: (id: String, paths: List<String>) -> Unit = { _, _ -> },
    private val onShowImage: (requestId: String, path: String, durationMs: Long) -> Unit = { _, _, _ -> },
    private val onExtra: (kind: String, data: JSONObject) -> Unit = { _, _ -> },
    private val onClock: (requestId: String, command: String, params: JSONObject) -> Unit = { _, _, _ -> },
    private val onCommand: (requestId: String, command: String, params: JSONObject) -> Unit = onClock,
    private val onCallUser: (id: String, text: String) -> Unit = { _, _ -> },
    private val onCall: () -> Boolean = { false },
    /** Non-null: this session runs through the owner's phone over Bluetooth instead of this r1's own network. */
    private val tunnel: ((ByteArray) -> Boolean)? = null,
    /** The largest message the phone takes through the tunnel. */
    private val tunnelMax: () -> Int = { 0 },
    private val onOwnTurnAcked: (String) -> Unit = {},
) {
    val viaTunnel get() = tunnel != null
    // Over the tunnel the control stream is the Muse daemon's, as for the SDK's Bluetooth gadgets.
    private val controlPath get() = if (tunnel != null) "/link-control" else "/api/gadget/control"
    private val controlService get() = if (tunnel != null) 0 else GADGET_SERVICE
    /** One message from Muse through the tunnel. */
    fun tunnelMessage(message: ByteArray) {
        try { synchronized(lock) { if (!closed) handle(WireCodec.decodeResponseEnvelope(message)) } }
        catch (error: Exception) { onDiagnostic("decode_failure_" + error.javaClass.simpleName); fail() }
    }
    /** The phone closed the tunnel, or went away. */
    fun tunnelLost() { if (!closed) { onDiagnostic("tunnel_lost"); fail() } }
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS).build()
    @Volatile var authenticationRejected = false
        private set
    /** The state the account reports for the Muse machine, such as SUSPENDED. */
    @Volatile var vmState = ""

    // Registers as a gadget the way Meta's own clients do (muse-gadget-sdk: protocols/DEVICE.md,
    // linux/src/musegadget/link_client.py). One long-lived POST /api/gadget/control stream
    // carries length-prefixed JSON in both directions.
    @Volatile var registered = false
        private set
    private var controlId = 0L
    private var registerId = ""
    private val controlBuffer = ByteArrayOutputStream()
    private var keepAlive: java.util.Timer? = null

    private fun controlMessage(json: JSONObject?): ByteArray {
        val data = json?.toString()?.toByteArray(Charsets.UTF_8) ?: byteArrayOf()
        return java.nio.ByteBuffer.allocate(4 + data.size).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(data.size).put(data).array()
    }
    private fun sendControl(json: JSONObject?) {
        if (controlId == 0L || closed) return
        sendFrame(ServiceFrame(controlId, BodyChunk(controlMessage(json), false)), controlService)
    }
    /** Send an empty keep-alive on the control stream; false when it is not open. */
    fun keepAliveNow(): Boolean = try { synchronized(lock) { if (controlId == 0L || closed) false else { sendControl(null); true } } } catch (_: Exception) { false }
    private fun openControl() {
        controlId = ids.getAndIncrement()
        registerId = java.util.UUID.randomUUID().toString()
        controlBuffer.reset()
        sendFrame(ServiceFrame(controlId, ApplicationRequest("POST", controlPath, emptyList(), byteArrayOf(), false)), controlService)
        val guideSpec = JSONObject().put("description",
            "Read this Rabbit r1's controls, limits, and Space authoring guidance. " +
                "Use the Space guidance when the current build request came from this Rabbit r1 " +
                "or the owner explicitly asks for a Space for the Rabbit r1.")
            .put("required", JSONObject()).put("optional", JSONObject())
        val params = JSONObject().put("node_id", refreshDeviceId).put("display_name", "Rabbit r1")
            .put("platform", "android").put("version", dev.cameronpak.muser1.BuildConfig.VERSION_NAME)
            .put("device_family", "gadget").put("model_id", "rabbit-r1")
            .put("metadata", JSONObject().put("model_name", "Rabbit r1"))
            .put("is_wakeup_supported", false)
            .put("commands_v2", JSONObject().put("device.guide", guideSpec).put("display.show_image", JSONObject()
                .put("description", "Show a picture on this device's screen (480 by 640 pixels, portrait) for a while. Use it when the owner asks to see something on the Rabbit, or when a picture says it better than words. Takes the path of a JPEG or PNG on this VM, ideally under 300 KB; the device reads the file over its own connection and replies once it is on screen.")
                .put("required", JSONObject().put("path", JSONObject().put("type", "string").put("description", "Path of the image file on this VM, relative, e.g. workspace/picture.jpg.")))
                .put("optional", JSONObject().put("duration_ms", JSONObject().put("type", "integer").put("description", "How long to show it, 1000 to 60000. Default 8000.")))
                .put("timeout_ms", 60000))
                .put("clock.set_timer", JSONObject()
                    .put("description", "Start a countdown timer on this device. It rings on the device with a card, sound, Stop and Snooze. Use it whenever the owner asks for a timer.")
                    .put("required", JSONObject().put("seconds", JSONObject().put("type", "integer").put("description", "Length in seconds, 1 to 86400.")))
                    .put("optional", JSONObject().put("label", JSONObject().put("type", "string").put("description", "A short name shown on the card, e.g. Pasta.")))
                    .put("timeout_ms", 15000))
                .put("clock.set_alarm", JSONObject()
                    .put("description", "Set an alarm on this device for the next time the clock shows the given hour and minute, in the device's local time. It rings on the device with a card, sound, Stop and Snooze. Use it whenever the owner asks for an alarm.")
                    .put("required", JSONObject().put("hour", JSONObject().put("type", "integer").put("description", "0 to 23, local time."))
                        .put("minute", JSONObject().put("type", "integer").put("description", "0 to 59.")))
                    .put("optional", JSONObject().put("label", JSONObject().put("type", "string").put("description", "A short name shown on the card.")))
                    .put("timeout_ms", 15000))
                .put("display.show_weather", JSONObject()
                    .put("description", "Show a full-screen weather card on this device: a drawn sky for the conditions, the temperature in large figures, chance of rain and wind. Call it whenever the owner asks about the weather, alongside your spoken answer.")
                    .put("required", JSONObject().put("condition", JSONObject().put("type", "string").put("description", "Two words at most, e.g. Cloudy, Light rain, Clear, Snow."))
                        .put("temperature", JSONObject().put("type", "integer").put("description", "Current temperature as a whole number in the owner's usual unit.")))
                    .put("optional", JSONObject().put("location", JSONObject().put("type", "string").put("description", "Place name."))
                        .put("rain_percent", JSONObject().put("type", "integer").put("description", "Chance of rain, 0 to 100."))
                        .put("wind", JSONObject().put("type", "string").put("description", "Short, e.g. NW 4 mph."))
                        .put("night", JSONObject().put("type", "boolean").put("description", "True after dark there.")))
                    .put("timeout_ms", 15000))
                .put("display.show_score", JSONObject()
                    .put("description", "Show a full-screen score card on this device for one game: league, status, and each team with its score. Call it whenever the owner asks for a score or result, alongside your spoken answer.")
                    .put("required", JSONObject().put("away_team", JSONObject().put("type", "string").put("description", "Short name or abbreviation, e.g. BOS."))
                        .put("home_team", JSONObject().put("type", "string").put("description", "Short name or abbreviation, e.g. CHA."))
                        .put("away_score", JSONObject().put("type", "integer")).put("home_score", JSONObject().put("type", "integer")))
                    .put("optional", JSONObject().put("league", JSONObject().put("type", "string").put("description", "e.g. NBA, NFL, Premier League."))
                        .put("status", JSONObject().put("type", "string").put("description", "e.g. Final, Q3 4:12, Halftime."))
                        .put("detail", JSONObject().put("type", "string").put("description", "One short line, e.g. the venue or date.")))
                    .put("timeout_ms", 15000))
                .put("display.show_card", JSONObject()
                    .put("description", "Show a short full-screen briefing card on this device: a small label, a title and up to six lines of text. Use it for a heads-up worth a glance, such as tonight's plan.")
                    .put("required", JSONObject().put("title", JSONObject().put("type", "string").put("description", "Up to 30 characters."))
                        .put("body", JSONObject().put("type", "string").put("description", "Up to 160 characters.")))
                    .put("optional", JSONObject().put("label", JSONObject().put("type", "string").put("description", "One word in capitals, e.g. TONIGHT.")))
                    .put("timeout_ms", 15000))
                .put("display.show_briefing", JSONObject()
                    .put("description", "Populate the Today's Briefing summary page on this device with a short headline and 3 to 5 glanceable items. The device's local date and time is " + java.time.ZonedDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy, HH:mm", java.util.Locale.US)) + ". The page shows its own date above your items, so do not name a weekday in the headline and never state a different day. Each item has a short uppercase tag (e.g. SCHEDULE, WEATHER, REMINDER, NEWS), a concise title, 1-2 lines of detail, and an optional follow_up question the owner can tap to ask you for more info.")
                    .put("required", JSONObject()
                        .put("headline", JSONObject().put("type", "string").put("description", "One short overview line for today, up to 80 characters."))
                        .put("items", JSONObject().put("type", "array").put("description", "3 to 5 briefing items, each an object with tag, title, detail, and optional follow_up.")))
                    .put("optional", JSONObject())
                    .put("timeout_ms", 15000))
                .put(SpaceLookup.COMMAND, JSONObject()
                    .put("description", "Show published Muse Spaces in the current lookup on this Rabbit r1. " +
                        "Call only in response to this device's lookup request and use its lookup ID.")
                    .put("required", JSONObject()
                        .put("lookup_id", JSONObject().put("type", "string").put("description", "The lookup ID from the request."))
                        .put("spaces", JSONObject().put("type", "array")
                            .put("description", "Up to ${SpaceLookup.MAX_RESULTS} objects with string fields slug and name, one per published Space. " +
                                "Use an empty array when there are no results.")))
                    .put("optional", JSONObject())
                    .put("timeout_ms", 10000))
                .put("display.draw_url", JSONObject()
                    .put("description", "Show a picture from the web on this device's screen (480 by 640 pixels, portrait). It stays for two minutes, or until a tap or display.show_animation. The device downloads it over its own connection.")
                    .put("required", JSONObject().put("url", JSONObject().put("type", "string").put("description", "https:// URL of a JPEG, PNG or WebP image on the public internet.")))
                    .put("timeout_ms", 60000))
                .put("display.show_animation", JSONObject()
                    .put("description", "Clear the picture and bring back the avatar.")
                    .put("timeout_ms", 15000))
                .put("device.health", JSONObject()
                    .put("description", "Report device health: battery level (percent), voltage, and whether it is charging or on USB power (each null if not measurable).")
                    .put("timeout_ms", 15000))
                .put("camera.capture", JSONObject()
                    .put("description", "Capture one still JPEG frame from the device camera. The camera opens on the device's screen while it does, and it fails while the device is locked. The frame is returned as base64 only when this command is explicitly invoked.")
                    .put("timeout_ms", 30000))
                .put("clock.cancel_all", JSONObject()
                    .put("description", "Stop and remove every alarm and timer on this device.")
                    .put("timeout_ms", 15000))
                .put("device.status", JSONObject()
                    .put("description", "Read this device's battery percentage, charging state, quiet mode, queued voice notes, and active timers or alarms.")
                    .put("required", JSONObject())
                    .put("optional", JSONObject())
                    .put("timeout_ms", 10000)))
        // Muse's WebAssembly apps run here. Register only the commands this build implements.
        val appSpecs = appCommandSpecs()
        for (name in listOf("app.run", "app.stop", "app.install", "app.list", "app.remove", "app.status", "app.logs", "app.api", "files.put", "files.list", "files.remove")) {
            params.getJSONObject("commands_v2").put(name, appSpecs.getJSONObject(name))
        }
        sendControl(JSONObject().put("type", "req").put("id", registerId).put("method", "link.register").put("params", params))
        onDiagnostic("gadget_register_sent")
        // The SDK asks for an empty frame at least every 20 s while the session should stay open.
        keepAlive = java.util.Timer("muse-control-keepalive", true).apply {
            schedule(object : java.util.TimerTask() {
                override fun run() { try { synchronized(lock) { sendControl(null) } } catch (_: Exception) {} }
            }, 15_000, 15_000)
        }
    }
    private fun closeControl(reason: String) {
        if (controlId == 0L) return
        controlId = 0L; registered = false
        keepAlive?.cancel(); keepAlive = null
        onDiagnostic(reason)
        // Registration rides on this stream. Go through the normal connection-loss path so the
        // activity's backoff reconnects and registers a new control stream.
        fail()
    }
    private fun handleControl(value: ServiceValue) {
        val data = when (value) {
            is ApplicationResponse -> {
                if (value.status !in 200..299) { closeControl("gadget_control_http_${value.status}"); return }
                value.body
            }
            is BodyChunk -> value.data
            is Reset -> { closeControl("gadget_control_reset"); return }
            else -> return
        }
        if (controlBuffer.size() + data.size > 4 * 1024 * 1024) { closeControl("gadget_control_overflow"); return }
        controlBuffer.write(data)
        var all = controlBuffer.toByteArray()
        var at = 0
        while (all.size - at >= 4) {
            val length = java.nio.ByteBuffer.wrap(all, at, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).int
            if (length < 0 || length > 4 * 1024 * 1024) { closeControl("gadget_control_bad_length"); return }
            if (all.size - at < 4 + length) break
            val raw = all.copyOfRange(at + 4, at + 4 + length); at += 4 + length
            if (raw.isEmpty()) continue // keepalive
            val message = try { JSONObject(raw.toString(Charsets.UTF_8)) } catch (_: Exception) { continue }
            handleControlMessage(message)
            if (closed) return
        }
        controlBuffer.reset(); controlBuffer.write(all, at, all.size - at)
        val ended = (value is ApplicationResponse && value.end) || (value is BodyChunk && value.end)
        if (ended) closeControl("gadget_control_ended")
    }
    private fun handleControlMessage(message: JSONObject) {
        if (message.optString("id") == registerId && !message.has("method")) {
            if (message.has("error") && !message.isNull("error") || (message.has("ok") && !message.optBoolean("ok"))) {
                closeControl("gadget_register_rejected")
            } else { registered = true; onDiagnostic("gadget_registered") }
            return
        }
        val event = message.optString("event")
        if (event == "link.unpaired" || event == "node.unpaired") { onDiagnostic("gadget_unpaired"); return }
        if (message.optString("method") == "link.invoke") {
            val id = message.optString("id"); if (id.isBlank()) return
            val command = message.optString("command")
            note("gadget invoke: " + command.filter { it.isLetterOrDigit() || it in "._-" }.take(60))
            val result = JSONObject().put("method", "link.result").put("id", id)
            if (command == "display.show_image") {
                val params = message.optJSONObject("params")
                val path = params?.optString("path").orEmpty()
                if (path.isBlank()) sendControl(result.put("ok", false).put("error", "invalid_params: path is required: the image's path on this VM, e.g. workspace/picture.jpg"))
                else onShowImage(id, path, (params?.optLong("duration_ms", 8000) ?: 8000).coerceIn(1000, 60000))
                return
            }
            if (command == "app.api" || command == "device.guide" || command == SpaceLookup.COMMAND ||
                command.startsWith("app.") || command.startsWith("files.") ||
                command == "device.status" || command == "device.health" || command == "camera.capture" ||
                command == "display.draw_url" || command == "display.show_animation" ||
                command.startsWith("clock.") || command in setOf("display.show_weather", "display.show_score", "display.show_card", "display.show_briefing")) {
                onCommand(id, command, message.optJSONObject("params") ?: JSONObject()); return
            }
            Unhandled.command(command)
            result.put("ok", false).put("error", "unknown command")
            sendControl(result)
        } else if (event.isNotBlank()) { Unhandled.event(event); note("gadget event: " + event.filter { it.isLetterOrDigit() || it in "._-" }.take(60)) }
    }
    @Volatile var pairingRejected = false
        private set
    /** The owner's phone swapped the token pair over the phone link. Use the new pair from here on. */
    fun adopt(access: String, refresh: String) { synchronized(lock) {
        credentials = DeviceCredentials(credentials.deviceId, access, refresh, credentials.apiUrlV2, credentials.noiseHost) } }
    private val ids = AtomicLong(1)
    private val lock = Any()
    private val streams = mutableMapOf<Long, Stream>()
    private val ready = CompletableDeferred<Unit>()
    private var ws: WebSocket? = null
    private var handshake: NoiseHandshake? = null
    private var noise: NoiseCipherPair? = null
    private var subscription = 0L
    private var closed = false
    private val replies = ReplyTracker(onUserTranscript, onReply).also {
        it.ourDeviceId = refreshDeviceId
        it.onCallUser = onCallUser
        it.onCall = onCall
        it.onOutside = onOutside
        it.onOutsideCandidate = onOutsideCandidate
        it.onUserMessage = onUserMessage
        it.onUserMessageClassified = onUserMessageClassified
        it.onOptions = onOptions
        it.onActivity = onActivity
        it.onImages = onImages
        it.onExtra = onExtra
        it.onOwnTurnAcked = onOwnTurnAcked
        it.log = { line -> note(line) }
    }
    /** True when the id belongs to a message this gadget sent or a reply within its own turns. */
    fun isOwnTurnMessage(id: String): Boolean = replies.isOwn(id)
    /** Closes the turn window when the reply finishes, so later foreign messages go to outside(). */
    fun finishTurn() { synchronized(lock) { replies.finishTurn() } }
    /** True when an id refers to a turn before the one now being sent. */
    fun isFromPreviousTurn(id: String): Boolean = synchronized(lock) { replies.isFromPreviousTurn(id) }
    /** Seeds acknowledged R1 user message IDs across reconnects, so follow-ups keep their owner. */
    fun seedOwnUserIds(ids: Collection<String>) { synchronized(lock) { replies.seedOwnUserIds(ids) } }
    private var transcriptAfterSeq = 0L

    private class Vm(val token: String, val id: String)
    internal class GadgetResponse(val status: Int, val headers: List<Header>, val body: ByteArray) {
        fun header(name: String) = headers.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }
    private class Stream(val path: String, val complete: CompletableDeferred<Unit>?, val limit: Int,
                         val result: CompletableDeferred<GadgetResponse>? = null) {
        var headers: List<Header> = emptyList()
        var status = 0
        val body = ByteArrayOutputStream()
        var total = 0
    }

    suspend fun connect() {
        if (tunnel != null) {
            onStatus("Connecting"); onDiagnostic("tunnel_start")
            try {
                synchronized(lock) {
                    check(!closed)
                    subscription = start("POST", "/chat/subscribe", listOf(Header("content-type", "application/json"),
                        Header("accept", "application/x-ndjson")), ready, "{}".toByteArray())
                    try { openControl() } catch (_: Exception) { closeControl("gadget_register_failed") }
                }
                withTimeout(30_000) { ready.await() }
                onDiagnostic("ready"); onStatus("Connected")
            } catch (error: Exception) { onDiagnostic("connect_failure_" + error.javaClass.simpleName); close(); throw IllegalStateException("Muse connection failed", error) }
            return
        }
        onStatus("Connecting");onDiagnostic("account_start")
        try {
            // The saved access token is tried first. Restarting the app or opening the UI does
            // not rotate a working pairing only to report the SDK token.
            var vm = fetchVm(credentials.accessToken)
            if (vm == null) { onDiagnostic("refresh_start");refresh();onDiagnostic("account_retry");vm = fetchVm(credentials.accessToken) }
            if(vm==null)onDiagnostic("vm_unavailable")
            checkNotNull(vm) { "Muse is unavailable" }
            synchronized(lock) { check(!closed && ws == null); open(vm) }
            withTimeout(20_000) { ready.await() }
            authenticationRejected=false;pairingRejected=false
            onDiagnostic("ready");onStatus("Connected")
        } catch (error: Exception) { onDiagnostic("connect_failure_"+error.javaClass.simpleName);close();throw IllegalStateException("Muse connection failed", error) }
    }

    /** Set for an answer picked from Muse's choices; value of the SDK's `metadata.message_origin`. */
    suspend fun sendText(text: String, origin: JSONObject? = null) {
        require(text.isNotBlank())
        val body = JSONObject().put("message", text).put("output_modality", "text")
        if (origin != null) body.put("metadata", JSONObject().put("message_origin", origin))
        sendChat(body.toString().toByteArray())
    }

    suspend fun sendPhoto(jpeg: ByteArray, question: String) {
        sendChat(PhotoPayload.encode(jpeg, question))
    }

    suspend fun sendVoice(wav: ByteArray, context: String = ""): String? {
        require(wav.size in 45..2 * 1024 * 1024) // up to a minute, the SDK's own limit
        val item = JSONObject().put("type", "file").put("mime_type", "audio/wav")
            .put("filename", "voice_note.wav").put("data_base64", Base64.getEncoder().encodeToString(wav))
        // Mark the current end of history before upload, as the ESP32 client does.
        // If history is unavailable, still send the voice note and receive/speak the answer.
        val before = try {
            val history = readHistory(null)
            check(history.optBoolean("ok"))
            val rows = history.getJSONObject("result").getJSONArray("chat_events")
            if (rows.length() == 0) 0L else rows.getJSONObject(0).getLong("seq")
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive() // Preserve cancellation, but not a local history timeout.
            null
        }
        // Our voice-mode tests returned server errors; Android speaks the working text-mode reply.
        val messageId = sendChat(JSONObject().put("message", context).put("output_modality", "text")
            .put("items", JSONArray().put(item)).toString().toByteArray(), before)
        return messageId.takeIf { before != null }
    }

    suspend fun userTranscript(messageId: String): String? {
        val after = synchronized(lock) {
            check(!closed && messageId == replies.userMessageId)
            transcriptAfterSeq
        }
        val history = readHistory(after)
        synchronized(lock) {
            if (messageId != replies.userMessageId) return null
            val rows = history.optJSONObject("result")?.optJSONArray("chat_events")
            for (index in 0 until (rows?.length() ?: 0)) {
                val row = rows!!.optJSONObject(index) ?: continue
                transcriptAfterSeq = maxOf(transcriptAfterSeq, row.optLong("seq"))
            }
            return dev.cameronpak.muser1.transport.userTranscript(history, messageId)
        }
    }

    /** Debug aid: the shape of recent chat events (keys, types, short strings), to find where media lives. */
    suspend fun debugShape(limit: Int) {
        fun shape(v: Any?, depth: Int): String = when (v) {
            is JSONObject -> if (depth > 6) "{â€¦}" else "{" + v.keys().asSequence().joinToString(",") { k -> "$k:" + shape(v.opt(k), depth + 1) } + "}"
            is org.json.JSONArray -> "[" + v.length() + (if (v.length() > 0) " " + shape(v.opt(0), depth + 1) else "") + "]"
            is String -> if (v.startsWith("{") || v.startsWith("[")) "J" + (runCatching { shape(JSONObject(v), depth + 1) }.getOrNull() ?: runCatching { shape(org.json.JSONArray(v), depth + 1) }.getOrDefault("?")) else "'" + v.take(if (v.startsWith("http") || v.startsWith("/")) 150 else 28).replace("\n", " ") + "'" + (if (v.length > 28) "(${v.length})" else "")
            else -> v.toString()
        }
        val rows = readHistory(null, limit).optJSONObject("result")?.optJSONArray("chat_events") ?: return
        for (i in 0 until rows.length()) { val row = rows.optJSONObject(i) ?: continue
            if (row.optString("event_name") == "message.assistant") {
                val p = row.optJSONObject("payload")
                val extras = listOf("widgets", "presentations", "resources", "actions", "companion_event").joinToString(" ") { k -> "$k=" + shape(p?.opt(k), 0) }
                ("message.assistant keys=" + (p?.keys()?.asSequence()?.toList() ?: "") + " " + extras).chunked(3500).forEach { note("shape $i: $it") }
                continue
            }
            shape(row, 0).chunked(3500).forEach { note("shape $i: $it") } }
    }

    /** The Spaces built in recent account history, newest first, as slug to name. */
    suspend fun spaces(limit: Int): List<Pair<String, String>> {
        val rows = readHistory(null, limit).optJSONObject("result")?.optJSONArray("chat_events") ?: return emptyList()
        val found = LinkedHashMap<String, String>()
        for (i in 0 until rows.length()) { val row = rows.optJSONObject(i) ?: continue
            if (row.optString("event_name") != "message.assistant") continue
            val widgets = row.optJSONObject("payload")?.optJSONArray("widgets") ?: continue
            for (j in 0 until widgets.length()) { val widget = widgets.optJSONObject(j) ?: continue
                if (widget.optString("kind") != "space_build_completed") continue
                val data = widget.optJSONObject("data") ?: runCatching { JSONObject(widget.optString("data")) }.getOrNull() ?: continue
                if (data.optString("construction_status") == "failed") continue
                val slug = data.optString("space_slug").ifBlank { data.optString("slug") }
                if (!Regex("[a-z0-9][a-z0-9-]{0,63}").matches(slug)) continue
                found.putIfAbsent(slug, data.optString("display_name").ifBlank { data.optString("name") }.ifBlank { slug })
            } }
        return found.toList()
    }

    /** Test aid: replay the cards of recent stored messages. */
    suspend fun replayCards(limit: Int) {
        val rows = readHistory(null, limit).optJSONObject("result")?.optJSONArray("chat_events") ?: return
        val suffix = "-t" + System.currentTimeMillis() % 100000
        for (i in 0 until rows.length()) { val row = rows.optJSONObject(i) ?: continue
            if (row.optString("event_name") == "message.assistant") row.optJSONObject("payload")?.let { replies.replayCards(it, suffix) } }
    }

    /** Test aid: picture paths from the latest image set in the recent chat. */
    suspend fun recentImagePaths(): List<String> {
        val rows = readHistory(null, 10).optJSONObject("result")?.optJSONArray("chat_events") ?: return emptyList()
        var found = emptyList<String>()
        for (i in 0 until rows.length()) { val list = rows.optJSONObject(i)?.optJSONObject("payload")?.optJSONObject("data")?.optJSONArray("images") ?: continue
            found = (0 until list.length()).mapNotNull { list.optJSONObject(it)?.optString("path")?.takeIf { p -> p.isNotBlank() } } }
        return found
    }

    private suspend fun readHistory(after: Long?, limit: Int = 1): JSONObject {
        val completed = CompletableDeferred<Unit>()
        val id: Long
        val stream: Stream
        synchronized(lock) {
            // Follow the SDK's history cursor. Do not pull in unrelated conversation history.
            val path = "/chat/history?limit=$limit" + (after?.let { "&after_seq=$it" } ?: "")
            id = start("GET", path, emptyList(), completed)
            stream = streams.getValue(id)
        }
        try {
            withTimeout(if (limit > 1) 15_000 else 3_000) { completed.await() }
            return JSONObject(stream.body.toString(Charsets.UTF_8.name()))
        } finally {
            synchronized(lock) {
                if (streams.remove(id) != null && !closed) sendFrame(ServiceFrame(id, Reset(1, "cancelled")))
            }
        }
    }

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            keepAlive?.cancel(); keepAlive = null; controlId = 0L; registered = false
            ready.cancel()
            streams.values.forEach { it.complete?.cancel() }; streams.clear()
            ws?.cancel(); ws = null
            noise?.destroy(); noise = null
            handshake?.destroy(); handshake = null
        }
        client.dispatcher.cancelAll()
        onStatus("Disconnected")
    }

    private suspend fun sendChat(body: ByteArray, afterSeq: Long? = null): String? {
        // Attribute every turn to this gadget's node_id when it is known, including the short
        // window before link.register is acknowledged.
        @Suppress("NAME_SHADOWING") val body = if (refreshDeviceId.isBlank() && !registered && !voiceReplies) body else
            try {
                val json = JSONObject(body.toString(Charsets.UTF_8))
                if (refreshDeviceId.isNotBlank()) json.put("device_id", refreshDeviceId)
                if (voiceReplies) json.put("output_modality", "voice")
                json.toString().toByteArray(Charsets.UTF_8)
            } catch (_: Exception) { body }
        val completed = CompletableDeferred<Unit>()
        val id: Long
        synchronized(lock) {
            check(!closed && (noise != null || tunnel != null) && subscription != 0L && ready.isCompleted && !ready.isCancelled)
            transcriptAfterSeq = afterSeq ?: replies.lastSeq
            replies.begin()
            id = start("POST", "/chat/stream", listOf(Header("content-type", "application/json")), completed, end = false)
            var offset = 0
            while (offset < body.size) {
                val end = minOf(body.size, offset + 48 * 1024)
                sendFrame(ServiceFrame(id, BodyChunk(body.copyOfRange(offset, end), end == body.size)))
                offset = end
            }
        }
        try { withTimeout(30_000) { completed.await() } }
        catch (error: Exception) {
            synchronized(lock) {
                streams.remove(id)
                if (!closed) sendFrame(ServiceFrame(id, Reset(1, "cancelled")))
                replies.cancel()
            }
            throw error
        }
        return synchronized(lock) { replies.userMessageId }
    }

    private fun fetchVm(token: String): Vm? {
        val request = Request.Builder().url("${apiRoot()}/fetch_vms")
            .header("Authorization", "Bearer $token").header("X-API-Version", "1.0.0").build()
        client.newCall(request).execute().use { response ->
            onDiagnostic("account_http_${response.code}")
            if(response.code==401 || response.code==403)authenticationRejected=true
            if (response.code == 401) return null
            check(response.isSuccessful) { "Muse account request failed" }
            val list = checkNotNull(JSONObject(response.body?.string().orEmpty()).optJSONArray("vm_list")) { "Muse instance list missing" }
            var first: Vm? = null
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                // Debug output: field names and state-like values only, never tokens or addresses.
                note("vm[$i/${list.length()}] keys=" + item.keys().asSequence().toList() + " " +
                    item.keys().asSequence().filter { k -> listOf("status", "state", "default", "health", "ready", "sleep", "phase", "kind", "type", "expiration").any { it in k.lowercase() } }
                        .joinToString { "$it=${item.opt(it)}" })
                if (item.optBoolean("default") || list.length() == 1) vmState = item.optString("vm_state")
                val tokenValue = item.optString("vm_auth_token")
                val id = item.optString("vm_id")
                if (tokenValue.isBlank() || id.isBlank() || item.optString("vm_ws_url", item.optString("vm_url")).isBlank()) continue
                val vm = Vm(tokenValue, id)
                if (first == null) first = vm
                if (item.optBoolean("default")) return vm
            }
            return checkNotNull(first) { "Muse instance unavailable" }
        }
    }

    private fun refresh() {
        val raw = credentials.refreshToken.substringAfterLast(':')
        // The refresh API names this field device_id but wants the gadget node ID, as the official
        // SDK service does. It is not the BLE hatch-link identity.
        val body = JSONObject().put("device_id", refreshDeviceId)
        sdkToken?.let { body.put("sdk_token", it) }
        val request = Request.Builder().url("${apiRoot()}/device_token/refresh")
            .header("Authorization", "Bearer hatch_refresh:$raw")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        client.newCall(request).execute().use { response ->
            onDiagnostic("refresh_http_${response.code}")
            if(response.code==401)pairingRejected=true
            check(response.isSuccessful) { "Pairing refresh failed" }
            var json = JSONObject(response.body?.string().orEmpty())
            json.optJSONObject("payload")?.let { json = it }
            val access = json.optString("access_token"); val refresh = json.optString("refresh_token")
            check(access.isNotBlank() && refresh.isNotBlank())
            synchronized(lock) {
                check(!closed)
                credentials = DeviceCredentials(credentials.deviceId, access, refresh, credentials.apiUrlV2, credentials.noiseHost)
                onCredentialsUpdated(credentials)
            }
        }
    }

    private fun apiRoot(): String {
        val url = credentials.apiUrlV2.trimEnd('/').toHttpUrlOrNull() ?: error("Invalid Muse endpoint")
        require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() && url.port == 443 &&
            (url.host == "api.muse.ai" || url.host.endsWith(".api.muse.ai")))
        return url.toString().trimEnd('/')
    }

    private fun open(vm: Vm) {
        onDiagnostic("websocket_start")
        val host = credentials.noiseHost.lowercase()
        require(host == "hatch.metaaivm.com" || host.endsWith(".metaaivm.com") || host.endsWith(".muse.ai"))
        val url = HttpUrl.Builder().scheme("https").host(host).addPathSegments("v1/noise")
            .addQueryParameter("vm_id", vm.id).build()
        handshake = NoiseHandshake()
        ws = client.newWebSocket(Request.Builder().url(url).header("Authorization", "Bearer ${vm.token}").build(), Listener())
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            onDiagnostic("websocket_http_${response.code}")
            synchronized(lock) { if (!closed) webSocket.send(ByteString.of(*handshake!!.message1())) }
        }
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            try {
                synchronized(lock) {
                    if (closed) return
                    val h = handshake
                    if (h != null) {
                        onDiagnostic("noise_handshake")
                        val (message3, pair) = h.message3(bytes.toByteArray())
                        noise = pair; handshake = null; h.destroy()
                        check(webSocket.send(ByteString.of(*message3)))
                        subscription = start("POST", "/chat/subscribe", listOf(Header("content-type", "application/json"),
                            Header("accept", "application/x-ndjson")), ready, "{}".toByteArray())
                        try { openControl() } catch (_: Exception) { closeControl("gadget_register_failed") }
                    } else {
                        val plain = noise!!.decrypt(bytes.toByteArray()) ?: return
                        handle(WireCodec.decodeResponseEnvelope(plain))
                    }
                }
            } catch (error: Exception) { onDiagnostic("decode_failure_"+error.javaClass.simpleName);fail() }
        }
        override fun onMessage(webSocket: WebSocket, text: String) { fail() }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if(!closed) {
                if(response?.code==401 || response?.code==403)authenticationRejected=true
                onDiagnostic("websocket_failure_${response?.code ?: 0}_"+t.javaClass.simpleName)
                // Debug output: the gateway's own error text. A response body carries no credentials.
                if (response != null && response.code >= 500) note("gateway ${response.code}: " +
                    runCatching { response.peekBody(600).string().replace(Regex("\\s+"), " ").take(400) }.getOrDefault("?") +
                    " | " + listOf("retry-after", "server", "x-error", "x-vm-state").mapNotNull { h -> response.header(h)?.let { "$h=$it" } })
                if(response?.code==403) {
                    val body=runCatching { response.peekBody(4096).string().lowercase() }.getOrDefault("")
                    val categories=listOf("expired","invalid","forbidden","permission","rate","token","cloudflare").filter { it in body }
                    onDiagnostic("gateway_reason_"+categories.joinToString("_").ifBlank { "unspecified" })
                }
                fail()
            }
        }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { if(!closed) { onDiagnostic("websocket_closed_$code");fail() } }
    }

    private fun fail() {
        synchronized(lock) {
            if (closed) return
            val error = IllegalStateException("Muse connection failed")
            ready.completeExceptionally(error)
            streams.values.forEach { it.complete?.completeExceptionally(error); it.result?.completeExceptionally(error) }
        }
        close()
        onStatus("Connection lost")
    }

    private fun start(method: String, path: String, headers: List<Header>, complete: CompletableDeferred<Unit>?,
                      body: ByteArray = byteArrayOf(), end: Boolean = true): Long {
        check(!closed)
        val id = ids.getAndIncrement()
        streams[id] = Stream(path, complete, 1024 * 1024)
        val commonHeaders = listOf(Header("x-app-id", "hatch-web"), Header("x-request-id", "muse-r1-${java.util.UUID.randomUUID()}"))
        sendFrame(ServiceFrame(id, ApplicationRequest(method, path, commonHeaders + headers, body, end)))
        return id
    }

    private fun sendFrame(frame: ServiceFrame, service: Int = 0) {
        val through = tunnel
        if (through != null) {
            // The phone takes messages of a limited size, so a large body goes as a request and then body chunks.
            val piece = (tunnelMax() - 2048).coerceIn(1024, 48_000)
            val value = frame.value
            val body = when (value) { is ApplicationRequest -> value.body; is BodyChunk -> value.data; else -> ByteArray(0) }
            val end = when (value) { is ApplicationRequest -> value.end; is BodyChunk -> value.end; else -> true }
            if (body.size <= piece) { check(through(WireCodec.requestEnvelope(frame, service))) { "Tunnel closed" }; return }
            var at = 0
            while (at < body.size) {
                val part = body.copyOfRange(at, minOf(body.size, at + piece)); val last = at + part.size >= body.size
                val next = if (at == 0 && value is ApplicationRequest) ApplicationRequest(value.verb, value.path, value.headers, part, false)
                    else BodyChunk(part, last && end)
                check(through(WireCodec.requestEnvelope(ServiceFrame(frame.streamId, next), service))) { "Tunnel closed" }
                at += part.size
            }
            return
        }
        val cipher = noise ?: error("Not connected")
        cipher.encrypt(WireCodec.requestEnvelope(frame, service)).forEach { check(ws?.send(ByteString.of(*it)) == true) }
    }

    /** The SDK's voice connection to this Muse, opened and ready for one call; null if it cannot be had. */
    internal suspend fun voiceLink(): VoiceLink? {
        if (tunnel != null) return null     // a live call needs this r1's own network
        val vm = fetchVm(credentials.accessToken) ?: return null
        val link = VoiceLink(client, vm.id, vm.token) { note(it) }
        return try { link.open(); link } catch (_: Exception) { link.close(); null }
    }
    internal val deviceId get() = refreshDeviceId

    /** GET on the paired Muse's Gadget API (identity, avatar files), as the firmware's avatar sync does. */
    internal suspend fun gadgetGet(path: String, headers: List<Header> = emptyList(), limit: Int = 16 * 1024 * 1024,
                          timeoutMs: Long = 60_000): GadgetResponse {
        require(path.startsWith("/api/gadget/"))
        return get(path, headers, limit, timeoutMs, GADGET_SERVICE)
    }

    /** Answers a command Muse called on this gadget through link.result. */
    fun commandResult(requestId: String, ok: Boolean, payload: JSONObject? = null, error: String? = null) {
        val result = JSONObject().put("method", "link.result").put("id", requestId).put("ok", ok)
        payload?.let { result.put("payload", it) }; error?.let { result.put("error", it) }
        try { synchronized(lock) { sendControl(result) } } catch (_: Exception) {}
    }

    /**
     * Writes a file to the Muse's machine (POST /fs/upload) the way the SDK's gadget-side writer
     * does. Only under the apps folder, with a size limit.
     */
    suspend fun putFile(path: String, bytes: ByteArray): Boolean {
        val clean = path.trim().trimStart('/')
        if (clean.isBlank() || bytes.isEmpty() || bytes.size > 3 * 1024 * 1024) return false
        if (clean.split('/').any { it == ".." || it.isBlank() }) return false
        val body = uploadBody(clean, bytes)
        return try { gadgetPost("/fs/upload", body, 60_000) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { false }
    }

    private suspend fun gadgetPost(path: String, body: okhttp3.RequestBody, timeoutMs: Long): Boolean {
        val result = CompletableDeferred<GadgetResponse>()
        var id = 0L
        try {
            synchronized(lock) {
                check(!closed && noise != null) { "Not connected" }
                id = ids.getAndIncrement()
                streams[id] = Stream(path, null, 64 * 1024, result)
                uploadFrames(id, path, body).forEach { sendFrame(it, GADGET_SERVICE) }
            }
            val reply = withTimeout(timeoutMs) { result.await() }
            return reply.status in 200..299
        } finally {
            synchronized(lock) {
                if (streams.remove(id) != null && !closed) try { sendFrame(ServiceFrame(id, Reset(1, "cancelled")), GADGET_SERVICE) } catch (_: Exception) {}
            }
        }
    }

    /**
     * Reads a file on the Muse's machine the way the SDK's gadgets do (muse-gadget-sdk
     * esp32/AGENTS.md: `GET /fs/raw/<path>`, percent-encoded except for its slashes).
     */
    suspend fun file(path: String, limit: Int = 8 * 1024 * 1024): ByteArray? {
        val clean = path.trimStart('/')
        if (clean.isBlank() || clean.split('/').any { it == ".." || it.isBlank() }) return null
        val encoded = clean.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
        val reply = get("/fs/raw/$encoded", listOf(Header("x-app-id", "hatch-web")), limit, 60_000, 0)
        note("file: status=${reply.status} bytes=${reply.body.size}")
        return reply.body.takeIf { reply.status in 200..299 && it.isNotEmpty() }
    }

    /** When set, Muse answers in voice mode so the reply can be fetched as speech. */
    @Volatile var voiceReplies = false

    /**
     * MP3 of a reply in Muse's own voice, as the SDK's stream_tts does (GET /api/voice/tts-stream,
     * with the older path as a fallback). Null when Muse has none.
     */
    internal suspend fun voiceMp3(messageId: String): ByteArray? {
        val id = java.net.URLEncoder.encode(messageId, "UTF-8").replace("+", "%20")
        for (prefix in listOf("/api/voice/tts-stream", "/voice/tts-stream")) {
            val reply = get("$prefix?message_id=$id", listOf(Header("accept", "audio/mpeg"), Header("x-app-id", "hatch-web"),
                Header("x-request-id", "muse-r1-${java.util.UUID.randomUUID()}")), 8 * 1024 * 1024, 60_000, 0)
            if (reply.status == 404 && prefix == "/api/voice/tts-stream") continue
            note("voice: $prefix HTTP ${reply.status}, ${reply.body.size} bytes, ${reply.header("content-type")}")
            return reply.body.takeIf { reply.status in 200..299 && it.isNotEmpty() }
        }
        return null
    }

    private suspend fun get(path: String, headers: List<Header>, limit: Int, timeoutMs: Long, service: Int): GadgetResponse {
        val result = CompletableDeferred<GadgetResponse>()
        var id = 0L
        try {
            synchronized(lock) {
                check(!closed && (noise != null || tunnel != null)) { "Not connected" }
                id = ids.getAndIncrement()
                streams[id] = Stream(path, null, limit, result)
                sendFrame(ServiceFrame(id, ApplicationRequest("GET", path, headers, byteArrayOf(), true)), service)
            }
            return withTimeout(timeoutMs) { result.await() }
        } finally {
            synchronized(lock) {
                if (streams.remove(id) != null && !closed) try { sendFrame(ServiceFrame(id, Reset(1, "cancelled")), service) } catch (_: Exception) {}
            }
        }
    }

    private fun handle(frame: ServiceFrame) {
        if (controlId != 0L && frame.streamId == controlId) { handleControl(frame.value); return }
        val stream = streams[frame.streamId] ?: return
        when (val value = frame.value) {
            is ApplicationResponse -> {
                stream.status = value.status
                stream.headers = value.headers
                append(stream, value.body)
                if (value.status !in 200..299) { finish(frame.streamId, stream); return }
                if (stream.path == "/chat/subscribe") { consumeLines(stream); stream.complete?.complete(Unit) }
                if (value.end) finish(frame.streamId, stream)
            }
            is BodyChunk -> {
                append(stream, value.data)
                if (stream.path == "/chat/subscribe") consumeLines(stream)
                if (value.end) finish(frame.streamId, stream)
            }
            is Reset -> {
                streams.remove(frame.streamId)
                stream.complete?.completeExceptionally(IllegalStateException("Muse cancelled the request"))
                stream.result?.completeExceptionally(IllegalStateException("Muse cancelled the request"))
                if (frame.streamId == subscription) fail()
            }
            else -> throw ProtocolException("unexpected response frame")
        }
    }

    private fun append(stream: Stream, bytes: ByteArray) {
        if (stream.body.size() + bytes.size > stream.limit) throw ProtocolException("response too large")
        stream.body.write(bytes)
    }
    private fun consumeLines(stream: Stream) {
        val all = stream.body.toByteArray()
        var start = 0
        for (i in all.indices) if (all[i] == 10.toByte()) {
            replies.event(all.copyOfRange(start, i).toString(Charsets.UTF_8)); start = i + 1
        }
        if (start > 0) { stream.body.reset(); stream.body.write(all, start, all.size - start) }
    }
    private fun finish(id: Long, stream: Stream) {
        streams.remove(id)
        stream.result?.let { it.complete(GadgetResponse(stream.status, stream.headers, stream.body.toByteArray())); return }
        if (stream.status !in 200..299) {
            stream.complete?.completeExceptionally(IllegalStateException("Muse request failed (HTTP ${stream.status})"))
            if (id == subscription) { fail(); return }
            return
        }
        val bytes = stream.body.toByteArray()
        when {
            stream.path == "/chat/stream" -> {
                replies.ack(bytes.toString(Charsets.UTF_8)); stream.complete?.complete(Unit)
            }
            stream.path.startsWith("/chat/history?") -> stream.complete?.complete(Unit)
            stream.path == "/chat/subscribe" -> fail()
        }
    }
}
