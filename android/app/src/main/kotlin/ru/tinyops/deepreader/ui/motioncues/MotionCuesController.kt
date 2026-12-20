package ru.tinyops.deepreader.ui.motioncues

import android.hardware.SensorManager
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import ru.tinyops.deepreader.core.motioncues.MotionCueOffset
import ru.tinyops.deepreader.core.motioncues.MotionCuesEngine
import ru.tinyops.deepreader.core.motioncues.MotionSensorSample
import ru.tinyops.deepreader.core.motioncues.SensorAxisRemapper
import ru.tinyops.deepreader.core.motioncues.VehicleMotionState
import ru.tinyops.deepreader.data.prefs.DevicePrefsStore
import ru.tinyops.deepreader.data.prefs.MotionCuesMode
import ru.tinyops.deepreader.di.ApplicationScope

/** Compose-observable state that changes only on visibility or motion state transitions. */
data class MotionCuesUiState(
    val visible: Boolean = false,
    val vehicleState: VehicleMotionState = VehicleMotionState.IDLE
)

/**
 * Coordinates preference mode, activity foreground lifecycle, adaptive sensor sampling,
 * and offset updates for the vehicle motion cues overlay.
 */
@Singleton
class MotionCuesController internal constructor(
    private val devicePrefsStore: DevicePrefsStore,
    private val sensorBridge: MotionSensorBridge,
    private val scope: CoroutineScope,
    private val engine: MotionCuesEngine
) {
    @Inject
    constructor(
        devicePrefsStore: DevicePrefsStore,
        sensorBridge: MotionSensorBridge,
        @ApplicationScope scope: CoroutineScope
    ) : this(
        devicePrefsStore = devicePrefsStore,
        sensorBridge = sensorBridge,
        scope = scope,
        engine = MotionCuesEngine()
    )

    private val lock = Any()
    private val isForeground = MutableStateFlow(false)
    private val _uiState = MutableStateFlow(MotionCuesUiState())
    val uiState: StateFlow<MotionCuesUiState> = _uiState.asStateFlow()

    @Volatile
    private var currentOffset: MotionCueOffset = ZERO_OFFSET

    @Volatile
    private var displayRotationProvider: () -> Int = { SensorAxisRemapper.ROTATION_0 }

    private var observationJob: Job? = null
    private var activeMode: MotionCuesMode = MotionCuesMode.OFF
    private var activeForeground: Boolean = false
    private var registeredSamplingPeriod: Int? = null
    private var sensorsActive: Boolean = false

    /** Starts foreground observation and sensor management. */
    fun onStart(rotationProvider: () -> Int = displayRotationProvider) {
        displayRotationProvider = rotationProvider
        ensureObserving()
        isForeground.value = true
    }

    /** Stops sensor registration while the app is not in the foreground. */
    fun onStop() {
        isForeground.value = false
        synchronized(lock) {
            activeForeground = false
            stopSensorsLocked()
        }
    }

    /** Returns the latest cue offset for draw-phase reads without triggering recomposition. */
    fun readOffset(): MotionCueOffset = currentOffset

    /** Advances spring-damper physics on frame ticks when cues are visible and backed by sensors. */
    fun advanceFrame(timestampNanos: Long): MotionCueOffset {
        synchronized(lock) {
            if (!activeForeground || !sensorsActive || !_uiState.value.visible) {
                return currentOffset
            }
            val forceActive = activeMode == MotionCuesMode.ON
            val frame = engine.step(timestampNanos, forceActive = forceActive)
            currentOffset = MotionCueOffset(frame.offsetX, frame.offsetY)
            return currentOffset
        }
    }

    private fun ensureObserving() {
        synchronized(lock) {
            if (observationJob?.isActive == true) return
            observationJob = scope.launch {
                val modeFlow = devicePrefsStore.prefs
                    .map { it.motionCuesMode }
                    .distinctUntilChanged()
                combine(modeFlow, isForeground) { mode, foreground -> mode to foreground }
                    .collect { (mode, foreground) ->
                        applyPolicy(mode, foreground)
                    }
            }
        }
    }

    private fun applyPolicy(mode: MotionCuesMode, foreground: Boolean) {
        synchronized(lock) {
            val modeChanged = activeMode != mode
            activeMode = mode
            activeForeground = foreground

            if (!foreground || mode == MotionCuesMode.OFF) {
                stopSensorsLocked()
                return
            }

            if (modeChanged) {
                engine.reset()
                currentOffset = ZERO_OFFSET
            }

            val desiredDelay = desiredSamplingPeriod(mode, _uiState.value.vehicleState)
            val isRegistered = registeredSamplingPeriod == desiredDelay && sensorsActive
            if (!isRegistered) {
                registerSensorsLocked(desiredDelay)
            }

            val nextState = when {
                mode == MotionCuesMode.ON -> MotionCuesUiState(
                    visible = true,
                    vehicleState = if (sensorsActive) _uiState.value.vehicleState else VehicleMotionState.IDLE
                )
                !sensorsActive -> MotionCuesUiState(visible = false, vehicleState = VehicleMotionState.IDLE)
                else -> _uiState.value
            }
            publishUiStateLocked(nextState)
        }
    }

    private fun registerSensorsLocked(samplingPeriodUs: Int) {
        val registered = sensorBridge.register(
            samplingPeriodUs = samplingPeriodUs,
            displayRotationProvider = { displayRotationProvider() },
            onSample = ::onSensorSample
        )
        sensorsActive = registered
        registeredSamplingPeriod = if (registered) samplingPeriodUs else null
    }

    private fun stopSensorsLocked() {
        if (registeredSamplingPeriod != null || sensorsActive) {
            sensorBridge.unregister()
        }
        registeredSamplingPeriod = null
        sensorsActive = false
        engine.reset()
        currentOffset = ZERO_OFFSET
        publishUiStateLocked(MotionCuesUiState(visible = false, vehicleState = VehicleMotionState.IDLE))
    }

    private fun onSensorSample(sample: MotionSensorSample) {
        var reregisterDelay: Int? = null
        synchronized(lock) {
            if (!activeForeground || activeMode == MotionCuesMode.OFF || !sensorsActive) {
                return
            }
            val forceActive = activeMode == MotionCuesMode.ON
            val frame = engine.processSample(sample, forceActive = forceActive)
            currentOffset = MotionCueOffset(frame.offsetX, frame.offsetY)

            val nextState = MotionCuesUiState(
                visible = frame.visible,
                vehicleState = frame.vehicleState
            )
            publishUiStateLocked(nextState)

            if (activeMode == MotionCuesMode.AUTOMATIC) {
                val desiredDelay = desiredSamplingPeriod(activeMode, frame.vehicleState)
                if (registeredSamplingPeriod != desiredDelay) {
                    reregisterDelay = desiredDelay
                }
            }
        }
        if (reregisterDelay != null) {
            synchronized(lock) {
                if (activeForeground && activeMode == MotionCuesMode.AUTOMATIC) {
                    registerSensorsLocked(reregisterDelay)
                }
            }
        }
    }

    private fun publishUiStateLocked(next: MotionCuesUiState) {
        if (_uiState.value != next) {
            _uiState.value = next
        }
    }

    companion object {
        private val ZERO_OFFSET = MotionCueOffset(0f, 0f)
    }
}

private fun desiredSamplingPeriod(mode: MotionCuesMode, vehicleState: VehicleMotionState): Int = when (mode) {
    MotionCuesMode.ON -> SensorManager.SENSOR_DELAY_GAME
    MotionCuesMode.AUTOMATIC -> if (vehicleState == VehicleMotionState.VEHICLE_ACTIVE) {
        SensorManager.SENSOR_DELAY_GAME
    } else {
        SensorManager.SENSOR_DELAY_UI
    }
    MotionCuesMode.OFF -> SensorManager.SENSOR_DELAY_UI
}
