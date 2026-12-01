package com.visionpulse.ai

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.visionpulse.ai.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val provider: ApiProvider get() =
        if (binding.providerCompatible.isChecked) ApiProvider.OPENAI_COMPATIBLE else ApiProvider.GEMINI
    private var overlayVisible = true

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { requestScreenCapture() }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, ScreenMonitorService::class.java).apply {
                action = ScreenMonitorService.ACTION_START
                putExtra(ScreenMonitorService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenMonitorService.EXTRA_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            updateMonitorButton(running = true)
        } else {
            Toast.makeText(this, "需要螢幕擷取權限才能啟動監控", Toast.LENGTH_SHORT).show()
        }
    }

    private val telemetryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null) return
            val running = intent.getBooleanExtra(ScreenMonitorService.EXTRA_RUNNING, false)
            val captured = intent.getIntExtra(ScreenMonitorService.EXTRA_CAPTURED, 0)
            val apiCalls = intent.getIntExtra(ScreenMonitorService.EXTRA_API_CALLS, 0)
            val skipped = intent.getIntExtra(ScreenMonitorService.EXTRA_SKIPPED, 0)
            overlayVisible = intent.getBooleanExtra(ScreenMonitorService.EXTRA_OVERLAY_VISIBLE, true)

            updateMonitorButton(running)
            updateOverlayToggleLabel()
            binding.tvTelemetry.text =
                "已擷取：$captured 幀  |  雲端呼叫：$apiCalls 次  |  差分略過：$skipped 次"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupForm()
        setupListeners()
        updateMonitorButton(ScreenMonitorService.isRunning)
        updateOverlayToggleLabel()
    }

    override fun onStart() {
        super.onStart()
        updateMonitorButton(ScreenMonitorService.isRunning)
        val filter = IntentFilter(ScreenMonitorService.BROADCAST_TELEMETRY)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(telemetryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(telemetryReceiver, filter)
        }
    }

    override fun onStop() {
        super.onStop()
        runCatching { unregisterReceiver(telemetryReceiver) }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // Support hardware/external keyboard hotkey H or Alt+H to toggle floating overlay
        if (keyCode == KeyEvent.KEYCODE_H && currentFocus !is android.widget.EditText) {
            sendToggleOverlayIntent()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun setupForm() {
        val config = MonitorConfig.load(this)
        binding.providerGroup.check(if (config.provider == ApiProvider.GEMINI) R.id.providerGemini else R.id.providerCompatible)
        showProvider(config)
        binding.etPrompt.setText(config.systemPrompt)

        binding.seekInterval.progress = (config.intervalSec - 2).coerceIn(0, 8)
        binding.tvIntervalLabel.text = "擷取間隔：${config.intervalSec} 秒"

        binding.seekDiff.progress = (config.diffThresholdPercent - 5).coerceIn(0, 35)
        binding.tvDiffLabel.text = "像素差分過濾閾值：${config.diffThresholdPercent}%"
    }

    private fun showProvider(config: MonitorConfig) {
        val compatible = config.provider == ApiProvider.OPENAI_COMPATIBLE
        binding.endpointFields.visibility = if (compatible) View.VISIBLE else View.GONE
        binding.etBaseUrl.setText(config.baseUrl)
        binding.etApiKey.setText(config.apiKey)
        val suggestions = if (compatible) listOf("gpt-4.1-mini") else listOf("gemini-2.5-flash", "gemini-2.5-pro")
        binding.etModel.setAdapter(ArrayAdapter(this, android.R.layout.simple_dropdown_item_1line, suggestions))
        binding.etModel.setText(config.model, false)
        binding.etModel.error = null
        binding.etBaseUrl.error = null
    }

    private fun setupListeners() {
        binding.providerGroup.setOnCheckedChangeListener { _, _ -> showProvider(MonitorConfig.load(this, provider)) }
        binding.etModel.setOnClickListener { binding.etModel.showDropDown() }
        var previousHost = MonitorConfig.compatibleEndpoint(binding.etBaseUrl.text.toString())?.host
        binding.etBaseUrl.doAfterTextChanged {
            val host = MonitorConfig.compatibleEndpoint(it.toString())?.host
            if (previousHost != host) binding.etApiKey.text.clear()
            previousHost = host
        }
        binding.seekInterval.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                binding.tvIntervalLabel.text = "擷取間隔：${progress + 2} 秒"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.seekDiff.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                binding.tvDiffLabel.text = "像素差分過濾閾值：${progress + 5}%"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.btnSaveConfig.setOnClickListener {
            if (saveCurrentConfig()) Toast.makeText(this, "設定已儲存", Toast.LENGTH_SHORT).show()
        }

        binding.btnToggleMonitor.setOnClickListener {
            if (ScreenMonitorService.isRunning) {
                val stopIntent = Intent(this, ScreenMonitorService::class.java).apply {
                    action = ScreenMonitorService.ACTION_STOP
                }
                startService(stopIntent)
                updateMonitorButton(false)
            } else {
                startMonitoringFlow()
            }
        }

        binding.btnToggleOverlay.setOnClickListener {
            sendToggleOverlayIntent()
        }
    }

    private fun sendToggleOverlayIntent() {
        if (!ScreenMonitorService.isRunning) {
            Toast.makeText(this, "請先啟動畫面監控", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, ScreenMonitorService::class.java).apply {
            action = ScreenMonitorService.ACTION_TOGGLE_OVERLAY
        }
        startService(intent)
    }

    private fun startMonitoringFlow() {
        if (!saveCurrentConfig()) return
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "請先允許「顯示在其他應用程式上層」權限", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }

        requestScreenCapture()
    }

    private fun requestScreenCapture() {
        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun saveCurrentConfig(): Boolean {
        val model = binding.etModel.text.toString().trim()
        if (model.isBlank()) {
            binding.etModel.error = "請輸入服務提供的模型 ID"
            binding.etModel.requestFocus()
            return false
        }
        val baseUrl = binding.etBaseUrl.text.toString().trim()
        if (provider == ApiProvider.OPENAI_COMPATIBLE && MonitorConfig.compatibleEndpoint(baseUrl) == null) {
            binding.etBaseUrl.error = "請輸入有效的 HTTPS API 網址"
            binding.etBaseUrl.requestFocus()
            return false
        }
        val config = MonitorConfig(
            provider = provider,
            baseUrl = baseUrl,
            apiKey = binding.etApiKey.text.toString().trim(),
            model = model,
            intervalSec = binding.seekInterval.progress + 2,
            diffThresholdPercent = binding.seekDiff.progress + 5,
            systemPrompt = binding.etPrompt.text.toString().trim()
        )
        MonitorConfig.save(this, config)
        return true
    }

    private fun updateMonitorButton(running: Boolean) {
        binding.tvStatus.text = if (running) "狀態：持續監控中（背景服務執行中）" else "狀態：待機中"
        binding.btnToggleMonitor.text = if (running) "停止畫面監控" else "啟動畫面監控"
    }

    private fun updateOverlayToggleLabel() {
        binding.btnToggleOverlay.text =
            if (overlayVisible) "隱藏懸浮回饋 (H)" else "顯示懸浮回饋 (H)"
    }
}
