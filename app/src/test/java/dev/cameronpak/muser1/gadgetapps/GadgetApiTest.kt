package dev.cameronpak.muser1.gadgetapps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pinned API's catalog: signatures, limits and constants match the upstream revision. */
class GadgetApiTest {
    @Test fun `the examples' imports are all in the catalog with the right signatures`() {
        val api = GadgetApi.V1_3
        for (name in listOf("sys_info", "sys_log", "sys_timer", "ui_create", "ui_set", "ui_set_text",
            "ui_align", "ui_style", "sys_frame_rate", "sys_keep_awake", "sys_millis", "ui_on",
            "ui_animate", "ui_animate_stop")) {
            assertNotNull("$name missing", api.functions[name])
        }
        assertEquals("(iii)i", api.functions["sys_timer"])
        assertEquals("(iiiii)i", api.functions["ui_animate"])
        assertEquals("($)", api.functions["sys_log"])
        assertEquals("(ii*~)i", api.functions["ui_get_text"])
    }

    @Test fun `signature parsing separates params and result`() {
        val api = GadgetApi.V1_3
        val (params, result) = checkNotNull(api.parseSignature("ui_set_text"))
        assertEquals(3, params.size); assertEquals('$', params[2])
        val (setValueParams, setValueResult) = checkNotNull(api.parseSignature("ui_set"))
        assertEquals(3, setValueParams.size); assertEquals('i', setValueParams[2]); assertEquals('i', setValueResult)
        val (logParams, logResult) = checkNotNull(api.parseSignature("sys_log"))
        assertEquals(1, logParams.size); assertEquals('$', logParams[0]); assertEquals('v', logResult)
        val (exitParams, exitResult) = checkNotNull(api.parseSignature("sys_exit"))
        assertEquals(0, exitParams.size); assertEquals('v', exitResult)
        assertNull(api.parseSignature("not_a_function"))
    }

    @Test fun `limits match the pinned revision`() {
        val limits = GadgetApi.V1_3.limits
        assertEquals(262144, limits.moduleBytes)
        assertEquals(2 * 1024 * 1024, limits.budgetBytes)
        assertEquals(4_000_000L, limits.instructions)
        assertEquals(16_000_000L, limits.instructionsStart)
        assertEquals(8, limits.timers)
        assertEquals(24, limits.maxApps)
    }

    @Test fun `capabilities json carries the function table`() {
        val json = org.json.JSONObject(GadgetApi.V1_3.capabilitiesJson())
        assertEquals("1.3", json.getString("api"))
        assertEquals("(iii)i", json.getJSONObject("functions").getString("sys_timer"))
        assertEquals(4000000, json.getJSONObject("limits").getLong("instructions"))
        assertEquals(24, json.getJSONObject("limits").getInt("max_apps"))
        assertTrue(json.getJSONObject("events").has("TOUCH_DOWN"))
        assertTrue(json.getJSONObject("widgets").has("label"))
        assertTrue(json.getJSONObject("props").has("text"))
        assertTrue(json.getJSONObject("constants").has("STOP_USER"))
        assertTrue("R1 navigation input is forwarded", "nav" in GadgetApi.V1_3.features)
        assertFalse("unsupported functions must not be advertised", json.getJSONObject("functions").has("ui_grid"))
        assertFalse("device APIs are not implemented", json.getJSONObject("functions").has("dev_read"))
        assertFalse("the talk button remains reserved for Muse", json.getJSONObject("functions").has("muse_talk_key"))
    }

    @Test fun `manifest icons and colors are the documented sets`() {
        assertTrue("smile" in GadgetApi.V1_3.icons)
        assertTrue("timer" in GadgetApi.V1_3.icons)
        assertTrue("mint" in GadgetApi.V1_3.colors)
        assertEquals(12, GadgetApi.V1_3.colors.size)
    }
}
