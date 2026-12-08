package dev.cameronpak.muser1.gadgetapps

/** Bounded envelope inspection only; a runtime must still validate the complete module. */
internal object WasmEnvelope {
    const val MAX_BYTES = 256 * 1024
    private val magic = byteArrayOf(0, 0x61, 0x73, 0x6d, 1, 0, 0, 0)

    fun manifest(module: ByteArray): ByteArray? {
        require(module.size in magic.size..MAX_BYTES && module.copyOfRange(0, 8).contentEquals(magic)) {
            "Invalid WebAssembly header or size"
        }
        var position = magic.size
        var manifest: ByteArray? = null
        while (position < module.size) {
            val section = module[position++].toInt() and 0xff
            val (length, start) = readLength(module, position, module.size)
            require(length <= module.size - start) { "Truncated WebAssembly section" }
            val end = start + length
            if (section == 0) {
                val (nameLength, nameStart) = readLength(module, start, end)
                require(nameLength <= end - nameStart) { "Truncated custom section name" }
                val nameEnd = nameStart + nameLength
                val name = module.copyOfRange(nameStart, nameEnd).toString(Charsets.UTF_8)
                if (name == "gadget.manifest") {
                    require(manifest == null) { "Duplicate gadget manifest" }
                    manifest = module.copyOfRange(nameEnd, end)
                }
            }
            position = end
        }
        return manifest
    }

    private fun readLength(bytes: ByteArray, offset: Int, end: Int): Pair<Int, Int> {
        var value = 0L
        var position = offset
        repeat(5) { index ->
            require(position < end) { "Truncated WebAssembly length" }
            val byte = bytes[position++].toInt() and 0xff
            value = value or ((byte and 0x7f).toLong() shl (index * 7))
            require(value <= Int.MAX_VALUE) { "WebAssembly length too large" }
            if (byte and 0x80 == 0) return value.toInt() to position
        }
        throw IllegalArgumentException("Invalid WebAssembly length")
    }
}
