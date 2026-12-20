package com.smartcam.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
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
import android.util.Size
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.OrientationEventListener
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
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
    private lateinit var previewCard: View
    private lateinit var previewView: PreviewView
    private lateinit var gridView: GridOverlayView
    private lateinit var levelView: LevelView
    private lateinit var focusRing: View
    private lateinit var flashOverlay: View
    private lateinit var coachText: TextView
    private lateinit var coachDot: View
    private lateinit var sceneText: TextView
    private lateinit var infoText: TextView
    private lateinit var zoomChip: TextView
    private lateinit var autoButton: TextView
    private lateinit var gridButton: TextView
    private lateinit var flashButton: TextView
    private lateinit var statusLight: TextView
    private lateinit var statusCamera: TextView
    private lateinit var statusFaces: TextView
    private lateinit var galleryThumb: ImageView
    private lateinit var switchButton: View
    private lateinit var shutterButton: View

    // ---- camera ----
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashMode = ImageCapture.FLASH_MODE_AUTO
    private var hasFlash = false
    private var lastSavedUri: Uri? = null
    private var autoOn = true
    private var gridOn = true

    // ---- exposure support reported by the phone ----
    private var evSupported = false
    private var evMin = 0
    private var evMax = 0
    private var evStep = 0f
    private var evIndex = 0
    private var lastEvChangeMs = 0L

    // ---- analysis ----
    private val mainHandler = Handler(Looper.getMainLooper())
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val ioExecutor = Executors.newSingleThreadExecutor()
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

        previewCard = findViewById(R.id.previewCard)
        previewView = findViewById(R.id.previewView)
        gridView = findViewById(R.id.gridView)
        levelView = findViewById(R.id.levelView)
        focusRing = findViewById(R.id.focusRing)
        flashOverlay = findViewById(R.id.flashOverlay)
        coachText = findViewById(R.id.coachText)
        coachDot = findViewById(R.id.coachDot)
        sceneText = findViewById(R.id.sceneText)
        infoText = findViewById(R.id.infoText)
        zoomChip = findViewById(R.id.zoomChip)
        autoButton = findViewById(R.id.autoButton)
        gridButton = findViewById(R.id.gridButton)
        flashButton = findViewById(R.id.flashButton)
        statusLight = findViewById(R.id.statusLight)
        statusCamera = findViewById(R.id.statusCamera)
        statusFaces = findViewById(R.id.statusFaces)
        galleryThumb = findViewById(R.id.galleryThumb)
        switchButton = findViewById(R.id.switchButton)
        shutterButton = findViewById(R.id.shutterButton)

        // Rounded corners on the camera picture and the photo thumbnail
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
        previewCard.outlineProvider = ViewOutlineProvider.BACKGROUND
        previewCard.clipToOutline = true
        galleryThumb.outlineProvider = ViewOutlineProvider.BACKGROUND
        galleryThumb.clipToOutline = true

        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager

        shutterButton.setOnClickListener { takePhoto() }
        switchButton.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            bindCamera()
        }
        gridButton.setOnClickListener {
            gridOn = !gridOn
            gridView.visibility = if (gridOn) View.VISIBLE else View.GONE
            setPill(gridButton, gridOn)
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
        galleryThumb.setOnClickListener { openLastPhoto() }
        autoButton.setOnClickListener {
            autoOn = !autoOn
            updateAutoButton()
            if (!autoOn) {
                applyExposure(0)
                coachText.text = "Smart Auto is off. The camera uses its own settings."
            }
        }
        zoomChip.setOnClickListener { toggleZoom() }
        coachText.setOnClickListener {
            if (!hasAllPermissions()) {
                permissionLauncher.launch(requiredPermissions())
            } else {
                showInfo = !showInfo
                infoText.visibility = if (showInfo) View.VISIBLE else View.GONE
            }
        }

        setPill(gridButton, gridOn)
        updateAutoButton()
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
        ioExecutor.shutdown()
        faceDetector.close()
    }

    // =====================================================================
    // Small look-and-feel helpers
    private fun setPill(view: TextView, active: Boolean) {
        view.setBackgroundResource(if (active) R.drawable.bg_pill_active else R.drawable.bg_chip)
        view.setTextColor(if (active) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
    }

    private fun updateAutoButton() {
        autoButton.text = if (autoOn) "Smart Auto  ON" else "Smart Auto  OFF"
        setPill(autoButton, autoOn)
    }

    private fun tipColor(tip: Tip): Int = when (tip) {
        Tip.GOOD -> 0xFF4CD964.toInt()
        Tip.STEADY, Tip.VERY_DARK, Tip.FACE_DARK, Tip.TOO_BRIGHT -> 0xFFFF9F0A.toInt()
        else -> 0xFFFFD60A.toInt()
    }

    private fun lightLabel(mean: Float): String = when {
        mean < 40f -> "Very dark"
        mean < 75f -> "Dark"
        mean <= 150f -> "Good"
        else -> "Bright"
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
        val iconRes = if (flashMode == ImageCapture.FLASH_MODE_OFF) R.drawable.ic_flash_off else R.drawable.ic_flash
        flashButton.setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
        flashButton.text = when (flashMode) {
            ImageCapture.FLASH_MODE_ON -> "On"
            ImageCapture.FLASH_MODE_OFF -> "Off"
            else -> "Auto"
        }
    }

    private fun applyExposure(newIndex: Int) {
        val cam = camera ?: return
        if (!evSupported || newIndex == evIndex) return
        cam.cameraControl.setExposureCompensationIndex(newIndex)
        evIndex = newIndex
        lastEvChangeMs = SystemClock.elapsedRealtime()
    }

    private fun toggleZoom() {
        val cam = camera ?: return
        val zs = cam.cameraInfo.zoomState.value ?: return
        val target = if (zs.zoomRatio < 1.9f) 2f else 1f
        cam.cameraControl.setZoomRatio(target.coerceIn(zs.minZoomRatio, zs.maxZoomRatio))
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
        val auto = autoOn

        if (auto && evSupported) {
            val wanted = exposureController.decide(
                stats, face?.luma, evIndex, evMin, evMax, evStep, now
            )
            if (wanted != evIndex) applyExposure(wanted)
        }
        if (auto && face != null) meterOnFace(face, now)

        val evStops = evIndex * evStep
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
                evStops = evStops
            )
        )

        if (hasAllPermissions()) {
            coachText.text = result.message
            coachDot.backgroundTintList = ColorStateList.valueOf(tipColor(result.tip))
            sceneText.text = result.scene
            sceneText.visibility = View.VISIBLE
        }

        statusLight.text = "Light · " + lightLabel(stats.mean)
        statusCamera.text = when {
            !auto -> "Camera · Phone default"
            now - lastEvChangeMs < 1500 -> "Camera · Adjusting…"
            evStops >= 0.3f -> "Camera · Brighter"
            evStops <= -0.3f -> "Camera · Darker"
            else -> "Camera · Normal"
        }
        statusFaces.text = "Faces · " + (face?.count ?: 0)

        val zoom = camera?.cameraInfo?.zoomState?.value?.zoomRatio
        if (zoom != null) zoomChip.text = String.format(Locale.US, "%.1fx", zoom)

        if (showInfo) {
            infoText.text = String.format(
                Locale.US,
                "Brightness %d/255 | Exposure %+.1f | Shake %.2f",
                stats.mean.toInt(), evStops, shake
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

        // Little "shutter" animation: button squeeze + white flash over the picture
        shutterButton.animate().scaleX(0.88f).scaleY(0.88f).setDuration(80).withEndAction {
            shutterButton.animate().scaleX(1f).scaleY(1f).setDuration(80).start()
        }.start()
        flashOverlay.animate().cancel()
        flashOverlay.alpha = 0.8f
        flashOverlay.visibility = View.VISIBLE
        flashOverlay.animate().alpha(0f).setDuration(220)
            .withEndAction { flashOverlay.visibility = View.GONE }.start()

        capture.takePicture(options, ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    val uri = output.savedUri
                    lastSavedUri = uri
                    Toast.makeText(
                        this@MainActivity, "Photo saved to Pictures/SmartCam", Toast.LENGTH_SHORT
                    ).show()
                    if (uri != null) showThumbnail(uri)
                }

                override fun onError(exception: ImageCaptureException) {
                    Log.e(tag, "Save failed", exception)
                    Toast.makeText(
                        this@MainActivity, "Could not save the photo: ${exception.message}", Toast.LENGTH_LONG
                    ).show()
                }
            })
    }

    /** Shows the newest photo as a small picture next to the shutter button. */
    private fun showThumbnail(uri: Uri) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        ioExecutor.execute {
            try {
                val bmp = contentResolver.loadThumbnail(uri, Size(220, 220), null)
                mainHandler.post {
                    galleryThumb.setPadding(0, 0, 0, 0)
                    galleryThumb.setImageBitmap(bmp)
                }
            } catch (e: Exception) {
                Log.w(tag, "Thumbnail failed", e)
            }
        }
    }

    private fun openLastPhoto() {
        val uri = lastSavedUri
        if (uri == null) {
            Toast.makeText(this, "Take a photo first, then tap here to see it.", Toast.LENGTH_SHORT).show()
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
