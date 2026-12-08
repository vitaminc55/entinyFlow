package desu.inugram.ui.videofeed

import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import desu.inugram.helpers.chat.BookmarksHelper
import desu.inugram.helpers.videofeed.VideoFeedConfig
import desu.inugram.helpers.videofeed.VideoFeedEngine
import desu.inugram.helpers.videofeed.VideoFeedPreloader
import desu.inugram.ui.settings.VideoFeedSettingsActivity
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.LocaleController
import org.telegram.messenger.MessageObject
import org.telegram.messenger.NotificationCenter
import org.telegram.messenger.R
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.BaseFragment
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.ChatActivity
import org.telegram.ui.Components.BulletinFactory
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.RecyclerListView
import org.telegram.ui.Components.ShareAlert

// entiny: full-screen vertical video feed opened from the dialogs overflow menu
class VideoFeedActivity : BaseFragment(), VideoFeedEngine.Listener, NotificationCenter.NotificationCenterDelegate {

    private var listView: RecyclerListView? = null
    private var emptyView: View? = null
    private var loadingView: View? = null
    private var adapter: FeedAdapter? = null
    private var engine: VideoFeedEngine? = null
    private var muted = false
    private var currentPosition = 0

    private val config get() = VideoFeedConfig.getInstance(currentAccount)

    override fun isSwipeBackEnabled(event: MotionEvent): Boolean = false

    override fun onFragmentCreate(): Boolean {
        engine = VideoFeedEngine.getInstance(currentAccount)
        engine?.setListener(this)
        NotificationCenter.getInstance(currentAccount).addObserver(this, NotificationCenter.didReceiveNewMessages)
        return super.onFragmentCreate()
    }

    override fun onFragmentDestroy() {
        engine?.setListener(null)
        VideoFeedPreloader.releaseAll(currentAccount)
        NotificationCenter.getInstance(currentAccount).removeObserver(this, NotificationCenter.didReceiveNewMessages)
        super.onFragmentDestroy()
    }

    override fun onResume() {
        super.onResume()
        updateSubtitle()
        resumePlayback()
    }

    override fun onPause() {
        pauseAll()
        VideoFeedPreloader.releaseAll(currentAccount)
        super.onPause()
    }

    override fun createView(context: Context): View {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back)
        actionBar.setAllowOverlayTitle(true)
        actionBar.setTitle(LocaleController.getString(R.string.InuVideoFeed))
        actionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                when (id) {
                    -1 -> finishFragment()
                    MENU_FILTER -> presentFragment(VideoFeedSettingsActivity())
                    MENU_MODE -> {
                        val cfg = VideoFeedConfig.getInstance(currentAccount)
                        val next = if (cfg.snapshot().rankMode == VideoFeedConfig.RankMode.RANDOM)
                            VideoFeedConfig.RankMode.ALGORITHM else VideoFeedConfig.RankMode.RANDOM
                        cfg.update(rankMode = next)
                        engine?.reshuffle()
                        updateSubtitle()
                    }
                    MENU_REFRESH -> engine?.start()
                }
            }
        })
        val menu = actionBar.createMenu()
        menu.addItem(MENU_MODE, R.drawable.msg_video)
            .setContentDescription(LocaleController.getString(R.string.InuVideoFeedMode))
        menu.addItem(MENU_FILTER, R.drawable.msg_settings)
            .setContentDescription(LocaleController.getString(R.string.InuVideoFeedFilter))
        menu.addItem(MENU_REFRESH, R.drawable.msg_retry)
            .setContentDescription(LocaleController.getString(R.string.InuVideoFeedRefresh))

        val root = FrameLayout(context)
        fragmentView = root

        val list = RecyclerListView(context)
        list.layoutManager = LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
        list.setItemAnimator(null)
        list.clipToPadding = false
        PagerSnapHelper().attachToRecyclerView(list)
        root.addView(list, LayoutHelper.createFrameMatchParent())
        listView = list

        val empty = TextView(context)
        empty.text = LocaleController.getString(R.string.InuVideoFeedEmpty)
        empty.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText))
        empty.textSize = 15f
        empty.gravity = Gravity.CENTER
        empty.visibility = View.GONE
        root.addView(empty, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER))
        emptyView = empty

        val loading = ProgressBar(context)
        loading.visibility = View.GONE
        root.addView(loading, LayoutHelper.createFrame(48, 48, Gravity.CENTER))
        loadingView = loading

        adapter = FeedAdapter(context)
        list.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val h = v.height
            if (h > 0 && adapter?.pageHeight != h) {
                adapter?.pageHeight = h
                adapter?.notifyDataSetChanged()
            }
        }
        list.adapter = adapter
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) settle()
            }
        })

        updateSubtitle()
        engine?.start()
        return root
    }

    private fun updateSubtitle() {
        val mode = if (config.snapshot().rankMode == VideoFeedConfig.RankMode.RANDOM)
            LocaleController.getString(R.string.InuVideoFeedModeRandom)
        else LocaleController.getString(R.string.InuVideoFeedModeAlgo)
        actionBar.setSubtitle("${LocaleController.getString(R.string.InuVideoFeed)} · $mode")
    }

    private fun settle() {
        val list = listView ?: return
        val lm = list.layoutManager as? LinearLayoutManager ?: return
        val pos = lm.findFirstCompletelyVisibleItemPosition()
        if (pos == RecyclerView.NO_POSITION) return
        if (pos != currentPosition) {
            notifyHidden(currentPosition)
            currentPosition = pos
            notifyShown(pos)
        }
        preloadAround(pos)
        if (engine?.size() != null && pos >= (engine?.size() ?: 0) - 3) {
            // near tail; engine refills itself via advance()
        }
    }

    private fun notifyShown(pos: Int) {
        findCell(pos)?.onPageShown()
        val eng = engine
        val mo = eng?.itemAt(pos)
        if (mo != null) eng?.recordEvent(mo, "show")
        preloadAround(pos)
    }

    private fun notifyHidden(pos: Int) {
        findCell(pos)?.onPageHidden()
    }

    private fun findCell(pos: Int): VideoFeedCell? {
        val list = listView ?: return null
        val holder = list.findViewHolderForLayoutPosition(pos) ?: return null
        return holder.itemView as? VideoFeedCell
    }

    private fun preloadAround(pos: Int) {
        val eng = engine ?: return
        val snap = config.snapshot()
        val items = object : AbstractList<MessageObject?>() {
            override val size: Int get() = eng.size()
            override fun get(index: Int): MessageObject? = eng.itemAt(index)
        }
        VideoFeedPreloader.preloadAround(currentAccount, items, pos, snap.preloadAhead, snap.preloadOnMetered)
        eng.onConsumed()
        pruneFeed()
    }

    private fun pruneFeed() {
        val eng = engine ?: return
        if (eng.feedSize() > 600 && currentPosition > 200) {
            val removed = eng.dropBefore(currentPosition - 2)
            if (removed > 0) {
                currentPosition -= removed
                adapter?.notifyItemRangeRemoved(0, removed)
            }
        }
    }

    private fun pauseAll() {
        val list = listView ?: return
        for (i in 0 until list.childCount) {
            (list.getChildAt(i) as? VideoFeedCell)?.pause()
        }
    }

    private fun resumePlayback() {
        if (isPaused) return
        val cell = findCell(currentPosition)
        cell?.play()
    }

    override fun onFeedUpdated(reset: Boolean) {
        AndroidUtilities.runOnUIThread {
            adapter?.notifyDataSetChanged()
            emptyView?.visibility = if ((engine?.size() ?: 0) == 0) View.VISIBLE else View.GONE
            loadingView?.visibility = View.GONE
            if (reset) {
                currentPosition = 0
                listView?.scrollToPosition(0)
                notifyShown(0)
            } else {
                settle()
            }
        }
    }

    override fun onFeedExhausted() {
        AndroidUtilities.runOnUIThread {
            loadingView?.visibility = View.GONE
            if ((engine?.size() ?: 0) <= currentPosition) {
                emptyView?.visibility = View.VISIBLE
                emptyView?.let { (it as? TextView)?.text = LocaleController.getString(R.string.InuVideoFeedExhausted) }
            }
        }
    }

    override fun didReceivedNotification(id: Int, account: Int, vararg args: Any?) {
        // engine refills itself on mediaDidLoad; nothing needed here
    }

    // cell callbacks
    private inner class CellCallbacks : VideoFeedCell.Callbacks {
        override fun onLike(message: MessageObject) {
            val dialogId = message.getDialogId()
            val result = BookmarksHelper.toggle(currentAccount, dialogId, listOf(message.id))
            val text = when (result) {
                BookmarksHelper.Result.ADDED -> LocaleController.getString(R.string.InuBookmarkAdded)
                BookmarksHelper.Result.REMOVED -> LocaleController.getString(R.string.InuBookmarkRemoved)
                BookmarksHelper.Result.LIMIT -> LocaleController.formatString(R.string.InuBookmarksLimit, BookmarksHelper.MAX_PER_CHAT)
            }
            val bulletins = BulletinFactory.of(this@VideoFeedActivity)
            val bulletin = when (result) {
                BookmarksHelper.Result.LIMIT -> bulletins.createSimpleBulletin(R.raw.error, text)
                BookmarksHelper.Result.ADDED -> bulletins.createSimpleBulletin(R.raw.saved_messages, text)
                BookmarksHelper.Result.REMOVED -> bulletins.createSimpleBulletin(R.raw.ic_delete, text)
            }
            bulletin.show()
            if (result == BookmarksHelper.Result.ADDED) engine?.recordEvent(message, "like")
            findCell(currentPosition)?.refreshLikeState()
        }

        override fun onShare(message: MessageObject) {
            showDialog(ShareAlert.createShareAlert(context, message, null, false, null, false))
        }

        override fun onJump(message: MessageObject) {
            val peer = message.messageOwner.peer_id
            val args = Bundle()
            if (peer != null && peer.channel_id != 0L) {
                args.putLong("chat_id", peer.channel_id)
            } else if (peer != null && peer.chat_id != 0L) {
                args.putLong("chat_id", peer.chat_id)
            } else {
                val dialogId = message.getDialogId()
                if (dialogId < 0) args.putLong("chat_id", -dialogId) else args.putLong("user_id", dialogId)
            }
            args.putInt("message_id", message.getRealId())
            args.putBoolean("need_remove_previous_same_chat_activity", false)
            if (org.telegram.messenger.MessagesController.getInstance(currentAccount)
                    .checkCanOpenChat(args, this@VideoFeedActivity)
            ) {
                presentFragment(ChatActivity(args))
            }
        }

        override fun onMuteChanged(muted: Boolean) {
            this@VideoFeedActivity.muted = muted
        }

        override fun onShown(message: MessageObject) {
            engine?.recordEvent(message, "show")
        }

        override fun onSwitchTo(message: MessageObject) {
            val eng = engine ?: return
            val pos = eng.jumpTo(message, currentPosition + 1)
            if (pos != currentPosition) {
                listView?.smoothScrollToPosition(pos)
            }
        }

        override fun onPlaybackState(active: Boolean) {}

        override fun isMuted(): Boolean = muted
    }

    private inner class FeedAdapter(private val context: Context) : RecyclerListView.SelectionAdapter() {
        private val callbacks = CellCallbacks()
        var pageHeight = 0

        override fun isEnabled(holder: RecyclerView.ViewHolder): Boolean = true
        override fun getItemCount(): Int = engine?.size() ?: 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val cell = VideoFeedCell(context, currentAccount, getResourceProvider(), callbacks)
            cell.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pageHeight.coerceAtLeast(1))
            return RecyclerListView.Holder(cell)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val cell = holder.itemView as? VideoFeedCell ?: return
            val mo = engine?.itemAt(position) ?: return
            cell.bind(mo, position == currentPosition)
            if (position == currentPosition && !isPaused) cell.play()
        }

        override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
            super.onViewAttachedToWindow(holder)
            val pos = holder.layoutPosition
            if (pos == currentPosition && !isPaused) (holder.itemView as? VideoFeedCell)?.play()
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            (holder.itemView as? VideoFeedCell)?.releasePlayer()
            super.onViewRecycled(holder)
        }
    }

    companion object {
        private const val MENU_MODE = 1
        private const val MENU_FILTER = 2
        private const val MENU_REFRESH = 3
    }
}
