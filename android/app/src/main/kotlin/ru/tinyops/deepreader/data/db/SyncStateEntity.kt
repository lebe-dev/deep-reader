package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import ru.tinyops.deepreader.core.model.MarkdownBudget
import ru.tinyops.deepreader.core.model.SentryConfig
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.model.Settings

/** The singleton row holding the sync cursor and the last server snapshot. */
@Entity(tableName = "sync_state")
data class SyncStateEntity(
    @PrimaryKey val id: String = SINGLETON_ID,
    val cursor: String? = null,
    @ColumnInfo(name = "settings_json") val settings: Settings? = null,
    @ColumnInfo(name = "markdown_budget_json") val markdownBudget: MarkdownBudget? = null,
    @ColumnInfo(name = "server_info_json") val serverInfo: ServerInfo? = null,
    @ColumnInfo(name = "sentry_config_json") val sentryConfig: SentryConfig? = null,
    @ColumnInfo(name = "last_synced_at") val lastSyncedAt: String? = null
) {
    companion object {
        /** Fixed primary key of the only row this table holds. */
        const val SINGLETON_ID: String = "singleton"
    }
}
