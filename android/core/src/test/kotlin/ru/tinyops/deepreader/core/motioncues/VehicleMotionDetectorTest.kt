package ru.tinyops.deepreader.core.motioncues

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleMotionDetectorTest {
    private val sampleRateHz = 50
    private val dtSeconds = 1f / sampleRateHz
    private val dtNanos = 20_000_000L
    private val g = 9.81f

    @Test
    fun stationaryStaysIdle() {
        val detector = VehicleMotionDetector()
        var ts = 0L
        repeat(sampleRateHz * 30) {
            val state = detector.update(sample(ts, lx = 0.02f, ly = -0.01f, lz = 0.01f))
            assertEquals(VehicleMotionState.IDLE, state)
            ts += dtNanos
        }
    }

    @Test
    fun handheldHighFrequencyJitterStaysIdle() {
        val detector = VehicleMotionDetector()
        var ts = 0L
        repeat(sampleRateHz * 15) { i ->
            val t = i * dtSeconds
            val jitterX = 1.5f * sin(2.0 * PI * 6.0 * t).toFloat()
            val jitterY = 0.8f * sin(2.0 * PI * 7.5 * t).toFloat()
            val state = detector.update(sample(ts, lx = jitterX, ly = jitterY, lz = 0f))
            assertEquals(VehicleMotionState.IDLE, state)
            ts += dtNanos
        }
    }

    @Test
    fun handRotationSpikesSuppressEntry() {
        val detector = VehicleMotionDetector()
        var ts = 0L
        repeat(sampleRateHz * 12) { i ->
            val state =
                detector.update(
                    sample(
                        timestampNanos = ts,
                        lx = 0.8f,
                        ly = 0f,
                        lz = 0f,
                        gyroZ = if (i % 15 < 8) 1.6f else 0.9f
                    )
                )
            assertEquals(VehicleMotionState.IDLE, state)
            ts += dtNanos
        }
    }

    @Test
    fun walkingCadenceIsRejectedAndExitsActiveState() {
        val detector = VehicleMotionDetector()
        var ts = 0L

        // Pure walking from IDLE should stay IDLE.
        repeat(sampleRateHz * 12) { i ->
            val t = i * dtSeconds
            val vertical = 2.6f * sin(2.0 * PI * 2.0 * t).toFloat()
            val sway = 0.9f
            val state = detector.update(sample(ts, lx = sway, ly = vertical, lz = 0f))
            assertEquals(VehicleMotionState.IDLE, state)
            ts += dtNanos
        }

        // Drive to enter VEHICLE_ACTIVE.
        detector.reset()
        ts = 0L
        repeat(sampleRateHz * 7) {
            detector.update(sample(ts, lx = 0f, ly = 0f, lz = -1.2f))
            ts += dtNanos
        }
        assertEquals(VehicleMotionState.VEHICLE_ACTIVE, detector.state)

        // Start walking and verify exit within ~3-4.5 seconds.
        var exitSeconds: Float? = null
        repeat(sampleRateHz * 8) { i ->
            val t = i * dtSeconds
            val vertical = 2.8f * sin(2.0 * PI * 2.0 * t).toFloat()
            val state = detector.update(sample(ts, lx = 0.6f, ly = vertical, lz = 0f))
            if (state == VehicleMotionState.IDLE && exitSeconds == null) {
                exitSeconds = t
            }
            ts += dtNanos
        }
        assertNotNull("Expected walking to exit VEHICLE_ACTIVE", exitSeconds)
        assertTrue(
            "Expected walking exit in 2.5..5.0s, got $exitSeconds",
            exitSeconds!! in 2.5f..5.0f
        )
    }

    @Test
    fun acceleratingCarEntersWithinFourToSixSeconds() {
        val detector = VehicleMotionDetector()
        var ts = 0L
        var enterSeconds: Float? = null

        repeat(sampleRateHz * 10) { i ->
            val t = i * dtSeconds
            val state = detector.update(sample(ts, lx = 0f, ly = 0f, lz = -1.1f))
            if (state == VehicleMotionState.VEHICLE_ACTIVE && enterSeconds == null) {
                enterSeconds = t
            }
            ts += dtNanos
        }

        assertNotNull("Expected sustained acceleration to enter VEHICLE_ACTIVE", enterSeconds)
        assertTrue(
            "Expected enter time in 4.0..6.0s, got $enterSeconds",
            enterSeconds!! in 4.0f..6.0f
        )
    }

    @Test
    fun redLightPauseStaysActiveAndProlongedStopExits() {
        val detector = VehicleMotionDetector()
        var ts = 0L

        // Enter VEHICLE_ACTIVE.
        repeat(sampleRateHz * 7) {
            detector.update(sample(ts, lx = 0.8f, ly = 0f, lz = -0.9f))
            ts += dtNanos
        }
        assertEquals(VehicleMotionState.VEHICLE_ACTIVE, detector.state)

        // 15-second red-light pause stays active.
        repeat(sampleRateHz * 15) {
            val state = detector.update(sample(ts, lx = 0.02f, ly = 0f, lz = 0.01f))
            assertEquals(VehicleMotionState.VEHICLE_ACTIVE, state)
            ts += dtNanos
        }

        // Continue stopping past the 25-second stationary hold.
        repeat(sampleRateHz * 12) {
            detector.update(sample(ts, lx = 0f, ly = 0f, lz = 0f))
            ts += dtNanos
        }
        assertEquals(VehicleMotionState.IDLE, detector.state)
    }

    private fun sample(timestampNanos: Long, lx: Float, ly: Float, lz: Float, gyroZ: Float = 0f): MotionSensorSample =
        MotionSensorSample(
            timestampNanos = timestampNanos,
            linearAccelX = lx,
            linearAccelY = ly,
            linearAccelZ = lz,
            gravityX = 0f,
            gravityY = g,
            gravityZ = 0f,
            gyroZ = gyroZ
        )
}
