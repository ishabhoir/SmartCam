package com.smartcam.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

class MainActivity : AppCompatActivity(), SensorEventListener {

    private val tag = "SmartCam"

    // ---- screen parts ----
    private lateinit var previewView: PreviewView
    private lateinit var gridView: GridOverlayView
    private lateinit var levelView: LevelView
    private lateinit var focusRing: View
    private lateinit var coachText: TextView
    private lateinit var sceneText: TextView
    private lateinit var infoText: TextView
    private lateinit var autoSwitch: SwitchCompat
    private lateinit var gridButton: TextView
    private lateinit var flashButton: TextView
    private lateinit var galleryButton: TextView
    private lateinit var switchButton: TextView
    private lateinit var shutterButton: View

    // ---- camera ----
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashMode = ImageCapture.FLASH_MODE_AUTO
    private var hasFlash = false
    private var lastSavedUri: Uri? = null

    // ---- exposure support reported by the phone ----
    private var evSupported = false
    private var evMin = 0
    private var evMax = 0
    private var evStep = 0f
    private var evIndex = 0

    // ---- analysis ----
    private val mainHandler = Handler(Looper.getMainLooper())
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .build()
    )
    private val exposureController = ExposureController()
    private var lastAnalysisMs = 0L          // only used on the analysis thread
    private var lastFaceRunMs = 0L           // only used on the analysis thread
    private var lastFace: FaceInfo? = null   // main thread
    private var lastFaceMs = 0L
    private var lastMeterMs = 0L
    private var lastTapMs = 0L
    private var lastMeterX = -1f
    private var lastMeterY = -1f
    private var showInfo = false

    // ---- sensors ----
    private lateinit var sensorManager: SensorManager
    private var shake = 0f
    private var lastMag = 0f
    private var rollDeg = 0f
    private var phoneUpright = false

    private var orientationListener: OrientationEventListener? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasAllPermissions()) {
                startCamera()
            } else {
                coachText.text = "Camera permission is needed. Tap here to allow it. " +
                    "If nothing appears, open Settings > Apps > SmartCam > Permissions and allow Camera."
            }
        }

    // =====================================================================
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        previewView = findViewById(R.id.previewView)
        gridView = findViewById(R.id.gridView)
        levelView = findViewById(R.id.levelView)
        focusRing = findViewById(R.id.focusRing)
        coachText = findViewById(R.id.coachText)
        sceneText = findViewById(R.id.sceneText)
        infoText = findViewById(R.id.infoText)
        autoSwitch = findViewById(R.id.autoSwitch)
        gridButton = findViewById(R.id.gridButton)
        flashButton = findViewById(R.id.flashButton)
        galleryButton = findViewById(R.id.galleryButton)
        switchButton = findViewById(R.id.switchButton)
        shutterButton = findViewById(R.id.shutterButton)

        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager

        shutterButton.setOnClickListener { takePhoto() }
        switchButton.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            bindCamera()
        }
        gridButton.setOnClickListener {
            val on = gridView.visibility != View.VISIBLE
            gridView.visibility = if (on) View.VISIBLE else View.GONE
            gridButton.text = if (on) "Grid: On" else "Grid: Off"
        }
        flashButton.setOnClickListener {
            flashMode = when (flashMode) {
                ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                else -> ImageCapture.FLASH_MODE_AUTO
            }
            imageCapture?.flashMode = flashMode
            updateFlashButton()
        }
        galleryButton.setOnClickListener { openLastPhoto() }
        autoSwitch.setOnCheckedChangeListener { _, checked ->
            if (!checked) {
                applyExposure(0)
                coachText.text = "Auto adjustments are off. The camera uses its own settings."
            }
        }
        coachText.setOnClickListener {
            if (!hasAllPermissions()) {
                permissionLauncher.launch(requiredPermissions())
            } else {
                showInfo = !showInfo
                infoText.visibility = if (showInfo) View.VISIBLE else View.GONE
            }
        }

        setUpTouch()

        orientationListener = object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val rotation = when (orientation) {
                    in 45..134 -> Surface.ROTATION_270
                    in 135..224 -> Surface.ROTATION_180
                    in 225..314 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                imageCapture?.targetRotation = rotation
            }
        }

        if (hasAllPermissions()) startCamera() else permissionLauncher.launch(requiredPermissions())
    }

    override fun onResume() {
        super.onResume()
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        orientationListener?.enable()
    }

    override fun onPause() {
        super.onPause()
        sensorManager.unregisterListener(this)
        orientationListener?.disable()
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
        faceDetector.close()
    }

    // =====================================================================
    // Permissions
    private fun requiredPermissions(): Array<String> {
        val list = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            list.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        return list.toTypedArray()
    }

    private fun hasAllPermissions(): Boolean = requiredPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    // =====================================================================
    // Camera setup
    private fun startCamera() {
        coachText.text = "Starting camera…"
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                cameraProvider = future.get()
                bindCamera()
            } catch (e: Exception) {
                Log.e(tag, "Camera start failed", e)
                coachText.text = "The camera could not start. Please close the app and open it again."
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCamera() {
        val provider = cameraProvider ?: return
        var selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        try {
            if (!provider.hasCamera(selector)) {
                // This phone doesn't have that camera: go back to the other one
                lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                    CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
                selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
            }
        } catch (e: Exception) {
            Log.e(tag, "hasCamera failed", e)
        }

        val preview = Preview.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }

        val capture = ImageCapture.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setFlashMode(flashMode)
            .build()

        val analysis = ImageAnalysis.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(analysisExecutor) { proxy -> analyzeFrame(proxy) }

        try {
            provider.unbindAll()
            val cam = provider.bindToLifecycle(this, selector, preview, capture, analysis)
            camera = cam
            imageCapture = capture

            val info = cam.cameraInfo
            hasFlash = info.hasFlashUnit()
            val es = info.exposureState
            evSupported = es.isExposureCompensationSupported
            evMin = es.exposureCompensationRange.lower
            evMax = es.exposureCompensationRange.upper
            evStep = es.exposureCompensationStep.toFloat()
            evIndex = es.exposureCompensationIndex
            exposureController.reset()
            lastFace = null
            updateFlashButton()
            coachText.text = "Point at your subject."
            Log.i(tag, "Camera ready. flash=$hasFlash evSupported=$evSupported range=$evMin..$evMax step=$evStep")
        } catch (e: Exception) {
            Log.e(tag, "Binding failed", e)
            coachText.text = "The camera could not start on this phone."
        }
    }

    private fun updateFlashButton() {
        if (!hasFlash) {
            flashButton.visibility = View.GONE
            return
        }
        flashButton.visibility = View.VISIBLE
        flashButton.text = when (flashMode) {
            ImageCapture.FLASH_MODE_ON -> "Flash: On"
            ImageCapture.FLASH_MODE_OFF -> "Flash: Off"
            else -> "Flash: Auto"
        }
    }

    private fun applyExposure(newIndex: Int) {
        val cam = camera ?: return
        if (!evSupported || newIndex == evIndex) return
        cam.cameraControl.setExposureCompensationIndex(newIndex)
        evIndex = newIndex
    }

    // =====================================================================
    // Touch: tap to focus, pinch to zoom
    private fun setUpTouch() {
        val scaleDetector = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    val cam = camera ?: return true
                    val zs = cam.cameraInfo.zoomState.value ?: return true
                    val wanted = (zs.zoomRatio * detector.scaleFactor)
                        .coerceIn(zs.minZoomRatio, zs.maxZoomRatio)
                    cam.cameraControl.setZoomRatio(wanted)
                    return true
                }
            })
        val tapDetector = GestureDetector(this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    focusAt(e.x, e.y)
                    return true
                }
            })
        previewView.setOnTouchListener { v, event ->
            scaleDetector.onTouchEvent(event)
            tapDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP) v.performClick()
            true
        }
    }

    private fun focusAt(x: Float, y: Float) {
        val cam = camera ?: return
        lastTapMs = SystemClock.elapsedRealtime()
        val point = previewView.meteringPointFactory.createPoint(x, y)
        val action = FocusMeteringAction.Builder(
            point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        ).setAutoCancelDuration(5, TimeUnit.SECONDS).build()
        if (cam.cameraInfo.isFocusMeteringSupported(action)) {
            cam.cameraControl.startFocusAndMetering(action)
        }
        // little yellow ring so the user sees where we focused
        val size = 64f * resources.displayMetrics.density
        focusRing.animate().cancel()
        focusRing.x = x - size / 2f
        focusRing.y = y - size / 2f
        focusRing.alpha = 1f
        focusRing.visibility = View.VISIBLE
        focusRing.animate().alpha(0f).setStartDelay(900).setDuration(300)
            .withEndAction { focusRing.visibility = View.GONE }.start()
    }

    // =====================================================================
    // Live analysis (runs a few times per second, not on every frame)
    @SuppressLint("UnsafeOptInUsageError")
    private fun analyzeFrame(proxy: ImageProxy) {
        var handedOff = false
        try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastAnalysisMs < 250) return
            lastAnalysisMs = now

            val w = proxy.width
            val h = proxy.height
            val plane = proxy.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val stats = LumaAnalyzer.compute(buf, w, h, rowStride, pixelStride)

            val rotation = proxy.imageInfo.rotationDegrees
            val media = proxy.image
            if (media != null && now - lastFaceRunMs >= 500) {
                lastFaceRunMs = now
                handedOff = true
                val sideways = rotation == 90 || rotation == 270
                val uw = if (sideways) h else w
                val uh = if (sideways) w else h
                faceDetector.process(InputImage.fromMediaImage(media, rotation))
                    .addOnSuccessListener { faces ->
                        val biggest = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                        lastFace = if (biggest == null) null else {
                            val b = biggest.boundingBox
                            FaceInfo(
                                count = faces.size,
                                centerX = (b.centerX().toFloat() / uw).coerceIn(0f, 1f),
                                centerY = (b.centerY().toFloat() / uh).coerceIn(0f, 1f),
                                top = b.top.toFloat() / uh,
                                heightFraction = b.height().toFloat() / uh,
                                luma = LumaAnalyzer.regionMean(
                                    buf, w, h, rowStride, pixelStride, rotation,
                                    b.left, b.top, b.right, b.bottom
                                ),
                                uprightW = uw,
                                uprightH = uh
                            )
                        }
                        lastFaceMs = SystemClock.elapsedRealtime()
                        handleAnalysis(stats)
                    }
                    .addOnFailureListener { e ->
                        Log.w(tag, "Face detection failed", e)
                        handleAnalysis(stats)
                    }
                    .addOnCompleteListener { proxy.close() }
            } else {
                mainHandler.post { handleAnalysis(stats) }
            }
        } catch (e: Exception) {
            Log.e(tag, "Analysis error", e)
        } finally {
            if (!handedOff) proxy.close()
        }
    }

    /** Runs on the main thread. Decides what to adjust and what advice to show. */
    private fun handleAnalysis(stats: FrameStats) {
        val now = SystemClock.elapsedRealtime()
        val face = if (now - lastFaceMs < 1500) lastFace else null
        val auto = autoSwitch.isChecked

        if (auto && evSupported) {
            val wanted = exposureController.decide(
                stats, face?.luma, evIndex, evMin, evMax, evStep, now
            )
            if (wanted != evIndex) applyExposure(wanted)
        }
        if (auto && face != null) meterOnFace(face, now)

        val result = CoachEngine.decide(
            CoachInput(
                stats = stats,
                face = face,
                shake = shake,
                tiltDeg = rollDeg,
                phoneUpright = phoneUpright,
                hasFlash = hasFlash,
                flashIsOff = flashMode == ImageCapture.FLASH_MODE_OFF,
                autoOn = auto,
                evStops = evIndex * evStep
            )
        )
        if (hasAllPermissions()) {
            coachText.text = result.message
            sceneText.text = result.scene
        }
        if (showInfo) {
            infoText.text = String.format(
                Locale.US,
                "Brightness %d/255 | Exposure %+.1f | Faces %d | Shake %.2f",
                stats.mean.toInt(), evIndex * evStep, face?.count ?: 0, shake
            )
        }
    }

    /** Asks the camera to focus and measure light on the face (at most every few seconds). */
    private fun meterOnFace(face: FaceInfo, now: Long) {
        val cam = camera ?: return
        if (now - lastMeterMs < 3000 || now - lastTapMs < 6000) return
        val moved = abs(face.centerX - lastMeterX) + abs(face.centerY - lastMeterY)
        if (lastMeterX >= 0f && moved < 0.12f && now - lastMeterMs < 8000) return

        val pvW = previewView.width.toFloat()
        val pvH = previewView.height.toFloat()
        if (pvW <= 0f || pvH <= 0f) return
        val aspect = face.uprightW.toFloat() / face.uprightH.toFloat()
        var rectH = pvH
        var rectW = rectH * aspect
        if (rectW > pvW) { rectW = pvW; rectH = rectW / aspect }
        val offX = (pvW - rectW) / 2f
        val offY = (pvH - rectH) / 2f
        val nx = if (lensFacing == CameraSelector.LENS_FACING_FRONT) 1f - face.centerX else face.centerX
        val point = previewView.meteringPointFactory.createPoint(offX + nx * rectW, offY + face.centerY * rectH)
        val action = FocusMeteringAction.Builder(
            point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        ).setAutoCancelDuration(3, TimeUnit.SECONDS).build()
        if (cam.cameraInfo.isFocusMeteringSupported(action)) {
            cam.cameraControl.startFocusAndMetering(action)
            lastMeterMs = now
            lastMeterX = face.centerX
            lastMeterY = face.centerY
        }
    }

    // =====================================================================
    // Taking and saving a photo
    private fun takePhoto() {
        val capture = imageCapture
        if (capture == null) {
            Toast.makeText(this, "Camera is not ready yet.", Toast.LENGTH_SHORT).show()
            return
        }
        val name = "SmartCam_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/SmartCam")
            }
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()

        shutterButton.animate().scaleX(0.88f).scaleY(0.88f).setDuration(80).withEndAction {
            shutterButton.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
        }.start()

        capture.takePicture(options, ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    lastSavedUri = output.savedUri
                    Toast.makeText(
                        this@MainActivity, "Photo saved to Pictures/SmartCam", Toast.LENGTH_SHORT
                    ).show()
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.e(tag, "Save failed", exception)
                    Toast.makeText(
                        this@MainActivity, "Could not save the photo: ${exception.message}", Toast.LENGTH_LONG
                    ).show()
                }
            })
    }

    private fun openLastPhoto() {
        val uri = lastSavedUri
        if (uri == null) {
            Toast.makeText(this, "Take a photo first, then tap Photos to see it.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "image/jpeg")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "No app found to show photos.", Toast.LENGTH_SHORT).show()
        }
    }

    // =====================================================================
    // Sensors: level + shake
    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER) return
        val x = event.values[0]
        val y = event.values[1]
        val z = event.values[2]
        val mag = sqrt(x * x + y * y + z * z)
        shake = 0.9f * shake + 0.1f * abs(mag - lastMag)
        lastMag = mag
        phoneUpright = abs(z) < 5.5f && y > 6f
        rollDeg = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
        levelView.update(rollDeg, phoneUpright)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
}
