package org.fossify.gallery.helpers

import androidx.appcompat.app.AppCompatActivity

class ShareSheetHost(private val activity: AppCompatActivity) {
    private var controller: ShareSheetController? = null

    val isShowing: Boolean
        get() = controller != null

    fun show(paths: ArrayList<String>) {
        if (paths.isEmpty() || controller != null) {
            return
        }
        controller = ShareSheetController(activity, paths) { controller = null }.also { it.show() }
    }

    fun beginDrag(paths: ArrayList<String>): ShareSheetController? {
        if (paths.isEmpty()) {
            return null
        }
        val existing = controller
        if (existing != null) {
            return if (existing.isDismissing) null else existing
        }
        val newController = ShareSheetController(activity, paths) { controller = null }
        controller = newController
        return newController
    }

    fun dismiss(animated: Boolean = true): Boolean {
        val current = controller ?: return false
        current.dismiss(animated)
        return true
    }

    fun destroy() {
        controller?.dismiss(animated = false)
        controller = null
    }
}
