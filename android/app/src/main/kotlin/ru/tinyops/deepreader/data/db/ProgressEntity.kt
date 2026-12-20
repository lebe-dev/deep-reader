package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Reading position of one article as an inclusive token index. */
@Entity(
    tableName = "progress",
    indices = [Index(value = ["updated_at"])]
)
data class ProgressEntity(
    @PrimaryKey @ColumnInfo(name = "article_id") val articleId: String,
    val position: Int,
    @ColumnInfo(name = "is_read") val isRead: Boolean,
    @ColumnInfo(name = "updated_at") val updatedAt: String,
    @ColumnInfo(name = "read_boundary") val readBoundary: Int? = null
)
