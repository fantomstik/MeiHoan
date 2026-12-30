package com.meihoan.editor

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.meihoan.editor.ai.GeminiImageClient
import com.meihoan.editor.databinding.ActivityMainBinding
import com.meihoan.editor.engine.BlushStyle
import com.meihoan.editor.engine.BodyAdjustments
import com.meihoan.editor.engine.BodyPreset
import com.meihoan.editor.engine.BodyReshapeEngine
import com.meihoan.editor.engine.DecorStyle
import com.meihoan.editor.engine.DetectedPerson
import com.meihoan.editor.engine.FaceAdjustments
import com.meihoan.editor.engine.FaceBeautyEngine
import com.meihoan.editor.engine.InpaintEngine
import com.meihoan.editor.engine.LipFinish
import com.meihoan.editor.engine.MakeupConfig
import com.meihoan.editor.engine.MakeupEngine
import com.meihoan.editor.engine.MakeupStylePreset
import com.meihoan.editor.engine.ManualBrushMode
import com.meihoan.editor.engine.PersonDetector
import com.meihoan.editor.engine.SkinAdjustments
import com.meihoan.editor.ui.PhotoEditorView
import com.meihoan.editor.util.ImageUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var secondaryToolsScroll: HorizontalScrollView
    private lateinit var secondaryToolsContainer: LinearLayout

    private var originalBitmap: Bitmap? = null
    private var currentBitmap: Bitmap? = null
    private var workingBaseBitmap: Bitmap? = null

    private var personMask: FloatArray? = null
    private var detectedPeople: List<DetectedPerson> = emptyList()
    private val selectedPersonIds = linkedSetOf<Int>()
    private var backgroundLockEnabled = true

    private val undoStack = ArrayDeque<Bitmap>()
    private val redoStack = ArrayDeque<Bitmap>()
    private val maxHistory = 14

    private enum class MainTab { BODY, FACE, SKIN, MAKEUP, ERASE, AI }
    private var activeTab = MainTab.BODY
    private var activeSubTool = "body_presets"

    // Cumulative Body state (0f..1f) — 11 regions + presets + 4 manual brushes
    private var bodyAdj = BodyAdjustments()
    private var activeBodyPresetId = BodyPreset.NONE.id
    private var activeBrushMode = ManualBrushMode.PUSH
    private var brushStrength = 0.55f
    private var brushSize = 85f

    // Cumulative Face state (0f..1f)
    private var faceSlim = 0f
    private var faceCheekbone = 0f
    private var faceChin = 0f
    private var faceHairVolume = 0f
    private var faceEyes = 0f
    private var faceNose = 0f
    private var faceSmile = 0f

    // Cumulative Skin state (0f..1f)
    private var skinSmooth = 0f
    private var skinBrighten = 0f
    private var skinDarkCircles = 0f
    private var skinTeethWhiten = 0f
    private var skinGlow = 0f
    private var skinSharpen = 0f

    // Cumulative Makeup Studio state
    private var makeupConfig = MakeupConfig()

    private var previewJob: Job? = null
    private var analysisJob: Job? = null
    private val prefs by lazy { getSharedPreferences("meihoan_prefs", Context.MODE_PRIVATE) }

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) loadPhoto(uri)
    }

    private data class SecondaryChipItem(
        val id: String,
        val label: String,
        val dotColor: Int? = null
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupSecondaryToolsStrip()
        setupTopBar()
        setupCanvasCallbacks()
        setupBottomTabs()
        setupSliders()
        selectMainTab(MainTab.BODY)
    }

    private fun setupSecondaryToolsStrip() {
        val dp = resources.displayMetrics.density
        secondaryToolsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding((10 * dp).toInt(), 0, (10 * dp).toInt(), 0)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        }
        secondaryToolsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = (6 * dp).toInt()
            layoutParams = lp
            addView(secondaryToolsContainer)
        }
        // Insert right after the primary subTools HorizontalScrollView in controlPanel
        binding.controlPanel.addView(secondaryToolsScroll, 2)
    }

    private fun setupTopBar() {
        binding.btnOpenPhoto.setOnClickListener { pickImageLauncher.launch("image/*") }
        binding.btnEmptyOpen.setOnClickListener { pickImageLauncher.launch("image/*") }

        binding.btnUndo.setOnClickListener { performUndo() }
        binding.btnRedo.setOnClickListener { performRedo() }

        binding.btnCompare.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> binding.photoEditorView.showCompare(true)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> binding.photoEditorView.showCompare(false)
            }
            true
        }

        binding.btnAiSettings.setOnClickListener { showAiSettingsDialog() }

        binding.btnSave.setOnClickListener {
            val bmp = currentBitmap
            if (bmp == null) {
                toast("Hãy chọn ảnh trước")
                return@setOnClickListener
            }
            lifecycleScope.launch {
                setLoading(true, "Đang lưu ảnh HD...")
                val savedPath = withContext(Dispatchers.IO) {
                    ImageUtils.saveBitmapToGallery(this@MainActivity, bmp)
                }
                setLoading(false)
                if (savedPath != null) {
                    toast("Đã lưu ảnh sạch HD: $savedPath")
                } else {
                    toast("Không thể lưu ảnh, hãy kiểm tra quyền bộ nhớ")
                }
            }
        }

        binding.btnBgLockToggle.setOnClickListener {
            backgroundLockEnabled = !backgroundLockEnabled
            binding.btnBgLockToggle.text = if (backgroundLockEnabled) "🔒 Khóa nền: BẬT" else "🔓 Khóa nền: TẮT"
            binding.btnBgLockToggle.setTextColor(
                ContextCompat.getColor(this, if (backgroundLockEnabled) R.color.accent_teal else R.color.text_secondary)
            )
            if (activeTab == MainTab.BODY && activeSubTool != "push" && bodyAdj.hasAny()) {
                triggerLiveBodyPreview()
            } else if (activeTab == MainTab.FACE && currentFaceAdj().hasAny()) {
                triggerLiveFacePreview()
            }
        }

        binding.btnToggleBoxes.setOnClickListener {
            val next = !binding.photoEditorView.showPersonBoxes
            binding.photoEditorView.showPersonBoxes = next
            binding.btnToggleBoxes.text = if (next) "Khung người: BẬT" else "Khung người: ẨN"
        }
    }

    private fun setupCanvasCallbacks() {
        binding.photoEditorView.onPersonTapped = { personId ->
            togglePersonSelection(personId)
        }

        binding.photoEditorView.onPushStroke = { sx, sy, ex, ey, radius ->
            val target = ensureMutableCurrentBitmap()
            if (target != null) {
                BodyReshapeEngine.applyPushWarpInPlace(
                    target, sx, sy, ex, ey, radius, brushStrength, personMask, backgroundLockEnabled
                )
                binding.photoEditorView.invalidate()
            }
        }

        binding.photoEditorView.onBrushDab = { x, y, radius, mode ->
            val target = ensureMutableCurrentBitmap()
            if (target != null) {
                when (mode) {
                    PhotoEditorView.TouchMode.PINCH_SLIM -> BodyReshapeEngine.applyPinchExpandInPlace(
                        target, x, y, radius, -0.18f * brushStrength, personMask, backgroundLockEnabled
                    )
                    PhotoEditorView.TouchMode.EXPAND_BLOAT -> BodyReshapeEngine.applyPinchExpandInPlace(
                        target, x, y, radius, +0.18f * brushStrength, personMask, backgroundLockEnabled
                    )
                    PhotoEditorView.TouchMode.RESTORE_BRUSH -> {
                        workingBaseBitmap?.let { cleanBase ->
                            BodyReshapeEngine.applyRestoreBrushInPlace(
                                target, cleanBase, x, y, radius, brushStrength
                            )
                        }
                    }
                    else -> {}
                }
                binding.photoEditorView.invalidate()
            }
        }

        binding.photoEditorView.onBlemishTap = { x, y, radius ->
            val src = currentBitmap
            if (src != null) {
                pushUndoSnapshot(src)
                val healed = FaceBeautyEngine.applyBlemishHeal(src, x, y, radius * 0.5f)
                currentBitmap = healed
                binding.photoEditorView.setImage(healed, false)
            }
        }
    }

    private fun setupBottomTabs() {
        binding.tabBody.setOnClickListener { selectMainTab(MainTab.BODY) }
        binding.tabFace.setOnClickListener { selectMainTab(MainTab.FACE) }
        binding.tabSkin.setOnClickListener { selectMainTab(MainTab.SKIN) }
        binding.tabMakeup.setOnClickListener { selectMainTab(MainTab.MAKEUP) }
        binding.tabErase.setOnClickListener { selectMainTab(MainTab.ERASE) }
        binding.tabAi.setOnClickListener { selectMainTab(MainTab.AI) }
    }

    private fun setupSliders() {
        binding.seekBar1.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (activeTab == MainTab.BODY && activeSubTool == "push") {
                    val pct = progress.coerceIn(10, 100)
                    binding.tvSlider1Value.text = "$pct%"
                    if (!fromUser) return
                    brushStrength = (progress / 100f).coerceIn(0.10f, 1.0f)
                    return
                }

                binding.tvSlider1Value.text = "$progress%"
                if (!fromUser) return
                val v = progress / 100f

                when (activeTab) {
                    MainTab.BODY -> {
                        bodyAdj = when (activeSubTool) {
                            "waist" -> bodyAdj.copy(waist = v)
                            "tummy" -> bodyAdj.copy(tummy = v)
                            "chest" -> bodyAdj.copy(chest = v)
                            "hips" -> bodyAdj.copy(hips = v)
                            "shoulders" -> bodyAdj.copy(shoulders = v)
                            "swan_neck" -> bodyAdj.copy(swanNeck = v)
                            "head_small" -> bodyAdj.copy(headSmall = v)
                            "arms" -> bodyAdj.copy(arms = v)
                            "thighs" -> bodyAdj.copy(thighs = v)
                            "calves" -> bodyAdj.copy(calves = v)
                            "legs" -> bodyAdj.copy(legs = v)
                            else -> bodyAdj
                        }
                        activeBodyPresetId = BodyPreset.NONE.id
                        updateActiveSummaryBadge()
                        triggerLiveBodyPreview()
                    }
                    MainTab.FACE -> {
                        when (activeSubTool) {
                            "face_slim" -> faceSlim = v
                            "face_cheekbone" -> faceCheekbone = v
                            "face_chin" -> faceChin = v
                            "face_hair" -> faceHairVolume = v
                            "face_eyes" -> faceEyes = v
                            "face_nose" -> faceNose = v
                            "face_smile" -> faceSmile = v
                        }
                        updateActiveSummaryBadge()
                        triggerLiveFacePreview()
                    }
                    MainTab.SKIN -> {
                        when (activeSubTool) {
                            "skin_smooth" -> skinSmooth = v
                            "skin_bright" -> skinBrighten = v
                            "skin_dark_circle" -> skinDarkCircles = v
                            "skin_teeth" -> skinTeethWhiten = v
                            "skin_glow" -> skinGlow = v
                            "skin_hd" -> skinSharpen = v
                        }
                        updateActiveSummaryBadge()
                        triggerLiveSkinPreview()
                    }
                    MainTab.MAKEUP -> {
                        when (activeSubTool) {
                            "mk_style" -> {
                                if (makeupConfig.styleId != MakeupStylePreset.NONE.id) {
                                    makeupConfig = MakeupEngine.configForStyle(makeupConfig.styleId, v)
                                }
                            }
                            "mk_lip" -> makeupConfig = makeupConfig.copy(lipIntensity = v)
                            "mk_eyeshadow" -> makeupConfig = makeupConfig.copy(eyeshadowIntensity = v)
                            "mk_eyeliner" -> makeupConfig = makeupConfig.copy(eyelinerIntensity = v)
                            "mk_aegyo" -> makeupConfig = makeupConfig.copy(aegyoSalIntensity = v)
                            "mk_lens" -> makeupConfig = makeupConfig.copy(lensIntensity = v)
                            "mk_brow" -> makeupConfig = makeupConfig.copy(browIntensity = v)
                            "mk_blush" -> makeupConfig = makeupConfig.copy(blushIntensity = v)
                            "mk_contour" -> makeupConfig = makeupConfig.copy(contourIntensity = v)
                            "mk_highlight" -> makeupConfig = makeupConfig.copy(highlightIntensity = v)
                            "mk_decor" -> makeupConfig = makeupConfig.copy(decorIntensity = v)
                            "mk_hair" -> makeupConfig = makeupConfig.copy(hairIntensity = v)
                        }
                        updateActiveSummaryBadge()
                        triggerLiveMakeupPreview()
                    }
                    else -> {}
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.seekBar2.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                binding.tvSlider2Value.text = progress.toString()
                val bmpW = currentBitmap?.width?.toFloat() ?: 1000f
                brushSize = (bmpW * (0.03f + 0.14f * (progress / 100f))).coerceIn(24f, 260f)
                binding.photoEditorView.brushRadiusImg = brushSize
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun loadPhoto(uri: Uri) {
        lifecycleScope.launch {
            setLoading(true, "Đang mở ảnh & tự động nhận diện người + dáng...")
            val loaded = withContext(Dispatchers.IO) {
                ImageUtils.loadBitmapFromUri(this@MainActivity, uri, 2048)
            }
            if (loaded == null) {
                setLoading(false)
                toast("Không thể đọc ảnh này")
                return@launch
            }

            undoStack.clear()
            redoStack.clear()
            originalBitmap = loaded.copy(Bitmap.Config.ARGB_8888, true)
            currentBitmap = loaded
            workingBaseBitmap = null
            resetPendingSliders()

            val p2 = binding.seekBar2.progress
            brushSize = (loaded.width.toFloat() * (0.03f + 0.14f * (p2 / 100f))).coerceIn(24f, 260f)
            binding.photoEditorView.brushRadiusImg = brushSize

            binding.emptyState.visibility = View.GONE
            binding.floatingOverlayBar.visibility = View.VISIBLE
            binding.photoEditorView.setCompareBitmap(originalBitmap)
            binding.photoEditorView.setImage(loaded, true)

            analyzeCurrentBitmap(loaded)
            setLoading(false)
            selectMainTab(activeTab)

            val msg = if (detectedPeople.isNotEmpty()) {
                "Đã tự nhận diện ${detectedPeople.size} người • Kéo thanh trượt trực tiếp!"
            } else {
                "Không thấy người rõ trong ảnh — bạn vẫn có thể dùng Tinh chỉnh hoặc AI Pro"
            }
            toast(msg)
        }
    }

    private suspend fun analyzeCurrentBitmap(bmp: Bitmap, preserveSelection: Boolean = false) {
        val prevSelectedIds = if (preserveSelection) selectedPersonIds.toSet() else emptySet()
        personMask = withContext(Dispatchers.Default) {
            FaceBeautyEngine.detectPersonMask(bmp)
        }
        detectedPeople = withContext(Dispatchers.Default) {
            PersonDetector.detectAllPeople(bmp)
        }
        selectedPersonIds.clear()
        if (detectedPeople.isNotEmpty()) {
            if (preserveSelection && prevSelectedIds.isNotEmpty()) {
                detectedPeople.filter { prevSelectedIds.contains(it.id) }.forEach { selectedPersonIds.add(it.id) }
            }
            if (selectedPersonIds.isEmpty()) {
                selectedPersonIds.add(detectedPeople.first().id)
            }
        }
        refreshPersonSelectorUi()
    }

    private fun ensureAnalysisMatchesBitmap(bmp: Bitmap) {
        val mask = personMask
        if (mask != null && mask.size == bmp.width * bmp.height) return
        val prevSelectedIds = selectedPersonIds.toSet()
        analysisJob?.cancel()
        analysisJob = lifecycleScope.launch {
            val newMask = withContext(Dispatchers.Default) {
                FaceBeautyEngine.detectPersonMask(bmp)
            }
            val newPeople = withContext(Dispatchers.Default) {
                PersonDetector.detectAllPeople(bmp)
            }
            val cur = currentBitmap
            if (cur != null && (cur.width != bmp.width || cur.height != bmp.height)) {
                return@launch
            }
            personMask = newMask
            detectedPeople = newPeople
            selectedPersonIds.clear()
            if (newPeople.isNotEmpty()) {
                newPeople.filter { prevSelectedIds.contains(it.id) }.forEach { selectedPersonIds.add(it.id) }
                if (selectedPersonIds.isEmpty()) {
                    selectedPersonIds.add(newPeople.first().id)
                }
            }
            refreshPersonSelectorUi()
        }
    }

    private fun refreshPersonSelectorUi() {
        binding.personSelectorContainer.removeAllViews()
        if (detectedPeople.isEmpty()) {
            binding.personSelectorScroll.visibility = View.GONE
            binding.photoEditorView.setDetectedPeople(emptyList(), emptySet())
            return
        }
        binding.personSelectorScroll.visibility = View.VISIBLE
        binding.photoEditorView.setDetectedPeople(detectedPeople, selectedPersonIds)

        val dp = resources.displayMetrics.density
        if (detectedPeople.size > 1) {
            val allSelected = selectedPersonIds.size == detectedPeople.size
            val tvAll = makePersonChip("Tất cả (${detectedPeople.size})", allSelected, dp) {
                if (selectedPersonIds.size == detectedPeople.size) {
                    selectedPersonIds.clear()
                    selectedPersonIds.add(detectedPeople.first().id)
                } else {
                    selectedPersonIds.clear()
                    detectedPeople.forEach { selectedPersonIds.add(it.id) }
                }
                refreshPersonSelectorUi()
                retriggerActiveTabPreview()
            }
            binding.personSelectorContainer.addView(tvAll)
        }

        detectedPeople.forEach { person ->
            val isSel = selectedPersonIds.contains(person.id)
            val chip = makePersonChip(person.label, isSel, dp) {
                togglePersonSelection(person.id)
            }
            binding.personSelectorContainer.addView(chip)
        }
    }

    private fun makePersonChip(label: String, selected: Boolean, dp: Float, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = if (selected) "✓ $label" else label
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, if (selected) R.color.accent_pink else R.color.text_primary))
            setBackgroundResource(if (selected) R.drawable.bg_pill_selected else R.drawable.bg_pill_dark)
            setPadding((12 * dp).toInt(), (5 * dp).toInt(), (12 * dp).toInt(), (5 * dp).toInt())
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = (6 * dp).toInt()
            layoutParams = lp
            setOnClickListener { onClick() }
        }
    }

    private fun togglePersonSelection(personId: Int) {
        if (selectedPersonIds.contains(personId)) {
            if (selectedPersonIds.size > 1) {
                selectedPersonIds.remove(personId)
            } else {
                toast("Cần chọn ít nhất 1 người để chỉnh")
            }
        } else {
            selectedPersonIds.add(personId)
        }
        refreshPersonSelectorUi()
        retriggerActiveTabPreview()
    }

    private fun retriggerActiveTabPreview() {
        when (activeTab) {
            MainTab.BODY -> if (activeSubTool != "push" && bodyAdj.hasAny()) triggerLiveBodyPreview()
            MainTab.FACE -> if (currentFaceAdj().hasAny()) triggerLiveFacePreview()
            MainTab.SKIN -> if (activeSubTool != "skin_blemish" && currentSkinAdj().hasAny()) triggerLiveSkinPreview()
            MainTab.MAKEUP -> if (makeupConfig.hasAny()) triggerLiveMakeupPreview()
            else -> {}
        }
    }

    private fun getSelectedPeople(): List<DetectedPerson> {
        return detectedPeople.filter { selectedPersonIds.contains(it.id) }
    }

    private fun currentFaceAdj(): FaceAdjustments {
        return FaceAdjustments(
            slimFace = faceSlim,
            cheekbone = faceCheekbone,
            chin = faceChin,
            hairVolume = faceHairVolume,
            enlargeEyes = faceEyes,
            slimNose = faceNose,
            smile = faceSmile
        )
    }

    private fun currentSkinAdj(): SkinAdjustments {
        return SkinAdjustments(
            smooth = skinSmooth,
            brighten = skinBrighten,
            sharpen = skinSharpen,
            darkCircles = skinDarkCircles,
            teethWhiten = skinTeethWhiten,
            skinGlow = skinGlow
        )
    }

    private fun updateActiveSummaryBadge() {
        val summary = when (activeTab) {
            MainTab.BODY -> {
                val parts = ArrayList<String>(11)
                if (bodyAdj.waist > 0.01f) parts.add("Eo +${(bodyAdj.waist * 100).toInt()}%")
                if (bodyAdj.tummy > 0.01f) parts.add("Bụng +${(bodyAdj.tummy * 100).toInt()}%")
                if (bodyAdj.chest > 0.01f) parts.add("Ngực +${(bodyAdj.chest * 100).toInt()}%")
                if (bodyAdj.hips > 0.01f) parts.add("Mông +${(bodyAdj.hips * 100).toInt()}%")
                if (bodyAdj.shoulders > 0.01f) parts.add("Vai +${(bodyAdj.shoulders * 100).toInt()}%")
                if (bodyAdj.swanNeck > 0.01f) parts.add("Cổ +${(bodyAdj.swanNeck * 100).toInt()}%")
                if (bodyAdj.headSmall > 0.01f) parts.add("Đầu +${(bodyAdj.headSmall * 100).toInt()}%")
                if (bodyAdj.arms > 0.01f) parts.add("Tay +${(bodyAdj.arms * 100).toInt()}%")
                if (bodyAdj.thighs > 0.01f) parts.add("Đùi +${(bodyAdj.thighs * 100).toInt()}%")
                if (bodyAdj.calves > 0.01f) parts.add("Bắp chân +${(bodyAdj.calves * 100).toInt()}%")
                if (bodyAdj.legs > 0.01f) parts.add("Chân +${(bodyAdj.legs * 100).toInt()}%")
                parts.joinToString(" • ")
            }
            MainTab.FACE -> {
                val parts = ArrayList<String>(7)
                if (faceSlim > 0.01f) parts.add("V-Line +${(faceSlim * 100).toInt()}%")
                if (faceCheekbone > 0.01f) parts.add("Gò má +${(faceCheekbone * 100).toInt()}%")
                if (faceChin > 0.01f) parts.add("Cằm +${(faceChin * 100).toInt()}%")
                if (faceHairVolume > 0.01f) parts.add("Phồng tóc +${(faceHairVolume * 100).toInt()}%")
                if (faceEyes > 0.01f) parts.add("Mắt +${(faceEyes * 100).toInt()}%")
                if (faceNose > 0.01f) parts.add("Mũi +${(faceNose * 100).toInt()}%")
                if (faceSmile > 0.01f) parts.add("Cười +${(faceSmile * 100).toInt()}%")
                parts.joinToString(" • ")
            }
            MainTab.SKIN -> {
                val parts = ArrayList<String>(6)
                if (skinSmooth > 0.01f) parts.add("Mịn +${(skinSmooth * 100).toInt()}%")
                if (skinBrighten > 0.01f) parts.add("Sáng +${(skinBrighten * 100).toInt()}%")
                if (skinDarkCircles > 0.01f) parts.add("Khử thâm +${(skinDarkCircles * 100).toInt()}%")
                if (skinTeethWhiten > 0.01f) parts.add("Trắng răng +${(skinTeethWhiten * 100).toInt()}%")
                if (skinGlow > 0.01f) parts.add("Bắt sáng +${(skinGlow * 100).toInt()}%")
                if (skinSharpen > 0.01f) parts.add("Nét HD +${(skinSharpen * 100).toInt()}%")
                parts.joinToString(" • ")
            }
            MainTab.MAKEUP -> makeupConfig.activeSummary()
            else -> ""
        }

        if (summary.isBlank()) {
            binding.tvActiveSummary.visibility = View.GONE
        } else {
            binding.tvActiveSummary.visibility = View.VISIBLE
            binding.tvActiveSummary.text = summary
        }
    }

    private fun selectMainTab(tab: MainTab) {
        commitPendingWorkingBase(refreshUi = false)
        activeTab = tab
        updateTabHighlights()
        binding.subToolsContainer.removeAllViews()
        secondaryToolsContainer.removeAllViews()
        secondaryToolsScroll.visibility = View.GONE
        binding.sliderRow1.visibility = View.GONE
        binding.sliderRow2.visibility = View.GONE
        binding.actionButtonsRow.visibility = View.GONE
        binding.aiPromptRow.visibility = View.GONE
        binding.tvActiveSummary.visibility = View.GONE
        binding.btnActionReset.text = "Đặt lại"

        when (tab) {
            MainTab.BODY -> {
                val items = listOf(
                    "body_presets" to "⚡ Tự động",
                    "waist" to "Eo thon",
                    "tummy" to "Bụng phẳng",
                    "chest" to "Vòng 1",
                    "hips" to "Vòng 3",
                    "shoulders" to "Vai vuông",
                    "swan_neck" to "Cổ thiên nga",
                    "head_small" to "Đầu nhỏ",
                    "arms" to "Bắp tay",
                    "thighs" to "Đùi thon",
                    "calves" to "Bắp chân",
                    "legs" to "Kéo chân",
                    "push" to "✋ Tinh chỉnh"
                )
                populateSubTools(items) { selectBodySubTool(it) }
                activeSubTool = "body_presets"
                selectBodySubTool("body_presets")
            }
            MainTab.FACE -> {
                val items = listOf(
                    "face_slim" to "Thon V-Line",
                    "face_cheekbone" to "Gọn gò má",
                    "face_chin" to "Cằm thon",
                    "face_hair" to "Độ phồng tóc",
                    "face_eyes" to "Mắt to",
                    "face_nose" to "Gọn mũi",
                    "face_smile" to "Miệng cười"
                )
                populateSubTools(items) { selectFaceSubTool(it) }
                activeSubTool = "face_slim"
                selectFaceSubTool("face_slim")
            }
            MainTab.SKIN -> {
                val items = listOf(
                    "skin_smooth" to "Mịn da",
                    "skin_bright" to "Sáng da",
                    "skin_dark_circle" to "Khử thâm mắt",
                    "skin_teeth" to "Trắng răng",
                    "skin_glow" to "Da bắt sáng",
                    "skin_hd" to "Làm nét HD",
                    "skin_blemish" to "Chấm xóa mụn"
                )
                populateSubTools(items) { selectSkinSubTool(it) }
                activeSubTool = "skin_smooth"
                selectSkinSubTool("skin_smooth")
            }
            MainTab.MAKEUP -> {
                val items = listOf(
                    "mk_style" to "💄 Phong cách",
                    "mk_lip" to "💋 Son môi",
                    "mk_eyeshadow" to "👁 Phấn mắt",
                    "mk_eyeliner" to "✒ Kẻ mắt & Mi",
                    "mk_aegyo" to "✨ Bọng mắt",
                    "mk_lens" to "🔵 Lens mắt",
                    "mk_brow" to "🌙 Lông mày",
                    "mk_blush" to "🌸 Má hồng",
                    "mk_contour" to "💎 Tạo khối",
                    "mk_highlight" to "🌟 Bắt sáng",
                    "mk_decor" to "🎀 Trang trí",
                    "mk_hair" to "💇 Nhuộm tóc"
                )
                populateSubTools(items) { selectMakeupSubTool(it) }
                activeSubTool = "mk_style"
                selectMakeupSubTool("mk_style")
            }
            MainTab.ERASE -> {
                val items = listOf("erase_brush" to "Tô vùng cần xóa")
                populateSubTools(items) { selectEraseMode() }
                selectEraseMode()
            }
            MainTab.AI -> {
                val items = listOf(
                    "ai_hd" to "AI Làm đẹp HD",
                    "ai_clean_bg" to "AI Xóa người & dây điện",
                    "ai_custom" to "Nhập lệnh AI tự do"
                )
                populateSubTools(items) { selectAiSubTool(it) }
                selectAiSubTool("ai_hd")
            }
        }
    }

    private fun selectBodySubTool(id: String) {
        val prevSubTool = activeSubTool
        if (id == "push") {
            if (prevSubTool != "push") {
                commitPendingWorkingBase(refreshUi = false)
            }
            activeSubTool = id
            highlightSubTool(id)
            secondaryToolsScroll.visibility = View.VISIBLE
            val brushChips = ManualBrushMode.entries.map { SecondaryChipItem(it.id, it.label) }
            populateSecondaryChips(brushChips, setOf(activeBrushMode.id)) { chipId ->
                val mode = ManualBrushMode.entries.firstOrNull { it.id == chipId } ?: return@populateSecondaryChips
                activeBrushMode = mode
                highlightSecondaryChips(setOf(mode.id))
                applyManualBrushTouchMode(mode)
            }
            applyManualBrushTouchMode(activeBrushMode)

            binding.sliderRow1.visibility = View.VISIBLE
            binding.tvSlider1Label.text = "Lực cọ"
            val strengthPct = (brushStrength * 100).toInt().coerceIn(10, 100)
            binding.seekBar1.progress = strengthPct
            binding.tvSlider1Value.text = "$strengthPct%"

            binding.sliderRow2.visibility = View.VISIBLE
            binding.tvSlider2Label.text = "Cỡ cọ"
            binding.tvSlider2Value.text = binding.seekBar2.progress.toString()

            binding.actionButtonsRow.visibility = View.VISIBLE
            binding.btnActionReset.visibility = View.GONE
            binding.btnActionSecondary.text = "Hủy vuốt"
            binding.btnActionPrimary.text = "Áp dụng"
            binding.btnActionSecondary.setOnClickListener { discardPendingWorkingBase() }
            binding.btnActionPrimary.setOnClickListener {
                commitPendingWorkingBase()
                toast("Đã áp dụng tinh chỉnh")
            }
            return
        }

        if (prevSubTool == "push") {
            commitPendingWorkingBase(refreshUi = false)
        }

        activeSubTool = id
        highlightSubTool(id)
        binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.VIEW_OR_SELECT_PERSON
        binding.sliderRow2.visibility = View.GONE
        binding.actionButtonsRow.visibility = View.VISIBLE
        binding.btnActionReset.visibility = View.VISIBLE
        binding.btnActionReset.text = "Đặt lại"
        binding.btnActionSecondary.text = "Lưu nhanh Offline"
        binding.btnActionPrimary.text = "✨ AI Cloud Chân thực"

        if (id == "body_presets") {
            binding.sliderRow1.visibility = View.GONE
            binding.tvHintLine.text = "Chọn nhanh dáng mẫu • Bấm từng vùng để tinh chỉnh thêm"
            val presetChips = BodyPreset.entries.map { SecondaryChipItem(it.id, it.label) }
            populateSecondaryChips(presetChips, setOf(activeBodyPresetId)) { chipId ->
                val preset = BodyPreset.entries.firstOrNull { it.id == chipId } ?: return@populateSecondaryChips
                activeBodyPresetId = preset.id
                bodyAdj = preset.adj
                highlightSecondaryChips(setOf(preset.id))
                updateActiveSummaryBadge()
                if (bodyAdj.hasAny()) {
                    triggerLiveBodyPreview()
                } else {
                    discardPendingWorkingBase()
                }
            }
        } else {
            secondaryToolsScroll.visibility = View.GONE
            binding.sliderRow1.visibility = View.VISIBLE
            binding.tvHintLine.text = "Tự nhận diện người • Kéo % nhiều vùng rồi bấm ✨ AI Cloud để giữ quần áo thật nhất"

            val currentVal = when (id) {
                "waist" -> { binding.tvSlider1Label.text = "Eo thon"; bodyAdj.waist }
                "tummy" -> { binding.tvSlider1Label.text = "Bụng phẳng"; bodyAdj.tummy }
                "chest" -> { binding.tvSlider1Label.text = "Vòng 1"; bodyAdj.chest }
                "hips" -> { binding.tvSlider1Label.text = "Vòng 3"; bodyAdj.hips }
                "shoulders" -> { binding.tvSlider1Label.text = "Vai vuông"; bodyAdj.shoulders }
                "swan_neck" -> { binding.tvSlider1Label.text = "Cổ thiên nga"; bodyAdj.swanNeck }
                "head_small" -> { binding.tvSlider1Label.text = "Đầu nhỏ"; bodyAdj.headSmall }
                "arms" -> { binding.tvSlider1Label.text = "Bắp tay"; bodyAdj.arms }
                "thighs" -> { binding.tvSlider1Label.text = "Đùi thon"; bodyAdj.thighs }
                "calves" -> { binding.tvSlider1Label.text = "Bắp chân"; bodyAdj.calves }
                "legs" -> { binding.tvSlider1Label.text = "Kéo chân"; bodyAdj.legs }
                else -> 0f
            }
            val pct = (currentVal * 100).toInt()
            binding.seekBar1.progress = pct
            binding.tvSlider1Value.text = "$pct%"
        }
        updateActiveSummaryBadge()

        binding.btnActionReset.setOnClickListener { discardPendingWorkingBase() }

        binding.btnActionSecondary.setOnClickListener {
            if (!bodyAdj.hasAny()) {
                toast("Hãy chọn dáng mẫu hoặc kéo ít nhất 1 thanh trượt trước")
                return@setOnClickListener
            }
            commitPendingWorkingBase()
            toast("Đã lưu chỉnh dáng Offline")
        }

        binding.btnActionPrimary.setOnClickListener {
            if (!bodyAdj.hasAny()) {
                toast("Hãy chọn dáng mẫu hoặc kéo tỉ lệ % trước khi gửi AI Cloud")
                return@setOnClickListener
            }
            val cleanBase = workingBaseBitmap ?: currentBitmap ?: return@setOnClickListener
            val selPeople = getSelectedPeople()
            val prompt = GeminiImageClient.buildBodyReshapePrompt(detectedPeople, selPeople, bodyAdj)
            runGeminiAiEdit(
                sourceOverride = cleanBase,
                instruction = prompt,
                maskBitmap = null,
                loadingMsg = "✨ AI Cloud đang chỉnh dáng chân thực & giữ quần áo tự nhiên..."
            )
        }
    }

    private fun applyManualBrushTouchMode(mode: ManualBrushMode) {
        when (mode) {
            ManualBrushMode.PUSH -> {
                binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.PUSH_WARP
                binding.tvHintLine.text = "Vuốt trực tiếp lên ảnh để đẩy dáng (2 ngón zoom/kéo)"
            }
            ManualBrushMode.SLIM -> {
                binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.PINCH_SLIM
                binding.tvHintLine.text = "Chạm/di cọ để thu gọn vùng cơ thể (2 ngón zoom/kéo)"
            }
            ManualBrushMode.EXPAND -> {
                binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.EXPAND_BLOAT
                binding.tvHintLine.text = "Chạm/di cọ để làm đầy vùng cơ thể (2 ngón zoom/kéo)"
            }
            ManualBrushMode.RESTORE -> {
                binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.RESTORE_BRUSH
                binding.tvHintLine.text = "Tô lên vùng cần khôi phục về nét gốc ban đầu"
            }
        }
    }

    private fun selectFaceSubTool(id: String) {
        activeSubTool = id
        highlightSubTool(id)
        secondaryToolsScroll.visibility = View.GONE
        binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.VIEW_OR_SELECT_PERSON
        binding.sliderRow1.visibility = View.VISIBLE
        binding.sliderRow2.visibility = View.GONE
        binding.actionButtonsRow.visibility = View.VISIBLE
        binding.btnActionReset.visibility = View.GONE
        binding.tvHintLine.text = "Chạm chọn 1 hoặc nhiều người ở trên để chỉnh mặt"

        val currentVal = when (id) {
            "face_slim" -> { binding.tvSlider1Label.text = "Thon V-Line"; faceSlim }
            "face_cheekbone" -> { binding.tvSlider1Label.text = "Gọn gò má"; faceCheekbone }
            "face_chin" -> { binding.tvSlider1Label.text = "Cằm thon"; faceChin }
            "face_hair" -> { binding.tvSlider1Label.text = "Phồng tóc"; faceHairVolume }
            "face_eyes" -> { binding.tvSlider1Label.text = "Mắt to"; faceEyes }
            "face_nose" -> { binding.tvSlider1Label.text = "Gọn mũi"; faceNose }
            "face_smile" -> { binding.tvSlider1Label.text = "Miệng cười"; faceSmile }
            else -> 0f
        }
        val pct = (currentVal * 100).toInt()
        binding.seekBar1.progress = pct
        binding.tvSlider1Value.text = "$pct%"
        updateActiveSummaryBadge()

        binding.btnActionSecondary.text = "Đặt lại"
        binding.btnActionPrimary.text = "Áp dụng mặt"
        binding.btnActionSecondary.setOnClickListener { discardPendingWorkingBase() }
        binding.btnActionPrimary.setOnClickListener {
            commitPendingWorkingBase()
            toast("Đã áp dụng chỉnh khuôn mặt")
        }
    }

    private fun selectSkinSubTool(id: String) {
        val prevSubTool = activeSubTool
        if (id == "skin_blemish") {
            if (prevSubTool != "skin_blemish") {
                commitPendingWorkingBase(refreshUi = false)
            }
            activeSubTool = id
            highlightSubTool(id)
            secondaryToolsScroll.visibility = View.GONE
            binding.sliderRow1.visibility = View.GONE
            binding.sliderRow2.visibility = View.VISIBLE
            binding.tvSlider2Label.text = "Cỡ chấm"
            binding.tvSlider2Value.text = binding.seekBar2.progress.toString()
            binding.actionButtonsRow.visibility = View.GONE
            binding.tvHintLine.text = "Zoom 2 ngón rồi chạm trực tiếp vào nốt mụn"
            binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.BLEMISH_TAP
            return
        }

        activeSubTool = id
        highlightSubTool(id)
        secondaryToolsScroll.visibility = View.GONE
        binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.VIEW_OR_SELECT_PERSON
        binding.sliderRow1.visibility = View.VISIBLE
        binding.sliderRow2.visibility = View.GONE
        binding.actionButtonsRow.visibility = View.VISIBLE
        binding.btnActionReset.visibility = View.GONE
        binding.tvHintLine.text = "Mịn da giữ nét tóc & mắt, khử thâm mắt, trắng răng & nét HD"

        val currentVal = when (id) {
            "skin_smooth" -> { binding.tvSlider1Label.text = "Mịn da"; skinSmooth }
            "skin_bright" -> { binding.tvSlider1Label.text = "Sáng da"; skinBrighten }
            "skin_dark_circle" -> { binding.tvSlider1Label.text = "Khử thâm"; skinDarkCircles }
            "skin_teeth" -> { binding.tvSlider1Label.text = "Trắng răng"; skinTeethWhiten }
            "skin_glow" -> { binding.tvSlider1Label.text = "Bắt sáng"; skinGlow }
            "skin_hd" -> { binding.tvSlider1Label.text = "Nét HD"; skinSharpen }
            else -> 0f
        }
        val pct = (currentVal * 100).toInt()
        binding.seekBar1.progress = pct
        binding.tvSlider1Value.text = "$pct%"
        updateActiveSummaryBadge()

        binding.btnActionSecondary.text = "Đặt lại"
        binding.btnActionPrimary.text = "Áp dụng da"
        binding.btnActionSecondary.setOnClickListener { discardPendingWorkingBase() }
        binding.btnActionPrimary.setOnClickListener {
            commitPendingWorkingBase()
            toast("Đã áp dụng chỉnh da")
        }
    }

    private fun selectMakeupSubTool(id: String) {
        activeSubTool = id
        highlightSubTool(id)
        binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.VIEW_OR_SELECT_PERSON
        binding.sliderRow1.visibility = View.VISIBLE
        binding.sliderRow2.visibility = View.GONE
        binding.actionButtonsRow.visibility = View.VISIBLE
        binding.btnActionReset.visibility = View.VISIBLE
        binding.btnActionReset.text = "Đặt lại"
        binding.btnActionSecondary.text = "Lưu Makeup"
        binding.btnActionPrimary.text = "✨ AI Makeup Pro"
        binding.tvHintLine.text = "Makeup Studio đa lớp chuẩn Meitu • Chọn nhanh phong cách hoặc phối từng vùng"

        when (id) {
            "mk_style" -> {
                binding.tvSlider1Label.text = "Độ đậm"
                val pct = if (makeupConfig.styleId == MakeupStylePreset.NONE.id) 0 else (makeupConfig.styleIntensity * 100).toInt()
                setSlider1Percent(pct)
                val chips = MakeupStylePreset.entries.map { SecondaryChipItem(it.id, it.label) }
                populateSecondaryChips(chips, setOf(makeupConfig.styleId)) { chipId ->
                    val preset = MakeupStylePreset.entries.firstOrNull { it.id == chipId } ?: return@populateSecondaryChips
                    if (preset == MakeupStylePreset.NONE) {
                        discardPendingWorkingBase()
                    } else {
                        val intensity = makeupConfig.styleIntensity.coerceAtLeast(0.70f)
                        makeupConfig = MakeupEngine.configForStyle(preset.id, intensity)
                        setSlider1Percent((intensity * 100).toInt())
                        highlightSecondaryChips(setOf(preset.id))
                        updateActiveSummaryBadge()
                        triggerLiveMakeupPreview()
                    }
                }
            }
            "mk_lip" -> {
                binding.tvSlider1Label.text = "Son môi"
                setSlider1Percent((makeupConfig.lipIntensity * 100).toInt())
                val finishChips = LipFinish.entries.map { SecondaryChipItem(it.id, it.label) }
                val swatchChips = MakeupEngine.LIP_SWATCHES.map { SecondaryChipItem(it.id, it.label, it.color) }
                val selectedSet = computeLipSelectedIds()
                populateSecondaryChips(finishChips + swatchChips, selectedSet) { chipId ->
                    val finish = LipFinish.entries.firstOrNull { it.id == chipId }
                    if (finish != null) {
                        val nextInt = if (makeupConfig.lipIntensity < 0.05f) 0.55f else makeupConfig.lipIntensity
                        makeupConfig = makeupConfig.copy(lipFinish = finish, lipIntensity = nextInt)
                        setSlider1Percent((nextInt * 100).toInt())
                        highlightSecondaryChips(computeLipSelectedIds())
                        updateActiveSummaryBadge()
                        triggerLiveMakeupPreview()
                        return@populateSecondaryChips
                    }
                    val swatch = MakeupEngine.LIP_SWATCHES.firstOrNull { it.id == chipId } ?: return@populateSecondaryChips
                    val nextInt = if (makeupConfig.lipIntensity < 0.05f) 0.55f else makeupConfig.lipIntensity
                    makeupConfig = makeupConfig.copy(lipColor = swatch.color, lipIntensity = nextInt)
                    setSlider1Percent((nextInt * 100).toInt())
                    highlightSecondaryChips(computeLipSelectedIds())
                    updateActiveSummaryBadge()
                    triggerLiveMakeupPreview()
                }
            }
            "mk_eyeshadow" -> {
                binding.tvSlider1Label.text = "Phấn mắt"
                setSlider1Percent((makeupConfig.eyeshadowIntensity * 100).toInt())
                val chips = MakeupEngine.EYESHADOW_SWATCHES.map { SecondaryChipItem(it.id, it.label, it.color) }
                val sel = MakeupEngine.EYESHADOW_SWATCHES.firstOrNull { it.color == makeupConfig.eyeshadowColor }?.id
                populateSecondaryChips(chips, setOfNotNull(sel)) { chipId ->
                    val swatch = MakeupEngine.EYESHADOW_SWATCHES.firstOrNull { it.id == chipId } ?: return@populateSecondaryChips
                    val nextInt = if (makeupConfig.eyeshadowIntensity < 0.05f) 0.50f else makeupConfig.eyeshadowIntensity
                    makeupConfig = makeupConfig.copy(eyeshadowColor = swatch.color, eyeshadowIntensity = nextInt)
                    setSlider1Percent((nextInt * 100).toInt())
                    highlightSecondaryChips(setOf(swatch.id))
                    updateActiveSummaryBadge()
                    triggerLiveMakeupPreview()
                }
            }
            "mk_eyeliner" -> {
                secondaryToolsScroll.visibility = View.GONE
                binding.tvSlider1Label.text = "Kẻ mắt & Mi"
                setSlider1Percent((makeupConfig.eyelinerIntensity * 100).toInt())
            }
            "mk_aegyo" -> {
                secondaryToolsScroll.visibility = View.GONE
                binding.tvSlider1Label.text = "Bọng mắt"
                setSlider1Percent((makeupConfig.aegyoSalIntensity * 100).toInt())
            }
            "mk_lens" -> {
                binding.tvSlider1Label.text = "Lens mắt"
                setSlider1Percent((makeupConfig.lensIntensity * 100).toInt())
                val chips = MakeupEngine.LENS_SWATCHES.map {
                    SecondaryChipItem(it.id, it.label, if (it.color != 0) it.color else null)
                }
                val sel = computeLensSelectedId()
                populateSecondaryChips(chips, setOfNotNull(sel)) { chipId ->
                    val swatch = MakeupEngine.LENS_SWATCHES.firstOrNull { it.id == chipId } ?: return@populateSecondaryChips
                    val nextInt = if (makeupConfig.lensIntensity < 0.05f) 0.55f else makeupConfig.lensIntensity
                    makeupConfig = if (swatch.id == "lens_catchlight") {
                        makeupConfig.copy(lensCatchlightOnly = true, lensIntensity = nextInt)
                    } else {
                        makeupConfig.copy(lensCatchlightOnly = false, lensColor = swatch.color, lensIntensity = nextInt)
                    }
                    setSlider1Percent((nextInt * 100).toInt())
                    highlightSecondaryChips(setOfNotNull(computeLensSelectedId()))
                    updateActiveSummaryBadge()
                    triggerLiveMakeupPreview()
                }
            }
            "mk_brow" -> {
                binding.tvSlider1Label.text = "Lông mày"
                setSlider1Percent((makeupConfig.browIntensity * 100).toInt())
                val chips = MakeupEngine.BROW_SWATCHES.map { SecondaryChipItem(it.id, it.label, it.color) }
                val sel = MakeupEngine.BROW_SWATCHES.firstOrNull { it.color == makeupConfig.browColor }?.id
                populateSecondaryChips(chips, setOfNotNull(sel)) { chipId ->
                    val swatch = MakeupEngine.BROW_SWATCHES.firstOrNull { it.id == chipId } ?: return@populateSecondaryChips
                    val nextInt = if (makeupConfig.browIntensity < 0.05f) 0.50f else makeupConfig.browIntensity
                    makeupConfig = makeupConfig.copy(browColor = swatch.color, browIntensity = nextInt)
                    setSlider1Percent((nextInt * 100).toInt())
                    highlightSecondaryChips(setOf(swatch.id))
                    updateActiveSummaryBadge()
                    triggerLiveMakeupPreview()
                }
            }
            "mk_blush" -> {
                binding.tvSlider1Label.text = "Má hồng"
                setSlider1Percent((makeupConfig.blushIntensity * 100).toInt())
                val chips = BlushStyle.entries.map { SecondaryChipItem(it.id, it.label, it.color) }
                populateSecondaryChips(chips, setOf(makeupConfig.blushStyle.id)) { chipId ->
                    val style = BlushStyle.entries.firstOrNull { it.id == chipId } ?: return@populateSecondaryChips
                    val nextInt = if (makeupConfig.blushIntensity < 0.05f) 0.48f else makeupConfig.blushIntensity
                    makeupConfig = makeupConfig.copy(blushStyle = style, blushIntensity = nextInt)
                    setSlider1Percent((nextInt * 100).toInt())
                    highlightSecondaryChips(setOf(style.id))
                    updateActiveSummaryBadge()
                    triggerLiveMakeupPreview()
                }
            }
            "mk_contour" -> {
                secondaryToolsScroll.visibility = View.GONE
                binding.tvSlider1Label.text = "Tạo khối"
                setSlider1Percent((makeupConfig.contourIntensity * 100).toInt())
            }
            "mk_highlight" -> {
                secondaryToolsScroll.visibility = View.GONE
                binding.tvSlider1Label.text = "Bắt sáng"
                setSlider1Percent((makeupConfig.highlightIntensity * 100).toInt())
            }
            "mk_decor" -> {
                binding.tvSlider1Label.text = "Trang trí"
                setSlider1Percent((makeupConfig.decorIntensity * 100).toInt())
                val chips = DecorStyle.entries.map { SecondaryChipItem(it.id, it.label) }
                populateSecondaryChips(chips, setOf(makeupConfig.decorStyle.id)) { chipId ->
                    val style = DecorStyle.entries.firstOrNull { it.id == chipId } ?: return@populateSecondaryChips
                    val nextInt = if (makeupConfig.decorIntensity < 0.05f) 0.55f else makeupConfig.decorIntensity
                    makeupConfig = makeupConfig.copy(decorStyle = style, decorIntensity = nextInt)
                    setSlider1Percent((nextInt * 100).toInt())
                    highlightSecondaryChips(setOf(style.id))
                    updateActiveSummaryBadge()
                    triggerLiveMakeupPreview()
                }
            }
            "mk_hair" -> {
                binding.tvSlider1Label.text = "Nhuộm tóc"
                setSlider1Percent((makeupConfig.hairIntensity * 100).toInt())
                val chips = MakeupEngine.HAIR_SWATCHES.map { SecondaryChipItem(it.id, it.label, it.color) }
                val sel = MakeupEngine.HAIR_SWATCHES.firstOrNull { it.color == makeupConfig.hairColor }?.id
                populateSecondaryChips(chips, setOfNotNull(sel)) { chipId ->
                    val swatch = MakeupEngine.HAIR_SWATCHES.firstOrNull { it.id == chipId } ?: return@populateSecondaryChips
                    val nextInt = if (makeupConfig.hairIntensity < 0.05f) 0.50f else makeupConfig.hairIntensity
                    makeupConfig = makeupConfig.copy(hairColor = swatch.color, hairIntensity = nextInt)
                    setSlider1Percent((nextInt * 100).toInt())
                    highlightSecondaryChips(setOf(swatch.id))
                    updateActiveSummaryBadge()
                    triggerLiveMakeupPreview()
                }
            }
        }
        updateActiveSummaryBadge()

        binding.btnActionReset.setOnClickListener { discardPendingWorkingBase() }
        binding.btnActionSecondary.setOnClickListener {
            if (!makeupConfig.hasAny()) {
                toast("Hãy chọn phong cách hoặc chỉnh trang điểm trước")
                return@setOnClickListener
            }
            commitPendingWorkingBase()
            toast("Đã lưu trang điểm")
        }
        binding.btnActionPrimary.setOnClickListener {
            if (!makeupConfig.hasAny()) {
                toast("Hãy chọn phong cách hoặc chỉnh trang điểm trước")
                return@setOnClickListener
            }
            val cleanBase = workingBaseBitmap ?: currentBitmap ?: return@setOnClickListener
            val selPeople = getSelectedPeople()
            val prompt = GeminiImageClient.buildMakeupPrompt(detectedPeople, selPeople, makeupConfig)
            runGeminiAiEdit(
                sourceOverride = cleanBase,
                instruction = prompt,
                maskBitmap = null,
                loadingMsg = "✨ AI Cloud đang trang điểm & nhuộm tóc chuẩn studio..."
            )
        }
    }

    private fun computeLipSelectedIds(): Set<String> {
        val swatchId = MakeupEngine.LIP_SWATCHES.firstOrNull { it.color == makeupConfig.lipColor }?.id
        return setOfNotNull(makeupConfig.lipFinish.id, swatchId)
    }

    private fun computeLensSelectedId(): String? {
        return if (makeupConfig.lensCatchlightOnly) {
            "lens_catchlight"
        } else {
            MakeupEngine.LENS_SWATCHES.firstOrNull { it.id != "lens_catchlight" && it.color == makeupConfig.lensColor }?.id
        }
    }

    private fun setSlider1Percent(pct: Int) {
        val clamped = pct.coerceIn(0, 100)
        binding.seekBar1.progress = clamped
        binding.tvSlider1Value.text = "$clamped%"
    }

    private fun selectEraseMode() {
        activeSubTool = "erase_brush"
        highlightSubTool("erase_brush")
        secondaryToolsScroll.visibility = View.GONE
        binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.ERASE_MASK
        binding.sliderRow1.visibility = View.GONE
        binding.sliderRow2.visibility = View.VISIBLE
        binding.tvSlider2Label.text = "Cỡ cọ xóa"
        binding.tvSlider2Value.text = binding.seekBar2.progress.toString()
        binding.actionButtonsRow.visibility = View.VISIBLE
        binding.btnActionReset.visibility = View.VISIBLE
        binding.btnActionReset.text = "Tẩy đỏ"
        binding.btnActionSecondary.text = "Xóa Offline"
        binding.btnActionPrimary.text = "✨ Xóa AI Cloud"
        binding.tvHintLine.text = "Tô đỏ vật thể/người thừa rồi bấm ✨ Xóa AI Cloud"

        binding.btnActionReset.setOnClickListener { binding.photoEditorView.clearMask() }

        binding.btnActionSecondary.setOnClickListener {
            val bmp = currentBitmap ?: return@setOnClickListener
            val mask = binding.photoEditorView.getMaskBitmap() ?: return@setOnClickListener
            if (!binding.photoEditorView.hasMaskDrawn()) {
                toast("Hãy tô đỏ lên vật thể cần xóa trước")
                return@setOnClickListener
            }
            lifecycleScope.launch {
                setLoading(true, "Đang xóa vật thể offline...")
                pushUndoSnapshot(bmp)
                val res = withContext(Dispatchers.Default) {
                    InpaintEngine.removeMaskedRegionOffline(bmp, mask)
                }
                currentBitmap = res
                binding.photoEditorView.clearMask()
                binding.photoEditorView.setImage(res, false)
                setLoading(false)
            }
        }

        binding.btnActionPrimary.setOnClickListener {
            val bmp = currentBitmap ?: return@setOnClickListener
            val mask = binding.photoEditorView.getMaskBitmap() ?: return@setOnClickListener
            if (!binding.photoEditorView.hasMaskDrawn()) {
                toast("Hãy tô đỏ lên vật thể/người thừa cần xóa trước")
                return@setOnClickListener
            }
            runGeminiAiEdit(
                sourceOverride = bmp,
                instruction = "The second image highlights unwanted objects, people, or wires with a red brush mask. Completely remove everything covered by the red mask from the first image and reconstruct the natural background seamlessly without distorting surrounding lines.",
                maskBitmap = mask,
                loadingMsg = "✨ AI Cloud đang xóa vật thể không méo nền..."
            )
        }
    }

    private fun selectAiSubTool(id: String) {
        activeSubTool = id
        highlightSubTool(id)
        secondaryToolsScroll.visibility = View.GONE
        binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.VIEW_OR_SELECT_PERSON
        binding.sliderRow1.visibility = View.GONE
        binding.sliderRow2.visibility = View.GONE

        if (id == "ai_custom") {
            binding.actionButtonsRow.visibility = View.GONE
            binding.aiPromptRow.visibility = View.VISIBLE
            binding.tvHintLine.text = "Nhập yêu cầu chỉnh sửa ảnh bất kỳ bằng tiếng Việt hoặc Anh"
            binding.btnRunCustomAi.setOnClickListener {
                val prompt = binding.etAiPrompt.text.toString().trim()
                if (prompt.isEmpty()) {
                    toast("Hãy nhập yêu cầu cho AI")
                    return@setOnClickListener
                }
                val bmp = currentBitmap ?: return@setOnClickListener
                runGeminiAiEdit(bmp, prompt, null, "✨ AI Cloud đang xử lý yêu cầu của bạn...")
            }
            return
        }

        binding.aiPromptRow.visibility = View.GONE
        binding.actionButtonsRow.visibility = View.VISIBLE
        binding.btnActionReset.visibility = View.GONE
        binding.btnActionSecondary.text = "Cài API Key"
        binding.btnActionSecondary.setOnClickListener { showAiSettingsDialog() }

        when (id) {
            "ai_hd" -> {
                binding.tvHintLine.text = "AI làm đẹp tự nhiên, giữ kết cấu da thật + tăng nét HD"
                binding.btnActionPrimary.text = "✨ Chạy AI Làm đẹp HD"
                binding.btnActionPrimary.setOnClickListener {
                    val bmp = currentBitmap ?: return@setOnClickListener
                    runGeminiAiEdit(
                        sourceOverride = bmp,
                        instruction = "Enhance this portrait to crisp high-definition quality: naturally smooth skin blemishes while preserving real skin texture, softly balance lighting and subtle makeup, sharpen eyes and hair. Do not alter the person's identity or distort the background.",
                        maskBitmap = null,
                        loadingMsg = "✨ AI Cloud đang làm đẹp & tăng nét HD..."
                    )
                }
            }
            "ai_clean_bg" -> {
                binding.tvHintLine.text = "AI tự động dọn người thừa phía sau, dây điện, rác nền"
                binding.btnActionPrimary.text = "✨ Chạy AI Dọn nền sạch"
                binding.btnActionPrimary.setOnClickListener {
                    val bmp = currentBitmap ?: return@setOnClickListener
                    runGeminiAiEdit(
                        sourceOverride = bmp,
                        instruction = "Remove all distracting background bystanders/passersby, overhead power lines, wires, and clutter from this photo while keeping the main subject(s) and architecture completely intact and straight.",
                        maskBitmap = null,
                        loadingMsg = "✨ AI Cloud đang dọn người thừa & dây điện..."
                    )
                }
            }
        }
    }

    private fun runGeminiAiEdit(
        sourceOverride: Bitmap,
        instruction: String,
        maskBitmap: Bitmap?,
        loadingMsg: String
    ) {
        val apiKey = prefs.getString("api_key", "").orEmpty()
        val model = prefs.getString("model_name", GeminiImageClient.SUPPORTED_MODELS.first()).orEmpty()
        if (apiKey.isBlank()) {
            showAiSettingsDialog()
            toast("Vui lòng dán Gemini API Key trước")
            return
        }

        lifecycleScope.launch {
            setLoading(true, loadingMsg)
            when (val res = GeminiImageClient.editImage(apiKey, model, sourceOverride, instruction, maskBitmap)) {
                is GeminiImageClient.AiResult.Success -> {
                    pushUndoSnapshot(sourceOverride)
                    workingBaseBitmap = null
                    resetPendingSliders()
                    currentBitmap = res.bitmap
                    binding.photoEditorView.clearMask()
                    binding.photoEditorView.setImage(res.bitmap, false)
                    analyzeCurrentBitmap(res.bitmap, preserveSelection = true)
                    refreshActiveSubToolAfterReset()
                    setLoading(false)
                    toast("AI Cloud xử lý xong — ảnh sạch không logo!")
                }
                is GeminiImageClient.AiResult.Error -> {
                    setLoading(false)
                    toast(res.message)
                }
            }
        }
    }

    private fun triggerLiveBodyPreview() {
        val base = ensureWorkingBase() ?: return
        val selPeople = getSelectedPeople()
        if (selPeople.isEmpty()) return
        val adj = bodyAdj

        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            delay(45)
            val result = withContext(Dispatchers.Default) {
                BodyReshapeEngine.applyAutoBodyAdjustments(
                    base, selPeople, adj, personMask, backgroundLockEnabled
                )
            }
            currentBitmap = result
            binding.photoEditorView.setImage(result, false)
        }
    }

    private fun triggerLiveFacePreview() {
        val base = ensureWorkingBase() ?: return
        val faces = getSelectedPeople().mapNotNull { it.face }
        if (faces.isEmpty()) return
        val adj = currentFaceAdj()

        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            delay(55)
            val result = withContext(Dispatchers.Default) {
                FaceBeautyEngine.applyFaceReshapePro(
                    base, faces, adj, personMask, backgroundLockEnabled
                )
            }
            currentBitmap = result
            binding.photoEditorView.setImage(result, false)
        }
    }

    private fun triggerLiveSkinPreview() {
        val base = ensureWorkingBase() ?: return
        val faces = getSelectedPeople().mapNotNull { it.face }
        val adj = currentSkinAdj()

        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            delay(60)
            val result = withContext(Dispatchers.Default) {
                FaceBeautyEngine.applySkinPro(base, faces, adj, personMask)
            }
            currentBitmap = result
            binding.photoEditorView.setImage(result, false)
        }
    }

    private fun triggerLiveMakeupPreview() {
        val base = ensureWorkingBase() ?: return
        val faces = getSelectedPeople().mapNotNull { it.face }
        if (faces.isEmpty()) return
        val cfg = makeupConfig

        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            delay(40)
            val result = withContext(Dispatchers.Default) {
                MakeupEngine.applyMakeupStudio(base, faces, cfg, personMask)
            }
            currentBitmap = result
            binding.photoEditorView.setImage(result, false)
        }
    }

    private fun ensureWorkingBase(): Bitmap? {
        val cur = currentBitmap ?: return null
        if (workingBaseBitmap == null) {
            workingBaseBitmap = cur.copy(Bitmap.Config.ARGB_8888, true)
        }
        return workingBaseBitmap
    }

    private fun ensureMutableCurrentBitmap(): Bitmap? {
        val cur = currentBitmap ?: return null
        if (workingBaseBitmap == null) {
            workingBaseBitmap = cur.copy(Bitmap.Config.ARGB_8888, true)
        }
        if (cur.isMutable) return cur
        val mutable = cur.copy(Bitmap.Config.ARGB_8888, true)
        currentBitmap = mutable
        binding.photoEditorView.setImage(mutable, false)
        return mutable
    }

    private fun commitPendingWorkingBase(refreshUi: Boolean = true) {
        previewJob?.cancel()
        val base = workingBaseBitmap ?: return
        pushUndoSnapshot(base)
        workingBaseBitmap = null
        resetPendingSliders()
        if (refreshUi) {
            refreshActiveSubToolAfterReset()
        }
        currentBitmap?.let { ensureAnalysisMatchesBitmap(it) }
    }

    private fun discardPendingWorkingBase() {
        previewJob?.cancel()
        val base = workingBaseBitmap
        if (base != null) {
            currentBitmap = base
            workingBaseBitmap = null
            binding.photoEditorView.setImage(base, false)
        }
        resetPendingSliders()
        refreshActiveSubToolAfterReset()
    }

    private fun resetPendingSliders() {
        bodyAdj = BodyAdjustments()
        activeBodyPresetId = BodyPreset.NONE.id
        activeBrushMode = ManualBrushMode.PUSH
        brushStrength = 0.55f

        faceSlim = 0f
        faceCheekbone = 0f
        faceChin = 0f
        faceHairVolume = 0f
        faceEyes = 0f
        faceNose = 0f
        faceSmile = 0f

        skinSmooth = 0f
        skinBrighten = 0f
        skinDarkCircles = 0f
        skinTeethWhiten = 0f
        skinGlow = 0f
        skinSharpen = 0f

        makeupConfig = MakeupConfig()

        binding.seekBar1.progress = 0
        binding.tvSlider1Value.text = "0%"
        binding.tvActiveSummary.visibility = View.GONE
    }

    private fun refreshActiveSubToolAfterReset() {
        when (activeTab) {
            MainTab.BODY -> selectBodySubTool(activeSubTool)
            MainTab.FACE -> selectFaceSubTool(activeSubTool)
            MainTab.SKIN -> selectSkinSubTool(activeSubTool)
            MainTab.MAKEUP -> selectMakeupSubTool(activeSubTool)
            else -> {}
        }
    }

    private fun pushUndoSnapshot(snapshot: Bitmap) {
        if (undoStack.size >= maxHistory) undoStack.removeFirst()
        undoStack.addLast(snapshot.copy(Bitmap.Config.ARGB_8888, true))
        redoStack.clear()
    }

    private fun performUndo() {
        discardPendingWorkingBase()
        if (undoStack.isEmpty()) {
            toast("Không còn bước để hoàn tác")
            return
        }
        currentBitmap?.let { redoStack.addLast(it.copy(Bitmap.Config.ARGB_8888, true)) }
        val prev = undoStack.removeLast()
        currentBitmap = prev
        binding.photoEditorView.setImage(prev, false)
        ensureAnalysisMatchesBitmap(prev)
    }

    private fun performRedo() {
        discardPendingWorkingBase()
        if (redoStack.isEmpty()) {
            toast("Không còn bước để làm lại")
            return
        }
        currentBitmap?.let { undoStack.addLast(it.copy(Bitmap.Config.ARGB_8888, true)) }
        val next = redoStack.removeLast()
        currentBitmap = next
        binding.photoEditorView.setImage(next, false)
        ensureAnalysisMatchesBitmap(next)
    }

    private fun showAiSettingsDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_ai_settings, null)
        val etApiKey = view.findViewById<EditText>(R.id.etApiKey)
        val spinner = view.findViewById<Spinner>(R.id.spinnerModel)
        val etCustom = view.findViewById<EditText>(R.id.etCustomModel)
        val btnClose = view.findViewById<TextView>(R.id.btnCloseSettings)
        val btnSave = view.findViewById<TextView>(R.id.btnSaveSettings)

        etApiKey.setText(prefs.getString("api_key", ""))
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, GeminiImageClient.SUPPORTED_MODELS)
        spinner.adapter = adapter

        val savedModel = prefs.getString("model_name", GeminiImageClient.SUPPORTED_MODELS.first()).orEmpty()
        val idx = GeminiImageClient.SUPPORTED_MODELS.indexOf(savedModel)
        if (idx >= 0) spinner.setSelection(idx) else etCustom.setText(savedModel)

        val dialog = AlertDialog.Builder(this).setView(view).create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        btnClose.setOnClickListener { dialog.dismiss() }
        btnSave.setOnClickListener {
            val key = etApiKey.text.toString().trim()
            val custom = etCustom.text.toString().trim()
            val chosen = if (custom.isNotEmpty()) custom else spinner.selectedItem.toString()
            prefs.edit()
                .putString("api_key", key)
                .putString("model_name", chosen)
                .apply()
            toast("Đã lưu cài đặt AI ($chosen)")
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun populateSubTools(items: List<Pair<String, String>>, onClick: (String) -> Unit) {
        val dp = resources.displayMetrics.density
        items.forEach { (id, label) ->
            val tv = TextView(this).apply {
                tag = id
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                setBackgroundResource(R.drawable.bg_pill_dark)
                setPadding((14 * dp).toInt(), (7 * dp).toInt(), (14 * dp).toInt(), (7 * dp).toInt())
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = (8 * dp).toInt()
                layoutParams = lp
                setOnClickListener { onClick(id) }
            }
            binding.subToolsContainer.addView(tv)
        }
    }

    private fun populateSecondaryChips(
        items: List<SecondaryChipItem>,
        selectedIds: Set<String>,
        onClick: (String) -> Unit
    ) {
        secondaryToolsContainer.removeAllViews()
        if (items.isEmpty()) {
            secondaryToolsScroll.visibility = View.GONE
            return
        }
        secondaryToolsScroll.visibility = View.VISIBLE
        val dp = resources.displayMetrics.density
        items.forEach { item ->
            val isSel = selectedIds.contains(item.id)
            val tv = TextView(this).apply {
                tag = item.id
                text = formatChipText(item.label, item.dotColor)
                textSize = 11.5f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(context, if (isSel) R.color.accent_pink else R.color.text_primary))
                setBackgroundResource(if (isSel) R.drawable.bg_pill_selected else R.drawable.bg_pill_dark)
                setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = (7 * dp).toInt()
                layoutParams = lp
                setOnClickListener { onClick(item.id) }
            }
            secondaryToolsContainer.addView(tv)
        }
    }

    private fun formatChipText(label: String, dotColor: Int?): CharSequence {
        if (dotColor == null) return label
        val full = if (label.startsWith("● ")) label else "● $label"
        return SpannableString(full).apply {
            setSpan(ForegroundColorSpan(dotColor), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun highlightSecondaryChips(selectedIds: Set<String>) {
        for (i in 0 until secondaryToolsContainer.childCount) {
            val child = secondaryToolsContainer.getChildAt(i) as? TextView ?: continue
            val isSel = selectedIds.contains(child.tag as? String)
            child.setBackgroundResource(if (isSel) R.drawable.bg_pill_selected else R.drawable.bg_pill_dark)
            child.setTextColor(ContextCompat.getColor(this, if (isSel) R.color.accent_pink else R.color.text_primary))
        }
    }

    private fun highlightSubTool(activeId: String) {
        for (i in 0 until binding.subToolsContainer.childCount) {
            val child = binding.subToolsContainer.getChildAt(i) as? TextView ?: continue
            val isSel = child.tag == activeId
            child.setBackgroundResource(if (isSel) R.drawable.bg_pill_selected else R.drawable.bg_pill_dark)
            child.setTextColor(ContextCompat.getColor(this, if (isSel) R.color.accent_pink else R.color.text_primary))
        }
    }

    private fun updateTabHighlights() {
        val tabs = mapOf(
            MainTab.BODY to binding.tabBody,
            MainTab.FACE to binding.tabFace,
            MainTab.SKIN to binding.tabSkin,
            MainTab.MAKEUP to binding.tabMakeup,
            MainTab.ERASE to binding.tabErase,
            MainTab.AI to binding.tabAi
        )
        tabs.forEach { (tab, view) ->
            val sel = tab == activeTab
            view.setTextColor(ContextCompat.getColor(this, if (sel) R.color.accent_pink else R.color.text_secondary))
            view.paint.isFakeBoldText = sel
        }
    }

    private fun setLoading(show: Boolean, msg: String = "Đang xử lý...") {
        binding.loadingOverlay.visibility = if (show) View.VISIBLE else View.GONE
        binding.tvLoadingText.text = msg
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
