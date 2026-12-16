package com.example.fieldboardcamera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.*
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.camera.core.*
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.drawToBitmap
import org.json.JSONArray
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.round

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var cameraContainer: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var boardLayout: LinearLayout
    private lateinit var tvSiteName: TextView
    private lateinit var tvLocation: TextView
    private lateinit var tvDamageName: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvNextFile: TextView
    private lateinit var tvZoomStatus: TextView
    private lateinit var zoomButtonsContainer: LinearLayout
    private lateinit var btnProject: Button
    private lateinit var switchBoard: SwitchCompat

    private lateinit var btnRatio11: Button
    private lateinit var btnRatio34: Button
    private lateinit var btnRatio916: Button

    private lateinit var ivLastPhoto: ImageView
    private lateinit var tvLastFileName: TextView
    private var lastPhotoUri: Uri? = null

    private data class ZoomOption(
        val label: String,
        val targetZoom: Float,
        val customSelector: CameraSelector? = null
    )

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var activeSelector: CameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
    private var zoomOptions: List<ZoomOption> = emptyList()
    private var isZoomButtonsBuilt = false
    private val zoomButtonViews = mutableListOf<Button>()
    private var virtualZoom = 1.0f

    private val projectList = mutableListOf<String>()
    private var currentProject = "0000정밀안전진단"
    private var locationText = "STA. 0+0.0m"
    private var damageName = "균열 Cw 0.3㎜이상"

    private var aspectMode = 1 // 0: 1:1, 1: 3:4(4:3), 2: 9:16(16:9)
    private var resolutionMode = 0 // 0: 고화질, 1: 표준, 2: 저용량
    private var flashMode = ImageCapture.FLASH_MODE_OFF

    private var pendingDeleteCallback: (() -> Unit)? = null
    private val deleteLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == RESULT_OK) {
                pendingDeleteCallback?.invoke()
            }
            pendingDeleteCallback = null
        }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (results[Manifest.permission.CAMERA] == true) {
                startCamera(virtualZoom)
                loadLatestPhotoForCurrentProject()
            } else {
                Toast.makeText(this, "카메라 권한이 필요합니다.", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // 상단 상태바 & 하단 홈키/네비게이션 영역 침범 방지
        val rootLayout = findViewById<View>(R.id.rootLayout)
        ViewCompat.setOnApplyWindowInsetsListener(rootLayout) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }

        prefs = getSharedPreferences("FieldCameraPrefs", MODE_PRIVATE)
        loadState()

        cameraContainer = findViewById(R.id.cameraContainer)
        previewView = findViewById(R.id.previewView)
        boardLayout = findViewById(R.id.boardLayout)
        tvSiteName = findViewById(R.id.tvSiteName)
        tvLocation = findViewById(R.id.tvLocation)
        tvDamageName = findViewById(R.id.tvDamageName)
        tvDate = findViewById(R.id.tvDate)
        tvNextFile = findViewById(R.id.tvNextFile)
        tvZoomStatus = findViewById(R.id.tvZoomStatus)
        zoomButtonsContainer = findViewById(R.id.zoomButtonsContainer)
        btnProject = findViewById(R.id.btnProject)
        switchBoard = findViewById(R.id.switchBoard)

        btnRatio11 = findViewById(R.id.btnRatio11)
        btnRatio34 = findViewById(R.id.btnRatio34)
        btnRatio916 = findViewById(R.id.btnRatio916)

        ivLastPhoto = findViewById(R.id.ivLastPhoto)
        tvLastFileName = findViewById(R.id.tvLastFileName)

        switchBoard.isChecked = prefs.getBoolean("board_visible", true)
        boardLayout.visibility = if (switchBoard.isChecked) View.VISIBLE else View.GONE

        cameraContainer.outlineProvider = ViewOutlineProvider.BOUNDS
        cameraContainer.clipToOutline = true
        cameraContainer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            clampBoardPosition()
        }

        applyAspectRatioToContainer()
        updateUI()
        updateRatioButtonsUI()
        setupBoardDrag()
        setupCameraTouchAndZoom()

        switchBoard.setOnCheckedChangeListener { _, isChecked ->
            boardLayout.visibility = if (isChecked) View.VISIBLE else View.GONE
            prefs.edit().putBoolean("board_visible", isChecked).apply()
        }

        btnProject.setOnClickListener { showProjectDialog() }
        tvNextFile.setOnClickListener { showEditFilePrefixDialog() }
        findViewById<Button>(R.id.btnSettings).setOnClickListener { showSettingsDialog() }
        findViewById<Button>(R.id.btnEditBoard).setOnClickListener { showEditBoardDialog() }
        findViewById<Button>(R.id.btnCapture).setOnClickListener { takePhoto() }
        findViewById<Button>(R.id.btnAlbum).setOnClickListener { showProjectAlbumDialog() }

        btnRatio11.setOnClickListener { changeAspectMode(0) }
        btnRatio34.setOnClickListener { changeAspectMode(1) }
        btnRatio916.setOnClickListener { changeAspectMode(2) }

        findViewById<View>(R.id.lastPhotoLayout).setOnClickListener {
            val uri = lastPhotoUri
            if (uri != null) {
                showFullPhotoDialog(uri, tvLastFileName.text.toString()) {
                    loadLatestPhotoForCurrentProject()
                }
            } else {
                showProjectAlbumDialog()
            }
        }

        requestRequiredPermissions()
    }

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    private fun applyAspectRatioToContainer() {
        val params = cameraContainer.layoutParams as ConstraintLayout.LayoutParams
        val land = isLandscape()
        params.dimensionRatio = when (aspectMode) {
            0 -> "1:1"
            1 -> if (land) "4:3" else "3:4"
            else -> if (land) "16:9" else "9:16"
        }
        cameraContainer.layoutParams = params
    }

    private fun requestRequiredPermissions() {
        val perms = mutableListOf(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.READ_MEDIA_IMAGES)
        } else {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startCamera(virtualZoom)
            loadLatestPhotoForCurrentProject()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun changeAspectMode(newMode: Int) {
        if (aspectMode == newMode) return
        aspectMode = newMode
        prefs.edit().putInt("aspect_mode", aspectMode).apply()
        applyAspectRatioToContainer()
        updateRatioButtonsUI()
        startCamera(virtualZoom)
    }

    private fun updateRatioButtonsUI() {
        val land = isLandscape()
        btnRatio11.text = "1:1"
        btnRatio34.text = if (land) "4:3" else "3:4"
        btnRatio916.text = if (land) "16:9" else "9:16"

        val buttons = listOf(btnRatio11, btnRatio34, btnRatio916)
        buttons.forEachIndexed { idx, btn ->
            val color = if (idx == aspectMode) "#1565C0" else "#2C2C2C"
            btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor(color))
        }
    }

    private fun startCamera(targetZoomAfterBind: Float? = null) {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            val resStrategy = when (resolutionMode) {
                1 -> ResolutionStrategy(Size(1500, 2000), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                2 -> ResolutionStrategy(Size(900, 1200), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                else -> ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY
            }
            val aspectStrategy = if (aspectMode == 2) {
                AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
            } else {
                AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            }
            val resSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(aspectStrategy)
                .setResolutionStrategy(resStrategy)
                .build()

            val preview = Preview.Builder()
                .setResolutionSelector(resSelector)
                .build().also {
                    it.surfaceProvider = previewView.surfaceProvider
                }

            imageCapture = ImageCapture.Builder()
                .setResolutionSelector(resSelector)
                .setFlashMode(flashMode)
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()

            try {
                cameraProvider.unbindAll()
                val boundCamera = cameraProvider.bindToLifecycle(
                    this, activeSelector, preview, imageCapture
                )
                camera = boundCamera

                boundCamera.cameraInfo.zoomState.observe(this) { state ->
                    if (!isZoomButtonsBuilt && activeSelector == CameraSelector.DEFAULT_BACK_CAMERA) {
                        buildDynamicZoomButtons(cameraProvider, boundCamera.cameraInfo, state)
                        isZoomButtonsBuilt = true
                    }
                    updateZoomIndicator(state)
                }

                if (targetZoomAfterBind != null) {
                    applyZoom(targetZoomAfterBind)
                } else {
                    previewView.scaleX = 1.0f
                    previewView.scaleY = 1.0f
                    virtualZoom = 1.0f
                }
            } catch (e: Exception) {
                Toast.makeText(this, "카메라 시작 실패: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun buildDynamicZoomButtons(
        cameraProvider: ProcessCameraProvider,
        mainInfo: CameraInfo,
        state: ZoomState
    ) {
        val minZoom = state.minZoomRatio
        val maxZoom = state.maxZoomRatio
        val options = mutableListOf<ZoomOption>()

        val physicalRatios = mutableListOf<Float>()
        runCatching {
            mainInfo.physicalCameraInfos.forEach { pInfo ->
                val r = runCatching { pInfo.intrinsicZoomRatio }.getOrNull() ?: return@forEach
                if (r > 0f && r in minZoom..maxZoom) {
                    physicalRatios.add(r)
                }
            }
        }

        val wideFromPhysical = physicalRatios.filter { it < 0.92f }.minOrNull()
        if (wideFromPhysical != null) {
            options.add(ZoomOption(formatZoomLabel(wideFromPhysical), wideFromPhysical))
        } else if (minZoom < 0.92f) {
            options.add(ZoomOption(formatZoomLabel(minZoom), minZoom))
        } else {
            val separateWide = cameraProvider.availableCameraInfos.firstOrNull { info ->
                info.lensFacing == CameraSelector.LENS_FACING_BACK &&
                    (runCatching { info.intrinsicZoomRatio }.getOrNull() ?: 1f) < 0.92f
            }
            if (separateWide != null) {
                val r = runCatching { separateWide.intrinsicZoomRatio }.getOrDefault(0.6f)
                options.add(ZoomOption(formatZoomLabel(r), 1.0f, separateWide.cameraSelector))
            }
        }

        options.add(ZoomOption("1x", 1.0f))

        val hasNear2x = physicalRatios.any { abs(it - 2.0f) < 0.35f }
        if (!hasNear2x) {
            options.add(ZoomOption("2x", 2.0f))
        }

        physicalRatios
            .filter { it >= 1.5f }
            .sorted()
            .forEach { r ->
                if (options.none { abs(it.targetZoom - r) < 0.35f }) {
                    options.add(ZoomOption(formatZoomLabel(r), r))
                }
            }

        if (options.none { abs(it.targetZoom - 5.0f) < 0.8f }) {
            options.add(ZoomOption("5x", 5.0f))
        }
        if (options.none { abs(it.targetZoom - 10.0f) < 1.5f }) {
            options.add(ZoomOption("10x", 10.0f))
        }
        if (options.none { it.targetZoom >= 19.0f }) {
            options.add(ZoomOption("20x", 20.0f))
        }

        zoomOptions = options.sortedBy { if (it.customSelector != null) 0.5f else it.targetZoom }

        zoomButtonsContainer.removeAllViews()
        zoomButtonViews.clear()
        val density = resources.displayMetrics.density

        zoomOptions.forEach { option ->
            val btn = Button(this).apply {
                text = option.label
                textSize = 11f
                setTextColor(Color.WHITE)
                setPadding(0, 0, 0, 0)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2C2C2C"))
                layoutParams = LinearLayout.LayoutParams(
                    (46 * density).toInt(),
                    (30 * density).toInt()
                ).apply {
                    marginStart = (2 * density).toInt()
                    marginEnd = (2 * density).toInt()
                }
                setOnClickListener { onZoomOptionClicked(option) }
            }
            zoomButtonsContainer.addView(btn)
            zoomButtonViews.add(btn)
        }
    }

    private fun onZoomOptionClicked(option: ZoomOption) {
        val desiredSelector = option.customSelector ?: CameraSelector.DEFAULT_BACK_CAMERA
        if (desiredSelector != activeSelector) {
            activeSelector = desiredSelector
            previewView.scaleX = 1.0f
            previewView.scaleY = 1.0f
            virtualZoom = option.targetZoom
            startCamera(option.targetZoom)
        } else {
            applyZoom(option.targetZoom)
        }
    }

    private fun applyZoom(targetZoom: Float) {
        val state = camera?.cameraInfo?.zoomState?.value ?: return
        val minZ = state.minZoomRatio
        val hwMax = state.maxZoomRatio
        val maxAllowed = maxOf(20.0f, hwMax)
        val clamped = targetZoom.coerceIn(minZ, maxAllowed)
        virtualZoom = clamped
        prefs.edit().putFloat("virtual_zoom", virtualZoom).apply()

        if (clamped <= hwMax) {
            camera?.cameraControl?.setZoomRatio(clamped)
            previewView.scaleX = 1.0f
            previewView.scaleY = 1.0f
        } else {
            camera?.cameraControl?.setZoomRatio(hwMax)
            val extraScale = clamped / hwMax
            previewView.scaleX = extraScale
            previewView.scaleY = extraScale
        }
        updateZoomIndicator(state)
    }

    private fun updateZoomIndicator(state: ZoomState) {
        val hwMax = state.maxZoomRatio
        val displayMax = maxOf(20.0f, hwMax)
        val currentText = if (activeSelector != CameraSelector.DEFAULT_BACK_CAMERA) {
            val customLabel = zoomOptions.firstOrNull { it.customSelector == activeSelector }?.label ?: "광각"
            "배율: $customLabel"
        } else {
            val shownZoom = if (previewView.scaleX > 1.01f) virtualZoom else state.zoomRatio
            if (previewView.scaleX <= 1.01f) virtualZoom = state.zoomRatio
            String.format(Locale.getDefault(), "%.1fx (%.1fx~%.0fx)", shownZoom, state.minZoomRatio, displayMax)
        }
        tvZoomStatus.text = currentText

        var bestIdx = 0
        if (activeSelector == CameraSelector.DEFAULT_BACK_CAMERA && zoomOptions.isNotEmpty()) {
            var minDiff = Float.MAX_VALUE
            zoomOptions.forEachIndexed { idx, opt ->
                if (opt.customSelector == null) {
                    val diff = abs(opt.targetZoom - virtualZoom)
                    if (diff < minDiff) {
                        minDiff = diff
                        bestIdx = idx
                    }
                }
            }
        } else {
            bestIdx = zoomOptions.indexOfFirst { it.customSelector == activeSelector }.coerceAtLeast(0)
        }

        zoomButtonViews.forEachIndexed { idx, btn ->
            val color = if (idx == bestIdx) "#2E7D32" else "#2C2C2C"
            btn.backgroundTintList = ColorStateList.valueOf(Color.parseColor(color))
        }
    }

    private fun formatZoomLabel(ratio: Float): String {
        val r = round(ratio * 10f) / 10f
        return if (r % 1f == 0f) "${r.toInt()}x" else "${r}x"
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupCameraTouchAndZoom() {
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (activeSelector != CameraSelector.DEFAULT_BACK_CAMERA) return false
                applyZoom(virtualZoom * detector.scaleFactor)
                return true
            }
        })

        previewView.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (event.action == MotionEvent.ACTION_UP && !scaleDetector.isInProgress) {
                val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                val action = FocusMeteringAction.Builder(point).build()
                camera?.cameraControl?.startFocusAndMetering(action)
            }
            true
        }
    }

    private fun clampBoardPosition() {
        if (cameraContainer.width == 0 || cameraContainer.height == 0 || boardLayout.width == 0) return
        val maxX = (cameraContainer.width - boardLayout.width).toFloat().coerceAtLeast(0f)
        val maxY = (cameraContainer.height - boardLayout.height).toFloat().coerceAtLeast(0f)
        if (boardLayout.x > maxX) boardLayout.x = maxX
        if (boardLayout.y > maxY) boardLayout.y = maxY
        if (boardLayout.x < 0f) boardLayout.x = 0f
        if (boardLayout.y < 0f) boardLayout.y = 0f
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupBoardDrag() {
        var dX = 0f
        var dY = 0f
        boardLayout.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dX = view.x - event.rawX
                    dY = view.y - event.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    val maxX = (cameraContainer.width - view.width).toFloat().coerceAtLeast(0f)
                    val maxY = (cameraContainer.height - view.height).toFloat().coerceAtLeast(0f)
                    view.x = (event.rawX + dX).coerceIn(0f, maxX)
                    view.y = (event.rawY + dY).coerceIn(0f, maxY)
                }
            }
            true
        }
    }

    // --- 상태, 용역, 별도 파일명, 넘버링 관리 ---
    private fun loadState() {
        val json = prefs.getString("projects_json", null)
        projectList.clear()
        if (json != null) {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) projectList.add(arr.getString(i))
        }
        if (projectList.isEmpty()) projectList.add("0000정밀안전진단")
        currentProject = prefs.getString("current_project", projectList[0]) ?: projectList[0]
        if (!projectList.contains(currentProject)) currentProject = projectList[0]

        locationText = prefs.getString("board_location", "STA. 0+0.0m") ?: "STA. 0+0.0m"
        damageName = prefs.getString("board_damage", "균열 Cw 0.3㎜이상") ?: "균열 Cw 0.3㎜이상"
        aspectMode = prefs.getInt("aspect_mode", 1)
        resolutionMode = prefs.getInt("resolution_mode", 0)
        flashMode = prefs.getInt("flash_mode", ImageCapture.FLASH_MODE_OFF)
        virtualZoom = prefs.getFloat("virtual_zoom", 1.0f)
    }

    private fun saveProjects() {
        val arr = JSONArray()
        projectList.forEach { arr.put(it) }
        prefs.edit()
            .putString("projects_json", arr.toString())
            .putString("current_project", currentProject)
            .apply()
    }

    private fun sanitizeName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "현장사진" }

    private fun getFilePrefix(project: String): String =
        prefs.getString("prefix_$project", null)?.takeIf { it.isNotBlank() } ?: project

    private fun setFilePrefix(project: String, prefix: String) {
        val clean = prefix.trim()
        if (clean.isEmpty()) {
            prefs.edit().remove("prefix_$project").apply()
        } else {
            prefs.edit().putString("prefix_$project", clean).apply()
        }
        updateUI()
    }

    private fun getNextSeq(project: String): Int = prefs.getInt("seq_$project", 1)

    private fun setNextSeq(project: String, num: Int) {
        prefs.edit().putInt("seq_$project", num.coerceAtLeast(1)).apply()
        updateUI()
    }

    private fun updateUI() {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
        btnProject.text = "용역: $currentProject ▼"
        tvSiteName.text = currentProject
        tvLocation.text = locationText
        tvDamageName.text = damageName
        tvDate.text = today

        val prefix = sanitizeName(getFilePrefix(currentProject))
        val seqStr = String.format(Locale.getDefault(), "%03d", getNextSeq(currentProject))
        tvNextFile.text = "파일명: ${prefix}_${seqStr}.jpg ✏️"
    }

    private fun showProjectDialog() {
        val items = projectList.toTypedArray() + arrayOf("+ 새 용역 추가")
        AlertDialog.Builder(this)
            .setTitle("용역 선택 (용역별 폴더 분리)")
            .setItems(items) { _, which ->
                if (which == projectList.size) {
                    showAddProjectDialog()
                } else {
                    currentProject = projectList[which]
                    saveProjects()
                    updateUI()
                    loadLatestPhotoForCurrentProject()
                }
            }
            .show()
    }

    private fun showAddProjectDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 30, 50, 10)
        }
        val etProj = EditText(this).apply { hint = "용역명 (예: 0000정밀안전진단)" }
        val etPrefix = EditText(this).apply { hint = "저장 파일명 (비워두면 용역명과 동일)" }
        layout.addView(etProj)
        layout.addView(etPrefix)

        AlertDialog.Builder(this)
            .setTitle("새 용역 추가")
            .setView(layout)
            .setPositiveButton("추가") { _, _ ->
                val name = etProj.text.toString().trim()
                if (name.isNotEmpty()) {
                    if (!projectList.contains(name)) projectList.add(name)
                    currentProject = name
                    val prefix = etPrefix.text.toString().trim()
                    if (prefix.isNotEmpty()) setFilePrefix(name, prefix)
                    saveProjects()
                    updateUI()
                    loadLatestPhotoForCurrentProject()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showEditFilePrefixDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 30, 50, 10)
        }
        val tvGuide = TextView(this).apply {
            text = "현재 용역: $currentProject\n저장 시 [파일명_001.jpg] 형태로 저장됩니다."
            textSize = 12f
            setPadding(0, 0, 0, 16)
        }
        val etPrefix = EditText(this).apply {
            hint = "파일명 입력"
            setText(getFilePrefix(currentProject))
        }
        val etNum = EditText(this).apply {
            hint = "다음 시작 번호"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(getNextSeq(currentProject).toString())
        }
        layout.addView(tvGuide)
        layout.addView(etPrefix)
        layout.addView(etNum)

        AlertDialog.Builder(this)
            .setTitle("파일명 및 번호 지정")
            .setView(layout)
            .setPositiveButton("적용") { _, _ ->
                setFilePrefix(currentProject, etPrefix.text.toString())
                val num = etNum.text.toString().toIntOrNull() ?: getNextSeq(currentProject)
                setNextSeq(currentProject, num)
            }
            .setNeutralButton("1번으로 초기화") { _, _ ->
                setFilePrefix(currentProject, etPrefix.text.toString())
                setNextSeq(currentProject, 1)
                Toast.makeText(this, "001번으로 초기화되었습니다.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showEditBoardDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 30, 50, 10)
        }
        val tvLocLabel = TextView(this).apply { text = "위치"; textSize = 12f }
        val etLoc = EditText(this).apply { hint = "예: STA. 0+0.0m"; setText(locationText) }
        val tvDmgLabel = TextView(this).apply { text = "손상명"; textSize = 12f; setPadding(0, 16, 0, 0) }
        val etDmg = EditText(this).apply { hint = "예: 균열 Cw 0.3㎜이상"; setText(damageName) }

        layout.addView(tvLocLabel)
        layout.addView(etLoc)
        layout.addView(tvDmgLabel)
        layout.addView(etDmg)

        AlertDialog.Builder(this)
            .setTitle("보드판 내용 수정 ($currentProject)")
            .setView(layout)
            .setPositiveButton("적용") { _, _ ->
                locationText = etLoc.text.toString()
                damageName = etDmg.text.toString()
                prefs.edit()
                    .putString("board_location", locationText)
                    .putString("board_damage", damageName)
                    .apply()
                updateUI()
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showSettingsDialog() {
        val resLabels = arrayOf("고화질 (최대)", "표준 (2000px)", "저용량 (보고서용)")
        val flashLabels = arrayOf("플래시 끄기", "플래시 자동", "플래시 켜기")
        val flashIndex = when (flashMode) {
            ImageCapture.FLASH_MODE_AUTO -> 1
            ImageCapture.FLASH_MODE_ON -> 2
            else -> 0
        }

        val options = arrayOf(
            "화질 설정 (현재: ${resLabels[resolutionMode]})",
            "플래시 설정 (현재: ${flashLabels[flashIndex]})",
            "저장 파일명 변경 (현재: ${getFilePrefix(currentProject)})",
            "사진 번호 1번으로 초기화 (현재: ${getNextSeq(currentProject)}번)",
            "사진 시작 번호 직접 지정"
        )

        AlertDialog.Builder(this)
            .setTitle("카메라 및 파일 설정")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> AlertDialog.Builder(this)
                        .setTitle("화질 설정")
                        .setSingleChoiceItems(resLabels, resolutionMode) { d, idx ->
                            resolutionMode = idx
                            prefs.edit().putInt("resolution_mode", resolutionMode).apply()
                            startCamera(virtualZoom)
                            d.dismiss()
                        }.show()
                    1 -> AlertDialog.Builder(this)
                        .setTitle("플래시 설정")
                        .setSingleChoiceItems(flashLabels, flashIndex) { d, idx ->
                            flashMode = when (idx) {
                                1 -> ImageCapture.FLASH_MODE_AUTO
                                2 -> ImageCapture.FLASH_MODE_ON
                                else -> ImageCapture.FLASH_MODE_OFF
                            }
                            prefs.edit().putInt("flash_mode", flashMode).apply()
                            imageCapture?.flashMode = flashMode
                            d.dismiss()
                        }.show()
                    2 -> showEditFilePrefixDialog()
                    3 -> AlertDialog.Builder(this)
                        .setTitle("번호 초기화")
                        .setMessage("'$currentProject'의 다음 사진 번호를 001번으로 초기화할까요?")
                        .setPositiveButton("초기화") { _, _ ->
                            setNextSeq(currentProject, 1)
                            Toast.makeText(this, "001번으로 초기화되었습니다.", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("취소", null)
                        .show()
                    4 -> {
                        val etNum = EditText(this).apply {
                            inputType = InputType.TYPE_CLASS_NUMBER
                            setText(getNextSeq(currentProject).toString())
                        }
                        AlertDialog.Builder(this)
                            .setTitle("시작 번호 지정")
                            .setView(etNum)
                            .setPositiveButton("적용") { _, _ ->
                                val num = etNum.text.toString().toIntOrNull() ?: 1
                                setNextSeq(currentProject, num)
                            }
                            .setNegativeButton("취소", null)
                            .show()
                    }
                }
            }
            .show()
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        updateUI()

        val includeBoard = switchBoard.isChecked
        val projectSnapshot = currentProject
        val prefixSnapshot = getFilePrefix(projectSnapshot)
        val seqSnapshot = getNextSeq(projectSnapshot)
        val extraDigitalScale = previewView.scaleX.coerceAtLeast(1.0f)

        val containerW = cameraContainer.width.coerceAtLeast(1)
        val containerH = cameraContainer.height.coerceAtLeast(1)
        val boardBmpSnapshot = if (includeBoard) boardLayout.drawToBitmap() else null
        val boardX = boardLayout.x
        val boardY = boardLayout.y
        val boardW = boardLayout.width
        val boardH = boardLayout.height

        capture.takePicture(
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(imageProxy: ImageProxy) {
                    val rawBitmap = imageProxy.toBitmap()
                    val rotation = imageProxy.imageInfo.rotationDegrees.toFloat()
                    imageProxy.close()

                    val rotated = if (rotation != 0f) {
                        val matrix = Matrix().apply { postRotate(rotation) }
                        Bitmap.createBitmap(rawBitmap, 0, 0, rawBitmap.width, rawBitmap.height, matrix, true)
                    } else rawBitmap

                    val targetRatio = containerW.toFloat() / containerH.toFloat()
                    val imgRatio = rotated.width.toFloat() / rotated.height.toFloat()
                    var baseW = rotated.width
                    var baseH = rotated.height
                    if (imgRatio > targetRatio) {
                        baseW = (rotated.height * targetRatio).toInt().coerceAtLeast(1)
                    } else {
                        baseH = (rotated.width / targetRatio).toInt().coerceAtLeast(1)
                    }

                    val finalCropW = (baseW / extraDigitalScale).toInt().coerceIn(1, rotated.width)
                    val finalCropH = (baseH / extraDigitalScale).toInt().coerceIn(1, rotated.height)
                    val cropX = ((rotated.width - finalCropW) / 2).coerceAtLeast(0)
                    val cropY = ((rotated.height - finalCropH) / 2).coerceAtLeast(0)

                    val cropped = Bitmap.createBitmap(rotated, cropX, cropY, finalCropW, finalCropH)
                    val finalBitmap = cropped.copy(Bitmap.Config.ARGB_8888, true)

                    if (boardBmpSnapshot != null) {
                        val canvas = Canvas(finalBitmap)
                        val scaleX = finalBitmap.width.toFloat() / containerW.toFloat()
                        val scaleY = finalBitmap.height.toFloat() / containerH.toFloat()
                        val left = boardX * scaleX
                        val top = boardY * scaleY
                        val dstRect = RectF(
                            left, top,
                            left + boardW * scaleX,
                            top + boardH * scaleY
                        )
                        canvas.drawBitmap(boardBmpSnapshot, null, dstRect, null)
                    }

                    setNextSeq(projectSnapshot, seqSnapshot + 1)
                    ioExecutor.execute {
                        saveToGallery(finalBitmap, projectSnapshot, prefixSnapshot, seqSnapshot)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, "촬영 오류: ${exception.message}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    private fun saveToGallery(bitmap: Bitmap, project: String, prefix: String, seq: Int) {
        val safeProj = sanitizeName(project)
        val safePrefix = sanitizeName(prefix)
        val seqStr = String.format(Locale.getDefault(), "%03d", seq)
        val fileName = "${safePrefix}_${seqStr}.jpg"
        val subFolder = "현장카메라/$safeProj"

        var savedUri: Uri? = null
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$subFolder")
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                uri?.let {
                    contentResolver.openOutputStream(it)?.use { out ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                    }
                    savedUri = it
                }
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), subFolder)
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, fileName)
                FileOutputStream(outFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                }
                MediaScannerConnection.scanFile(this, arrayOf(outFile.absolutePath), arrayOf("image/jpeg"), null)
                savedUri = Uri.fromFile(outFile)
            }

            val previewThumb = Bitmap.createScaledBitmap(
                bitmap, 240, (240f * bitmap.height / bitmap.width).toInt().coerceAtLeast(1), true
            )
            runOnUiThread {
                lastPhotoUri = savedUri
                ivLastPhoto.setImageBitmap(previewThumb)
                tvLastFileName.text = fileName
                Toast.makeText(this, "저장 완료: $fileName", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            runOnUiThread {
                Toast.makeText(this, "저장 실패: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private data class PhotoItem(val name: String, val uri: Uri)

    private fun queryPhotosForProject(project: String): List<PhotoItem> {
        val safeProj = sanitizeName(project)
        val list = mutableListOf<PhotoItem>()
        val projection = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        } else {
            "${MediaStore.Images.Media.DATA} LIKE ?"
        }
        val selectionArgs = arrayOf("%현장카메라/$safeProj%")

        runCatching {
            contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection, selection, selectionArgs,
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol)
                    val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
                    list.add(PhotoItem(name, uri))
                }
            }
        }
        return list
    }

    private fun loadLatestPhotoForCurrentProject() {
        ioExecutor.execute {
            val photos = queryPhotosForProject(currentProject)
            if (photos.isEmpty()) {
                runOnUiThread {
                    lastPhotoUri = null
                    ivLastPhoto.setImageBitmap(null)
                    tvLastFileName.text = "사진 없음"
                }
            } else {
                val latest = photos.first()
                val thumb = loadThumbnailSafe(latest.uri)
                runOnUiThread {
                    lastPhotoUri = latest.uri
                    ivLastPhoto.setImageBitmap(thumb)
                    tvLastFileName.text = latest.name
                }
            }
        }
    }

    private fun loadThumbnailSafe(uri: Uri): Bitmap? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                contentResolver.loadThumbnail(uri, Size(240, 240), null)
            } else {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = 6 }
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            }
        }.getOrNull()
    }

    // --- 용역별 사진 앨범: 보기, 일괄 선택, 내보내기(공유/ZIP), 삭제 ---
    private fun showProjectAlbumDialog() {
        val density = resources.displayMetrics.density
        var selectedProject = currentProject
        var currentPhotos = listOf<PhotoItem>()
        var isSelectMode = false
        val selectedUris = linkedSetOf<Uri>()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * density).toInt(), (8 * density).toInt(), (12 * density).toInt(), (8 * density).toInt())
        }

        // 상단: 용역 선택 + 선택모드 / 전체선택
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val spinner = Spinner(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, projectList)
            setSelection(projectList.indexOf(currentProject).coerceAtLeast(0))
        }
        val btnSelectMode = Button(this).apply {
            text = "선택 정리"
            textSize = 11f
        }
        val btnSelectAll = Button(this).apply {
            text = "전체선택"
            textSize = 11f
            visibility = View.GONE
        }
        topRow.addView(spinner)
        topRow.addView(btnSelectMode)
        topRow.addView(btnSelectAll)

        val tvEmpty = TextView(this).apply {
            text = "저장된 사진이 없습니다."
            gravity = Gravity.CENTER
            setPadding(0, (40 * density).toInt(), 0, (40 * density).toInt())
            visibility = View.GONE
        }

        val gridView = GridView(this).apply {
            numColumns = 3
            horizontalSpacing = (6 * density).toInt()
            verticalSpacing = (8 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (300 * density).toInt()
            )
        }

        // 선택 모드 하단 액션 바 (내보내기 / ZIP / 삭제)
        val actionBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, (6 * density).toInt(), 0, 0)
        }
        val btnShareSelected = Button(this).apply {
            text = "공유"
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnZipSelected = Button(this).apply {
            text = "ZIP 내보내기"
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f)
        }
        val btnDeleteSelected = Button(this).apply {
            text = "삭제"
            textSize = 11f
            setTextColor(Color.RED)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        actionBar.addView(btnShareSelected)
        actionBar.addView(btnZipSelected)
        actionBar.addView(btnDeleteSelected)

        container.addView(topRow)
        container.addView(tvEmpty)
        container.addView(gridView)
        container.addView(actionBar)

        val dialog = AlertDialog.Builder(this)
            .setTitle("용역별 사진 앨범")
            .setView(container)
            .setPositiveButton("닫기", null)
            .create()

        var adapterRef: BaseAdapter? = null

        fun updateActionButtons() {
            val count = selectedUris.size
            btnShareSelected.text = "공유($count)"
            btnZipSelected.text = "ZIP($count)"
            btnDeleteSelected.text = "삭제($count)"
        }

        fun refreshGrid(projectName: String) {
            selectedProject = projectName
            selectedUris.clear()
            updateActionButtons()

            ioExecutor.execute {
                val photos = queryPhotosForProject(projectName)
                currentPhotos = photos
                runOnUiThread {
                    dialog.setTitle("$projectName (${photos.size}장)")
                    if (photos.isEmpty()) {
                        gridView.visibility = View.GONE
                        tvEmpty.visibility = View.VISIBLE
                    } else {
                        tvEmpty.visibility = View.GONE
                        gridView.visibility = View.VISIBLE
                        adapterRef = object : BaseAdapter() {
                            override fun getCount() = currentPhotos.size
                            override fun getItem(position: Int) = currentPhotos[position]
                            override fun getItemId(position: Int) = position.toLong()
                            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                                val item = currentPhotos[position]
                                val isChecked = selectedUris.contains(item.uri)

                                val cell = LinearLayout(this@MainActivity).apply {
                                    orientation = LinearLayout.VERTICAL
                                    gravity = Gravity.CENTER
                                    setPadding((3 * density).toInt(), (3 * density).toInt(), (3 * density).toInt(), (3 * density).toInt())
                                    setBackgroundColor(if (isChecked) Color.parseColor("#4CAF50") else Color.TRANSPARENT)
                                }
                                val img = ImageView(this@MainActivity).apply {
                                    layoutParams = LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        (90 * density).toInt()
                                    )
                                    scaleType = ImageView.ScaleType.CENTER_CROP
                                    setBackgroundColor(Color.parseColor("#DDDDDD"))
                                }
                                val label = TextView(this@MainActivity).apply {
                                    text = (if (isChecked) "✓ " else "") + item.name
                                    textSize = 10f
                                    maxLines = 1
                                    gravity = Gravity.CENTER
                                }
                                cell.addView(img)
                                cell.addView(label)

                                ioExecutor.execute {
                                    val thumb = loadThumbnailSafe(item.uri)
                                    runOnUiThread { img.setImageBitmap(thumb) }
                                }
                                return cell
                            }
                        }
                        gridView.adapter = adapterRef
                        gridView.setOnItemClickListener { _, _, pos, _ ->
                            val item = currentPhotos[pos]
                            if (isSelectMode) {
                                if (selectedUris.contains(item.uri)) selectedUris.remove(item.uri)
                                else selectedUris.add(item.uri)
                                updateActionButtons()
                                adapterRef?.notifyDataSetChanged()
                            } else {
                                showFullPhotoDialog(item.uri, item.name) {
                                    refreshGrid(selectedProject)
                                    loadLatestPhotoForCurrentProject()
                                }
                            }
                        }
                    }
                }
            }
        }

        btnSelectMode.setOnClickListener {
            isSelectMode = !isSelectMode
            btnSelectMode.text = if (isSelectMode) "완료" else "선택 정리"
            btnSelectAll.visibility = if (isSelectMode) View.VISIBLE else View.GONE
            actionBar.visibility = if (isSelectMode) View.VISIBLE else View.GONE
            if (!isSelectMode) selectedUris.clear()
            updateActionButtons()
            adapterRef?.notifyDataSetChanged()
        }

        btnSelectAll.setOnClickListener {
            if (selectedUris.size == currentPhotos.size) {
                selectedUris.clear()
                btnSelectAll.text = "전체선택"
            } else {
                selectedUris.clear()
                currentPhotos.forEach { selectedUris.add(it.uri) }
                btnSelectAll.text = "전체해제"
            }
            updateActionButtons()
            adapterRef?.notifyDataSetChanged()
        }

        btnShareSelected.setOnClickListener {
            if (selectedUris.isEmpty()) {
                Toast.makeText(this, "내보낼 사진을 선택하세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            shareMultiplePhotos(ArrayList(selectedUris))
        }

        btnZipSelected.setOnClickListener {
            if (selectedUris.isEmpty()) {
                Toast.makeText(this, "ZIP으로 묶을 사진을 선택하세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val selectedItems = currentPhotos.filter { selectedUris.contains(it.uri) }
            exportPhotosAsZip(selectedProject, selectedItems)
        }

        btnDeleteSelected.setOnClickListener {
            if (selectedUris.isEmpty()) {
                Toast.makeText(this, "삭제할 사진을 선택하세요.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val targets = selectedUris.toList()
            AlertDialog.Builder(this)
                .setTitle("선택 사진 삭제")
                .setMessage("선택한 ${targets.size}장의 사진을 기기에서 완전히 삭제할까요?")
                .setPositiveButton("삭제") { _, _ ->
                    ioExecutor.execute {
                        deletePhotos(targets) {
                            Toast.makeText(this, "삭제 완료", Toast.LENGTH_SHORT).show()
                            refreshGrid(selectedProject)
                            loadLatestPhotoForCurrentProject()
                        }
                    }
                }
                .setNegativeButton("취소", null)
                .show()
        }

        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                refreshGrid(projectList[position])
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        dialog.show()
    }

    private fun shareMultiplePhotos(uris: ArrayList<Uri>) {
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uris[0])
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/jpeg"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(intent, "사진 내보내기 (${uris.size}장)"))
    }

    private fun exportPhotosAsZip(projectName: String, items: List<PhotoItem>) {
        Toast.makeText(this, "ZIP 파일 생성 중...", Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            val safeProj = sanitizeName(projectName)
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
            val zipName = "${safeProj}_${stamp}.zip"
            var zipUri: Uri? = null

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, zipName)
                        put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                    }
                    zipUri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    zipUri?.let { uri ->
                        contentResolver.openOutputStream(uri)?.use { os ->
                            ZipOutputStream(BufferedOutputStream(os)).use { zos ->
                                items.forEach { item ->
                                    contentResolver.openInputStream(item.uri)?.use { input ->
                                        zos.putNextEntry(ZipEntry(item.name))
                                        input.copyTo(zos)
                                        zos.closeEntry()
                                    }
                                }
                            }
                        }
                    }
                } else {
                    val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    if (!dlDir.exists()) dlDir.mkdirs()
                    val zipFile = File(dlDir, zipName)
                    ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
                        items.forEach { item ->
                            contentResolver.openInputStream(item.uri)?.use { input ->
                                zos.putNextEntry(ZipEntry(item.name))
                                input.copyTo(zos)
                                zos.closeEntry()
                            }
                        }
                    }
                    zipUri = Uri.fromFile(zipFile)
                }

                runOnUiThread {
                    Toast.makeText(this, "다운로드 폴더에 저장됨: $zipName", Toast.LENGTH_LONG).show()
                    zipUri?.let {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = "application/zip"
                            putExtra(Intent.EXTRA_STREAM, it)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(share, "ZIP 파일 내보내기"))
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "ZIP 생성 실패: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun deletePhotos(uris: List<Uri>, onDone: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val remaining = mutableListOf<Uri>()
            uris.forEach { uri ->
                try {
                    val deleted = contentResolver.delete(uri, null, null)
                    if (deleted == 0) remaining.add(uri)
                } catch (_: SecurityException) {
                    remaining.add(uri)
                }
            }
            if (remaining.isEmpty()) {
                runOnUiThread { onDone() }
            } else {
                pendingDeleteCallback = onDone
                val pi = MediaStore.createDeleteRequest(contentResolver, remaining)
                runOnUiThread {
                    deleteLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                }
            }
        } else {
            uris.forEach { uri ->
                runCatching { contentResolver.delete(uri, null, null) }
            }
            runOnUiThread { onDone() }
        }
    }

    private fun showFullPhotoDialog(uri: Uri, fileName: String, onDeleted: () -> Unit) {
        val iv = ImageView(this).apply {
            adjustViewBounds = true
            setPadding(16, 16, 16, 16)
            setImageURI(uri)
        }
        AlertDialog.Builder(this)
            .setTitle(fileName)
            .setView(iv)
            .setNeutralButton("내보내기") { _, _ ->
                shareMultiplePhotos(arrayListOf(uri))
            }
            .setNegativeButton("삭제") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("사진 삭제")
                    .setMessage("'$fileName'을(를) 삭제할까요?")
                    .setPositiveButton("삭제") { _, _ ->
                        ioExecutor.execute {
                            deletePhotos(listOf(uri)) {
                                Toast.makeText(this, "삭제되었습니다.", Toast.LENGTH_SHORT).show()
                                onDeleted()
                            }
                        }
                    }
                    .setNegativeButton("취소", null)
                    .show()
            }
            .setPositiveButton("닫기", null)
            .show()
    }
}
