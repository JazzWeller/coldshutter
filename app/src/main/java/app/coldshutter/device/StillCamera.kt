package app.coldshutter.device

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.OrientationEventListener
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.io.Closeable
import java.util.concurrent.Executor

/**
 * Takes photos straight into memory. Nothing in here opens a file.
 *
 * This talks to Android's camera service directly, so Google's Camera app is never involved. The one closed
 * piece left is the camera process that runs the sensor; README.md covers what that process may do.
 *
 * The camera runs while [view] is on screen and stops when it goes away.
 */
class StillCamera(
    context: Context,
    private val view: SurfaceView,
    front: Boolean,
    private val onProblem: (String) -> Unit,
) : SurfaceHolder.Callback, Closeable {
    private val manager = context.getSystemService(CameraManager::class.java)
    private val id: String
    private val traits: CameraCharacteristics
    private val photoSize: Size

    /** Wider than tall, the way the sensor sees it. On an upright phone, show it turned: height across, width down. */
    val previewSize: Size

    /** Degrees between the sensor and the device held its natural way up. */
    val sensorTurn get() = traits.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

    // Everything below here is only touched on this thread.
    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val reader: ImageReader
    private var opening = false
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var waiting: ((ByteArray) -> Unit)? = null

    @Volatile private var tilt = 0
    private val tiltSensor = object : OrientationEventListener(context) {
        override fun onOrientationChanged(degrees: Int) {
            if (degrees != ORIENTATION_UNKNOWN) tilt = (degrees + 45) / 90 * 90 % 360
        }
    }

    init {
        val facing = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        id = manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == facing }
            ?: manager.cameraIdList.first()
        traits = manager.getCameraCharacteristics(id)
        val sizes = requireNotNull(traits.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP))
        photoSize = sizes.getOutputSizes(ImageFormat.JPEG).maxBy { it.width.toLong() * it.height }
        val previews = sizes.getOutputSizes(SurfaceHolder::class.java).filter { it.width <= 1920 }
        previewSize = previews.filter { it.width * photoSize.height == it.height * photoSize.width }.maxByOrNull { it.width }
            ?: previews.maxBy { it.width.toLong() * it.height }

        reader = ImageReader.newInstance(photoSize.width, photoSize.height, ImageFormat.JPEG, 2)
        reader.setOnImageAvailableListener({ source ->
            source.acquireNextImage()?.use { image ->
                val buffer = image.planes[0].buffer
                val jpeg = ByteArray(buffer.remaining()).also { buffer.get(it) }
                val taker = waiting
                waiting = null
                if (taker != null) taker(jpeg) else jpeg.fill(0)
            }
        }, handler)
        view.setSecure(true)
        view.holder.setFixedSize(previewSize.width, previewSize.height)
        view.holder.addCallback(this)
        tiltSensor.enable()
    }

    /** Hands the finished JPEG to [onJpeg] on the camera thread. The caller owns the bytes and should wipe them. */
    fun take(onJpeg: (ByteArray) -> Unit) {
        handler.post {
            val camera = device
            val open = session
            if (camera == null || open == null) return@post onProblem("The camera isn't ready yet. Try again.")
            if (waiting != null) return@post
            waiting = onJpeg
            attempt("The camera stopped. Go back and try again.") {
                val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_AF_MODE, focusMode())
                    set(CaptureRequest.JPEG_ORIENTATION, turn())
                    set(CaptureRequest.JPEG_QUALITY, 95.toByte())
                }
                open.capture(request.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, failure: CaptureFailure) {
                        waiting = null
                        onProblem("That photo didn't come out. Try again.")
                    }
                }, handler)
            }
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (width == previewSize.width && height == previewSize.height) handler.post { open() }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        handler.post { shut() }
    }

    @SuppressLint("MissingPermission") // The screen that shows this asks for the permission first.
    private fun open() {
        if (opening || device != null) return
        opening = true
        attempt("The camera couldn't be opened.") {
            manager.openCamera(id, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    opening = false
                    device = camera
                    if (view.holder.surface.isValid) preview(camera) else shut()
                }

                override fun onDisconnected(camera: CameraDevice) = shut()

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    shut()
                    onProblem("The camera stopped. Go back and try again.")
                }
            })
        }
    }

    private fun preview(camera: CameraDevice) = attempt("The camera preview couldn't start.") {
        val surface = view.holder.surface
        val outputs = listOf(OutputConfiguration(surface), OutputConfiguration(reader.surface))
        camera.createCaptureSession(
            SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(ready: CameraCaptureSession) {
                    if (device !== camera) return
                    session = ready
                    attempt("The camera preview couldn't start.") {
                        val request = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(surface)
                            set(CaptureRequest.CONTROL_AF_MODE, focusMode())
                        }
                        ready.setRepeatingRequest(request.build(), null, handler)
                    }
                }

                override fun onConfigureFailed(failed: CameraCaptureSession) = onProblem("The camera preview couldn't start.")
            }),
        )
    }

    /** Runs camera calls that fail if the camera is taken away halfway through. */
    private fun attempt(message: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CameraAccessException) {
            fail(message)
        } catch (e: IllegalStateException) {
            fail(message)
        } catch (e: IllegalArgumentException) {
            fail(message)
        }
    }

    private fun fail(message: String) {
        waiting = null
        shut()
        onProblem(message)
    }

    private fun shut() {
        opening = false
        waiting = null
        session = null
        device?.close()
        device = null
    }

    private fun focusMode(): Int {
        val modes = traits.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: IntArray(0)
        val continuous = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
        return if (continuous in modes) continuous else CaptureRequest.CONTROL_AF_MODE_OFF
    }

    /** How far to turn the picture so it is upright, from Android's CaptureRequest.JPEG_ORIENTATION documentation. */
    private fun turn(): Int {
        val front = traits.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
        return (sensorTurn + (if (front) -tilt else tilt) + 360) % 360
    }

    override fun close() {
        tiltSensor.disable()
        view.holder.removeCallback(this)
        handler.post {
            shut()
            reader.close()
            thread.quitSafely()
        }
    }
}
