package com.serenity.lock

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/** Today as a 24 hour ring: midnight at the top, blocked time in the accent colour. */
class DayDial(
    context: Context,
    private val blocked: BooleanArray,
    private val now: Int,
    private val accent: Int
) : View(context) {
    private val dp = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        val total = blocked.count { it }
        contentDescription = "Blocked today: ${total / 60} hours ${total % 60} minutes"
    }

    override fun onMeasure(w: Int, h: Int) =
        setMeasuredDimension(MeasureSpec.getSize(w), (250 * dp).toInt())

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = 86 * dp
        val box = RectF(cx - r, cy - r, cx + r, cy + r)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 14 * dp
        p.color = Color.rgb(30, 30, 30)
        c.drawCircle(cx, cy, r, p)

        p.color = accent
        var m = 0
        while (m < blocked.size) {
            if (!blocked[m]) { m++; continue }
            val from = m
            while (m < blocked.size && blocked[m]) m++
            c.drawArc(box, from / 4f - 90f, maxOf((m - from) / 4f, 1.5f), false, p)
        }

        p.style = Paint.Style.FILL
        val a = Math.toRadians(now / 4.0 - 90)
        p.color = Color.WHITE
        c.drawCircle(cx + r * cos(a).toFloat(), cy + r * sin(a).toFloat(), 5 * dp, p)

        p.textAlign = Paint.Align.CENTER
        p.color = Color.GRAY
        p.textSize = 12 * dp
        val e = r + 22 * dp
        c.drawText("00", cx, cy - e + 4 * dp, p)
        c.drawText("06", cx + e, cy + 4 * dp, p)
        c.drawText("12", cx, cy + e + 4 * dp, p)
        c.drawText("18", cx - e, cy + 4 * dp, p)
        c.drawText("blocked today", cx, cy + 24 * dp, p)

        val total = blocked.count { it }
        p.color = Color.WHITE
        p.textSize = 32 * dp
        val label = if (total < 60) "${total}m" else "${total / 60}h ${total % 60}m"
        c.drawText(label, cx, cy + 4 * dp, p)
    }
}
