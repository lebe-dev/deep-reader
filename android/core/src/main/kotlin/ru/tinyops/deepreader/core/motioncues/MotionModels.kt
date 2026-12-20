package ru.tinyops.deepreader.core.motioncues

/**
 * Single motion sensor snapshot in device coordinates.
 *
 * [displayRotation] follows Android Display.rotation values:
 * 0 = 0 deg, 1 = 90 deg, 2 = 180 deg, 3 = 270 deg.
 */
@Suppress("LongParameterList")
data class MotionSensorSample(
    val timestampNanos: Long,
    val linearAccelX: Float,
    val linearAccelY: Float,
    val linearAccelZ: Float,
    val gravityX: Float,
    val gravityY: Float,
    val gravityZ: Float,
    val gyroX: Float = 0f,
    val gyroY: Float = 0f,
    val gyroZ: Float = 0f,
    val displayRotation: Int = SensorAxisRemapper.ROTATION_0
)

data class GravityFilteredSample(
    val gravityX: Float,
    val gravityY: Float,
    val gravityZ: Float,
    val linearAccelX: Float,
    val linearAccelY: Float,
    val linearAccelZ: Float
)

data class GravityAlignedAccel(
    val vertical: Float,
    val horizontal: Float
)

/**
 * 2D screen-space cue acceleration.
 *
 * Positive X shifts cues right (leftward lateral acceleration).
 * Positive Y shifts cues down (forward vehicle acceleration).
 */
data class DisplayAcceleration(
    val x: Float,
    val y: Float
)

data class MotionCueOffset(
    val x: Float,
    val y: Float
)

enum class VehicleMotionState {
    IDLE,
    VEHICLE_ACTIVE
}

data class MotionCueFrame(
    val visible: Boolean,
    val offsetX: Float,
    val offsetY: Float,
    val vehicleState: VehicleMotionState = VehicleMotionState.IDLE
)
