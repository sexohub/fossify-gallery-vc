package org.fossify.gallery.helpers

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager.widget.PagerAdapter
import androidx.viewpager.widget.ViewPager
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.bumptech.glide.request.RequestOptions
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getDuration
import org.fossify.commons.extensions.getMimeType
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.isVideoFast
import org.fossify.commons.extensions.updatePaddingWithBase
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.R
import org.fossify.gallery.activities.SettingsActivity
import org.fossify.gallery.adapters.ShareTargetsAdapter
import org.fossify.gallery.databinding.ViewShareSheetBinding
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.getFormattedDuration
import org.fossify.gallery.models.ShareTarget
import java.io.File
import kotlin.math.abs

@Suppress("TooManyFunctions")
class ShareSheetController(
    private val activity: AppCompatActivity,
    items: List<String>,
    initialSelection: List<String>,
    initialPath: String?,
    private val onDismiss: () -> Unit
) {
    companion object {
        private const val ITEMS_PER_PAGE = 8
        private const val GRID_COLUMN_COUNT = 4
        private const val MAX_PREVIEW_SIZE = 1080
        private const val DIM_ALPHA = 0.96f
        private const val OPEN_DURATION = 260L
        private const val CLOSE_DURATION = 220L
        private const val PRIVACY_ANIMATION_DURATION = 160L
        private const val INACTIVE_DOT_ALPHA = 80
        private const val DRAG_HANDLE_ALPHA = 70
        private const val DRAG_DISMISS_PROGRESS = 0.65f
        private const val ANIMATION_EPSILON = 0.001f
        private const val ICON_TILE_TINT_FRACTION = 0.12f
        private const val EMPTY_SELECTION_ALPHA = 0.4f
        private const val CHECK_STROKE_DP = 2
        private const val CHECK_UNSELECTED_ALPHA = 140
    }

    private val binding = ViewShareSheetBinding.inflate(LayoutInflater.from(activity))
    private val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content)
    private val textColor = activity.getProperTextColor()
    private val panelColor = activity.getProperBackgroundColor()
    private val primaryColor = activity.getProperPrimaryColor()
    private val dotColor = textColor

    private val mediaItems = ArrayList<String>()
    private val selectedPaths = LinkedHashSet<String>()
    private val targets = ArrayList<ShareTarget>()
    private val dots = ArrayList<View>()
    private var mCurrentIndex = 0
    private var mPanelHeight = 0
    private var mProgress = 0f
    private var mIsAttached = false
    private var mIsDismissing = false
    private var mIsSharing = false
    private var mPrivacyOpen = false
    private var mAnimator: ValueAnimator? = null
    private var mTouchDownY = 0f
    private var mDragStartProgress = 0f
    private var mIsDraggingDown = false
    private var mTargetsRequestId = 0
    private var mTargetMime = ""

    private val dragDownListener = View.OnTouchListener { _, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mTouchDownY = event.rawY
                mDragStartProgress = mProgress
                mIsDraggingDown = true
            }

            MotionEvent.ACTION_MOVE -> {
                if (mIsDraggingDown) {
                    val dy = (event.rawY - mTouchDownY).coerceAtLeast(0f)
                    val panelHeight = if (mPanelHeight > 0) mPanelHeight else 1
                    mAnimator?.cancel()
                    mAnimator = null
                    applyProgress(mDragStartProgress - dy / panelHeight)
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mIsDraggingDown) {
                    mIsDraggingDown = false
                    if (event.actionMasked == MotionEvent.ACTION_CANCEL || mProgress < DRAG_DISMISS_PROGRESS) {
                        dismiss()
                    } else {
                        expand()
                    }
                }
            }
        }
        false
    }

    val isDismissing: Boolean
        get() = mIsDismissing

    val isBusy: Boolean
        get() = mIsSharing

    init {
        prepareInitialSelection(items, initialSelection, initialPath)
        setupSheet()
        setupPrivacyPanel()
        setupPreviewPager()
        updateSelectionUi(forceTargets = true)
    }

    private fun prepareInitialSelection(
        items: List<String>,
        initialSelection: List<String>,
        initialPath: String?
    ) {
        items.forEach { path ->
            if (path.isNotEmpty()) {
                mediaItems.add(path)
            }
        }
        initialSelection.forEach { path ->
            if (path.isNotEmpty()) {
                selectedPaths.add(path)
                if (!mediaItems.contains(path)) {
                    mediaItems.add(path)
                }
            }
        }
        if (selectedPaths.isEmpty() && !initialPath.isNullOrEmpty()) {
            selectedPaths.add(initialPath)
            if (!mediaItems.contains(initialPath)) {
                mediaItems.add(initialPath)
            }
        }
        val requestedIndex = if (!initialPath.isNullOrEmpty()) {
            mediaItems.indexOf(initialPath)
        } else {
            mediaItems.indexOf(selectedPaths.firstOrNull().orEmpty())
        }
        mCurrentIndex = requestedIndex.takeIf { it >= 0 } ?: 0
    }

    private fun setupSheet() {
        binding.shareSheetPanel.backgroundTintList = ColorStateList.valueOf(panelColor)
        binding.shareSheetTitle.setTextColor(Color.WHITE)
        binding.shareSheetPrivacy.setTextColor(primaryColor)
        binding.shareSheetBack.applyColorFilter(Color.WHITE)
        binding.shareSheetBack.setOnClickListener { dismiss() }
        binding.shareSheetPrivacy.setOnClickListener { showPrivacyPanel() }
        binding.shareSheetDragHandle.backgroundTintList =
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(textColor, DRAG_HANDLE_ALPHA))

        binding.root.setOnClickListener {
            if (!mIsDraggingDown) {
                dismiss()
            }
        }
        binding.root.setOnTouchListener(dragDownListener)
        binding.shareSheetHeader.setOnTouchListener(dragDownListener)
        binding.shareSheetHeader.setOnClickListener { }
        binding.shareSheetPanel.setOnTouchListener(dragDownListener)
        binding.shareSheetPanel.setOnClickListener { }
        binding.shareSheetTargetsPager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) {
                updateDots(position)
            }
        })

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            binding.shareSheetHeader.updatePaddingWithBase(top = bars.top, left = bars.left, right = bars.right)
            binding.shareSheetPanel.updatePaddingWithBase(bottom = bars.bottom, left = bars.left, right = bars.right)
            binding.sharePrivacyPanel.updatePaddingWithBase(bottom = bars.bottom, left = bars.left, right = bars.right)
            insets
        }

        binding.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (binding.shareSheetPanel.height > 0) {
                val previousHeight = mPanelHeight
                mPanelHeight = binding.shareSheetPanel.height
                if (previousHeight != mPanelHeight) {
                    applyProgress(mProgress)
                }
            }
        }

        binding.root.visibility = View.INVISIBLE
        contentRoot.addView(
            binding.root,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        mIsAttached = true
        ViewCompat.requestApplyInsets(binding.root)
    }

    private fun setupPrivacyPanel() {
        binding.sharePrivacyPanel.backgroundTintList = ColorStateList.valueOf(panelColor)
        binding.sharePrivacyAccept.backgroundTintList = ColorStateList.valueOf(primaryColor)
        stylePrivacySwitchesMonochrome()
        binding.sharePrivacyLocationSwitch.isChecked = activity.config.shareStripLocation
        binding.sharePrivacyMetadataSwitch.isChecked = activity.config.shareStripMetadata
        binding.sharePrivacyLocationSwitch.setOnCheckedChangeListener { _, checked ->
            activity.config.shareStripLocation = checked
        }
        binding.sharePrivacyMetadataSwitch.setOnCheckedChangeListener { _, checked ->
            activity.config.shareStripMetadata = checked
        }
        binding.sharePrivacyLocationRow.setOnClickListener {
            binding.sharePrivacyLocationSwitch.toggle()
        }
        binding.sharePrivacyMetadataRow.setOnClickListener {
            binding.sharePrivacyMetadataSwitch.toggle()
        }
        binding.sharePrivacyAccept.setOnClickListener { hidePrivacyPanel() }
        binding.sharePrivacyDim.setOnClickListener { hidePrivacyPanel() }
        binding.sharePrivacyPanel.setOnClickListener { }
        binding.sharePrivacySettingsLink.setOnClickListener {
            hidePrivacyPanel()
            dismiss(animated = false)
            activity.startActivity(Intent(activity, SettingsActivity::class.java))
        }
    }

    private fun stylePrivacySwitchesMonochrome() {
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(-android.R.attr.state_checked)
        )
        val thumbColors = ColorStateList(states, intArrayOf(Color.BLACK, Color.WHITE))
        val trackColors = ColorStateList(states, intArrayOf(Color.WHITE, Color.DKGRAY))
        listOf(
            binding.sharePrivacyLocationSwitch,
            binding.sharePrivacyMetadataSwitch
        ).forEach { switchView ->
            switchView.setShowCheckmark(false)
            switchView.setThumbTintList(thumbColors)
            switchView.setTrackTintList(trackColors)
        }
    }

    private fun setupPreviewPager() {
        val pager = binding.shareSheetPreviewPager
        pager.adapter = PreviewPagerAdapter()
        pager.offscreenPageLimit = 1
        pager.setPageMargin(activity.resources.getDimensionPixelSize(R.dimen.share_preview_page_margin))
        pager.addOnPageChangeListener(object : ViewPager.SimpleOnPageChangeListener() {
            override fun onPageSelected(position: Int) {
                mCurrentIndex = position
            }
        })
        if (mCurrentIndex in mediaItems.indices) {
            pager.currentItem = mCurrentIndex
        }
    }

    private fun showPrivacyPanel() {
        if (mIsDismissing || mPrivacyOpen) {
            return
        }
        mPrivacyOpen = true
        binding.sharePrivacyLocationSwitch.isChecked = activity.config.shareStripLocation
        binding.sharePrivacyMetadataSwitch.isChecked = activity.config.shareStripMetadata
        binding.sharePrivacyOverlay.beVisible()
        binding.sharePrivacyOverlay.alpha = 0f
        binding.sharePrivacyOverlay.animate()
            .alpha(1f)
            .setDuration(PRIVACY_ANIMATION_DURATION)
            .start()
    }

    private fun hidePrivacyPanel() {
        if (!mPrivacyOpen) {
            return
        }
        mPrivacyOpen = false
        binding.sharePrivacyOverlay.animate().cancel()
        binding.sharePrivacyOverlay.beGone()
    }

    fun closePrivacyIfOpen(): Boolean {
        if (!mPrivacyOpen) {
            return false
        }
        hidePrivacyPanel()
        return true
    }

    fun show() {
        if (!mIsAttached) {
            return
        }
        animateTo(1f, OPEN_DURATION, DecelerateInterpolator())
    }

    fun updateProgress(progress: Float) {
        if (!mIsAttached) {
            return
        }
        mAnimator?.cancel()
        mAnimator = null
        applyProgress(progress)
    }

    fun expand() {
        if (!mIsAttached) {
            return
        }
        animateTo(1f, OPEN_DURATION, DecelerateInterpolator())
    }

    fun dismiss(animated: Boolean = true) {
        if (!mIsAttached || mIsDismissing) {
            return
        }
        mIsDismissing = true
        if (animated) {
            animateTo(0f, CLOSE_DURATION, AccelerateInterpolator()) {
                detach()
            }
        } else {
            detach()
        }
    }

    private fun applyProgress(progress: Float) {
        val clamped = progress.coerceIn(0f, 1f)
        mProgress = clamped
        if (!mIsAttached) {
            return
        }

        binding.root.visibility = if (clamped > 0f) View.VISIBLE else View.INVISIBLE
        val hiddenFraction = 1f - clamped
        binding.shareSheetDim.alpha = clamped * DIM_ALPHA

        val panelHeight = if (mPanelHeight > 0) mPanelHeight else binding.root.height / 2
        binding.shareSheetPanel.translationY = panelHeight * hiddenFraction

        val headerOffset = activity.resources.getDimension(R.dimen.share_header_reveal_offset)
        val previewOffset = activity.resources.getDimension(R.dimen.share_preview_reveal_offset)
        binding.shareSheetHeader.alpha = clamped
        binding.shareSheetHeader.translationY = hiddenFraction * headerOffset
        binding.shareSheetPreviewHolder.alpha = clamped
        binding.shareSheetPreviewHolder.translationY = hiddenFraction * previewOffset
    }

    private fun animateTo(
        target: Float,
        duration: Long,
        interpolator: TimeInterpolator,
        onEnd: (() -> Unit)? = null
    ) {
        mAnimator?.cancel()
        mAnimator = null
        val start = mProgress
        if (abs(start - target) < ANIMATION_EPSILON) {
            applyProgress(target)
            if (target == 0f) {
                detach()
            } else {
                onEnd?.invoke()
            }
            return
        }

        mAnimator = ValueAnimator.ofFloat(start, target).apply {
            this.duration = duration
            this.interpolator = interpolator
            addUpdateListener { applyProgress(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                private var canceled = false

                override fun onAnimationCancel(animation: Animator) {
                    canceled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (canceled) {
                        return
                    }
                    if (target == 0f) {
                        detach()
                    } else {
                        mProgress = target
                        onEnd?.invoke()
                    }
                }
            })
            start()
        }
    }

    private fun detach() {
        if (!mIsAttached) {
            return
        }
        mIsAttached = false
        mTargetsRequestId++
        mAnimator?.cancel()
        mAnimator = null
        binding.sharePrivacyOverlay.animate().cancel()
        clearPreviewPages()
        binding.shareSheetPreviewPager.adapter = null
        binding.root.visibility = View.INVISIBLE
        (binding.root.parent as? ViewGroup)?.removeView(binding.root)
        onDismiss()
    }

    private fun clearPreviewPages() {
        val pager = binding.shareSheetPreviewPager
        for (i in 0 until pager.childCount) {
            val child = pager.getChildAt(i)
            clearPreviewImage(child)
        }
    }

    private fun clearPreviewImage(view: View) {
        val image = view.findViewById<ImageView>(R.id.share_preview_image) ?: return
        try {
            Glide.with(activity).clear(image)
        } catch (ignored: Exception) {
        }
    }

    private fun selectedPathsInOrder(): ArrayList<String> {
        val result = ArrayList<String>(selectedPaths.size)
        for (path in mediaItems) {
            if (selectedPaths.contains(path)) {
                result.add(path)
            }
        }
        for (path in selectedPaths) {
            if (!mediaItems.contains(path)) {
                result.add(path)
            }
        }
        return result
    }

    private fun updateSelectionUi(forceTargets: Boolean = false) {
        val selected = selectedPathsInOrder()
        val count = selected.size
        binding.shareSheetTitle.text = activity.resources.getQuantityString(
            R.plurals.share_sheet_items_selected,
            count,
            count
        )
        binding.shareSheetTargetsPager.alpha = if (count == 0) EMPTY_SELECTION_ALPHA else 1f
        val mimeType = if (selected.isEmpty()) "" else ShareHelper.getShareMimeType(selected)
        if (forceTargets || mimeType != mTargetMime) {
            mTargetsRequestId++
            mTargetMime = mimeType
            if (mimeType.isNotEmpty()) {
                loadTargets(selected, mTargetsRequestId)
            }
        }
    }

    private fun loadTargets(selected: List<String>, requestId: Int) {
        ensureBackgroundThread {
            val resolved = ShareHelper.getShareTargets(activity, selected)
            activity.runOnUiThread {
                if (!mIsAttached || requestId != mTargetsRequestId) {
                    return@runOnUiThread
                }
                applyTargets(resolved)
            }
        }
    }

    private fun applyTargets(resolved: ArrayList<ShareTarget>) {
        targets.clear()
        targets.addAll(resolved)
        val moreIcon = AppCompatResources.getDrawable(activity, org.fossify.commons.R.drawable.ic_share_vector)
            ?.mutate()
            ?.apply { setTint(textColor) }
            ?: ColorDrawable(textColor)
        targets.add(
            ShareTarget(
                packageName = "",
                activityName = "",
                label = activity.getString(R.string.share_sheet_more),
                icon = moreIcon,
                isMore = true
            )
        )
        val pageCount = (targets.size + ITEMS_PER_PAGE - 1) / ITEMS_PER_PAGE
        binding.shareSheetTargetsPager.adapter = TargetsPagerAdapter()
        binding.shareSheetDots.removeAllViews()
        dots.clear()
        binding.shareSheetDots.beVisibleIf(pageCount > 1)
        if (pageCount > 1) {
            val dotSize = activity.resources.getDimensionPixelSize(R.dimen.share_dot_size)
            val dotMargin = activity.resources.getDimensionPixelSize(R.dimen.share_dot_margin)
            repeat(pageCount) {
                val dot = View(activity)
                val params = ViewGroup.MarginLayoutParams(dotSize, dotSize).apply {
                    setMargins(dotMargin, 0, dotMargin, 0)
                }
                dot.layoutParams = params
                binding.shareSheetDots.addView(dot)
                dots.add(dot)
            }
        }
        binding.shareSheetTargetsPager.currentItem = 0
        updateDots(0)
    }

    private fun updateDots(position: Int) {
        dots.forEachIndexed { index, dot ->
            val color = if (index == position) {
                dotColor
            } else {
                ColorUtils.setAlphaComponent(dotColor, INACTIVE_DOT_ALPHA)
            }
            dot.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
        }
    }

    private fun toggleSelection(path: String, pageView: View) {
        if (mIsDismissing || mIsSharing) {
            return
        }
        if (!selectedPaths.remove(path)) {
            selectedPaths.add(path)
        }
        updatePreviewSelectionBadge(pageView, path)
        updateSelectionUi()
    }

    private fun updatePreviewSelectionBadge(pageView: View, path: String) {
        val circle = pageView.findViewById<FrameLayout>(R.id.share_preview_check_circle)
        val icon = pageView.findViewById<ImageView>(R.id.share_preview_check_icon)
        val isSelected = selectedPaths.contains(path)
        val strokeWidth = (CHECK_STROKE_DP * activity.resources.displayMetrics.density).toInt()
        circle.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            if (isSelected) {
                setColor(primaryColor)
            } else {
                setColor(Color.argb(CHECK_UNSELECTED_ALPHA, 0, 0, 0))
                setStroke(strokeWidth, Color.WHITE)
            }
        }
        icon.beVisibleIf(isSelected)
    }

    private fun bindPreviewPage(pageView: View, path: String) {
        pageView.tag = path
        val image = pageView.findViewById<ImageView>(R.id.share_preview_image)
        val duration = pageView.findViewById<TextView>(R.id.share_preview_duration)
        val check = pageView.findViewById<FrameLayout>(R.id.share_preview_check)
        duration.beGone()

        val cornerRadius = activity.resources.getDimensionPixelSize(R.dimen.share_preview_corner_radius)
        val options = RequestOptions()
            .transform(CenterCrop(), RoundedCorners(cornerRadius))
        try {
            Glide.with(activity)
                .load(File(path))
                .apply(options)
                .override(MAX_PREVIEW_SIZE, MAX_PREVIEW_SIZE)
                .into(image)
        } catch (ignored: Exception) {
        }

        updatePreviewSelectionBadge(pageView, path)
        pageView.setOnClickListener { toggleSelection(path, pageView) }
        check.setOnClickListener { toggleSelection(path, pageView) }

        val isVideo = path.isVideoFast() || path.getMimeType().startsWith("video")
        if (isVideo) {
            ensureBackgroundThread {
                val durationMs = (activity.getDuration(path) ?: 0).toLong() * 1000L
                activity.runOnUiThread {
                    if (mIsAttached && pageView.tag == path && durationMs > 0L) {
                        duration.text = durationMs.getFormattedDuration()
                        duration.beVisible()
                    }
                }
            }
        }
    }

    private fun shareToTarget(target: ShareTarget) {
        if (mIsDismissing || mIsSharing) {
            return
        }
        val paths = selectedPathsInOrder()
        if (paths.isEmpty()) {
            return
        }
        mIsSharing = true
        showSharingProgress(true)
        val stripLocation = activity.config.shareStripLocation
        val stripMetadata = activity.config.shareStripMetadata
        val callback: (Boolean) -> Unit = { success ->
            if (mIsAttached) {
                mIsSharing = false
                showSharingProgress(false)
                if (success) {
                    dismiss(animated = false)
                }
            }
        }
        if (target.isMore) {
            ShareHelper.shareWithChooser(activity, paths, stripLocation, stripMetadata, callback)
        } else {
            ShareHelper.shareWithTarget(activity, paths, target, stripLocation, stripMetadata, callback)
        }
    }

    private fun showSharingProgress(show: Boolean) {
        binding.shareSheetProgress.bringToFront()
        binding.shareSheetProgress.beVisibleIf(show)
    }

    private inner class PreviewPagerAdapter : PagerAdapter() {
        override fun getCount(): Int = mediaItems.size

        override fun isViewFromObject(view: View, obj: Any): Boolean = view === obj

        override fun instantiateItem(container: ViewGroup, position: Int): Any {
            val pageView = LayoutInflater.from(activity)
                .inflate(R.layout.view_share_preview_page, container, false)
            bindPreviewPage(pageView, mediaItems[position])
            container.addView(pageView)
            return pageView
        }

        override fun destroyItem(container: ViewGroup, position: Int, obj: Any) {
            val pageView = obj as View
            clearPreviewImage(pageView)
            pageView.tag = null
            container.removeView(pageView)
        }
    }

    private inner class TargetsPagerAdapter : PagerAdapter() {
        override fun getCount(): Int = (targets.size + ITEMS_PER_PAGE - 1) / ITEMS_PER_PAGE

        override fun isViewFromObject(view: View, obj: Any): Boolean = view === obj

        override fun instantiateItem(container: ViewGroup, position: Int): Any {
            val recyclerView = RecyclerView(activity)
            recyclerView.layoutManager = GridLayoutManager(activity, GRID_COLUMN_COUNT)
            recyclerView.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            recyclerView.isNestedScrollingEnabled = false
            recyclerView.overScrollMode = View.OVER_SCROLL_NEVER

            val start = position * ITEMS_PER_PAGE
            val end = minOf(start + ITEMS_PER_PAGE, targets.size)
            val pageTargets = ArrayList(targets.subList(start, end))
            val iconBackgroundColor =
                ColorUtils.blendARGB(panelColor, textColor, ICON_TILE_TINT_FRACTION)
            recyclerView.adapter = ShareTargetsAdapter(pageTargets, textColor, iconBackgroundColor) { target ->
                if (!mIsDismissing && !mIsSharing) {
                    shareToTarget(target)
                }
            }
            container.addView(recyclerView)
            return recyclerView
        }

        override fun destroyItem(container: ViewGroup, position: Int, obj: Any) {
            container.removeView(obj as View)
        }
    }
}
