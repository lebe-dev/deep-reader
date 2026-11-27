package ru.tinyops.deepreader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** GET /api/stats library counters. */
@Serializable
data class StatsResponse(
    val total: Int,
    /** Articles in a non-terminal pipeline stage. */
    @SerialName("in_progress") val inProgress: Int,
    /** Enriched articles. */
    val ready: Int,
    /** Articles whose current stage failed. */
    val failed: Int
)
