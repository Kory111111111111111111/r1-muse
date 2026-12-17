package dev.cameronpak.muser1

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Tokens live in app-private, non-backed-up storage, encrypted by Android Keystore. */
class CredentialStore(private val context: Context) {
    private val state = AtomicFile(File(context.noBackupFilesDir, "credentials.enc"))
    private val preferences = context.getSharedPreferences("identity", Context.MODE_PRIVATE)
    val identity: DeviceIdentity by lazy {
        var mac = preferences.getString("mac", null)
        if (mac == null) {
            val bytes = ByteArray(6).also(SecureRandom()::nextBytes)
            bytes[0] = ((bytes[0].toInt() or 2) and 0xfe).toByte()
            mac = bytes.joinToString(":") { "%02x".format(it.toInt() and 255) }
            check(preferences.edit().putString("mac", mac).commit())
        }
        DeviceIdentity(mac!!)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("muse-r1", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("muse-r1", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    @Synchronized private fun read(): JSONObject {
        if (!state.baseFile.exists()) return JSONObject()
        val bytes = state.readFully()
        require(bytes.size >= 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        return JSONObject(String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8))
    }

    @Synchronized private fun write(value: JSONObject) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val output = state.startWrite()
        try {
            output.write(cipher.iv + cipher.doFinal(value.toString().toByteArray(Charsets.UTF_8)))
            state.finishWrite(output)
        } catch (error: Exception) { state.failWrite(output); throw error }
    }

    /** USB provisioning input never ships in the APK. Delete the file right after import. */
    @Synchronized fun importPendingToken() {
        val pending = File(context.filesDir, "pending-sdk-token")
        if (!pending.exists()) return
        try {
            require(pending.length() in 1..16384) // check the size first, so a planted huge file cannot OOM start-up
            val token = pending.readText().trim()
            require(token.isNotBlank() && token.length <= 16384)
            write(read().put("sdk_token", token))
        } finally { pending.delete() }
    }

    @Synchronized internal fun importPendingElevenLabs() {
        val pending = File(context.filesDir, "pending-elevenlabs.json")
        if (!pending.exists()) return
        val marker = File(context.filesDir, "elevenlabs-import-ok")
        marker.delete()
        try {
            require(pending.length() in 1..32768)
            val input = JSONObject(pending.readText())
            val current = read()
            // A voice-only update reuses the key on the device. Never export it over USB.
            val apiKey = if (input.has("api_key")) input.getString("api_key").trim()
                else current.getJSONObject("elevenlabs").getString("api_key")
            val voiceId = input.getString("voice_id").trim()
            require(apiKey.isNotBlank() && apiKey.length <= 16384 && apiKey.none { it.isWhitespace() })
            require(voiceId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
            write(current.put("elevenlabs", JSONObject().put("api_key", apiKey).put("voice_id", voiceId)))
            check(elevenLabs()?.voiceId == voiceId)
            marker.writeText(voiceId)
        } finally { pending.delete() }
    }

    @Synchronized internal fun elevenLabs(): ElevenLabsConfig? {
        val value = read().optJSONObject("elevenlabs") ?: return null
        return ElevenLabsConfig(value.getString("api_key"), value.getString("voice_id"))
    }

    @Synchronized fun sdkToken(): String? = read().optString("sdk_token").takeIf { it.isNotBlank() }
    @Synchronized fun credentials(): DeviceCredentials? {
        val j = read().optJSONObject("device") ?: return null
        return DeviceCredentials(j.getString("device_id"), j.getString("access_token"), j.getString("refresh_token"),
            j.getString("api_url_v2"), j.getString("noise_host"))
    }
    /** Forget the pairing. The SDK token stays, so the owner can pair again from the phone. */
    @Synchronized fun forgetDevice() { write(read().apply { remove("device"); remove("gadget_key") }) }
    /** The Bluetooth gadget link's proof key, made at setup from the token the phone handed over. Never logged. */
    @Synchronized fun gadgetKey(): ByteArray? {
        val root = read()
        root.optString("gadget_key").takeIf { it.length == 64 }?.let { hex ->
            return try {
                hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            } catch (_: Exception) {
                null
            }
        }
        val legacyBase64 = root.optJSONObject("device")?.optString("proof_key")?.takeIf { it.isNotEmpty() }
            ?: return null
        return try {
            java.util.Base64.getUrlDecoder().decode(legacyBase64)
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized fun saveGadgetKey(value: ByteArray) { write(read().put("gadget_key", value.joinToString("") { "%02x".format(it) })) }

    @Synchronized fun saveGadget(value: DeviceCredentials, proofKey: ByteArray, tokenOnly: Boolean) {
        val device = deviceRecord(value).put("wifi_skipped", tokenOnly)
        val hexKey = proofKey.joinToString("") { "%02x".format(it) }
        write(read().put("device", device).put("gadget_key", hexKey))
    }

    @Synchronized fun tokenOnlyPaired(): Boolean = read().optJSONObject("device")?.optBoolean("wifi_skipped") == true

    @Synchronized fun save(value: DeviceCredentials) {
        val root = read()
        val device = deviceRecord(value)
        if (root.optJSONObject("device")?.optBoolean("wifi_skipped") == true) {
            device.put("wifi_skipped", true)
        }
        write(root.put("device", device))
    }

    private fun deviceRecord(value: DeviceCredentials) = JSONObject().put("device_id", value.deviceId)
        .put("access_token", value.accessToken).put("refresh_token", value.refreshToken)
        .put("api_url_v2", value.apiUrlV2).put("noise_host", value.noiseHost)
}
