package com.classradar.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.classradar.app.core.ImageConvolution
import com.classradar.app.data.AppRepository
import com.classradar.app.net.DashScopeClient
import com.classradar.app.ui.ConvolutionImages
import com.classradar.app.ui.ConvolutionImages.GrayImage
import com.classradar.app.ui.ConvolutionPixelView
import com.classradar.app.ui.UiStyle
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

class ConvolutionActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_BOARD = "board_path"
        const val EXTRA_SOURCE = "source_label"
        const val EXTRA_SESSION_ID = "experiment_session_id"
        const val EXTRA_REPLAY_TIME = "experiment_replay_time"
    }

    class ExperimentState : ViewModel() {
        var coefficients: List<String>? = null
        var baseline: List<Int>? = null
        var recognitionStatus = ""
        var image = ConvolutionImages.sample()
        var photoLabel = "内置样图"
        var prediction: Int? = null
        var result: Comparison? = null
        var showBaseline = false
        var pixel: Pair<Int, Int>? = null
        var challengeInput = ""
        var challengeFeedback = ""
        var challengeStatus = 0
        var challengeExplanation = ""
        var challengeShowExplanation = false
        var lastCheckedCenter: Int? = null
    }

    data class Comparison(
        val baseline: List<Int>,
        val current: List<Int>,
        val baselineImage: GrayImage,
        val currentImage: GrayImage
    )

    private lateinit var state: ExperimentState
    private lateinit var scrollView: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var cells: List<EditText>
    private lateinit var baselineInfo: TextView
    private var recognizeButton: MaterialButton? = null
    private lateinit var compareButton: MaterialButton
    private lateinit var runButton: MaterialButton
    private val calculationTypeface get() = if (isBraun) Typeface.MONOSPACE else Typeface.DEFAULT
    private lateinit var predictionRadios: RadioGroup
    private lateinit var predictionIds: List<Int>
    private lateinit var inputPreview: ConvolutionPixelView
    private lateinit var outputPreview: ConvolutionPixelView
    private lateinit var predictionResult: TextView
    private lateinit var operationStatus: TextView
    private lateinit var outputLabel: TextView
    private lateinit var photoInfo: TextView
    private lateinit var pixelCalculation: TextView
    private lateinit var challengePanel: LinearLayout
    private lateinit var challengeAnswerInput: EditText
    private lateinit var challengeFeedbackCard: LinearLayout
    private lateinit var challengeFeedbackText: TextView
    private lateinit var challengeToggleExplainBtn: MaterialButton
    private lateinit var challengeApplyBtn: MaterialButton
    private lateinit var challengeExplanationText: TextView
    private var fillingCells = false
    private var imageChanging = false
    private var running = false
    private var recognizing = false
    private var inputBitmap: Bitmap? = null
    private var sampleShown: GrayImage? = null
    private var renderedComparison: Comparison? = null
    private var baselineBitmap: Bitmap? = null
    private var currentBitmap: Bitmap? = null
    private val boardPath by lazy { intent.getStringExtra(EXTRA_BOARD) }
    private val isBraun by lazy { UiStyle.isBraun(this) }

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) replacePhoto("相册照片") { ConvolutionImages.decode(contentResolver, uri) }
    }

    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) replacePhoto("刚拍的照片") {
            try {
                ConvolutionImages.fromBitmap(bitmap)
            } finally {
                bitmap.recycle()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        UiStyle.applyNavigationBarContrast(window)
        state = ViewModelProvider(this)[ExperimentState::class.java]
        if (state.coefficients == null) {
            state.baseline = if (boardPath == null) ImageConvolution.EDGE_KERNEL else null
            state.coefficients = state.baseline?.map(Int::toString) ?: List(9) { "" }
            state.recognitionStatus = if (boardPath == null) {
                "示例从八邻域边缘检测核开始。试着把中心的 8 改成 9。"
            } else {
                "识别或手填九个系数，核对行列及负号后保存为对照核。"
            }
        } else if (state.recognitionStatus == "正在上传板书照片并识别卷积核…") {
            state.recognitionStatus = "识别因页面重新加载而中断，可以重试。"
        }
        buildScreen()
        showResult()
    }

    private fun buildScreen() {
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(32))
        }
        scrollView = ScrollView(this).apply {
            id = R.id.convolutionScroll
            isFillViewport = true
            setBackgroundColor(getColor(R.color.bg))
            addView(content, MATCH_PARENT, WRAP_CONTENT)
        }
        setContentView(scrollView)

        addButton(content, "返回课堂") { finish() }
        addText(content, "卷积实验", 26f).apply {
            typeface = Typeface.create(
                if (isBraun) "sans-serif-medium" else "sans-serif-light",
                Typeface.NORMAL
            )
        }
        addText(content, intent.getStringExtra(EXTRA_SOURCE) ?: "示例 · 八邻域边缘检测", 14f)
        if (intent.hasExtra(EXTRA_REPLAY_TIME)) {
            addButton(content, "回听这页板书") {
                setResult(RESULT_OK, Intent().apply {
                    putExtra(EXTRA_SESSION_ID, intent.getStringExtra(EXTRA_SESSION_ID))
                    putExtra(EXTRA_REPLAY_TIME, intent.getIntExtra(EXTRA_REPLAY_TIME, 0))
                })
                finish()
            }
        }
        boardPath?.let { path ->
            val evidence = ImageView(this).apply {
                contentDescription = "原始板书照片"
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            content.addView(evidence, MATCH_PARENT, dp(180))
            lifecycleScope.launch {
                val bitmap = withContext(Dispatchers.IO) { loadBoardPreview(path) }
                if (bitmap != null) evidence.setImageBitmap(bitmap)
                else evidence.visibility = View.GONE
            }
            recognizeButton = addButton(content, "AI 识别板书卷积核") { recognizeBoard(path) }
            updateRecognizeButton()
            addText(content, "识别会使用设置中的服务处理这页板书。", 13f)
        }

        addText(content, "3×3 卷积核", 19f)
        baselineInfo = addText(content, "", 14f)
        val fields = ArrayList<EditText>(9)
        repeat(3) { row ->
            val line = addRow(content)
            repeat(3) { col ->
                val index = row * 3 + col
                val field = EditText(this).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
                    filters = arrayOf(InputFilter.LengthFilter(4))
                    gravity = android.view.Gravity.CENTER
                    isSingleLine = true
                    hint = "—"
                    contentDescription = "第 ${row + 1} 行第 ${col + 1} 列"
                    setText(state.coefficients?.get(index).orEmpty())
                    setTextColor(getColor(R.color.ink))
                    setHintTextColor(getColor(R.color.muted))
                    minHeight = dp(48)
                    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                    if (isBraun) {
                        background = AppCompatResources.getDrawable(this@ConvolutionActivity, R.drawable.bg_input)
                        setPadding(dp(6), dp(9), dp(6), dp(9))
                        typeface = Typeface.MONOSPACE
                    }
                    doAfterTextChanged { value ->
                        if (!fillingCells) {
                            state.coefficients = state.coefficients?.toMutableList()?.apply {
                                this[index] = value.toString()
                            }
                            invalidateResult()
                        }
                    }
                }
                val lp = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (isBraun) {
                        setMargins(dp(3), dp(3), dp(3), dp(3))
                    }
                }
                line.addView(field, lp)
                fields.add(field)
            }
        }
        cells = fields
        addButton(content, "核对完成，保存为对照核") {
            val kernel = readCells() ?: return@addButton
            state.baseline = kernel
            state.recognitionStatus = "对照核已保存。修改任意系数后，查看两次计算的差异。"
            invalidateResult()
        }
        updateBaselineInfo()

        addText(content, "实验照片", 19f)
        photoInfo = addText(content, "", 14f)
        val photoButtons = addRow(content)
        addButton(photoButtons, "选择照片", weight = true) { pickPhoto.launch("image/*") }
        addButton(photoButtons, "现场拍照", weight = true) {
            try {
                takePhoto.launch(null)
            } catch (_: ActivityNotFoundException) {
                operationStatus.text = "没有可用的相机应用，请从相册选择照片。"
            }
        }

        addText(content, "先预测", 19f)
        addText(content, "用当前卷积核处理灰度为 80 的平坦区域，结果会怎样？", 15f)
        predictionRadios = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val options = listOf("变暗", "保留原亮度", "变亮")
        val ids = options.map { label ->
            val option = RadioButton(this).apply {
                id = View.generateViewId()
                text = label
            }
            predictionRadios.addView(option)
            option.id
        }
        this.predictionIds = ids
        state.prediction?.let { predictionRadios.check(ids[it]) }
        predictionRadios.setOnCheckedChangeListener { _, checkedId ->
            state.prediction = ids.indexOf(checkedId).takeIf { it >= 0 }
            invalidateResult()
        }
        content.addView(predictionRadios)
        runButton = stylePrimaryEqualsKey(addButton(content, "运行实验", primary = true) { runExperiment() })
        operationStatus = addText(content, "", 14f).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        predictionResult = addText(content, "", 15f)
        val previews = addRow(content)
        val inputColumn = addPreviewColumn(previews)
        val outputColumn = addPreviewColumn(previews)
        addText(inputColumn, "原图（灰度）", 14f)
        outputLabel = addText(outputColumn, "当前结果", 14f)
        inputPreview = addPixelView(inputColumn, "原图，点选一个像素")
        outputPreview = addPixelView(outputColumn, "滤波结果，点选一个像素")
        compareButton = addButton(content, "查看对照结果") {
            state.showBaseline = !state.showBaseline
            showResult()
        }
        pixelCalculation = addText(content, "", 15f).apply { typeface = calculationTypeface }
        addText(content, "按核的显示顺序计算。图像边缘延用最近像素，输出限制在 0–255。", 13f)

        challengePanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(challengePanel, MATCH_PARENT, WRAP_CONTENT)
        addText(challengePanel, "换个卷积核，自己试", 19f)
        addText(challengePanel, "上下左右是 −1，四角是 0。填一个中心值，使灰度 80 的平坦区域仍保持 80。", 15f)
        addText(challengePanel, " 0   −1    0\n−1    ?   −1\n 0   −1    0", 16f).apply {
            typeface = Typeface.MONOSPACE
        }
        challengeAnswerInput = EditText(this).apply {
            hint = "中心系数"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            filters = arrayOf(InputFilter.LengthFilter(4))
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_DONE
            background = AppCompatResources.getDrawable(this@ConvolutionActivity, R.drawable.bg_input)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextColor(getColor(R.color.ink))
            setHintTextColor(getColor(R.color.muted))
            typeface = calculationTypeface
            minHeight = dp(48)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setText(state.challengeInput)
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    checkChallengeAnswer()
                    true
                } else {
                    false
                }
            }
            doAfterTextChanged {
                val text = it.toString()
                state.challengeInput = text
                error = null
                val normalized = parseSignedCoefficient(text)
                if (state.challengeStatus != 0 && normalized != state.lastCheckedCenter) {
                    state.challengeStatus = 0
                    state.challengeFeedback = ""
                    state.challengeExplanation = ""
                    state.challengeShowExplanation = false
                    renderChallengeFeedback()
                }
            }
        }
        challengePanel.addView(challengeAnswerInput, MATCH_PARENT, WRAP_CONTENT)
        stylePrimaryEqualsKey(addButton(challengePanel, "检验我的答案", primary = true) { checkChallengeAnswer() })

        challengeFeedbackCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        challengePanel.addView(
            challengeFeedbackCard,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) }
        )
        challengeFeedbackText = addText(challengeFeedbackCard, "", 15f).apply {
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(4))
        }
        val challengeActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        challengeFeedbackCard.addView(
            challengeActions,
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) }
        )
        challengeToggleExplainBtn = addButton(challengeActions, "查看解析", weight = true) {
            state.challengeShowExplanation = !state.challengeShowExplanation
            renderChallengeFeedback()
            if (state.challengeShowExplanation) {
                scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
            }
        }
        challengeApplyBtn = addButton(challengeActions, "代入实验图运行", weight = true) {
            applyChallengeKernelToExperiment()
        }
        challengeExplanationText = addText(challengeFeedbackCard, "", 14f).apply {
            setTextColor(getColor(R.color.muted))
            setPadding(0, dp(8), 0, 0)
        }
        renderChallengeFeedback()
    }

    private fun checkChallengeAnswer() {
        val raw = challengeAnswerInput.text.toString()
        state.challengeInput = raw
        val center = parseSignedCoefficient(raw)
        if (center == null) {
            challengeAnswerInput.error = "请输入 −100 到 100 的整数"
            challengeAnswerInput.requestFocus()
            Toast.makeText(this, "请输入 −100 到 100 的整数", Toast.LENGTH_SHORT).show()
            return
        }
        challengeAnswerInput.error = null
        hideKeyboard(challengeAnswerInput)

        val kernel = ImageConvolution.CROSS_SHARPEN_KERNEL.toMutableList().apply { this[4] = center }
        val pixel = ImageConvolution.inspect(IntArray(9) { 80 }, 3, 3, kernel, 1, 1)
        val correct = pixel.outputValue == 80
        state.lastCheckedCenter = center
        state.challengeStatus = if (correct) 1 else -1
        state.challengeShowExplanation = false
        state.challengeFeedback = if (correct) {
            "✓ 回答正确！中心填 $center 可使灰度 80 的平坦区域保持不变。"
        } else {
            "✗ 回答不正确，请调整中心系数后再试一次。"
        }
        state.challengeExplanation = if (correct) {
            "解析：上下左右四个 −1 的和为 −4，中心填 $center 后九个系数总和为 1；平坦区域计算 80 × 1 = 80，亮度保持不变。"
        } else {
            "解析：当前九个系数之和为 ${kernel.sum()}（四个 −1 加中心 $center），灰度 80 的平坦区域计算为 80 × ${kernel.sum()} = ${pixel.rawValue}（限幅后输出 ${pixel.outputValue}）。要使平坦区域保持 80，九个系数总和应为 1。"
        }
        renderChallengeFeedback()
        Toast.makeText(this, if (correct) "✓ 回答正确！" else "✗ 回答不正确，再试试", Toast.LENGTH_SHORT).show()
        scrollView.post { scrollView.fullScroll(View.FOCUS_DOWN) }
    }

    private fun renderChallengeFeedback() {
        if (state.challengeStatus == 0) {
            challengeFeedbackCard.visibility = View.GONE
            return
        }
        challengeFeedbackCard.visibility = View.VISIBLE
        val isCorrect = state.challengeStatus > 0
        val statusColor = getColor(if (isCorrect) R.color.green else R.color.red)
        val accent = if (isCorrect && isBraun) UiStyle.BRAUN_LED_GREEN else statusColor
        challengeFeedbackCard.background = GradientDrawable().apply {
            setColor(getColor(R.color.surface))
            setStroke(dp(2), accent)
            cornerRadius = dp(12).toFloat()
        }
        challengeFeedbackText.text = state.challengeFeedback
        challengeFeedbackText.setTextColor(statusColor)
        challengeToggleExplainBtn.text = if (state.challengeShowExplanation) "收起解析" else "查看解析"
        challengeExplanationText.text = state.challengeExplanation
        challengeExplanationText.visibility = if (state.challengeShowExplanation) View.VISIBLE else View.GONE
    }

    private fun applyChallengeKernelToExperiment() {
        val center = state.lastCheckedCenter ?: parseSignedCoefficient(challengeAnswerInput.text.toString()) ?: return
        val kernel = ImageConvolution.CROSS_SHARPEN_KERNEL.toMutableList().apply { this[4] = center }
        if (state.baseline == null) {
            state.baseline = ImageConvolution.EDGE_KERNEL
        }
        if (state.prediction == null) {
            predictionRadios.check(predictionIds[1])
        }
        state.coefficients = kernel.map(Int::toString)
        fillingCells = true
        cells.zip(kernel).forEach { (field, value) ->
            field.error = null
            field.setText(getString(R.string.convolution_coefficient, value))
        }
        fillingCells = false
        invalidateResult()
        updateBaselineInfo()
        runExperiment()
        scrollView.post { scrollView.smoothScrollTo(0, runButton.top) }
    }

    private fun recognizeBoard(path: String) {
        if (recognizing) return
        val config = AppRepository(this).loadConfig()
        if (config.apiKey.isBlank()) {
            state.recognitionStatus = "请先在「设置」中配置阿里云 API Key，或直接手填九个系数。"
            updateBaselineInfo()
            Toast.makeText(this, "请先在「设置」中配置阿里云 API Key", Toast.LENGTH_SHORT).show()
            return
        }
        recognizing = true
        updateRecognizeButton()
        val startingDraft = state.coefficients
        val startingBaseline = state.baseline
        state.recognitionStatus = "正在上传板书照片并识别卷积核…"
        updateBaselineInfo()
        lifecycleScope.launch {
            val read = withContext(Dispatchers.IO) {
                runCatching {
                    val jpegBytes = prepareBoardJpeg(path)
                    DashScopeClient.readConvolutionKernel(config, jpegBytes).getOrThrow()
                }
            }
            recognizing = false
            updateRecognizeButton()
            val outcome = read.getOrNull()
            val kernel = outcome?.kernel
            state.recognitionStatus = when {
                state.coefficients !== startingDraft || state.baseline !== startingBaseline ->
                    "识别期间已有手动编辑。已保留你的输入。"
                read.isFailure -> {
                    val detail = read.exceptionOrNull()?.message?.trim()?.take(80)
                    val suffix = if (detail.isNullOrBlank()) "" else "（$detail）"
                    Toast.makeText(this@ConvolutionActivity, "板书识别失败$suffix", Toast.LENGTH_SHORT).show()
                    "板书识别未完成$suffix。请检查网络和设置，或手填。"
                }
                kernel == null -> {
                    val raw = outcome?.rawReply?.trim().orEmpty()
                    val snippet = raw.replace(Regex("\\s+"), " ").take(60)
                    if (raw.isEmpty() || raw.contains("null", ignoreCase = true)) {
                        "未在板书中识别到清晰的 3×3 整数卷积核，请核对照片清晰度后重试或手填。"
                    } else {
                        "未解析到 3×3 整数卷积核（模型返回：$snippet）。请核对照片或手填。"
                    }
                }
                else -> {
                    state.coefficients = kernel.map(Int::toString)
                    state.baseline = null
                    fillingCells = true
                    cells.zip(kernel).forEach { (field, value) ->
                        field.error = null
                        field.setText(getString(R.string.convolution_coefficient, value))
                    }
                    fillingCells = false
                    invalidateResult()
                    Toast.makeText(this@ConvolutionActivity, "AI 已识别并填入候选卷积核", Toast.LENGTH_SHORT).show()
                    "✓ AI 已识别并填入候选核，请对照原图核对九个数及负号，再保存为对照核。"
                }
            }
            updateBaselineInfo()
        }
    }

    private fun prepareBoardJpeg(path: String): ByteArray {
        val file = File(path)
        require(file.isFile && file.length() > 0) { "板书图片文件不存在或为空" }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "无法读取板书图片格式" }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1600) sample *= 2
        val decoded = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
            inSampleSize = sample
        }) ?: error("板书图片解码失败")
        var scaled: Bitmap? = null
        return try {
            val longest = maxOf(decoded.width, decoded.height)
            val target = if (longest > 1600) {
                val ratio = 1600f / longest
                val w = (decoded.width * ratio).toInt().coerceAtLeast(1)
                val h = (decoded.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(decoded, w, h, true).also { scaled = it }
            } else {
                decoded
            }
            ByteArrayOutputStream().use { out ->
                check(target.compress(Bitmap.CompressFormat.JPEG, 90, out)) { "板书图片压缩失败" }
                out.toByteArray()
            }
        } finally {
            if (scaled != null && scaled !== decoded) scaled?.recycle()
            decoded.recycle()
        }
    }

    private fun updateRecognizeButton() {
        recognizeButton?.isEnabled = !recognizing
        recognizeButton?.text = if (recognizing) "正在识别板书…" else "AI 识别板书卷积核"
    }

    private fun hideKeyboard(target: View? = currentFocus) {
        target?.let {
            getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(it.windowToken, 0)
            it.clearFocus()
        }
    }

    private fun parseSignedCoefficient(text: String): Int? {
        val normalized = text
            .replace('\u2212', '-')
            .replace('\u2013', '-')
            .replace('\u2014', '-')
            .replace('\uFF0D', '-')
            .trim()
        return normalized.toIntOrNull()?.takeIf { it in -100..100 }
    }

    private fun loadBoardPreview(path: String): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, options)
        if (options.outWidth <= 0 || options.outHeight <= 0) return null
        var sample = 1
        while (maxOf(options.outWidth, options.outHeight) / sample > 1200) sample *= 2
        return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply {
            inSampleSize = sample
        })
    }

    private fun replacePhoto(label: String, load: () -> GrayImage?) {
        if (imageChanging) return
        imageChanging = true
        updateRunButton()
        lifecycleScope.launch {
            val photo = withContext(Dispatchers.IO) { runCatching(load).getOrNull() }
            imageChanging = false
            if (photo == null) {
                operationStatus.text = "无法读取此照片，请换一张重试。"
                updateRunButton()
                return@launch
            }
            state.image = photo
            state.photoLabel = label
            state.pixel = null
            invalidateResult()
            updateRunButton()
        }
    }

    private fun readCells(): List<Int>? {
        return cells.map { field ->
            val value = parseSignedCoefficient(field.text.toString())
            if (value == null) {
                field.error = "请输入 −100 到 100 的整数"
                field.requestFocus()
                return null
            }
            field.error = null
            value
        }
    }

    private fun runExperiment() {
        if (running || imageChanging) return
        val current = readCells() ?: return
        val baseline = state.baseline
        if (baseline == null || state.prediction == null) {
            operationStatus.text = if (baseline == null) "请先核对并保存对照核。" else "请选择你预测的亮度变化。"
            return
        }
        val photo = state.image
        val draft = state.coefficients
        val predicted = state.prediction
        hideKeyboard()
        operationStatus.text = ""
        running = true
        updateRunButton()
        lifecycleScope.launch {
            val comparison = withContext(Dispatchers.Default) {
                val before = photo.copy(pixels = ImageConvolution.apply(photo.pixels, photo.width, photo.height, baseline))
                val after = if (current == baseline) before else {
                    photo.copy(pixels = ImageConvolution.apply(photo.pixels, photo.width, photo.height, current))
                }
                Comparison(baseline, current, before, after)
            }
            running = false
            if (state.image === photo && state.coefficients === draft &&
                state.baseline === baseline && state.prediction == predicted
            ) {
                state.result = comparison
                state.showBaseline = false
                state.pixel = state.pixel ?: (photo.width / 2 to photo.height / 2)
            }
            updateRunButton()
            showResult()
        }
    }

    private fun updateRunButton() {
        runButton.isEnabled = !running && !imageChanging
        runButton.text = when {
            imageChanging -> "正在读取照片…"
            running -> "正在计算…"
            else -> "运行实验"
        }
    }

    private fun invalidateResult() {
        state.result = null
        state.showBaseline = false
        operationStatus.text = ""
        showResult()
    }

    private fun updateBaselineInfo() {
        baselineInfo.text = state.baseline?.let {
            getString(R.string.convolution_baseline_status, state.recognitionStatus, it.sum())
        } ?: state.recognitionStatus
    }

    private fun showResult() {
        val image = state.image
        if (sampleShown !== image) {
            sampleShown = image
            inputBitmap = ConvolutionImages.bitmap(image)
        }
        photoInfo.text = getString(R.string.convolution_photo_size, state.photoLabel, image.width, image.height)
        val comparison = state.result
        if (renderedComparison !== comparison) {
            renderedComparison = comparison
            baselineBitmap = comparison?.let { ConvolutionImages.bitmap(it.baselineImage) }
            currentBitmap = comparison?.let {
                if (it.currentImage === it.baselineImage) baselineBitmap else ConvolutionImages.bitmap(it.currentImage)
            }
        }
        val (x, y) = state.pixel ?: (null to null)
        inputPreview.show(inputBitmap, x, y)
        outputPreview.show(if (state.showBaseline) baselineBitmap else currentBitmap, x, y)
        outputLabel.text = when {
            comparison == null -> "等待运行"
            state.showBaseline -> "对照结果"
            else -> "当前结果"
        }
        compareButton.visibility = if (comparison == null) View.GONE else View.VISIBLE
        compareButton.text = if (state.showBaseline) "查看当前结果" else "查看对照结果"
        challengePanel.visibility = if (comparison == null) View.GONE else View.VISIBLE
        renderChallengeFeedback()
        updatePredictionResult()
        updatePixelCalculation()
    }

    private fun updatePredictionResult() {
        val current = state.result?.current
        val predicted = state.prediction
        predictionResult.text = if (current == null || predicted == null) "" else {
            val raw = current.sum() * 80
            val value = raw.coerceIn(0, 255)
            val actual = value.compareTo(80) + 1
            val lead = if (actual == predicted) "预测正确" else "再核对系数和"
            "$lead。灰度 80 × 系数和 ${current.sum()} = $raw，输出 $value。"
        }
        predictionResult.visibility = if (predictionResult.text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun updatePixelCalculation() {
        val (x, y) = state.pixel ?: run {
            pixelCalculation.text = "运行后可点图中任意像素，查看计算过程。"
            return
        }
        val comparison = state.result ?: run {
            pixelCalculation.text = getString(R.string.convolution_selected_pixel, x + 1, y + 1)
            return
        }
        val kernel = if (state.showBaseline) comparison.baseline else comparison.current
        val photo = state.image
        val pixel = ImageConvolution.inspect(photo.pixels, photo.width, photo.height, kernel, x, y)
        val lines = (0 until 3).joinToString("\n") { row ->
            (row * 3 until row * 3 + 3).joinToString("  +  ") { i -> "${pixel.values[i]}×(${kernel[i]})" }
        }
        pixelCalculation.text = getString(
            R.string.convolution_pixel_formula, x + 1, y + 1, lines, pixel.rawValue, pixel.outputValue
        )
    }

    private fun addPixelView(parent: LinearLayout, description: String): ConvolutionPixelView {
        return ConvolutionPixelView(this).apply {
            contentDescription = description
            background = AppCompatResources.getDrawable(this@ConvolutionActivity, R.drawable.bg_input)
            onPixelSelected = { x, y ->
                state.pixel = x to y
                showResult()
            }
            parent.addView(this, MATCH_PARENT, dp(150))
        }
    }

    private fun addPreviewColumn(parent: LinearLayout): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val params = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
            if (parent.childCount > 0) params.marginStart = dp(8)
            parent.addView(this, params)
        }

    private fun addRow(parent: LinearLayout): LinearLayout =
        LinearLayout(this).apply { parent.addView(this, MATCH_PARENT, WRAP_CONTENT) }

    private fun addText(parent: LinearLayout, value: String, size: Float): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(getColor(R.color.ink))
            setPadding(0, dp(5), 0, dp(5))
            parent.addView(this, MATCH_PARENT, WRAP_CONTENT)
        }

    private fun addButton(
        parent: LinearLayout,
        label: String,
        primary: Boolean = false,
        weight: Boolean = false,
        onClick: () -> Unit
    ): MaterialButton = MaterialButton(
        this, null, if (primary) com.google.android.material.R.attr.materialButtonStyle
        else com.google.android.material.R.attr.materialButtonOutlinedStyle
    ).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
        val params = if (weight) LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        else LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        if (weight && parent.childCount > 0) params.marginStart = dp(8)
        parent.addView(this, params)
    }

    private fun stylePrimaryEqualsKey(button: MaterialButton): MaterialButton = button.apply {
        if (isBraun) {
            backgroundTintList = ColorStateList.valueOf(UiStyle.BRAUN_YELLOW)
            setTextColor(UiStyle.BRAUN_INK)
            cornerRadius = dp(10)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()
}
