package desu.inugram.helpers.videofeed

import desu.inugram.helpers.InuPrefs
import org.json.JSONObject

// entiny: local interaction signals feeding the algorithm ranker; bounded prefs storage
object VideoFeedSignals {

    private const val PREFS_PREFIX = "videofeed_signals_"
    private const val MAX_DIALOG_KEYS = 2000
    private const val MAX_SEEN_KEYS = 4000

    private fun prefs(account: Int) = InuPrefs.of(PREFS_PREFIX + account)

    private fun key(dialogId: Long, msgId: Int) = "$dialogId:$msgId"

    @JvmStatic
    fun dialogStats(account: Int): JSONObject {
        val raw = prefs(account).getString("dialogs", null) ?: return JSONObject()
        return try { JSONObject(raw) } catch (_: Throwable) { JSONObject() }
    }

    private fun putDialogStats(account: Int, stats: JSONObject) {
        val keys = stats.keys()
        while (keys.hasNext() && stats.length() > MAX_DIALOG_KEYS) {
            val first = keys.next()
            stats.remove(first)
        }
        prefs(account).edit().putString("dialogs", stats.toString()).apply()
    }

    @JvmStatic
    fun record(account: Int, dialogId: Long, msgId: Int, event: String) {
        val stats = dialogStats(account)
        val k = key(dialogId, msgId)
        val entry = stats.optJSONObject(k) ?: JSONObject().also { stats.put(k, it) }
        when (event) {
            "show" -> entry.put("shows", entry.optInt("shows") + 1)
            "complete" -> {
                entry.put("completes", entry.optInt("completes") + 1)
                entry.put("watchMs", entry.optLong("watchMs") + entry.optLong("lastWatch", 0))
            }
            "skip" -> entry.put("skips", entry.optInt("skips") + 1)
            "like" -> entry.put("likes", entry.optInt("likes") + 1)
        }
        if (event != "tick") entry.remove("lastWatch")
        putDialogStats(account, stats)
    }

    @JvmStatic
    fun tickWatch(account: Int, dialogId: Long, msgId: Int, deltaMs: Long) {
        val stats = dialogStats(account)
        val k = key(dialogId, msgId)
        val entry = stats.optJSONObject(k) ?: JSONObject().also { stats.put(k, it) }
        entry.put("lastWatch", entry.optLong("lastWatch") + deltaMs)
        putDialogStats(account, stats)
    }

    @JvmStatic
    fun sourceStats(account: Int): JSONObject {
        val raw = prefs(account).getString("sources", null) ?: return JSONObject()
        return try { JSONObject(raw) } catch (_: Throwable) { JSONObject() }
    }

    @JvmStatic
    fun recordSource(account: Int, sourceKey: String, event: String) {
        val stats = sourceStats(account)
        val entry = stats.optJSONObject(sourceKey) ?: JSONObject().also { stats.put(sourceKey, it) }
        when (event) {
            "show" -> entry.put("shows", entry.optInt("shows") + 1)
            "complete" -> entry.put("completes", entry.optInt("completes") + 1)
            "skip" -> entry.put("skips", entry.optInt("skips") + 1)
            "like" -> entry.put("likes", entry.optInt("likes") + 1)
        }
        prefs(account).edit().putString("sources", stats.toString()).apply()
    }

    // per-dialog affinity used by the algorithm ranker
    @JvmStatic
    fun scoreForDialog(account: Int, dialogId: Long): Double {
        val stats = dialogStats(account)
        var score = 0.0
        val prefix = "$dialogId:"
        val keys = stats.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (!k.startsWith(prefix)) continue
            val e = stats.optJSONObject(k) ?: continue
            val shows = e.optInt("shows")
            if (shows <= 0) continue
            val completes = e.optInt("completes")
            val skips = e.optInt("skips")
            val likes = e.optInt("likes")
            score += 0.15 * Math.log1p(shows.toDouble())
            score += 1.2 * Math.log1p(completes.toDouble())
            score += 0.8 * Math.log1p(likes.toDouble())
            score -= 0.9 * Math.log1p(skips.toDouble())
        }
        return score
    }

    @JvmStatic
    fun durationAffinity(account: Int, durationSec: Double): Double {
        val stats = prefs(account).getString("durations", null) ?: return 0.0
        return try {
            val obj = JSONObject(stats)
            var best = 0.0
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val center = k.toDoubleOrNull() ?: continue
                val weight = obj.optDouble(k)
                val dist = kotlin.math.abs(Math.log((durationSec.coerceAtLeast(1.0)) / center.coerceAtLeast(1.0)))
                best += weight * Math.exp(-dist * dist * 2.0)
            }
            best
        } catch (_: Throwable) { 0.0 }
    }

    @JvmStatic
    fun recordDuration(account: Int, durationSec: Double, completed: Boolean) {
        if (durationSec <= 0) return
        val bucket = when {
            durationSec < 15 -> 10.0
            durationSec < 60 -> 30.0
            durationSec < 300 -> 120.0
            else -> 600.0
        }
        val p = prefs(account)
        val obj = try {
            JSONObject(p.getString("durations", null) ?: "{}")
        } catch (_: Throwable) { JSONObject() }
        val cur = obj.optDouble(bucket.toInt().toString())
        obj.put(bucket.toInt().toString(), cur + (if (completed) 1.0 else -0.4))
        val keys = obj.keys()
        while (keys.hasNext() && obj.length() > 16) {
            var minK: String? = null
            var minV = Double.MAX_VALUE
            val k2 = obj.keys()
            while (k2.hasNext()) {
                val kk = k2.next()
                val vv = obj.optDouble(kk)
                if (vv < minV) { minV = vv; minK = kk }
            }
            minK?.let { obj.remove(it) }
        }
        p.edit().putString("durations", obj.toString()).apply()
    }

    // seen keys for dedup/cooldown: "dialogId:msgId" -> lastShownElapsed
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
