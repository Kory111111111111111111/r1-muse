package dev.cameronpak.muser1.pairing

import org.junit.Assert.*
import org.junit.Test

class PairingGateTest {
    @Test fun blocksUnapprovedPeerUntilConfirmedAndPersistsWithinSameWindow() {
        val gate = PairingGate()
        assertFalse(gate.isApproved())

        val token = gate.requireConfirm("AA:BB:CC:11:22:33", sessionGeneration = 1L)
        assertNotNull(token)
        assertFalse(gate.isApproved())

        assertEquals(PairingGate.Decision.ALLOWED, gate.resolve(token!!, sessionGeneration = 1L, allowed = true))
        assertTrue(gate.isApproved())

        // Disconnect + reconnect from the same address in the same window stays approved without re-prompting.
        gate.onSessionReset()
        assertFalse(gate.isApproved())
        assertNull(gate.requireConfirm("AA:BB:CC:11:22:33", sessionGeneration = 2L))
        assertTrue(gate.isApproved())
    }

    @Test fun deniesDifferentAddressOrWindowCloseAndClearsApproval() {
        val gate = PairingGate()
        val t1 = gate.requireConfirm("AA:BB:CC:11:22:33", 1L)!!
        assertEquals(PairingGate.Decision.ALLOWED, gate.resolve(t1, 1L, true))

        // Different address must prompt again.
        gate.onSessionReset()
        val t2 = gate.requireConfirm("DD:EE:FF:44:55:66", 2L)
        assertNotNull(t2)
        assertEquals(PairingGate.Decision.DENIED, gate.resolve(t2!!, 2L, false))
        assertFalse(gate.isApproved())

        // Previous address is no longer approved after denial or window close.
        assertNotNull(gate.requireConfirm("AA:BB:CC:11:22:33", 3L))
        gate.onWindowClosed()
        assertNotNull(gate.requireConfirm("AA:BB:CC:11:22:33", 4L))
    }

    @Test fun staleCallbackAfterDisconnectCannotApproveNewSession() {
        val gate = PairingGate()
        val t1 = gate.requireConfirm("11:22:33:44:55:66", sessionGeneration = 1L)!!
        gate.onSessionReset() // disconnect before user answered
        assertEquals(PairingGate.Decision.STALE, gate.resolve(t1, sessionGeneration = 1L, allowed = true))
        assertFalse(gate.isApproved())
    }
}
