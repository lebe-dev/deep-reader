package ru.tinyops.deepreader.core.motioncues

import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Low-pass filter that estimates gravity from raw accelerometer readings.
 */
class GravityFallbackFilter(
    private val alpha: Float = DEFAULT_ALPHA
) {
    private var initialized = false
    private var gx = 0f
    private var gy = 0f
    private var gz = 0f

    init {
        require(alpha in 0f..1f) { "alpha must be in [0, 1], got $alpha" }
    }

    fun filter(accelX: Float, accelY: Float, accelZ: Float): GravityFilteredSample {
        if (!initialized) {
            gx = accelX
            gy = accelY
            gz = accelZ
            initialized = true
        } else {
            val oneMinusAlpha = 1f - alpha
            gx = alpha * gx + oneMinusAlpha * accelX
            gy = alpha * gy + oneMinusAlpha * accelY
            gz = alpha * gz + oneMinusAlpha * accelZ
        }
        return GravityFilteredSample(
            gravityX = gx,
            gravityY = gy,
            gravityZ = gz,
            linearAccelX = accelX - gx,
            linearAccelY = accelY - gy,
            linearAccelZ = accelZ - gz
        )
    }

    fun reset() {
        initialized = false
        gx = 0f
        gy = 0f
        gz = 0f
    }

    companion object {
        const val DEFAULT_ALPHA = 0.88f
    }
}

/**
 * Projects device-space linear acceleration into gravity-aligned and display-relative axes.
 */
object SensorAxisRemapper {
    const val ROTATION_0 = 0
    const val ROTATION_90 = 1
    const val ROTATION_180 = 2
    const val ROTATION_270 = 3

    private const val MIN_VECTOR_NORM = 1e-3f

    fun projectGravityAligned(
        linearX: Float,
        linearY: Float,
        linearZ: Float,
        gravityX: Float,
        gravityY: Float,
        gravityZ: Float
    ): GravityAlignedAccel {
        val gNorm = sqrt(gravityX * gravityX + gravityY * gravityY + gravityZ * gravityZ)
        if (gNorm < MIN_VECTOR_NORM) {
            return GravityAlignedAccel(
                vertical = linearZ,
                horizontal = hypot(linearX, linearY)
            )
        }
        val gnx = gravityX / gNorm
        val gny = gravityY / gNorm
        val gnz = gravityZ / gNorm

        val vertical = linearX * gnx + linearY * gny + linearZ * gnz
        val hx = linearX - vertical * gnx
        val hy = linearY - vertical * gny
        val hz = linearZ - vertical * gnz
        val horizontal = sqrt(hx * hx + hy * hy + hz * hz)
        return GravityAlignedAccel(vertical = vertical, horizontal = horizontal)
    }

    /**
     * Remaps linear acceleration to display-relative cue coordinates.
     *
     * Forward acceleration yields positive Y (downward cue shift).
     * Braking yields negative Y (upward cue shift).
     * Leftward lateral acceleration yields positive X (rightward cue shift).
     */
    fun remapToDisplay(
        accelX: Float,
        accelY: Float,
        accelZ: Float,
        gravityX: Float,
        gravityY: Float,
        gravityZ: Float,
        displayRotation: Int = ROTATION_0
    ): DisplayAcceleration {
        val (ax, ay, az) = rotateToScreen(accelX, accelY, accelZ, displayRotation)
        val (gx, gy, gz) = rotateToScreen(gravityX, gravityY, gravityZ, displayRotation)

        val gNorm = sqrt(gx * gx + gy * gy + gz * gz)
        val forwardNorm = hypot(gy, gz)
        if (gNorm < MIN_VECTOR_NORM || forwardNorm < MIN_VECTOR_NORM) {
            return DisplayAcceleration(x = -ax, y = ay)
        }

        // Unit horizontal forward vector in screen YZ plane (perpendicular to gravity).
        // Upright phone (0, +g, 0) -> (0, 0, -1). Flat phone (0, 0, +g) -> (0, +1, 0).
        val fx = 0f
        val fy = gz / forwardNorm
        val fz = -gy / forwardNorm

        // Unit lateral-right vector perpendicular to both gravity and forward axis.
        val gnx = gx / gNorm
        val gny = gy / gNorm
        val gnz = gz / gNorm
        var rx = fy * gnz - fz * gny
        var ry = fz * gnx - fx * gnz
        var rz = fx * gny - fy * gnx
        val rNorm = sqrt(rx * rx + ry * ry + rz * rz)
        if (rNorm < MIN_VECTOR_NORM) {
            rx = 1f
            ry = 0f
            rz = 0f
        } else {
            rx /= rNorm
            ry /= rNorm
            rz /= rNorm
        }

        val forwardAccel = ax * fx + ay * fy + az * fz
        val rightAccel = ax * rx + ay * ry + az * rz
        return DisplayAcceleration(
            x = -rightAccel,
            y = forwardAccel
        )
    }

    private fun rotateToScreen(x: Float, y: Float, z: Float, displayRotation: Int): Triple<Float, Float, Float> =
        when (displayRotation) {
            ROTATION_90 -> Triple(-y, x, z)
            ROTATION_180 -> Triple(-x, -y, z)
            ROTATION_270 -> Triple(y, -x, z)
            else -> Triple(x, y, z)
        }
}
