package dev.cameronpak.muser1.gadgetapps

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** One installed app: its id, launcher look, and bytes. */
internal class InstalledApp(
    val id: String,
    val name: String,
    val title: String,
    val icon: String,
    val color: String,
    val sha256: String,
    val bytes: Int,
    val module: ByteArray,
)

/**
 * Installed gadget apps: app-private storage with atomic writes, bounded counts and sizes,
 * and an explicit catalog so removal is real removal. Mirrors the upstream store's invariants
 * (24 apps, about 2 MB, catalog replaced by rename) on the gadget's own files dir.
 */
/** Where the store keeps its files; tests point it at a temp dir, production at context.filesDir. */
internal class GadgetAppStore(private val root: File) {
    constructor(context: Context) : this(File(context.filesDir, "gadget_apps"))

    private val dir: File = root.apply { mkdirs() }
    private val catalogFile: File get() = File(dir, "catalog.json")
    companion object {
        const val MAX_APPS = 24
        const val MAX_TOTAL_BYTES = 2 * 1024 * 1024
        const val MAX_MODULE_BYTES = 262144
        private const val MAX_STATE_BYTES = 64 * 1024
        private const val MAX_FILE_BYTES = 3 * 1024 * 1024
        const val MAX_FILES_BYTES = 4 * 1024 * 1024
    }

    class StoreException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

    @Synchronized
    fun list(): List<CatalogEntry> {
        if (!catalogFile.exists()) return emptyList()
        val json = try {
            JSONObject(String(catalogFile.readBytes(), Charsets.UTF_8))
        } catch (error: Exception) {
            throw StoreException("installed app catalog is unreadable", error)
        }
        val apps = json.optJSONArray("apps") ?: throw StoreException("installed app catalog has no apps list")
        return (0 until apps.length()).map { index ->
            val entry = apps.optJSONObject(index) ?: throw StoreException("installed app catalog contains an invalid entry")
            CatalogEntry.from(entry) ?: throw StoreException("installed app catalog contains an invalid entry")
        }
    }

    data class CatalogEntry(
        val id: String,
        val name: String,
        val title: String,
        val icon: String,
        val color: String,
        val sha256: String,
        val bytes: Int,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id).put("name", name).put("title", title)
            .put("icon", icon).put("color", color).put("sha256", sha256).put("bytes", bytes)

        companion object {
            fun from(json: JSONObject): CatalogEntry? {
                val id = json.optString("id")
                val bytes = json.optInt("bytes", -1)
                val sha256 = json.optString("sha256")
                if (!GadgetValidator.validId(id) || bytes !in 1..MAX_MODULE_BYTES ||
                    !sha256.matches(Regex("[a-fA-F0-9]{64}"))) return null
                return CatalogEntry(
                    id = id, name = json.optString("name", id), title = json.optString("title"),
                    icon = json.optString("icon"), color = json.optString("color"),
                    sha256 = sha256, bytes = bytes,
                )
            }
        }
    }

    @Synchronized
    fun load(id: String): InstalledApp? {
        val entry = list().firstOrNull { it.id == id } ?: return null
        val file = File(dir, "${entry.sha256}.wasm")
        if (!file.isFile || file.length() != entry.bytes.toLong()) return null
        val bytes = try { file.readBytes() } catch (_: Exception) { return null }
        if (!sha256Of(bytes).equals(entry.sha256, ignoreCase = true)) return null
        val manifestName = try {
            WasmEnvelope.manifest(bytes)?.let { GadgetValidator.parseManifest(it)?.name }
        } catch (_: Exception) { null }
        return InstalledApp(
            id = entry.id, name = manifestName ?: entry.name, title = entry.title.ifBlank { entry.name },
            icon = entry.icon, color = entry.color, sha256 = entry.sha256, bytes = entry.bytes, module = bytes,
        )
    }

    /** The module bytes for a fresh install (already validated by the caller). */
    @Synchronized
    fun install(
        module: ByteArray,
        manifest: GadgetManifest,
        id: String = manifest.name,
        name: String? = null,
        icon: String? = null,
        color: String? = null,
        sha256: String? = null,
    ): Result {
        if (!GadgetValidator.validId(id)) return Result.Error(Refusal.BadRequest("bad_id", "app id is invalid"))
        if (module.size > MAX_MODULE_BYTES) return Result.Error(Refusal.Fetch("module over $MAX_MODULE_BYTES bytes"))
        val api = GadgetApi.V1_3
        val validIcon = icon ?: manifest.icon
        if (validIcon.isNotEmpty() && validIcon !in api.icons) return Result.Error(Refusal.BadRequest("bad_icon", "icon is not in the supported catalog"))
        val validColor = color ?: manifest.color
        if (validColor.isNotEmpty() && validColor !in api.colors) return Result.Error(Refusal.BadRequest("bad_color", "color is not in the supported catalog"))
        val digest = sha256Of(module)
        if (sha256 != null && !sha256.equals(digest, ignoreCase = true)) return Result.Error(Refusal.BadRequest("hash_mismatch", "module SHA-256 does not match"))
        val existing = list()
        val replaced = existing.firstOrNull { it.id == id }
        if (replaced == null && existing.size >= MAX_APPS) return Result.Error(Refusal.BadRequest("too_many_apps", "installed app limit reached"))
        val otherBytes = existing.filter { it.id != id }.sumOf { it.bytes }
        if (otherBytes + module.size > MAX_TOTAL_BYTES) return Result.Error(Refusal.BadRequest("no_space", "installed module storage limit exceeded"))
        val entry = CatalogEntry(
            id = id, name = name ?: manifest.name, title = manifest.title.ifBlank { manifest.name },
            icon = validIcon, color = validColor, sha256 = digest, bytes = module.size,
        )
        val kept = existing.filter { it.id != id } + entry
        val moduleFile = File(dir, "$digest.wasm")
        try {
            atomicWrite(moduleFile, module)
            try {
                writeCatalog(kept)
            } catch (error: StoreException) {
                if (existing.none { it.sha256 == digest }) moduleFile.delete()
                throw error
            }
            replaced?.sha256?.takeIf { old -> old != digest && kept.none { it.sha256 == old } }
                ?.let { File(dir, "$it.wasm").delete() }
        } catch (error: StoreException) {
            return Result.Error(Refusal.BadRequest("storage_error", error.message ?: "could not save the app"))
        }
        return Result.Installed(entry, changed = replaced != null, replaced = replaced)
    }

    sealed class Result {
        data class Installed(val entry: CatalogEntry, val changed: Boolean, val replaced: CatalogEntry?) : Result()
        data class Error(val refusal: Refusal) : Result()
    }

    @Synchronized
    fun remove(id: String): Boolean {
        val entry = list().firstOrNull { it.id == id } ?: return false
        val kept = list().filter { it.id != id }
        writeCatalog(kept)
        if (kept.none { it.sha256 == entry.sha256 }) File(dir, "${entry.sha256}.wasm").delete()
        val state = File(dir, "state/$id")
        if (state.exists() && !state.deleteRecursively()) throw StoreException("could not remove app state")
        return true
    }

    @Synchronized
    fun freeBytes(): Int = (MAX_TOTAL_BYTES - list().sumOf { it.bytes }).coerceAtLeast(0)

    /** The gadget's own files partition for apps (files.put/files.list/files.remove). */
    private val filesDir: File = File(dir, "files").apply { mkdirs() }

    @Synchronized
    fun saveFile(name: String, bytes: ByteArray): Boolean {
        if (!validFileName(name) || bytes.isEmpty() || bytes.size > MAX_FILE_BYTES) return false
        val target = resolveFile(filesDir, name, createParents = true)
        val oldBytes = if (target.isFile) target.length() else 0L
        if (totalFileBytes().toLong() - oldBytes + bytes.size > MAX_FILES_BYTES) return false
        atomicWrite(target, bytes)
        return true
    }

    @Synchronized
    fun listFiles(): List<Pair<String, Int>> =
        walkFiles(filesDir).map { file ->
            filesDir.toPath().relativize(file.toPath()).toString().replace(File.separatorChar, '/').let { it to file.length().toInt() }
        }.sortedBy { it.first }

    @Synchronized
    fun totalFileBytes(): Int = walkFiles(filesDir).sumOf { it.length() }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    @Synchronized
    fun freeFileBytes(): Int = (MAX_FILES_BYTES - totalFileBytes()).coerceAtLeast(0)

    @Synchronized
    fun readFile(name: String): ByteArray? {
        if (!validFileName(name)) return null
        val file = resolveFile(filesDir, name, createParents = false)
        return if (file.isFile) try { file.readBytes() } catch (_: Exception) { null } else null
    }

    @Synchronized
    fun removeFile(name: String): Boolean {
        if (!validFileName(name)) return false
        val file = resolveFile(filesDir, name, createParents = false)
        val removed = file.isFile && file.delete()
        if (removed) pruneEmptyParents(file.parentFile, filesDir)
        return removed
    }

    fun validFileName(name: String): Boolean =
        name.length in 1..128 && name.split('/').all { part ->
            part.isNotEmpty() && part != "." && part != ".." &&
                part.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' || it == '_' }
        }

    @Synchronized
    fun hasFile(name: String): Boolean {
        if (!validFileName(name)) return false
        return resolveFile(filesDir, name, createParents = false).isFile
    }

    /** The app's private state folder: state_save/state_load land here when offline. */
    fun stateDir(appId: String): File {
        if (!GadgetValidator.validId(appId)) throw StoreException("invalid app id for state storage")
        val target = File(dir, "state/$appId")
        if (!target.exists() && !target.mkdirs()) throw StoreException("could not create app state directory")
        if (!target.isDirectory || Files.isSymbolicLink(target.toPath())) throw StoreException("app state directory is invalid")
        return target
    }

    @Synchronized
    fun saveState(appId: String, name: String, data: ByteArray): Boolean {
        if (data.size > MAX_STATE_BYTES) return false
        if (!validStateName(name)) return false
        val dir = stateDir(appId)
        val target = resolveFile(dir, name, createParents = false)
        val oldBytes = if (target.isFile) target.length() else 0L
        val total = dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() }
            ?: throw StoreException("could not inspect app state storage")
        if (total - oldBytes + data.size > MAX_STATE_BYTES) return false
        atomicWrite(target, data)
        return true
    }

    @Synchronized
    fun loadState(appId: String, name: String): ByteArray? {
        if (!validStateName(name)) return null
        val file = resolveFile(stateDir(appId), name, createParents = false)
        return if (file.isFile) try { file.readBytes() } catch (_: Exception) { null } else null
    }

    private fun writeCatalog(entries: List<CatalogEntry>) {
        val json = JSONObject().put("apps", JSONArray().apply { entries.forEach { put(it.toJson()) } })
        atomicWrite(catalogFile, json.toString().toByteArray(Charsets.UTF_8))
    }

    /** Write whole, then rename: a crash never leaves a half-written file under the real name. */
    private fun atomicWrite(target: File, bytes: ByteArray) {
        val temp = File(target.parentFile, target.name + ".tmp-" + System.nanoTime())
        try {
            FileOutputStream(temp).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: Exception) {
            temp.delete()
            throw StoreException("could not atomically save ${target.name}", error)
        }
    }

    private fun validStateName(name: String): Boolean =
        name.length in 1..GadgetApi.V1_3.limits.nameChars && name != "." && name != ".." &&
            name.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' || it == '.' }

    private fun resolveFile(base: File, name: String, createParents: Boolean): File {
        var current = base
        val parts = name.split('/')
        for (part in parts.dropLast(1)) {
            current = File(current, part)
            if (!current.exists() && createParents && !current.mkdirs()) throw StoreException("could not create gadget file directory")
            if (current.exists() && (!current.isDirectory || Files.isSymbolicLink(current.toPath()))) {
                throw StoreException("gadget file path is not a safe directory")
            }
        }
        val result = File(current, parts.last())
        if (result.exists() && Files.isSymbolicLink(result.toPath())) throw StoreException("gadget file path is not a regular file")
        return result
    }

    private fun walkFiles(directory: File): List<File> {
        val children = directory.listFiles() ?: throw StoreException("could not list gadget files")
        val result = ArrayList<File>()
        for (child in children) {
            if (Files.isSymbolicLink(child.toPath())) throw StoreException("gadget storage contains an unsafe symbolic link")
            if (child.isDirectory) result.addAll(walkFiles(child))
            else if (child.isFile && !child.name.contains(".tmp-")) result.add(child)
        }
        return result
    }

    private fun pruneEmptyParents(start: File?, boundary: File) {
        var current = start
        while (current != null && current != boundary && current.isDirectory && current.list()?.isEmpty() == true) {
            if (!current.delete()) break
            current = current.parentFile
        }
    }

    private fun sha256Of(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
