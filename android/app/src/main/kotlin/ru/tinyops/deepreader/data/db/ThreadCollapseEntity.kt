package ru.tinyops.deepreader.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** The folded comment branches of one article thread. */
@Entity(
    tableName = "thread_collapse",
    indices = [Index(value = ["updated_at"])]
)
data class ThreadCollapseEntity(
    @PrimaryKey @ColumnInfo(name = "article_id") val articleId: String,
    @ColumnInfo(name = "collapsed_json") val collapsed: List<Int>,
    @ColumnInfo(name = "updated_at") val updatedAt: String
)
