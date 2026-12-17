package dev.cameronpak.muser1.pairing

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ProvisioningModeTest {
    @Test fun omittedEmptyAndMixedWifiFieldsAllowOfflineSetup() {
        listOf("{}", """{"ssid":""}""", """{"password":""}""", """{"ssid":"","password":""}""").forEach {
            assertEquals(ProvisioningMode.TOKEN_ONLY, ProvisioningMode.select(JSONObject(it), true))
        }
    }

    @Test fun unsupportedWifiFieldTypesDoNotSelectOfflineSetup() {
        listOf("""{"ssid":null}""", """{"password":true}""", """{"ssid":"","password":"test"}""").forEach {
            assertEquals(ProvisioningMode.INVALID_WIFI, ProvisioningMode.select(JSONObject(it), true))
        }
    }

    @Test fun namedNetworkAndLegacyProfileUseTheExistingConnection() {
        assertEquals(ProvisioningMode.CURRENT_CONNECTION, ProvisioningMode.select(JSONObject(), false))
        assertEquals(ProvisioningMode.CURRENT_CONNECTION, ProvisioningMode.select(JSONObject().put("ssid", "Current connection"), true))
    }

    @Test fun tokenProofKeyMatchesUpstreamVector() {
        val key = PairingCrypto.tokenProofKey("mga_test_access_0123456789abcdef", "homelink-1a2b3c")
        assertEquals("7c9c28d12e5dc82cc662be493e7bed30e723ce4e10a46550980d707033eadcb0",
            key.joinToString("") { "%02x".format(it.toInt() and 0xff) })
    }
}
