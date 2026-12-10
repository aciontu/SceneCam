package com.scenacam.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.SurfaceView
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/** Previzualizare cu lățimea ecranului și înălțimea dată de raportul de aspect al fotografiei. */
class AutoFitSurfaceView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : SurfaceView(context, attrs, defStyle) {

    private var ratio = 4f / 3f

    fun setAspect(longSide: Int, shortSide: Int) {
        if (longSide > 0 && shortSide > 0) {
            ratio = longSide.toFloat() / shortSide
            requestLayout()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(width, (width * ratio).roundToInt())
    }
}

/**
 * Container care are exact forma previzualizării (lățimea ecranului, înălțimea după raportul de aspect),
 * astfel încât tot ce e așezat în el (cadrele fețelor, punctul de focalizare, indicatorul de zoom)
 * să se raporteze la imaginea vizibilă, nu la tot ecranul.
 */
class AspectFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : FrameLayout(context, attrs, defStyle) {

    private var ratio = 4f / 3f

    fun setAspect(longSide: Int, shortSide: Int) {
        if (longSide > 0 && shortSide > 0) {
            ratio = longSide.toFloat() / shortSide
            requestLayout()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = (width * ratio).roundToInt()
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY)
        )
    }
}

/** Desenează peste previzualizare fețele detectate și punctul de focalizare atins. */
class OverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : View(context, attrs, defStyle) {

    private val density = resources.displayMetrics.density

    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = 0xFFFFD54F.toInt()
    }
    private val tapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = 0xFFFFFFFF.toInt()
    }

    private var faces: List<NormRect> = emptyList()
    private var tapX = -1f
    private var tapY = -1f

    /** Fețe în coordonatele previzualizării (0..1). */
    fun setFaces(list: List<NormRect>) {
        faces = list
        invalidate()
    }

    fun setTap(x: Float, y: Float) {
        tapX = x
        tapY = y
        invalidate()
    }

    fun clearTap() {
        tapX = -1f
        tapY = -1f
        invalidate()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = 10f * density
        for (f in faces) {
            canvas.drawRoundRect(f.left * w, f.top * h, f.right * w, f.bottom * h, radius, radius, facePaint)
        }
        if (tapX >= 0f && tapY >= 0f) {
            canvas.drawCircle(tapX * w, tapY * h, 34f * density, tapPaint)
            canvas.drawCircle(tapX * w, tapY * h, 3f * density, tapPaint)
        }
    }
}

/**
 * Bară de reglaj pe orizontală sau pe verticală, cu valoare între 0 și 1.
 * Pe verticală, 1 e sus. Atingerea mută cursorul direct în punctul atins.
 */
class Slider @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : View(context, attrs, defStyle) {

    fun interface OnChange {
        fun onChange(value: Float)
    }

    var vertical = false
        set(v) {
            field = v
            invalidate()
        }

    /** Poziții marcate pe bară (0..1), de exemplu 2× și 4× la zoom sau 0 EV la luminozitate. */
    var ticks: FloatArray = FloatArray(0)
        set(v) {
            field = v
            invalidate()
        }

    var listener: OnChange? = null

    var value = 0.5f
        private set

    private val density = resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt()
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDDFFFFFF.toInt()
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFD54F.toInt() }
    private val thumbRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = 0x66000000
    }
    private val pad = 14f * density

    /** Setează valoarea din program, fără să anunțe listener-ul. */
    fun setValue(v: Float) {
        val clamped = v.coerceIn(0f, 1f)
        if (abs(clamped - value) > 0.0005f) {
            value = clamped
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val tick = 6f * density
        if (vertical) {
            val x = w / 2
            canvas.drawLine(x, pad, x, h - pad, trackPaint)
            for (t in ticks) {
                val y = h - pad - t * (h - 2 * pad)
                canvas.drawLine(x - tick, y, x + tick, y, tickPaint)
            }
            canvas.drawCircle(x, h - pad - value * (h - 2 * pad), 10f * density, thumbPaint)
            canvas.drawCircle(x, h - pad - value * (h - 2 * pad), 10f * density, thumbRing)
        } else {
            val y = h / 2
            canvas.drawLine(pad, y, w - pad, y, trackPaint)
            for (t in ticks) {
                val x = pad + t * (w - 2 * pad)
                canvas.drawLine(x, y - tick, x, y + tick, tickPaint)
            }
            canvas.drawCircle(pad + value * (w - 2 * pad), y, 10f * density, thumbPaint)
            canvas.drawCircle(pad + value * (w - 2 * pad), y, 10f * density, thumbRing)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val v = if (vertical) {
                    1f - (event.y - pad) / (height - 2 * pad)
                } else {
                    (event.x - pad) / (width - 2 * pad)
                }
                val clamped = v.coerceIn(0f, 1f)
                if (abs(clamped - value) > 0.0005f || event.actionMasked == MotionEvent.ACTION_DOWN) {
                    value = clamped
                    invalidate()
                    listener?.onChange(value)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> return true
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
