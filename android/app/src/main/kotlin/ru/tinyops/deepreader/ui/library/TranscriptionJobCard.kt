package ru.tinyops.deepreader.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ru.tinyops.deepreader.R
import ru.tinyops.deepreader.data.db.TranscriptionJobEntity
import ru.tinyops.deepreader.data.db.TranscriptionJobStatus

/** Job statuses that still run or wait for a worker. */
internal val ActiveTranscriptionStatuses = setOf(
    TranscriptionJobStatus.QUEUED,
    TranscriptionJobStatus.PROBING,
    TranscriptionJobStatus.DOWNLOADING,
    TranscriptionJobStatus.EXTRACTING,
    TranscriptionJobStatus.TRANSCRIBING,
    TranscriptionJobStatus.UPLOADING
)

/** Callbacks of a transcription job card. */
data class TranscriptionJobActions(
    val onCancel: (String) -> Unit,
    val onRetry: (String) -> Unit,
    val onDismiss: (String) -> Unit
)

/**
 * One queued, running, or failed YouTube transcription.
 *
 * The card mirrors an article card: an active job animates the processing
 * border and reports its stage with a progress bar, while a failed or cancelled
 * job explains the outcome and offers retry and dismiss.
 */
@Composable
fun TranscriptionJobCard(job: TranscriptionJobEntity, actions: TranscriptionJobActions, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    val isActive = job.status in ActiveTranscriptionStatuses
    val borderModifier = when {
        isActive -> Modifier.processingBorder(shape)
        job.status == TranscriptionJobStatus.FAILED -> Modifier.border(1.dp, colors.error, shape)
        else -> Modifier.border(1.dp, colors.outlineVariant, shape)
    }
    Column(
        modifier = modifier
            .clip(shape)
            .background(colors.surfaceContainerLow)
            .then(borderModifier)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.Top) {
            TranscriptionJobTitle(job = job, modifier = Modifier.weight(1f))
            if (isActive && job.progressStage.isNotBlank()) {
                Spacer(Modifier.width(8.dp))
                TranscriptionStageBadge(stage = job.progressStage)
            }
        }
        if (isActive) {
            TranscriptionJobProgress(percent = job.progressPercent)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { actions.onCancel(job.id) }) {
                    Text(stringResource(R.string.youtube_transcription_cancel))
                }
            }
        } else {
            TranscriptionOutcome(status = job.status, error = job.error)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = { actions.onRetry(job.id) }) {
                    Text(stringResource(R.string.article_retry))
                }
                TextButton(onClick = { actions.onDismiss(job.id) }) {
                    Text(stringResource(R.string.library_transcription_dismiss))
                }
            }
        }
    }
}

@Composable
private fun TranscriptionJobTitle(job: TranscriptionJobEntity, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(
            text = job.title.ifBlank { job.sourceUrl },
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (job.author.isNotBlank()) {
            Text(
                text = job.author,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TranscriptionJobProgress(percent: Int?) {
    val colors = MaterialTheme.colorScheme
    val progressLabel = stringResource(R.string.library_transcription_progress)
    val modifier = Modifier
        .fillMaxWidth()
        .padding(top = 8.dp)
        .height(4.dp)
        .clip(RoundedCornerShape(2.dp))
        .semantics { contentDescription = progressLabel }
    if (percent == null) {
        LinearProgressIndicator(
            modifier = modifier,
            color = colors.primary.copy(alpha = 0.6f),
            trackColor = colors.surfaceVariant
        )
    } else {
        LinearProgressIndicator(
            progress = { percent.coerceIn(0, 100) / 100f },
            modifier = modifier,
            color = colors.primary.copy(alpha = 0.6f),
            trackColor = colors.surfaceVariant
        )
    }
}

@Composable
private fun TranscriptionStageBadge(stage: String) {
    if (stage.isBlank()) return
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.secondaryContainer,
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier.widthIn(max = MAX_STAGE_BADGE_WIDTH)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(colors.primary)
            )
            Spacer(Modifier.size(4.dp))
            Text(
                text = stage,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun TranscriptionOutcome(status: String, error: String) {
    val colors = MaterialTheme.colorScheme
    val cancelled = status == TranscriptionJobStatus.CANCELLED
    val message = when {
        cancelled -> stringResource(R.string.library_transcription_cancelled)
        error.isNotBlank() -> error
        else -> stringResource(R.string.youtube_transcription_failed)
    }
    Surface(
        color = if (cancelled) colors.surfaceContainerHigh else colors.errorContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp)
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = if (cancelled) colors.onSurfaceVariant else colors.onErrorContainer,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
        )
    }
}

private val MAX_STAGE_BADGE_WIDTH = 168.dp
