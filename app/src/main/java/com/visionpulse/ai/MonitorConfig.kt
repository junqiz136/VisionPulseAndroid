package com.visionpulse.ai

import android.content.Context
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class ApiProvider { GEMINI, OPENAI_COMPATIBLE }

data class MonitorConfig(
    val provider: ApiProvider = ApiProvider.GEMINI,
    val baseUrl: String = OPENAI_BASE_URL,
    val apiKey: String = "",
    val model: String = "gemini-2.5-flash",
    val intervalSec: Int = 4,
    val diffThresholdPercent: Int = 15,
    val systemPrompt: String = "監控目前畫面內容，當出現重要數據、條款風險、外語資訊或異常變化時，以繁體中文給出 50 字內的重點提醒與建議操作。"
) {
    companion object {
        const val OPENAI_BASE_URL = "https://api.openai.com/v1"

        fun compatibleEndpoint(value: String): HttpUrl? {
            val url = value.trim().toHttpUrlOrNull() ?: return null
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.query != null || url.fragment != null) return null
            val path = url.encodedPath.trimEnd('/')
            val endpoint = if (path.endsWith("/chat/completions")) path else "$path/chat/completions"
            return url.newBuilder().encodedPath(endpoint).build()
        }
        private const val PREFS_NAME = "visionpulse_prefs"
        private const val KEY_API = "api_key"
        private const val KEY_MODEL = "model"
        private const val KEY_INTERVAL = "interval_sec"
        private const val KEY_DIFF = "diff_threshold"
        private const val KEY_PROMPT = "system_prompt"

        fun load(context: Context, selected: ApiProvider? = null): MonitorConfig {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val provider = selected ?: if (prefs.getString("provider", null) == ApiProvider.OPENAI_COMPATIBLE.name)
                ApiProvider.OPENAI_COMPATIBLE else ApiProvider.GEMINI
            val compatible = provider == ApiProvider.OPENAI_COMPATIBLE
            val defaultModel = if (compatible) "gpt-4.1-mini" else "gemini-2.5-flash"
            return MonitorConfig(
                provider = provider,
                baseUrl = prefs.getString("compatible_url", OPENAI_BASE_URL) ?: OPENAI_BASE_URL,
                apiKey = prefs.getString(if (compatible) "compatible_key" else KEY_API, "").orEmpty(),
                model = prefs.getString(if (compatible) "compatible_model" else KEY_MODEL, defaultModel) ?: defaultModel,
                intervalSec = prefs.getInt(KEY_INTERVAL, 4),
                diffThresholdPercent = prefs.getInt(KEY_DIFF, 15),
                systemPrompt = prefs.getString(
                    KEY_PROMPT,
                    context.getString(R.string.default_prompt)
                ) ?: context.getString(R.string.default_prompt)
            )
        }

        fun save(context: Context, config: MonitorConfig) {
            val compatible = config.provider == ApiProvider.OPENAI_COMPATIBLE
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString("provider", config.provider.name)
                .apply { if (compatible) putString("compatible_url", config.baseUrl) }
                .putString(if (compatible) "compatible_key" else KEY_API, config.apiKey)
                .putString(if (compatible) "compatible_model" else KEY_MODEL, config.model)
                .putInt(KEY_INTERVAL, config.intervalSec)
                .putInt(KEY_DIFF, config.diffThresholdPercent)
                .putString(KEY_PROMPT, config.systemPrompt)
                .apply()
        }
    }
}
