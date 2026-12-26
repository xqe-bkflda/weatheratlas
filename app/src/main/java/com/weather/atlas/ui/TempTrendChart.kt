package com.weather.atlas.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.weather.atlas.data.XmDay
import com.weather.atlas.data.fmt
import com.weather.atlas.data.validTemp
import kotlin.math.max
import kotlin.math.min

// 小米 15 日页 H.5 / H.6 的资源色：高温黄绿、低温青绿。
private val TrendWarm = Color(0xFFC8D68C)
private val TrendWarmFillTop = Color(0x4DC8D68C)
private val TrendWarmFillEnd = Color(0x00C8D68C)
private val TrendCool = Color(0xFF7EE0C3)
private val TrendCoolFillTop = Color(0x4D7EE0C3)
private val TrendCoolFillEnd = Color(0x007EE0C3)

// smali p.smali:2969 的 0x3e4ccccd = 0.2f，Catmull-Rom 风格控制柄张力。
private const val TREND_TENSION = 0.2f

private data class TrendPoint(val label: String, val high: Double, val low: Double)

/**
 * 小米天气风格 15 日温度折线：两条 0.2 张力 cubicTo 曲线 + 双层空心圆点 + 温度文字 + 渐变填充。
 * 与 HourlyChart 同款横向滚动：外层 horizontalScroll，内部固定 colW * n 宽，可视约 6~7 天，可左右拖动。
 * 缺测值用 validTemp 过滤；单点缺 highs/lows 时用另一条线的同日值兜底，保证两条线点数对齐。
 */
@Composable
fun TempTrendChart(days: List<XmDay>, modifier: Modifier = Modifier) {
    // 过滤：高低温都无效的日子直接跳过；单边缺失用另一边兜底。
    val points = days.mapNotNull { d ->
        val hi = validTemp(d.high)
        val lo = validTemp(d.low)
        when {
            hi != null && lo != null -> TrendPoint(d.date, hi, lo)
            hi != null -> TrendPoint(d.date, hi, hi)
            lo != null -> TrendPoint(d.date, lo, lo)
            else -> null
        }
    }
    if (points.size < 2) {
        Text("暂无 15 日温度数据", color = AtlasColors.textDim, fontSize = 11.sp)
        return
    }

    val n = points.size
    val allTemps = points.flatMap { listOf(it.high, it.low) }
    val tMin = allTemps.min()
    val tMax = allTemps.max()
    val span = max(1.0, tMax - tMin)

    val chartH = 156.dp
    val colW = 56.dp
    val chartW = colW * n
    Column(modifier.horizontalScroll(rememberScrollState())) {
        Canvas(Modifier.width(chartW).height(chartH)) {
            val w = size.width
            val h = size.height
            val top = 32.dp.toPx()
            val bottom = h - 20.dp.toPx()
            val midY = (top + bottom) / 2f
            // 点落在每列中心，和下方日期行一一对应；曲线在整个 15 天宽度上连续。
            val stepX = colW.toPx()
            val left = stepX / 2f

            val xs = FloatArray(n) { left + stepX * it }
            fun ysOf(select: (TrendPoint) -> Double) = FloatArray(n) { i ->
                val t = select(points[i])
                bottom - ((t - tMin) / span).toFloat() * (bottom - top)
            }
            val highYs = ysOf { it.high }
            val lowYs = ysOf { it.low }

            // H.4：cp1 = cur + 0.2*(next-prev)，cp2 = next - 0.2*(after-cur)。
            fun smoothPath(ys: FloatArray): Path {
                val path = Path()
                path.moveTo(xs[0], ys[0])
                for (i in 0 until n - 1) {
                    val curX = xs[i]; val curY = ys[i]
                    val nextX = xs[i + 1]; val nextY = ys[i + 1]
                    val prevY = ys[max(0, i - 1)]
                    val afterY = ys[min(n - 1, i + 2)]
                    val spanX = nextX - curX
                    path.cubicTo(
                        curX + spanX * TREND_TENSION,
                        curY + (nextY - prevY) * TREND_TENSION,
                        nextX - spanX * TREND_TENSION,
                        nextY - (afterY - curY) * TREND_TENSION,
                        nextX, nextY,
                    )
                }
                return path
            }

            val highPath = smoothPath(highYs)
            val lowPath = smoothPath(lowYs)

            fun fillPath(path: Path, baseline: Float): Path {
                val fill = Path().apply { addPath(path) }
                fill.lineTo(xs[n - 1], baseline)
                fill.lineTo(xs[0], baseline)
                fill.close()
                return fill
            }

            drawPath(
                fillPath(highPath, midY),
                Brush.verticalGradient(listOf(TrendWarmFillTop, TrendWarmFillEnd), startY = top, endY = midY),
            )
            drawPath(
                fillPath(lowPath, h),
                Brush.verticalGradient(listOf(TrendCoolFillTop, TrendCoolFillEnd), startY = midY, endY = h),
            )
            drawPath(highPath, TrendWarm, style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round))
            drawPath(lowPath, TrendCool, style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round))

            // H.4 / H.6：外圈线色描边 + 内芯背景色，画出空心点。
            val outerR = 5.dp.toPx()
            val innerR = 2.6.dp.toPx()
            for (i in 0 until n) {
                listOf(
                    Offset(xs[i], highYs[i]) to TrendWarm,
                    Offset(xs[i], lowYs[i]) to TrendCool,
                ).forEach { (c, color) ->
                    drawCircle(color, outerR, c, style = Stroke(width = 1.6.dp.toPx()))
                    drawCircle(AtlasColors.surfaceHigh, innerR, c)
                }
            }

            val paint = android.graphics.Paint().apply {
                isAntiAlias = true
                textSize = 11.sp.toPx()
                textAlign = android.graphics.Paint.Align.CENTER
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            for (i in 0 until n) {
                paint.color = android.graphics.Color.argb(255, 200, 214, 140)
                val highLabelY = (highYs[i] - 11.dp.toPx()).coerceIn(paint.textSize, bottom - 4.dp.toPx())
                drawContext.canvas.nativeCanvas.drawText(fmt(points[i].high) + "°", xs[i], highLabelY, paint)
                paint.color = android.graphics.Color.argb(255, 126, 224, 195)
                // 默认与高温一样标在点上方；两线太近时挪到点下方，避免数字叠在一起。
                val lowLabelY = if (lowYs[i] - highYs[i] > 18.dp.toPx()) {
                    lowYs[i] - 11.dp.toPx()
                } else {
                    lowYs[i] + 16.dp.toPx()
                }.coerceIn(top + paint.textSize, h - 4.dp.toPx())
                drawContext.canvas.nativeCanvas.drawText(fmt(points[i].low) + "°", xs[i], lowLabelY, paint)
            }
        }

        Spacer(Modifier.height(4.dp))
        Row(Modifier.width(chartW)) {
            // 固定列宽，和 Canvas 的点 x 一一对齐；56dp 足够放 MM-dd，全部显示。
            for (i in points.indices) {
                val p = points[i]
                Box(Modifier.width(colW), contentAlignment = Alignment.Center) {
                    Text(
                        p.label.replace("/", "-"),
                        color = if (i == 0) AtlasColors.text else AtlasColors.textDim,
                        fontSize = 10.sp,
                        fontWeight = if (i == 0) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
