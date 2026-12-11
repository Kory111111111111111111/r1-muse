package dev.cameronpak.muser1.gadgetapps

import org.json.JSONArray
import org.json.JSONObject

/**
 * Validates a gadget app module before it runs: the envelope manifest, the API version, the
 * name, its requires/uses against this gadget, and structural checks the upstream gadget makes
 * (only `gadget` imports, known names and signatures, on_start exported, no start entry point,
 * within the size limit). Rejects before any host callback can run.
 */
internal object GadgetValidator {

    /** The board this gadget offers to apps, used to check manifest `requires`. */
    data class Board(
        val width: Int,
        val height: Int,
        val round: Boolean = false,
        val touch: Boolean = true,
        val buttons: Set<Int> = setOf(Gadget.BUTTON_PRIMARY),
        val knob: Boolean = false,
    ) {
        val hasSecondary get() = Gadget.BUTTON_SECONDARY in buttons
        val hasNav get() = buttons.any { it in setOf(Gadget.BUTTON_UP, Gadget.BUTTON_DOWN, Gadget.BUTTON_ENTER, Gadget.BUTTON_BACK) } || knob
    }

    fun supported(api: String, manifest: GadgetManifest, apiVersion: String): Boolean {
        val parts = api.split('.').mapNotNull { it.toIntOrNull() }
        val host = apiVersion.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size != 2 || host.size != 2) return false
        // Same major, and the host serves at least the minor version the app was written for.
        return parts[0] == host[0] && parts[1] <= host[1]
    }

    /** @return the validated manifest, or a [Refusal] describing why the gadget refuses it. */
    fun validate(
        module: ByteArray,
        api: GadgetApi = GadgetApi.V1_3,
        board: Board,
        env: GadgetManifest? = null,
        overrides: JSONObject? = null,
    ): Result {
        val manifest = env ?: run {
            val raw = try { WasmEnvelope.manifest(module) } catch (error: IllegalArgumentException) {
                return Result.Error(Refusal.Invalid("bad module envelope: ${error.message}"))
            } ?: return Result.Error(Refusal.Manifest("no manifest: the gadget.manifest custom section is missing"))
            val parsed = parseManifest(raw) ?: return Result.Error(Refusal.Manifest("manifest is not valid JSON"))
            parsed
        }
        if (!supported(manifest.api, manifest, api.version)) {
            return Result.Error(Refusal.Manifest("manifest api ${manifest.api} is not supported; this gadget serves ${api.version}"))
        }
        val nameError = validateName(manifest.name, api.limits.nameChars)
        if (nameError != null) return Result.Error(Refusal.Manifest(nameError))
        for (required in manifest.requires) {
            if (required in api.permissions) continue
            val featureError = checkFeature(required, board)
            if (featureError != null) return Result.Error(Refusal.Manifest("requires missing feature: $required"))
        }
        for (used in manifest.uses) {
            if (used in api.permissions) continue
            if (checkFeature(used, board) == null) continue
            return Result.Error(Refusal.Manifest("uses unknown feature or permission: $used"))
        }
        // Structural checks over the whole module: imports, exports, entry points, size.
        if (module.size > api.limits.moduleBytes) {
            return Result.Error(Refusal.Fetch("module is ${module.size} bytes; the limit is ${api.limits.moduleBytes}"))
        }
        val structure = ModuleStructure.inspect(module, api) ?: return Result.Error(Refusal.Invalid("not a valid WebAssembly module"))
        if (structure.hasStartSection) {
            return Result.Error(Refusal.Invalid("a start section is not allowed; the gadget calls on_start itself"))
        }
        if ("on_start" !in structure.exports) {
            return Result.Error(Refusal.Invalid("on_start is not exported"))
        }
        for (export in structure.exports) {
            if (export !in setOf("on_start", "on_event", "on_frame", "on_stop") && export.startsWith("_")) {
                return Result.Error(Refusal.Invalid("unexpected export $export; apps export only on_start, on_event, on_frame and on_stop"))
            }
        }
        if (structure.foreignModules.isNotEmpty()) {
            return Result.Error(Refusal.Invalid("imports from module \"${structure.foreignModules[0]}\"; apps import only from \"gadget\""))
        }
        for ((name, error) in structure.importErrors) {
            return Result.Error(Refusal.Invalid("import $name: $error"))
        }
        return Result.Ok(manifest, structure)
    }

    /** Parse the manifest JSON with the charset and size rules the gadget applies. */
    fun parseManifest(raw: ByteArray): GadgetManifest? = parseManifest(raw.toString(Charsets.UTF_8))

    fun parseManifest(raw: String): GadgetManifest? {
        if (raw.length > 2048) return null
        return try {
            val json = JSONObject(raw)
            GadgetManifest(
                api = json.optString("api"),
                name = json.optString("name"),
                title = json.optString("title", json.optString("name")),
                icon = json.optString("icon"),
                color = json.optString("color"),
                requires = json.optJSONArray("requires")?.toStringList() ?: emptyList(),
                uses = json.optJSONArray("uses")?.toStringList() ?: emptyList(),
            )
        } catch (_: Exception) { null }
    }

    /** The app id: 1 to 31 of a-z, 0-9, '-' and '_'. */
    fun validId(id: String) = id.length in 1..31 && id.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }

    private fun validateName(name: String, maxChars: Int): String? {
        if (!validId(name)) return "name must be 1-31 of a-z, 0-9, '-' and '_'"
        if (name.length > maxChars) return "name longer than $maxChars characters"
        return null
    }

    /** Null when the feature exists on this board, else a reason. */
    private fun checkFeature(feature: String, board: Board): String? = when (feature) {
        "touch" -> if (board.touch) null else "no touch screen"
        "round" -> if (board.round) null else "the screen is not round"
        "rect" -> if (!board.round) null else "the screen is not rectangular"
        "buttons2" -> if (board.hasSecondary) null else "no second button"
        "nav" -> if (board.hasNav) null else "no navigation keys or knob"
        else -> "unknown feature"
    }

    private fun JSONArray.toStringList(): List<String> {
        val out = ArrayList<String>(length())
        for (i in 0 until length()) out.add(optString(i))
        return out
    }

    sealed class Result {
        data class Ok(val manifest: GadgetManifest, val structure: ModuleStructure) : Result()
        data class Error(val refusal: Refusal) : Result()
    }
}

/** Static facts about a parsed module, gathered before anything runs. */
internal class ModuleStructure private constructor(
    val exports: Set<String>,
    val hasMemory: Boolean,
    val hasStartSection: Boolean,
    val foreignModules: List<String>,
    val importErrors: Map<String, String>,
    val declaredMemoryPages: Int,
    val memoryMaxPages: Int,
) {
    companion object {
        /** Pages per linear memory page (64 KiB); the budget bounds the app's whole footprint. */
        const val WASM_PAGE = 65536

        /**
         * Parses the module and checks every function import against the pinned API's
         * signatures. Null when the bytes are not a WebAssembly module at all.
         */
        fun inspect(module: ByteArray, api: GadgetApi): ModuleStructure? {
            return try {
                val parsed = ChicoryBridge.parse(module)
                val foreign = LinkedHashSet<String>()
                val errors = LinkedHashMap<String, String>()
                val section = parsed.importSection()
                for (i in 0 until section.importCount()) {
                    val imported = section.getImport(i)
                    val moduleName = imported.module()
                    val name = imported.name()
                    if (moduleName != "gadget") { foreign.add(moduleName); continue }
                    if (imported !is com.dylibso.chicory.wasm.types.FunctionImport) {
                        errors[name] = "only function imports are supported"
                        continue
                    }
                    val typeIndex = imported.typeIndex()
                    val expected = api.parseSignature(name)
                    if (expected == null) { errors[name] = "not in this gadget's API"; continue }
                    val actual = ChicoryBridge.signature(parsed, typeIndex) ?: run {
                        errors[name] = "unknown type index $typeIndex"; continue
                    }
                    if (!ChicoryBridge.signaturesMatch(expected, actual)) {
                        errors[name] = "signature mismatch; the gadget declares ${api.functions[name]}"
                    }
                }
                val memory = ChicoryBridge.memoryLimits(parsed)
                ModuleStructure(
                    exports = ChicoryBridge.exportNames(parsed),
                    hasMemory = memory != null,
                    hasStartSection = ChicoryBridge.hasStartSection(parsed),
                    foreignModules = foreign.toList(),
                    importErrors = errors,
                    declaredMemoryPages = memory?.first ?: 0,
                    memoryMaxPages = memory?.second ?: 0,
                )
            } catch (_: Exception) { null }
        }
    }
}

/** The thin seam over the WebAssembly parser, so JVM tests and the Android runtime share one path. */
internal object ChicoryBridge {
    fun parse(module: ByteArray): com.dylibso.chicory.wasm.WasmModule =
        com.dylibso.chicory.wasm.Parser.parse(module)

    /** The function type at [typeIndex] as wasm letters: params and result ("ii" to "i"). */
    fun signature(module: com.dylibso.chicory.wasm.WasmModule, typeIndex: Int): Pair<CharArray, CharArray>? {
        val types = module.typeSection().types()
        if (typeIndex < 0 || typeIndex >= types.size) return null
        val type = types[typeIndex]
        fun letters(values: List<com.dylibso.chicory.wasm.types.ValType>): CharArray = CharArray(values.size) { i ->
            val v = values[i]
            when {
                v == com.dylibso.chicory.wasm.types.ValType.I32 -> 'i'
                v == com.dylibso.chicory.wasm.types.ValType.I64 -> 'I'
                v == com.dylibso.chicory.wasm.types.ValType.F32 -> 'f'
                v == com.dylibso.chicory.wasm.types.ValType.F64 -> 'F'
                else -> 'r' // any reference type; the pinned API has none, so this never matches
            }
        }
        return letters(type.params()) to letters(type.returns())
    }

    /**
     * WAMR-style letters against parser letters. The API's '$' (NUL-terminated string) and '*'
     * (buffer) parameters are plain i32 pointers at the binary level, as the fixture's clang
     * output shows; '~' (buffer length) is an i32 too. 'v' (no result) matches an empty return.
     */
    fun signaturesMatch(expected: Pair<CharArray, Char>, actual: Pair<CharArray, CharArray>): Boolean {
        val (expectedParams, expectedResult) = expected
        val (actualParams, actualResults) = actual
        if (expectedParams.size != actualParams.size) return false
        for (i in expectedParams.indices) {
            val want = expectedParams[i]
            val got = actualParams[i]
            val ok = when (want) {
                '$', '*', '~' -> got == 'i' // pointers and lengths are i32 in the C ABI
                else -> want == got
            }
            if (!ok) return false
        }
        val expectedResults = if (expectedResult == 'v') CharArray(0) else charArrayOf(expectedResult)
        if (expectedResults.size != actualResults.size) return false
        for (i in expectedResults.indices) if (expectedResults[i] != actualResults[i]) return false
        return true
    }

    /**
     * The host functions the gadget registers: one per advertised API function, with the exact
     * Wasm type the API declares, so a module built against the SDK links unchanged. The API's
     * '$', '*' and '~' parameters are i32, and 'v' is no result at all (not an i32).
     */
    fun hostFunctions(
        api: GadgetApi,
        handler: (String) -> com.dylibso.chicory.runtime.WasmFunctionHandle,
    ): List<com.dylibso.chicory.runtime.HostFunction> = api.functions.mapNotNull { (name, _) ->
        val signature = api.parseSignature(name) ?: return@mapNotNull null
        com.dylibso.chicory.runtime.HostFunction("gadget", name, importType(signature), handler(name))
    }

    /** The Wasm function type for one WAMR signature. */
    fun importType(signature: Pair<CharArray, Char>): com.dylibso.chicory.wasm.types.FunctionType {
        val (params, result) = signature
        return com.dylibso.chicory.wasm.types.FunctionType.of(
            params.map(::valType),
            if (result == 'v') emptyList() else listOf(valType(result)),
        )
    }

    private fun valType(letter: Char): com.dylibso.chicory.wasm.types.ValType =
        when (letter) {
            'I' -> com.dylibso.chicory.wasm.types.ValType.I64
            'f' -> com.dylibso.chicory.wasm.types.ValType.F32
            'F' -> com.dylibso.chicory.wasm.types.ValType.F64
            else -> com.dylibso.chicory.wasm.types.ValType.I32
        }

    fun exportNames(module: com.dylibso.chicory.wasm.WasmModule): Set<String> =
        module.exportSection().let { section ->
            buildSet {
                for (i in 0 until section.exportCount()) add(section.getExport(i).name())
            }
        }

    fun hasStartSection(module: com.dylibso.chicory.wasm.WasmModule): Boolean = module.startSection().isPresent
    /** (initial, max) memory pages from the module's own memory section, else null. */
    fun memoryLimits(module: com.dylibso.chicory.wasm.WasmModule): Pair<Int, Int>? {
        val section = module.memorySection().orElse(null)
            ?: return null
        if (section.memoryCount() == 0) return null
        val limits = section.getMemory(0).limits()
        val max = limits.maximumPages().let { if (it < 0 || it > 0xFFFF) 0xFFFF else it }
        return limits.initialPages() to max
    }
}
