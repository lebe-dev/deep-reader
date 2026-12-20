package ru.tinyops.deepreader.core.motioncues

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorAxisRemapperTest {
    private val g = 9.81f
    private val eps = 1e-3f

    @Test
    fun gravityFallbackFilterInitializesAndSeparatesLinearAcceleration() {
        val filter = GravityFallbackFilter(alpha = 0.88f)

        val initial = filter.filter(0f, 0f, g)
        assertEquals(0f, initial.linearAccelX, eps)
        assertEquals(0f, initial.linearAccelY, eps)
        assertEquals(0f, initial.linearAccelZ, eps)
        assertEquals(g, initial.gravityZ, eps)

        var last = initial
        repeat(40) {
            last = filter.filter(2.0f, 0f, g)
        }
        assertTrue("Expected gravity X to track toward 2.0, got ${last.gravityX}", last.gravityX > 1.9f)
        assertTrue("Expected linear X to decay toward 0, got ${last.linearAccelX}", last.linearAccelX < 0.1f)

        // Sudden impulse should appear mostly in linear acceleration.
        val impulse = filter.filter(5.0f, 0f, g)
        assertTrue("Expected impulse in linear X, got ${impulse.linearAccelX}", impulse.linearAccelX > 2.5f)
        assertEquals(g, impulse.gravityZ, eps)

        filter.reset()
        val afterReset = filter.filter(0f, g, 0f)
        assertEquals(0f, afterReset.linearAccelY, eps)
        assertEquals(g, afterReset.gravityY, eps)
    }

    @Test
    fun projectGravityAlignedSplitsVerticalAndHorizontalComponents() {
        val projected =
            SensorAxisRemapper.projectGravityAligned(
                linearX = 3f,
                linearY = 2f,
                linearZ = 4f,
                gravityX = 0f,
                gravityY = g,
                gravityZ = 0f
            )
        assertEquals(2f, projected.vertical, eps)
        assertEquals(5f, projected.horizontal, eps)
    }

    @Test
    fun projectGravityAlignedHandlesNearZeroGravity() {
        val projected =
            SensorAxisRemapper.projectGravityAligned(
                linearX = 3f,
                linearY = 4f,
                linearZ = 1.5f,
                gravityX = 0f,
                gravityY = 0f,
                gravityZ = 0f
            )
        assertEquals(1.5f, projected.vertical, eps)
        assertEquals(5f, projected.horizontal, eps)
    }

    @Test
    fun remapRotation0UprightFollowsDirectionConventions() {
        // Forward acceleration is -Z in upright portrait frame facing user.
        val forward =
            SensorAxisRemapper.remapToDisplay(
                accelX = 0f,
                accelY = 0f,
                accelZ = -2f,
                gravityX = 0f,
                gravityY = g,
                gravityZ = 0f,
                displayRotation = SensorAxisRemapper.ROTATION_0
            )
        assertEquals(0f, forward.x, eps)
        assertEquals(2f, forward.y, eps)

        // Braking is +Z -> negative Y (dots move up).
        val braking =
            SensorAxisRemapper.remapToDisplay(
                accelX = 0f,
                accelY = 0f,
                accelZ = 2f,
                gravityX = 0f,
                gravityY = g,
                gravityZ = 0f,
                displayRotation = SensorAxisRemapper.ROTATION_0
            )
        assertEquals(0f, braking.x, eps)
        assertEquals(-2f, braking.y, eps)

        // Lateral acceleration left (-X) -> positive X (dots shift right).
        val turnLeft =
            SensorAxisRemapper.remapToDisplay(
                accelX = -1.5f,
                accelY = 0f,
                accelZ = 0f,
                gravityX = 0f,
                gravityY = g,
                gravityZ = 0f,
                displayRotation = SensorAxisRemapper.ROTATION_0
            )
        assertEquals(1.5f, turnLeft.x, eps)
        assertEquals(0f, turnLeft.y, eps)
    }

    @Test
    fun remapRotation90LandscapeMapsAxesCorrectly() {
        // ROTATION_90: screen up is +X_dev, screen right is -Y_dev.
        val rightAccel =
            SensorAxisRemapper.remapToDisplay(
                accelX = 0f,
                accelY = -2f,
                accelZ = 0f,
                gravityX = g,
                gravityY = 0f,
                gravityZ = 0f,
                displayRotation = SensorAxisRemapper.ROTATION_90
            )
        assertEquals(-2f, rightAccel.x, eps)
        assertEquals(0f, rightAccel.y, eps)

        val forwardAccel =
            SensorAxisRemapper.remapToDisplay(
                accelX = 0f,
                accelY = 0f,
                accelZ = -2f,
                gravityX = g,
                gravityY = 0f,
                gravityZ = 0f,
                displayRotation = SensorAxisRemapper.ROTATION_90
            )
        assertEquals(0f, forwardAccel.x, eps)
        assertEquals(2f, forwardAccel.y, eps)
    }

    @Test
    fun remapRotation180UpsideDownMapsAxesCorrectly() {
        // ROTATION_180: screen up is -Y_dev, screen right is -X_dev.
        val leftAccel =
            SensorAxisRemapper.remapToDisplay(
                accelX = 2f,
                accelY = 0f,
                accelZ = 0f,
                gravityX = 0f,
                gravityY = -g,
                gravityZ = 0f,
                displayRotation = SensorAxisRemapper.ROTATION_180
            )
        assertEquals(2f, leftAccel.x, eps)
        assertEquals(0f, leftAccel.y, eps)

        val brakingAccel =
            SensorAxisRemapper.remapToDisplay(
                accelX = 0f,
                accelY = 0f,
                accelZ = 1.5f,
                gravityX = 0f,
                gravityY = -g,
                gravityZ = 0f,
                displayRotation = SensorAxisRemapper.ROTATION_180
            )
        assertEquals(0f, brakingAccel.x, eps)
        assertEquals(-1.5f, brakingAccel.y, eps)
    }

    @Test
    fun remapRotation270LandscapeMapsAxesCorrectly() {
        // ROTATION_270: screen up is -X_dev, screen right is +Y_dev.
        val rightAccel =
            SensorAxisRemapper.remapToDisplay(
                accelX = 0f,
                accelY = 2f,
                accelZ = 0f,
                gravityX = -g,
                gravityY = 0f,
                gravityZ = 0f,
                displayRotation = SensorAxisRemapper.ROTATION_270
            )
        assertEquals(-2f, rightAccel.x, eps)
        assertEquals(0f, rightAccel.y, eps)

        val forwardAccel =
            SensorAxisRemapper.remapToDisplay(
                accelX = 0f,
                accelY = 0f,
                accelZ = -2f,
                gravityX = -g,
                gravityY = 0f,
                gravityZ = 0f,
                displayRotation = SensorAxisRemapper.ROTATION_270
            )
        assertEquals(0f, forwardAccel.x, eps)
        assertEquals(2f, forwardAccel.y, eps)
    }

    @Test
    fun remapTiltedReadingAngleProjectsHorizontalForwardAcceleration() {
        // Phone tilted 45 degrees back toward user.
        val angle = Math.toRadians(45.0)
        val gy = (g * cos(angle)).toFloat()
        val gz = (g * sin(angle)).toFloat()
        val accelMag = 2.0f
        val ay = (accelMag * sin(angle)).toFloat()
        val az = (-accelMag * cos(angle)).toFloat()

        val result =
            SensorAxisRemapper.remapToDisplay(
                accelX = 0f,
                accelY = ay,
                accelZ = az,
                gravityX = 0f,
                gravityY = gy,
                gravityZ = gz,
                displayRotation = SensorAxisRemapper.ROTATION_0
            )
        assertEquals(0f, result.x, eps)
        assertEquals(accelMag, result.y, eps)
    }
}
