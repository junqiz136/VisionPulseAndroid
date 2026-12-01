package com.visionpulse.ai

import android.graphics.Bitmap
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

data class VisionAnalysisResult(
    val title: String,
    val body: String,
    val latencyMs: Long,
    val isError: Boolean = false
)

class CloudVisionClient {

    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun analyzeFrame(
        bitmap: Bitmap,
        config: MonitorConfig
    ): VisionAnalysisResult = withContext(Dispatchers.IO) {
        if (config.apiKey.isBlank()) {
            return@withContext VisionAnalysisResult(
                title = "尚未設定 API Key",
                body = "請在主畫面輸入所選服務的 API Key 並儲存設定。",
                latencyMs = 0,
                isError = true
            )
        }

        val startMs = System.currentTimeMillis()
        try {
            val base64Jpeg = encodeBitmapToJpegBase64(bitmap)
            val req = buildVisionRequest(config, base64Jpeg)

            client.newCall(req).execute().use { resp ->
                val elapsed = System.currentTimeMillis() - startMs
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext VisionAnalysisResult(
                        title = "雲端 API 錯誤 (${resp.code})",
                        body = when (resp.code) {
                            401, 403 -> "請檢查所選服務的 API Key 與模型存取權。"
                            400, 404, 422 -> "請確認 API 網址、模型 ID，以及模型是否支援圖片輸入。"
                            429 -> "已達服務的額度或請求頻率上限。"
                            else -> "請確認 API 服務狀態後再試一次。"
                        },
                        latencyMs = elapsed,
                        isError = true
                    )
                }

                val text = extractVisionText(config.provider, raw)
                if (text.isBlank()) return@withContext VisionAnalysisResult(
                    "模型未回傳文字", "請確認所選模型支援圖片輸入與文字回覆。", elapsed, true
                )
                val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val title = lines.firstOrNull()?.take(28) ?: "雲端解析完成"
                val body = if (lines.size > 1) lines.drop(1).joinToString(" ") else text

                VisionAnalysisResult(
                    title = title,
                    body = body.ifBlank { "未偵測到需要提醒的特殊內容。" },
                    latencyMs = elapsed
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            VisionAnalysisResult(
                title = "連線解析失敗",
                body = e.localizedMessage ?: "發生未知網路錯誤",
                latencyMs = System.currentTimeMillis() - startMs,
                isError = true
            )
        }
    }

    private fun encodeBitmapToJpegBase64(source: Bitmap): String {
        val maxDim = 1024
        val ratio = minOf(maxDim.toFloat() / source.width, maxDim.toFloat() / source.height, 1f)
        val resized = if (ratio < 1f) {
            Bitmap.createScaledBitmap(
                source,
                (source.width * ratio).toInt().coerceAtLeast(1),
                (source.height * ratio).toInt().coerceAtLeast(1),
                true
            )
        } else {
            source
        }

        val out = ByteArrayOutputStream()
        resized.compress(Bitmap.CompressFormat.JPEG, 78, out)
        if (resized != source) resized.recycle()
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

}

internal fun buildVisionRequest(config: MonitorConfig, jpeg: String): Request {
    val prompt = "${config.systemPrompt}\n請以兩行格式回覆，第一行為 15 字以內的標題，第二行為 50 字以內的重點解析與建議。"
    val request = Request.Builder()
    val payload = JSONObject()
    when (config.provider) {
        ApiProvider.GEMINI -> {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/".toHttpUrl()
                .newBuilder().addPathSegment(config.model.removePrefix("models/") + ":generateContent").build()
            request.url(url).header("x-goog-api-key", config.apiKey)
            val image = JSONObject().put("mime_type", "image/jpeg").put("data", jpeg)
            val parts = JSONArray().put(JSONObject().put("text", prompt)).put(JSONObject().put("inline_data", image))
            payload.put("contents", JSONArray().put(JSONObject().put("parts", parts)))
        }
        ApiProvider.OPENAI_COMPATIBLE -> {
            val url = requireNotNull(MonitorConfig.compatibleEndpoint(config.baseUrl)) { "API 網址無效" }
            request.url(url).header("Authorization", "Bearer ${config.apiKey}")
            val image = JSONObject().put("url", "data:image/jpeg;base64,$jpeg")
            val parts = JSONArray()
                .put(JSONObject().put("type", "text").put("text", prompt))
                .put(JSONObject().put("type", "image_url").put("image_url", image))
            payload.put("model", config.model)
                .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", parts)))
        }
    }
    return request.post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
}

internal fun extractVisionText(provider: ApiProvider, raw: String): String {
    val root = JSONObject(raw)
    val parts = when (provider) {
        ApiProvider.GEMINI -> root.optJSONArray("candidates")?.optJSONObject(0)
            ?.optJSONObject("content")?.optJSONArray("parts")
        ApiProvider.OPENAI_COMPATIBLE -> {
            val content = root.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.opt("content")
            if (content is String) return content.trim()
            content as? JSONArray
        }
    } ?: return ""
    return (0 until parts.length()).mapNotNull { index ->
        val part = parts.optJSONObject(index)
        part?.takeUnless { it.optBoolean("thought") }?.optString("text")?.takeIf { it.isNotBlank() }
    }.joinToString("\n").trim()
}
