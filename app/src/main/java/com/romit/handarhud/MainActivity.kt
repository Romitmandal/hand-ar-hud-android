package com.romit.handarhud

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.Size
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), HandLandmarkerHelper.LandmarkerListener {

    private lateinit var previewView: PreviewView
    private lateinit var hudOverlayView: HudOverlayView
    private lateinit var topBar: LinearLayout
    private lateinit var statusBadge: LinearLayout
    private lateinit var statusDot: View
    private lateinit var statusText: TextView
    private lateinit var appSelectorChip: TextView
    private lateinit var actionsToggleChip: TextView
    private lateinit var fallbackCard: LinearLayout
    private lateinit var fallbackTitle: TextView
    private lateinit var fallbackBody: TextView
    private lateinit var fallbackActionBtn: MaterialButton
    private lateinit var fallbackSecondaryBtn: MaterialButton

    private lateinit var cameraExecutor: ExecutorService
    private lateinit var actionController: ActionController
    private val gestureDetector = GestureDetector()
    private var handLandmarkerHelper: HandLandmarkerHelper? = null
    private var cameraProvider: ProcessCameraProvider? = null

    private var isFrontCamera = true
    private var actionsEnabled = true
    private var selectedApp: TargetApp = ActionController.DEFAULT_APP
    private var lastCommandLabel = "NONE"

    @Volatile
    private var isHudActive = false

    @Volatile
    private var isModelReady = false

    // FPS tracking (updated on inference callback thread, read safely).
    private var fpsFrameCount = 0
    private var fpsWindowStartMs = 0L
    @Volatile
    private var currentFps = 0

    private val requestCameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            hideFallbackCard()
            initPipelineAndStartCamera()
        } else {
            showPermissionFallback()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = false
        insetsController.isAppearanceLightNavigationBars = false

        bindViews()
        applyWindowInsets()
        loadPreferences()
        setupControls()

        actionController = ActionController(this)
        cameraExecutor = Executors.newSingleThreadExecutor()

        if (hasCameraPermission()) {
            initPipelineAndStartCamera()
        } else {
            requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onResume() {
        super.onResume()
        isHudActive = true
        gestureDetector.reset()
        if (hasCameraPermission() && cameraProvider == null && handLandmarkerHelper != null) {
            startCamera()
        }
    }

    override fun onPause() {
        isHudActive = false
        gestureDetector.reset()
        super.onPause()
    }

    override fun onDestroy() {
        isHudActive = false
        try {
            cameraProvider?.unbindAll()
        } catch (e: Exception) {
            Log.w(TAG, "Error unbinding camera provider", e)
        }
        cameraProvider = null

        val helper = handLandmarkerHelper
        handLandmarkerHelper = null
        helper?.close()

        if (::cameraExecutor.isInitialized && !cameraExecutor.isShutdown) {
            cameraExecutor.shutdownNow()
        }
        super.onDestroy()
    }

    private fun bindViews() {
        previewView = findViewById(R.id.previewView)
        hudOverlayView = findViewById(R.id.hudOverlayView)
        topBar = findViewById(R.id.topBar)
        statusBadge = findViewById(R.id.statusBadge)
        statusDot = findViewById(R.id.statusDot)
        statusText = findViewById(R.id.statusText)
        appSelectorChip = findViewById(R.id.appSelectorChip)
        actionsToggleChip = findViewById(R.id.actionsToggleChip)
        fallbackCard = findViewById(R.id.fallbackCard)
        fallbackTitle = findViewById(R.id.fallbackTitle)
        fallbackBody = findViewById(R.id.fallbackBody)
        fallbackActionBtn = findViewById(R.id.fallbackActionBtn)
        fallbackSecondaryBtn = findViewById(R.id.fallbackSecondaryBtn)
    }

    private fun applyWindowInsets() {
        val baseTopPadding = topBar.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.rootContainer)) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topBar.setPadding(
                topBar.paddingLeft,
                baseTopPadding + sysBars.top,
                topBar.paddingRight,
                topBar.paddingBottom
            )
            hudOverlayView.setBottomInsetPx(sysBars.bottom)
            insets
        }
    }

    private fun loadPreferences() {
        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        actionsEnabled = prefs.getBoolean(KEY_ACTIONS_ENABLED, true)
        val savedPackage = prefs.getString(KEY_SELECTED_APP_PKG, ActionController.DEFAULT_APP.packageName)
        selectedApp = ActionController.SUPPORTED_APPS.firstOrNull { it.packageName == savedPackage }
            ?: ActionController.DEFAULT_APP
        refreshControlLabels()
    }

    private fun savePreferences() {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ACTIONS_ENABLED, actionsEnabled)
            .putString(KEY_SELECTED_APP_PKG, selectedApp.packageName)
            .apply()
    }

    private fun setupControls() {
        actionsToggleChip.setOnClickListener {
            actionsEnabled = !actionsEnabled
            savePreferences()
            refreshControlLabels()
            val label = if (actionsEnabled) "ACTIONS ON" else "ACTIONS OFF"
            hudOverlayView.triggerActionPulse(label)
            Toast.makeText(
                this,
                if (actionsEnabled) "Gesture actions enabled" else "Gesture actions paused (HUD still live)",
                Toast.LENGTH_SHORT
            ).show()
        }

        appSelectorChip.setOnClickListener {
            showAppPickerDialog()
        }

        // Tapping the status badge manually toggles Gesture Lock as a convenient backup.
        statusBadge.setOnClickListener {
            if (!isModelReady) return@setOnClickListener
            val nextLock = !gestureDetector.isLocked
            gestureDetector.setLocked(nextLock)
            lastCommandLabel = if (nextLock) "LOCKED" else "UNLOCKED"
            hudOverlayView.triggerActionPulse(lastCommandLabel)
            updateStatusBadge(
                text = if (nextLock) getString(R.string.status_locked) else getString(R.string.status_ready),
                colorRes = if (nextLock) R.color.hud_amber else R.color.hud_cyan
            )
        }
    }

    private fun refreshControlLabels() {
        appSelectorChip.text = "APP: ${selectedApp.label}"
        actionsToggleChip.text = if (actionsEnabled) {
            getString(R.string.toggle_actions_on)
        } else {
            getString(R.string.toggle_actions_off)
        }
        val toggleColor = ContextCompat.getColor(
            this,
            if (actionsEnabled) R.color.hud_green else R.color.hud_text_secondary
        )
        actionsToggleChip.setTextColor(toggleColor)
    }

    private fun showAppPickerDialog() {
        val apps = ActionController.SUPPORTED_APPS
        val labels = apps.map { app ->
            val installed = packageManager.getLaunchIntentForPackage(app.packageName) != null
            if (installed) app.label else "${app.label} (fallback: Chrome)"
        }.toTypedArray()

        val checkedIndex = apps.indexOfFirst { it.packageName == selectedApp.packageName }
            .coerceAtLeast(0)

        AlertDialog.Builder(this, R.style.HudDialogTheme)
            .setTitle(R.string.select_app_title)
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                selectedApp = apps[which]
                savePreferences()
                refreshControlLabels()
                hudOverlayView.triggerActionPulse("APP: ${selectedApp.label.uppercase()}")
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun initPipelineAndStartCamera() {
        updateStatusBadge(getString(R.string.status_init), R.color.hud_cyan)

        if (handLandmarkerHelper == null) {
            val helper = HandLandmarkerHelper(context = this, listener = this)
            handLandmarkerHelper = helper
            cameraExecutor.execute {
                val ready = helper.setup()
                isModelReady = ready
                if (ready) {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            updateStatusBadge(getString(R.string.status_no_hand), R.color.hud_cyan)
                            startCamera()
                        }
                    }
                }
            }
        } else {
            startCamera()
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            if (isFinishing || isDestroyed) return@addListener
            try {
                val provider = cameraProviderFuture.get()
                cameraProvider = provider
                bindCameraUseCases(provider)
            } catch (e: Exception) {
                Log.e(TAG, "Unable to initialize CameraX", e)
                showCameraErrorFallback(e.message ?: "Unable to start camera preview.")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases(provider: ProcessCameraProvider) {
        val selector = when {
            provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA) -> {
                isFrontCamera = true
                CameraSelector.DEFAULT_FRONT_CAMERA
            }
            provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA) -> {
                isFrontCamera = false
                CameraSelector.DEFAULT_BACK_CAMERA
            }
            else -> {
                showCameraErrorFallback("No camera found on this device.")
                return
            }
        }

        val preview = Preview.Builder()
            .build()
            .also { it.setSurfaceProvider(previewView.surfaceProvider) }

        val resolutionSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(ANALYSIS_TARGET_WIDTH, ANALYSIS_TARGET_HEIGHT),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        val imageAnalysis = ImageAnalysis.Builder()
            .setResolutionSelector(resolutionSelector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            .build()

        imageAnalysis.setAnalyzer(cameraExecutor) { imageProxy ->
            val helper = handLandmarkerHelper
            if (!isHudActive || !isModelReady || helper == null) {
                imageProxy.close()
                return@setAnalyzer
            }
            helper.detectLiveStream(imageProxy, isFrontCamera)
        }

        try {
            provider.unbindAll()
            provider.bindToLifecycle(this, selector, preview, imageAnalysis)
            hideFallbackCard()
        } catch (e: Exception) {
            Log.e(TAG, "Camera use case binding failed", e)
            showCameraErrorFallback(e.message ?: "Camera binding failed.")
        }
    }

    override fun onResults(result: HandTrackingResult) {
        val now = SystemClock.uptimeMillis()
        updateFps(now)

        val evaluation = gestureDetector.evaluate(result.landmarks, result.timestampMs)
        val pendingCommand = evaluation.command
        val fpsSnapshot = currentFps

        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread

            if (pendingCommand != null) {
                handleGestureCommand(pendingCommand, evaluation.isLocked)
            }

            hudOverlayView.updateTrackingState(
                result = result,
                evaluation = evaluation,
                isFrontCamera = isFrontCamera,
                isActionsEnabled = actionsEnabled,
                lastCommand = lastCommandLabel,
                fps = fpsSnapshot
            )

            refreshStatusBadge(result.landmarks.isNotEmpty(), evaluation)
        }
    }

    private fun handleGestureCommand(command: GestureCommand, isLockedAfter: Boolean) {
        // Lock toggle always executes so user can lock/unlock at any time.
        if (command == GestureCommand.TOGGLE_LOCK) {
            lastCommandLabel = if (isLockedAfter) "LOCKED" else "UNLOCKED"
            hudOverlayView.triggerActionPulse(lastCommandLabel)
            return
        }

        if (!actionsEnabled) return

        val actionResult = when (command) {
            GestureCommand.VOLUME_UP -> actionController.volumeUp()
            GestureCommand.VOLUME_DOWN -> actionController.volumeDown()
            GestureCommand.PLAY_PAUSE -> actionController.togglePlayPause()
            GestureCommand.OPEN_APP -> actionController.launchApp(selectedApp)
            GestureCommand.TOGGLE_LOCK -> return
        }

        lastCommandLabel = actionResult.commandLabel
        hudOverlayView.triggerActionPulse(actionResult.commandLabel)
    }

    private fun refreshStatusBadge(hasHand: Boolean, evaluation: GestureEvaluation) {
        when {
            evaluation.isLocked ->
                updateStatusBadge(getString(R.string.status_locked), R.color.hud_amber)
            !actionsEnabled ->
                updateStatusBadge(getString(R.string.status_paused), R.color.hud_text_secondary)
            hasHand && evaluation.gesture == GestureType.OPEN_PALM ->
                updateStatusBadge(getString(R.string.status_ready), R.color.hud_cyan)
            hasHand ->
                updateStatusBadge(getString(R.string.status_ready), R.color.hud_green)
            else ->
                updateStatusBadge(getString(R.string.status_no_hand), R.color.hud_cyan)
        }
    }

    private fun updateStatusBadge(text: String, colorRes: Int) {
        val color = ContextCompat.getColor(this, colorRes)
        statusText.text = text
        statusText.setTextColor(color)
        statusDot.backgroundTintList = ColorStateList.valueOf(color)
    }

    private fun updateFps(nowMs: Long) {
        if (fpsWindowStartMs == 0L) {
            fpsWindowStartMs = nowMs
            fpsFrameCount = 1
            return
        }
        fpsFrameCount++
        val elapsed = nowMs - fpsWindowStartMs
        if (elapsed >= 600L) {
            currentFps = ((fpsFrameCount * 1000L) / elapsed).toInt()
            fpsFrameCount = 0
            fpsWindowStartMs = nowMs
        }
    }

    override fun onError(errorMessage: String) {
        Log.e(TAG, "HandLandmarker error: $errorMessage")
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            hudOverlayView.clearHand()
            updateStatusBadge("ERROR", R.color.hud_red)
            Toast.makeText(this, "Tracker error: $errorMessage", Toast.LENGTH_LONG).show()
        }
    }

    private fun hasCameraPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun showPermissionFallback() {
        updateStatusBadge(getString(R.string.status_no_cam), R.color.hud_red)
        fallbackTitle.setText(R.string.permission_title)
        fallbackBody.setText(R.string.permission_body)
        fallbackActionBtn.setText(R.string.permission_grant)
        fallbackActionBtn.setOnClickListener {
            requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
        fallbackSecondaryBtn.visibility = View.VISIBLE
        fallbackSecondaryBtn.setText(R.string.permission_settings)
        fallbackSecondaryBtn.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
            startActivity(intent)
        }
        fallbackCard.visibility = View.VISIBLE
    }

    private fun showCameraErrorFallback(message: String) {
        updateStatusBadge(getString(R.string.status_no_cam), R.color.hud_red)
        fallbackTitle.setText(R.string.camera_error_title)
        fallbackBody.text = message
        fallbackActionBtn.text = "Retry"
        fallbackActionBtn.setOnClickListener {
            hideFallbackCard()
            if (hasCameraPermission()) {
                initPipelineAndStartCamera()
            } else {
                requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }
        fallbackSecondaryBtn.visibility = View.GONE
        fallbackCard.visibility = View.VISIBLE
    }

    private fun hideFallbackCard() {
        fallbackCard.visibility = View.GONE
    }

    companion object {
        private const val TAG = "HandArHudMain"
        private const val PREFS_NAME = "hand_ar_hud_prefs"
        private const val KEY_ACTIONS_ENABLED = "actions_enabled"
        private const val KEY_SELECTED_APP_PKG = "selected_app_pkg"
        private const val ANALYSIS_TARGET_WIDTH = 640
        private const val ANALYSIS_TARGET_HEIGHT = 480
    }
}
