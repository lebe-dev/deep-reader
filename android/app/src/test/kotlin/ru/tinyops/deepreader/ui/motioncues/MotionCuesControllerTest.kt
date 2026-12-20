package ru.tinyops.deepreader.ui.motioncues

import android.hardware.SensorManager
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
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
import ru.tinyops.deepreader.core.motioncues.MotionCueOffset
import ru.tinyops.deepreader.core.motioncues.MotionCuesEngine
import ru.tinyops.deepreader.core.motioncues.MotionSensorSample
import ru.tinyops.deepreader.core.motioncues.VehicleMotionDetector
import ru.tinyops.deepreader.core.motioncues.VehicleMotionState
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.MotionCuesMode

@OptIn(ExperimentalCoroutinesApi::class)
class MotionCuesControllerTest {
    @Test
    fun offModeNeverRegistersSensorsInForeground() = runTest(UnconfinedTestDispatcher()) {
        val prefs = DevicePrefsStore(InMemoryPreferencesDataStore())
        prefs.setMotionCuesMode(MotionCuesMode.OFF)
        val bridge = FakeMotionSensorBridge()
        val controller = MotionCuesController(prefs, bridge, backgroundScope)

        controller.onStart()
        advanceUntilIdle()

        assertEquals(0, bridge.registerCalls.size)
        assertFalse(controller.uiState.value.visible)
        assertEquals(VehicleMotionState.IDLE, controller.uiState.value.vehicleState)
    }

    @Test
    fun backgroundNeverRegistersSensorsEvenWhenModeOn() = runTest(UnconfinedTestDispatcher()) {
        val prefs = DevicePrefsStore(InMemoryPreferencesDataStore())
        prefs.setMotionCuesMode(MotionCuesMode.ON)
        val bridge = FakeMotionSensorBridge()
        val controller = MotionCuesController(prefs, bridge, backgroundScope)

        advanceUntilIdle()
        assertEquals(0, bridge.registerCalls.size)
        assertFalse(controller.uiState.value.visible)

        controller.onStart()
        advanceUntilIdle()
        assertEquals(listOf(SensorManager.SENSOR_DELAY_GAME), bridge.registerCalls)
        assertTrue(controller.uiState.value.visible)

        controller.onStop()
        advanceUntilIdle()
        assertEquals(1, bridge.unregisterCalls)
        assertFalse(bridge.isRegistered)
        assertFalse(controller.uiState.value.visible)
        assertEquals(MotionCueOffset(0f, 0f), controller.readOffset())
    }

    @Test
    fun automaticModeSwitchesSamplingRateOnVehicleTransition() = runTest(UnconfinedTestDispatcher()) {
        val prefs = DevicePrefsStore(InMemoryPreferencesDataStore())
        val bridge = FakeMotionSensorBridge()
        val engine = MotionCuesEngine(
            detector = VehicleMotionDetector(
                VehicleMotionDetector.Config(
                    enterHoldSeconds = 0.2f,
                    stationaryExitSeconds = 1.0f
                )
            )
        )
        val controller = MotionCuesController(prefs, bridge, backgroundScope, engine)

        controller.onStart()
        advanceUntilIdle()

        assertEquals(listOf(SensorManager.SENSOR_DELAY_UI), bridge.registerCalls)
        assertFalse(controller.uiState.value.visible)
        assertEquals(VehicleMotionState.IDLE, controller.uiState.value.vehicleState)

        // Feed sustained forward acceleration to transition into VEHICLE_ACTIVE.
        var timestamp = 0L
        repeat(40) {
            bridge.emit(
                MotionSensorSample(
                    timestampNanos = timestamp,
                    linearAccelX = 0f,
                    linearAccelY = 0f,
                    linearAccelZ = 1.5f,
                    gravityX = 0f,
                    gravityY = 9.81f,
                    gravityZ = 0f
                )
            )
            timestamp += 20_000_000L
        }

        assertEquals(VehicleMotionState.VEHICLE_ACTIVE, controller.uiState.value.vehicleState)
        assertTrue(controller.uiState.value.visible)
        assertEquals(
            listOf(SensorManager.SENSOR_DELAY_UI, SensorManager.SENSOR_DELAY_GAME),
            bridge.registerCalls
        )
        assertNotEquals(MotionCueOffset(0f, 0f), controller.readOffset())
    }

    @Test
    fun switchingFromOnToOffUnregistersAndResets() = runTest(UnconfinedTestDispatcher()) {
        val prefs = DevicePrefsStore(InMemoryPreferencesDataStore())
        prefs.setMotionCuesMode(MotionCuesMode.ON)
        val bridge = FakeMotionSensorBridge()
        val controller = MotionCuesController(prefs, bridge, backgroundScope)

        controller.onStart()
        advanceUntilIdle()
        assertTrue(bridge.isRegistered)
        assertTrue(controller.uiState.value.visible)

        bridge.emit(
            MotionSensorSample(
                timestampNanos = 0L,
                linearAccelX = 0f,
                linearAccelY = 0f,
                linearAccelZ = 1.0f,
                gravityX = 0f,
                gravityY = 9.81f,
                gravityZ = 0f
            )
        )
        bridge.emit(
            MotionSensorSample(
                timestampNanos = 20_000_000L,
                linearAccelX = 0f,
                linearAccelY = 0f,
                linearAccelZ = 1.0f,
                gravityX = 0f,
                gravityY = 9.81f,
                gravityZ = 0f
            )
        )

        prefs.setMotionCuesMode(MotionCuesMode.OFF)
        advanceUntilIdle()

        assertFalse(bridge.isRegistered)
        assertEquals(1, bridge.unregisterCalls)
        assertFalse(controller.uiState.value.visible)
        assertEquals(MotionCueOffset(0f, 0f), controller.readOffset())
    }

    @Test
    fun missingSensorsDegradeGracefullyInOnAndAutomaticModes() = runTest(UnconfinedTestDispatcher()) {
        val prefs = DevicePrefsStore(InMemoryPreferencesDataStore())
        val bridge = FakeMotionSensorBridge(registrationSucceeds = false)
        val controller = MotionCuesController(prefs, bridge, backgroundScope)

        // AUTOMATIC mode without sensors stays hidden.
        controller.onStart()
        advanceUntilIdle()
        assertFalse(controller.uiState.value.visible)
        assertEquals(VehicleMotionState.IDLE, controller.uiState.value.vehicleState)
        assertEquals(MotionCueOffset(0f, 0f), controller.readOffset())

        // ON mode without sensors shows neutral stationary cues without crashing.
        prefs.setMotionCuesMode(MotionCuesMode.ON)
        advanceUntilIdle()
        assertTrue(controller.uiState.value.visible)
        assertEquals(VehicleMotionState.IDLE, controller.uiState.value.vehicleState)
        assertEquals(MotionCueOffset(0f, 0f), controller.readOffset())
    }

    private class InMemoryPreferencesDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        override val data: Flow<Preferences> = state

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            state.updateAndGet { transform(it) }
    }

    private class FakeMotionSensorBridge(
        private val registrationSucceeds: Boolean = true
    ) : MotionSensorBridge {
        override val hasPrimaryMotionSensors: Boolean = registrationSucceeds
        override val hasAccelerometerFallback: Boolean = false
        override val hasGyroscope: Boolean = registrationSucceeds

        val registerCalls = mutableListOf<Int>()
        var unregisterCalls = 0
        var isRegistered = false
        private var sampleCallback: ((MotionSensorSample) -> Unit)? = null

        override fun register(
            samplingPeriodUs: Int,
            displayRotationProvider: () -> Int,
            onSample: (MotionSensorSample) -> Unit
        ): Boolean {
            registerCalls += samplingPeriodUs
            if (!registrationSucceeds) {
                isRegistered = false
                sampleCallback = null
                return false
            }
            isRegistered = true
            sampleCallback = onSample
            return true
        }

        override fun unregister() {
            unregisterCalls += 1
            isRegistered = false
            sampleCallback = null
        }

        fun emit(sample: MotionSensorSample) {
            sampleCallback?.invoke(sample)
        }
    }
}
