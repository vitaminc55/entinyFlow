package desu.inugram.helpers.videofeed

import android.os.Handler
import android.os.Looper
import org.telegram.SQLite.SQLiteCursor
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.FileLog
import org.telegram.messenger.MessageObject
import org.telegram.messenger.MessagesStorage
import org.telegram.messenger.UserConfig
import org.telegram.tgnet.TLRPC
import org.telegram.tgnet.TLRPC.Message
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

// entiny: video siblings of an album message for the feed thumbnail strip; album members have consecutive ids and are probed in the local db
object VideoFeedAlbum {

    class Album(val messages: ArrayList<MessageObject>, val currentIndex: Int)

    private const val PROBE_WIDE = 30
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

    // one range query on storageQueue instead of per-id getMessage round trips, which stall behind feed scans
    private fun queryRange(storage: MessagesStorage, account: Int, dialogId: Long, minId: Int, maxId: Int): List<Message> {
        val latch = CountDownLatch(1)
        val ref = AtomicReference<List<Message>>()
        storage.storageQueue.postRunnable {
            val out = ArrayList<Message>()
            var cursor: SQLiteCursor? = null
            try {
                cursor = storage.database?.queryFinalized(
                    "SELECT data FROM messages_v2 WHERE uid = $dialogId AND mid BETWEEN $minId AND $maxId"
                )
                val clientUserId = UserConfig.getInstance(account).clientUserId
                while (cursor?.next() == true) {
                    val data = cursor.byteBufferValue(0) ?: continue
                    val msg = Message.TLdeserialize(data, data.readInt32(false), false)
                    if (msg != null) {
                        msg.readAttachPath(data, clientUserId)
                        out.add(msg)
                    }
                    data.reuse()
                }
            } catch (t: Throwable) {
                FileLog.e("VideoFeedAlbum range query failed", t)
            } finally {
                cursor?.dispose()
                ref.set(out)
                latch.countDown()
            }
        }
        try {
            latch.await()
        } catch (_: InterruptedException) {
        }
        return ref.get() ?: emptyList()
    }

    private fun load(account: Int, mo: MessageObject, groupId: Long, key: String) {
        var list: ArrayList<MessageObject>? = null
        try {
            val storage = MessagesStorage.getInstance(account)
            val found = ArrayList<MessageObject>()
            // album member ids are consecutive; a wide window also covers ids shifted by deletions
            for (msg in queryRange(storage, account, mo.getDialogId(), mo.id - PROBE_WIDE, mo.id + PROBE_WIDE)) {
                val other = MessageObject(account, msg, false, false)
                if (other.getGroupIdForUse() != groupId) continue
                if (!other.isVideo() || other.isRoundVideo()) continue
                found.add(other)
            }
            if (found.none { it.id == mo.id }) {
                found.add(mo)
                found.sortBy { it.id }
            }
            if (found.size >= 2) list = ArrayList(found)
        } catch (t: Throwable) {
            FileLog.e("VideoFeedAlbum load failed for $key", t)
        }
        val callbacks: List<(ArrayList<MessageObject>?) -> Unit>
        synchronized(this) {
            // only positive results are cached; a miss may just mean siblings are not synced yet
            if (list != null) cache[key] = list
            loading.remove(key)
            callbacks = pending.remove(key) ?: emptyList()
        }
        AndroidUtilities.runOnUIThread {
            callbacks.forEach { it(list) }
        }
    }
}
