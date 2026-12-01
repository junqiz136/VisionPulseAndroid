package com.visionpulse.ai

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Manages the Android SYSTEM_ALERT_WINDOW floating orb & AI insight card.
 * Supports dragging, collapsing/expanding, and full hide/show toggle.
 */
class OverlayController(
    private val context: Context,
    private val onVisibilityChanged: (Boolean) -> Unit
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var rootView: View? = null
    private var cardInsight: LinearLayout? = null
    private var tvBadge: TextView? = null
    private var tvLatency: TextView? = null
    private var tvTitle: TextView? = null
    private var tvBody: TextView? = null

    private var isCardExpanded = true
    var isOverlayVisible: Boolean = true
        private set

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    fun attach() {
        mainHandler.post {
            if (rootView != null) return@post

            val view = LayoutInflater.from(context).inflate(R.layout.overlay_ai_bubble, null)
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.END
                x = 24
                y = 120
            }

            cardInsight = view.findViewById(R.id.cardInsight)
            tvBadge = view.findViewById(R.id.tvBadge)
            tvLatency = view.findViewById(R.id.tvLatency)
            tvTitle = view.findViewById(R.id.tvTitle)
            tvBody = view.findViewById(R.id.tvBody)

            val btnOrb = view.findViewById<TextView>(R.id.btnFloatingOrb)
            val btnCollapse = view.findViewById<TextView>(R.id.btnCollapseCard)
            val btnHide = view.findViewById<TextView>(R.id.btnHideOverlay)

            btnCollapse.setOnClickListener {
                isCardExpanded = false
                cardInsight?.visibility = View.GONE
            }

            btnHide.setOnClickListener {
                setOverlayVisible(false)
            }

            // Drag & tap support on the floating orb
            var initialX = 0
            var initialY = 0
            var touchX = 0f
            var touchY = 0f
            var moved = false

            btnOrb.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        touchX = event.rawX
                        touchY = event.rawY
                        moved = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (touchX - event.rawX).toInt()
                        val dy = (touchY - event.rawY).toInt()
                        if (kotlin.math.abs(dx) > 8 || kotlin.math.abs(dy) > 8) {
                            moved = true
                            params.x = initialX + dx
                            params.y = initialY + dy
                            windowManager.updateViewLayout(view, params)
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!moved) {
                            isCardExpanded = !isCardExpanded
                            cardInsight?.visibility = if (isCardExpanded) View.VISIBLE else View.GONE
                        }
                        true
                    }
                    else -> false
                }
            }

            windowManager.addView(view, params)
            rootView = view
            applyVisibility()
        }
    }

    fun setOverlayVisible(visible: Boolean) {
        isOverlayVisible = visible
        mainHandler.post {
            applyVisibility()
            onVisibilityChanged(visible)
        }
    }

    fun toggleOverlayVisible() {
        setOverlayVisible(!isOverlayVisible)
    }

    fun updateInsight(result: VisionAnalysisResult) {
        mainHandler.post {
            tvBadge?.text = if (result.isError) "解析提示" else "雲端 AI 解析"
            tvLatency?.text = "${result.latencyMs} ms"
            tvTitle?.text = result.title
            tvBody?.text = result.body
            if (isOverlayVisible) {
                isCardExpanded = true
                cardInsight?.visibility = View.VISIBLE
            }
        }
    }

    private fun applyVisibility() {
        rootView?.visibility = if (isOverlayVisible) View.VISIBLE else View.GONE
    }

    fun detach() {
        mainHandler.post {
            rootView?.let {
                runCatching { windowManager.removeView(it) }
            }
            rootView = null
        }
    }
}
