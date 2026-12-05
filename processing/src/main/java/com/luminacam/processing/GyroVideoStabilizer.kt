package com.luminacam.processing

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class GyroHorizonAndEisTracker(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor = sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val gravitySensor = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)

    @Volatile var rollDegrees: Float = 0f
        private set

    @Volatile var pitchDegrees: Float = 0f
        private set

    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)

    fun start() {
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        } ?: gravitySensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_GAME_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            SensorManager.getOrientation(rotationMatrix, orientationAngles)
            val rawPitch = Math.toDegrees(orientationAngles[1].toDouble()).toFloat()
            val rawRoll = Math.toDegrees(orientationAngles[2].toDouble()).toFloat()
            pitchDegrees = pitchDegrees * 0.82f + rawPitch * 0.18f
            rollDegrees = rollDegrees * 0.82f + rawRoll * 0.18f
        } else if (event.sensor.type == Sensor.TYPE_GRAVITY) {
            val gx = event.values[0]
            val gy = event.values[1]
            val rawRoll = Math.toDegrees(kotlin.math.atan2(gx.toDouble(), gy.toDouble())).toFloat()
            rollDegrees = rollDegrees * 0.85f + rawRoll * 0.15f
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

object MediaStorePhotoSaver {

    fun saveProcessedPhoto(
        context: Context,
        bitmap: Bitmap,
        preferHeic: Boolean,
        motionPhotoBytes: ByteArray?,
        iso: Int,
        exposureTimeNs: Long,
        focalLengthMm: Float
    ): Uri? {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val useHeic = preferHeic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && motionPhotoBytes == null
        val mimeType = if (useHeic) "image/heic" else "image/jpeg"
        val ext = if (useHeic) "heic" else "jpg"
        val displayName = "IMG_${timestamp}.$ext"

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Images.Media.MIME_TYPE, mimeType)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/LuminaCam")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }

        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null

        try {
            val finalBytes = motionPhotoBytes ?: ByteArrayOutputStream().use { baos ->
                val format = if (useHeic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSY
                } else {
                    Bitmap.CompressFormat.JPEG
                }
                bitmap.compress(format, 96, baos)
                baos.toByteArray()
            }

            val tempFile = File(context.cacheDir, "exif_stage_$timestamp.$ext")
            tempFile.writeBytes(finalBytes)

            val exif = ExifInterface(tempFile.absolutePath)
            exif.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
            exif.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "LuminaCam Computational ISP 1.0")
            exif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, iso.toString())
            exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (exposureTimeNs / 1_000_000_000.0).toString())
            exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(focalLengthMm * 100).toInt()}/100")
            exif.saveAttributes()

            resolver.openOutputStream(uri)?.use { out ->
                tempFile.inputStream().use { input -> input.copyTo(out) }
            }
            tempFile.delete()

            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
