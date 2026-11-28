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
 * Builds the foreground notification of a YouTube transcription run.
 *
 * The channel is low importance, so a long download and transcription stays
 * visible without making a sound. The notification carries a cancellation
 * action, letting the user stop the run without opening the app.
 */
@Singleton
class TranscriptionNotifications @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    /** Creates the channel once; repeated calls are cheap and idempotent. */
    fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.youtube_transcription_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.youtube_transcription_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * Progress notification for the run [workId].
     *
     * [title] falls back to a generic label while the video metadata has not
     * arrived yet. A null [percent] renders an indeterminate bar.
     */
    fun foregroundInfo(workId: UUID, title: String, stage: String, percent: Int?): ForegroundInfo {
        ensureChannel()
        val heading = title.trim().ifEmpty {
            context.getString(R.string.youtube_transcription_untitled_video)
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_local_pipeline)
            .setContentTitle(heading)
            .setContentText(stage)
            .setStyle(NotificationCompat.BigTextStyle().bigText(stage))
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .addAction(cancelAction(workId))
        if (percent == null) {
            builder.setProgress(0, 0, true)
        } else {
            builder.setProgress(MAX_PROGRESS, percent.coerceIn(0, MAX_PROGRESS), false)
        }
        return ForegroundInfo(
            NOTIFICATION_ID,
            builder.build(),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    private fun cancelAction(workId: UUID): NotificationCompat.Action {
        val cancel = WorkManager.getInstance(context).createCancelPendingIntent(workId)
        return NotificationCompat.Action.Builder(
            R.drawable.ic_local_pipeline,
            context.getString(R.string.youtube_transcription_cancel),
            cancel
        ).build()
    }

    private companion object {
        const val CHANNEL_ID = "youtube_transcription"
        const val NOTIFICATION_ID = 2
        const val MAX_PROGRESS = 100
    }
}
