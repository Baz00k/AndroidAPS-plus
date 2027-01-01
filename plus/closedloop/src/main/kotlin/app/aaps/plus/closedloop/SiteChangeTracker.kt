package app.aaps.plus.closedloop

internal class SiteChangeTracker(
    private val lookbackMs: Long = DEFAULT_LOOKBACK_MS
) {

    private var initialized: Boolean = false
    private var lastHandledMs: Long = Long.MIN_VALUE

    fun reset() {
        initialized = false
        lastHandledMs = Long.MIN_VALUE
    }

    fun observe(latestSiteChangeMs: Long?, nowMs: Long): Boolean {
        if (!initialized) {
            initialized = true
            lastHandledMs = latestSiteChangeMs ?: Long.MIN_VALUE
            return false
        }
        val lookbackStartMs = nowMs - lookbackMs
        if (latestSiteChangeMs == null) {
            if (lastHandledMs > lookbackStartMs) {
                lastHandledMs = lookbackStartMs
            }
            return false
        }
        if (latestSiteChangeMs < lastHandledMs) {
            lastHandledMs = latestSiteChangeMs
            return false
        }
        if (latestSiteChangeMs > lastHandledMs) {
            lastHandledMs = latestSiteChangeMs
            return true
        }
        return false
    }

    companion object {

        const val DEFAULT_LOOKBACK_MS: Long = 600L * 60_000L
    }
}
