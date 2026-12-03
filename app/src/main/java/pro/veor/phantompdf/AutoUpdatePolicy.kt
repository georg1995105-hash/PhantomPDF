package pro.veor.phantompdf

/** Per-activity update polling policy. Never suppress a new session with stale wall-clock preferences. */
internal class AutoUpdatePolicy {
    private var lastAttemptMs: Long? = null
    private var lastOfferedCode: Long? = null

    fun shouldCheck(nowMs: Long): Boolean {
        val previous = lastAttemptMs ?: return true
        return nowMs - previous >= FOREGROUND_MIN_INTERVAL_MS
    }

    fun recordAttempt(nowMs: Long) { lastAttemptMs = nowMs }

    /** Announce each version once in a session; a later version is offered even if one was dismissed. */
    fun recordOffer(code: Long?): Boolean {
        if (code == null || code == lastOfferedCode) return false
        lastOfferedCode = code
        return true
    }

    companion object {
        const val FOREGROUND_MIN_INTERVAL_MS = 30_000L
        const val POLL_INTERVAL_MS = 5 * 60_000L
    }
}
