package ru.tinyops.deepreader.ui.motioncues

import androidx.compose.ui.graphics.luminance
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test
import ru.tinyops.deepreader.core.motioncues.MotionSensorSample
import ru.tinyops.deepreader.core.motioncues.VehicleMotionState
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.MotionCuesMode
import ru.tinyops.deepreader.ui.theme.ThemeVariant

@OptIn(ExperimentalCoroutinesApi::class)
class VehicleMotionCuesOverlayTest {
    @Test
    fun motionCueDotColorsHaveDualToneContrastForAllThemes() {
        ThemeVariant.entries.forEach { variant ->
            val colors = motionCueDotColors(variant)
            assertNotEquals(colors.fill, colors.stroke, "Fill and stroke must differ for $variant")
            val luminanceGap = abs(colors.fill.luminance() - colors.stroke.luminance())
            assertTrue(
                luminanceGap >= 0.4f,
                "Expected clear luminance contrast for $variant, got $luminanceGap"
            )
            if (variant.isDark) {
                assertTrue(
                    colors.fill.luminance() > colors.stroke.luminance(),
                    "Dark theme $variant should use light dot fill with dark outer ring"
                )
            } else {
                assertTrue(
                    colors.fill.luminance() < colors.stroke.luminance(),
                    "Light theme $variant should use dark dot fill with light outer ring"
                )
            }
        }
    }

    @Test
    fun overlayStateTransitionsFollowModeChanges() = runTest(UnconfinedTestDispatcher()) {
        val prefs = DevicePrefsStore(InMemoryPreferencesDataStore())
        val bridge = StubMotionSensorBridge()
        val controller = MotionCuesController(prefs, bridge, backgroundScope)

        controller.onStart()
        advanceUntilIdle()
        assertFalse(controller.uiState.value.visible)
        assertEquals(VehicleMotionState.IDLE, controller.uiState.value.vehicleState)

        prefs.setMotionCuesMode(MotionCuesMode.ON)
        advanceUntilIdle()
        assertTrue(controller.uiState.value.visible)

        prefs.setMotionCuesMode(MotionCuesMode.OFF)
        advanceUntilIdle()
        assertFalse(controller.uiState.value.visible)
    }

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            state.updateAndGet { transform(it) }
    }

    private class StubMotionSensorBridge : MotionSensorBridge {
        override val hasPrimaryMotionSensors: Boolean = true
        override val hasAccelerometerFallback: Boolean = false
        override val hasGyroscope: Boolean = true

        override fun register(
            samplingPeriodUs: Int,
            displayRotationProvider: () -> Int,
            onSample: (MotionSensorSample) -> Unit
        ): Boolean = true

        override fun unregister() = Unit
    }
}
