package com.example.fieldboardcamera

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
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
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.*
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
import androidx.core.content.ContextCompat
import androidx.core.view.drawToBitmap
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.round

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var cameraContainer: FrameLayout
    private lateinit var previewView: PreviewView
    private lateinit var boardLayout: LinearLayout
    private lateinit var tvSiteName: TextView
    private lateinit var tvWorkType: TextView
    private lateinit var tvLocation: TextView
    private lateinit var tvDate: TextView
    private lateinit var tvNextFile: TextView
    private lateinit var tvZoomStatus: TextView
    private lateinit var zoomButtonsContainer: LinearLayout
    private lateinit var btnProject: Button
    private lateinit var switchBoard: SwitchCompat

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

    private val projectList = mutableListOf<String>()
    private var currentProject = "기본현장"
    private var workType = "현장 점검"
    private var location = "1층 로비"

    private var resolutionMode = 0 // 0: 고화질, 1: 표준, 2: 저용량
    private var flashMode = ImageCapture.FLASH_MODE_OFF

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (results[Manifest.permission.CAMERA] == true) {
                startCamera()
            } else {
                Toast.makeText(this, "카메라 권한이 필요합니다.", Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = getSharedPreferences("FieldCameraPrefs", MODE_PRIVATE)
        loadProjects()

        cameraContainer = findViewById(R.id.cameraContainer)
        previewView = findViewById(R.id.previewView)
        boardLayout = findViewById(R.id.boardLayout)
        tvSiteName = findViewById(R.id.tvSiteName)
        tvWorkType = findViewById(R.id.tvWorkType)
        tvLocation = findViewById(R.id.tvLocation)
        tvDate = findViewById(R.id.tvDate)
        tvNextFile = findViewById(R.id.tvNextFile)
        tvZoomStatus = findViewById(R.id.tvZoomStatus)
        zoomButtonsContainer = findViewById(R.id.zoomButtonsContainer)
        btnProject = findViewById(R.id.btnProject)
        switchBoard = findViewById(R.id.switchBoard)

        updateUI()
        setupBoardDrag()
        setupCameraTouchAndZoom()

        switchBoard.setOnCheckedChangeListener { _, isChecked ->
            boardLayout.visibility = if (isChecked) View.VISIBLE else View.GONE
        }

        btnProject.setOnClickListener { showProjectDialog() }
        findViewById<Button>(R.id.btnSettings).setOnClickListener { showSettingsDialog() }
        findViewById<Button>(R.id.btnEditBoard).setOnClickListener { showEditBoardDialog() }
        findViewById<Button>(R.id.btnCapture).setOnClickListener { takePhoto() }
        findViewById<Button>(R.id.btnAlbum).setOnClickListener { showProjectAlbumDialog() }

        requestRequiredPermissions()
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
        if (missing.isEmpty()) startCamera()
        else permissionLauncher.launch(missing.toTypedArray())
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
            val resSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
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

                if (targetZoomAfterBind != null) {
                    boundCamera.cameraControl.setZoomRatio(targetZoomAfterBind)
                }

                boundCamera.cameraInfo.zoomState.observe(this) { state ->
                    if (!isZoomButtonsBuilt && activeSelector == CameraSelector.DEFAULT_BACK_CAMERA) {
                        buildDynamicZoomButtons(cameraProvider, boundCamera.cameraInfo, state)
                        isZoomButtonsBuilt = true
                    }
                    updateZoomIndicator(state)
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
        if (maxZoom >= 2.0f && !hasNear2x) {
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

        if (maxZoom >= 4.0f && options.none { it.targetZoom >= 3.5f }) {
            val stop = minOf(5.0f, floor(maxZoom))
            options.add(ZoomOption(formatZoomLabel(stop), stop))
        }
        if (maxZoom >= 10.0f && options.none { it.targetZoom >= 8.0f }) {
            options.add(ZoomOption("10x", 10.0f))
        }

        zoomOptions = options.sortedBy { if (it.customSelector != null) 0.5f else it.targetZoom }

        zoomButtonsContainer.removeAllViews()
        zoomButtonViews.clear()
        val density = resources.displayMetrics.density

        zoomOptions.forEach { option ->
            val btn = Button(this).apply {
                text = option.label
                textSize = 12f
                setTextColor(Color.WHITE)
                setPadding(0, 0, 0, 0)
                backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2C2C2C"))
                layoutParams = LinearLayout.LayoutParams(
                    (54 * density).toInt(),
                    (36 * density).toInt()
                ).apply {
                    marginStart = (4 * density).toInt()
                    marginEnd = (4 * density).toInt()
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
            startCamera(option.targetZoom)
        } else {
            val state = camera?.cameraInfo?.zoomState?.value ?: return
            val clamped = option.targetZoom.coerceIn(state.minZoomRatio, state.maxZoomRatio)
            camera?.cameraControl?.setZoomRatio(clamped)
        }
    }

    private fun updateZoomIndicator(state: ZoomState) {
        val currentText = if (activeSelector != CameraSelector.DEFAULT_BACK_CAMERA) {
            val customLabel = zoomOptions.firstOrNull { it.customSelector == activeSelector }?.label ?: "광각"
            "현재: $customLabel"
        } else {
            String.format(Locale.getDefault(), "현재 %.1fx (%.1fx~%.0fx)", state.zoomRatio, state.minZoomRatio, state.maxZoomRatio)
        }
        tvZoomStatus.text = currentText

        var bestIdx = 0
        if (activeSelector == CameraSelector.DEFAULT_BACK_CAMERA && zoomOptions.isNotEmpty()) {
            var minDiff = Float.MAX_VALUE
            zoomOptions.forEachIndexed { idx, opt ->
                if (opt.customSelector == null) {
                    val diff = abs(opt.targetZoom - state.zoomRatio)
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
                val state = camera?.cameraInfo?.zoomState?.value ?: return false
                val nextZoom = (state.zoomRatio * detector.scaleFactor).coerceIn(state.minZoomRatio, state.maxZoomRatio)
                camera?.cameraControl?.setZoomRatio(nextZoom)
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

    private fun loadProjects() {
        val json = prefs.getString("projects_json", null)
        projectList.clear()
        if (json != null) {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) projectList.add(arr.getString(i))
        }
        if (projectList.isEmpty()) projectList.add("기본현장")
        currentProject = prefs.getString("current_project", projectList[0]) ?: projectList[0]
        if (!projectList.contains(currentProject)) currentProject = projectList[0]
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

    private fun getNextSeq(project: String): Int = prefs.getInt("seq_$project", 1)

    private fun setNextSeq(project: String, num: Int) {
        prefs.edit().putInt("seq_$project", num.coerceAtLeast(1)).apply()
        updateUI()
    }

    private fun updateUI() {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        btnProject.text = "용역: $currentProject ▼"
        tvSiteName.text = "용역: $currentProject"
        tvWorkType.text = "공종: $workType"
        tvLocation.text = "위치: $location"
        tvDate.text = "일시: $now"

        val seqStr = String.format(Locale.getDefault(), "%03d", getNextSeq(currentProject))
        tvNextFile.text = "저장 예정: ${sanitizeName(currentProject)}_${seqStr}.jpg"
    }

    private fun showProjectDialog() {
        val items = projectList.toTypedArray() + arrayOf("+ 새 용역 추가")
        AlertDialog.Builder(this)
            .setTitle("용역 선택")
            .setItems(items) { _, which ->
                if (which == projectList.size) {
                    showAddProjectDialog()
                } else {
                    currentProject = projectList[which]
                    saveProjects()
                    updateUI()
                }
            }
            .show()
    }

    private fun showAddProjectDialog() {
        val et = EditText(this).apply { hint = "예: A빌딩 안전진단" }
        AlertDialog.Builder(this)
            .setTitle("새 용역 추가")
            .setView(et)
            .setPositiveButton("추가") { _, _ ->
                val name = et.text.toString().trim()
                if (name.isNotEmpty()) {
                    if (!projectList.contains(name)) projectList.add(name)
                    currentProject = name
                    saveProjects()
                    updateUI()
                }
            }
            .setNegativeButton("취소", null)
            .show()
    }

    private fun showEditBoardDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(50, 30, 50, 10)
        }
        val etWork = EditText(this).apply { hint = "공종"; setText(workType) }
        val etLoc = EditText(this).apply { hint = "위치"; setText(location) }
        layout.addView(etWork)
        layout.addView(etLoc)

        AlertDialog.Builder(this)
            .setTitle("보드판 내용 수정 ($currentProject)")
            .setView(layout)
            .setPositiveButton("적용") { _, _ ->
                workType = etWork.text.toString()
                location = etLoc.text.toString()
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
            "해상도 변경 (현재: ${resLabels[resolutionMode]})",
            "플래시 설정 (현재: ${flashLabels[flashIndex]})",
            "사진 번호 1번으로 초기화 (현재: ${getNextSeq(currentProject)}번)",
            "사진 시작 번호 직접 지정"
        )

        AlertDialog.Builder(this)
            .setTitle("카메라 및 번호 설정")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> AlertDialog.Builder(this)
                        .setTitle("해상도 선택")
                        .setSingleChoiceItems(resLabels, resolutionMode) { d, idx ->
                            resolutionMode = idx
                            startCamera()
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
                            imageCapture?.flashMode = flashMode
                            d.dismiss()
                        }.show()
                    2 -> AlertDialog.Builder(this)
                        .setTitle("번호 초기화")
                        .setMessage("'$currentProject'의 다음 사진 번호를 001번으로 초기화할까요?")
                        .setPositiveButton("초기화") { _, _ ->
                            setNextSeq(currentProject, 1)
                            Toast.makeText(this, "001번으로 초기화되었습니다.", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("취소", null)
                        .show()
                    3 -> {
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
        val seqSnapshot = getNextSeq(projectSnapshot)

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

                    val finalBitmap = rotated.copy(Bitmap.Config.ARGB_8888, true)

                    if (includeBoard) {
                        val canvas = Canvas(finalBitmap)
                        val boardBitmap = boardLayout.drawToBitmap()
                        val scaleX = finalBitmap.width.toFloat() / cameraContainer.width.toFloat()
                        val scaleY = finalBitmap.height.toFloat() / cameraContainer.height.toFloat()
                        val left = boardLayout.x * scaleX
                        val top = boardLayout.y * scaleY
                        val dstRect = RectF(
                            left, top,
                            left + boardLayout.width * scaleX,
                            top + boardLayout.height * scaleY
                        )
                        canvas.drawBitmap(boardBitmap, null, dstRect, null)
                    }

                    setNextSeq(projectSnapshot, seqSnapshot + 1)
                    ioExecutor.execute { saveToGallery(finalBitmap, projectSnapshot, seqSnapshot) }
                }

                override fun onError(exception: ImageCaptureException) {
                    Toast.makeText(this@MainActivity, "촬영 오류: ${exception.message}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    private fun saveToGallery(bitmap: Bitmap, project: String, seq: Int) {
        val safeProj = sanitizeName(project)
        val seqStr = String.format(Locale.getDefault(), "%03d", seq)
        val fileName = "${safeProj}_${seqStr}.jpg"
        val subFolder = "현장카메라/$safeProj"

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
                }
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), subFolder)
                if (!dir.exists()) dir.mkdirs()
                val outFile = File(dir, fileName)
                FileOutputStream(outFile).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                }
                MediaScannerConnection.scanFile(this, arrayOf(outFile.absolutePath), arrayOf("image/jpeg"), null)
            }
            runOnUiThread {
                Toast.makeText(this, "저장 완료: $fileName", Toast.LENGTH_SHORT).show()
            }
        } catch (e: Exception) {
            runOnUiThread {
                Toast.makeText(this, "저장 실패: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showProjectAlbumDialog() {
        val safeProj = sanitizeName(currentProject)
        val names = mutableListOf<String>()
        val uris = mutableListOf<Uri>()

        val projection = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME)
        val selection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?"
        } else {
            "${MediaStore.Images.Media.DATA} LIKE ?"
        }
        val selectionArgs = arrayOf("%현장카메라/$safeProj%")

        contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection, selection, selectionArgs,
            "${MediaStore.Images.Media.DATE_ADDED} DESC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                names.add(cursor.getString(nameCol))
                uris.add(Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString()))
            }
        }

        if (names.isEmpty()) {
            Toast.makeText(this, "'$currentProject'에 저장된 사진이 없습니다.", Toast.LENGTH_SHORT).show()
            return
        }

        AlertDialog.Builder(this)
            .setTitle("$currentProject 사진 (${names.size}장)")
            .setItems(names.toTypedArray()) { _, which ->
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uris[which], "image/*")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(intent)
            }
            .setPositiveButton("닫기", null)
            .show()
    }
}
