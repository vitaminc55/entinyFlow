package desu.inugram.ui.settings

import android.content.Context
import android.view.View
import desu.inugram.helpers.InuUtils
import desu.inugram.helpers.videofeed.VideoFeedConfig
import desu.inugram.helpers.videofeed.VideoFeedEngine
import org.telegram.messenger.LocaleController
import org.telegram.messenger.R
import org.telegram.ui.Components.UItem
import org.telegram.ui.Components.UniversalAdapter

// entiny: video feed settings, sources are picked on a dedicated chat list page
class VideoFeedSettingsActivity : SettingsPageActivity() {

    private val config get() = VideoFeedConfig.getInstance(currentAccount)

    override fun getTitle(): CharSequence = LocaleController.getString(R.string.InuVideoFeed)

    override fun onResume() {
        super.onResume()
        listView?.adapter?.update(true)
    }

    override fun fillItems(items: ArrayList<UItem>, adapter: UniversalAdapter) {
        val snap = config.snapshot()

        items.add(UItem.asHeader(LocaleController.getString(R.string.InuVideoFeedSources)))
        items.add(
            mkSubPageButton(
                BTN_SOURCES,
                LocaleController.getString(R.string.InuVideoFeedSourcesPick),
                if (snap.sourcesAll)
                    LocaleController.getString(R.string.InuVideoFeedSourcesAll)
                else
                    LocaleController.formatString(R.string.InuVideoFeedSourcesCount, snap.selectedDialogIds.size)
            )
        )
        items.add(UItem.asShadow(LocaleController.getString(R.string.InuVideoFeedSourcesInfo)))

        items.add(UItem.asHeader(LocaleController.getString(R.string.InuVideoFeedDuration)))
        for (p in DURATION_PRESETS) {
            items.add(UItem.asRadio(p.id, LocaleController.getString(p.label)).setChecked(snap.minDurationSec == p.min && snap.maxDurationSec == p.max))
        }

        items.add(UItem.asHeader(LocaleController.getString(R.string.InuVideoFeedOrientation)))
        for (o in VideoFeedConfig.Orientation.entries) {
            items.add(UItem.asRadio(orientationId(o), LocaleController.getString(orientationLabel(o))).setChecked(snap.orientation == o))
        }

        items.add(UItem.asHeader(LocaleController.getString(R.string.InuVideoFeedSize)))
        for (p in SIZE_PRESETS) {
            items.add(UItem.asRadio(p.id, LocaleController.getString(p.label)).setChecked(snap.minSizeMb == p.min && snap.maxSizeMb == p.max))
        }

        items.add(UItem.asHeader(LocaleController.getString(R.string.InuVideoFeedMode)))
        for (mode in VideoFeedConfig.RankMode.entries) {
            items.add(UItem.asRadio(modeId(mode), LocaleController.getString(modeLabel(mode))).setChecked(snap.rankMode == mode))
        }

        items.add(UItem.asHeader(LocaleController.getString(R.string.InuVideoFeedNetwork)))
        items.add(UItem.asCheck(CHECK_METERED, LocaleController.getString(R.string.InuVideoFeedPreloadMetered)).setChecked(snap.preloadOnMetered))
        items.add(UItem.asShadow(null))
    }

    override fun onClick(item: UItem, view: View, position: Int, x: Float, y: Float) {
        when (item.id) {
            BTN_SOURCES -> presentFragment(VideoFeedSourcePickerActivity())
            in DURATION_IDS -> {
                val p = DURATION_PRESETS.first { it.id == item.id }
                applyConfig { update(minDurationSec = p.min, maxDurationSec = p.max) }
            }
            in ORIENTATION_IDS -> {
                val o = VideoFeedConfig.Orientation.entries[ORIENTATION_IDS.indexOf(item.id)]
                applyConfig { update(orientation = o) }
            }
            in SIZE_IDS -> {
                val p = SIZE_PRESETS.first { it.id == item.id }
                applyConfig { update(minSizeMb = p.min, maxSizeMb = p.max) }
            }
            in MODE_IDS -> {
                val m = VideoFeedConfig.RankMode.entries[MODE_IDS.indexOf(item.id)]
                applyConfig { update(rankMode = m) }
            }
            CHECK_METERED -> applyConfig { update(preloadOnMetered = !preloadOnMetered) }
        }
    }

    private fun applyConfig(change: VideoFeedConfig.() -> Unit) {
        config.change()
        VideoFeedEngine.getInstance(currentAccount).scheduleRestart()
        listView?.adapter?.update(true)
    }

    private fun orientationId(o: VideoFeedConfig.Orientation): Int = ORIENTATION_IDS[o.ordinal]
    private fun modeId(m: VideoFeedConfig.RankMode): Int = MODE_IDS[m.ordinal]

    private fun orientationLabel(o: VideoFeedConfig.Orientation): Int = when (o) {
        VideoFeedConfig.Orientation.ANY -> R.string.InuVideoFeedOrientAny
        VideoFeedConfig.Orientation.PORTRAIT -> R.string.InuVideoFeedOrientPortrait
        VideoFeedConfig.Orientation.LANDSCAPE -> R.string.InuVideoFeedOrientLandscape
    }

    private fun modeLabel(mode: VideoFeedConfig.RankMode): Int = when (mode) {
        VideoFeedConfig.RankMode.RANDOM -> R.string.InuVideoFeedModeRandom
        VideoFeedConfig.RankMode.ALGORITHM -> R.string.InuVideoFeedModeAlgo
    }

    private class RangePreset(val id: Int, val min: Int, val max: Int, val label: Int)

    companion object {
        private val BTN_SOURCES = InuUtils.generateId()
        private val CHECK_METERED = InuUtils.generateId()

        private val DURATION_PRESETS = listOf(
            RangePreset(InuUtils.generateId(), 0, 0, R.string.InuVideoFeedDurAny),
            RangePreset(InuUtils.generateId(), 0, 300, R.string.InuVideoFeedDur5m),
            RangePreset(InuUtils.generateId(), 0, 600, R.string.InuVideoFeedDur10m),
            RangePreset(InuUtils.generateId(), 0, 1800, R.string.InuVideoFeedDur30m),
            RangePreset(InuUtils.generateId(), 0, 3600, R.string.InuVideoFeedDur1h),
        )
        private val DURATION_IDS = DURATION_PRESETS.map { it.id }

        private val ORIENTATION_IDS = VideoFeedConfig.Orientation.entries.map { InuUtils.generateId() }
        private val SIZE_PRESETS = listOf(
            RangePreset(InuUtils.generateId(), 0, 0, R.string.InuVideoFeedSizeAny),
            RangePreset(InuUtils.generateId(), 0, 300, R.string.InuVideoFeedSizeSmall),
            RangePreset(InuUtils.generateId(), 0, 500, R.string.InuVideoFeedSizeMedium),
            RangePreset(InuUtils.generateId(), 0, 1024, R.string.InuVideoFeedSizeLarge),
        )
        private val SIZE_IDS = SIZE_PRESETS.map { it.id }
        private val MODE_IDS = VideoFeedConfig.RankMode.entries.map { InuUtils.generateId() }
    }
}
