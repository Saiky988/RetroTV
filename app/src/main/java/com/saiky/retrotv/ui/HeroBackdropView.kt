package com.saiky.retrotv.ui

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/**
 * Full-bleed atmospheric backdrop inspired by PS5 / Xbox Series game hubs.
 * Cross-fades warm ambient lighting tinted from the focused console/game without loud neon.
 */
class HeroBackdropView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val argbEvaluator = ArgbEvaluator()
    private var ambientColor: Int = Color.parseColor("#2A2218")
    private var animator: ValueAnimator? = null

    private var cachedWidth = 0
    private var cachedHeight = 0

    fun transitionToColor(targetColor: Int) {
        if (targetColor == ambientColor) return
        animator?.cancel()
        val start = ambientColor
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 340L
            addUpdateListener { va ->
                ambientColor = argbEvaluator.evaluate(va.animatedFraction, start, targetColor) as Int
                rebuildShaders()
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        cachedWidth = w
        cachedHeight = h
        rebuildShaders()
    }

    private fun rebuildShaders() {
        val w = cachedWidth.toFloat()
        val h = cachedHeight.toFloat()
        if (w <= 0f || h <= 0f) return

        basePaint.shader = LinearGradient(
            0f, 0f, w, h,
            intArrayOf(
                Color.parseColor("#0D0F13"),
                Color.parseColor("#090A0D"),
                Color.parseColor("#07080A"),
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )

        val glowAlpha = Color.argb(145, Color.red(ambientColor), Color.green(ambientColor), Color.blue(ambientColor))
        val glowMid = Color.argb(56, Color.red(ambientColor), Color.green(ambientColor), Color.blue(ambientColor))
        glowPaint.shader = RadialGradient(
            w * 0.72f,
            h * 0.24f,
            maxOf(w, h) * 0.72f,
            intArrayOf(glowAlpha, glowMid, Color.TRANSPARENT),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )

        // Subtle cool-silver rim sheen from upper-right for hardware depth
        sheenPaint.shader = RadialGradient(
            w * 0.85f,
            h * 0.05f,
            w * 0.42f,
            intArrayOf(Color.argb(28, 245, 246, 248), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP,
        )

        // Smooth bottom + left scrim so bone-white typography always stays razor legible
        scrimPaint.shader = LinearGradient(
            0f, h * 0.25f, 0f, h,
            intArrayOf(
                Color.argb(0, 10, 11, 14),
                Color.argb(150, 10, 11, 14),
                Color.argb(245, 10, 11, 14),
            ),
            floatArrayOf(0f, 0.6f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, basePaint)
        canvas.drawRect(0f, 0f, w, h, glowPaint)
        canvas.drawRect(0f, 0f, w, h, sheenPaint)
        canvas.drawRect(0f, 0f, w, h, scrimPaint)
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
