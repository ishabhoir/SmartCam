package com.smartcam.assistant

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraMetadata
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
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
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
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.label.ImageLabeling
import com.google.mlkit.vision.label.defaults.ImageLabelerOptions
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

class MainActivity : AppCompatActivity(), SensorEventListener {

    private val tag = "SmartCam"

    // ---- screen parts ----
    private lateinit var previewCard: View
    private lateinit var previewView: PreviewView
    private lateinit var gridView: GridOverlayView
    private lateinit var levelView: LevelView
    private lateinit var histView: HistogramView
    private lateinit var focusRing: View
    private lateinit var flashOverlay: View
    private lateinit var coachText: TextView
    private lateinit var coachDot: View
    private lateinit var sceneText: TextView
    private lateinit var whyText: TextView
    private lateinit var reviewCard: TextView
    private lateinit var countdownText: TextView
    private lateinit var zoomChip: TextView
    private lateinit var autoButton: TextView
    private lateinit var gridButton: TextView
    private lateinit var flashButton: TextView
    private lateinit var statusLight: TextView
    private lateinit var statusCamera: TextView
    private lateinit var statusFaces: TextView
    private lateinit var proButton: TextView
    private lateinit var timerButton: TextView
    private lateinit var lookButton: TextView
    private lateinit var learnButton: TextView
    private lateinit var settingsButton: TextView
    private lateinit var galleryThumb: ImageView
    private lateinit var switchButton: View
    private lateinit var shutterButton: View

    // Pro panel parts
    private lateinit var proPanel: View
    private lateinit var proTabs: LinearLayout
    private lateinit var proWbRow: LinearLayout
    private lateinit var proToggle: TextView
    private lateinit var proSeek: SeekBar
    private lateinit var proValue: TextView
    private lateinit var proCaption: TextView
    private val proTabViews = ArrayList<TextView>()

    // ---- camera ----
    private var cameraProvider: ProcessCameraProvider? = null
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var flashMode = ImageCapture.FLASH_MODE_AUTO
    private var hasFlash = false
    private var lastSavedUri: Uri? = null

    // ---- saved choices ----
    private lateinit var prefs: SharedPreferences
    private var autoOn = true
    private var gridOn = true
    private var autoLook = false
    private var reviewOn = true
    private var mirrorFront = false
    private var highQuality = true
    private var timerSec = 0

    // ---- exposure support reported by the phone ----
    private var evSupported = false
    private var evMin = 0
    private var evMax = 0
    private var evStep = 0f
    private var evIndex = 0
    private var lastEvChangeMs = 0L

    // ---- Pro mode ----
    private var pro: ProControls? = null
    private var proState = ProState()
    private var proOpen = false
    private var proTab = 0
    private var autoOnBeforePro = true
    private val proTabNames = listOf("Light", "Colour", "ISO", "Speed", "Focus", "Lock")

    // ---- timer ----
    private var countdownActive = false
    private var countdownRunnable: Runnable? = null

    // ---- analysis ----
    private val mainHandler = Handler(Looper.getMainLooper())
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .build()
    )
    private val reviewFaceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .build()
    )
    private val labeler = ImageLabeling.getClient(
        ImageLabelerOptions.Builder().setConfidenceThreshold(0.6f).build()
    )
    private val exposureController = ExposureController()
    private var lastAnalysisMs = 0L          // only used on the analysis thread
    private var lastFaceRunMs = 0L           // only used on the analysis thread
    private var lastLabelRunMs = 0L          // only used on the analysis thread
    private var lastFace: FaceInfo? = null   // main thread
    private var lastFaceMs = 0L
    private var lastLabels: List<Pair<String, Float>> = emptyList()
    private var lastLabelsMs = 0L
    private var lastMeterMs = 0L
    private var lastTapMs = 0L
    private var lastMeterX = -1f
    private var lastMeterY = -1f
    private var showWhy = false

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

        prefs = getSharedPreferences("smartcam", Context.MODE_PRIVATE)
        autoOn = prefs.getBoolean("autoOn", true)
        gridOn = prefs.getBoolean("gridOn", true)
        flashMode = prefs.getInt("flashMode", ImageCapture.FLASH_MODE_AUTO)
        autoLook = prefs.getBoolean("autoLook", false)
        reviewOn = prefs.getBoolean("reviewOn", true)
        mirrorFront = prefs.getBoolean("mirrorFront", false)
        highQuality = prefs.getBoolean("highQuality", true)
        timerSec = prefs.getInt("timerSec", 0)

        previewCard = findViewById(R.id.previewCard)
        previewView = findViewById(R.id.previewView)
        gridView = findViewById(R.id.gridView)
        levelView = findViewById(R.id.levelView)
        histView = findViewById(R.id.histView)
        focusRing = findViewById(R.id.focusRing)
        flashOverlay = findViewById(R.id.flashOverlay)
        coachText = findViewById(R.id.coachText)
        coachDot = findViewById(R.id.coachDot)
        sceneText = findViewById(R.id.sceneText)
        whyText = findViewById(R.id.whyText)
        reviewCard = findViewById(R.id.reviewCard)
        countdownText = findViewById(R.id.countdownText)
        zoomChip = findViewById(R.id.zoomChip)
        autoButton = findViewById(R.id.autoButton)
        gridButton = findViewById(R.id.gridButton)
        flashButton = findViewById(R.id.flashButton)
        statusLight = findViewById(R.id.statusLight)
        statusCamera = findViewById(R.id.statusCamera)
        statusFaces = findViewById(R.id.statusFaces)
        proButton = findViewById(R.id.proButton)
        timerButton = findViewById(R.id.timerButton)
        lookButton = findViewById(R.id.lookButton)
        learnButton = findViewById(R.id.learnButton)
        settingsButton = findViewById(R.id.settingsButton)
        galleryThumb = findViewById(R.id.galleryThumb)
        switchButton = findViewById(R.id.switchButton)
        shutterButton = findViewById(R.id.shutterButton)
        proPanel = findViewById(R.id.proPanel)
        proTabs = findViewById(R.id.proTabs)
        proWbRow = findViewById(R.id.proWbRow)
        proToggle = findViewById(R.id.proToggle)
        proSeek = findViewById(R.id.proSeek)
        proValue = findViewById(R.id.proValue)
        proCaption = findViewById(R.id.proCaption)

        // Rounded corners on the camera picture and the photo thumbnail
        previewView.implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
        previewCard.outlineProvider = ViewOutlineProvider.BACKGROUND
        previewCard.clipToOutline = true
        galleryThumb.outlineProvider = ViewOutlineProvider.BACKGROUND
        galleryThumb.clipToOutline = true

        sensorManager = getSystemService(SENSOR_SERVICE) as SensorManager

        shutterButton.setOnClickListener { onShutter() }
        switchButton.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            bindCamera()
        }
        gridButton.setOnClickListener {
            gridOn = !gridOn
            gridView.visibility = if (gridOn) View.VISIBLE else View.GONE
            setPill(gridButton, gridOn)
            savePrefs()
        }
        flashButton.setOnClickListener {
            flashMode = when (flashMode) {
                ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                else -> ImageCapture.FLASH_MODE_AUTO
            }
            imageCapture?.flashMode = flashMode
            updateFlashButton()
            savePrefs()
        }
        galleryThumb.setOnClickListener { openLastPhoto() }
        autoButton.setOnClickListener {
            if (proOpen) {
                Toast.makeText(this, "Close Pro to use Smart Auto.", Toast.LENGTH_SHORT).show()
            } else {
                autoOn = !autoOn
                updateAutoButton()
                savePrefs()
                if (!autoOn) {
                    applyExposure(0)
                    coachText.text = "Smart Auto is off. The camera uses its own settings."
                }
            }
        }
        zoomChip.setOnClickListener { toggleZoom() }
        coachText.setOnClickListener {
            if (!hasAllPermissions()) {
                permissionLauncher.launch(requiredPermissions())
            } else {
                showWhy = !showWhy
                whyText.visibility = if (showWhy) View.VISIBLE else View.GONE
            }
        }
        proButton.setOnClickListener { if (proOpen) closePro() else openPro() }
        timerButton.setOnClickListener {
            timerSec = when (timerSec) { 0 -> 3; 3 -> 10; else -> 0 }
            updateToolPills()
            savePrefs()
        }
        lookButton.setOnClickListener {
            autoLook = !autoLook
            updateToolPills()
            savePrefs()
            if (autoLook) {
                Toast.makeText(
                    this,
                    "Auto Look on: each photo also gets a colour-enhanced copy. Your original is never changed.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        learnButton.setOnClickListener { showLearn() }
        settingsButton.setOnClickListener { showSettings() }

        proSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) onProSeek(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar) {}
            override fun onStopTrackingTouch(seekBar: SeekBar) {}
        })
        proToggle.setOnClickListener { onProToggle() }
        buildProTabs()

        gridView.visibility = if (gridOn) View.VISIBLE else View.GONE
        setPill(gridButton, gridOn)
        updateAutoButton()
        updateToolPills()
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
        cancelCountdown()
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
        ioExecutor.shutdown()
        faceDetector.close()
        reviewFaceDetector.close()
        labeler.close()
    }

    // =====================================================================
    // Saved choices and small look-and-feel helpers
    private fun savePrefs() {
        prefs.edit()
            .putBoolean("autoOn", if (proOpen) autoOnBeforePro else autoOn)
            .putBoolean("gridOn", gridOn)
            .putInt("flashMode", flashMode)
            .putBoolean("autoLook", autoLook)
            .putBoolean("reviewOn", reviewOn)
            .putBoolean("mirrorFront", mirrorFront)
            .putBoolean("highQuality", highQuality)
            .putInt("timerSec", timerSec)
            .apply()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun setPill(view: TextView, active: Boolean) {
        view.setBackgroundResource(if (active) R.drawable.bg_pill_active else R.drawable.bg_chip)
        view.setTextColor(if (active) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
    }

    private fun updateAutoButton() {
        autoButton.text = if (autoOn) "Smart Auto  ON" else "Smart Auto  OFF"
        setPill(autoButton, autoOn)
    }

    private fun updateToolPills() {
        timerButton.text = if (timerSec == 0) "Timer Off" else "Timer ${timerSec}s"
        setPill(timerButton, timerSec > 0)
        lookButton.text = if (autoLook) "Look On" else "Look Off"
        setPill(lookButton, autoLook)
        setPill(proButton, proOpen)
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

    private fun bindCamera(allowHighQuality: Boolean = true) {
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

        val useHigh = highQuality && allowHighQuality

        val preview = Preview.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }

        val captureBuilder = ImageCapture.Builder().setFlashMode(flashMode)
        if (useHigh) {
            // Best quality: biggest 4:3 picture the phone offers, slower but sharper
            captureBuilder
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                        .build()
                )
        } else {
            captureBuilder
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setTargetAspectRatio(AspectRatio.RATIO_4_3)
        }
        val capture = captureBuilder.build()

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
            pro = null
            proState = ProState()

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
            if (proOpen) closePro()
            coachText.text = "Point at your subject."
            Log.i(tag, "Camera ready. highQuality=$useHigh flash=$hasFlash evSupported=$evSupported range=$evMin..$evMax step=$evStep")
        } catch (e: Exception) {
            Log.e(tag, "Binding failed (highQuality=$useHigh)", e)
            if (useHigh) {
                // This phone can't do the biggest size together with live analysis: use the safe settings
                bindCamera(false)
            } else {
                coachText.text = "The camera could not start on this phone."
            }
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
    // Pro mode
    private fun buildProTabs() {
        for ((i, name) in proTabNames.withIndex()) {
            val tv = TextView(this)
            tv.text = name
            tv.textSize = 13f
            tv.setPadding(dp(14), dp(7), dp(14), dp(7))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.setMargins(0, 0, dp(6), 0)
            tv.layoutParams = lp
            tv.setOnClickListener { selectProTab(i) }
            proTabs.addView(tv)
            proTabViews.add(tv)
        }
    }

    private fun openPro() {
        val cam = camera
        if (cam == null) {
            Toast.makeText(this, "Camera is not ready yet.", Toast.LENGTH_SHORT).show()
            return
        }
        if (pro == null) {
            pro = try {
                ProControls(cam)
            } catch (e: Exception) {
                Log.e(tag, "Pro controls unavailable", e)
                null
            }
        }
        proOpen = true
        autoOnBeforePro = autoOn
        autoOn = false
        updateAutoButton()
        proPanel.visibility = View.VISIBLE
        histView.visibility = View.VISIBLE
        buildWbChips()
        selectProTab(proTab)
        updateToolPills()
    }

    /** Closing Pro puts the camera back to Smart Auto. */
    private fun closePro() {
        proOpen = false
        proPanel.visibility = View.GONE
        histView.visibility = View.GONE
        proState = ProState()
        pro?.reset()
        applyExposure(0)
        autoOn = autoOnBeforePro
        updateAutoButton()
        updateToolPills()
    }

    private fun buildWbChips() {
        proWbRow.removeAllViews()
        val p = pro
        val options = listOf(
            "Auto" to CameraMetadata.CONTROL_AWB_MODE_AUTO,
            "Sunny" to CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT,
            "Cloudy" to CameraMetadata.CONTROL_AWB_MODE_CLOUDY_DAYLIGHT,
            "Indoor" to CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT,
            "Tube" to CameraMetadata.CONTROL_AWB_MODE_FLUORESCENT
        )
        for ((label, mode) in options) {
            if (mode != CameraMetadata.CONTROL_AWB_MODE_AUTO && (p == null || !p.awbModes.contains(mode))) continue
            val tv = TextView(this)
            tv.text = label
            tv.textSize = 12f
            tv.gravity = android.view.Gravity.CENTER
            tv.setPadding(0, dp(8), 0, dp(8))
            val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            lp.setMargins(dp(2), 0, dp(2), 0)
            tv.layoutParams = lp
            setPill(tv, proState.awbMode == mode)
            tv.setOnClickListener {
                proState.awbMode = mode
                p?.apply(proState)
                buildWbChips()
            }
            proWbRow.addView(tv)
        }
    }

    private fun evText(index: Int): String = String.format(Locale.US, "%+.1f", index * evStep)

    private fun disableSeek(message: String) {
        proSeek.isEnabled = false
        proSeek.progress = 0
        proValue.text = ""
        proCaption.text = message
    }

    private fun isoSteps(low: Int, high: Int): Int = max(1, floor(log2(high.toDouble() / low) * 3).toInt())
    private fun isoAt(low: Int, high: Int, step: Int): Int =
        (low * 2.0.pow(step / 3.0)).roundToInt().coerceIn(low, high)

    private fun shutterMax(p: ProControls): Long = min(p.exposureRange?.upper ?: 0L, 250_000_000L)
    private fun shutterSteps(low: Long, high: Long): Int =
        max(1, floor(log2(high.toDouble() / low) * 3).toInt())
    private fun shutterAt(low: Long, high: Long, step: Int): Long =
        (low * 2.0.pow(step / 3.0)).toLong().coerceIn(low, high)

    private fun shutterText(ns: Long): String {
        val s = ns / 1_000_000_000.0
        return if (s >= 0.5) String.format(Locale.US, "%.1f s", s) else "1/" + (1.0 / s).roundToInt()
    }

    private fun updateToggleText(label: String, on: Boolean) {
        proToggle.text = label + if (on) ": On" else ": Off"
        setPill(proToggle, on)
    }

    private fun selectProTab(i: Int) {
        proTab = i
        for ((idx, tv) in proTabViews.withIndex()) setPill(tv, idx == i)
        proWbRow.visibility = View.GONE
        proToggle.visibility = View.GONE
        proSeek.visibility = View.VISIBLE
        proSeek.isEnabled = true
        proValue.text = ""
        val p = pro
        when (i) {
            0 -> {
                proCaption.text = "Exposure: makes the whole photo brighter or darker. Slide right for brighter."
                if (!evSupported || evMax <= evMin) {
                    disableSeek("Exposure control is not supported on this phone's camera.")
                } else {
                    proSeek.max = evMax - evMin
                    proSeek.progress = evIndex - evMin
                    proValue.text = evText(evIndex)
                }
            }
            1 -> {
                proSeek.visibility = View.GONE
                proWbRow.visibility = View.VISIBLE
                proCaption.text = if (p == null || p.awbModes.size <= 1)
                    "White balance: this phone only offers Auto colour. Auto is usually the best choice."
                else
                    "White balance fixes the colour of the light so whites look white. Auto is best most of the time."
            }
            2 -> {
                val r = p?.isoRange
                if (p == null || !p.manualExposureSupported || r == null) {
                    disableSeek("ISO: manual ISO is not available on this phone's camera.")
                } else {
                    proToggle.visibility = View.VISIBLE
                    updateToggleText("Manual", proState.manualExposure)
                    val steps = isoSteps(r.lower, r.upper)
                    proSeek.max = steps
                    proState.iso = proState.iso.coerceIn(r.lower, r.upper)
                    proSeek.progress = (log2(proState.iso.toDouble() / r.lower) * 3).roundToInt().coerceIn(0, steps)
                    proValue.text = "ISO " + proState.iso
                    proCaption.text = "ISO is how sensitive the camera is to light. Higher ISO brightens dark photos but adds grain."
                }
            }
            3 -> {
                val r = p?.exposureRange
                if (p == null || !p.manualExposureSupported || r == null || shutterMax(p) <= r.lower) {
                    disableSeek("Shutter speed: not available on this phone's camera.")
                } else {
                    proToggle.visibility = View.VISIBLE
                    updateToggleText("Manual", proState.manualExposure)
                    val hi = shutterMax(p)
                    val steps = shutterSteps(r.lower, hi)
                    proSeek.max = steps
                    proState.exposureNs = proState.exposureNs.coerceIn(r.lower, hi)
                    proSeek.progress = (log2(proState.exposureNs.toDouble() / r.lower) * 3).roundToInt().coerceIn(0, steps)
                    proValue.text = shutterText(proState.exposureNs)
                    proCaption.text = "Shutter speed is how long the camera collects light. Slow speeds brighten but blur movement."
                }
            }
            4 -> {
                if (p == null || !p.manualFocusSupported) {
                    disableSeek("Manual focus is not available on this phone's camera.")
                } else {
                    proToggle.visibility = View.VISIBLE
                    updateToggleText("Manual focus", proState.manualFocus)
                    proSeek.max = 100
                    proSeek.progress = if (p.minFocusDistance > 0f)
                        (proState.focusDiopters / p.minFocusDistance * 100f).roundToInt().coerceIn(0, 100) else 0
                    proValue.text = if (proSeek.progress < 50) "Far" else "Near"
                    proCaption.text = "Manual focus lets you choose what is sharp. Slide right to focus on closer things."
                }
            }
            else -> {
                if (p == null || !p.aeLockSupported) {
                    disableSeek("Exposure lock is not available on this phone's camera.")
                } else {
                    proSeek.visibility = View.GONE
                    proToggle.visibility = View.VISIBLE
                    updateToggleText("Exposure lock", proState.aeLock)
                    proCaption.text = "Locks the brightness so it stops changing while you frame your shot."
                }
            }
        }
    }

    private fun onProSeek(progress: Int) {
        val p = pro
        when (proTab) {
            0 -> {
                val idx = evMin + progress
                applyExposure(idx)
                proValue.text = evText(idx)
            }
            2 -> {
                if (p == null) return
                val r = p.isoRange ?: return
                proState.iso = isoAt(r.lower, r.upper, progress)
                proValue.text = "ISO " + proState.iso
                if (proState.manualExposure) p.apply(proState)
            }
            3 -> {
                if (p == null) return
                val r = p.exposureRange ?: return
                proState.exposureNs = shutterAt(r.lower, shutterMax(p), progress)
                proValue.text = shutterText(proState.exposureNs)
                if (proState.manualExposure) p.apply(proState)
            }
            4 -> {
                if (p == null) return
                proState.focusDiopters = p.minFocusDistance * progress / 100f
                proValue.text = if (progress < 50) "Far" else "Near"
                if (proState.manualFocus) p.apply(proState)
            }
        }
    }

    private fun onProToggle() {
        val p = pro ?: return
        when (proTab) {
            2, 3 -> {
                proState.manualExposure = !proState.manualExposure
                updateToggleText("Manual", proState.manualExposure)
            }
            4 -> {
                proState.manualFocus = !proState.manualFocus
                updateToggleText("Manual focus", proState.manualFocus)
            }
            5 -> {
                proState.aeLock = !proState.aeLock
                updateToggleText("Exposure lock", proState.aeLock)
            }
        }
        p.apply(proState)
    }

    // =====================================================================
    // Learn and Settings
    private fun showLearn() {
        val tips = "1. Light is everything. Face a window or a lamp, not away from it.\n\n" +
            "2. Keep the light in front of your subject. Light behind them makes faces dark.\n\n" +
            "3. Hold the phone with both hands and breathe out gently as you tap the shutter.\n\n" +
            "4. Use the grid. Put your subject on one of the crossing lines instead of the middle.\n\n" +
            "5. Keep the horizon level. The green line shows when your phone is straight.\n\n" +
            "6. Tap the screen on your subject so the camera focuses and measures light there.\n\n" +
            "7. Move your feet instead of zooming. Zooming too much lowers quality.\n\n" +
            "8. Wipe your lens. A clean lens makes sharper, clearer photos.\n\n" +
            "Tip: tap the advice card on the camera to see why the app is suggesting something."
        AlertDialog.Builder(this)
            .setTitle("Photography basics")
            .setMessage(tips)
            .setPositiveButton("Got it", null)
            .show()
    }

    private fun showSettings() {
        val items = arrayOf(
            "Review each photo after shooting",
            "Mirror front-camera photos",
            "Highest photo quality (saves a bit slower)"
        )
        val checked = booleanArrayOf(reviewOn, mirrorFront, highQuality)
        val qualityBefore = highQuality
        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setMultiChoiceItems(items, checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Save") { _, _ ->
                reviewOn = checked[0]
                mirrorFront = checked[1]
                highQuality = checked[2]
                savePrefs()
                if (highQuality != qualityBefore) bindCamera()
            }
            .setNegativeButton("Cancel", null)
            .show()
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
                val doLabels = now - lastLabelRunMs >= 1500
                if (doLabels) lastLabelRunMs = now
                val sideways = rotation == 90 || rotation == 270
                val uw = if (sideways) h else w
                val uh = if (sideways) w else h
                val input = InputImage.fromMediaImage(media, rotation)
                faceDetector.process(input)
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
                    .addOnCompleteListener {
                        if (doLabels) {
                            labeler.process(input)
                                .addOnSuccessListener { labels ->
                                    lastLabels = labels.map { it.text to it.confidence }
                                    lastLabelsMs = SystemClock.elapsedRealtime()
                                }
                                .addOnCompleteListener { proxy.close() }
                        } else {
                            proxy.close()
                        }
                    }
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
            val labels = if (now - lastLabelsMs < 4000) lastLabels else emptyList()
            sceneText.text = SceneMapper.fromLabels(labels, face?.count ?: 0, stats.mean)
            sceneText.visibility = View.VISIBLE
            if (showWhy) whyText.text = Explain.why(result.tip)
        }

        statusLight.text = "Light · " + lightLabel(stats.mean)
        statusCamera.text = when {
            proOpen -> "Camera · Pro"
            !auto -> "Camera · Phone default"
            now - lastEvChangeMs < 1500 -> "Camera · Adjusting…"
            evStops >= 0.3f -> "Camera · Brighter"
            evStops <= -0.3f -> "Camera · Darker"
            else -> "Camera · Normal"
        }
        statusFaces.text = "Faces · " + (face?.count ?: 0)

        val zoom = camera?.cameraInfo?.zoomState?.value?.zoomRatio
        if (zoom != null) zoomChip.text = String.format(Locale.US, "%.1fx", zoom)
        if (proOpen) histView.setBins(stats.hist)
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
    // Timer, taking and saving a photo
    private fun onShutter() {
        if (countdownActive) {
            cancelCountdown()
            return
        }
        if (timerSec > 0) startCountdown(timerSec) else takePhoto()
    }

    private fun startCountdown(seconds: Int) {
        countdownActive = true
        countdownText.visibility = View.VISIBLE
        var left = seconds
        val tick = object : Runnable {
            override fun run() {
                if (!countdownActive) return
                if (left <= 0) {
                    cancelCountdown()
                    takePhoto()
                    return
                }
                countdownText.text = left.toString()
                left--
                mainHandler.postDelayed(this, 1000)
            }
        }
        countdownRunnable = tick
        mainHandler.post(tick)
    }

    private fun cancelCountdown() {
        countdownActive = false
        countdownRunnable?.let { mainHandler.removeCallbacks(it) }
        countdownRunnable = null
        if (this::countdownText.isInitialized) countdownText.visibility = View.GONE
    }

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
        val metadata = ImageCapture.Metadata()
        metadata.isReversedHorizontal = lensFacing == CameraSelector.LENS_FACING_FRONT && mirrorFront
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).setMetadata(metadata).build()

        val shakeAt = shake
        val tiltAt = rollDeg
        val uprightAt = phoneUpright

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
                    if (uri != null) {
                        showThumbnail(uri)
                        afterSave(uri, name, shakeAt, tiltAt, uprightAt)
                    }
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

    /** Photo review and the optional colour-enhanced copy. The original is never changed. */
    private fun afterSave(uri: Uri, name: String, shakeAt: Float, tiltAt: Float, uprightAt: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val doReview = reviewOn
        val doLook = autoLook
        if (!doReview && !doLook) return
        ioExecutor.execute {
            if (doReview) {
                try {
                    reviewPhoto(uri, shakeAt, tiltAt, uprightAt)
                } catch (t: Throwable) {
                    Log.w(tag, "Review failed", t)
                }
            }
            if (doLook) {
                try {
                    createLookCopy(uri, name)
                } catch (t: Throwable) {
                    Log.w(tag, "Auto Look failed", t)
                    mainHandler.post {
                        Toast.makeText(this, "Could not make the enhanced copy.", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private fun reviewPhoto(uri: Uri, shakeAt: Float, tiltAt: Float, uprightAt: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(4)
        }
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val luma = ByteArray(w * h) { i ->
            val c = px[i]
            ((((c shr 16) and 255) * 299 + ((c shr 8) and 255) * 587 + (c and 255) * 114) / 1000).toByte()
        }
        val buf = ByteBuffer.wrap(luma)
        val stats = LumaAnalyzer.compute(buf, w, h, w, 1)
        var face: FaceInfo? = null
        try {
            val faces = Tasks.await(reviewFaceDetector.process(InputImage.fromBitmap(bmp, 0)))
            val biggest = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
            if (biggest != null) {
                val b = biggest.boundingBox
                face = FaceInfo(
                    count = faces.size,
                    centerX = (b.centerX().toFloat() / w).coerceIn(0f, 1f),
                    centerY = (b.centerY().toFloat() / h).coerceIn(0f, 1f),
                    top = b.top.toFloat() / h,
                    heightFraction = b.height().toFloat() / h,
                    luma = LumaAnalyzer.regionMean(buf, w, h, w, 1, 0, b.left, b.top, b.right, b.bottom),
                    uprightW = w,
                    uprightH = h
                )
            }
        } catch (e: Exception) {
            Log.w(tag, "Review face check failed", e)
        }
        bmp.recycle()
        val lines = ReviewEngine.review(stats, face, shakeAt, tiltAt, uprightAt)
        mainHandler.post { showReview(lines) }
    }

    private fun showReview(lines: List<String>) {
        reviewCard.text = "Photo review\n" + lines.joinToString("\n") { "• $it" }
        reviewCard.visibility = View.VISIBLE
        mainHandler.removeCallbacks(hideReviewRunnable)
        mainHandler.postDelayed(hideReviewRunnable, 7000)
    }

    private val hideReviewRunnable = Runnable { reviewCard.visibility = View.GONE }

    private fun createLookCopy(uri: Uri, baseName: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
        }
        val w = bmp.width
        val h = bmp.height

        // 1) Look at the picture (a sample of pixels from all over)
        val step = 16
        val cols = (w + step - 1) / step
        val rows = (h + step - 1) / step
        val sample = IntArray(cols * rows)
        var k = 0
        val row = IntArray(w)
        var y = 0
        while (y < h) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            var x = 0
            while (x < w) {
                sample[k++] = row[x]
                x += step
            }
            y += step
        }
        val params = AutoLook.analyze(sample, k)

        // 2) Adjust the picture a band at a time (keeps memory use low)
        val band = 64
        val buf = IntArray(w * band)
        var y0 = 0
        while (y0 < h) {
            val bh = min(band, h - y0)
            bmp.getPixels(buf, 0, w, 0, y0, w, bh)
            AutoLook.apply(buf, w * bh, params)
            bmp.setPixels(buf, 0, w, 0, y0, w, bh)
            y0 += bh
        }

        // 3) Save as a NEW photo next to the original
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, baseName + "_look")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/SmartCam")
            }
        }
        val out = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (out != null) {
            contentResolver.openOutputStream(out)?.use { stream ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 95, stream)
            }
            mainHandler.post {
                Toast.makeText(this, "Enhanced copy saved too (Auto Look)", Toast.LENGTH_SHORT).show()
            }
        }
        bmp.recycle()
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
