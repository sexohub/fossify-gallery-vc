package org.fossify.gallery.models

import android.graphics.drawable.Drawable

data class ShareTarget(
    val packageName: String,
    val activityName: String,
    val label: String,
    val icon: Drawable,
    val isMore: Boolean = false
)
