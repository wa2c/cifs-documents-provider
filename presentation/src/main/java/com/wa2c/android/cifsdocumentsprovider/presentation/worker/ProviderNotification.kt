package com.wa2c.android.cifsdocumentsprovider.presentation.worker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import androidx.work.ForegroundInfo
import com.wa2c.android.cifsdocumentsprovider.common.utils.getFileName
import com.wa2c.android.cifsdocumentsprovider.common.utils.logW
import com.wa2c.android.cifsdocumentsprovider.common.values.NOTIFICATION_CHANNEL_ID_PROVIDER
import com.wa2c.android.cifsdocumentsprovider.common.values.NOTIFICATION_ID_PROVIDER
import com.wa2c.android.cifsdocumentsprovider.common.values.NOTIFICATION_ID_PROVIDER_APP
import com.wa2c.android.cifsdocumentsprovider.domain.model.OpenFile
import com.wa2c.android.cifsdocumentsprovider.domain.model.TransferSpeed
import com.wa2c.android.cifsdocumentsprovider.presentation.R
import java.util.concurrent.ConcurrentHashMap

/**
 * Provider Notification
 */
class ProviderNotification(
    private val context: Context,
) {
    /** Notification manager */
    private val notificationManager: NotificationManager by lazy {
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    /** App info cache (key: package name). */
    private val appInfoCache = ConcurrentHashMap<String, AppInfo>()

    init {
        createChannel()
    }

    /**
     * Create notification channel
     */
    private fun createChannel() {
        if (notificationManager.getNotificationChannel(NOTIFICATION_CHANNEL_ID_PROVIDER) != null) return
        NotificationChannel(
            NOTIFICATION_CHANNEL_ID_PROVIDER,
            context.getString(R.string.notification_channel_name_provider),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            enableLights(false)
            enableVibration(false)
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }.let {
            notificationManager.createNotificationChannel(it)
        }
    }

    /**
     * Get app label and icon.
     */
    private fun getAppInfo(packageName: String?): AppInfo {
        if (packageName == null) return AppInfo(context.getString(R.string.notification_unknown_app), null)
        return appInfoCache.getOrPut(packageName) {
            try {
                val packageManager = context.packageManager
                val info = packageManager.getApplicationInfo(packageName, 0)
                val iconWidth = context.resources.getDimensionPixelSize(android.R.dimen.notification_large_icon_width)
                val iconHeight = context.resources.getDimensionPixelSize(android.R.dimen.notification_large_icon_height)
                AppInfo(
                    label = info.loadLabel(packageManager),
                    icon = info.loadIcon(packageManager).toBitmap(iconWidth, iconHeight),
                )
            } catch (e: Exception) {
                logW(e)
                AppInfo(packageName, null)
            }
        }
    }

    /**
     * Group the files by the accessing app.
     */
    private fun List<OpenFile>.toAppGroups(speeds: Map<String?, TransferSpeed>): List<AppGroup> {
        return groupBy { it.callingPackage }.map { (packageName, files) ->
            AppGroup(
                tag = packageName ?: TAG_UNKNOWN_APP,
                app = getAppInfo(packageName),
                fileNames = files.map { it.uri.toUri().getFileName(context) }.filter { it.isNotBlank() }.distinct(),
                speedText = (speeds[packageName] ?: TransferSpeed.ZERO).toText(),
            )
        }
    }

    /**
     * Get the text of the transfer speed.
     */
    private fun TransferSpeed.toText(): String {
        return context.getString(
            R.string.notification_transfer_speed,
            Formatter.formatShortFileSize(context, readBytesPerSecond),
            Formatter.formatShortFileSize(context, writtenBytesPerSecond),
        )
    }

    private fun createBuilder(): NotificationCompat.Builder {
        return NotificationCompat.Builder(context, NOTIFICATION_CHANNEL_ID_PROVIDER)
            .setAutoCancel(false)
            .setOngoing(true)
            .setSilent(true)
            .setSmallIcon(R.drawable.ic_notification)
            .setGroup(GROUP_KEY_PROVIDER)
    }

    /**
     * Create the foreground notification.
     * This is the summary of the app notifications, so that they are shown together.
     */
    private fun createForegroundNotification(groups: List<AppGroup>): Notification {
        return createBuilder()
            .setGroupSummary(true)
            .setContentTitle(context.getString(R.string.notification_title_provider))
            .setContentText(groups.joinToString(", ") { it.app.label })
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setStyle(
                NotificationCompat.InboxStyle().also { style ->
                    groups.forEach { style.addLine("${it.app.label} (${it.fileNames.size})  ${it.speedText}") }
                }
            )
            .build()
    }

    /**
     * Create the notification of an app
     */
    private fun createAppNotification(group: AppGroup): Notification {
        return createBuilder()
            .setContentTitle(group.app.label)
            .setContentText(group.fileNames.joinToString(", "))
            .setSubText(group.speedText)
            .setLargeIcon(group.app.icon)
            .setStyle(
                NotificationCompat.InboxStyle().also { style ->
                    group.fileNames.forEach { style.addLine(it) }
                }
            )
            .build()
    }

    /**
     * Create CoroutineWorker foreground info
     */
    fun getNotificationInfo(list: List<OpenFile>, speeds: Map<String?, TransferSpeed>): ForegroundInfo {
        val notification = createForegroundNotification(list.toAppGroups(speeds))
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID_PROVIDER, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID_PROVIDER, notification)
        }
    }

    /**
     * Update notification
     * @param speeds Transfer speeds (key: package name. Null if unknown.)
     */
    fun updateNotification(list: List<OpenFile>, speeds: Map<String?, TransferSpeed>) {
        if (list.isEmpty()) {
            cancelAppNotifications()
            return
        }
        val groups = list.toAppGroups(speeds)
        groups.forEach { group ->
            notificationManager.notify(group.tag, NOTIFICATION_ID_PROVIDER_APP, createAppNotification(group))
        }
        cancelAppNotifications(exceptTags = groups.map { it.tag }.toSet())
        notificationManager.notify(NOTIFICATION_ID_PROVIDER, createForegroundNotification(groups))
    }

    /**
     * Cancel the app notifications. (The foreground notification is removed with the foreground work.)
     */
    fun cancelAppNotifications(exceptTags: Set<String> = emptySet()) {
        notificationManager.activeNotifications
            .filter { it.id == NOTIFICATION_ID_PROVIDER_APP && it.tag !in exceptTags }
            .forEach { notificationManager.cancel(it.tag, it.id) }
    }

    /**
     * App info
     */
    private data class AppInfo(
        val label: CharSequence,
        val icon: Bitmap?,
    )

    /**
     * Files grouped by the accessing app
     */
    private data class AppGroup(
        val tag: String,
        val app: AppInfo,
        val fileNames: List<String>,
        val speedText: String,
    )

    companion object {
        /** Notification tag for unknown apps (package names never start with '_') */
        private const val TAG_UNKNOWN_APP = "_unknown"
        /** Group key of the provider notifications */
        private const val GROUP_KEY_PROVIDER = "provider"
    }

}
