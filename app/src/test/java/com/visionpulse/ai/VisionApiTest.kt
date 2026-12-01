package com.visionpulse.ai

import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VisionApiTest {
    private val fixtureImage = "/9j/2Q=="

    @Test fun compatibleRequestAndResponse() {
        val config = MonitorConfig(
            provider = ApiProvider.OPENAI_COMPATIBLE, baseUrl = "https://vision.example/api/v1/",
            apiKey = "fixture-secret", model = "vendor/vision", systemPrompt = "辨識圖片"
        )
        val request = buildVisionRequest(config, fixtureImage)
        assertEquals("https://vision.example/api/v1/chat/completions", request.url.toString())
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""{"choices":[{"message":{"content":"模型標題\n圖片分析"}}]}"""))
            val local = request.newBuilder().url(server.url(request.url.encodedPath)).build()
            OkHttpClient().newCall(local).execute().use {
                assertEquals("模型標題\n圖片分析", extractVisionText(config.provider, it.body!!.string()))
            }
            val received = server.takeRequest()
            assertEquals("POST", received.method)
            assertEquals("/api/v1/chat/completions", received.path)
            assertEquals("Bearer fixture-secret", received.getHeader("Authorization"))
            val json = JSONObject(received.body.readUtf8())
            assertEquals(config.model, json.getString("model"))
            val parts = json.getJSONArray("messages").getJSONObject(0).getJSONArray("content")
            assertTrue(parts.getJSONObject(0).getString("text").contains(config.systemPrompt))
            assertEquals("data:image/jpeg;base64,$fixtureImage", parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
        }
    }

    @Test fun geminiRequestAndResponse() {
        val config = MonitorConfig(apiKey = "gemini-fixture", model = "models/example-vision")
        val request = buildVisionRequest(config, fixtureImage)
        assertEquals("generativelanguage.googleapis.com", request.url.host)
        assertEquals("/v1beta/models/example-vision:generateContent", request.url.encodedPath)
        assertNull(request.url.query)
        assertEquals("gemini-fixture", request.header("x-goog-api-key"))
        val body = okio.Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        val inline = JSONObject(body).getJSONArray("contents").getJSONObject(0)
            .getJSONArray("parts").getJSONObject(1).getJSONObject("inline_data")
        assertEquals(fixtureImage, inline.getString("data"))
        val reply = """{"candidates":[{"content":{"parts":[{"thought":true,"text":"hidden"},{"text":"分析結果"}]}}]}"""
        assertEquals("分析結果", extractVisionText(config.provider, reply))
    }

    @Test fun endpointValidationAndEmptyReply() {
        val full = "https://service.example/v1/chat/completions"
        assertEquals(full, MonitorConfig.compatibleEndpoint("$full/").toString())
        assertNull(MonitorConfig.compatibleEndpoint("http://service.example"))
        assertNull(MonitorConfig.compatibleEndpoint("https://secret@service.example"))
        assertEquals("", extractVisionText(ApiProvider.OPENAI_COMPATIBLE, """{"choices":[]}"""))
    }
}
