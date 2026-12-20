package ru.tinyops.deepreader.core.motioncues

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionCuePhysicsTest {
    private val dt = 0.02f
    private val g = 9.81f

    @Test
    fun directionConventionsMatchScreenExpectations() {
        val physics = MotionCuePhysics(verticalWrapPeriod = 2.0f, maxHorizontalOffset = 1.0f)

        // Forward acceleration (+Y display) -> positive Y (dots move down).
        var offset = physics.currentOffset()
        repeat(40) {
            offset = physics.update(displayAccelX = 0f, displayAccelY = 1.5f, gyroMagnitude = 0f, dtSeconds = dt)
        }
        assertTrue("Expected forward accel to produce positive offsetY, got ${offset.y}", offset.y > 0.05f)

        // Braking (-Y display) -> negative Y (dots move up).
        physics.reset()
        repeat(40) {
            offset = physics.update(displayAccelX = 0f, displayAccelY = -1.5f, gyroMagnitude = 0f, dtSeconds = dt)
        }
        assertTrue("Expected braking to produce negative offsetY, got ${offset.y}", offset.y < -0.05f)

        // Leftward lateral acceleration produces positive displayX -> positive offsetX (dots shift right).
        physics.reset()
        repeat(40) {
            offset = physics.update(displayAccelX = 1.5f, displayAccelY = 0f, gyroMagnitude = 0f, dtSeconds = dt)
        }
        assertTrue("Expected leftward accel to produce positive offsetX, got ${offset.x}", offset.x > 0.05f)
    }

    @Test
    fun springSettlesBackToZero() {
        val physics = MotionCuePhysics(verticalWrapPeriod = 4.0f, maxHorizontalOffset = 2.0f)
        repeat(30) {
            physics.update(displayAccelX = 2.0f, displayAccelY = 2.0f, gyroMagnitude = 0f, dtSeconds = dt)
        }
        var offset = physics.currentOffset()
        assertTrue(abs(offset.x) > 0.05f && abs(offset.y) > 0.05f)

        repeat(250) {
            offset = physics.update(displayAccelX = 0f, displayAccelY = 0f, gyroMagnitude = 0f, dtSeconds = dt)
        }
        assertEquals(0f, offset.x, 1e-2f)
        assertEquals(0f, offset.y, 1e-2f)
    }

    @Test
    fun horizontalSoftClampsWithinLimit() {
        val maxOffset = 0.5f
        val physics = MotionCuePhysics(verticalWrapPeriod = 1.0f, maxHorizontalOffset = maxOffset)
        var offset = physics.currentOffset()
        repeat(200) {
            offset = physics.update(displayAccelX = 100f, displayAccelY = 0f, gyroMagnitude = 0f, dtSeconds = dt)
        }
        assertTrue("Expected offsetX <= $maxOffset, got ${offset.x}", offset.x <= maxOffset)
        assertTrue("Expected offsetX close to $maxOffset, got ${offset.x}", offset.x > maxOffset * 0.9f)
    }

    @Test
    fun verticalWrapsContinuouslyWithinPeriod() {
        val period = 0.25f
        val physics = MotionCuePhysics(verticalWrapPeriod = period, maxHorizontalOffset = 1.0f)
        var wrappedObserved = false
        var prevY = 0f
        repeat(150) {
            val offset = physics.update(displayAccelX = 0f, displayAccelY = 12f, gyroMagnitude = 0f, dtSeconds = dt)
            assertTrue(
                "Expected offsetY in [-half, half), got ${offset.y}",
                offset.y >= -period * 0.5f && offset.y < period * 0.5f
            )
            if (prevY > period * 0.2f && offset.y < -period * 0.2f) {
                wrappedObserved = true
            }
            prevY = offset.y
        }
        assertTrue("Expected vertical wrap-around under sustained acceleration", wrappedObserved)
    }

    @Test
    fun gyroMagnitudeDampsHandJitterResponse() {
        val calm = MotionCuePhysics()
        val rotating = MotionCuePhysics()

        repeat(20) {
            calm.update(displayAccelX = 2.0f, displayAccelY = 0f, gyroMagnitude = 0f, dtSeconds = dt)
            rotating.update(displayAccelX = 2.0f, displayAccelY = 0f, gyroMagnitude = 4.0f, dtSeconds = dt)
        }
        assertTrue(
            "Expected gyro damping to reduce response",
            abs(rotating.currentOffset().x) < abs(calm.currentOffset().x)
        )
    }

    @Test
    fun engineGatesVisibilityAndSupportsForceActiveAndStep() {
        val engine = MotionCuesEngine()
        val dtNanos = 20_000_000L

        val initial =
            engine.processSample(
                MotionSensorSample(
                    timestampNanos = 0L,
                    linearAccelX = 0f,
                    linearAccelY = 0f,
                    linearAccelZ = -1.5f,
                    gravityX = 0f,
                    gravityY = g,
                    gravityZ = 0f
                )
            )
        assertFalse(initial.visible)
        assertEquals(0f, initial.offsetX, 1e-4f)
        assertEquals(0f, initial.offsetY, 1e-4f)

        // Forced active mode produces visible moving cues immediately.
        var forced = initial
        repeat(20) { i ->
            forced =
                engine.processSample(
                    MotionSensorSample(
                        timestampNanos = (i + 1) * dtNanos,
                        linearAccelX = -1.5f,
                        linearAccelY = 0f,
                        linearAccelZ = -1.5f,
                        gravityX = 0f,
                        gravityY = g,
                        gravityZ = 0f
                    ),
                    forceActive = true
                )
        }
        assertTrue(forced.visible)
        assertTrue(forced.offsetX > 0.01f)
        assertTrue(forced.offsetY > 0.01f)

        // Stepping with no new sensor events decays offsets toward zero.
        val beforeStepX = forced.offsetX
        var stepped = forced
        repeat(100) { i ->
            stepped = engine.step(timestampNanos = (21 + i) * dtNanos, forceActive = true)
        }
        assertTrue(stepped.visible)
        assertTrue(abs(stepped.offsetX) < abs(beforeStepX))

        engine.reset()
        val afterReset = engine.step(timestampNanos = 0L)
        assertFalse(afterReset.visible)
        assertEquals(0f, afterReset.offsetX, 1e-4f)
        assertEquals(0f, afterReset.offsetY, 1e-4f)
    }
}
