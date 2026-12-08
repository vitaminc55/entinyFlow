package desu.inugram.helpers.videofeed

import android.os.Handler
import android.os.Looper
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.MessageObject
import org.telegram.messenger.MessagesStorage
import java.util.concurrent.Executors

// entiny: video siblings of an album message for the feed thumbnail strip; album members have consecutive ids and are probed in the local db
object VideoFeedAlbum {

    class Album(val messages: ArrayList<MessageObject>, val currentIndex: Int)

    private const val PROBE = 10
    private const val MAX_CACHE = 128

    private val cache = object : LinkedHashMap<String, ArrayList<MessageObject>?>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ArrayList<MessageObject>?>?) = size > MAX_CACHE
    }
    private val loading = HashSet<String>()
    private val pending = HashMap<String, MutableList<(ArrayList<MessageObject>?) -> Unit>>()
    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    @JvmStatic
    fun get(account: Int, mo: MessageObject, onReady: (Album?) -> Unit) {
        val groupId = mo.getGroupIdForUse()
        if (groupId == 0L) {
            mainHandler.post { onReady(null) }
            return
        }
        val key = "$account:${mo.getDialogId()}:$groupId"
        fun resolve(list: ArrayList<MessageObject>?) {
            if (list == null || list.size < 2) {
                onReady(null)
                return
            }
            val idx = list.indexOfFirst { it.id == mo.id }
            onReady(if (idx >= 0) Album(list, idx) else null)
        }
        synchronized(this) {
            if (cache.containsKey(key)) {
                val list = cache[key]
                mainHandler.post { resolve(list) }
                return
            }
            pending.getOrPut(key) { ArrayList() }.add { list -> resolve(list) }
            if (loading.add(key)) {
                executor.execute { load(account, mo, groupId, key) }
            }
        }
    }

    private fun load(account: Int, mo: MessageObject, groupId: Long, key: String) {
        val dialogId = mo.getDialogId()
        val storage = MessagesStorage.getInstance(account)
        val found = ArrayList<MessageObject>(PROBE * 2 + 1)
        for (id in mo.id - PROBE..mo.id + PROBE) {
            val msg = try {
                storage.getMessage(dialogId, id.toLong())
            } catch (t: Throwable) {
                null
            } ?: continue
            val other = MessageObject(account, msg, false, false)
            if (other.getGroupIdForUse() != groupId) continue
            if (!other.isVideo() || other.isRoundVideo()) continue
            found.add(other)
        }
        if (found.none { it.id == mo.id }) {
            found.add(mo)
            found.sortBy { it.id }
        }
        val list = if (found.size >= 2) ArrayList(found) else null
        val callbacks: List<(ArrayList<MessageObject>?) -> Unit>
        synchronized(this) {
            cache[key] = list
            loading.remove(key)
            callbacks = pending.remove(key) ?: emptyList()
        }
        AndroidUtilities.runOnUIThread {
            callbacks.forEach { it(list) }
        }
    }
}
