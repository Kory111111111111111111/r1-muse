package dev.cameronpak.muser1.pairing

import java.util.concurrent.TimeUnit

/**
 * Decides whether the Phone Link should trigger OS-level Bluetooth bonding after Token Proof.
 *
 * When `bluetooth.core.gap.le.privacy.enabled=false` is active, the R1 advertises a static public
 * BLE address like ESP32/Zephyr Muse Gadgets, so both iOS and Android reconnect natively without an
 * OS bond (avoiding Android 14 <-> iOS CTKD and SMP_RSP_TIMEOUT bugs). Where the address rotates, the
 * R1 bonds unless the owner turned the setting off, which an iPhone needs.
 */
internal object PhoneLinkBondPolicy {
    const val LE_PRIVACY_PROP = "bluetooth.core.gap.le.privacy.enabled"

    fun isStaticPublicAddress(readProp: (String) -> String? = ::readSystemProperty): Boolean =
        readProp(LE_PRIVACY_PROP)?.trim()?.equals("false", ignoreCase = true) == true

    fun shouldAutoBond(staticPublicAddress: Boolean, androidRpaBondingEnabled: Boolean): Boolean =
        !staticPublicAddress && androidRpaBondingEnabled

    internal fun readSystemProperty(name: String): String? {
        try {
            val clazz = Class.forName("android.os.SystemProperties")
            val value = clazz.getMethod("get", String::class.java, String::class.java)
                .invoke(null, name, "") as? String
            val trimmed = value?.trim()
            if (!trimmed.isNullOrEmpty()) return trimmed
        } catch (_: Exception) {
        }
        return try {
            val process = ProcessBuilder("getprop", name).redirectErrorStream(true).start()
            val finished = process.waitFor(500, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                return null
            }
            process.inputStream.bufferedReader().use { it.readText().trim() }.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }
}
