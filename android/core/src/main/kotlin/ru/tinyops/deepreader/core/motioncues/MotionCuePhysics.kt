package ru.tinyops.deepreader.core.motioncues

import kotlin.math.PI
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Spring-damper integrator for vehicle motion cue offsets.
 *
 * Vertical offset wraps continuously across [-verticalWrapPeriod/2, verticalWrapPeriod/2).
 * Horizontal offset is soft-clamped with tanh within (-maxHorizontalOffset, maxHorizontalOffset).
 */
class MotionCuePhysics(
    val verticalWrapPeriod: Float = DEFAULT_VERTICAL_WRAP_PERIOD,
    val maxHorizontalOffset: Float = DEFAULT_MAX_HORIZONTAL_OFFSET,
    private val accelGain: Float = DEFAULT_ACCEL_GAIN,
    private val springStiffness: Float = DEFAULT_SPRING_STIFFNESS,
    private val damping: Float = DEFAULT_DAMPING,
    private val gyroDampingFactor: Float = DEFAULT_GYRO_DAMPING_FACTOR,
    private val accelCutoffHz: Float = DEFAULT_ACCEL_CUTOFF_HZ
) {
    init {
        require(verticalWrapPeriod > 0f) { "verticalWrapPeriod must be > 0, got $verticalWrapPeriod" }
        require(maxHorizontalOffset > 0f) { "maxHorizontalOffset must be > 0, got $maxHorizontalOffset" }
    }

    private var filteredAccelX = 0f
    private var filteredAccelY = 0f
    private var rawOffsetX = 0f
    private var rawOffsetY = 0f
    private var velocityX = 0f
    private var velocityY = 0f

    fun update(displayAccelX: Float, displayAccelY: Float, gyroMagnitude: Float, dtSeconds: Float): MotionCueOffset {
        val dt = dtSeconds.coerceIn(0f, MAX_DT_SECONDS)
        if (dt <= 0f) {
            return currentOffset()
        }

        val rc = 1f / (TWO_PI * accelCutoffHz)
        val alpha = dt / (rc + dt)
        filteredAccelX += alpha * (displayAccelX - filteredAccelX)
        filteredAccelY += alpha * (displayAccelY - filteredAccelY)

        val handDampingScale = 1f / (1f + gyroDampingFactor * gyroMagnitude.coerceAtLeast(0f))
        val driveX = filteredAccelX * accelGain * handDampingScale
        val driveY = filteredAccelY * accelGain * handDampingScale

        val forceX = driveX - springStiffness * rawOffsetX - damping * velocityX
        val forceY = driveY - springStiffness * rawOffsetY - damping * velocityY

        velocityX += forceX * dt
        velocityY += forceY * dt
        rawOffsetX += velocityX * dt
        rawOffsetY += velocityY * dt

        return currentOffset()
    }

    fun currentOffset(): MotionCueOffset {
        val clampedX = maxHorizontalOffset * tanh(rawOffsetX / maxHorizontalOffset)
        val wrappedY = wrapCentered(rawOffsetY, verticalWrapPeriod)
        return MotionCueOffset(x = clampedX, y = wrappedY)
    }

    fun reset() {
        filteredAccelX = 0f
        filteredAccelY = 0f
        rawOffsetX = 0f
        rawOffsetY = 0f
        velocityX = 0f
        velocityY = 0f
    }

    private fun wrapCentered(value: Float, period: Float): Float {
        val half = period * 0.5f
        var shifted = (value + half) % period
        if (shifted < 0f) {
            shifted += period
        }
        return shifted - half
    }

    companion object {
        const val DEFAULT_VERTICAL_WRAP_PERIOD = 1f
        const val DEFAULT_MAX_HORIZONTAL_OFFSET = 1f
        const val DEFAULT_ACCEL_GAIN = 0.5f
        const val DEFAULT_SPRING_STIFFNESS = 6.0f
        const val DEFAULT_DAMPING = 4.6f
        const val DEFAULT_GYRO_DAMPING_FACTOR = 0.35f
        const val DEFAULT_ACCEL_CUTOFF_HZ = 2.0f

        private const val TWO_PI = (2.0 * PI).toFloat()
        private const val MAX_DT_SECONDS = 0.1f
    }
}

/**
 * Coordinates sensor remapping, vehicle detection, and cue offset physics.
 */
class MotionCuesEngine(
    private val detector: VehicleMotionDetector = VehicleMotionDetector(),
    private val physics: MotionCuePhysics = MotionCuePhysics()
) {
    private var lastTimestampNanos: Long? = null
    private var lastVehicleState: VehicleMotionState = VehicleMotionState.IDLE

    fun processSample(sample: MotionSensorSample, forceActive: Boolean = false): MotionCueFrame {
        val dt = consumeDeltaSeconds(sample.timestampNanos)
        val vehicleState = detector.update(sample)
        lastVehicleState = vehicleState

        val visible = forceActive || vehicleState == VehicleMotionState.VEHICLE_ACTIVE
        if (!visible) {
            physics.reset()
            return MotionCueFrame(
                visible = false,
                offsetX = 0f,
                offsetY = 0f,
                vehicleState = vehicleState
            )
        }

        val displayAccel =
            SensorAxisRemapper.remapToDisplay(
                accelX = sample.linearAccelX,
                accelY = sample.linearAccelY,
                accelZ = sample.linearAccelZ,
                gravityX = sample.gravityX,
                gravityY = sample.gravityY,
                gravityZ = sample.gravityZ,
                displayRotation = sample.displayRotation
            )
        val gyroMag =
            sqrt(
                sample.gyroX * sample.gyroX +
                    sample.gyroY * sample.gyroY +
                    sample.gyroZ * sample.gyroZ
            )
        val offset = physics.update(displayAccel.x, displayAccel.y, gyroMag, dt)
        return MotionCueFrame(
            visible = true,
            offsetX = offset.x,
            offsetY = offset.y,
            vehicleState = vehicleState
        )
    }

    /**
     * Advances spring return for display frame ticks without a new sensor event.
     */
    fun step(timestampNanos: Long, forceActive: Boolean = false): MotionCueFrame {
        val dt = consumeDeltaSeconds(timestampNanos)
        val visible = forceActive || lastVehicleState == VehicleMotionState.VEHICLE_ACTIVE
        if (!visible) {
            physics.reset()
            return MotionCueFrame(
                visible = false,
                offsetX = 0f,
                offsetY = 0f,
                vehicleState = lastVehicleState
            )
        }
        val offset = physics.update(displayAccelX = 0f, displayAccelY = 0f, gyroMagnitude = 0f, dtSeconds = dt)
        return MotionCueFrame(
            visible = true,
            offsetX = offset.x,
            offsetY = offset.y,
            vehicleState = lastVehicleState
        )
    }

    fun reset() {
        detector.reset()
        physics.reset()
        lastTimestampNanos = null
        lastVehicleState = VehicleMotionState.IDLE
    }

    private fun consumeDeltaSeconds(timestampNanos: Long): Float {
        val prevTs = lastTimestampNanos
        lastTimestampNanos = timestampNanos
        if (prevTs == null) {
            return 0f
        }
        return ((timestampNanos - prevTs) * NANOS_TO_SECONDS).coerceIn(0f, MAX_STEP_DT_SECONDS)
    }

    companion object {
        private const val NANOS_TO_SECONDS = 1e-9f
        private const val MAX_STEP_DT_SECONDS = 0.1f
    }
}
