package com.weather.atlas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.weather.atlas.data.MapBounds
import com.weather.atlas.data.Repo
import com.weather.atlas.data.SavedPlace
import com.weather.atlas.data.XmRadarFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 降水雷达全屏页：小米省级雷达（zoom=8，piece 范围自动取帧 bbox）+ 高德底图 + 当前位置蓝点。
 * 时间轴默认旧→新，进入时定位到最新一帧。
 */
@Composable
fun RadarScreen(
    place: SavedPlace,
    locationKey: String?,
    onClose: () -> Unit,
) {
    val ctx = LocalContext.current
    var frames by remember { mutableStateOf<List<XmRadarFrame>>(emptyList()) }
    var index by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var reload by remember { mutableIntStateOf(0) }
    var cachedCount by remember { mutableIntStateOf(0) }
    val coords = remember(place.id, place.gpsPrecise) {
        if (place.gpsPrecise) place.lat to place.lon else Repo.coordsOf(place)
    }

    LaunchedEffect(reload, Repo.frameVersion, place.id) {
        loading = true
        val list = withContext(Dispatchers.IO) {
            runCatching {
                val lk = locationKey?.takeIf { it.isNotBlank() } ?: Repo.locationKeyFor(place)
                val (lat, lon) = coords
                Repo.xmRadar(lat, lon, 8, lk)
            }.getOrDefault(emptyList())
        }
        frames = list.sortedBy { it.epoch }
        index = frames.lastIndex.coerceAtLeast(0)
        loading = false
    }

    LaunchedEffect(playing, frames.size) {
        if (!playing || frames.size <= 1) return@LaunchedEffect
        while (playing) {
            delay(700)
            index = (index + 1) % frames.size
        }
    }

    val cur = frames.getOrNull(index)
    val bmp = rememberRemoteBitmapState(cur?.url).bitmap
    val bounds = remember(frames) {
        val f = frames.lastOrNull()
        if (f != null) {
            val padLon = ((f.maxLon - f.minLon) * 0.08).coerceAtLeast(0.3)
            val padLat = ((f.maxLat - f.minLat) * 0.08).coerceAtLeast(0.3)
            MapBounds(
                minLon = f.minLon - padLon, maxLon = f.maxLon + padLon,
                minLat = f.minLat - padLat, maxLat = f.maxLat + padLat,
            )
        } else MapBounds(73.0, 135.5, 17.5, 54.0)
    }
    val gaode = rememberGaodeTiles(bounds)
    // 已缓存计数：图片落到普通缓存（imgFile）后 hasCachedBytes 为 true
    LaunchedEffect(frames.map { it.url }, index) {
        val urls = frames.map { it.url }
        cachedCount = withContext(Dispatchers.IO) { urls.count { Repo.hasCachedBytes(it) } }
    }
    // 与云图一致：进入页面一次性把全部帧预取并解码进内存，从开头快速滑到最后都不等待
    LaunchedEffect(frames.map { it.url }) {
        val urls = frames.map { it.url }.filter { it.isNotBlank() }.distinct()
        if (urls.isEmpty()) return@LaunchedEffect
        preloadDecodedFrames(urls, persist = true)
        cachedCount = withContext(Dispatchers.IO) { urls.count { Repo.hasCachedBytes(it) } }
    }

    Column(
        Modifier.fillMaxSize().background(Color(0xFF070D18))
            .systemBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Filled.ArrowBack, contentDescription = "返回",
                tint = AtlasColors.text,
                modifier = Modifier.size(22.dp).clip(RoundedCornerShape(8.dp)).clickable { onClose() }
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text("降水雷达", color = AtlasColors.text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    "小米天气 · " + (cur?.let { radarTime(it.epoch) } ?: "--"),
                    color = AtlasColors.textDim, fontSize = 11.sp
                )
                if (frames.isNotEmpty()) {
                    Text(
                        "已缓存雷达图 $cachedCount/${frames.size}",
                        color = AtlasColors.textDim.copy(alpha = 0.8f), fontSize = 10.sp
                    )
                }
            }
            if (frames.size > 1) {
                Text(
                    if (playing) "暂停" else "播放",
                    color = AtlasColors.accent, fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp))
                        .background(AtlasColors.surfaceHigh.copy(alpha = 0.85f))
                        .clickable { playing = !playing }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Box(
            Modifier.fillMaxWidth().weight(1f)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0B1526)),
            contentAlignment = Alignment.Center
        ) {
            if (cur != null) {
                ChinaMap(
                    provinces = Repo.provinces,
                    counties = Repo.counties,
                    bounds = bounds,
                    highlightCodes = emptySet(),
                    selectedCode = null,
                    onSelectCounty = {},
                    radarFrame = cur,
                    radarBitmap = bmp,
                    showCountyDots = false,
                    showCityLabels = false,
                    showProvinceBorders = false,
                    showProvinceNames = false,
                    gaodeTiles = gaode,
                    layerKind = "radar",
                    maxScale = 4f,
                    userLat = coords.first,
                    userLon = coords.second,
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp)),
                )
            }
            if (loading) {
                Text(
                    "正在获取省级雷达…", color = AtlasColors.text, fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.TopCenter).padding(10.dp)
                        .clip(RoundedCornerShape(8.dp)).background(Color(0xCC0A1322)).padding(8.dp)
                )
            } else if (cur == null) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("暂无雷达数据", color = AtlasColors.textDim, fontSize = 13.sp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "点击重试", color = AtlasColors.accent, fontSize = 12.sp,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { reload++ }.padding(4.dp)
                    )
                }
            }
        }

        if (frames.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    cur?.let { radarTime(it.epoch) } ?: "--",
                    color = AtlasColors.text, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.width(86.dp)
                )
                val last = frames.lastIndex
                Slider(
                    value = index.coerceIn(0, last).toFloat(),
                    onValueChange = { v ->
                        index = v.toInt().coerceIn(0, last)
                        playing = false
                    },
                    valueRange = 0f..last.coerceAtLeast(1).toFloat(),
                    modifier = Modifier.weight(1f),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(radarTime(frames.first().epoch), color = AtlasColors.textDim, fontSize = 10.sp)
                Text(radarTime(frames[frames.size / 2].epoch), color = AtlasColors.textDim, fontSize = 10.sp)
                Text(radarTime(frames.last().epoch), color = AtlasColors.textDim, fontSize = 10.sp)
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("弱", color = AtlasColors.textDim, fontSize = 10.sp)
            Spacer(Modifier.width(6.dp))
            Row(Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF1D3A5C))) {
                listOf(
                    0.22 to Color(0xFF4FA8F7),
                    0.22 to Color(0xFF39D98A),
                    0.18 to Color(0xFFE8D44D),
                    0.18 to Color(0xFFFF9A3D),
                    0.20 to Color(0xFFE85555),
                ).forEach { (f, c) ->
                    Box(Modifier.weight(f.toFloat()).fillMaxHeight().background(c))
                }
            }
            Spacer(Modifier.width(6.dp))
            Text("强", color = AtlasColors.textDim, fontSize = 10.sp)
        }
        Spacer(Modifier.height(4.dp))
        Text("蓝=小雨 · 绿=中雨 · 黄=大雨 · 橙/红=暴雨以上", color = AtlasColors.textDim.copy(alpha = 0.7f), fontSize = 10.sp)
        Text("底图：高德地图 · 雷达：小米天气 · 蓝点为当前位置", color = AtlasColors.textDim.copy(alpha = 0.55f), fontSize = 10.sp)
    }
}

private fun radarTime(epoch: Long): String =
    SimpleDateFormat("MM/dd HH:mm", Locale.CHINA).format(Date(epoch * 1000L))
