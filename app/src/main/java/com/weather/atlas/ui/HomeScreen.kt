package com.weather.atlas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.weather.atlas.data.PlaceWeather
import com.weather.atlas.data.Repo
import com.weather.atlas.data.SavedPlace
import com.weather.atlas.data.XmDay
import com.weather.atlas.data.XmHour
import com.weather.atlas.data.familyOf
import com.weather.atlas.data.fmt
import com.weather.atlas.data.weatherCodeText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

/** 天气首页：像正常天气 App，顶部可重选位置，多地点左右滑动切换。 */
@Composable
fun WeatherHome(
    places: List<SavedPlace>,
    weathers: Map<String, PlaceWeather>,
    focusId: String?,
    onCurrentPlace: (SavedPlace) -> Unit,
    onReselect: () -> Unit,
    onAddPlace: () -> Unit,
    onRemovePlace: (SavedPlace) -> Unit,
    onRefresh: (SavedPlace) -> Unit,
    onOpenRadar: (SavedPlace) -> Unit = {},
) {
    var showManage by remember { mutableStateOf(false) }
    if (places.isEmpty()) {
        Column(
            Modifier.fillMaxSize().padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("还没有保存地点", color = AtlasColors.text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Button(onClick = onReselect, shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AtlasColors.accent, contentColor = Color(0xFF06121F))) {
                Text("选择您的省市区", fontWeight = FontWeight.Bold)
            }
        }
        return
    }
    val pager = rememberPagerState(initialPage = places.indexOfFirst { it.id == focusId }.coerceAtLeast(0), pageCount = { places.size })
    val current = places.getOrNull(pager.currentPage) ?: places.first()
    // 翻页切换地点：上报当前地点并强制刷新该地点天气（跳过缓存）
    LaunchedEffect(current.id) {
        onCurrentPlace(current)
        onRefresh(current)
    }

    Column(Modifier.fillMaxSize()) {
        // 顶部栏
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.Filled.LocationOn, contentDescription = "当前位置", tint = AtlasColors.accent)
            }
            Column(Modifier.weight(1f)) {
                Text(current.name, color = AtlasColors.text, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    if (current.street.isNotBlank()) "${current.name} · ${current.street}"
                    else if (current.isProvince) "整个 ${current.prov}"
                    else if (current.isCity) "${current.prov} · 整个市"
                    else "${current.prov} · ${current.city}",
                    color = AtlasColors.textDim, fontSize = 11.sp
                )
            }
            IconButton(onClick = onAddPlace, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Add, contentDescription = "添加位置", tint = AtlasColors.accent)
            }
            IconButton(onClick = { showManage = true }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.MoreVert, contentDescription = "管理位置", tint = AtlasColors.textDim)
            }
        }
        if (places.size > 1) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                places.forEachIndexed { i, _ ->
                    Box(
                        Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(2.dp))
                            .background(if (i == pager.currentPage) AtlasColors.accent else AtlasColors.outline)
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }

        HorizontalPager(
            state = pager,
            modifier = Modifier.weight(1f),
            pageSpacing = 12.dp
        ) { page ->
            val place = places.getOrNull(page) ?: return@HorizontalPager
            val w = weathers[place.id]
            WeatherPage(
                place = place,
                w = w,
                onRefresh = { onRefresh(place) },
                onRemove = { onRemovePlace(place) },
                canRemove = places.size > 1,
                onOpenRadar = { onOpenRadar(place) },
            )
        }
    }

    if (showManage) {
        AlertDialog(
            onDismissRequest = { showManage = false },
            containerColor = AtlasColors.surface,
            title = { Text("已保存的位置", color = AtlasColors.text) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    places.forEach { p ->
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(p.name, color = AtlasColors.text, fontSize = 14.sp)
                                Text(p.prov, color = AtlasColors.textDim, fontSize = 11.sp)
                            }
                            if (places.size > 1) {
                                Text("删除", color = AtlasColors.danger, fontSize = 12.sp,
                                    modifier = Modifier.clip(RoundedCornerShape(6.dp))
                                        .clickable { onRemovePlace(p) }.padding(6.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showManage = false }) { Text("关闭", color = AtlasColors.accent) }
            }
        )
    }
}

@Composable
private fun WeatherPage(
    place: SavedPlace,
    w: PlaceWeather?,
    onRefresh: () -> Unit,
    onRemove: () -> Unit,
    canRemove: Boolean,
    onOpenRadar: () -> Unit,
) {
    val scroll = rememberScrollState()
    var refreshing by remember { mutableStateOf(false) }
    LaunchedEffect(w?.loading) {
        if (w?.loading == false) refreshing = false
    }
    PullToRefreshBox(
        isRefreshing = refreshing || (w?.loading == true),
        onRefresh = { refreshing = true; onRefresh() },
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (w == null || w.loading) {
                Spacer(Modifier.height(40.dp))
                Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = AtlasColors.accent, modifier = Modifier.size(30.dp))
                        Spacer(Modifier.height(10.dp))
                        Text("正在获取 ${place.name} 的天气…", color = AtlasColors.textDim, fontSize = 13.sp)
                    }
                }
                return@Column
            }

            // 当前天气大卡片
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                    .background(Brush.verticalGradient(listOf(Color(0xFF1D3557), Color(0xFF14213D))))
                    .padding(20.dp)
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (w.count > 1) "覆盖 ${w.count} 个区县" else place.name,
                                color = AtlasColors.textDim, fontSize = 12.sp
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                WeatherIcon(text = w.weather, size = 26.dp)
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "${w.weather} ${w.lo?.let { fmt(it) } ?: "--"} ~ ${w.hi?.let { fmt(it) } ?: "--"}°C",
                                    color = AtlasColors.text, fontSize = 16.sp
                                )
                            }
                        }
                        if (canRemove) {
                            Text("移除", color = AtlasColors.textDim, fontSize = 11.sp,
                                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onRemove() }.padding(4.dp))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            w.temp?.let { fmt(it) } ?: "--",
                            color = Color.White, fontSize = 82.sp, fontWeight = FontWeight.Light,
                            lineHeight = 86.sp
                        )
                        Text("°C", color = AtlasColors.textDim, fontSize = 20.sp, modifier = Modifier.padding(bottom = 14.dp, start = 2.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.padding(bottom = 14.dp)) {
                            Text("体感 ${w.feel?.let { fmt(it) + "°" } ?: "--"}", color = AtlasColors.textDim, fontSize = 12.sp)
                            Text("湿度 ${w.humidity?.let { "$it%" } ?: "--"}", color = AtlasColors.textDim, fontSize = 12.sp)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("AQI ${w.aqi ?: "--"}", color = AtlasColors.accent2, fontSize = 12.sp)
                        Text("PM2.5 ${w.pm?.let { fmt(it) } ?: "--"}", color = AtlasColors.accent2, fontSize = 12.sp)
                        Text("风 ${w.windDir ?: ""} ${w.wind?.let { fmt(it) + " km/h" } ?: "--"}", color = AtlasColors.textDim, fontSize = 12.sp)
                    }
                    if (!w.sunrise.isNullOrBlank() && !w.sunset.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text("日出 ${w.sunrise} · 日落 ${w.sunset}", color = AtlasColors.textDim, fontSize = 12.sp)
                    }
                    if (!w.updated.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text("更新 ${w.updated}", color = AtlasColors.textDim.copy(alpha = 0.7f), fontSize = 10.sp)
                    }
                }
            }

            // 分钟级降水卡片：文案 + 2 小时逐分钟曲线，点卡片进全屏雷达
            MinuteRainCard(w.minuteRain, onClick = onOpenRadar)

            // 四环卡：紫外线 / 湿度 / 体感 / 风
            FourRings(uv = w.uv, humidity = w.humidity, feel = w.feel, wind = w.wind, windDir = w.windDir)

            // 预警
            if (w.alerts.isNotEmpty()) {
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionHeader("气象预警", "${w.alerts.size} 条")
                    Spacer(Modifier.height(8.dp))
                    w.alerts.take(3).forEach { a ->
                        Text(a.title.ifBlank { a.kind + "预警" }, color = AtlasColors.warn, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        if (!a.desc.isNullOrBlank()) {
                            Text(a.desc.take(120), color = AtlasColors.textDim, fontSize = 11.sp, maxLines = 3)
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                }
            }

            // 逐小时温度曲线 + 图标行（Path.cubicTo 平滑，渐变填充）
            if (w.hourly.isNotEmpty()) {
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionHeader("逐小时预报", "未来 24 小时")
                    Spacer(Modifier.height(10.dp))
                    HourlyChart(w.hourly.take(23), nowTemp = w.temp, nowCode = w.hourly.firstOrNull()?.code)
                }
            }

            // 15 日：每页 5 天的天气卡片（天气现象 + 高低温 + 降水概率 + AQI）
            if (w.daily.isNotEmpty()) {
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionHeader("未来15日天气", "每页 5 天")
                    Spacer(Modifier.height(8.dp))
                    DailyPager(w.daily)
                }
            }

            // 详情
            GlassCard(Modifier.fillMaxWidth()) {
                SectionHeader("天气详情")
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Stat("气温", w.temp?.let { fmt(it) + "°" } ?: "--", tempColor(w.temp))
                    Stat("体感", w.feel?.let { fmt(it) + "°" } ?: "--", AtlasColors.text)
                    Stat("湿度", w.humidity?.let { "$it%" } ?: "--", AtlasColors.accent)
                    Stat("风", w.wind?.let { fmt(it) } ?: "--", AtlasColors.text)
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Stat("今日", "${w.lo?.let { fmt(it) } ?: "--"}~${w.hi?.let { fmt(it) } ?: "--"}°", AtlasColors.warn)
                    Stat("PM2.5", w.pm?.let { fmt(it) } ?: "--", AtlasColors.accent2)
                    Stat("AQI", w.aqi?.toString() ?: "--", AtlasColors.accent2)
                    Stat("区县", w.count.toString(), AtlasColors.textDim)
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun DailyPager(days: List<XmDay>) {
    val pages = remember(days) { days.chunked(5) }
    var page by remember(days) { mutableIntStateOf(0) }
    val pagerState = androidx.compose.foundation.pager.rememberPagerState(initialPage = 0) { pages.size }
    Column {
        androidx.compose.foundation.pager.HorizontalPager(
            state = pagerState,
            pageSpacing = 12.dp,
            modifier = Modifier.fillMaxWidth().height(166.dp),
        ) { p ->
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                pages[p].forEach { d -> DayRow(d) }
            }
        }
        if (pages.size > 1) {
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                pages.indices.forEach { i ->
                    Box(
                        Modifier.padding(horizontal = 3.dp).size(if (i == pagerState.currentPage) 8.dp else 6.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (i == pagerState.currentPage) AtlasColors.accent else AtlasColors.textDim.copy(alpha = 0.4f))
                    )
                }
            }
        }
    }
}

@Composable
private fun DayRow(d: XmDay) {
    Row(
        Modifier.fillMaxWidth().height(30.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(d.date, color = AtlasColors.textDim, fontSize = 12.sp, modifier = Modifier.width(72.dp))
        WeatherIcon(code = d.codeDay, size = 22.dp)
        Spacer(Modifier.width(4.dp))
        Text(weatherCodeText(d.codeDay), color = AtlasColors.text, fontSize = 12.sp, modifier = Modifier.width(54.dp))
        Text(
            "${d.low?.let { fmt(it) } ?: "--"}°",
            color = AtlasColors.accent, fontSize = 12.sp, modifier = Modifier.width(38.dp)
        )
        Text(
            "${d.high?.let { fmt(it) } ?: "--"}°",
            color = AtlasColors.warn, fontSize = 12.sp, modifier = Modifier.width(38.dp)
        )
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
            if ((d.pop ?: 0) > 0) Text("降水 ${d.pop}%", color = AtlasColors.accent2, fontSize = 10.sp)
            d.aqi?.let { Text("AQI $it", color = AtlasColors.accent, fontSize = 10.sp) }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = color, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(label, color = AtlasColors.textDim, fontSize = 10.sp)
    }
}
