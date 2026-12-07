package dev.cameronpak.muser1.pairing

/**
 * Per-window peer confirmation gate for BLE pairing.
 *
 * The BLE protocol mandates `pairing_auth = "none"`, so physical confirmation on the r1 screen is the trust
 * anchor before disclosing the SDK token or accepting account credentials. An approved address stays
 * approved for reconnects within the same pairing window; a different address, a denial, or a closed window
 * clears approval. Stale callbacks from disconnected sessions are ignored.
 */
internal class PairingGate {
    enum class Decision { STALE, ALLOWED, DENIED }

    private var approvedAddress: String? = null
    private var sessionApproved = false
    private var pendingToken = 0L
    private var pendingSession = 0L
    private var pendingAddress = ""

    fun onSessionReset() {
        sessionApproved = false
        pendingToken++
        pendingAddress = ""
    }

    fun onWindowClosed() {
        approvedAddress = null
        onSessionReset()
    }

    fun isApproved(): Boolean = sessionApproved

    /** Returns `null` when the peer is already approved in this window, else a token for [resolve]. */
    fun requireConfirm(address: String, sessionGeneration: Long): Long? {
        if (sessionApproved) return null
        if (address.isNotBlank() && address == approvedAddress) {
            sessionApproved = true
            return null
        }
        pendingToken++
        pendingSession = sessionGeneration
        pendingAddress = address
        return pendingToken
    }

    fun resolve(token: Long, sessionGeneration: Long, allowed: Boolean): Decision {
        if (token != pendingToken || sessionGeneration != pendingSession) return Decision.STALE
        pendingToken++
        return if (allowed) {
            sessionApproved = true
            if (pendingAddress.isNotBlank()) approvedAddress = pendingAddress
            pendingAddress = ""
            Decision.ALLOWED
        } else {
            approvedAddress = null
            sessionApproved = false
            pendingAddress = ""
            Decision.DENIED
        }
    }
}
