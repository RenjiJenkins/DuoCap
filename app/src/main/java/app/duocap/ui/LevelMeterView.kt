package app.duocap.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** Simple horizontal audio level bar (green, then amber, then red near clipping). */
class LevelMeterView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var level: Float = 0f
        set(v) {
            val c = v.coerceIn(0f, 1f)
            if (c != field) {
                field = c
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private val radius = 6f * density
    private val rect = RectF()
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(50, 136, 136, 136) }
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = (12 * density).toInt()
        setMeasuredDimension(
            getDefaultSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(h, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        rect.set(0f, 0f, width.toFloat(), height.toFloat())
        canvas.drawRoundRect(rect, radius, radius, bg)
        if (level <= 0f) return
        fg.color = when {
            level > 0.92f -> Color.rgb(229, 72, 77)
            level > 0.75f -> Color.rgb(245, 166, 35)
            else -> Color.rgb(48, 164, 108)
        }
        rect.right = width * level
        canvas.drawRoundRect(rect, radius, radius, fg)
    }
}
