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
import org.fossify.commons.extensions.getFinalUriFromPath
import org.fossify.commons.extensions.getMimeType
import org.fossify.commons.extensions.getUriMimeType
import org.fossify.commons.extensions.normalizeMimeTypeForSharing
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.BuildConfig
import org.fossify.gallery.models.ShareTarget

object ShareHelper {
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
    fun shareWithTarget(activity: Activity, paths: List<String>, target: ShareTarget) {
        ensureBackgroundThread {
            val uris = ArrayList<Uri>()
            for (path in paths) {
                val uri = activity.getFinalUriFromPath(path, BuildConfig.APPLICATION_ID)
                    ?: return@ensureBackgroundThread
                uris.add(uri)
            }
            if (uris.isEmpty()) {
                return@ensureBackgroundThread
            }

            val isMultiple = uris.size > 1
            val mimeType = if (isMultiple) {
                paths.getMimeType()
            } else {
                activity.getUriMimeType(paths.first(), uris.first())
            }.normalizeMimeTypeForSharing()

            val intent = Intent().apply {
                action = if (isMultiple) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND
                type = mimeType
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (isMultiple) {
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                } else {
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                }
                setComponent(ComponentName(target.packageName, target.activityName))
                clipData = ClipData.newUri(activity.contentResolver, "media", uris.first()).apply {
                    for (i in 1 until uris.size) {
                        addItem(ClipData.Item(uris[i]))
                    }
                }
            }

            for (uri in uris) {
                try {
                    activity.grantUriPermission("android", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    activity.grantUriPermission(target.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (ignored: SecurityException) {
                }
            }

            activity.runOnUiThread {
                try {
                    activity.startActivity(intent)
                } catch (e: ActivityNotFoundException) {
                    activity.toast(org.fossify.commons.R.string.no_app_found)
                } catch (e: RuntimeException) {
                    activity.showErrorToast(e)
                }
            }
        }
    }
}
