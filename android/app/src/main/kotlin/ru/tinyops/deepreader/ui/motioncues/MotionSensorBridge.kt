package ru.tinyops.deepreader.ui.motioncues

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import ru.tinyops.deepreader.core.motioncues.GravityFallbackFilter
import ru.tinyops.deepreader.core.motioncues.MotionSensorSample
import ru.tinyops.deepreader.core.motioncues.SensorAxisRemapper

/** Abstraction over Android motion sensors for lifecycle and test isolation. */
interface MotionSensorBridge {
    val hasPrimaryMotionSensors: Boolean
    val hasAccelerometerFallback: Boolean
    val hasGyroscope: Boolean

    /**
     * Registers sensor listeners at [samplingPeriodUs].
     * Returns true if at least one usable motion sensor path was registered.
     */
    fun register(
        samplingPeriodUs: Int,
        displayRotationProvider: () -> Int,
        onSample: (MotionSensorSample) -> Unit
    ): Boolean

    fun unregister()
}

/** SensorManager-backed bridge using linear acceleration, gravity, and optional gyroscope. */
@Singleton
class AndroidMotionSensorBridge @Inject constructor(
    @ApplicationContext context: Context
) : MotionSensorBridge {
    private val sensorManager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val linearAccelSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val gravitySensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
    private val accelerometerSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroscopeSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    private val gravityFallbackFilter = GravityFallbackFilter()
    private val stateLock = Any()

    private var activeListener: SensorEventListener? = null
    private var lastGravity = FloatArray(3)
    private var hasGravityReading = false
    private var lastGyro = FloatArray(3)

    override val hasPrimaryMotionSensors: Boolean
        get() = linearAccelSensor != null && gravitySensor != null

    override val hasAccelerometerFallback: Boolean
        get() = accelerometerSensor != null

    override val hasGyroscope: Boolean
        get() = gyroscopeSensor != null

    override fun register(
        samplingPeriodUs: Int,
        displayRotationProvider: () -> Int,
        onSample: (MotionSensorSample) -> Unit
    ): Boolean {
        val manager = sensorManager ?: return false
        unregister()

        val usePrimary = hasPrimaryMotionSensors
        val useFallback = !usePrimary && hasAccelerometerFallback
        if (!usePrimary && !useFallback) {
            return false
        }

        val listener = createListener(usePrimary, displayRotationProvider, onSample)
        val registered = if (usePrimary) {
            val linearOk = manager.registerListener(listener, linearAccelSensor, samplingPeriodUs)
            val gravityOk = manager.registerListener(listener, gravitySensor, samplingPeriodUs)
            linearOk && gravityOk
        } else {
            manager.registerListener(listener, accelerometerSensor, samplingPeriodUs)
        }

        if (!registered) {
            manager.unregisterListener(listener)
            return false
        }

        if (gyroscopeSensor != null) {
            manager.registerListener(listener, gyroscopeSensor, samplingPeriodUs)
        }

        synchronized(stateLock) {
            activeListener = listener
        }
        return true
    }

    override fun unregister() {
        val manager = sensorManager
        val listener = synchronized(stateLock) {
            val previous = activeListener
            activeListener = null
            hasGravityReading = false
            lastGravity = FloatArray(3)
            lastGyro = FloatArray(3)
            gravityFallbackFilter.reset()
            previous
        }
        if (listener != null && manager != null) {
            manager.unregisterListener(listener)
        }
    }

    private fun createListener(
        usePrimary: Boolean,
        displayRotationProvider: () -> Int,
        onSample: (MotionSensorSample) -> Unit
    ): SensorEventListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val sample = synchronized(stateLock) {
                buildSample(event, usePrimary, displayRotationProvider)
            }
            if (sample != null) {
                onSample(sample)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private fun buildSample(
        event: SensorEvent,
        usePrimary: Boolean,
        displayRotationProvider: () -> Int
    ): MotionSensorSample? {
        if (event.values.size < 3) return null
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        return when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> {
                lastGyro[0] = x
                lastGyro[1] = y
                lastGyro[2] = z
                null
            }
            Sensor.TYPE_GRAVITY -> {
                lastGravity[0] = x
                lastGravity[1] = y
                lastGravity[2] = z
                hasGravityReading = true
                null
            }
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                if (!usePrimary) return null
                val gx = if (hasGravityReading) lastGravity[0] else 0f
                val gy = if (hasGravityReading) lastGravity[1] else 0f
                val gz = if (hasGravityReading) lastGravity[2] else 0f
                MotionSensorSample(
                    timestampNanos = event.timestamp,
                    linearAccelX = x,
                    linearAccelY = y,
                    linearAccelZ = z,
                    gravityX = gx,
                    gravityY = gy,
                    gravityZ = gz,
                    gyroX = lastGyro[0],
                    gyroY = lastGyro[1],
                    gyroZ = lastGyro[2],
                    displayRotation = safeRotation(displayRotationProvider)
                )
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (usePrimary) return null
                val filtered = gravityFallbackFilter.filter(x, y, z)
                MotionSensorSample(
                    timestampNanos = event.timestamp,
                    linearAccelX = filtered.linearAccelX,
                    linearAccelY = filtered.linearAccelY,
                    linearAccelZ = filtered.linearAccelZ,
                    gravityX = filtered.gravityX,
                    gravityY = filtered.gravityY,
                    gravityZ = filtered.gravityZ,
                    gyroX = lastGyro[0],
                    gyroY = lastGyro[1],
                    gyroZ = lastGyro[2],
                    displayRotation = safeRotation(displayRotationProvider)
                )
            }
            else -> null
        }
    }

    private fun safeRotation(provider: () -> Int): Int = runCatching(provider)
        .getOrDefault(SensorAxisRemapper.ROTATION_0)
}
