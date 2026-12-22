package com.viepacity.shutter

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Shutter (owner, 2026-12-21): one floating button. Tap it and the tablet takes its own screenshot, saved to Gallery;
 * the button steps out of the picture for that instant. Drag it anywhere; it stays where left. Hold it to tuck it away
 * until Shutter is opened again. It reads nothing on the screen.
 */
class ShutterService : AccessibilityService() {
    private lateinit var wm: WindowManager
    private var button: View? = null
    private var lp: WindowManager.LayoutParams? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WindowManager::class.java)
        if (!hidden(this)) show()
    }

    override fun onDestroy() { hide(); instance = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    fun show() {
        if (button != null) return
        val p = getSharedPreferences("shutter", Context.MODE_PRIVATE)
        val size = dp(60f)
        val l = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = p.getInt("x", resources.displayMetrics.widthPixels - size - dp(16f))
            y = p.getInt("y", resources.displayMetrics.heightPixels / 2)
            title = "Shutter"
        }
        val v = ShutterButton(this)
        wire(v, l)
        runCatching { wm.addView(v, l) }.onSuccess { button = v; lp = l }
    }

    fun hide() { button?.let { runCatching { wm.removeView(it) } }; button = null }

    @SuppressLint("ClickableViewAccessibility")
    private fun wire(v: View, l: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false; var held = false
        val hold = Runnable { held = true; v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); tuckAway() }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = l.x; oy = l.y; moved = false; held = false; v.isPressed = true
                    main.postDelayed(hold, 700) }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) { moved = true; main.removeCallbacks(hold) }
                    if (moved) { l.x = ox + dx.toInt(); l.y = oy + dy.toInt(); runCatching { wm.updateViewLayout(v, l) } }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(hold); v.isPressed = false
                    if (moved) getSharedPreferences("shutter", Context.MODE_PRIVATE).edit().putInt("x", l.x).putInt("y", l.y).apply()
                    else if (!held && e.actionMasked == MotionEvent.ACTION_UP) shoot(v)
                }
            }
            true
        }
    }

    /** Out of the picture, the tablet's own screenshot, then back. */
    private fun shoot(v: View) {
        v.alpha = 0f
        main.postDelayed({ performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) }, 120)
        main.postDelayed({ v.alpha = 1f }, 1300)
    }

    private fun tuckAway() {
        getSharedPreferences("shutter", Context.MODE_PRIVATE).edit().putBoolean("hidden", true).apply()
        hide()
    }

    companion object {
        var instance: ShutterService? = null
        fun hidden(c: Context) = c.getSharedPreferences("shutter", Context.MODE_PRIVATE).getBoolean("hidden", false)
    }
}

/** The button: a light pad, a thin line, a soft shadow, a shutter drawn in line. */
class ShutterButton(c: Context) : View(c) {
    private val d = c.resources.displayMetrics.density
    private val pad = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFAF8F5.toInt(); setShadowLayer(4f * d, 0f, 1.5f * d, 0x40000000) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x33000000; strokeWidth = 1f * d }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF2B2A28.toInt(); strokeWidth = 1.8f * d; strokeCap = Paint.Cap.ROUND }
    init { setLayerType(LAYER_TYPE_SOFTWARE, null); contentDescription = "Take a screenshot" }
    override fun onDraw(cv: Canvas) {
        val cx = width / 2f; val cy = height / 2f; val r = width / 2f - 5f * d
        pad.color = if (isPressed) 0xFFEDE7DE.toInt() else 0xFFFAF8F5.toInt()
        cv.drawCircle(cx, cy, r, pad); cv.drawCircle(cx, cy, r, ring)
        val R = r * 0.55f; val ri = R * 0.42f
        cv.drawCircle(cx, cy, R, ink)
        for (k in 0 until 6) {
            val a = Math.toRadians(k * 60.0); val b = Math.toRadians(k * 60.0 + 62)
            cv.drawLine(cx + ri * cos(a).toFloat(), cy + ri * sin(a).toFloat(), cx + (R - d) * cos(b).toFloat(), cy + (R - d) * sin(b).toFloat(), ink)
        }
    }
    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }
}
