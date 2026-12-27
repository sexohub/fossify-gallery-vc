package org.fossify.gallery.helpers

import androidx.appcompat.app.AppCompatActivity

class ShareSheetHost(private val activity: AppCompatActivity) {
    private var controller: ShareSheetController? = null

    val isShowing: Boolean
        get() = controller != null

    fun show(
        items: ArrayList<String>,
        selectedPaths: ArrayList<String> = ArrayList(),
        initialPath: String? = null
    ) {
        if ((items.isEmpty() && selectedPaths.isEmpty()) || controller != null) {
            return
        }
        controller = ShareSheetController(activity, items, selectedPaths, initialPath) {
            controller = null
        }.also { it.show() }
    }

    fun beginDrag(
        items: ArrayList<String>,
        selectedPaths: ArrayList<String>,
        initialPath: String
    ): ShareSheetController? {
        if (initialPath.isEmpty() || (items.isEmpty() && selectedPaths.isEmpty())) {
            return null
        }
        val existing = controller
        if (existing != null) {
            return if (existing.isDismissing) null else existing
        }
        val newController = ShareSheetController(activity, items, selectedPaths, initialPath) {
            controller = null
        }
        controller = newController
        return newController
    }

    fun onBackPressed(): Boolean {
        val current = controller ?: return false
        if (current.isBusy) {
            return true
        }
        if (current.closePrivacyIfOpen()) {
            return true
        }
        current.dismiss()
        return true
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
