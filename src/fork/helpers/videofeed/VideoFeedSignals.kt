package desu.inugram.helpers.videofeed

import desu.inugram.helpers.InuPrefs

// entiny: last-shown timestamps for feed cooldown dedup; bounded prefs storage
object VideoFeedSignals {

    private const val PREFS_PREFIX = "videofeed_signals_"
    private const val MAX_SEEN_KEYS = 4000

    private fun prefs(account: Int) = InuPrefs.of(PREFS_PREFIX + account)

    private fun key(dialogId: Long, msgId: Int) = "$dialogId:$msgId"

    @JvmStatic
    fun lastShown(account: Int, dialogId: Long, msgId: Int): Long {
        return prefs(account).getLong("seen_" + key(dialogId, msgId), 0L)
    }

    @JvmStatic
    fun markShown(account: Int, dialogId: Long, msgId: Int) {
        val p = prefs(account)
        p.edit().putLong("seen_" + key(dialogId, msgId), System.currentTimeMillis()).apply()
        val seenCount = p.getInt("seen_count", 0) + 1
        p.edit().putInt("seen_count", seenCount).apply()
        if (seenCount > MAX_SEEN_KEYS) pruneSeen(account)
    }

    private fun pruneSeen(account: Int) {
        val p = prefs(account)
        val all = p.all
        val cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        val editor = p.edit()
        var removed = 0
        for ((k, v) in all) {
            if (k.startsWith("seen_") && v is Long && v < cutoff) {
                editor.remove(k)
                removed++
            }
        }
        editor.putInt("seen_count", (all.size - removed).coerceAtLeast(0)).apply()
    }

    fun clear(account: Int) {
        prefs(account).edit().clear().apply()
    }
}
