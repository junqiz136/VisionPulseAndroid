package com.visionpulse.ai

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ScreenMonitorService : Service() {

    companion object {
        const val ACTION_START = "com.visionpulse.ai.ACTION_START"
        const val ACTION_STOP = "com.visionpulse.ai.ACTION_STOP"
        const val ACTION_TOGGLE_OVERLAY = "com.visionpulse.ai.ACTION_TOGGLE_OVERLAY"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_DATA = "extra_data"

        const val BROADCAST_TELEMETRY = "com.visionpulse.ai.TELEMETRY"
        const val EXTRA_RUNNING = "running"
        const val EXTRA_CAPTURED = "captured"
        const val EXTRA_API_CALLS = "api_calls"
        const val EXTRA_SKIPPED = "skipped"
        const val EXTRA_OVERLAY_VISIBLE = "overlay_visible"

        private const val CHANNEL_ID = "visionpulse_monitor_channel"
        private const val NOTIFICATION_ID = 1001

        @Volatile
        var isRunning: Boolean = false
            private set
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var monitorJob: Job? = null

    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val diffDetector = PixelDiffDetector()
    private val visionClient = CloudVisionClient()
    private var overlayController: OverlayController? = null

    private var capturedCount = 0
    private var apiCallsCount = 0
    private var skippedCount = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra<Intent>(EXTRA_DATA)
                }
                if (resultCode == Activity.RESULT_OK && data != null) {
                    try {
                        startForegroundServiceWithNotification(overlayVisible = true)
                        startCapturePipeline(resultCode, data)
                    } catch (e: SecurityException) {
                        stopCapturePipeline()
                        Toast.makeText(this, "畫面分享授權已失效，請重新啟動監控。", Toast.LENGTH_LONG).show()
                        stopSelf()
                    }
                } else {
                    stopSelf()
                }
            }
            ACTION_TOGGLE_OVERLAY -> {
                overlayController?.toggleOverlayVisible()
            }
            ACTION_STOP -> {
                stopCapturePipeline()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundServiceWithNotification(overlayVisible: Boolean) {
        createNotificationChannel()
        val notification = buildNotification(overlayVisible)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun startCapturePipeline(resultCode: Int, data: Intent) {
        stopCapturePipeline()

        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, data) ?: run {
            stopSelf()
            return
        }
        mediaProjection = projection
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                if (mediaProjection !== projection) return
                stopCapturePipeline()
                stopSelf()
            }
        }
        projection.registerCallback(callback, Handler(Looper.getMainLooper()))
        projectionCallback = callback

        val metrics = resources.displayMetrics
        val width = (metrics.widthPixels / 2).coerceAtLeast(360)
        val height = (metrics.heightPixels / 2).coerceAtLeast(640)
        val density = metrics.densityDpi

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        virtualDisplay = projection.createVirtualDisplay(
            "VisionPulseDisplay",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            null
        )

        overlayController = OverlayController(this) { visible ->
            updateNotification(visible)
            emitTelemetry()
        }.also { it.attach() }

        isRunning = true
        diffDetector.reset()
        emitTelemetry()

        monitorJob = serviceScope.launch {
            while (isActive) {
                val config = MonitorConfig.load(this@ScreenMonitorService)
                val frame = acquireLatestBitmap(width, height)
                if (frame != null) {
                    capturedCount++
                    val diffPercent = diffDetector.computeDiffPercent(frame)
                    try {
                        if (diffPercent >= config.diffThresholdPercent) {
                            val result = visionClient.analyzeFrame(frame, config)
                            if (config.apiKey.isNotBlank()) apiCallsCount++
                            overlayController?.updateInsight(result)
                        } else {
                            skippedCount++
                        }
                    } finally {
                        frame.recycle()
                    }
                    emitTelemetry()
                }
                delay(config.intervalSec * 1000L)
            }
        }
    }

    @Synchronized
    private fun acquireLatestBitmap(width: Int, height: Int): Bitmap? {
        val image = imageReader?.acquireLatestImage() ?: return null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * width

            val paddedBitmap = Bitmap.createBitmap(
                width + rowPadding / pixelStride,
                height,
                Bitmap.Config.ARGB_8888
            )
            paddedBitmap.copyPixelsFromBuffer(buffer)
            val cropped = Bitmap.createBitmap(paddedBitmap, 0, 0, width, height)
            if (cropped != paddedBitmap) paddedBitmap.recycle()
            cropped
        } catch (_: Exception) {
            null
        } finally {
            image.close()
        }
    }

    private fun emitTelemetry() {
        val intent = Intent(BROADCAST_TELEMETRY).apply {
            setPackage(packageName)
            putExtra(EXTRA_RUNNING, isRunning)
            putExtra(EXTRA_CAPTURED, capturedCount)
            putExtra(EXTRA_API_CALLS, apiCallsCount)
            putExtra(EXTRA_SKIPPED, skippedCount)
            putExtra(EXTRA_OVERLAY_VISIBLE, overlayController?.isOverlayVisible ?: true)
        }
        sendBroadcast(intent)
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "VisionPulse 畫面監控服務",
            NotificationManager.IMPORTANCE_LOW
        )
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private fun updateNotification(overlayVisible: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(overlayVisible))
    }

    private fun buildNotification(overlayVisible: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val toggleOverlayIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ScreenMonitorService::class.java).apply { action = ACTION_TOGGLE_OVERLAY },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ScreenMonitorService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val toggleLabel = if (overlayVisible) "隱藏懸浮窗" else "顯示懸浮窗"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("VisionPulse AI 持續監控中")
            .setContentText(if (overlayVisible) "懸浮回饋顯示中 · 點擊可切換" else "懸浮回饋已隱藏 · 背景解析中")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, toggleLabel, toggleOverlayIntent)
            .addAction(0, "停止監控", stopIntent)
            .build()
    }

    private fun stopCapturePipeline() {
        isRunning = false
        monitorJob?.cancel()
        monitorJob = null
        virtualDisplay?.release()
        virtualDisplay = null
        synchronized(this) {
            imageReader?.close()
            imageReader = null
        }
        projectionCallback?.let { mediaProjection?.unregisterCallback(it) }
        projectionCallback = null
        mediaProjection?.stop()
        mediaProjection = null
        overlayController?.detach()
        overlayController = null
        emitTelemetry()
    }

    override fun onDestroy() {
        stopCapturePipeline()
        serviceScope.cancel()
        super.onDestroy()
    }
}
