/* Copyright (c) Meta Platforms, Inc. and affiliates. Licensed under Apache-2.0. */
package dev.cameronpak.muser1.transport

import org.json.JSONObject

/** Bind subscription events to the acknowledged user turn, including replies that precede its ack. */
internal class ReplyTracker(
    private val onUserTranscript: (String) -> Unit = {},
    private val onReply: (String, String, Boolean) -> Unit,
) {
    /** This gadget's node ID, checked against `chat_context.device_id` to prove ownership. */
    var ourDeviceId: String = ""
    /**
     * A finished Muse message that does not answer this gadget's own turn: something Muse sent by
     * itself, or an answer to a message typed on the phone or the web. `parent` is the message id
     * it answers ("reply_to_message_id"), blank when there is none.
     */
    var onOutside: (id: String, text: String, parent: String, messageSeq: Long) -> Unit = { _, _, _, _ -> }
    /** Ownership metadata for outside messages, when the caller uses [OutsideRouting]. */
    var onOutsideCandidate: ((id: String, text: String, candidate: OutsideRouting.Candidate) -> Unit)? = null
    /** Something the owner said on a live call, transcribed by Muse from a message.user event. */
    var onCallUser: (id: String, text: String) -> Unit = { _, _ -> }
    /** Whether the gadget is on a live call of its own (or was a moment ago). */
    var onCall: () -> Boolean = { false }
    private val ownIds = LinkedHashSet<String>()
    private val callLines = object : LinkedHashMap<String, String>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 64
    }
    private fun callLine(payload: JSONObject) {
        if (!onCall()) return
        // A voice note of the gadget's own is on its way and its id is not known yet: it has its own path.
        if (active && !acked) return
        val id = payload.optString("message_id").ifBlank { payload.optString("id") }
        if (id.isBlank() || id in ownIds || id in ownUserIds || id in userIds || payload.opt("display_text_ready") == false) return
        val text = transcriptionText(payload) ?: return
        if (callLines.put(id, text) != text) onCallUser(id, text)
    }
    /** Every user question on this account's stream, with its message id and chat sequence. The
     *  caller compares these with its own acknowledged ids to spot questions asked elsewhere. */
    var onUserMessage: (id: String, seq: Long) -> Unit = { _, _ -> }
    /** A user question with ownership worked out by the protocol. `own` is true only for this gadget. */
    var onUserMessageClassified: ((id: String, seq: Long, own: Boolean) -> Unit)? = null
    var log: (String) -> Unit = {}
    /** True when the id belongs to a message this gadget sent or a reply to it. */
    fun isOwn(id: String): Boolean = id in userIds || id in messageIds || id in ownUserIds || id in ownMessageIds
    /** True when the id points to a turn that ended before the one now in progress. */
    fun isFromPreviousTurn(id: String): Boolean =
        id.isNotBlank() && id !in userIds && id !in messageIds && (id in ownUserIds || id in ownMessageIds)
    /** An acknowledged user turn's id, so the caller can keep it across app restarts. */
    var onOwnTurnAcked: (String) -> Unit = {}
    /** Seeds acknowledged user message IDs across reconnects. */
    fun seedOwnUserIds(ids: Collection<String>) {
        ids.filter { it.isNotBlank() }.forEach { remember(ownUserIds, it) }
    }
    /** Pictures Muse puts in the chat, as file paths on Muse's machine (a `delta.presentation` of kind `image_options`). */
    var onImages: (id: String, paths: List<String>) -> Unit = { _, _ -> }
    private val imagesSeen = mutableSetOf<String>()
    /** Muse's own activity ("working", "online"), so the screen can show it at work. */
    var onActivity: (String) -> Unit = {}
    /**
     * Muse's tap-to-answer choices, from a `kind: "option"` widget on an assistant message
     * (muse-gadget-sdk esp32/docs/reply-option-selection.md).
     */
    var onOptions: (messageId: String, widgetId: String, labels: List<String>) -> Unit = { _, _, _ -> }
    private val optionsSeen = mutableSetOf<String>()
    private fun node(value: Any?): JSONObject? = when (value) {
        is JSONObject -> value
        is String -> runCatching { JSONObject(value) }.getOrNull() // data and state can arrive JSON-encoded
        else -> null
    }
    private fun options(payload: JSONObject, messageId: String) {
        val widgets = payload.optJSONArray("widgets") ?: return
        for (index in widgets.length() - 1 downTo 0) { // one question is kept: the message's last option widget
            val widget = widgets.optJSONObject(index) ?: continue
            if (widget.optString("kind") != "option") continue
            val widgetId = widget.optString("widget_id").ifBlank { widget.optString("id") }
            val data = node(widget.opt("data")) ?: continue
            val list = data.optJSONArray("options") ?: continue
            if ((data.optJSONArray("option_actions")?.length() ?: 0) > 0) continue // link buttons need the Muse app
            val labels = (0 until list.length()).mapNotNull { (list.opt(it) as? String)?.takeIf { label -> label.isNotBlank() } }
            if (widgetId.isBlank() || labels.isEmpty() || labels.size > 8 || labels.size != list.length() || labels.toSet().size != labels.size) continue
            val state = node(widget.opt("state"))
            val chosen = (node(state?.opt("data")) ?: state)?.optString("selectedText").orEmpty()
            if (chosen.isNotBlank() || !optionsSeen.add("$messageId/$widgetId")) return
            onOptions(messageId, widgetId, labels)
            return
        }
    }
    /**
     * The rest of what the web chat shows: "status" (what Muse is doing now), "browser" (id, title,
     * state, domain, url, shot) and "card" (a result such as a hotel list).
     */
    var onExtra: (kind: String, data: JSONObject) -> Unit = { _, _ -> }
    private val cardsSeen = mutableSetOf<String>()
    private val spaceSlug = Regex("[a-z0-9][a-z0-9-]{0,63}")
    private fun clean(text: String?) = text.orEmpty().replace(Regex("[\u2066-\u2069]"), "").let { if (it == "null") "" else it }.trim()
    /** Test aid: show a stored message's cards again. */
    fun replayCards(payload: JSONObject, suffix: String) = cards(payload, suffix)
    private fun cards(payload: JSONObject, suffix: String = "") {
        val widgets = payload.optJSONArray("widgets") ?: return
        for (index in 0 until widgets.length()) {
            val widget = widgets.optJSONObject(index) ?: continue
            val kind = widget.optString("kind")
            if (kind == "option") continue
            val id = widget.optString("widget_id").ifBlank { widget.optString("id") }
            if (id.isBlank() || !cardsSeen.add(id + suffix)) continue
            val data = node(widget.opt("data"))
            // A Space (a small web app Muse built): name, preview picture and the folder it lives in.
            if (kind == "space_build_completed") {
                val slug = clean(data?.optString("space_slug")).ifBlank { clean(data?.optString("slug")) }
                if (spaceSlug.matches(slug) && data?.optString("construction_status") != "failed") {
                    onExtra("space", JSONObject().put("id", id + suffix).put("slug", slug)
                        .put("name", clean(data?.optString("display_name")).ifBlank { clean(data?.optString("name")) }.ifBlank { slug })
                        .put("preview", data?.optJSONObject("preview_image")?.optString("preview_card_url").orEmpty()))
                    continue
                }
            }
            val hotels = data?.optJSONArray("hotels")
            val text = if (kind == "hotel_results" && hotels != null && hotels.length() > 0) {
                val trip = data.optJSONObject("trip")
                val head = listOf(clean(data.optJSONObject("attribution")?.optString("title")), "Hotels in " + clean(data.optString("location"))).filter { it.isNotBlank() && it != "Hotels in" }.joinToString(" · ")
                val dates = listOf(clean(trip?.optString("check_in")), clean(trip?.optString("check_out"))).filter { it.isNotBlank() }.joinToString(" to ")
                val rows = (0 until hotels.length()).mapNotNull { hotels.optJSONObject(it) }.joinToString("\n\n") { h ->
                    val price = h.optJSONObject("total_price")
                    val amount = clean(price?.optString("amount")).let { a -> if (a.isBlank()) "" else (if (price?.optString("currency") == "USD") "$" else clean(price?.optString("currency")) + " ") + a + " total" }
                    "**" + clean(h.optString("name")) + "**\n" + listOf(clean(h.optString("room_name")), amount).filter { it.isNotBlank() }.joinToString(" · ")
                }
                listOf(head, dates, rows).filter { it.isNotBlank() }.joinToString("\n") .replaceFirst("\n**", "\n\n**")
            } else clean(widget.optString("fallback_text").ifBlank { data?.optString("fallback_text").orEmpty() })
            // The same list as a drawn card: heading, dates, and a picture, name, room and price per hotel.
            val rich = if (kind == "hotel_results" && hotels != null && hotels.length() > 0) JSONObject()
                .put("source", clean(data.optJSONObject("attribution")?.optString("title")))
                .put("title", "Hotels in " + clean(data.optString("location")))
                .put("dates", listOf(clean(data.optJSONObject("trip")?.optString("check_in")), clean(data.optJSONObject("trip")?.optString("check_out"))).filter { it.isNotBlank() }.joinToString(" to "))
                .put("rows", org.json.JSONArray().also { rows -> for (i in 0 until hotels.length()) { val h = hotels.optJSONObject(i) ?: continue
                    val price = h.optJSONObject("total_price")
                    rows.put(JSONObject().put("name", clean(h.optString("name"))).put("room", clean(h.optString("room_name")))
                        .put("price", clean(price?.optString("amount")).let { a -> if (a.isBlank()) "" else (if (price?.optString("currency") == "USD") "$" else clean(price?.optString("currency")) + " ") + a + " total" })
                        .put("image", clean(h.optJSONObject("image")?.optString("url")))) } }) else null
            // A card of a kind this app cannot draw, with no text to stand in for it, used to vanish without a trace.
            // Its kind is counted, and its field names noted (never what they hold), so it can be drawn one day.
            // Not when stored cards are shown again, and not for a Space that failed to build, which is left out on purpose.
            if (text.isBlank() && suffix.isEmpty() && kind != "space_build_completed") {
                val safe = { name: String, most: Int -> name.filter { it.isLetterOrDigit() || it in "._-" }.take(most) }
                val named = safe(kind, 60).ifBlank { "unnamed" }
                val fields = data?.keys()?.asSequence()?.map { safe(it, 40) }?.filter { it.isNotBlank() }?.take(30)?.toList().orEmpty()
                onExtra("ignored", JSONObject().put("id", id).put("kind", named))
                log("card ignored: kind=$named fields=" + fields.joinToString(","))
            }
            if (text.isNotBlank()) onExtra("card", JSONObject().put("id", id + suffix).put("text", text).also { if (rich != null) it.put("hotels", rich) })
        }
    }
    private val outsideSeen = LinkedHashSet<String>()
    private val ownUserIds = LinkedHashSet<String>()
    private val foreignUserIds = LinkedHashSet<String>()
    private val ownMessageIds = LinkedHashSet<String>()
    private val foreignMessageIds = LinkedHashSet<String>()
    private val ownExecIds = LinkedHashSet<String>()
    private val foreignExecIds = LinkedHashSet<String>()
    private val messageKinds = LinkedHashMap<String, String>()
    private val messageExecs = LinkedHashMap<String, String>()
    private val messageProParents = LinkedHashMap<String, String>()
    private var lastAcceptedOrigin = OutsideRouting.DeviceOrigin.UNKNOWN
    private var foreignTurnPending = false

    private fun remember(set: LinkedHashSet<String>, value: String, limit: Int = 256) {
        if (value.isBlank()) return
        set.remove(value)
        set.add(value)
        while (set.size > limit) {
            val it = set.iterator()
            it.next()
            it.remove()
        }
    }

    private fun rememberMap(map: LinkedHashMap<String, String>, key: String, value: String, limit: Int = 256) {
        if (key.isBlank() || value.isBlank()) return
        map.remove(key)
        map[key] = value
        while (map.size > limit) {
            val it = map.iterator()
            it.next()
            it.remove()
        }
    }

    private fun payloadDeviceId(json: JSONObject, payload: JSONObject): String =
        listOf(
            payload.optJSONObject("chat_context")?.optString("device_id"),
            payload.optJSONObject("metadata")?.optString("client_device_id"),
            payload.optJSONObject("metadata")?.optString("device_id"),
            payload.optString("device_id"),
            json.optString("device_id"),
        ).firstOrNull { !it.isNullOrBlank() && it != "null" }.orEmpty()

    private fun deviceOrigin(json: JSONObject, payload: JSONObject): OutsideRouting.DeviceOrigin {
        val dev = payloadDeviceId(json, payload)
        if (dev.isBlank()) return OutsideRouting.DeviceOrigin.UNKNOWN
        if (ourDeviceId.isNotBlank() && dev == ourDeviceId) return OutsideRouting.DeviceOrigin.OURS
        return OutsideRouting.DeviceOrigin.FOREIGN
    }

    private fun parentId(payload: JSONObject): String =
        payload.optString("reply_to_message_id").ifBlank { payload.optString("parent_message_id") }

    private fun proactiveParentId(payload: JSONObject, id: String = ""): String =
        payload.optJSONObject("metadata")?.optString("proactive_reply_to_message_id").orEmpty()
            .ifBlank { payload.optString("proactive_reply_to_message_id") }
            .let { if (it == "null") "" else it }
            .ifBlank { messageProParents[id].orEmpty() }

    private fun execId(payload: JSONObject, id: String = ""): String =
        payload.optJSONObject("metadata")?.optString("root_message_execution_id").orEmpty()
            .let { if (it == "null") "" else it }
            .ifBlank { messageExecs[id].orEmpty() }

    private fun messageKind(payload: JSONObject, id: String = ""): String =
        payload.optJSONObject("metadata")?.optString("message_kind").orEmpty()
            .ifBlank { payload.optString("message_kind") }
            .let { if (it == "null") "" else it }
            .ifBlank { messageKinds[id].orEmpty() }

    private fun captureMetadata(json: JSONObject, payload: JSONObject) {
        val id = payload.optString("message_id").ifBlank { json.optString("message_id") }.ifBlank { payload.optString("id") }
        if (id.isBlank()) return
        val meta = payload.optJSONObject("metadata") ?: return
        meta.optString("message_kind").takeIf { it.isNotBlank() && it != "null" }?.let { rememberMap(messageKinds, id, it) }
        meta.optString("root_message_execution_id").takeIf { it.isNotBlank() && it != "null" }?.let { rememberMap(messageExecs, id, it) }
        meta.optString("proactive_reply_to_message_id").takeIf { it.isNotBlank() && it != "null" }?.let { rememberMap(messageProParents, id, it) }
    }

    private fun chatSeq(json: JSONObject, payload: JSONObject): Long =
        payload.optLong("chat_event_seq", 0L).takeIf { it > 0L }
            ?: payload.optLong("message_seq", 0L).takeIf { it > 0L }
            ?: json.optLong("seq", 0L)

    private fun isKnownOwnId(id: String): Boolean =
        id.isNotBlank() && (id in userIds || id in messageIds || id in ownUserIds || id in ownMessageIds)

    private fun isKnownForeignId(id: String): Boolean =
        id.isNotBlank() && (id in foreignUserIds || id in foreignMessageIds)

    private fun notifyUserMessage(id: String, seq: Long, own: Boolean) {
        onUserMessage(id, seq)
        onUserMessageClassified?.invoke(id, seq, own)
    }

    private fun outside(json: JSONObject) {
        val event = json.optString("event")
        val payload = json.optJSONObject("payload") ?: return
        if (!(event == "delta.message_done" || (event == "message.assistant" && payload.opt("display_text_ready") != false))) return
        val id = payload.optString("message_id").ifBlank { json.optString("message_id") }.ifBlank { payload.optString("id") }
        if (id.isBlank() || id in finished || id in messageIds || id in outsideSeen) return
        // A live done with no text yet is not the last word: wait for the stored message instead of
        // consuming the id, so its text and provenance are not lost.
        val text = replyText(payload)
        if (event == "delta.message_done" && text.isBlank()) return

        val parent = parentId(payload)
        val proactiveParent = proactiveParentId(payload, id)
        val exec = execId(payload, id)
        val kind = messageKind(payload, id)
        val scheduled = kind == "scheduled_delivery"
        val origin = deviceOrigin(json, payload)
        val isThread = payload.optBoolean("is_thread", false)
        val messageSeq = chatSeq(json, payload)
        val hasProvenance = origin != OutsideRouting.DeviceOrigin.UNKNOWN ||
            parent.isNotBlank() || proactiveParent.isNotBlank() || exec.isNotBlank() || scheduled || isThread

        // A live delta.message_done without chat_context/metadata often precedes the stored
        // message.assistant that carries device_id and proactive_reply_to_message_id. Do not
        // consume `id` in outsideSeen yet so message.assistant can still supply provenance.
        if (event == "delta.message_done" && ourDeviceId.isNotBlank() && !hasProvenance) {
            return
        }

        remember(outsideSeen, id, limit = 200)
        val candidate = OutsideRouting.Candidate(
            parent = parent,
            proactiveParent = proactiveParent,
            messageSeq = messageSeq,
            deviceOrigin = origin,
            isThread = isThread,
            scheduledDelivery = scheduled,
            ownTurn = isKnownOwnId(parent),
            ownProactiveParent = proactiveParent.isNotBlank() && proactiveParent in ownUserIds,
            ownExec = exec.isNotBlank() && exec in ownExecIds,
            foreignExec = exec.isNotBlank() && exec in foreignExecIds,
            requirePositiveOwnership = ourDeviceId.isNotBlank(),
        )

        val explicitlyForeign = id in foreignMessageIds ||
            origin == OutsideRouting.DeviceOrigin.FOREIGN ||
            candidate.foreignExec ||
            scheduled ||
            (proactiveParent.isNotBlank() && !candidate.ownProactiveParent) ||
            (parent.isNotBlank() && !candidate.ownTurn) ||
            (isThread && origin != OutsideRouting.DeviceOrigin.OURS && !candidate.ownTurn)
        val positiveOwn = origin == OutsideRouting.DeviceOrigin.OURS ||
            candidate.ownTurn ||
            candidate.ownProactiveParent ||
            candidate.ownExec

        if (explicitlyForeign) {
            remember(foreignMessageIds, id)
            foreignTurnPending = false
            lastAcceptedOrigin = OutsideRouting.DeviceOrigin.FOREIGN
        } else if (positiveOwn) {
            remember(ownMessageIds, id)
            if (exec.isNotBlank()) remember(ownExecIds, exec)
            lastAcceptedOrigin = OutsideRouting.DeviceOrigin.OURS
        }

        val allowExtras = !explicitlyForeign && (positiveOwn || ourDeviceId.isBlank())
        if (allowExtras) {
            cards(payload)
            options(payload, id)
        }
        // Field names only, to learn what Muse sends; never the content.
        log("outside message: event=$event origin=$origin unprompted=${parent.isBlank()} proParent=${proactiveParent.isNotBlank()} chars=${text.length} keys=" + payload.keys().asSequence().toList())
        if (text.isNotBlank()) {
            onOutsideCandidate?.invoke(id, text, candidate)
            onOutside(id, text, parent, messageSeq)
        }
    }
    private var active = false
    private var acked = false
    var lastSeq = 0L
        private set
    var userMessageId: String? = null
        private set
    private val userIds = mutableSetOf<String>()
    private val messageIds = mutableSetOf<String>()
    private val finished = mutableSetOf<String>()
    private val lengths = mutableMapOf<String, Int>()
    private val pending = mutableListOf<JSONObject>()
    private var userText: String? = null

    fun begin() { active = true; acked = false; foreignTurnPending = false; userMessageId = null; userText = null; userIds.clear(); messageIds.clear(); finished.clear(); lengths.clear(); pending.clear() }
    /** Ends the active turn window once the reply completes, keeping cross-turn ownership memory intact. */
    fun finishTurn() { active = false; foreignTurnPending = false; pending.clear() }
    fun cancel() { finishTurn() }
    fun ack(text: String) {
        val json = JSONObject(text)
        val payload = json.optJSONObject("result") ?: json
        userMessageId = payload.optString("message_id").takeIf { it.isNotBlank() }
        userMessageId?.let {
            userIds.add(it)
            remember(ownUserIds, it)
            remember(ownIds, it, 32)
            onOwnTurnAcked(it)
        }
        val hasFallbackParent = payload.optString("reply_to_message_id").isNotBlank()
        if (userIds.isEmpty() && !hasFallbackParent) throw ProtocolException("missing turn acknowledgement")
        acked = true
        pending.toList().forEach(::deliver); pending.clear()
    }
    fun event(text: String) {
        if (text.isBlank()) return
        val json = try { JSONObject(text) } catch (_: Exception) { throw ProtocolException("invalid subscription event") }
        if (json.optString("type") != "event") return
        val seq = json.optLong("seq", 0)
        // message.user uses the stored chat sequence, which can precede live status/snapshot sequences.
        // Bind it by the acknowledged ID and deduplicate its text instead of the subscription cursor.
        // message.assistant does the same. Muse's follow-up answer after a lookup ("one sec", then
        // the result) arrives only as a stored message, and the cursor check used to drop it.
        // Both are deduplicated by message ID below.
        val stored = json.optString("event").let { it == "message.user" || it == "message.assistant" || it == "delta.presentation" }
        if (seq > 0 && seq <= lastSeq && !stored) return
        lastSeq = maxOf(seq, lastSeq)
        if (json.optString("event") == "agent.status") json.optJSONObject("payload")?.optString("activity_code")?.takeIf { it.isNotBlank() }?.let(onActivity)
        if (json.optString("event") == "agent.status") json.optJSONObject("payload")?.let { p ->
            // Muse's filler labels ("Companion task", "<name> is working") say nothing the avatar does not already show.
            val doing = clean(p.optString("activity_detail")).ifBlank { clean(p.optString("activity_text")) }.let { if (FILLER.matches(it)) "" else it }
            onExtra("status", JSONObject().put("text", if (p.optString("activity_code") == "working") doing else ""))
        }
        Unhandled.event(json.optString("event"))
        if (json.optString("event") == "message.user") json.optJSONObject("payload")?.let { callLine(it) }
        // Debug output: the shape of each event (names, lengths, id tails), never its content.
        json.optJSONObject("payload").let { p ->
            if (p != null) captureMetadata(json, p)
            val originTag = if (p != null) deviceOrigin(json, p).name else "UNKNOWN"
            val msgKind = p?.optJSONObject("metadata")?.optString("message_kind")?.takeIf { it.isNotBlank() }
            log("ev " + json.optString("event") + " seq=$seq origin=$originTag id=" + (p?.optString("message_id")?.ifBlank { p.optString("id") }?.takeLast(6) ?: "") +
                " parent=" + (p?.let(::parentId)?.takeLast(6) ?: "") +
                " text=" + (p?.optString("text")?.length ?: 0) + " keys=" + (p?.keys()?.asSequence()?.toList() ?: emptyList<String>()) +
                " flags=" + (listOf("display_text_ready", "status", "state", "phase", "is_final", "final", "done", "kind", "type", "stop_reason", "activity_code", "active_subagent_count", "task_id", "chat_event_seq", "message_seq", "is_thread", "transcript_surface", "role", "visibility").mapNotNull { k -> p?.opt(k)?.takeIf { it !is JSONObject && it !is org.json.JSONArray }?.let { "$k=" + it.toString().take(40) } } + listOfNotNull(msgKind?.let { "message_kind=$it" })))
        }
        if (json.optString("event") == "delta.presentation") {
            val p = json.optJSONObject("payload") ?: return
            val origin = deviceOrigin(json, p)
            val parent = parentId(p)
            val hostId = p.optString("host_message_id")
            val exec = execId(p)
            val isForeignPresentation = origin == OutsideRouting.DeviceOrigin.FOREIGN ||
                isKnownForeignId(parent) ||
                isKnownForeignId(hostId) ||
                (exec.isNotBlank() && exec in foreignExecIds) ||
                (ourDeviceId.isNotBlank() && origin == OutsideRouting.DeviceOrigin.UNKNOWN &&
                    !isKnownOwnId(parent) && !isKnownOwnId(hostId) &&
                    !(exec.isNotBlank() && exec in ownExecIds) &&
                    lastAcceptedOrigin != OutsideRouting.DeviceOrigin.OURS)
            if (isForeignPresentation) return
            // kind image_options: data.images[].path; kind image: image_path (or data.path).
            val data = node(p.opt("data")); val list = data?.optJSONArray("images")
            val id = p.optString("id").ifBlank { p.optString("message_id") }
            if (p.optString("kind") == "browser_task" && data != null) {
                val site = data.optJSONObject("current_site") ?: data.optJSONObject("latest_tab")
                onExtra("browser", JSONObject().put("id", id).put("title", clean(data.optString("activity_title")).ifBlank { clean(p.optString("display_text")) })
                    .put("state", data.optString("display_state")).put("domain", clean(site?.optString("domain")))
                    .put("url", clean(site?.optString("url"))).put("shot", clean(data.optJSONObject("latest_screenshot")?.optString("url"))))
                return
            }
            val paths = ((0 until (list?.length() ?: 0)).mapNotNull { list?.optJSONObject(it)?.optString("path") } +
                listOf(p.optString("image_path"), data?.optString("image_path").orEmpty(), data?.optString("path").orEmpty()))
                .filter { it.isNotBlank() && it != "null" }.distinct()
            if (id.isNotBlank() && paths.isNotEmpty() && imagesSeen.add(id)) onImages(id, paths)
            return
        }
        // User questions are classified by device_id and acked ID. Until an active turn gets its
        // HTTP ack, non-foreign user messages wait in `pending`, and deliver() resolves them once
        // ack() sets `userMessageId`.
        if (json.optString("event") == "message.user") json.optJSONObject("payload")?.let { p ->
            val id = p.optString("message_id").ifBlank { p.optString("id") }
            if (id.isNotBlank()) {
                val origin = deviceOrigin(json, p)
                val exec = execId(p)
                val msgSeq = chatSeq(json, p)
                if (origin == OutsideRouting.DeviceOrigin.FOREIGN) {
                    remember(foreignUserIds, id)
                    if (exec.isNotBlank()) remember(foreignExecIds, exec)
                    if (active) foreignTurnPending = true
                    lastAcceptedOrigin = OutsideRouting.DeviceOrigin.FOREIGN
                    notifyUserMessage(id, msgSeq, own = false)
                    return
                }
                if (!active) {
                    val own = origin == OutsideRouting.DeviceOrigin.OURS || isKnownOwnId(id)
                    if (own) {
                        remember(ownUserIds, id)
                        if (exec.isNotBlank()) remember(ownExecIds, exec)
                        lastAcceptedOrigin = OutsideRouting.DeviceOrigin.OURS
                    } else {
                        remember(foreignUserIds, id)
                        if (exec.isNotBlank()) remember(foreignExecIds, exec)
                        lastAcceptedOrigin = OutsideRouting.DeviceOrigin.FOREIGN
                    }
                    notifyUserMessage(id, msgSeq, own)
                }
            }
        }
        if (!active) { outside(json); return }
        if (!acked) {
            if (pending.size >= 128) throw ProtocolException("too many early events")
            pending.add(json)
        } else deliver(json)
    }
    private fun deliver(json: JSONObject) {
        val event = json.optString("event")
        if (event !in setOf("message.user", "delta.message_start", "delta.text_append", "delta.message_done", "message.assistant")) return
        val payload = json.optJSONObject("payload") ?: return
        val id = payload.optString("message_id").ifBlank { json.optString("message_id") }.ifBlank { payload.optString("id") }
        val origin = deviceOrigin(json, payload)
        val exec = execId(payload)
        if (event == "message.user") {
            if (id.isBlank()) return
            val msgSeq = chatSeq(json, payload)
            val own = id in userIds || origin == OutsideRouting.DeviceOrigin.OURS ||
                (origin == OutsideRouting.DeviceOrigin.UNKNOWN && id in ownUserIds)
            if (own) {
                remember(ownUserIds, id)
                if (exec.isNotBlank()) remember(ownExecIds, exec)
                lastAcceptedOrigin = OutsideRouting.DeviceOrigin.OURS
                notifyUserMessage(id, msgSeq, own = true)
                if (id == userMessageId) transcriptionText(payload)?.let { text ->
                    if (text != userText) { userText = text; onUserTranscript(text) }
                }
            } else {
                remember(foreignUserIds, id)
                if (exec.isNotBlank()) remember(foreignExecIds, exec)
                foreignTurnPending = true
                lastAcceptedOrigin = OutsideRouting.DeviceOrigin.FOREIGN
                notifyUserMessage(id, msgSeq, own = false)
            }
            return
        }
        val parent = parentId(payload)
        val proactiveParent = proactiveParentId(payload, id)
        val execFromId = execId(payload, id)
        val scheduled = messageKind(payload, id) == "scheduled_delivery"
        val isThread = payload.optBoolean("is_thread", false)
        if (id.isBlank() || id in finished) return
        val inCurrentTurn = parent in userIds || parent in messageIds
        val hasPositiveOwn = origin == OutsideRouting.DeviceOrigin.OURS ||
            (parent.isNotBlank() && inCurrentTurn) ||
            (proactiveParent.isNotBlank() && proactiveParent in ownUserIds) ||
            (execFromId.isNotBlank() && execFromId in ownExecIds)
        val isExplicitForeign = id in foreignMessageIds ||
            origin == OutsideRouting.DeviceOrigin.FOREIGN ||
            scheduled ||
            (parent.isNotBlank() && !inCurrentTurn) ||
            (proactiveParent.isNotBlank() && proactiveParent !in ownUserIds) ||
            (execFromId.isNotBlank() && execFromId in foreignExecIds) ||
            (isThread && origin != OutsideRouting.DeviceOrigin.OURS && !inCurrentTurn)
        if (isExplicitForeign) {
            if (parent.isBlank() || !isKnownOwnId(parent)) remember(foreignMessageIds, id)
            messageIds.remove(id)
            outside(json)
            return
        }
        if (foreignTurnPending && !hasPositiveOwn) {
            outside(json)
            return
        }
        if (id !in messageIds) {
            if (messageIds.size >= 16) throw ProtocolException("too many reply messages")
            messageIds.add(id)
        }
        if (event == "delta.text_append") {
            val text = payload.optString("text")
            lengths[id] = lengths.getOrDefault(id, 0) + text.length
            onReply(id, text, false)
        }
        if (event == "delta.message_done" || (event == "message.assistant" && payload.opt("display_text_ready") != false)) {
            val text = replyText(payload)
            if (text.isEmpty() && lengths.getOrDefault(id, 0) == 0) return
            cards(payload)
            options(payload, id)
            finished.add(id)
            remember(ownMessageIds, id)
            if (execFromId.isNotBlank()) remember(ownExecIds, execFromId)
            lastAcceptedOrigin = OutsideRouting.DeviceOrigin.OURS
            onReply(id, text, true)
        }
    }

    private fun replyText(payload: JSONObject): String {
        for (key in listOf("display_text", "content")) {
            (payload.opt(key) as? String)?.takeIf { it.isNotBlank() }?.let { return it }
        }
        // Current servers return structured transcript messages instead of legacy display_text.
        val messages = payload.optJSONObject("transcript")?.optJSONArray("messages") ?: return ""
        return (0 until messages.length()).mapNotNull { index ->
            val message = messages.optJSONObject(index) ?: return@mapNotNull null
            if (message.optString("role") != "assistant") return@mapNotNull null
            val blocks = message.optJSONArray("content") ?: return@mapNotNull null
            (0 until blocks.length()).mapNotNull { blockIndex ->
                val block = blocks.optJSONObject(blockIndex) ?: return@mapNotNull null
                if (block.optString("type") == "text") block.opt("text") as? String else null
            }.joinToString("")
        }.filter { it.isNotEmpty() }.joinToString("\n\n")
    }
}

/** The ESP32 history path exposes WAV transcription only on the exact acknowledged user message. */
internal fun userTranscript(history: JSONObject, messageId: String): String? {
    if (messageId.isBlank() || !history.optBoolean("ok")) return null
    val events = history.optJSONObject("result")?.optJSONArray("chat_events") ?: return null
    for (index in 0 until events.length()) {
        val event = events.optJSONObject(index) ?: continue
        if (event.optString("event_name") != "message.user" || event.optString("message_id") != messageId) continue
        transcriptionText(event)?.let { return it }
    }
    return null
}

private fun transcriptionText(payload: JSONObject): String? =
    (payload.opt("display_text") as? String)?.substringBefore("\n[file:")?.trim()
        ?.takeIf { it.isNotBlank() && it != "[Voice note]" }

/** Activity labels that carry no information and are not shown. */
private val FILLER = Regex("(?i)^\\s*(companion task|working|.*\\bis working)\\W*$")
