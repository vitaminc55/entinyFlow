package desu.inugram.ui.videofeed

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.Typeface
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.media3.common.C
import org.telegram.messenger.AndroidUtilities
import org.telegram.messenger.DialogObject
import org.telegram.messenger.FileLoader
import org.telegram.messenger.ImageLocation
import org.telegram.messenger.MessageObject
import org.telegram.messenger.R
import org.telegram.messenger.video.VideoPlayerRewinder
import org.telegram.tgnet.TLRPC
import org.telegram.ui.ActionBar.SimpleTextView
import org.telegram.ui.ActionBar.Theme
import org.telegram.ui.AspectRatioFrameLayout
import org.telegram.tgnet.tl.TL_iv
import org.telegram.ui.Components.BackupImageView
import org.telegram.ui.Components.CubicBezierInterpolator
import org.telegram.ui.Components.GroupedPhotosListView
import org.telegram.ui.Components.LayoutHelper
import org.telegram.ui.Components.RadialProgressView
import org.telegram.ui.Components.SeekSpeedDrawable
import org.telegram.ui.Components.VideoForwardDrawable
import org.telegram.ui.Components.VideoPlayer
import org.telegram.ui.Components.VideoPlayerSeekBar
import java.io.File
import java.util.Locale

// entiny: one full-screen page of the vertical video feed; playback reuses stock VideoPlayer,
// VideoPlayerSeekBar and VideoPlayerRewinder so gestures match the in-chat player
class VideoFeedCell(
    context: Context,
    private val currentAccount: Int,
    private val resourceProvider: Theme.ResourcesProvider?,
    private val callbacks: Callbacks,
) : FrameLayout(context) {

    interface Callbacks {
        fun onLike(message: MessageObject)
        fun onShare(message: MessageObject)
        fun onJump(message: MessageObject)
        fun onMuteChanged(muted: Boolean)
        fun onShown(message: MessageObject)
        fun onSwitchTo(message: MessageObject)
        fun onPlaybackState(active: Boolean)
        fun isMuted(): Boolean
    }

    private var message: MessageObject? = null
    private var videoPlayer: VideoPlayer? = null
    private var prepared = false
    private var released = true
    private var manuallyPaused = false
    private var isCurrent = false
    private var boundKey = ""
    private var watchStart = 0L
    private var maxPosMs = 0L
    private var ticker: Runnable? = null
    private var zoomScale = 1f
    private var zoomTx = 0f
    private var zoomTy = 0f
    private var panLastX = 0f
    private var panLastY = 0f
    private var playbackSpeed = 1f
    private var zoomAnimator: ValueAnimator? = null

    private val rewinder = VideoPlayerRewinder(null)
    private val forwardDrawable = VideoForwardDrawable(false)
    private lateinit var seekSpeedDrawable: SeekSpeedDrawable
    private lateinit var seekBarHelper: VideoPlayerSeekBar

    private val aspectContainer: AspectRatioFrameLayout
    private val thumbView: BackupImageView
    private val textureView: TextureView
    private val centerPlay: ImageView
    private val buffering: RadialProgressView
    private val bottomBar: LinearLayout
    private lateinit var scrim: View
    private lateinit var rail: LinearLayout
    private lateinit var playPauseButton: ImageView
    private var controlsVisible = true
    private val hideControlsRunnable = Runnable { setControlsVisible(false) }
    private val sourceLabel: SimpleTextView
    private val captionLabel: SimpleTextView
    private val timeLabel: SimpleTextView
    private lateinit var seekBarHost: View
    private val albumStrip: GroupedPhotosListView
    private var album: desu.inugram.helpers.videofeed.VideoFeedAlbum.Album? = null
    private var pendingSwitch: MessageObject? = null
    private val switchCommitRunnable = Runnable {
        val target = pendingSwitch
        pendingSwitch = null
        target?.let(callbacks::onSwitchTo)
    }
    private val likeButton: ImageView
    private val shareButton: ImageView
    private val muteButton: ImageView
    private val jumpButton: ImageView
    private val speedButton: TextView

    init {
        setBackgroundColor(Color.BLACK)

        aspectContainer = AspectRatioFrameLayout(context)
        aspectContainer.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
        addView(aspectContainer, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT, Gravity.CENTER))

        thumbView = BackupImageView(context)
        thumbView.setAspectFit(true)
        aspectContainer.addView(thumbView, LayoutHelper.createFrameMatchParent())

        textureView = TextureView(context)
        textureView.setOpaque(false)
        aspectContainer.addView(textureView, LayoutHelper.createFrameMatchParent())

        buffering = RadialProgressView(context)
        buffering.setSize(AndroidUtilities.dp(40f))
        buffering.visibility = View.GONE
        addView(buffering, LayoutHelper.createFrame(64, 64, Gravity.CENTER))

        centerPlay = ImageView(context)
        centerPlay.setImageResource(R.drawable.ic_play)
        centerPlay.scaleType = ImageView.ScaleType.CENTER
        centerPlay.setColorFilter(Color.WHITE)
        centerPlay.visibility = View.GONE
        addView(centerPlay, LayoutHelper.createFrame(64, 64, Gravity.CENTER))

        scrim = View(context)
        scrim.setBackground(GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.TRANSPARENT, ColorUtils.setAlphaComponent(Color.BLACK, 140))
        ))
        addView(scrim, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 240, Gravity.BOTTOM))

        bottomBar = LinearLayout(context)
        bottomBar.orientation = LinearLayout.VERTICAL
        val bottomMargin = 8f + (AndroidUtilities.navigationBarHeight / AndroidUtilities.density).coerceAtLeast(20f)
        val bottomBarParams = LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.BOTTOM or Gravity.START, 16f, 0f, 16f, bottomMargin)
        addView(bottomBar, bottomBarParams)

        sourceLabel = SimpleTextView(context)
        sourceLabel.setTextSize(18)
        sourceLabel.setTypeface(Typeface.DEFAULT_BOLD)
        sourceLabel.setTextColor(Color.WHITE)
        sourceLabel.setEllipsizeByGradient(true)
        sourceLabel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        bottomBar.addView(sourceLabel, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT))

        captionLabel = SimpleTextView(context)
        captionLabel.setTextSize(16)
        captionLabel.setTextColor(Color.WHITE)
        captionLabel.setMaxLines(1)
        captionLabel.setEllipsizeByGradient(true)
        captionLabel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        bottomBar.addView(captionLabel, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 4f, 0f, 0f, 0f))

        albumStrip = GroupedPhotosListView(context, AndroidUtilities.dp(10f))
        // entiny: stock draws a translucent black bar behind thumbnails; swap its paint for a transparent one
        try {
            val paintField = GroupedPhotosListView::class.java.getDeclaredField("backgroundPaint")
            paintField.isAccessible = true
            paintField.set(albumStrip, object : Paint() {
                override fun setAlpha(alpha: Int) {}
            }.apply { color = Color.TRANSPARENT })
        } catch (ignored: Throwable) {
        }
        albumStrip.visibility = View.GONE
        albumStrip.isClickable = true
        albumStrip.setDelegate(object : GroupedPhotosListView.GroupedPhotosListViewDelegate {
            override fun getCurrentIndex(): Int = album?.currentIndex ?: 0
            override fun getCurrentAccount(): Int = this@VideoFeedCell.currentAccount
            override fun getAvatarsDialogId(): Long = 0L
            override fun getSlideshowMessageId(): Int = 0
            override fun getImagesArrLocations(): ArrayList<ImageLocation>? = null
            override fun getImagesArr(): ArrayList<MessageObject>? = album?.messages
            override fun getPageBlockArr(): List<TL_iv.PageBlock>? = null
            override fun getParentObject(): Any? = null
            override fun setCurrentIndex(index: Int) {
                pendingSwitch = album?.messages?.getOrNull(index)
                albumStrip.removeCallbacks(switchCommitRunnable)
                albumStrip.postDelayed(switchCommitRunnable, 120)
            }
            override fun onShowAnimationStart() {
                albumStrip.requestLayout()
            }
            override fun onStopScrolling() {
                commitPendingSwitch()
            }
            override fun validGroupId(groupId: Long): Boolean = true
            override fun forceAll(): Boolean = false
        })
        addView(albumStrip, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, 68, Gravity.BOTTOM))

        val seekRow = LinearLayout(context)
        seekRow.orientation = LinearLayout.HORIZONTAL
        seekRow.gravity = Gravity.CENTER_VERTICAL
        bottomBar.addView(seekRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT.toFloat(), 40f))

        seekBarHost = object : View(context) {
            override fun onDraw(canvas: Canvas) {
                seekBarHelper.draw(canvas, this)
            }

            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                seekBarHelper.setSize((w - AndroidUtilities.dp(18f)).coerceAtLeast(1), h)
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (seekBarHelper.onTouch(event.action, event.x - AndroidUtilities.dp(2f), event.y)) {
                    invalidate()
                    return true
                }
                return false
            }
        }
        seekBarHelper = VideoPlayerSeekBar(seekBarHost)
        seekBarHelper.setHorizontalPadding(AndroidUtilities.dp(2f))
        seekBarHelper.setColors(0x33ffffff.toInt(), 0x33ffffff.toInt(), Color.WHITE, Color.WHITE, Color.WHITE, 0x59ffffff.toInt())
        seekBarHelper.setDelegate(object : VideoPlayerSeekBar.SeekBarDelegate {
            override fun onSeekBarDrag(progress: Float) {
                val p = videoPlayer ?: return
                val dur = p.duration
                if (dur > 0) {
                    p.seekTo((dur * progress).toLong())
                    updateSeekUi()
                }
            }

            override fun onSeekBarContinuousDrag(progress: Float) {
                val p = videoPlayer ?: return
                val dur = p.duration
                if (dur > 0) {
                    timeLabel.text = "${formatTime((dur * progress).toLong())} / ${formatTime(dur)}"
                }
                seekBarHost.invalidate()
            }
        })
        playPauseButton = ImageView(context)
        playPauseButton.setImageResource(R.drawable.ic_play)
        playPauseButton.scaleType = ImageView.ScaleType.CENTER
        playPauseButton.setColorFilter(Color.WHITE)
        playPauseButton.setOnClickListener { togglePlayback() }
        seekRow.addView(playPauseButton, LinearLayout.LayoutParams(AndroidUtilities.dp(24f), AndroidUtilities.dp(24f)))

        seekBarHost.isClickable = true
        val barParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        barParams.setMargins(AndroidUtilities.dp(8f), 0, AndroidUtilities.dp(4f), 0)
        seekRow.addView(seekBarHost, barParams)

        timeLabel = SimpleTextView(context)
        timeLabel.setWidthWrapContent(true)
        timeLabel.setTextSize(14)
        timeLabel.setTextColor(Color.WHITE)
        timeLabel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        seekRow.addView(timeLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        rail = LinearLayout(context)
        rail.orientation = LinearLayout.VERTICAL
        rail.gravity = Gravity.CENTER_HORIZONTAL
        addView(rail, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT.toFloat(), LayoutHelper.WRAP_CONTENT.toFloat(), Gravity.END or Gravity.CENTER_VERTICAL, 0f, 0f, 12f, 0f))

        likeButton = railButton(R.drawable.msg_fave)
        likeButton.setOnClickListener { message?.let(callbacks::onLike) }
        rail.addView(likeButton, LayoutHelper.createLinear(44, 44, Gravity.CENTER_HORIZONTAL, 0, 6, 0, 6))

        shareButton = railButton(R.drawable.media_share)
        shareButton.setOnClickListener { message?.let(callbacks::onShare) }
        rail.addView(shareButton, LayoutHelper.createLinear(44, 44, Gravity.CENTER_HORIZONTAL, 0, 6, 0, 6))

        muteButton = railButton(R.drawable.media_mute)
        muteButton.setOnClickListener {
            val muted = !callbacks.isMuted()
            callbacks.onMuteChanged(muted)
            applyMute(muted)
        }
        rail.addView(muteButton, LayoutHelper.createLinear(44, 44, Gravity.CENTER_HORIZONTAL, 0, 6, 0, 6))

        speedButton = TextView(context)
        speedButton.text = "1x"
        speedButton.textSize = 13f
        speedButton.setTextColor(Color.WHITE)
        speedButton.gravity = Gravity.CENTER
        speedButton.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ColorUtils.setAlphaComponent(Color.BLACK, 60))
        }
        speedButton.setPadding(AndroidUtilities.dp(6f), AndroidUtilities.dp(4f), AndroidUtilities.dp(6f), AndroidUtilities.dp(4f))
        speedButton.setOnClickListener {
            val speeds = floatArrayOf(0.5f, 1f, 1.5f, 2f)
            var cur = speeds.indexOfFirst { kotlin.math.abs(it - playbackSpeed) < 0.01f }
            if (cur < 0) cur = 1
            playbackSpeed = speeds[(cur + 1) % speeds.size]
            videoPlayer?.setPlaybackSpeed(playbackSpeed)
            speedButton.text = speedLabel(playbackSpeed)
        }
        rail.addView(speedButton, LayoutHelper.createLinear(44, 44, Gravity.CENTER_HORIZONTAL, 0, 6, 0, 6))

        jumpButton = railButton(R.drawable.filled_open_message)
        jumpButton.setOnClickListener { message?.let(callbacks::onJump) }
        rail.addView(jumpButton, LayoutHelper.createLinear(44, 44, Gravity.CENTER_HORIZONTAL, 0, 6, 0, 6))

        val speedHost = object : View(context) {
            override fun onDraw(canvas: Canvas) {
                seekSpeedDrawable.setBounds(0, 0, width, height)
                seekSpeedDrawable.draw(canvas)
                forwardDrawable.setBounds(aspectContainer.left, aspectContainer.top, aspectContainer.right, aspectContainer.bottom)
                forwardDrawable.draw(canvas)
            }
        }
        addView(speedHost, LayoutHelper.createFrameMatchParent())
        seekSpeedDrawable = SeekSpeedDrawable({ speedHost.invalidate() }, false, false)
        forwardDrawable.setDelegate(object : VideoForwardDrawable.VideoForwardDrawableDelegate {
            override fun onAnimationEnd() {}
            override fun invalidate() {
                speedHost.invalidate()
            }
        })

        val gesture = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val r = AndroidUtilities.dp(50f)
                if (centerPlay.visibility == View.VISIBLE &&
                    kotlin.math.abs(e.x - width / 2f) < r && kotlin.math.abs(e.y - height / 2f) < r
                ) {
                    togglePlayback()
                    if (videoPlayer?.isPlaying() == true) scheduleControlsHide() else AndroidUtilities.cancelRunOnUIThread(hideControlsRunnable)
                    return true
                }
                setControlsVisible(!controlsVisible)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val w = width.coerceAtLeast(1)
                val x = e.x
                if (x < w / 3f || x >= w * 2f / 3f) {
                    val p = videoPlayer ?: return false
                    if (!p.isPlayerPrepared()) return false
                    val dur = p.duration
                    val pos = p.currentPosition
                    if (dur <= 15000 || pos == C.TIME_UNSET) return false
                    val forward = x >= w * 2f / 3f
                    if (forward && dur - pos <= 10000) return false
                    val target = (pos + if (forward) 10_000L else -10_000L).coerceIn(0L, dur)
                    if (target == pos) return false
                    forwardDrawable.setOneShootAnimation(true)
                    forwardDrawable.setLeftSide(!forward)
                    forwardDrawable.addTime(10_000L)
                    speedHost.invalidate()
                    p.seekTo(target)
                    updateSeekUi()
                    return true
                }
                if (zoomScale <= 1f) {
                    animateZoomTo(3f, (width / 2f - x) * 2f, (height / 2f - e.y) * 2f)
                } else {
                    animateZoomTo(1f, 0f, 0f)
                }
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                val p = videoPlayer ?: return
                val dur = p.duration
                if (!p.isPlayerPrepared() || dur == C.TIME_UNSET || dur < 8000) return
                val forward = e.x > width / 3f
                rewinder.startRewind(p, forward, e.x, playbackSpeed, seekSpeedDrawable)
            }
        })
        val scaleGesture = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                zoomAnimator?.cancel()
                zoomScale = (zoomScale * detector.scaleFactor).coerceIn(1f, 4f)
                if (zoomScale <= 1f) {
                    zoomScale = 1f
                    zoomTx = 0f
                    zoomTy = 0f
                }
                applyZoom()
                return true
            }
        })
        setOnTouchListener { _, ev ->
            gesture.onTouchEvent(ev)
            scaleGesture.onTouchEvent(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    panLastX = ev.x
                    panLastY = ev.y
                    if (zoomScale > 1f) parent?.requestDisallowInterceptTouchEvent(true)
                    if (controlsVisible && videoPlayer?.isPlaying() == true) {
                        AndroidUtilities.cancelRunOnUIThread(hideControlsRunnable)
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (rewinder.rewinding) {
                        rewinder.setX(ev.x)
                    }
                    if (zoomScale > 1f && ev.pointerCount == 1) {
                        zoomTx += ev.x - panLastX
                        zoomTy += ev.y - panLastY
                        applyZoom()
                    }
                    panLastX = ev.x
                    panLastY = ev.y
                    if (zoomScale > 1f || scaleGesture.isInProgress || ev.pointerCount > 1) {
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    performClick()
                    if (rewinder.rewinding) {
                        rewinder.cancelRewind()
                    }
                    if (controlsVisible && videoPlayer?.isPlaying() == true) {
                        scheduleControlsHide()
                    }
                }
            }
            true
        }
        isClickable = true
    }

    private fun applyZoom() {
        aspectContainer.scaleX = zoomScale
        aspectContainer.scaleY = zoomScale
        aspectContainer.pivotX = aspectContainer.width / 2f
        aspectContainer.pivotY = aspectContainer.height / 2f
        val maxX = (aspectContainer.width * (zoomScale - 1f) / 2f).coerceAtLeast(0f)
        val maxY = (aspectContainer.height * (zoomScale - 1f) / 2f).coerceAtLeast(0f)
        aspectContainer.translationX = zoomTx.coerceIn(-maxX, maxX)
        aspectContainer.translationY = zoomTy.coerceIn(-maxY, maxY)
    }

    private fun animateZoomTo(targetScale: Float, targetTx: Float, targetTy: Float) {
        zoomAnimator?.cancel()
        val s = targetScale.coerceIn(1f, 4f)
        val maxX = aspectContainer.width * (s - 1f) / 2f
        val maxY = aspectContainer.height * (s - 1f) / 2f
        val tx = targetTx.coerceIn(-maxX, maxX)
        val ty = targetTy.coerceIn(-maxY, maxY)
        val fromS = zoomScale
        val fromX = zoomTx
        val fromY = zoomTy
        if (kotlin.math.abs(fromS - s) < 0.01f && kotlin.math.abs(fromX - tx) < 1f && kotlin.math.abs(fromY - ty) < 1f) {
            zoomScale = s
            zoomTx = tx
            zoomTy = ty
            applyZoom()
            return
        }
        zoomAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 300
            interpolator = CubicBezierInterpolator.EASE_OUT_QUINT
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                zoomScale = fromS + (s - fromS) * t
                zoomTx = fromX + (tx - fromX) * t
                zoomTy = fromY + (ty - fromY) * t
                applyZoom()
            }
            start()
        }
    }

    private fun resetZoom() {
        zoomAnimator?.cancel()
        zoomScale = 1f
        zoomTx = 0f
        zoomTy = 0f
        applyZoom()
    }

    private fun railButton(res: Int): ImageView {
        val iv = ImageView(context)
        iv.setImageResource(res)
        iv.scaleType = ImageView.ScaleType.CENTER
        iv.setColorFilter(Color.WHITE)
        iv.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ColorUtils.setAlphaComponent(Color.BLACK, 60))
        }
        iv.setPadding(AndroidUtilities.dp(10f), AndroidUtilities.dp(10f), AndroidUtilities.dp(10f), AndroidUtilities.dp(10f))
        return iv
    }

    fun bind(mo: MessageObject, current: Boolean) {
        val key = mo.getDialogId().toString() + ":" + mo.id
        val same = key == boundKey && message === mo
        message = mo
        boundKey = key
        isCurrent = current
        released = false

        val doc = mo.getDocument()
        if (doc != null) {
            val thumb = FileLoader.getClosestPhotoSizeWithSize(doc.thumbs, 720)
            if (thumb != null) {
                thumbView.setImage(
                    ImageLocation.getForDocument(thumb, doc), "720_1280",
                    ImageLocation.getForDocument(doc), "b",
                    null, null, null, 0, mo
                )
            } else {
                thumbView.setImage(ImageLocation.getForDocument(doc), "720_1280", null as Drawable?, mo)
            }
            thumbView.visibility = View.VISIBLE
            val attr = videoAttr(doc)
            val w = attr?.w ?: thumb?.w ?: 0
            val h = attr?.h ?: thumb?.h ?: 0
            if (w > 0 && h > 0) {
                aspectContainer.setAspectRatio(w.toFloat() / h.toFloat(), 0)
            }
        }

        sourceLabel.text = DialogObject.getName(currentAccount, mo.getDialogId())
        val caption = mo.caption?.toString() ?: mo.messageText?.toString() ?: ""
        captionLabel.text = caption
        captionLabel.visibility = if (caption.isEmpty()) View.GONE else View.VISIBLE

        likeButton.setColorFilter(if (desu.inugram.helpers.chat.BookmarksHelper.isBookmarked(currentAccount, mo.getDialogId(), mo.id)) Color.rgb(255, 90, 120) else Color.WHITE)
        applyMute(callbacks.isMuted())
        playbackSpeed = 1f
        speedButton.text = speedLabel(1f)

        controlsVisible = true
        bottomBar.alpha = 1f
        bottomBar.translationY = 0f
        bottomBar.visibility = View.VISIBLE
        scrim.alpha = 1f
        scrim.visibility = View.VISIBLE
        rail.alpha = 1f
        rail.visibility = View.VISIBLE
        AndroidUtilities.cancelRunOnUIThread(hideControlsRunnable)

        if (!same) {
            prepared = false
            manuallyPaused = false
            watchStart = 0L
            maxPosMs = 0L
            resetZoom()
        }
        if (current) {
            ensurePlayer()
        } else {
            hideAlbumStrip()
        }
    }

    private fun showAlbumStrip() {
        val mo = message ?: return hideAlbumStrip()
        album = null
        albumStrip.clear()
        albumStrip.visibility = View.GONE
        desu.inugram.helpers.videofeed.VideoFeedAlbum.get(currentAccount, mo) { result ->
            if (!isCurrent || message !== mo) return@get
            album = result
            if (result != null) {
                albumStrip.fillList()
                updateAlbumStripVisibility()
            }
        }
    }

    private fun hideAlbumStrip() {
        album = null
        pendingSwitch = null
        albumStrip.removeCallbacks(switchCommitRunnable)
        albumStrip.clear()
        albumStrip.visibility = View.GONE
    }

    private fun updateAlbumStripVisibility() {
        albumStrip.visibility = if (album != null && controlsVisible) View.VISIBLE else View.GONE
    }

    private fun setControlsVisible(visible: Boolean) {
        if (controlsVisible == visible) {
            if (visible) scheduleControlsHide()
            return
        }
        controlsVisible = visible
        val alpha = if (visible) 1f else 0f
        val dy = if (visible) 0f else AndroidUtilities.dp(16f).toFloat()
        bottomBar.animate().cancel()
        scrim.animate().cancel()
        rail.animate().cancel()
        bottomBar.animate().alpha(alpha).translationY(dy).setDuration(200).withEndAction {
            if (!controlsVisible) bottomBar.visibility = View.INVISIBLE
        }.start()
        scrim.animate().alpha(alpha).setDuration(200).withEndAction {
            if (!controlsVisible) scrim.visibility = View.INVISIBLE
        }.start()
        rail.animate().alpha(alpha).setDuration(200).withEndAction {
            if (!controlsVisible) rail.visibility = View.INVISIBLE
        }.start()
        if (visible) {
            bottomBar.visibility = View.VISIBLE
            scrim.visibility = View.VISIBLE
            rail.visibility = View.VISIBLE
            updateAlbumStripVisibility()
            scheduleControlsHide()
        } else {
            updateAlbumStripVisibility()
            AndroidUtilities.cancelRunOnUIThread(hideControlsRunnable)
        }
    }

    private fun scheduleControlsHide() {
        if (videoPlayer?.isPlaying() != true) return
        AndroidUtilities.cancelRunOnUIThread(hideControlsRunnable)
        AndroidUtilities.runOnUIThread(hideControlsRunnable, 3000)
    }

    private fun commitPendingSwitch() {
        albumStrip.removeCallbacks(switchCommitRunnable)
        val target = pendingSwitch
        pendingSwitch = null
        hideAlbumStrip()
        target?.let(callbacks::onSwitchTo)
    }

    private fun videoAttr(doc: TLRPC.Document): TLRPC.TL_documentAttributeVideo? {
        for (a in doc.attributes) {
            if (a is TLRPC.TL_documentAttributeVideo) return a
        }
        return null
    }

    fun ensurePlayer() {
        if (videoPlayer != null || released) return
        val mo = message ?: return
        val player = VideoPlayer()
        videoPlayer = player
        player.setTextureView(textureView)
        player.handleAudioFocus(true)
        player.setLooping(true)
        player.setMute(callbacks.isMuted())
        player.setDelegate(object : VideoPlayer.VideoPlayerDelegate {
            override fun onStateChanged(playWhenReady: Boolean, playbackState: Int) {
                AndroidUtilities.runOnUIThread {
                    buffering.visibility = if (player.isBuffering() && player.isPlaying()) View.VISIBLE else View.GONE
                    centerPlay.visibility = if (!player.isPlaying() && player.isPlayerPrepared()) View.VISIBLE else View.GONE
                    centerPlay.setImageResource(if (player.isPlaying()) R.drawable.ic_pause else R.drawable.ic_play)
                    playPauseButton.setImageResource(if (player.isPlaying()) R.drawable.ic_pause else R.drawable.ic_play)
                    if (playWhenReady) {
                        startTicker()
                        scheduleControlsHide()
                    } else {
                        stopTicker()
                        AndroidUtilities.cancelRunOnUIThread(hideControlsRunnable)
                    }
                }
            }

            override fun onError(p: VideoPlayer, e: Exception) {
                AndroidUtilities.runOnUIThread {
                    buffering.visibility = View.GONE
                    thumbView.visibility = View.VISIBLE
                }
            }

            override fun onVideoSizeChanged(width: Int, height: Int, unappliedRotationDegrees: Int, pixelWidthHeightRatio: Float) {
                if (width > 0 && height > 0) {
                    val w = width * pixelWidthHeightRatio
                    aspectContainer.setAspectRatio(w / height, unappliedRotationDegrees)
                }
            }

            override fun onRenderedFirstFrame() {
                AndroidUtilities.runOnUIThread {
                    thumbView.visibility = View.GONE
                    buffering.visibility = View.GONE
                }
            }
        })
        prepare(player, mo)
    }

    private fun prepare(player: VideoPlayer, mo: MessageObject) {
        if (prepared) return
        prepared = true
        val media = mo.messageOwner.media
        val original = mo.getDocument()
        val file = localFile(mo, original)
        if (file != null) {
            try {
                player.preparePlayer(android.net.Uri.fromFile(file), "other", FileLoader.PRIORITY_HIGH, 0L)
                return
            } catch (_: Throwable) {
            }
        }
        try {
            val qualities = if (media != null) {
                VideoPlayer.getQualities(currentAccount, media, false)
            } else if (original != null) {
                VideoPlayer.getQualities(currentAccount, original, ArrayList(), 0, false)
            } else {
                ArrayList()
            }
            if (qualities.isNotEmpty()) {
                player.preparePlayer(qualities, VideoPlayer.getSavedQuality(qualities, mo))
                return
            }
        } catch (_: Throwable) {
        }
        prepared = false
    }

    private fun localFile(mo: MessageObject, doc: TLRPC.Document?): File? {
        if (doc == null) return null
        var f = FileLoader.getInstance(currentAccount).getPathToAttach(doc, false)
        if (f == null || !f.exists()) f = FileLoader.getInstance(currentAccount).getPathToAttach(doc, true)
        if (f != null && f.exists()) return f
        val attachPath = mo.messageOwner.attachPath
        if (!attachPath.isNullOrEmpty()) {
            val p = File(attachPath)
            if (p.exists()) return p
        }
        return null
    }

    fun play() {
        if (videoPlayer == null) {
            released = false
            ensurePlayer()
        }
        val p = videoPlayer ?: return
        if (manuallyPaused) return
        p.setPlayWhenReady(true)
        callbacks.onPlaybackState(true)
    }

    fun pause(snap: Boolean = false) {
        val p = videoPlayer ?: return
        p.setPlayWhenReady(false)
        if (snap) {
            recordWatch()
            engineRecord("skip")
        }
        callbacks.onPlaybackState(false)
    }

    fun togglePlayback() {
        val p = videoPlayer
        if (p == null || !p.isPlayerPrepared()) {
            play()
            return
        }
        if (p.isPlaying()) {
            manuallyPaused = true
            pause()
        } else {
            manuallyPaused = false
            p.setPlayWhenReady(true)
            callbacks.onPlaybackState(true)
        }
    }

    private fun applyMute(muted: Boolean) {
        videoPlayer?.setMute(muted)
        muteButton.setImageResource(if (muted) R.drawable.media_unmute else R.drawable.media_mute)
    }

    private fun startTicker() {
        stopTicker()
        val r = object : Runnable {
            override fun run() {
                updateSeekUi()
                val p = videoPlayer ?: return
                if (p.isPlaying()) {
                    AndroidUtilities.runOnUIThread(this, 250)
                }
            }
        }
        ticker = r
        AndroidUtilities.runOnUIThread(r, 250)
    }

    private fun stopTicker() {
        ticker?.let { AndroidUtilities.cancelRunOnUIThread(it) }
        ticker = null
    }

    private fun updateSeekUi() {
        val p = videoPlayer ?: return
        val dur = p.duration
        val pos = p.currentPosition
        if (dur > 0) {
            seekBarHelper.setProgress(pos.toFloat() / dur)
            seekBarHelper.setBufferedProgress(p.bufferedPosition.toFloat() / dur)
            timeLabel.text = "${formatTime(pos)} / ${formatTime(dur)}"
            if (pos > maxPosMs) maxPosMs = pos
        }
        seekBarHost.invalidate()
    }

    fun onPageShown() {
        watchStart = SystemClock.elapsedRealtime()
        isCurrent = true
        message?.let { callbacks.onShown(it) }
        showAlbumStrip()
        play()
        scheduleControlsHide()
    }

    fun onPageHidden() {
        hideAlbumStrip()
        AndroidUtilities.cancelRunOnUIThread(hideControlsRunnable)
        recordWatch()
        if (rewinder.rewinding) rewinder.cancelRewind()
        pause()
        val p = videoPlayer
        val dur = p?.duration ?: 0L
        val completed = dur > 0 && maxPosMs >= dur * 0.85
        message?.let { engineRecord(if (completed) "complete" else "skip", it) }
        maxPosMs = 0L
    }

    private fun recordWatch() {
        val mo = message ?: return
        val elapsed = if (watchStart > 0) SystemClock.elapsedRealtime() - watchStart else 0L
        watchStart = 0L
        if (elapsed > 800) {
            desu.inugram.helpers.videofeed.VideoFeedSignals.tickWatch(currentAccount, mo.getDialogId(), mo.id, elapsed)
        }
    }

    private fun engineRecord(event: String, mo: MessageObject? = message) {
        mo?.let { desu.inugram.helpers.videofeed.VideoFeedEngine.getInstance(currentAccount).recordEvent(it, event) }
    }

    fun releasePlayer() {
        zoomAnimator?.cancel()
        stopTicker()
        AndroidUtilities.cancelRunOnUIThread(hideControlsRunnable)
        hideAlbumStrip()
        recordWatch()
        if (rewinder.rewinding) {
            rewinder.cancelRewind()
        }
        val p = videoPlayer
        videoPlayer = null
        prepared = false
        if (p != null) {
            try {
                p.releasePlayer(true)
            } catch (_: Throwable) {
            }
        }
        released = true
        callbacks.onPlaybackState(false)
    }

    fun isPlayerActive(): Boolean = videoPlayer?.isPlaying() == true

    fun refreshLikeState() {
        val mo = message ?: return
        likeButton.setColorFilter(
            if (desu.inugram.helpers.chat.BookmarksHelper.isBookmarked(currentAccount, mo.getDialogId(), mo.id))
                Color.rgb(255, 90, 120) else Color.WHITE
        )
    }

    private fun speedLabel(speed: Float): String {
        return if (kotlin.math.abs(speed - speed.toInt()) < 0.01f) "${speed.toInt()}x" else "${speed}x"
    }

    private fun formatTime(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val lp = albumStrip.layoutParams as? FrameLayout.LayoutParams ?: return
        val want = height - bottomBar.top
        if (lp.bottomMargin != want) {
            lp.bottomMargin = want
            albumStrip.layoutParams = lp
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        releasePlayer()
    }
}
