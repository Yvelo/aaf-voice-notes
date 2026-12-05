package lu.aaf.voicenotes

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View

/** Round floating button: dark blue with a mic when idle, red with a live level ring when recording. */
@SuppressLint("ViewConstructor")
class BubbleView(context: Context) : View(context) {
    var recording = false
        set(v) { field = v; invalidate() }
    var level = 0f
        set(v) { field = v; if (recording) postInvalidateOnAnimation() }
    var pending = 0
        set(v) { field = v; invalidate() }
    var error = false
        set(v) { field = v; invalidate() }

    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE }
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
    private val glyphStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 2.2f * d; strokeCap = Paint.Cap.ROUND
    }
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = 10 * d; isFakeBoldText = true
    }

    init { setLayerType(LAYER_TYPE_SOFTWARE, null) } // needed for the shadow layer

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = minOf(width, height) / 2f - 6 * d
        fill.color = if (recording) Color.rgb(211, 47, 47) else Color.rgb(24, 50, 105) // AAF dark blue
        fill.setShadowLayer(4 * d, 0f, 1.5f * d, Color.argb(90, 0, 0, 0))
        c.drawCircle(cx, cy, r, fill)
        if (recording) {
            ring.strokeWidth = 2 * d + level * 4 * d
            ring.alpha = (120 + level * 135).toInt()
            c.drawCircle(cx, cy, r - ring.strokeWidth / 2, ring)
            // Stop square
            val s = r * 0.42f
            c.drawRoundRect(RectF(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2), 3 * d, 3 * d, glyph)
        } else {
            // Mic glyph
            val w = r * 0.32f; val h = r * 0.62f
            c.drawRoundRect(RectF(cx - w / 2, cy - h * 0.62f, cx + w / 2, cy + h * 0.18f), w / 2, w / 2, glyph)
            val arc = RectF(cx - w * 0.95f, cy - h * 0.45f, cx + w * 0.95f, cy + h * 0.38f)
            c.drawArc(arc, 20f, 140f, false, glyphStroke)
            c.drawLine(cx, cy + h * 0.38f, cx, cy + h * 0.55f, glyphStroke)
        }
        if (pending > 0 || error) {
            badge.color = if (error) Color.rgb(255, 160, 0) else Color.rgb(51, 110, 219)
            val br = 8.5f * d
            val bx = cx + r * 0.72f; val by = cy - r * 0.72f
            c.drawCircle(bx, by, br, badge)
            val label = if (error) "!" else if (pending > 99) "99" else pending.toString()
            c.drawText(label, bx, by + badgeText.textSize * 0.36f, badgeText)
        }
    }
}
