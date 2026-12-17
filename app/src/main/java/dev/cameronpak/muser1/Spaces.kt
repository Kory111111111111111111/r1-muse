package dev.cameronpak.muser1

import android.content.Context
import android.util.AtomicFile
import dev.cameronpak.muser1.transport.MuseConnection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * Local addition: the files of a Space (a small web app Muse built). A Space's published bundle sits in
 * the workspace under ts-spaces/<slug>/.space-build: index.html and whatever it refers to. Files are
 * fetched with the gadget's file call and kept, so a Space opens again without the network.
 */
internal object SpaceFiles {
    val slug = Regex("[a-z0-9][a-z0-9-]{0,63}")
    private val cacheLock = Any()
    private var pairingGeneration = 0L
    private val slugGenerations = mutableMapOf<String, Long>()
    private data class CacheGeneration(val pairing: Long, val slug: Long)
    private fun generation(slug: String) = CacheGeneration(pairingGeneration, slugGenerations[slug] ?: 0L)
    /** The live Muse link, set by the main screen. */
    @Volatile var link: (() -> MuseConnection?)? = null
    fun host(slug: String) = "$slug.space.invalid" // an address of its own per Space, so saved data stays apart
    private fun cacheDir(context: Context) = File(context.filesDir, "spaces")
    private fun dir(context: Context, slug: String) = File(cacheDir(context), slug)
    private fun local(context: Context, slug: String, path: String): File? {
        if (!this.slug.matches(slug) || path.isBlank() || path.split('/').any { it.isBlank() || it == ".." || it == "." }) return null
        return File(dir(context, slug), path)
    }
    private fun cached(file: File): ByteArray? = runCatching {
        if (file.length() > 0) file.readBytes() else null
    }.getOrNull()

    private suspend fun fetch(connection: MuseConnection?, slug: String, path: String): ByteArray? = try {
        connection?.file("workspace/ts-spaces/$slug/.space-build/$path")
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

    private fun keep(file: File, bytes: ByteArray): Boolean = runCatching {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
    }.isSuccess

    /** Read a kept file or fetch it from the workspace. Blocks. */
    fun read(context: Context, slug: String, path: String): ByteArray? {
        val file = local(context, slug, path) ?: return null
        val (generation, connection) = synchronized(cacheLock) {
            cached(file)?.let { return it }
            generation(slug) to link?.invoke()
        }
        val fresh = runBlocking { fetch(connection, slug, path) }
        return synchronized(cacheLock) {
            if (generation != generation(slug)) return@synchronized null
            fresh?.also { keep(file, it) } ?: cached(file)
        }
    }

    /** Refresh the entry page and drop the kept assets when the entry changed. Call on an I/O dispatcher. */
    suspend fun prepare(context: Context, slug: String): Boolean {
        val path = "index.html"
        val entry = local(context, slug, path) ?: return false
        val (generation, connection) = synchronized(cacheLock) { generation(slug) to link?.invoke() }
        val fresh = fetch(connection, slug, path)
        return synchronized(cacheLock) {
            if (generation != generation(slug)) return@synchronized false
            val old = cached(entry)
            if (fresh == null || old?.contentEquals(fresh) == true) return@synchronized old != null
            if (!keep(entry, fresh)) return@synchronized old != null
            if (old != null) {
                entry.parentFile?.listFiles()?.filter { it.name != path }?.forEach { it.deleteRecursively() }
            }
            true
        }
    }

    fun forget(context: Context, slug: String) {
        if (!this.slug.matches(slug)) return
        synchronized(cacheLock) {
            slugGenerations[slug] = (slugGenerations[slug] ?: 0L) + 1
            runCatching {
                dir(context, slug).deleteRecursively()
                File(cacheDir(context), "$slug.html").delete()
            }
        }
    }

    /** Clear bundles from the old pairing and invalidate downloads already in flight. */
    fun forgetAll(context: Context) {
        synchronized(cacheLock) {
            pairingGeneration++
            slugGenerations.clear()
            runCatching { cacheDir(context).deleteRecursively() }
        }
    }

    fun mime(path: String) = when (path.substringAfterLast('.', "").lowercase()) {
        "html", "htm" -> "text/html"; "js", "mjs" -> "text/javascript"; "css" -> "text/css"; "json", "map" -> "application/json"
        "svg" -> "image/svg+xml"; "png" -> "image/png"; "jpg", "jpeg" -> "image/jpeg"; "webp" -> "image/webp"; "gif" -> "image/gif"; "ico" -> "image/x-icon"
        "woff2" -> "font/woff2"; "woff" -> "font/woff"; "ttf" -> "font/ttf"; "otf" -> "font/otf"; "wasm" -> "application/wasm"
        "mp3" -> "audio/mpeg"; "wav" -> "audio/wav"; "ogg" -> "audio/ogg"; "m4a" -> "audio/mp4"; "mp4" -> "video/mp4"; "webm" -> "video/webm"
        "txt" -> "text/plain"; else -> "application/octet-stream"
    }
}
