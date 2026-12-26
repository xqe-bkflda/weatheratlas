package com.weather.atlas.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.weather.atlas.data.MinuteRain
import com.weather.atlas.data.XmHour
import com.weather.atlas.data.fmt
import com.weather.atlas.data.weatherCodeText
import kotlin.math.max
import kotlin.math.min

/** 逐小时温度平滑曲线（Path.cubicTo，控制点系数 0.2f）+ 下方图标行，横向滚动。 */
@Composable
fun HourlyChart(hours: List<XmHour>, nowTemp: Double? = null, nowCode: Int? = null) {
    if (hours.isEmpty()) return
    // 小米逐小时从下一个整点开始；补一个“现在”点，避免 14:25 时“现在”显示成 15:00 的温度。
    val list = if (nowTemp != null) {
        listOf(XmHour(time = "现在", temp = nowTemp, code = nowCode ?: hours.first().code,
            pop = hours.first().pop, wind = null)) + hours
    } else hours
    val n = list.size
    val colW = 60.dp
    val chartH = 96.dp
    val temps = list.map { it.temp }
    val vals = temps.mapNotNull { it }
    if (vals.isEmpty()) return
    val tMin = vals.min()
    val tMax = vals.max()
    val span = max(1.0, tMax - tMin)

    Column(Modifier.horizontalScroll(rememberScrollState())) {
        Canvas(Modifier.width(colW * n).height(chartH)) {
            val w = size.width
            val h = size.height
            val step = (colW.toPx())
            val xs = FloatArray(n) { step * it + step / 2f }
            // 温度 → y：上下各留 22% 余量给文字
            val top = h * 0.26f
            val bottom = h * 0.96f
            val ys = FloatArray(n) { i ->
                val t = temps.getOrNull(i) ?: tMin
                val f = ((t - tMin) / span).toFloat()
                bottom - f * (bottom - top)
            }
            // 平滑路径：控制点 = 相邻点差值 * 0.2
            val line = Path()
            val fill = Path()
            line.moveTo(xs[0], ys[0])
            for (i in 1 until n) {
                val x0 = xs[i - 1]; val y0 = ys[i - 1]
                val x1 = xs[i]; val y1 = ys[i]
                val dx = (x1 - x0) * 0.2f
                val dy = (y1 - y0) * 0.2f
                line.cubicTo(x0 + dx, y0 + dy, x1 - dx, y1 - dy, x1, y1)
            }
            // 渐变填充：复制曲线后闭合到底边
            fill.addPath(line)
            fill.lineTo(xs[n - 1], h)
            fill.lineTo(xs[0], h)
            fill.close()
            drawPath(
                path = fill,
                brush = Brush.verticalGradient(
                    0f to Color(0x445AC8FA),
                    1f to Color(0x005AC8FA),
                    startY = top, endY = h
                )
            )
            // 描边
            drawPath(
                path = line,
                brush = Brush.horizontalGradient(
                    listOf(Color(0xFF7EE0C3), Color(0xFF5AC8FA), Color(0xFF5AC8FA))
                ),
                style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round)
            )
            // 当前点：竖虚线 + 圆点 + 温度气泡
            drawLine(
                color = Color(0x66FFFFFF),
                start = Offset(xs[0], ys[0]),
                end = Offset(xs[0], h),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
            )
            drawCircle(Color.White, radius = 5.dp.toPx(), center = Offset(xs[0], ys[0]))
            drawCircle(Color(0xFF5AC8FA), radius = 3.dp.toPx(), center = Offset(xs[0], ys[0]))
            drawCircle(
                color = Color(0xFFFFFFFF),
                radius = 10.dp.toPx(),
                center = Offset(xs[0], ys[0]),
                style = Stroke(width = 2.dp.toPx()),
            )
            val paint = android.graphics.Paint().apply {
                isAntiAlias = true
                textSize = 12.sp.toPx()
                textAlign = android.graphics.Paint.Align.CENTER
            }
            for (i in 0 until n) {
                val t = temps.getOrNull(i)
                paint.color = if (i == 0) android.graphics.Color.WHITE else android.graphics.Color.argb(255, 232, 238, 249)
                val label = t?.let { fmt(it) + "°" } ?: "--"
                val y = (ys[i] - 14.dp.toPx()).coerceAtLeast(paint.textSize)
                drawContext.canvas.nativeCanvas.drawText(label, xs[i], y, paint)
            }
        }
        Row {
            list.forEachIndexed { i, h ->
                Column(
                    Modifier.width(colW),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    WeatherIcon(code = h.code, size = 24.dp)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (i == 0) "现在" else h.time.take(5).let { if (it == "00:00") "明日" else it },
                        color = if (i == 0) AtlasColors.text else AtlasColors.textDim,
                        fontSize = 11.sp
                    )
                    if ((h.pop ?: 0) > 0) {
                        Text("${h.pop}%", color = AtlasColors.accent, fontSize = 10.sp)
                    } else {
                        Text(weatherCodeText(h.code), color = AtlasColors.textDim, fontSize = 10.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** 中文无降雨文案关键词：服务端明确说不下就不显示卡片。 */
private val NO_RAIN_WORDS = listOf(
    "无降雨", "无降水", "没有降雨", "没有降水", "无雨", "没有雨",
    "不会下雨", "不下雨", "不会降水",
    "无雪", "没有雪", "不会下雪", "不下雪", "不会降雪", "无降雪",
)

/** 中文有降水文案关键词：文案提到雨/雪/降水即视为有降水。 */
private val RAIN_WORDS = listOf("雨", "雪", "降水")

/** 距离超过 20 公里的降雨带不显示（用户要求）。公里数优先取 kmNum，其次从文案里解析。 */
private fun rainDistanceKm(m: MinuteRain, desc: String): Int? {
    m.kmNum?.let { return it }
    val text = desc + " " + m.shortDescription + " " + m.headDescription
    val mm = Regex("(\\d+)\\s*公里").find(text) ?: return null
    return mm.groupValues[1].toIntOrNull()
}

/** 分钟级降水主文案：与卡片展示保持同一优先级，避免过滤看一条、展示看另一条。 */
fun minuteRainTitle(m: MinuteRain): String =
    m.probabilityDescV2.takeIf { it.isNotBlank() }
        ?: m.description.takeIf { it.isNotBlank() }
        ?: m.headDescription.takeIf { it.isNotBlank() }
        ?: m.shortDescription

/** 分钟级降水是否仍在有效期内（15 分钟内的结果都展示）。 */
private fun minuteRainFresh(m: MinuteRain, now: Long = System.currentTimeMillis()): Boolean {
    val t = m.pubTime?.takeIf { it.isNotBlank() } ?: return true
    return try {
        val ts = java.time.OffsetDateTime.parse(t).toInstant().toEpochMilli()
        now - ts <= 15 * 60 * 1000L
    } catch (e: Exception) { true }
}

/** 分钟级降水卡片显示条件，全部封装在这里，调用点无需改动。 */
fun shouldShowMinuteRain(m: MinuteRain?): Boolean {
    if (m == null) return false
    // 服务端 isShow 在「xx公里外正在下雨」时也可能返回 false，这里不再拦截；
    // 只按文案/距离/时效判断，避免把“8公里外正在下雨”整张卡吞掉。
    // 超过 15 分钟的旧结果 → 不显示
    if (!minuteRainFresh(m)) return false
    // 用最终展示的那条文案判断是否明确无降雨
    val desc = minuteRainTitle(m)
    if (NO_RAIN_WORDS.any { desc.contains(it) }) return false
    // 距离超过 20 公里 → 不显示（不管是“公里外正在下雨”还是“最近的降雨带在几十公里外”）
    val km = rainDistanceKm(m, desc + " " + m.shortDescription + " " + m.headDescription)
    if (km != null && km > 20) return false
    // 未来两小时内有雨/雪：values 任意 >0，或文案提到雨/雪/降水 → 显示
    if (m.values.any { it > 0.0 }) return true
    if (RAIN_WORDS.any { desc.contains(it) }) return true
    // 无数据 / 全 0 → 不显示
    return false
}

/** 分钟级降水卡片：文案 + 两小时平滑面积曲线；点整卡看全屏雷达。 */
@Composable
fun MinuteRainCard(m: MinuteRain?, onClick: () -> Unit) {
    if (!shouldShowMinuteRain(m)) {
        // 不符合条件时不占任何高度，调用点保持不变
        Box(Modifier.height(0.dp))
        return
    }
    val data = m!!
    // 文案一律用服务端成品原文；客户端不自己拼"几公里外"
    val desc = minuteRainTitle(data).takeIf { it.isNotBlank() } ?: "2小时降水预报"
    val sub = data.subAdvise.takeIf { it.isNotBlank() }
        ?: data.subtitle.takeIf { it.isNotBlank() }
        ?: "点击查看雷达图"
    val values = data.values
    if (values.isEmpty()) {
        // 没有逐分钟数据时只显示文案，不画曲线，避免刷新后下标越界崩溃
        GlassCard(Modifier.fillMaxWidth(), onClick = onClick) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(AtlasColors.accent))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(desc, color = AtlasColors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(sub, color = AtlasColors.textDim, fontSize = 11.sp)
                }
                Text("雷达 ›", color = AtlasColors.accent, fontSize = 12.sp)
            }
        }
        return
    }
    // 只有“xx公里外正在下雨”这类文案才隐藏折线；“小时”类预报和“现在下雨”照常画
    // desc 示例“距您西北方向29公里正在下小雨呢”含“公里”不含“小时”，归为不画
    val showChart = desc.contains("小时") || !desc.contains("公里")
    GlassCard(Modifier.fillMaxWidth(), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(8.dp).clip(CircleShape)
                    .background(AtlasColors.accent)
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(desc, color = AtlasColors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Text(sub, color = AtlasColors.textDim, fontSize = 11.sp)
            }
            Text("雷达 ›", color = AtlasColors.accent, fontSize = 12.sp)
        }
        if (showChart) {
            Spacer(Modifier.height(10.dp))
            // 小米原生：填满的平滑面积曲线 + 横向虚线网格 + 右侧大/中/小刻度
            Row(verticalAlignment = Alignment.Bottom) {
                Canvas(Modifier.weight(1f).height(74.dp)) {
                    val w = size.width
                    val h = size.height
                    val gridTop = h * 0.16f
                    val gridBottom = h * 0.90f
                    val gridHeight = gridBottom - gridTop

                    // 横向虚线网格（大 / 中 / 小，4 条）
                    val dash = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))
                    for (f in floatArrayOf(0f, 1f / 3f, 2f / 3f, 1f)) {
                        val y = gridBottom - gridHeight * f
                        drawLine(
                            color = Color(0x44FFFFFF),
                            start = Offset(0f, y),
                            end = Offset(w, y),
                            strokeWidth = 1f,
                            pathEffect = dash,
                        )
                    }

                    val n = values.size
                    // 固定量程（mm/min）：≤0.25 小雨、0.25~0.35 中雨、0.35~1.0 大雨、>1.0 顶格。
                    // 按小米原生 Z1/I.a(DI)F 的分段映射，不能按当前最大值归一化（否则小雨也会顶到「大」）。
                    fun rainFraction(v: Double): Float {
                        val d = v.coerceAtLeast(0.0)
                        return when {
                            d <= 0.25 -> (d / 0.25 / 3.0).toFloat()
                            d <= 0.35 -> (1.0 / 3.0 + (d - 0.25) / 0.10 / 3.0).toFloat()
                            d <= 1.0 -> (2.0 / 3.0 + (d - 0.35) / 0.65 / 3.0).toFloat()
                            else -> 1f
                        }.coerceIn(0f, 1f)
                    }
                    val xs = FloatArray(n) { i -> if (n == 1) w / 2f else (i.toFloat() / (n - 1)) * w }
                    val ys = FloatArray(n) { i -> gridBottom - rainFraction(values[i]) * gridHeight }

                    // 平滑上边界：cubicTo，控制点张力 0.2
                    val line = Path()
                    line.moveTo(xs[0], ys[0])
                    for (i in 1 until n) {
                        val x0 = xs[i - 1]; val y0 = ys[i - 1]
                        val x1 = xs[i]; val y1 = ys[i]
                        val dx = (x1 - x0) * 0.2f
                        val dy = (y1 - y0) * 0.2f
                        line.cubicTo(x0 + dx, y0 + dy, x1 - dx, y1 - dy, x1, y1)
                    }

                    // 半透明填充：复制上边界后闭合到底边
                    val fill = Path()
                    fill.addPath(line)
                    fill.lineTo(xs[n - 1], gridBottom)
                    fill.lineTo(xs[0], gridBottom)
                    fill.close()
                    drawPath(
                        path = fill,
                        brush = Brush.verticalGradient(
                            0f to Color(0x8A90C8FA),
                            1f to Color(0x1490C8FA),
                            startY = gridTop, endY = gridBottom
                        ),
                    )

                    // 顶部平滑亮线（单独 drawPath，只描边不填充）
                    drawPath(
                        path = line,
                        brush = Brush.horizontalGradient(
                            listOf(Color(0xFF7EE0C3), Color(0xFF5AC8FA), Color(0xFF5AC8FA))
                        ),
                        style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
                Column(
                    Modifier.width(20.dp).height(74.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("大", color = AtlasColors.textDim, fontSize = 9.sp)
                    Text("中", color = AtlasColors.textDim, fontSize = 9.sp)
                    Text("小", color = AtlasColors.textDim, fontSize = 9.sp)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("现在", color = AtlasColors.textDim, fontSize = 10.sp)
                Text("一小时", color = AtlasColors.textDim, fontSize = 10.sp)
                Text("两小时", color = AtlasColors.textDim, fontSize = 10.sp)
            }
        }
    }
}

/** 单个环形仪表卡片。 */
@Composable
fun RingCard(
    title: String,
    center: String,
    unit: String? = null,
    caption: String? = null,
    progress: Float,
    colors: List<Color>,
    arrowDeg: Float? = null,
    modifier: Modifier = Modifier,
) {
    val p = progress.coerceIn(0f, 1f)
    Box(
        modifier.clip(RoundedCornerShape(18.dp))
            .background(AtlasColors.surface.copy(alpha = 0.92f))
            .padding(12.dp)
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, color = AtlasColors.textDim, fontSize = 11.sp, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(4.dp))
            Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 7.dp.toPx()
                    val inset = stroke / 2 + 1f
                    val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                    val topLeft = Offset(inset, inset)
                    drawArc(
                        color = Color(0x33FFFFFF), startAngle = 135f, sweepAngle = 270f, useCenter = false,
                        topLeft = topLeft, size = arcSize, style = Stroke(stroke, cap = StrokeCap.Round)
                    )
                    if (p > 0.005f) {
                        drawArc(
                            brush = Brush.sweepGradient(colors),
                            startAngle = 135f, sweepAngle = 270f * p, useCenter = false,
                            topLeft = topLeft, size = arcSize,
                            style = Stroke(stroke, cap = StrokeCap.Round)
                        )
                    }
                    if (arrowDeg != null) {
                        val c = Offset(size.width / 2f, size.height / 2f)
                        val r = size.minDimension * 0.20f
                        val rad = Math.toRadians(arrowDeg.toDouble() - 90.0)
                        val tip = Offset(c.x + (r * 1.7f * Math.cos(rad)).toFloat(), c.y + (r * 1.7f * Math.sin(rad)).toFloat())
                        val tail = Offset(c.x - (r * 0.9f * Math.cos(rad)).toFloat(), c.y - (r * 0.9f * Math.sin(rad)).toFloat())
                        drawLine(Color.White, tail, tip, strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round)
                        drawCircle(Color.White, 2.5.dp.toPx(), tail)
                        // 箭头尖，让指向一眼可辨。
                        val wing = 0.42f
                        val back = Offset(c.x + (r * 1.2f * Math.cos(rad)).toFloat(), c.y + (r * 1.2f * Math.sin(rad)).toFloat())
                        val perpX = -Math.sin(rad).toFloat()
                        val perpY = Math.cos(rad).toFloat()
                        val w = r * wing
                        drawLine(
                            Color.White,
                            Offset(back.x + perpX * w, back.y + perpY * w), tip,
                            strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round,
                        )
                        drawLine(
                            Color.White,
                            Offset(back.x - perpX * w, back.y - perpY * w), tip,
                            strokeWidth = 2.5.dp.toPx(), cap = StrokeCap.Round,
                        )
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(center, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        if (unit != null) {
                            Text(unit, color = AtlasColors.textDim, fontSize = 10.sp,
                                modifier = Modifier.padding(start = 1.dp, bottom = 2.dp))
                        }
                    }
                    if (caption != null) {
                        Text(caption, color = AtlasColors.textDim, fontSize = 10.sp)
                    }
                }
            }
        }
    }
}

/**
 * 风向文本 → 指针角度（度）：0=北、顺时针递增，指针指向风吹来的方向。
 * 兼容「北风 / 北 / N」「东北风 / 东北 / NE」等中英文写法，以及纯角度数字。
 */
internal fun windDirectionDeg(text: String): Float? {
    if (text.isBlank()) return null
    val s = text.trim()
    // 纯角度，例如 "45" / "45°"
    s.removeSuffix("°").toFloatOrNull()?.let { return ((it % 360) + 360) % 360 }
    // 复合方向先匹配（"东北/西北"里也含"东/北/西"）
    return when {
        s.contains("东北") || s.equals("NE", ignoreCase = true) -> 45f
        s.contains("东南") || s.equals("SE", ignoreCase = true) -> 135f
        s.contains("西南") || s.equals("SW", ignoreCase = true) -> 225f
        s.contains("西北") || s.equals("NW", ignoreCase = true) -> 315f
        s.contains("北") || s.equals("N", ignoreCase = true) -> 0f
        s.contains("东") || s.equals("E", ignoreCase = true) -> 90f
        s.contains("南") || s.equals("S", ignoreCase = true) -> 180f
        s.contains("西") || s.equals("W", ignoreCase = true) -> 270f
        else -> null
    }
}

/** 四环卡：紫外线 / 湿度 / 体感 / 风。 */
@Composable
fun FourRings(
    uv: Int?,
    humidity: Int?,
    feel: Double?,
    wind: Double?,
    windDir: String?,
) {
    val uvText = when {
        uv == null -> "--"
        uv <= 2 -> "最弱"
        uv <= 4 -> "弱"
        uv <= 6 -> "中等"
        uv <= 9 -> "强"
        else -> "很强"
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RingCard(
                title = "紫外线",
                center = uv?.toString() ?: "--",
                unit = if (uv != null) "UV" else null,
                caption = uvText,
                progress = ((uv ?: 0) / 11f).coerceIn(0f, 1f),
                colors = listOf(Color(0xFF8BD0FF), Color(0xFFFFD166), Color(0xFFFF8A5B), Color(0xFFFF5C8A)),
                modifier = Modifier.weight(1f),
            )
            RingCard(
                title = "湿度",
                center = humidity?.toString() ?: "--",
                unit = if (humidity != null) "%" else null,
                caption = "相对湿度",
                progress = ((humidity ?: 0) / 100f).coerceIn(0f, 1f),
                colors = listOf(Color(0xFF3B82F6), Color(0xFF5AC8FA), Color(0xFF7EE0C3)),
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RingCard(
                title = "体感温度",
                center = feel?.let { fmt(it) } ?: "--",
                unit = if (feel != null) "°" else null,
                caption = "体感",
                progress = feel?.let { ((it + 10.0) / 50.0).toFloat() } ?: 0f,
                colors = listOf(Color(0xFF60A5FA), Color(0xFF7EE0C3), Color(0xFFFFD166), Color(0xFFFF6B6B)),
                modifier = Modifier.weight(1f),
            )
            RingCard(
                title = "风",
                center = wind?.let { fmt(it) } ?: "--",
                unit = if (wind != null) "km/h" else null,
                caption = windDir ?: "风向",
                progress = ((wind ?: 0.0) / 60.0).toFloat().let { min(1f, max(0f, it)) },
                colors = listOf(Color(0xFF7EE0C3), Color(0xFF5AC8FA), Color(0xFF60A5FA)),
                modifier = Modifier.weight(1f),
            )
        }
    }
}
