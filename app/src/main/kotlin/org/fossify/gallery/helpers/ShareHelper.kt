package org.fossify.gallery.helpers

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.extensions.getFinalUriFromPath
import org.fossify.commons.extensions.getMimeType
import org.fossify.commons.extensions.getUriMimeType
import org.fossify.commons.extensions.normalizeMimeTypeForSharing
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.BuildConfig
import org.fossify.gallery.R
import org.fossify.gallery.models.ShareTarget

@Suppress("TooManyFunctions")
object ShareHelper {
    private data class PreparedShare(
        val uris: ArrayList<Uri>,
        val mimeType: String,
        val hasUnsupportedItems: Boolean
    )

    fun getShareMimeType(paths: List<String>): String {
        val mimeType = if (paths.size == 1) {
            paths.first().getMimeType()
        } else {
            paths.getMimeType()
        }
        return mimeType.normalizeMimeTypeForSharing()
    }

    fun getShareTargets(context: Context, paths: List<String>): ArrayList<ShareTarget> {
        val mimeType = getShareMimeType(paths)
        val action = if (paths.size > 1) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND
        val probeIntent = Intent(action).apply { type = mimeType }
        val packageManager = context.packageManager
        val resolveInfos = querySharers(packageManager, probeIntent)
        val targets = LinkedHashMap<String, ShareTarget>()
        for (resolveInfo in resolveInfos) {
            val target = createShareTarget(context, packageManager, resolveInfo)
            if (target != null && !targets.containsKey(target.packageName)) {
                targets[target.packageName] = target
            }
        }
        return ArrayList(targets.values)
    }

    @Suppress("DEPRECATION", "TooGenericExceptionCaught", "SwallowedException")
    private fun querySharers(packageManager: PackageManager, intent: Intent): List<ResolveInfo> {
        return try {
            packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        } catch (e: RuntimeException) {
            emptyList()
        }
    }

    private fun createShareTarget(
        context: Context,
        packageManager: PackageManager,
        resolveInfo: ResolveInfo
    ): ShareTarget? {
        val activityInfo = resolveInfo.activityInfo
        val packageName = activityInfo?.packageName
        if (activityInfo == null || packageName == null || packageName == context.packageName) {
            return null
        }
        val label = loadShareLabel(resolveInfo, packageManager)
        if (label.isBlank()) {
            return null
        }
        val icon = loadShareIcon(resolveInfo, packageManager)
        return ShareTarget(packageName, activityInfo.name, label, icon)
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun loadShareLabel(resolveInfo: ResolveInfo, packageManager: PackageManager): String {
        return try {
            resolveInfo.loadLabel(packageManager).toString()
        } catch (e: RuntimeException) {
            ""
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun loadShareIcon(resolveInfo: ResolveInfo, packageManager: PackageManager): Drawable {
        return try {
            resolveInfo.loadIcon(packageManager)
        } catch (e: RuntimeException) {
            packageManager.defaultActivityIcon
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    fun shareWithTarget(
        activity: Activity,
        paths: List<String>,
        target: ShareTarget,
        stripLocation: Boolean,
        stripMetadata: Boolean,
        onFinished: (Boolean) -> Unit
    ) {
        share(
            activity = activity,
            paths = paths,
            target = target,
            stripLocation = stripLocation,
            stripMetadata = stripMetadata,
            onFinished = onFinished
        )
    }

    fun shareWithChooser(
        activity: Activity,
        paths: List<String>,
        stripLocation: Boolean,
        stripMetadata: Boolean,
        onFinished: (Boolean) -> Unit
    ) {
        share(
            activity = activity,
            paths = paths,
            target = null,
            stripLocation = stripLocation,
            stripMetadata = stripMetadata,
            onFinished = onFinished
        )
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun share(
        activity: Activity,
        paths: List<String>,
        target: ShareTarget?,
        stripLocation: Boolean,
        stripMetadata: Boolean,
        onFinished: (Boolean) -> Unit
    ) {
        ensureBackgroundThread {
            val prepared = try {
                prepareShare(activity, paths, stripLocation, stripMetadata)
            } catch (e: Exception) {
                null
            }

            activity.runOnUiThread {
                if (prepared == null || prepared.uris.isEmpty()) {
                    activity.toast(R.string.share_privacy_prepare_failed)
                    onFinished(false)
                    return@runOnUiThread
                }

                if (prepared.hasUnsupportedItems) {
                    showUnsupportedConfirmation(
                        activity = activity,
                        onConfirm = {
                            val launched = launchPreparedShare(activity, prepared, target)
                            onFinished(launched)
                        },
                        onCancel = { onFinished(false) }
                    )
                } else {
                    val launched = launchPreparedShare(activity, prepared, target)
                    onFinished(launched)
                }
            }
        }
    }

    private fun prepareShare(
        activity: Activity,
        paths: List<String>,
        stripLocation: Boolean,
        stripMetadata: Boolean
    ): PreparedShare? {
        if (paths.isEmpty()) {
            return null
        }

        val files = PrivacyShareSanitizer.prepareFiles(
            context = activity,
            paths = paths,
            stripLocation = stripLocation,
            stripMetadata = stripMetadata
        )
        val uris = ArrayList<Uri>(files.size)
        var hasUnsupportedItems = false
        for (item in files) {
            val uri = activity.getFinalUriFromPath(item.file.absolutePath, BuildConfig.APPLICATION_ID)
                ?: return null
            uris.add(uri)
            if (!item.cleaned) {
                hasUnsupportedItems = true
            }
        }
        if (uris.isEmpty()) {
            return null
        }

        val sanitizedPaths = files.map { it.file.absolutePath }
        val mimeType = if (uris.size > 1) {
            sanitizedPaths.getMimeType()
        } else {
            activity.getUriMimeType(sanitizedPaths.first(), uris.first())
        }.normalizeMimeTypeForSharing()

        return PreparedShare(uris, mimeType, hasUnsupportedItems)
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun showUnsupportedConfirmation(
        activity: Activity,
        onConfirm: () -> Unit,
        onCancel: () -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            onCancel()
            return
        }
        var handled = false
        val finish = { action: () -> Unit ->
            if (!handled) {
                handled = true
                action()
            }
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.privacy_protection)
            .setMessage(R.string.share_privacy_unsupported_confirmation)
            .setPositiveButton(org.fossify.commons.R.string.yes) { _, _ ->
                finish(onConfirm)
            }
            .setNegativeButton(org.fossify.commons.R.string.no) { _, _ ->
                finish(onCancel)
            }
            .setOnCancelListener {
                finish(onCancel)
            }
            .create()
        dialog.setOnDismissListener {
            finish(onCancel)
        }
        try {
            dialog.show()
        } catch (e: Exception) {
            finish(onCancel)
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun launchPreparedShare(
        activity: Activity,
        prepared: PreparedShare,
        target: ShareTarget?
    ): Boolean {
        if (activity.isFinishing || activity.isDestroyed) {
            return false
        }
        val intent = buildShareIntent(activity, prepared, target)
        grantUriPermissions(activity, prepared.uris, target)
        return startShareIntent(activity, intent, target)
    }

    private fun buildShareIntent(
        activity: Activity,
        prepared: PreparedShare,
        target: ShareTarget?
    ): Intent {
        val uris = prepared.uris
        val isMultiple = uris.size > 1
        return Intent().apply {
            action = if (isMultiple) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND
            type = prepared.mimeType
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (isMultiple) {
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            } else {
                putExtra(Intent.EXTRA_STREAM, uris.first())
            }
            if (target != null) {
                setComponent(ComponentName(target.packageName, target.activityName))
            }
            clipData = ClipData.newUri(activity.contentResolver, "media", uris.first()).apply {
                for (i in 1 until uris.size) {
                    addItem(ClipData.Item(uris[i]))
                }
            }
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun grantUriPermissions(
        activity: Activity,
        uris: List<Uri>,
        target: ShareTarget?
    ) {
        for (uri in uris) {
            try {
                activity.grantUriPermission("android", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (target != null) {
                    activity.grantUriPermission(
                        target.packageName,
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            } catch (ignored: SecurityException) {
            }
        }
    }

    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private fun startShareIntent(
        activity: Activity,
        intent: Intent,
        target: ShareTarget?
    ): Boolean {
        return try {
            val launchIntent = if (target == null) {
                Intent.createChooser(intent, null)
            } else {
                intent
            }
            activity.startActivity(launchIntent)
            true
        } catch (e: ActivityNotFoundException) {
            activity.toast(org.fossify.commons.R.string.no_app_found)
            false
        } catch (e: RuntimeException) {
            activity.showErrorToast(e)
            false
        }
    }
}
