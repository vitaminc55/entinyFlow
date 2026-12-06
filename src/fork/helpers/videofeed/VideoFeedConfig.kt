package desu.inugram.helpers.videofeed

import desu.inugram.helpers.InuPrefs

// entiny: persisted filters and push-mode settings for the vertical video feed
class VideoFeedConfig private constructor(val account: Int) {

    enum class Orientation(val key: String) {
        ANY("any"), PORTRAIT("portrait"), LANDSCAPE("landscape");

        companion object {
            fun byKey(key: String?) = entries.firstOrNull { it.key == key } ?: ANY
        }
    }

    enum class RankMode(val key: String) {
        RANDOM("random"), ALGORITHM("algorithm");

        companion object {
            fun byKey(key: String?) = entries.firstOrNull { it.key == key } ?: RANDOM
        }
    }

    // sourcesAll = every group and channel; otherwise only selectedDialogIds (empty = none)
    var sourcesAll = true
        private set
    var selectedDialogIds: Set<Long> = emptySet()
        private set
    var orientation = Orientation.ANY
        private set
    var minDurationSec = 0
        private set
    var maxDurationSec = 0
        private set
    var minSizeMb = 0
        private set
    var maxSizeMb = 0
        private set
    var rankMode = RankMode.RANDOM
        private set
    var cooldownMs = DEFAULT_COOLDOWN_MS
        private set
    var poolTarget = DEFAULT_POOL_TARGET
        private set
    var preloadAhead = 2
        private set
    var preloadOnMetered = false
        private set

    private val prefs get() = InuPrefs.of(PREFS_NAME + account)

    fun update(
        sourcesAll: Boolean = this.sourcesAll,
        selectedDialogIds: Set<Long> = this.selectedDialogIds,
        orientation: Orientation = this.orientation,
        minDurationSec: Int = this.minDurationSec,
        maxDurationSec: Int = this.maxDurationSec,
        minSizeMb: Int = this.minSizeMb,
        maxSizeMb: Int = this.maxSizeMb,
        rankMode: RankMode = this.rankMode,
        cooldownMs: Long = this.cooldownMs,
        poolTarget: Int = this.poolTarget,
        preloadAhead: Int = this.preloadAhead,
        preloadOnMetered: Boolean = this.preloadOnMetered,
    ) {
        this.sourcesAll = sourcesAll
        this.selectedDialogIds = selectedDialogIds
        this.orientation = orientation
        this.minDurationSec = minDurationSec.coerceAtLeast(0)
        this.maxDurationSec = maxDurationSec.coerceAtLeast(0)
        this.minSizeMb = minSizeMb.coerceAtLeast(0)
        this.maxSizeMb = maxSizeMb.coerceAtLeast(0)
        this.rankMode = rankMode
        this.cooldownMs = cooldownMs.coerceAtLeast(0)
        this.poolTarget = poolTarget.coerceIn(50, 1000)
        this.preloadAhead = preloadAhead.coerceIn(0, 4)
        this.preloadOnMetered = preloadOnMetered
        save()
    }

    fun snapshot(): Snapshot = Snapshot(
        sourcesAll, selectedDialogIds, orientation, minDurationSec, maxDurationSec,
        minSizeMb, maxSizeMb, rankMode, cooldownMs, poolTarget, preloadAhead, preloadOnMetered
    )

    data class Snapshot(
        val sourcesAll: Boolean,
        val selectedDialogIds: Set<Long>,
        val orientation: Orientation,
        val minDurationSec: Int,
        val maxDurationSec: Int,
        val minSizeMb: Int,
        val maxSizeMb: Int,
        val rankMode: RankMode,
        val cooldownMs: Long,
        val poolTarget: Int,
        val preloadAhead: Int,
        val preloadOnMetered: Boolean,
    ) {
        fun matchesDuration(sec: Double): Boolean {
            if (minDurationSec > 0 && sec > 0 && sec < minDurationSec) return false
            if (maxDurationSec > 0 && sec > maxDurationSec) return false
            return true
        }

        fun matchesSize(sizeBytes: Long): Boolean {
            if (sizeBytes <= 0) return true
            val mb = sizeBytes / (1024.0 * 1024.0)
            if (minSizeMb > 0 && mb < minSizeMb) return false
            if (maxSizeMb > 0 && mb > maxSizeMb) return false
            return true
        }
    }

    private fun save() {
        prefs.edit()
            .putBoolean(KEY_SOURCES_ALL, sourcesAll)
            .putStringSet(KEY_SOURCES, selectedDialogIds.map { it.toString() }.toSet())
            .putString(KEY_ORIENTATION, orientation.key)
            .putInt(KEY_MIN_DUR, minDurationSec)
            .putInt(KEY_MAX_DUR, maxDurationSec)
            .putInt(KEY_MIN_SIZE, minSizeMb)
            .putInt(KEY_MAX_SIZE, maxSizeMb)
            .putString(KEY_MODE, rankMode.key)
            .putLong(KEY_COOLDOWN, cooldownMs)
            .putInt(KEY_POOL, poolTarget)
            .putInt(KEY_PRELOAD, preloadAhead)
            .putBoolean(KEY_METERED, preloadOnMetered)
            .apply()
    }

    private fun load() {
        val p = prefs
        selectedDialogIds = p.getStringSet(KEY_SOURCES, null)?.mapNotNull {
            it.toLongOrNull()
        }?.toSet() ?: emptySet()
        // installs from before sourcesAll: a stored selection means custom, empty means all
        sourcesAll = p.getBoolean(KEY_SOURCES_ALL, selectedDialogIds.isEmpty())
        orientation = Orientation.byKey(p.getString(KEY_ORIENTATION, null))
        minDurationSec = p.getInt(KEY_MIN_DUR, 0)
        maxDurationSec = p.getInt(KEY_MAX_DUR, 0)
        minSizeMb = p.getInt(KEY_MIN_SIZE, 0)
        maxSizeMb = p.getInt(KEY_MAX_SIZE, 0)
        rankMode = RankMode.byKey(p.getString(KEY_MODE, null))
        cooldownMs = p.getLong(KEY_COOLDOWN, DEFAULT_COOLDOWN_MS)
        poolTarget = p.getInt(KEY_POOL, DEFAULT_POOL_TARGET)
        preloadAhead = p.getInt(KEY_PRELOAD, 2)
        preloadOnMetered = p.getBoolean(KEY_METERED, false)
    }

    companion object {
        private const val PREFS_NAME = "videofeed_config_"
        private const val KEY_SOURCES_ALL = "sources_all"
        private const val KEY_SOURCES = "sources"
        private const val KEY_ORIENTATION = "orientation"
        private const val KEY_MIN_DUR = "min_dur"
        private const val KEY_MAX_DUR = "max_dur"
        private const val KEY_MIN_SIZE = "min_size"
        private const val KEY_MAX_SIZE = "max_size"
        private const val KEY_MODE = "mode"
        private const val KEY_COOLDOWN = "cooldown"
        private const val KEY_POOL = "pool"
        private const val KEY_PRELOAD = "preload"
        private const val KEY_METERED = "metered"

        const val DEFAULT_COOLDOWN_MS = 30 * 60 * 1000L
        const val DEFAULT_POOL_TARGET = 300

        private val instances = HashMap<Int, VideoFeedConfig>()

        @JvmStatic
        fun getInstance(account: Int): VideoFeedConfig =
            synchronized(instances) { instances.getOrPut(account) { VideoFeedConfig(account).also { it.load() } } }
    }
}
