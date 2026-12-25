package org.fossify.gallery.helpers

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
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
import com.bumptech.glide.load.resource.bitmap.FitCenter
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.bumptech.glide.request.RequestOptions
import org.fossify.commons.extensions.applyColorFilter
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getDuration
import org.fossify.commons.extensions.getMimeType
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.isVideoFast
import org.fossify.commons.extensions.updatePaddingWithBase
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.R
import org.fossify.gallery.adapters.ShareTargetsAdapter
import org.fossify.gallery.databinding.ViewShareSheetBinding
import org.fossify.gallery.extensions.getFormattedDuration
import org.fossify.gallery.extensions.shareMediaPaths
import org.fossify.gallery.extensions.shareMediumPath
import org.fossify.gallery.models.ShareTarget
import kotlin.math.abs

class ShareSheetController(
    private val activity: AppCompatActivity,
    private val paths: ArrayList<String>,
    private val onDismiss: () -> Unit
) {
    companion object {
        private const val ITEMS_PER_PAGE = 8
        private const val GRID_COLUMN_COUNT = 4
        private const val MAX_PREVIEW_SIZE = 1080
        private const val DIM_ALPHA = 0.96f
        private const val OPEN_DURATION = 260L
        private const val CLOSE_DURATION = 220L
        private const val INACTIVE_DOT_ALPHA = 80
        private const val DRAG_HANDLE_ALPHA = 70
        private const val DRAG_DISMISS_PROGRESS = 0.65f
        private const val ANIMATION_EPSILON = 0.001f
        private const val ICON_TILE_TINT_FRACTION = 0.12f
    }

    private val binding = ViewShareSheetBinding.inflate(LayoutInflater.from(activity))
    private val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content)
    private val textColor = activity.getProperTextColor()
    private val panelColor = activity.getProperBackgroundColor()
    private val dotColor = textColor

    private val targets = ArrayList<ShareTarget>()
    private val dots = ArrayList<View>()
    private var mPanelHeight = 0
    private var mProgress = 0f
    private var mIsAttached = false
    private var mIsDismissing = false
    private var mAnimator: ValueAnimator? = null
    private var mTouchDownY = 0f
    private var mDragStartProgress = 0f
    private var mIsDraggingDown = false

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

    init {
        binding.shareSheetPanel.backgroundTintList = ColorStateList.valueOf(panelColor)
        binding.shareSheetTitle.setTextColor(Color.WHITE)
        binding.shareSheetTitle.text = activity.resources.getQuantityString(
            R.plurals.share_sheet_items_selected,
            paths.size,
            paths.size
        )
        binding.shareSheetBack.applyColorFilter(Color.WHITE)
        binding.shareSheetBack.setOnClickListener { dismiss() }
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

        loadPreview()
        loadTargets()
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
        mAnimator?.cancel()
        mAnimator = null
        binding.root.visibility = View.INVISIBLE
        try {
            Glide.with(activity).clear(binding.shareSheetPreview)
        } catch (ignored: Exception) {
        }
        (binding.root.parent as? ViewGroup)?.removeView(binding.root)
        onDismiss()
    }

    private fun loadPreview() {
        if (paths.isEmpty()) {
            return
        }
        val path = paths.first()
        val isVideo = path.isVideoFast() || path.getMimeType().startsWith("video")
        if (paths.size > 1) {
            binding.shareSheetPreviewCount.beVisible()
            binding.shareSheetPreviewCount.text = "+${paths.size - 1}"
        }

        val cornerRadius = activity.resources.getDimensionPixelSize(R.dimen.share_preview_corner_radius)
        val options = RequestOptions()
            .transform(FitCenter(), RoundedCorners(cornerRadius))
        try {
            Glide.with(activity)
                .load(java.io.File(path))
                .apply(options)
                .override(MAX_PREVIEW_SIZE, MAX_PREVIEW_SIZE)
                .into(binding.shareSheetPreview)
        } catch (ignored: Exception) {
        }

        if (isVideo) {
            ensureBackgroundThread {
                val duration = (activity.getDuration(path) ?: 0).toLong() * 1000L
                activity.runOnUiThread {
                    if (mIsAttached && duration > 0L) {
                        binding.shareSheetPreviewDuration.text = duration.getFormattedDuration()
                        binding.shareSheetPreviewDuration.beVisible()
                    }
                }
            }
        }
    }

    private fun loadTargets() {
        ensureBackgroundThread {
            val resolved = ShareHelper.getShareTargets(activity, paths)
            activity.runOnUiThread {
                if (!mIsAttached) {
                    return@runOnUiThread
                }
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
        }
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
                if (!mIsDismissing) {
                    if (target.isMore) {
                        dismiss(animated = false)
                        if (paths.size == 1) {
                            activity.shareMediumPath(paths.first())
                        } else {
                            activity.shareMediaPaths(paths)
                        }
                    } else {
                        ShareHelper.shareWithTarget(activity, paths, target)
                        dismiss(animated = false)
                    }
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
