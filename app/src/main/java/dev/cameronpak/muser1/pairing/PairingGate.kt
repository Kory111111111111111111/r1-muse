package dev.cameronpak.muser1.pairing

/**
 * Confirms each BLE peer on the r1 screen before pairing.
 *
 * The protocol fixes `pairing_auth` to "none", so the tap on the screen is the only trust check
 * before the SDK token or account credentials go out. An approved address stays approved for
 * reconnects in the same window; another address, a refusal or a closed window clears it. Callbacks
 * from disconnected sessions are dropped.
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

    /** Null when the peer is already approved in this window, otherwise a token for [resolve]. */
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
