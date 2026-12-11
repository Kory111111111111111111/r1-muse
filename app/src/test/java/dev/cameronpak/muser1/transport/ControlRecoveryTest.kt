package dev.cameronpak.muser1.transport

import dev.cameronpak.muser1.DeviceCredentials
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ControlRecoveryTest {
    @Test fun controlFailuresCloseTheConnectionForTheExistingReconnectPath() {
        val rejected = """{"id":"registration","error":"rejected"}""".toByteArray()
        val framed = ByteBuffer.allocate(4 + rejected.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(rejected.size).put(rejected).array()
        val cases = listOf(
            Reset(1, "reset") to "gadget_control_reset",
            ApplicationResponse(503, emptyList(), byteArrayOf(), false) to "gadget_control_http_503",
            BodyChunk(byteArrayOf(), true) to "gadget_control_ended",
            BodyChunk(byteArrayOf(-1, -1, -1, -1), false) to "gadget_control_bad_length",
            BodyChunk(framed, false) to "gadget_register_rejected"
        )
        for ((frame, expected) in cases) {
            val statuses = mutableListOf<String>()
            val diagnostics = mutableListOf<String>()
            val connection = MuseConnection(DeviceCredentials("device", "access", "refresh"), null,
                {}, { statuses.add(it) }, { _, _, _ -> }, onDiagnostic = { diagnostics.add(it) },
                refreshDeviceId = "node")
            fun field(name: String) = MuseConnection::class.java.getDeclaredField(name).apply { isAccessible = true }
            field("controlId").setLong(connection, 1L)
            field("registerId").set(connection, "registration")
            MuseConnection::class.java.getDeclaredMethod("handleControl", ServiceValue::class.java)
                .apply { isAccessible = true }.invoke(connection, frame)
            assertEquals(expected, diagnostics.single())
            assertTrue(field("closed").getBoolean(connection))
            assertFalse(connection.registered)
            assertTrue(statuses.contains("Connection lost"))
        }
    }
}
