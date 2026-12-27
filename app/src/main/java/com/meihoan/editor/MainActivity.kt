package com.meihoan.editor

import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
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
import com.meihoan.editor.engine.BodyAdjustments
import com.meihoan.editor.engine.BodyReshapeEngine
import com.meihoan.editor.engine.DetectedPerson
import com.meihoan.editor.engine.FaceBeautyEngine
import com.meihoan.editor.engine.InpaintEngine
import com.meihoan.editor.engine.PersonDetector
import com.meihoan.editor.ui.PhotoEditorView
import com.meihoan.editor.util.ImageUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding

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
    private var activeSubTool = "chest"

    // Cumulative Body sliders (0f..1f) — preserved as you switch between Chest/Waist/Hips/Legs/Arms!
    private var bodyWaist = 0f
    private var bodyChest = 0f
    private var bodyHips = 0f
    private var bodyArms = 0f
    private var bodyLegs = 0f
    private var brushSize = 85f

    private var faceSlim = 0f
    private var faceEyes = 0f
    private var faceNose = 0f

    private var skinSmooth = 0f
    private var skinBrighten = 0f
    private var skinSharpen = 0f

    private var makeupLip = 0f
    private var makeupBlush = 0f
    private var makeupBrow = 0f
    private var selectedLipColor = Color.parseColor("#C93B4B")

    private var previewJob: Job? = null
    private val prefs by lazy { getSharedPreferences("meihoan_prefs", Context.MODE_PRIVATE) }

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) loadPhoto(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupTopBar()
        setupCanvasCallbacks()
        setupBottomTabs()
        setupSliders()
        selectMainTab(MainTab.BODY)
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
            if (activeTab == MainTab.BODY && currentBodyAdj().hasAny()) triggerLiveBodyPreview()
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
            val src = currentBitmap
            if (src != null) {
                if (workingBaseBitmap == null) {
                    workingBaseBitmap = src.copy(Bitmap.Config.ARGB_8888, true)
                }
                val warped = BodyReshapeEngine.applyPushWarp(
                    src, sx, sy, ex, ey, radius, 0.55f, personMask, backgroundLockEnabled
                )
                currentBitmap = warped
                binding.photoEditorView.setImage(warped, false)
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
                binding.tvSlider1Value.text = "$progress%"
                if (!fromUser) return
                val v = progress / 100f
                when (activeTab) {
                    MainTab.BODY -> {
                        when (activeSubTool) {
                            "chest" -> bodyChest = v
                            "waist" -> bodyWaist = v
                            "hips" -> bodyHips = v
                            "legs" -> bodyLegs = v
                            "arms" -> bodyArms = v
                        }
                        updateActiveSummaryBadge()
                        triggerLiveBodyPreview()
                    }
                    MainTab.FACE -> {
                        when (activeSubTool) {
                            "face_slim" -> faceSlim = v
                            "face_eyes" -> faceEyes = v
                            "face_nose" -> faceNose = v
                        }
                        triggerLiveFacePreview()
                    }
                    MainTab.SKIN -> {
                        when (activeSubTool) {
                            "skin_smooth" -> skinSmooth = v
                            "skin_bright" -> skinBrighten = v
                            "skin_hd" -> skinSharpen = v
                        }
                        triggerLiveSkinPreview()
                    }
                    MainTab.MAKEUP -> {
                        when (activeSubTool) {
                            "makeup_lip" -> makeupLip = v
                            "makeup_blush" -> makeupBlush = v
                            "makeup_brow" -> makeupBrow = v
                        }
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
                "Không thấy người rõ trong ảnh — bạn vẫn có thể dùng Nắn tay hoặc AI Pro"
            }
            toast(msg)
        }
    }

    private suspend fun analyzeCurrentBitmap(bmp: Bitmap) {
        personMask = withContext(Dispatchers.Default) {
            FaceBeautyEngine.detectPersonMask(bmp)
        }
        detectedPeople = withContext(Dispatchers.Default) {
            PersonDetector.detectAllPeople(bmp)
        }
        selectedPersonIds.clear()
        // Default: select Person 1 (or all if user taps "Tất cả")
        if (detectedPeople.isNotEmpty()) {
            selectedPersonIds.add(detectedPeople.first().id)
        }
        refreshPersonSelectorUi()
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
                if (activeTab == MainTab.BODY && currentBodyAdj().hasAny()) triggerLiveBodyPreview()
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
        if (activeTab == MainTab.BODY && currentBodyAdj().hasAny()) triggerLiveBodyPreview()
        else if (activeTab == MainTab.FACE) triggerLiveFacePreview()
        else if (activeTab == MainTab.MAKEUP) triggerLiveMakeupPreview()
    }

    private fun getSelectedPeople(): List<DetectedPerson> {
        return detectedPeople.filter { selectedPersonIds.contains(it.id) }
    }

    private fun currentBodyAdj(): BodyAdjustments {
        return BodyAdjustments(
            waist = bodyWaist,
            chest = bodyChest,
            hips = bodyHips,
            arms = bodyArms,
            legs = bodyLegs
        )
    }

    private fun updateActiveSummaryBadge() {
        val parts = ArrayList<String>()
        if (bodyChest > 0.01f) parts.add("Ngực +${(bodyChest * 100).toInt()}%")
        if (bodyWaist > 0.01f) parts.add("Eo +${(bodyWaist * 100).toInt()}%")
        if (bodyHips > 0.01f) parts.add("Mông +${(bodyHips * 100).toInt()}%")
        if (bodyLegs > 0.01f) parts.add("Chân +${(bodyLegs * 100).toInt()}%")
        if (bodyArms > 0.01f) parts.add("Bắp tay +${(bodyArms * 100).toInt()}%")

        if (parts.isEmpty()) {
            binding.tvActiveSummary.visibility = View.GONE
        } else {
            binding.tvActiveSummary.visibility = View.VISIBLE
            binding.tvActiveSummary.text = parts.joinToString(" • ")
        }
    }

    private fun selectMainTab(tab: MainTab) {
        commitPendingWorkingBase()
        activeTab = tab
        updateTabHighlights()
        binding.subToolsContainer.removeAllViews()
        binding.sliderRow1.visibility = View.GONE
        binding.sliderRow2.visibility = View.GONE
        binding.actionButtonsRow.visibility = View.GONE
        binding.aiPromptRow.visibility = View.GONE
        binding.tvActiveSummary.visibility = View.GONE

        when (tab) {
            MainTab.BODY -> {
                val items = listOf(
                    "chest" to "Vòng 1 (Ngực)",
                    "waist" to "Eo thon",
                    "hips" to "Vòng 3 (Mông)",
                    "legs" to "Kéo chân",
                    "arms" to "Bắp tay",
                    "push" to "Nắn tay tự do"
                )
                populateSubTools(items) { selectBodySubTool(it) }
                selectBodySubTool("chest")
            }
            MainTab.FACE -> {
                val items = listOf(
                    "face_slim" to "Thon mặt V-Line",
                    "face_eyes" to "Mắt to",
                    "face_nose" to "Gọn mũi"
                )
                populateSubTools(items) { selectFaceSubTool(it) }
                selectFaceSubTool("face_slim")
            }
            MainTab.SKIN -> {
                val items = listOf(
                    "skin_smooth" to "Mịn da",
                    "skin_bright" to "Sáng da",
                    "skin_hd" to "Làm nét HD",
                    "skin_blemish" to "Chấm xóa mụn"
                )
                populateSubTools(items) { selectSkinSubTool(it) }
                selectSkinSubTool("skin_smooth")
            }
            MainTab.MAKEUP -> {
                val items = listOf(
                    "makeup_lip" to "Son môi",
                    "makeup_blush" to "Má hồng",
                    "makeup_brow" to "Kẻ mày",
                    "lip_red" to "Đỏ đất",
                    "lip_peach" to "Hồng đào",
                    "lip_coral" to "Cam san hô",
                    "lip_wine" to "Đỏ rượu"
                )
                populateSubTools(items) { selectMakeupSubTool(it) }
                selectMakeupSubTool("makeup_lip")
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
        activeSubTool = id
        highlightSubTool(id)

        if (id == "push") {
            commitPendingWorkingBase()
            binding.sliderRow1.visibility = View.GONE
            binding.sliderRow2.visibility = View.VISIBLE
            binding.tvSlider2Label.text = "Cỡ cọ"
            binding.actionButtonsRow.visibility = View.VISIBLE
            binding.btnActionReset.visibility = View.GONE
            binding.btnActionSecondary.text = "Hủy vuốt"
            binding.btnActionPrimary.text = "Áp dụng vuốt"
            binding.tvHintLine.text = "Vuốt trực tiếp lên ảnh (2 ngón zoom/kéo)"
            binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.PUSH_WARP
            binding.btnActionSecondary.setOnClickListener { discardPendingWorkingBase() }
            binding.btnActionPrimary.setOnClickListener {
                commitPendingWorkingBase()
                toast("Đã áp dụng nắn tay")
            }
            return
        }

        binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.VIEW_OR_SELECT_PERSON
        binding.sliderRow1.visibility = View.VISIBLE
        binding.sliderRow2.visibility = View.GONE
        binding.actionButtonsRow.visibility = View.VISIBLE
        binding.btnActionReset.visibility = View.VISIBLE
        binding.btnActionSecondary.text = "Lưu nhanh Offline"
        binding.btnActionPrimary.text = "✨ AI Cloud Chân thực"
        binding.tvHintLine.text = "Tự nhận diện người • Kéo % nhiều vùng rồi bấm ✨ AI Cloud để giữ quần áo thật nhất"

        val currentVal = when (id) {
            "chest" -> { binding.tvSlider1Label.text = "Vòng 1"; bodyChest }
            "waist" -> { binding.tvSlider1Label.text = "Eo thon"; bodyWaist }
            "hips" -> { binding.tvSlider1Label.text = "Vòng 3"; bodyHips }
            "legs" -> { binding.tvSlider1Label.text = "Kéo chân"; bodyLegs }
            "arms" -> { binding.tvSlider1Label.text = "Bắp tay"; bodyArms }
            else -> 0f
        }
        binding.seekBar1.progress = (currentVal * 100).toInt()
        binding.tvSlider1Value.text = "${(currentVal * 100).toInt()}%"
        updateActiveSummaryBadge()

        binding.btnActionReset.setOnClickListener { discardPendingWorkingBase() }

        binding.btnActionSecondary.setOnClickListener {
            if (!currentBodyAdj().hasAny()) {
                toast("Hãy kéo ít nhất 1 thanh trượt tỉ lệ trước")
                return@setOnClickListener
            }
            commitPendingWorkingBase()
            toast("Đã lưu chỉnh dáng Offline")
        }

        binding.btnActionPrimary.setOnClickListener {
            val adj = currentBodyAdj()
            if (!adj.hasAny()) {
                toast("Hãy kéo tỉ lệ % (VD: Ngực 50%, Eo 30%...) trước khi gửi AI Cloud")
                return@setOnClickListener
            }
            val cleanBase = workingBaseBitmap ?: currentBitmap ?: return@setOnClickListener
            val selPeople = getSelectedPeople()
            val prompt = GeminiImageClient.buildBodyReshapePrompt(detectedPeople, selPeople, adj)
            runGeminiAiEdit(
                sourceOverride = cleanBase,
                instruction = prompt,
                maskBitmap = null,
                loadingMsg = "✨ AI Cloud đang chỉnh dáng chân thực & giữ quần áo tự nhiên..."
            )
        }
    }

    private fun selectFaceSubTool(id: String) {
        activeSubTool = id
        highlightSubTool(id)
        binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.VIEW_OR_SELECT_PERSON
        binding.sliderRow1.visibility = View.VISIBLE
        binding.sliderRow2.visibility = View.GONE
        binding.actionButtonsRow.visibility = View.VISIBLE
        binding.btnActionReset.visibility = View.GONE
        binding.tvHintLine.text = "Chạm chọn 1 hoặc nhiều người ở trên để chỉnh mặt"

        when (id) {
            "face_slim" -> {
                binding.tvSlider1Label.text = "Thon mặt"
                binding.seekBar1.progress = (faceSlim * 100).toInt()
            }
            "face_eyes" -> {
                binding.tvSlider1Label.text = "Mắt to"
                binding.seekBar1.progress = (faceEyes * 100).toInt()
            }
            "face_nose" -> {
                binding.tvSlider1Label.text = "Gọn mũi"
                binding.seekBar1.progress = (faceNose * 100).toInt()
            }
        }

        binding.btnActionSecondary.text = "Đặt lại"
        binding.btnActionPrimary.text = "Áp dụng mặt"
        binding.btnActionSecondary.setOnClickListener { discardPendingWorkingBase() }
        binding.btnActionPrimary.setOnClickListener {
            commitPendingWorkingBase()
            toast("Đã áp dụng chỉnh khuôn mặt")
        }
    }

    private fun selectSkinSubTool(id: String) {
        activeSubTool = id
        highlightSubTool(id)

        if (id == "skin_blemish") {
            commitPendingWorkingBase()
            binding.sliderRow1.visibility = View.GONE
            binding.sliderRow2.visibility = View.VISIBLE
            binding.tvSlider2Label.text = "Cỡ chấm"
            binding.actionButtonsRow.visibility = View.GONE
            binding.tvHintLine.text = "Zoom 2 ngón rồi chạm trực tiếp vào nốt mụn"
            binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.BLEMISH_TAP
            return
        }

        binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.VIEW_OR_SELECT_PERSON
        binding.sliderRow1.visibility = View.VISIBLE
        binding.sliderRow2.visibility = View.GONE
        binding.actionButtonsRow.visibility = View.VISIBLE
        binding.btnActionReset.visibility = View.GONE
        binding.tvHintLine.text = "Mịn da giữ nét tóc & mắt, làm nét HD"

        when (id) {
            "skin_smooth" -> {
                binding.tvSlider1Label.text = "Mịn da"
                binding.seekBar1.progress = (skinSmooth * 100).toInt()
            }
            "skin_bright" -> {
                binding.tvSlider1Label.text = "Sáng da"
                binding.seekBar1.progress = (skinBrighten * 100).toInt()
            }
            "skin_hd" -> {
                binding.tvSlider1Label.text = "Nét HD"
                binding.seekBar1.progress = (skinSharpen * 100).toInt()
            }
        }

        binding.btnActionSecondary.text = "Đặt lại"
        binding.btnActionPrimary.text = "Áp dụng da"
        binding.btnActionSecondary.setOnClickListener { discardPendingWorkingBase() }
        binding.btnActionPrimary.setOnClickListener {
            commitPendingWorkingBase()
            toast("Đã áp dụng chỉnh da")
        }
    }

    private fun selectMakeupSubTool(id: String) {
        when (id) {
            "lip_red" -> { selectedLipColor = Color.parseColor("#B83242"); if (makeupLip < 0.2f) makeupLip = 0.45f; triggerLiveMakeupPreview(); toast("Son: Đỏ đất"); return }
            "lip_peach" -> { selectedLipColor = Color.parseColor("#E86A82"); if (makeupLip < 0.2f) makeupLip = 0.45f; triggerLiveMakeupPreview(); toast("Son: Hồng đào"); return }
            "lip_coral" -> { selectedLipColor = Color.parseColor("#E85C4A"); if (makeupLip < 0.2f) makeupLip = 0.45f; triggerLiveMakeupPreview(); toast("Son: Cam san hô"); return }
            "lip_wine" -> { selectedLipColor = Color.parseColor("#7D1D36"); if (makeupLip < 0.2f) makeupLip = 0.45f; triggerLiveMakeupPreview(); toast("Son: Đỏ rượu"); return }
        }

        activeSubTool = id
        highlightSubTool(id)
        binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.VIEW_OR_SELECT_PERSON
        binding.sliderRow1.visibility = View.VISIBLE
        binding.sliderRow2.visibility = View.GONE
        binding.actionButtonsRow.visibility = View.VISIBLE
        binding.btnActionReset.visibility = View.GONE
        binding.tvHintLine.text = "Trang điểm tự động bám viền môi & má theo người đã chọn"

        when (id) {
            "makeup_lip" -> { binding.tvSlider1Label.text = "Son môi"; binding.seekBar1.progress = (makeupLip * 100).toInt() }
            "makeup_blush" -> { binding.tvSlider1Label.text = "Má hồng"; binding.seekBar1.progress = (makeupBlush * 100).toInt() }
            "makeup_brow" -> { binding.tvSlider1Label.text = "Kẻ mày"; binding.seekBar1.progress = (makeupBrow * 100).toInt() }
        }

        binding.btnActionSecondary.text = "Đặt lại"
        binding.btnActionPrimary.text = "Áp dụng Makeup"
        binding.btnActionSecondary.setOnClickListener { discardPendingWorkingBase() }
        binding.btnActionPrimary.setOnClickListener {
            commitPendingWorkingBase()
            toast("Đã áp dụng trang điểm")
        }
    }

    private fun selectEraseMode() {
        activeSubTool = "erase_brush"
        highlightSubTool("erase_brush")
        binding.photoEditorView.touchMode = PhotoEditorView.TouchMode.ERASE_MASK
        binding.sliderRow1.visibility = View.GONE
        binding.sliderRow2.visibility = View.VISIBLE
        binding.tvSlider2Label.text = "Cỡ cọ xóa"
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
                    analyzeCurrentBitmap(res.bitmap)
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
        val adj = currentBodyAdj()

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
        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            delay(55)
            val result = withContext(Dispatchers.Default) {
                FaceBeautyEngine.applyFaceReshapeMulti(
                    base, faces, faceSlim, faceEyes, faceNose, personMask, backgroundLockEnabled
                )
            }
            currentBitmap = result
            binding.photoEditorView.setImage(result, false)
        }
    }

    private fun triggerLiveSkinPreview() {
        val base = ensureWorkingBase() ?: return
        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            delay(60)
            val result = withContext(Dispatchers.Default) {
                FaceBeautyEngine.applySkinAndHd(base, skinSmooth, skinBrighten, skinSharpen, personMask)
            }
            currentBitmap = result
            binding.photoEditorView.setImage(result, false)
        }
    }

    private fun triggerLiveMakeupPreview() {
        val base = ensureWorkingBase() ?: return
        val faces = getSelectedPeople().mapNotNull { it.face }
        if (faces.isEmpty()) return
        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            delay(40)
            val result = withContext(Dispatchers.Default) {
                FaceBeautyEngine.applyMakeupMulti(base, faces, selectedLipColor, makeupLip, makeupBlush, makeupBrow)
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

    private fun commitPendingWorkingBase() {
        val base = workingBaseBitmap ?: return
        pushUndoSnapshot(base)
        workingBaseBitmap = null
        resetPendingSliders()
    }

    private fun discardPendingWorkingBase() {
        val base = workingBaseBitmap ?: return
        currentBitmap = base
        workingBaseBitmap = null
        resetPendingSliders()
        binding.photoEditorView.setImage(base, false)
    }

    private fun resetPendingSliders() {
        bodyWaist = 0f; bodyChest = 0f; bodyHips = 0f; bodyArms = 0f; bodyLegs = 0f
        faceSlim = 0f; faceEyes = 0f; faceNose = 0f
        skinSmooth = 0f; skinBrighten = 0f; skinSharpen = 0f
        makeupLip = 0f; makeupBlush = 0f; makeupBrow = 0f
        binding.seekBar1.progress = 0
        binding.tvSlider1Value.text = "0%"
        binding.tvActiveSummary.visibility = View.GONE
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
    }

    private fun performRedo() {
        if (redoStack.isEmpty()) {
            toast("Không còn bước để làm lại")
            return
        }
        currentBitmap?.let { undoStack.addLast(it.copy(Bitmap.Config.ARGB_8888, true)) }
        val next = redoStack.removeLast()
        currentBitmap = next
        binding.photoEditorView.setImage(next, false)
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
