package com.classradar.app.net

import android.util.Base64
import com.classradar.app.core.CoreLogic
import com.classradar.app.core.CoreLogic.AppConfig
import com.classradar.app.core.CoreLogic.ClassSession
import com.classradar.app.core.CoreLogic.LiveChapter
import com.classradar.app.core.CoreLogic.TranscriptSegment
import com.classradar.app.core.CoreLogic.VisualAnchor
import com.classradar.app.core.ConvolutionKernelReading
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

object DashScopeClient {

    fun extractAssistantText(responseJson: JSONObject): String {
        val choices = responseJson.optJSONArray("choices") ?: return ""
        if (choices.length() == 0) return ""
        val message = choices.optJSONObject(0)?.optJSONObject("message") ?: return ""
        val content = message.opt("content") ?: return ""
        if (content is String) {
            return content.trim()
        }
        if (content is JSONArray) {
            val sb = StringBuilder()
            for (i in 0 until content.length()) {
                val item = content.opt(i)
                if (item is String) sb.append(item)
                else if (item is JSONObject) sb.append(item.optString("text", ""))
            }
            return sb.toString().trim()
        }
        return ""
    }

    fun testConnection(config: AppConfig): Result<String> {
        if (config.apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("请先填写阿里云百炼 API Key"))
        }
        val payload = JSONObject()
            .put("model", config.chatModel)
            .put("max_tokens", 16)
            .put("temperature", 0)
            .put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", "请只回复“连接正常”四个字。")
                )
            )
        return postChatCompletions(config, payload, readTimeoutMs = 20_000)
            .map { extractAssistantText(it).ifBlank { "连接正常" } }
    }

    fun transcribeAudio(config: AppConfig, audioBytes: ByteArray, mimeType: String = "audio/wav"): Result<String> {
        if (config.apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("未配置阿里云 API Key"))
        }
        val b64 = Base64.encodeToString(audioBytes, Base64.NO_WRAP)
        val dataUri = "data:$mimeType;base64,$b64"

        val contentArr = JSONArray().put(
            JSONObject()
                .put("type", "input_audio")
                .put("input_audio", JSONObject().put("data", dataUri))
        )
        val payload = JSONObject()
            .put("model", config.asrModel)
            .put("stream", false)
            .put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", contentArr)
                )
            )
            .put(
                "asr_options",
                JSONObject()
                    .put("language", "zh")
                    .put("enable_itn", true)
            )

        return postChatCompletions(config, payload, readTimeoutMs = 45_000)
            .map { extractAssistantText(it) }
    }

    data class KernelReadResult(val kernel: List<Int>?, val rawReply: String)

    fun analyzeImage(config: AppConfig, jpegBytes: ByteArray, kind: String): Result<String> {
        val hint = if (kind == "screen_ppt" || kind == "pdf_page") {
            "这是学生正在观看的课件 PPT 截图。请提取页面标题、核心知识点、关键术语与公式，输出简洁要点（不超过 120 字）。"
        } else {
            "这是课堂板书或课件照片。请识别并整理其中的标题、关键术语、结论与数学公式，输出简洁要点（不超过 120 字）。"
        }
        return requestVision(config, jpegBytes, hint, maxTokens = 280)
    }

    fun readConvolutionKernel(config: AppConfig, jpegBytes: ByteArray): Result<KernelReadResult> {
        val hint = """
            请从这张课堂板书或课件照片中提取用于图像滤波的 3×3 整数卷积核（常见标注如卷积核、滤波核、模板、算子、K、H、W、Laplacian、Sobel、锐化、边缘检测等，或单独列出的 3×3 九宫格整数矩阵）。
            要求：
            1. 严格保持原图中的行列顺序与每一个正负号，不要补全或改写数字。
            2. 忽略被处理的输入像素矩阵/图像灰度矩阵；若图中出现多个 3×3 核，提取最核心或最醒目的那个主卷积核。
            3. 只返回 JSON 对象：{"kernel":[[a,b,c],[d,e,f],[g,h,i]]}，所有元素为 -100 到 100 的整数。
            4. 仅当图中完全没有清晰的 3×3 整数矩阵或关键数字模糊不可辨时，才返回 {"kernel":null}。
        """.trimIndent()
        return requestVision(config, jpegBytes, hint, maxTokens = 360, temperature = 0.0)
            .map { raw -> KernelReadResult(ConvolutionKernelReading.parse(raw), raw) }
    }

    private fun requestVision(
        config: AppConfig,
        jpegBytes: ByteArray,
        hint: String,
        maxTokens: Int,
        temperature: Double? = null
    ): Result<String> {
        if (config.apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("未配置阿里云 API Key"))
        }
        val b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val dataUri = "data:image/jpeg;base64,$b64"
        val contentArr = JSONArray()
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", dataUri)))
            .put(JSONObject().put("type", "text").put("text", hint))

        val payload = JSONObject()
            .put("model", config.visionModel.ifBlank { CoreLogic.DEFAULT_VISION_MODEL })
            .put("max_tokens", maxTokens)
            .apply {
                if (temperature != null) put("temperature", temperature)
            }
            .put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", contentArr)
                )
            )

        return postChatCompletions(config, payload, readTimeoutMs = 45_000)
            .map { extractAssistantText(it) }
    }

    fun summarizeClass(
        config: AppConfig,
        courseTitle: String,
        transcript: String,
        extraNotes: String,
        anchors: List<VisualAnchor> = emptyList(),
        template: String = CoreLogic.TEMPLATE_EXAM,
        chapters: List<LiveChapter> = emptyList(),
        pdfTitle: String = "",
        pdfPageCount: Int = 0
    ): Result<String> {
        if (config.apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("请先到「设置」页配置阿里云 API Key"))
        }
        val (sys, usr) = CoreLogic.buildSummaryPrompt(
            courseTitle, transcript, extraNotes, anchors, template, chapters, pdfTitle, pdfPageCount
        )
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", sys))
            .put(JSONObject().put("role", "user").put("content", usr))

        val payload = JSONObject()
            .put("model", config.chatModel)
            .put("temperature", 0.2)
            .put("messages", messages)

        return postChatCompletions(config, payload, readTimeoutMs = 60_000)
            .map { extractAssistantText(it) }
    }

    fun summarizeLiveChapter(
        config: AppConfig,
        courseTitle: String,
        startSec: Int,
        endSec: Int,
        segments: List<TranscriptSegment>,
        anchors: List<VisualAnchor>,
        previousTitles: List<String> = emptyList()
    ): Result<String> {
        if (config.apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("未配置阿里云 API Key"))
        }
        val (sys, usr) = CoreLogic.buildLiveChapterPrompt(
            courseTitle, startSec, endSec, segments, anchors, previousTitles
        )
        val fastModel = if (config.chatModel.startsWith("qwen", ignoreCase = true)) {
            "qwen-turbo"
        } else {
            config.chatModel
        }
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", sys))
            .put(JSONObject().put("role", "user").put("content", usr))

        val payload = JSONObject()
            .put("model", fastModel)
            .put("max_tokens", 260)
            .put("temperature", 0.2)
            .put("messages", messages)

        return postChatCompletions(config, payload, readTimeoutMs = 30_000)
            .map { extractAssistantText(it) }
    }

    fun askOrEditSession(
        config: AppConfig,
        session: ClassSession,
        userPrompt: String,
        mode: String
    ): Result<String> {
        if (config.apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("请先到「设置」页配置阿里云 API Key"))
        }
        val (sys, usr) = CoreLogic.buildFollowUpPrompt(session, userPrompt, mode)
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", sys))
            .put(JSONObject().put("role", "user").put("content", usr))

        val payload = JSONObject()
            .put("model", config.chatModel)
            .put("temperature", 0.25)
            .put("messages", messages)

        return postChatCompletions(config, payload, readTimeoutMs = 60_000)
            .map { extractAssistantText(it) }
    }

    fun askOrEditSession(
        config: AppConfig,
        session: ClassSession,
        userPrompt: String,
        editMode: Boolean
    ): Result<String> =
        askOrEditSession(
            config,
            session,
            userPrompt,
            if (editMode) CoreLogic.QA_MODE_EDIT else CoreLogic.QA_MODE_ASK
        )

    fun generateStudyDeck(config: AppConfig, session: ClassSession): Result<CoreLogic.StudyDeck> {
        if (config.apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("请先到「设置」页配置阿里云 API Key"))
        }
        val (sys, usr) = CoreLogic.buildStudyDeckPrompt(session)
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", sys))
            .put(JSONObject().put("role", "user").put("content", usr))

        val payload = JSONObject()
            .put("model", config.chatModel)
            .put("temperature", 0.25)
            .put("messages", messages)

        return postChatCompletions(config, payload, readTimeoutMs = 60_000)
            .map { extractAssistantText(it) }
            .mapCatching { raw ->
                val deck = CoreLogic.parseStudyDeckResponse(raw)
                if (deck.flashcards.isEmpty() && deck.quizQuestions.isEmpty()) {
                    throw IllegalStateException("未能从模型返回中解析出闪卡或自测题，请重试")
                }
                deck
            }
    }

    private fun postChatCompletions(
        config: AppConfig,
        payload: JSONObject,
        readTimeoutMs: Int
    ): Result<JSONObject> {
        val base = config.baseUrl.trim().trimEnd('/').ifEmpty { CoreLogic.DEFAULT_BASE_URL }
        val endpoint = "$base/chat/completions"
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = readTimeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Authorization", "Bearer ${config.apiKey.trim()}")
            }
            conn.outputStream.use { os ->
                os.write(payload.toString().toByteArray(Charsets.UTF_8))
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bodyText = stream?.let {
                BufferedReader(InputStreamReader(it, Charsets.UTF_8)).use { r -> r.readText() }
            } ?: ""

            val json = try {
                if (bodyText.isNotBlank()) JSONObject(bodyText) else JSONObject()
            } catch (_: Exception) {
                JSONObject().put("raw", bodyText)
            }

            if (code !in 200..299) {
                val errMsg = json.optJSONObject("error")?.optString("message")
                    ?.takeIf { it.isNotBlank() }
                    ?: json.optString("message").takeIf { it.isNotBlank() }
                    ?: "阿里云返回 HTTP $code"
                return Result.failure(IllegalStateException(errMsg))
            }
            Result.success(json)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            conn?.disconnect()
        }
    }
}
