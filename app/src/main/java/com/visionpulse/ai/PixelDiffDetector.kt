package com.visionpulse.ai

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * Lightweight frame differencing on a 64x64 grayscale thumbnail.
 * Prevents redundant Cloud VLM calls when the screen has not materially changed.
 */
class PixelDiffDetector(private val sampleSize: Int = 64) {

    private var previousLuma: IntArray? = null

    fun computeDiffPercent(frame: Bitmap): Int {
        val scaled = Bitmap.createScaledBitmap(frame, sampleSize, sampleSize, false)
        val pixels = IntArray(sampleSize * sampleSize)
        scaled.getPixels(pixels, 0, sampleSize, 0, 0, sampleSize, sampleSize)
        if (scaled != frame) scaled.recycle()

        val currentLuma = IntArray(pixels.size) { idx ->
            val p = pixels[idx]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            (r * 30 + g * 59 + b * 11) / 100
        }

        val prev = previousLuma
        previousLuma = currentLuma
        if (prev == null) return 100

        var changedPixels = 0
        for (i in currentLuma.indices) {
            if (abs(currentLuma[i] - prev[i]) > 18) {
                changedPixels++
            }
        }
        return ((changedPixels.toFloat() / currentLuma.size) * 100f).toInt()
    }

    fun reset() {
        previousLuma = null
    }
}
