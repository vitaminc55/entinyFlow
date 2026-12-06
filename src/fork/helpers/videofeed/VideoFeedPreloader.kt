package desu.inugram.helpers.videofeed

import org.telegram.messenger.ApplicationLoader
import org.telegram.messenger.DownloadController
import org.telegram.messenger.FileLoader
import org.telegram.messenger.MessageObject
import org.telegram.tgnet.TLRPC

// entiny: adjacent-item pre-cache through FileLoader's preload-video operation (cacheType 10)
object VideoFeedPreloader {

    private const val MAX_PRELOADS = 3

    private val active = HashMap<String, TLRPC.Document>()

    private fun docKey(mo: MessageObject): String {
        val doc = mo.getDocument() ?: return ""
        return mo.getDialogId().toString() + ":" + doc.id
    }

    @JvmStatic
    fun preloadAround(account: Int, items: List<MessageObject?>, centerIndex: Int, ahead: Int, allowMetered: Boolean) {
        val wifi = ApplicationLoader.isConnectedToWiFi()
        if (!wifi && !allowMetered) {
            releaseAll(account)
            return
        }
        val radius = if (wifi) ahead.coerceIn(0, MAX_PRELOADS) else ahead.coerceAtMost(1)
        if (radius <= 0) {
            releaseAll(account)
            return
        }
        val loader = FileLoader.getInstance(account)
        val wanted = HashMap<String, TLRPC.Document>()
        for (d in -radius..radius) {
            if (d == 0) continue
            val mo = items.getOrNull(centerIndex + d) ?: continue
            val doc = mo.getDocument() ?: continue
            if (!mo.canStreamVideo() && !mo.hasVideoQualities()) continue
            if (!DownloadController.getInstance(account).canDownloadMedia(mo)) continue
            val key = docKey(mo)
            if (key.isEmpty() || wanted.containsKey(key)) continue
            wanted[key] = doc
            if (!active.containsKey(key)) {
                try {
                    loader.loadFile(doc, mo, FileLoader.PRIORITY_LOW, 10)
                    active[key] = doc
                } catch (_: Throwable) {
                }
            }
        }
        // cancel preloads that are no longer adjacent
        val stale = ArrayList(active.keys)
        for (key in stale) {
            if (!wanted.containsKey(key)) {
                val doc = active.remove(key)
                if (doc != null) {
                    try {
                        loader.cancelLoadFile(doc)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    @JvmStatic
    fun cancel(mo: MessageObject?, account: Int) {
        if (mo == null) return
        val doc = mo.getDocument() ?: return
        val key = docKey(mo)
        if (active.remove(key) != null) {
            try {
                FileLoader.getInstance(account).cancelLoadFile(doc)
            } catch (_: Throwable) {
            }
        }
    }

    @JvmStatic
    fun releaseAll(account: Int) {
        if (active.isEmpty()) return
        val loader = FileLoader.getInstance(account)
        for (doc in active.values) {
            try {
                loader.cancelLoadFile(doc)
            } catch (_: Throwable) {
            }
        }
        active.clear()
    }
}
