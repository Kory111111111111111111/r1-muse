package dev.cameronpak.muser1

/**
 * How the link to Muse is kept while the screen is dark and the device sleeps.
 *
 * Holding the processor awake to keep the link cost about half the battery in a night. Instead nothing is
 * held: an alarm wakes the device now and then for a "beat", which sends one keep-alive, or reconnects if the
 * link has dropped. Closing the link instead is not an option: with no gadget connected the Muse machine is
 * suspended, and a gadget cannot wake it.
 */
internal object SleepLink {
    /**
     * Time between beats. Measured on an R1: the link survived ten minutes of silence every time and fifteen
     * most times, so five leaves a wide margin.
     */
    const val BEAT_MS = 5 * 60_000L
    /**
     * How long the processor is kept up for a beat on a healthy link: long enough to send. A link the server
     * closed is noticed at once, because the closing packet wakes the device; one that died silently is only
     * noticed by the socket's own ping, over a few beats.
     */
    const val BEAT_AWAKE_MS = 10_000L
    /** How long it is kept up to bring a lost link back. Not longer: the next beat tries again. */
    const val RECONNECT_AWAKE_MS = 30_000L

    data class Beat(val keepAlive: Boolean, val reconnect: Boolean, val awakeMs: Long)

    data class Lost(val retryNow: Boolean, val awakeMs: Long)

    /**
     * What to do when the link ends. [dark] is true while the device sleeps on the beat; [wasUp] is true if
     * the link was established, false if an attempt to connect failed.
     *
     * With the screen on, retry as always. In the dark, a link that was up is brought back at once. A failed
     * attempt is not retried: with Muse asleep or no network that would go on all night and keep the
     * processor awake, so the next beat makes the next attempt.
     */
    fun lost(dark: Boolean, wasUp: Boolean) = when {
        !dark -> Lost(retryNow = true, awakeMs = 0)
        wasUp -> Lost(retryNow = true, awakeMs = RECONNECT_AWAKE_MS)
        else -> Lost(retryNow = false, awakeMs = 0)
    }

    /** What to do on a beat. [connecting] is true while a connection attempt already exists. */
    fun beat(connected: Boolean, connecting: Boolean) =
        if (connected) Beat(keepAlive = true, reconnect = false, awakeMs = BEAT_AWAKE_MS)
        else Beat(keepAlive = false, reconnect = !connecting, awakeMs = RECONNECT_AWAKE_MS)
}
