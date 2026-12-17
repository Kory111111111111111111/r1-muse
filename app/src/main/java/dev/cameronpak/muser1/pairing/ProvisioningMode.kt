package dev.cameronpak.muser1.pairing

import org.json.JSONObject

internal enum class ProvisioningMode {
    CURRENT_CONNECTION,
    TOKEN_ONLY,
    INVALID_WIFI;

    companion object {
        fun select(command: JSONObject, allowTokenOnly: Boolean): ProvisioningMode {
            if (!allowTokenOnly) return CURRENT_CONNECTION
            val ssid = if (command.has("ssid")) command.opt("ssid") else ""
            val password = if (command.has("password")) command.opt("password") else ""
            return when {
                ssid !is String || password !is String -> INVALID_WIFI
                ssid.isNotEmpty() -> CURRENT_CONNECTION
                password.isEmpty() -> TOKEN_ONLY
                else -> INVALID_WIFI
            }
        }
    }
}
