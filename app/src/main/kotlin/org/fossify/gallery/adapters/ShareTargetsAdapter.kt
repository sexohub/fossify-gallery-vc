package org.fossify.gallery.adapters

import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.fossify.gallery.R
import org.fossify.gallery.databinding.ItemShareTargetBinding
import org.fossify.gallery.models.ShareTarget

class ShareTargetsAdapter(
    private val items: List<ShareTarget>,
    private val textColor: Int,
    private val iconBackgroundColor: Int,
    private val onClick: (ShareTarget) -> Unit
) : RecyclerView.Adapter<ShareTargetsAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemShareTargetBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemShareTargetBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val target = items[position]
        holder.binding.apply {
            val cornerRadius = shareTargetIconHolder.resources.getDimension(R.dimen.share_target_icon_corner_radius)
            shareTargetIconHolder.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                this.cornerRadius = cornerRadius
                setColor(iconBackgroundColor)
            }
            shareTargetIcon.setImageDrawable(target.icon)
            shareTargetLabel.text = target.label
            shareTargetLabel.setTextColor(textColor)
            root.setOnClickListener { onClick(target) }
        }
    }
}
