package desu.inugram.ui.settings

import android.content.Context
import android.view.View
import desu.inugram.helpers.videofeed.VideoFeedConfig
import desu.inugram.helpers.videofeed.VideoFeedEngine
import org.telegram.messenger.DialogObject
import org.telegram.messenger.LocaleController
import org.telegram.messenger.MessagesController
import org.telegram.messenger.R
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.ActionBar
import org.telegram.ui.ActionBar.ActionBarMenuItem
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter
import java.util.Locale

// entiny: multi-select page for video feed sources, groups and channels only
class VideoFeedSourcePickerActivity : SettingsPageActivity() {

    private val chats = ArrayList<TLRPC.Chat>()
    private var otherItem: ActionBarMenuItem? = null
    private var query: String? = null
    private var searching = false

    private val config get() = VideoFeedConfig.getInstance(currentAccount)

    // dialog ids of every eligible group/channel; an empty stored selection means "all of these"
    private val allIds = HashSet<Long>()

    override fun getTitle(): CharSequence = LocaleController.getString(R.string.InuVideoFeedSources)

    override fun createView(context: Context): View {
        val view = super.createView(context)
        reloadChats()
        simpleActionBar.setActionBarMenuOnItemClick(object : ActionBar.ActionBarMenuOnItemClick() {
            override fun onItemClick(id: Int) {
                when (id) {
                    -1 -> finishFragment()
                    MENU_SELECT_ALL -> setAll(true)
                    MENU_DESELECT_ALL -> setAll(false)
                }
            }
        })
        addSearch(MENU_SEARCH, Locale.ROOT, trim = true, onExpand = { expanded ->
            searching = expanded
            if (expanded) {
                otherItem?.visibility = View.GONE
            } else {
                query = null
                otherItem?.visibility = View.VISIBLE
                listView?.adapter?.update(true)
            }
        }) {
            query = it
            listView?.adapter?.update(true)
        }
        otherItem = simpleActionBar.createMenu().addItem(MENU_OTHER, R.drawable.ic_ab_other).also {
            it.addSubItem(MENU_SELECT_ALL, R.drawable.msg_select, LocaleController.getString(R.string.SelectAll))
            it.addSubItem(MENU_DESELECT_ALL, R.drawable.msg_cancel, LocaleController.getString(R.string.DeselectAll))
        }
        return view
    }

    override fun onBackPressed(invoked: Boolean): Boolean {
        if (!searching) return super.onBackPressed(invoked)
        if (invoked) simpleActionBar.closeSearchField()
        return false
    }

    private fun reloadChats() {
        chats.clear()
        allIds.clear()
        val messagesController = MessagesController.getInstance(currentAccount)
        for (dialog in messagesController.getAllDialogs()) {
            if (!DialogObject.isChatDialog(dialog.id) || dialog.top_message == 0) continue
            val chat = messagesController.getChat(-dialog.id) ?: continue
            if (chat is TLRPC.TL_chatForbidden || chat is TLRPC.TL_channelForbidden) continue
            chats.add(chat)
            allIds.add(dialog.id)
        }
        chats.sortBy { it.title?.lowercase(Locale.ROOT) ?: "" }
        listView?.adapter?.update(true)
    }

    private fun effectiveIds(): Set<Long> = if (config.sourcesAll) allIds else config.selectedDialogIds

    private fun isChecked(dialogId: Long): Boolean = effectiveIds().contains(dialogId)

    private fun toggle(chat: TLRPC.Chat) {
        val dialogId = -chat.id
        val next = effectiveIds().toMutableSet()
        if (!next.remove(dialogId)) next.add(dialogId)
        when {
            next == allIds -> config.update(sourcesAll = true, selectedDialogIds = emptySet())
            next.isEmpty() -> config.update(sourcesAll = false, selectedDialogIds = emptySet())
            else -> config.update(sourcesAll = false, selectedDialogIds = next)
        }
        VideoFeedEngine.getInstance(currentAccount).scheduleRestart()
        listView?.adapter?.update(true)
    }

    private fun setAll(select: Boolean) {
        if (select) config.update(sourcesAll = true, selectedDialogIds = emptySet())
        else config.update(sourcesAll = false, selectedDialogIds = emptySet())
        VideoFeedEngine.getInstance(currentAccount).scheduleRestart()
        listView?.adapter?.update(true)
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        val q = query
        var shown = 0
        for (chat in chats) {
            if (!q.isNullOrEmpty() && chat.title?.lowercase(Locale.ROOT)?.contains(q) != true) continue
            val dialogId = -chat.id.toLong()
            items.add(UItem.asUserCheckbox((CHAT_BASE - chat.id).toInt(), chat).setChecked(isChecked(dialogId)))
            shown++
        }
        if (shown == 0) {
            items.add(UItem.asShadow(LocaleController.getString(if (q.isNullOrEmpty()) R.string.InuVideoFeedNoSources else R.string.InuVideoFeedNoSourceMatch)))
        } else {
            items.add(UItem.asShadow(LocaleController.getString(R.string.InuVideoFeedSourcesInfo)))
        }
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        val chat = item.`object` as? TLRPC.Chat ?: return
        toggle(chat)
        (listView?.findViewByItemId(item.id) as? org.telegram.ui.Cells.CheckBoxCell)?.setChecked(isChecked(-chat.id), true)
    }

    companion object {
        private const val CHAT_BASE = 100_000
        private const val MENU_SEARCH = 0
        private const val MENU_SELECT_ALL = 1
        private const val MENU_DESELECT_ALL = 2
        private const val MENU_OTHER = 3
    }
}
