package dev.cameronpak.muser1

import android.content.Context
import android.util.Log
import dev.cameronpak.muser1.transport.MuseConnection
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File

/**
 * Local addition: fetch the paired Muse's own avatar (still and animation clips) from the VM's
 * Gadget API, the same source the official firmware's avatar sync reads
 * (muse-gadget-sdk/esp32/docs/avatar-sources.md). Files are cached in app-private storage.
 */
internal object AvatarSync {
    private const val TAG = "MuseR1"
    private const val PREFIX = "/api/gadget/identity/avatar?"
    /** Clips this app can show, most useful first. */
    val CLIPS = listOf("idle", "working", "waking", "connecting", "milestone_level_up", "making_something", "waiting_for_subagents")

    /** The accent colour made vivid, as the Charm uses it for hearts, buttons and the listening badge. */
    fun accentBright(context: Context): Int {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(themeColor(context), hsv)
        hsv[1] = hsv[1].coerceIn(.68f, .85f); hsv[2] = 1f
        return android.graphics.Color.HSVToColor(hsv)
    }

    /** The Muse's own accent colour (identity chat_theme_color), or a soft purple. */
    /** The colour the Muse came with. */
    fun ownColor(context: Context): Int = try {
        android.graphics.Color.parseColor(context.getSharedPreferences("avatar_sync", Context.MODE_PRIVATE).getString("theme", null) ?: "#503f7f")
    } catch (_: Exception) { android.graphics.Color.rgb(80, 63, 127) }
    /** The colour picked on the Theme page, if any. */
    fun chosenColor(context: Context): Int? = context.getSharedPreferences("gadget_ui", Context.MODE_PRIVATE).let { if (it.contains("theme_colour")) it.getInt("theme_colour", 0) else null }
    fun themeColor(context: Context): Int = chosenColor(context) ?: ownColor(context)

    private fun dir(context: Context) = File(context.filesDir, "avatar")
    fun still(context: Context): File? = File(dir(context), "still.img").takeIf { it.length() > 0 }
    fun clip(context: Context, name: String): File? = File(dir(context), "$name.mp4").takeIf { it.length() > 0 }

    /** Returns true when any file changed. Never throws for an ordinary network or API failure. */
    suspend fun sync(context: Context, connection: MuseConnection, onChanged: () -> Unit): Boolean {
        var changed = false
        try {
            val reply = connection.gadgetGet("/api/gadget/identity", limit = 64 * 1024, timeoutMs = 20_000)
            if (reply.status != 200) { Log.w(TAG, "avatar: identity HTTP ${reply.status}"); return false }
            val result = JSONObject(reply.body.toString(Charsets.UTF_8)).getJSONObject("result")
            val avatar = result.optJSONObject("avatar") ?: return false
            val revision = result.optLong("updated_ms", 0)
            avatar.optString("chat_theme_color").takeIf { it.matches(Regex("#[0-9a-fA-F]{6}")) }?.let {
                context.getSharedPreferences("avatar_sync", Context.MODE_PRIVATE).edit().putString("theme", it).apply()
            }
            val prefs = context.getSharedPreferences("avatar_sync", Context.MODE_PRIVATE)
            // The clips of a new avatar are made after its picture, without a new revision, so the set
            // of clips on offer is part of what "unchanged" means.
            val offered = avatar.optJSONObject("video_variants")?.keys()?.asSequence()?.sorted()?.joinToString(",").orEmpty()
            val same = revision != 0L && prefs.getLong("revision", -1) == revision && prefs.getString("clips", null) == offered
            dir(context).mkdirs()
            var complete = true
            // A different avatar: the old one's clips must not play on beside the new picture while the new clips
            // are fetched, or if one of them cannot be had. Without clips the new still is shown.
            val now = System.currentTimeMillis()
            if (revision != 0L && prefs.getLong("seen_revision", -1) != revision) {
                val firstRunOfThisCheck = !prefs.contains("seen_revision") && prefs.getLong("revision", -1) == revision
                if (!firstRunOfThisCheck) {
                    (CLIPS + "call_idle").forEach { File(dir(context), "$it.mp4").delete() }
                    changed = true; onChanged()
                }
                prefs.edit().putLong("seen_revision", revision).putLong("changed_at", if (firstRunOfThisCheck) 0L else now).putInt("rechecks", 0).apply()
            }
            // Muse makes a new avatar's clips after its picture, and for a while can still hand out the old ones
            // under the same address. So the clips are fetched again 10 minutes, an hour and six hours after a
            // change, and replaced where they differ.
            val rechecks = prefs.getInt("rechecks", 0); val changedAt = prefs.getLong("changed_at", 0L)
            val recheck = same && changedAt != 0L && rechecks < RECHECK_AFTER_MS.size && now - changedAt > RECHECK_AFTER_MS[rechecks]
            fun url(node: JSONObject?): String? {
                val value = node?.optString("dark").orEmpty().ifBlank { node?.optString("light").orEmpty() }
                return value.takeIf { it.startsWith(PREFIX) && it.length <= 511 }
            }
            url(avatar.optJSONObject("image"))?.let { base ->
                val target = File(dir(context), "still.img")
                if (!same || target.length() == 0L) {
                    val renditions = avatar.optJSONObject("still_renditions")
                    val webp = (0 until (renditions?.optJSONArray("formats")?.length() ?: 0))
                        .any { renditions?.optJSONArray("formats")?.optString(it) == "webp" }
                    val sizes = renditions?.optJSONArray("sizes")
                    val size = (0 until (sizes?.length() ?: 0)).map { sizes!!.optInt(it) }.filter { it > 0 }
                        .let { all -> all.filter { it >= 480 }.minOrNull() ?: all.maxOrNull() }
                    val path = if (webp && size != null) "$base&size=$size&format=webp" else base
                    if (download(connection, path, target)) { changed = true; onChanged() } else complete = false
                }
            }
            val variants = avatar.optJSONObject("video_variants")
            Log.i(TAG, "avatar: keys=" + avatar.keys().asSequence().toList() + " variants=" + (variants?.keys()?.asSequence()?.toList() ?: "none") +
                " sample=" + (variants?.keys()?.asSequence()?.firstOrNull()?.let { variants.opt(it).toString().take(160).replace(Regex("[0-9a-f]{16,}"), "…") } ?: ""))
            Log.i(TAG, "avatar: call_idle_videos=" + (avatar.opt("call_idle_videos")?.toString() ?: "none").take(500).replace(Regex("[0-9a-f]{16,}"), "…"))
            for (name in CLIPS) {
                val target = File(dir(context), "$name.mp4")
                val path = url(variants?.optJSONObject(name))
                if (path == null) {
                    // The avatar changed and the new one has no such clip: an old avatar's clip must not play on.
                    if (!same && target.exists()) { target.delete(); changed = true; onChanged() }
                    continue
                }
                if (same && !recheck && target.length() > 0) continue
                val before = digest(target)
                if (download(connection, path, target)) {
                    if (before != null && before == digest(target)) continue          // a recheck that found the same clip
                    // Before the clip is first shown: is its backdrop pale? Then the screen cuts it out from the start.
                    if (name == "idle") measureBackdrop(context, target)
                    changed = true; onChanged()
                } else if (target.length() == 0L) complete = false
            }
            // Diagnostic: the light-appearance copies, to compare with the dark ones we show.
            for (name in listOf("working", "idle", "waiting_for_subagents", "connecting")) {
                val light = variants?.optJSONObject(name)?.optString("light").orEmpty()
                val target = File(dir(context), "light_$name.mp4")
                if (light.startsWith(PREFIX) && target.length() == 0L) download(connection, light, target)
            }
            // The clip Muse shows on a video call, listed apart from the others.
            url(avatar.optJSONObject("call_idle_videos"))?.let { path ->
                val target = File(dir(context), "call_idle.mp4")
                if (!same || target.length() == 0L) { if (download(connection, path, target)) { changed = true; onChanged() } }
            }
            if (recheck) prefs.edit().putInt("rechecks", rechecks + 1).apply()
            if (complete) prefs.edit().putLong("revision", revision).putString("clips", offered).apply()
            Log.i(TAG, "avatar: sync done, changed=$changed complete=$complete revision=$revision was=${if (same) "same" else "different"}")
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(TAG, "avatar: sync failed", error)
        }
        return changed
    }

    /** Looks at the top corners of the clip's first frame, as the screen does while it plays, and records the answer. */
    private fun measureBackdrop(context: Context, clip: File) {
        val frame = try {
            android.media.MediaMetadataRetriever().run { setDataSource(clip.path); val shot = getFrameAtTime(0); release(); shot }
        } catch (_: Exception) { null } ?: return
        val grid = 24
        val small = android.graphics.Bitmap.createScaledBitmap(frame, grid, grid, true)
        val bright = listOf(1 to 1, grid - 2 to 1, 1 to grid / 4, grid - 2 to grid / 4).count { (x, y) ->
            val c = small.getPixel(x, y)
            android.graphics.Color.red(c) + android.graphics.Color.green(c) + android.graphics.Color.blue(c) > 84
        }
        if (small !== frame) small.recycle(); frame.recycle()
        context.getSharedPreferences("avatar_sync", Context.MODE_PRIVATE).edit().putBoolean("pale_backdrop", bright == 4).apply()
    }

    private val RECHECK_AFTER_MS = longArrayOf(10 * 60_000L, 60 * 60_000L, 6 * 60 * 60_000L)
    private fun digest(file: File): String? = if (file.length() == 0L) null else runCatching {
        java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    }.getOrNull()

    private suspend fun download(connection: MuseConnection, path: String, target: File): Boolean {
        repeat(4) {
            val reply = connection.gadgetGet(path, timeoutMs = 120_000)
            when (reply.status) {
                200 -> {
                    if (reply.body.isEmpty()) return false
                    // The same clip again, as a recheck finds: left alone, so it keeps its time and is not read into memory anew.
                    if (target.length() == reply.body.size.toLong() && target.readBytes().contentEquals(reply.body)) return true
                    val part = File(target.path + ".part")
                    part.writeBytes(reply.body)
                    if (!part.renameTo(target)) { part.delete(); return false }
                    Log.i(TAG, "avatar: saved ${target.name} (${reply.body.size} bytes, ${reply.header("content-type")})")
                    return true
                }
                // The VM is still making this copy.
                202 -> delay((reply.header("retry-after")?.toLongOrNull()?.coerceIn(2, 60) ?: 5) * 1000)
                else -> { Log.w(TAG, "avatar: ${target.name} HTTP ${reply.status}"); return false }
            }
        }
        return false
    }
}
