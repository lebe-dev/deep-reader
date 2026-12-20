package ru.tinyops.deepreader.core.motioncues

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Detects sustained vehicle motion while rejecting handheld jitter, rotation, and walking.
 */
class VehicleMotionDetector(
    private val config: Config = Config()
) {
    data class Config(
        val horizontalCutoffHz: Float = 0.7f,
        val enterAccelThreshold: Float = 0.28f,
        val activeAccelThreshold: Float = 0.22f,
        val enterHoldSeconds: Float = 5.0f,
        val stationaryExitSeconds: Float = 25.0f,
        val walkingExitSeconds: Float = 3.0f,
        val walkingMinFreqHz: Float = 1.25f,
        val walkingMaxFreqHz: Float = 2.9f,
        val walkingBandHighPassHz: Float = 1.0f,
        val walkingBandLowPassHz: Float = 3.2f,
        val walkingVerticalThreshold: Float = 0.45f,
        val walkingCrossingHysteresis: Float = 0.15f,
        val gyroSuppressionThreshold: Float = 0.85f,
        val gyroSuppressionCooldownSeconds: Float = 0.4f
    )

    var state: VehicleMotionState = VehicleMotionState.IDLE
        private set

    private var lastTimestampNanos: Long? = null

    private var lpAccelX = 0f
    private var lpAccelY = 0f
    private var lpAccelZ = 0f

    private var hpVerticalPrevIn = 0f
    private var hpVerticalPrevOut = 0f
    private var bpVertical = 0f
    private var verticalEnvelope = 0f
    private var armedForCrossing = false
    private var lastCrossingTimeSeconds: Float? = null
    private var elapsedSeconds = 0f
    private var walkingConfidence = 0f

    private var gyroCooldownRemaining = 0f
    private var enterAccumulator = 0f
    private var stationaryTimer = 0f
    private var walkingExitTimer = 0f

    fun update(sample: MotionSensorSample): VehicleMotionState {
        val prevTs = lastTimestampNanos
        lastTimestampNanos = sample.timestampNanos
        if (prevTs == null) {
            return state
        }

        val dt = ((sample.timestampNanos - prevTs) * NANOS_TO_SECONDS).coerceIn(MIN_DT_SECONDS, MAX_DT_SECONDS)
        elapsedSeconds += dt

        val lpHorizontalMag = updateHorizontalFilter(sample, dt)
        val isWalking = updateWalkingDetector(sample, dt)
        val rotationSuppressed = updateGyroSuppression(sample, dt)

        if (state == VehicleMotionState.IDLE) {
            updateIdleState(lpHorizontalMag, isWalking, rotationSuppressed, dt)
        } else {
            updateActiveState(lpHorizontalMag, isWalking, rotationSuppressed, dt)
        }

        return state
    }

    fun reset() {
        state = VehicleMotionState.IDLE
        lastTimestampNanos = null
        lpAccelX = 0f
        lpAccelY = 0f
        lpAccelZ = 0f
        hpVerticalPrevIn = 0f
        hpVerticalPrevOut = 0f
        bpVertical = 0f
        verticalEnvelope = 0f
        armedForCrossing = false
        lastCrossingTimeSeconds = null
        elapsedSeconds = 0f
        walkingConfidence = 0f
        gyroCooldownRemaining = 0f
        enterAccumulator = 0f
        stationaryTimer = 0f
        walkingExitTimer = 0f
    }

    private fun updateHorizontalFilter(sample: MotionSensorSample, dt: Float): Float {
        val rc = 1f / (TWO_PI * config.horizontalCutoffHz)
        val alpha = dt / (rc + dt)
        lpAccelX += alpha * (sample.linearAccelX - lpAccelX)
        lpAccelY += alpha * (sample.linearAccelY - lpAccelY)
        lpAccelZ += alpha * (sample.linearAccelZ - lpAccelZ)

        val projected =
            SensorAxisRemapper.projectGravityAligned(
                linearX = lpAccelX,
                linearY = lpAccelY,
                linearZ = lpAccelZ,
                gravityX = sample.gravityX,
                gravityY = sample.gravityY,
                gravityZ = sample.gravityZ
            )
        return projected.horizontal
    }

    private fun updateWalkingDetector(sample: MotionSensorSample, dt: Float): Boolean {
        val projected =
            SensorAxisRemapper.projectGravityAligned(
                linearX = sample.linearAccelX,
                linearY = sample.linearAccelY,
                linearZ = sample.linearAccelZ,
                gravityX = sample.gravityX,
                gravityY = sample.gravityY,
                gravityZ = sample.gravityZ
            )
        val vertical = projected.vertical

        val hpRc = 1f / (TWO_PI * config.walkingBandHighPassHz)
        val hpAlpha = hpRc / (hpRc + dt)
        val hpOut = hpAlpha * (hpVerticalPrevOut + vertical - hpVerticalPrevIn)
        hpVerticalPrevIn = vertical
        hpVerticalPrevOut = hpOut

        val lpRc = 1f / (TWO_PI * config.walkingBandLowPassHz)
        val lpAlpha = dt / (lpRc + dt)
        bpVertical += lpAlpha * (hpOut - bpVertical)

        val absBp = abs(bpVertical)
        val envAlpha = if (absBp > verticalEnvelope) dt / (0.08f + dt) else dt / (0.45f + dt)
        verticalEnvelope += envAlpha * (absBp - verticalEnvelope)

        if (bpVertical < -config.walkingCrossingHysteresis) {
            armedForCrossing = true
        } else if (armedForCrossing && bpVertical > config.walkingCrossingHysteresis) {
            armedForCrossing = false
            recordPositiveCrossing()
        }

        val lastCrossing = lastCrossingTimeSeconds
        if (lastCrossing == null || elapsedSeconds - lastCrossing > MAX_STEP_GAP_SECONDS) {
            walkingConfidence = max(0f, walkingConfidence - dt * WALK_TIMEOUT_DECAY_RATE)
        } else if (verticalEnvelope < config.walkingVerticalThreshold) {
            walkingConfidence = max(0f, walkingConfidence - dt * WALK_LOW_ENERGY_DECAY_RATE)
        }

        return walkingConfidence >= WALK_ACTIVE_CONFIDENCE
    }

    private fun recordPositiveCrossing() {
        val prevCrossing = lastCrossingTimeSeconds
        lastCrossingTimeSeconds = elapsedSeconds
        if (prevCrossing == null) {
            return
        }
        val period = elapsedSeconds - prevCrossing
        if (period <= 0f) {
            return
        }
        val freq = 1f / period
        val inBand = freq in config.walkingMinFreqHz..config.walkingMaxFreqHz
        walkingConfidence =
            if (inBand && verticalEnvelope >= config.walkingVerticalThreshold) {
                (walkingConfidence + WALK_CONFIDENCE_STEP).coerceAtMost(1f)
            } else {
                max(0f, walkingConfidence - WALK_CONFIDENCE_DECAY_STEP)
            }
    }

    private fun updateGyroSuppression(sample: MotionSensorSample, dt: Float): Boolean {
        val gyroMag =
            sqrt(
                sample.gyroX * sample.gyroX +
                    sample.gyroY * sample.gyroY +
                    sample.gyroZ * sample.gyroZ
            )
        if (gyroMag >= config.gyroSuppressionThreshold) {
            gyroCooldownRemaining = config.gyroSuppressionCooldownSeconds
        } else if (gyroCooldownRemaining > 0f) {
            gyroCooldownRemaining = max(0f, gyroCooldownRemaining - dt)
        }
        return gyroCooldownRemaining > 0f
    }

    private fun updateIdleState(lpHorizontalMag: Float, isWalking: Boolean, rotationSuppressed: Boolean, dt: Float) {
        if (isWalking) {
            enterAccumulator = max(0f, enterAccumulator - dt * WALK_ENTER_DECAY_RATE)
            return
        }
        if (rotationSuppressed) {
            enterAccumulator = max(0f, enterAccumulator - dt * ROTATION_ENTER_DECAY_RATE)
            return
        }
        if (lpHorizontalMag >= config.enterAccelThreshold) {
            enterAccumulator = (enterAccumulator + dt).coerceAtMost(config.enterHoldSeconds)
        } else {
            enterAccumulator = max(0f, enterAccumulator - dt * IDLE_ENTER_DECAY_RATE)
        }

        if (enterAccumulator >= config.enterHoldSeconds) {
            state = VehicleMotionState.VEHICLE_ACTIVE
            stationaryTimer = 0f
            walkingExitTimer = 0f
        }
    }

    private fun updateActiveState(lpHorizontalMag: Float, isWalking: Boolean, rotationSuppressed: Boolean, dt: Float) {
        if (isWalking) {
            walkingExitTimer += dt
            if (walkingExitTimer >= config.walkingExitSeconds) {
                transitionToIdle()
            }
            return
        }
        walkingExitTimer = max(0f, walkingExitTimer - dt)

        if (lpHorizontalMag >= config.activeAccelThreshold && !rotationSuppressed) {
            stationaryTimer = 0f
        } else {
            stationaryTimer += dt
            if (stationaryTimer >= config.stationaryExitSeconds) {
                transitionToIdle()
            }
        }
    }

    private fun transitionToIdle() {
        state = VehicleMotionState.IDLE
        enterAccumulator = 0f
        stationaryTimer = 0f
        walkingExitTimer = 0f
    }

    companion object {
        private const val TWO_PI = (2.0 * PI).toFloat()
        private const val NANOS_TO_SECONDS = 1e-9f
        private const val MIN_DT_SECONDS = 0.001f
        private const val MAX_DT_SECONDS = 0.2f
        private const val WALK_CONFIDENCE_STEP = 0.5f
        private const val WALK_CONFIDENCE_DECAY_STEP = 0.35f
        private const val WALK_TIMEOUT_DECAY_RATE = 0.9f
        private const val WALK_LOW_ENERGY_DECAY_RATE = 0.8f
        private const val WALK_ACTIVE_CONFIDENCE = 0.45f
        private const val MAX_STEP_GAP_SECONDS = 0.9f
        private const val WALK_ENTER_DECAY_RATE = 2.0f
        private const val ROTATION_ENTER_DECAY_RATE = 0.25f
        private const val IDLE_ENTER_DECAY_RATE = 0.35f
    }
}
