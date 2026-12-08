package desu.inugram.helpers.videofeed

import android.util.LongSparseArray
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.ChatObject
import org.telegram.tgnet.ConnectionsManager
import org.telegram.messenger.DialogObject
import org.telegram.messenger.FileLog
import org.telegram.messenger.MediaDataController
import org.telegram.messenger.MessageObject
import org.telegram.messenger.MessagesController
import org.telegram.messenger.NotificationCenter
import org.telegram.tgnet.TLRPC
import java.util.Collections

// entiny: non-sequential video candidate pool + random/algorithm rankers for the vertical feed
class VideoFeedEngine private constructor(val currentAccount: Int) : NotificationCenter.NotificationCenterDelegate {

    interface Listener {
        fun onFeedUpdated(reset: Boolean)
        fun onFeedExhausted()
    }

    private val config get() = VideoFeedConfig.getInstance(currentAccount)
    private val messagesController get() = MessagesController.getInstance(currentAccount)

    private val classGuid = ConnectionsManager.generateClassGuid()
    private var generation = 0
    private var started = false

    // dialogId -> next max_id cursor; absent = exhausted
    private val dialogCursors = HashMap<Long, Int>()
    private val dialogOrder = ArrayList<Long>()
    private val inFlight = HashSet<Long>()
    private var scanPos = 0

    // key = "dialogId:msgId"
    private val pool = LinkedHashMap<String, MessageObject>()
    private val inFeed = HashSet<String>()
    private val feed = ArrayList<MessageObject>()

    private var pagesInFlight = 0
    private var listener: Listener? = null
    private val rng = java.util.Random()

    private val PAGE_SIZE = 30
    private val MAX_PAGES_PER_REFILL = 6
    private val FEED_CHUNK = 60
    private val REFILL_THRESHOLD = 25
    private val EPSILON = 0.15

    companion object {
        private val instances = LongSparseArray<VideoFeedEngine>()

        @JvmStatic
        fun getInstance(account: Int): VideoFeedEngine {
            var e = instances.get(account.toLong())
            if (e == null) {
                e = VideoFeedEngine(account)
                instances.put(account.toLong(), e)
            }
            return e
        }
    }

    fun setListener(l: Listener?) {
        listener = l
        val nc = NotificationCenter.getInstance(currentAccount)
        if (l != null) nc.addObserver(this, NotificationCenter.mediaDidLoad) else nc.removeObserver(this, NotificationCenter.mediaDidLoad)
    }

    fun start() {
        generation++
        started = true
        pool.clear()
        inFeed.clear()
        feed.clear()
        dialogCursors.clear()
        dialogOrder.clear()
        inFlight.clear()
        scanPos = 0
        pagesInFlight = 0

        val snap = config.snapshot()
        for (dialog in messagesController.getAllDialogs()) {
            val id = dialog.id
            if (dialog.top_message == 0 || DialogObject.isEncryptedDialog(id)) continue
            if (!dialogAllowed(id, snap)) continue
            dialogCursors[id] = Int.MAX_VALUE
            dialogOrder.add(id)
        }
        // shuffled dialog order keeps the push non-sequential across sources
        Collections.shuffle(dialogOrder, rng)
        listener?.onFeedUpdated(true)
        pumpPages(snap)
    }

    fun stop() {
        started = false
        generation++
        pagesInFlight = 0
        inFlight.clear()
    }

    fun isRunning() = started

    private fun isChannel(dialogId: Long): Boolean {
        if (!DialogObject.isChatDialog(dialogId)) return false
        return ChatObject.isChannel(-dialogId, currentAccount)
    }

    private fun isGroup(dialogId: Long): Boolean {
        if (!DialogObject.isChatDialog(dialogId)) return false
        val chat = messagesController.getChat(-dialogId) ?: return false
        return ChatObject.isMegagroup(chat)
    }

    // sourcesAll = every group and channel dialog; otherwise only the picked dialogs
    private fun dialogAllowed(dialogId: Long, snap: VideoFeedConfig.Snapshot): Boolean {
        return if (snap.sourcesAll) DialogObject.isChatDialog(dialogId) else snap.selectedDialogIds.contains(dialogId)
    }

    private fun pumpPages(snap: VideoFeedConfig.Snapshot) {
        if (!started) return
        var issued = 0
        var scanned = 0
        val total = dialogOrder.size
        while (issued < MAX_PAGES_PER_REFILL && scanned < total) {
            val idx = scanPos % total
            scanPos = (scanPos + 1) % total
            scanned++
            val dialogId = dialogOrder[idx]
            val cursor = dialogCursors[dialogId] ?: continue
            if (cursor <= 0 || inFlight.contains(dialogId)) continue
            inFlight.add(dialogId)
            pagesInFlight++
            try {
                MediaDataController.getInstance(currentAccount).loadMedia(
                    dialogId, PAGE_SIZE, cursor, 0,
                    MediaDataController.MEDIA_VIDEOS_ONLY, 0, 1, classGuid, pagesInFlight, null, null
                )
            } catch (t: Throwable) {
                FileLog.e(t)
                inFlight.remove(dialogId)
                dialogCursors.remove(dialogId)
                pagesInFlight--
                continue
            }
            issued++
        }
        checkDrained()
    }

    // wait for a full chunk (or for scanning to finish) so the deal sees every source, not just the first page that landed
    private fun poolReady(): Boolean =
        pool.size >= FEED_CHUNK || (pagesInFlight == 0 && dialogCursors.isEmpty())

    private fun checkDrained() {
        if (!started) return
        if (pagesInFlight == 0 && dialogCursors.isEmpty() && pool.isEmpty() && feed.isEmpty()) {
            listener?.onFeedExhausted()
        }
    }

    override fun didReceivedNotification(id: Int, account: Int, vararg args: Any?) {
        if (id != NotificationCenter.mediaDidLoad || account != currentAccount) return
        val guid = args[3] as? Int ?: return
        if (guid != classGuid) return
        val dialogId = args[0] as? Long ?: return
        val objects = args[2] as? ArrayList<*> ?: return
        val topReached = args[5] as? Boolean ?: false

        val snap = config.snapshot()
        var minId = Int.MAX_VALUE
        var accepted = 0
        for (obj in objects) {
            val mo = obj as? MessageObject ?: continue
            if (mo.id < minId) minId = mo.id
            if (!accepts(mo, dialogId, snap)) continue
            val key = feedKey(dialogId, mo.id)
            if (pool.containsKey(key) || inFeed.contains(key)) continue
            pool[key] = mo
            accepted++
        }

        inFlight.remove(dialogId)
        pagesInFlight--

        if (topReached || objects.isEmpty() || minId == Int.MAX_VALUE || minId <= 1) {
            dialogCursors.remove(dialogId)
        } else {
            // page older than this batch; re-queue at scan tail keeps breadth across dialogs
            dialogCursors[dialogId] = minId
        }

        AndroidUtilities.runOnUIThread {
            if (!started) return@runOnUIThread
            if (feed.size < REFILL_THRESHOLD && pool.isNotEmpty() && poolReady()) {
                refill(snap, false)
            } else if (feed.isEmpty() && pool.size >= snap.poolTarget / 4 && poolReady()) {
                refill(snap, true)
            }
            if (pagesInFlight == 0 && dialogCursors.isNotEmpty()) {
                if (pool.size < snap.poolTarget || feed.size < REFILL_THRESHOLD) pumpPages(snap)
            }
            checkDrained()
        }
    }

    private fun accepts(mo: MessageObject, dialogId: Long, snap: VideoFeedConfig.Snapshot): Boolean {
        if (!mo.isVideo() || mo.isRoundVideo()) return false
        val doc = mo.getDocument() ?: return false
        if (doc is TLRPC.TL_documentEncrypted) return false
        if (!snap.matchesDuration(mo.getDuration())) return false
        if (!snap.matchesSize(doc.size)) return false
        when (snap.orientation) {
            VideoFeedConfig.Orientation.ANY -> Unit
            VideoFeedConfig.Orientation.PORTRAIT -> if (!isPortrait(doc)) return false
            VideoFeedConfig.Orientation.LANDSCAPE -> if (!isLandscape(doc)) return false
        }
        if (snap.cooldownMs > 0) {
            val last = VideoFeedSignals.lastShown(currentAccount, dialogId, mo.id)
            if (last > 0 && System.currentTimeMillis() - last < snap.cooldownMs) return false
        }
        return true
    }

    private fun videoAttr(doc: TLRPC.Document): TLRPC.TL_documentAttributeVideo? {
        for (a in doc.attributes) {
            if (a is TLRPC.TL_documentAttributeVideo) return a
        }
        return null
    }

    private fun isPortrait(doc: TLRPC.Document): Boolean {
        val a = videoAttr(doc) ?: return true
        return a.h >= a.w
    }

    private fun isLandscape(doc: TLRPC.Document): Boolean {
        val a = videoAttr(doc) ?: return false
        return a.w > a.h
    }

    private fun feedKey(dialogId: Long, msgId: Int) = "$dialogId:$msgId"

    // ranks the pool and appends the next chunk to feed; reset rebuilds feed from the pool head
    private fun refill(snap: VideoFeedConfig.Snapshot, reset: Boolean) {
        if (reset) {
            for (mo in feed) {
                inFeed.remove(feedKey(mo.getDialogId(), mo.id))
                if (accepts(mo, mo.getDialogId(), snap)) {
                    pool.putIfAbsent(feedKey(mo.getDialogId(), mo.id), mo)
                }
            }
            feed.clear()
        }
        if (pool.isEmpty()) return

        // deal pool items round-robin across dialogs so sources stay mixed regardless of page arrival order
        val byDialog = LinkedHashMap<Long, MutableList<Pair<String, MessageObject>>>()
        for (e in pool.entries) {
            byDialog.getOrPut(e.value.getDialogId()) { ArrayList() }.add(e.key to e.value)
        }
        val dialogs = byDialog.keys.toMutableList()
        val now = System.currentTimeMillis() / 1000.0
        fun score(mo: MessageObject): Double {
            var s = VideoFeedSignals.scoreForDialog(currentAccount, mo.getDialogId())
            s += VideoFeedSignals.durationAffinity(currentAccount, mo.getDuration())
            val ageDays = (now - mo.messageOwner.date) / 86400.0
            if (ageDays in 0.0..7.0) s += 0.6 * (1.0 - ageDays / 7.0)
            return s + rng.nextDouble() * 0.5
        }
        when (snap.rankMode) {
            VideoFeedConfig.RankMode.RANDOM -> {
                dialogs.shuffle(rng)
                byDialog.values.forEach { it.shuffle(rng) }
            }
            VideoFeedConfig.RankMode.ALGORITHM -> {
                if (rng.nextDouble() < EPSILON) {
                    dialogs.shuffle(rng)
                    byDialog.values.forEach { it.shuffle(rng) }
                } else {
                    byDialog.values.forEach { list -> list.sortByDescending { score(it.second) } }
                    dialogs.sortByDescending { byDialog.getValue(it).first().let { score(it.second) } }
                }
            }
        }

        val chunk = ArrayList<MessageObject>(FEED_CHUNK)
        var progress = true
        while (chunk.size < FEED_CHUNK && progress) {
            progress = false
            for (d in dialogs) {
                val list = byDialog[d] ?: continue
                if (list.isEmpty()) continue
                val (key, mo) = list.removeAt(0)
                chunk.add(mo)
                inFeed.add(key)
                pool.remove(key)
                progress = true
                if (chunk.size >= FEED_CHUNK) break
            }
        }
        feed.addAll(chunk)
        listener?.onFeedUpdated(reset)
    }

    fun size(): Int = feed.size

    fun itemAt(index: Int): MessageObject? = feed.getOrNull(index)

    fun indexOf(dialogId: Long, msgId: Int): Int =
        feed.indexOfFirst { it.getDialogId() == dialogId && it.id == msgId }

    // explicit user jump (album strip tap): bypasses accepts() filters and relocates the item next to the current page instead of scrolling to its old position
    fun jumpTo(mo: MessageObject, insertPos: Int): Int {
        val dialogId = mo.getDialogId()
        val msgId = mo.id
        val key = feedKey(dialogId, msgId)
        val old = indexOf(dialogId, msgId)
        if (old >= 0) {
            if (old == insertPos || old == insertPos - 1) return old
            val removed = feed.removeAt(old)
            val pos = (if (old < insertPos) insertPos - 1 else insertPos).coerceIn(0, feed.size)
            feed.add(pos, removed)
            listener?.onFeedUpdated(false)
            return pos
        }
        pool.remove(key)
        val pos = insertPos.coerceIn(0, feed.size)
        feed.add(pos, mo)
        inFeed.add(key)
        listener?.onFeedUpdated(false)
        return pos
    }

    fun currentMessage(): MessageObject? = feed.firstOrNull()

    // drops consumed head items; returns how many were removed (for adapter range removal)
    fun dropBefore(index: Int): Int {
        if (index <= 0) return 0
        val n = index.coerceAtMost(feed.size)
        repeat(n) {
            val mo = feed.removeAt(0)
            inFeed.remove(feedKey(mo.getDialogId(), mo.id))
        }
        return n
    }

    fun onConsumed() {
        val snap = config.snapshot()
        if (feed.size < REFILL_THRESHOLD) {
            if (pool.isNotEmpty() && poolReady()) refill(snap, false)
            if (pagesInFlight == 0 && dialogCursors.isNotEmpty()) pumpPages(snap)
            checkDrained()
        }
    }

    fun recordEvent(mo: MessageObject, event: String, watchMs: Long = 0) {
        val dialogId = mo.getDialogId()
        when (event) {
            "show" -> {
                VideoFeedSignals.markShown(currentAccount, dialogId, mo.id)
                VideoFeedSignals.record(currentAccount, dialogId, mo.id, "show")
                VideoFeedSignals.recordSource(currentAccount, sourceKey(dialogId), "show")
            }
            "tick" -> VideoFeedSignals.tickWatch(currentAccount, dialogId, mo.id, watchMs)
            "complete" -> {
                VideoFeedSignals.record(currentAccount, dialogId, mo.id, "complete")
                VideoFeedSignals.recordSource(currentAccount, sourceKey(dialogId), "complete")
                VideoFeedSignals.recordDuration(currentAccount, mo.getDuration(), true)
            }
            "skip" -> {
                VideoFeedSignals.record(currentAccount, dialogId, mo.id, "skip")
                VideoFeedSignals.recordSource(currentAccount, sourceKey(dialogId), "skip")
                VideoFeedSignals.recordDuration(currentAccount, mo.getDuration(), false)
            }
            "like" -> {
                VideoFeedSignals.record(currentAccount, dialogId, mo.id, "like")
                VideoFeedSignals.recordSource(currentAccount, sourceKey(dialogId), "like")
            }
        }
    }

    private fun sourceKey(dialogId: Long): String = when {
        DialogObject.isUserDialog(dialogId) -> "user"
        isChannel(dialogId) -> "channel"
        isGroup(dialogId) -> "group"
        else -> "other"
    }

    fun reshuffle() {
        val snap = config.snapshot()
        val it = pool.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (!accepts(e.value, e.value.getDialogId(), snap)) it.remove()
        }
        refill(snap, true)
        listener?.onFeedUpdated(true)
    }

    private val restartRunnable = Runnable { start() }

    fun scheduleRestart() {
        AndroidUtilities.cancelRunOnUIThread(restartRunnable)
        AndroidUtilities.runOnUIThread(restartRunnable, 600)
    }

    fun feedSize() = feed.size

    fun clearHistory() {
        VideoFeedSignals.clear(currentAccount)
    }

    fun destroy() {
        stop()
        setListener(null)
        synchronized(instances) { instances.remove(currentAccount.toLong()) }
    }
}
