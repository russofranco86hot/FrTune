package com.frtune.toolkit.gps

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.atan2
import kotlin.math.hypot

/** Mando flotante: el centro dirige; arrastrando el borde se mueve la ventana. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class Joystick(c: Context) : View(c) {
    var power = 0.0; private set
    var bearing = 0.0; private set
    private val wm = c.getSystemService(WindowManager::class.java)
    private val size = (132 * resources.displayMetrics.density).toInt()
    private val lp = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = 40; y = 500 }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var kx = 0f; private var ky = 0f
    private var moving = false; private var ox = 0f; private var oy = 0f

    fun show() = runCatching { wm.addView(this, lp) }
    fun remove() = runCatching { wm.removeView(this) }

    override fun onDraw(cv: Canvas) {
        val r = width / 2f
        paint.style = Paint.Style.FILL; paint.color = Color.argb(170, 24, 16, 25); cv.drawCircle(r, r, r * .96f, paint)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = r * .05f; paint.color = Color.rgb(255, 106, 26); cv.drawCircle(r, r, r * .93f, paint)
        paint.style = Paint.Style.FILL; paint.color = Color.rgb(255, 197, 61); cv.drawCircle(r + kx, r + ky, r * .3f, paint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val r = width / 2f; val dx = e.x - r; val dy = e.y - r; val d = hypot(dx, dy)
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { moving = d > r * .75f; ox = e.rawX - lp.x; oy = e.rawY - lp.y }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { kx = 0f; ky = 0f; power = 0.0; invalidate(); return true }
        }
        if (moving) { lp.x = (e.rawX - ox).toInt(); lp.y = (e.rawY - oy).toInt(); wm.updateViewLayout(this, lp); return true }
        val m = r * .6f; val k = if (d > m) m / d else 1f
        kx = dx * k; ky = dy * k
        power = (d / m).coerceAtMost(1f).toDouble(); bearing = (Math.toDegrees(atan2(dx, -dy).toDouble()) + 360) % 360
        invalidate(); return true
    }
}
