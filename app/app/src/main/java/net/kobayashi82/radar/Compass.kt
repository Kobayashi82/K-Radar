package net.kobayashi82.radar

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Where the top of the phone points, as degrees from TRUE north (rotation vector + magnetic declination). */
class Compass(context: Context) {
    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotation: Sensor? = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    val available: Boolean get() = rotation != null

    /** [declination] gives the declination for where we are (degrees east), see [declinationAt]. */
    fun headings(declination: () -> Float): Flow<Heading> = callbackFlow {
        val matrix = FloatArray(9)
        val orientation = FloatArray(3)
        var smoothed: Double? = null
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                SensorManager.getOrientation(matrix, orientation)
                val magnetic = Math.toDegrees(orientation[0].toDouble())
                val raw = (magnetic + declination() + 360.0) % 360.0
                // -- Light smoothing, the short way round (359° → 1° is 2°, not 358°)
                val prev = smoothed
                val next = if (prev == null) raw else {
                    val diff = ((raw - prev + 540.0) % 360.0) - 180.0
                    (prev + diff * 0.2 + 360.0) % 360.0
                }
                smoothed = next
                trySend(Heading(next.toFloat(), accuracy))
            }

            var accuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
            override fun onAccuracyChanged(sensor: Sensor, value: Int) {
                accuracy = value
            }
        }
        sensors.registerListener(listener, rotation, SensorManager.SENSOR_DELAY_UI)
        awaitClose { sensors.unregisterListener(listener) }
    }

    data class Heading(val degrees: Float, val sensorAccuracy: Int) {
        /** The magnetometer needs calibrating (move the phone in a figure of eight). */
        val unreliable: Boolean get() = sensorAccuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW
    }

    companion object {
        fun declinationAt(lat: Double, lon: Double): Float =
            GeomagneticField(lat.toFloat(), lon.toFloat(), 0f, System.currentTimeMillis()).declination
    }
}
