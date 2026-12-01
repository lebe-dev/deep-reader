package ru.tinyops.deepreader.data.db

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalPipelineModeTest {
    @Test
    fun noModeIsUnsetAndRunsNothingOnDevice() {
        assertFalse(LocalPipelineMode.isSet(LocalPipelineMode.NONE))
        assertFalse(LocalPipelineMode.fetchesOnDevice(LocalPipelineMode.NONE))
        assertFalse(LocalPipelineMode.enrichesOnDevice(LocalPipelineMode.NONE))
    }

    @Test
    fun eachModeSelectsItsStages() {
        assertTrue(LocalPipelineMode.fetchesOnDevice(LocalPipelineMode.FETCH))
        assertFalse(LocalPipelineMode.enrichesOnDevice(LocalPipelineMode.FETCH))

        assertFalse(LocalPipelineMode.fetchesOnDevice(LocalPipelineMode.ENRICH))
        assertTrue(LocalPipelineMode.enrichesOnDevice(LocalPipelineMode.ENRICH))

        assertTrue(LocalPipelineMode.fetchesOnDevice(LocalPipelineMode.ALL))
        assertTrue(LocalPipelineMode.enrichesOnDevice(LocalPipelineMode.ALL))
    }

    @Test
    fun anyNonBlankValueCountsAsSet() {
        assertTrue(LocalPipelineMode.isSet(LocalPipelineMode.ALL))
        assertFalse(LocalPipelineMode.isSet(" "))
    }
}
