package dev.cameronpak.muser1

/** One physical press owns its hold, release, and cancellation, even across unlock. */
internal class SideButtonGesture {
    enum class Action { NONE, LOCK, HOLD, FINISH, CANCEL, INTERRUPT }

    var downTime: Long? = null
        private set
    private var holdAllowed = false
    private var holdHandled = false
    private var holdDelivered = false
    private var playbackPress = false
    val canAdjustVolume get() = downTime != null && holdAllowed

    fun down(time: Long, canHold: Boolean, preservePlayback: Boolean = false): Action {
        if (downTime == time) return Action.NONE
        val previous = cancel()
        downTime = time
        holdAllowed = canHold
        playbackPress = preservePlayback
        return previous
    }

    fun hold(now: Long, canHold: Boolean): Action {
        val start = downTime ?: return Action.NONE
        if (holdHandled || now - start < HOLD_MS) return Action.NONE
        holdHandled = true
        holdDelivered = holdAllowed && canHold
        return if (holdDelivered) Action.HOLD else Action.NONE
    }

    fun wheel(): Action {
        if (downTime == null || !holdAllowed) return Action.NONE
        val action = if (holdDelivered) Action.CANCEL else Action.NONE
        holdHandled = true
        holdDelivered = false
        return action
    }

    fun up(start: Long, now: Long, canceled: Boolean): Action {
        if (downTime != start) return Action.NONE
        val action = when {
            canceled -> if (holdDelivered) Action.CANCEL else Action.NONE
            holdDelivered -> Action.FINISH
            !holdHandled && now - start in 0 until HOLD_MS -> if (playbackPress) Action.INTERRUPT else Action.LOCK
            else -> Action.NONE // A hold whose timer was delayed must never become a lock tap.
        }
        cancel()
        return action
    }

    fun cancel(): Action {
        val action = if (holdDelivered) Action.CANCEL else Action.NONE
        downTime = null
        holdAllowed = false
        holdHandled = false
        holdDelivered = false
        playbackPress = false
        return action
    }

    companion object { const val HOLD_MS = 300L }
}

/** Coordinates single-tap delay vs double-tap without changing single-press gesture invariants. */
internal class SideButtonMultiPress {
    enum class Outcome { RUN_NOW, DELAY_LOCK, DOUBLE_TAP, IGNORE }

    var pendingLockAt: Long? = null
        private set
    private var awaitingSecondUp = false

    /** Call on ACTION_DOWN before gesture.down. Returns true when an expired single-tap lock should flush first. */
    fun onDown(now: Long, enabled: Boolean): Boolean {
        val pending = pendingLockAt
        if (pending != null && enabled && now - pending in 0..DOUBLE_TAP_MS) {
            pendingLockAt = null
            awaitingSecondUp = true
            return false
        }
        val expired = pending != null
        pendingLockAt = null
        awaitingSecondUp = false
        return expired
    }

    fun onAction(action: SideButtonGesture.Action, now: Long, enabled: Boolean): Outcome = when (action) {
        SideButtonGesture.Action.LOCK -> when {
            !enabled -> { reset(); Outcome.RUN_NOW }
            awaitingSecondUp -> { reset(); Outcome.DOUBLE_TAP }
            else -> { pendingLockAt = now; Outcome.DELAY_LOCK }
        }
        SideButtonGesture.Action.HOLD,
        SideButtonGesture.Action.CANCEL,
        SideButtonGesture.Action.FINISH,
        SideButtonGesture.Action.INTERRUPT -> { reset(); Outcome.IGNORE }
        SideButtonGesture.Action.NONE -> {
            if (awaitingSecondUp) reset()
            Outcome.IGNORE
        }
    }

    fun onTimeout(now: Long): Boolean {
        val pending = pendingLockAt ?: return false
        if (now - pending < DOUBLE_TAP_MS) return false
        pendingLockAt = null
        return true
    }

    fun reset() {
        pendingLockAt = null
        awaitingSecondUp = false
    }

    companion object { const val DOUBLE_TAP_MS = 280L }
}
