package com.weather.atlas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.weather.atlas.data.County
import com.weather.atlas.data.MatchResult
import com.weather.atlas.data.fmt
import kotlin.math.roundToInt

/** 页面背景：深空蓝渐变 + 顶部光晕。 */
@Composable
fun AtlasBackground(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0B1426), Color(0xFF0A0F1A), Color(0xFF070B13))
                )
            )
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(260.dp)
                .background(
                    Brush.radialGradient(
                        listOf(Color(0x333B82F6), Color(0x00000000)),
                        radius = 900f
                    )
                )
        )
        content()
    }
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val base = Modifier
        .clip(RoundedCornerShape(20.dp))
        .background(AtlasColors.surface.copy(alpha = 0.92f))
        .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
    Column(
        modifier = modifier.then(base).padding(16.dp),
        content = content,
    )
}

@Composable
fun SectionHeader(title: String, subtitle: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .width(4.dp)
                .height(18.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(AtlasColors.accent)
        )
        Spacer(Modifier.width(8.dp))
        Column {
            Text(title, color = AtlasColors.text, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (subtitle != null) {
                Text(subtitle, color = AtlasColors.textDim, fontSize = 11.sp)
            }
        }
    }
}

@Composable
fun Pill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (selected) AtlasColors.accent.copy(alpha = 0.22f) else AtlasColors.surfaceHigh
    val border = if (selected) AtlasColors.accent else AtlasColors.outline
    val fg = if (selected) AtlasColors.accent else AtlasColors.textDim
    Box(
        modifier
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(text, color = fg, fontSize = 13.sp, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
    }
}

/** 温度色阶：-20 蓝紫 → 0 青 → 15 绿黄 → 30 橙红。 */
fun tempColor(t: Double?): Color {
    if (t == null) return Color(0xFF334155)
    val v = ((t + 20.0) / 50.0).coerceIn(0.0, 1.0)
    val stops = listOf(
        0.0 to Color(0xFF3B4CCA),
        0.3 to Color(0xFF2F8FE0),
        0.5 to Color(0xFF34C3B4),
        0.7 to Color(0xFFE8C547),
        0.85 to Color(0xFFF08A3C),
        1.0 to Color(0xFFE0453C),
    )
    for (i in 0 until stops.size - 1) {
        val (p0, c0) = stops[i]
        val (p1, c1) = stops[i + 1]
        if (v in p0..p1) {
            val f = ((v - p0) / (p1 - p0)).toFloat()
            return Color(
                red = c0.red + (c1.red - c0.red) * f,
                green = c0.green + (c1.green - c0.green) * f,
                blue = c0.blue + (c1.blue - c0.blue) * f,
            )
        }
    }
    return Color(0xFFE0453C)
}

/** 圆形分数徽章。 */
@Composable
fun ScoreBadge(score: Double, size: Int = 54) {
    // 分数为 0（未匹配/无数据）时不显示徽章
    if (score <= 0.0) return
    val color = when {
        score >= 85 -> AtlasColors.accent2
        score >= 70 -> AtlasColors.accent
        score >= 50 -> AtlasColors.warn
        else -> AtlasColors.danger
    }
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            score.roundToInt().toString(),
            color = color,
            fontSize = (size / 3.2).sp,
            fontWeight = FontWeight.ExtraBold,
        )
    }
}

@Composable
fun MatchCard(r: MatchResult, rank: Int, onClick: () -> Unit) {
    val c = r.county
    GlassCard(modifier = Modifier.fillMaxWidth(), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(AtlasColors.surfaceHigh),
                contentAlignment = Alignment.Center
            ) {
                Text("#$rank", color = AtlasColors.textDim, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.name, color = AtlasColors.text, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (c.prov == c.city) c.prov else "${c.prov} · ${c.city}",
                        color = AtlasColors.textDim, fontSize = 12.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val wc = tempColor(c.t)
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(wc.copy(alpha = 0.18f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(c.tempText, color = wc, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "${c.weatherText} · 体感 ${c.at?.let { fmt(it) + "°" } ?: "--"} · 湿度 ${c.rh ?: "--"}%",
                        color = AtlasColors.textDim, fontSize = 12.sp
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    r.reasons.take(3).joinToString("  "),
                    color = AtlasColors.textDim.copy(alpha = 0.85f), fontSize = 11.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            ScoreBadge(r.score)
        }
    }
}

/** 16 点降水柱状图（21:00→00:45，每 15 分钟）。 */
@Composable
fun RainMiniChart(values: List<Double>, modifier: Modifier = Modifier) {
    val maxV = (values.maxOrNull() ?: 0.0).coerceAtLeast(0.1)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        values.forEach { v ->
            val f = (v / maxV).toFloat().coerceIn(0.04f, 1f)
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight(f)
                    .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                    .background(
                        if (v > 0.0) Brush.verticalGradient(listOf(AtlasColors.accent, AtlasColors.accent2))
                        else androidx.compose.ui.graphics.SolidColor(AtlasColors.surfaceHigh)
                    )
            )
        }
    }
}

/** 时间轴概率条：现在/02/04/06。 */
@Composable
fun TimelineRow(labels: List<String>, probs: List<Int?>, temps: List<Double?> = emptyList()) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        labels.forEachIndexed { i, lb ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                Text(lb, color = AtlasColors.textDim, fontSize = 11.sp)
                Spacer(Modifier.height(4.dp))
                val p = probs.getOrNull(i)
                Text(if (p == null) "--" else "$p%", color = AtlasColors.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                val t = temps.getOrNull(i)
                if (t != null) Text("${fmt(t)}°", color = AtlasColors.textDim, fontSize = 11.sp)
            }
        }
    }
}
