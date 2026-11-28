package ru.tinyops.deepreader.data.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.R

/**
 * Builds the progress notification that keeps an on-device pipeline run alive
 * in the background.
 *
 * The channel is low importance: a long translation run is visible while the
 * user is away from the app but never makes a sound. The notification carries a
 * cancellation action, so the run can be stopped without opening the app.
 */
@Singleton
class LocalPipelineNotifications @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    /** Creates the channel once; repeated calls are cheap and idempotent. */
    fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.local_pipeline_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.local_pipeline_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    /** Progress notification for the pipeline run [workId] at [stage]. */
    fun foregroundInfo(workId: UUID, stage: String): ForegroundInfo {
        ensureChannel()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_local_pipeline)
            .setContentTitle(context.getString(R.string.local_pipeline_notification_title))
            .setContentText(context.getString(R.string.local_pipeline_notification_text, stage))
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(context.getString(R.string.local_pipeline_notification_text, stage))
            )
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .addAction(cancelAction(workId))
            .build()
        return ForegroundInfo(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    private fun cancelAction(workId: UUID): NotificationCompat.Action {
        val cancel = WorkManager.getInstance(context).createCancelPendingIntent(workId)
        return NotificationCompat.Action.Builder(
            R.drawable.ic_local_pipeline,
            context.getString(R.string.local_pipeline_cancel),
            cancel
        ).build()
    }

    private companion object {
        const val CHANNEL_ID = "local_pipeline"
        const val NOTIFICATION_ID = 1
    }
}
