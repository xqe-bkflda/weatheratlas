package com.weather.atlas

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.weather.atlas.data.LiveState
import com.weather.atlas.data.MapBounds
import com.weather.atlas.data.MatchResult
import com.weather.atlas.data.PlaceWeather
import com.weather.atlas.data.RadarFrame
import com.weather.atlas.data.Repo
import com.weather.atlas.data.SavedPlace
import com.weather.atlas.data.Typhoon
import com.weather.atlas.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            AtlasTheme {
                AtlasBackground { AtlasApp() }
            }
        }
    }
}

private data class Tab(val key: String, val label: String, val icon: ImageVector)

/** 下载菜单条目：label 为展示文案，run 在 Dispatchers.IO 执行。 */
data class DownloadAction(val label: String, val run: suspend (Context) -> Unit)

@Composable
private fun AtlasApp() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf(Repo.isLoaded) }
    var tab by remember { mutableStateOf("weather") }
    var hideWeather by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf(AtlasState()) }
    var selected by remember { mutableStateOf<MatchResult?>(null) }
    var liveState by remember { mutableStateOf(Repo.live) }
    var counties by remember { mutableStateOf(Repo.counties) }
    var downloadMenu by remember { mutableStateOf<List<DownloadAction>?>(null) }
    var showDownloadDialog by remember { mutableStateOf<List<DownloadAction>?>(null) }
    var pendingAction by remember { mutableStateOf<DownloadAction?>(null) }
    val storagePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val a = pendingAction
        pendingAction = null
        if (granted && a != null) {
            val app = ctx.applicationContext
            scope.launch(Dispatchers.IO) {
                runCatching { a.run(app) }
                    .onFailure { t ->
                        android.util.Log.e("WeatherAtlas", "下载失败: ${a.label}", t)
                        Downloads.toast(app, "下载失败：${t.message ?: "未知错误"}")
                    }
            }
        } else if (a != null) Downloads.toast(ctx.applicationContext, "需要存储权限才能保存文件")
    }
    var refreshing by remember { mutableStateOf(false) }
    var refreshStart by remember { mutableLongStateOf(0L) }
    var showRefreshBanner by remember { mutableStateOf(false) } // 非定位页点击刷新后弹出进度卡片，刷新完隐藏
    var places by remember { mutableStateOf<List<SavedPlace>>(emptyList()) }
    var pickerMode by remember { mutableStateOf<String?>(null) } // weather / reselect / add
    var pickerProvince by remember { mutableStateOf<String?>(null) }
    var weathers by remember { mutableStateOf<Map<String, PlaceWeather>>(emptyMap()) }
    var currentPlace by remember { mutableStateOf<SavedPlace?>(null) }
    var focusId by remember { mutableStateOf<String?>(null) }
    var radarPlace by remember { mutableStateOf<SavedPlace?>(null) }
    var rankProv by remember { mutableStateOf<String?>(null) }
    var rankQuery by remember { mutableStateOf("") }

    fun loadWeather(place: SavedPlace) {
        // 正在加载中就不重复发请求；翻页到新地点会重新拉
        if (weathers[place.id]?.loading == true) return
        weathers = weathers + (place.id to (weathers[place.id] ?: PlaceWeather(place = place)).copy(place = place, loading = true))
        scope.launch {
            val w = runCatching { withContext(Dispatchers.IO) { Repo.placeWeather(place) } }
                .getOrElse { (weathers[place.id] ?: PlaceWeather(place = place)).copy(place = place, loading = false) }
            weathers = weathers + (place.id to w.copy(loading = false))
        }
    }

    // 统一的全国实况刷新：带并发保护，刷新中显示进度，完成后自动收起临时卡片
    fun doRefresh() {
        if (refreshing) return
        scope.launch {
            refreshing = true
            refreshStart = System.currentTimeMillis()
            showRefreshBanner = true
            try {
                // 实况与云图/雷达/气温图并行刷新：不等全国 2875 区县实况跑完才开始拉媒体
                val mediaJob = scope.launch(Dispatchers.IO) {
                    runCatching { Repo.refreshMediaFrames(ctx) }
                }
                Repo.refresh(ctx) { s ->
                    liveState = s
                    if (!s.loading) counties = Repo.counties
                }
                mediaJob.join()
            } catch (e: Throwable) {
                // 刷新失败保留旧数据，不中断界面
            } finally {
                counties = Repo.counties
                liveState = Repo.live
                refreshing = false
                showRefreshBanner = false
            }
        }
    }

    // 后台加载全国区县与地图，避免启动时主线程解析大 JSON 造成白屏
    LaunchedEffect(Unit) {
        if (!Repo.isLoaded) {
            withContext(Dispatchers.IO) { Repo.ensure(ctx) }
        }
        places = Repo.loadPlaces(ctx)
        hideWeather = Repo.hideWeather(ctx)
        liveState = Repo.live
        counties = Repo.counties
        tab = if (hideWeather) "locate" else "weather"
        ready = true
    }

    // 启动后在独立协程里预取非县天气数据（云图/雷达/风场/台风），不阻塞首屏。
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        scope.launch(Dispatchers.IO) {
            runCatching { Repo.prefetchNonCounty() }
        }
    }

    // 后台定时刷新已关闭：不再申请通知权限、不再注册周期任务；只保留可选的图片定时拉取
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        runCatching { BackgroundRefresh.cancel(ctx) }
        runCatching {
            if (Repo.autoMediaFetchOn(ctx)) BackgroundRefresh.scheduleMediaFetch(ctx, Repo.mediaFetchInterval(ctx))
            else BackgroundRefresh.cancelMediaFetch(ctx)
            if (Repo.alertNotifyOn(ctx)) BackgroundRefresh.scheduleAlertCheck(ctx, 15)
            else BackgroundRefresh.cancelAlertCheck(ctx)
            if (Repo.dayNightNotifyOn(ctx)) BackgroundRefresh.scheduleDayNightCheck(ctx)
            else BackgroundRefresh.cancelDayNightCheck(ctx)
            if (Repo.abnormalNotifyOn(ctx)) BackgroundRefresh.scheduleAbnormalCheck(ctx, 30)
            else BackgroundRefresh.cancelAbnormalCheck(ctx)
        }
    }

    // 仅当天首次打开自动刷新全国实况；同一天再次打开保留缓存，不自动刷新
    LaunchedEffect(ready) {
        if (!ready || refreshing || !Repo.shouldAutoRefresh) return@LaunchedEffect
        doRefresh()
    }

    // 每次切到天气页，自动刷新当前地点的天气
    LaunchedEffect(tab) {
        if (tab == "weather") {
            val p = places.firstOrNull { it.id == focusId } ?: places.firstOrNull()
            if (p != null) loadWeather(p)
        }
    }

    // 加载已保存地点的天气
    LaunchedEffect(places) {
        places.forEach { p ->
            if (weathers[p.id] == null) loadWeather(p)
        }
    }

    // 隐藏天气页时保证当前不在天气页
    LaunchedEffect(hideWeather) {
        if (hideWeather && tab == "weather") tab = "locate"
    }

    if (!ready) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator(color = AtlasColors.accent, modifier = Modifier.size(30.dp), strokeWidth = 2.5.dp)
                Spacer(Modifier.height(12.dp))
                Text("正在加载天气数据…", color = AtlasColors.textDim, fontSize = 13.sp)
            }
        }
        return
    }

    val tabs = buildList {
        if (!hideWeather) add(Tab("weather", "天气", Icons.Filled.WbSunny))
        add(Tab("locate", "定位", Icons.Filled.MyLocation))
        add(Tab("map", "地图", Icons.Filled.Public))
        add(Tab("rank", "排行", Icons.Filled.Leaderboard))
        add(Tab("about", "设置", Icons.Filled.Settings))
    }

    Scaffold(
        containerColor = Color.Transparent,
        bottomBar = {
            NavigationBar(containerColor = AtlasColors.surface.copy(alpha = 0.96f)) {
                tabs.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t.key,
                        onClick = { tab = t.key; selected = null },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label, fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = AtlasColors.accent,
                            selectedTextColor = AtlasColors.accent,
                            unselectedIconColor = AtlasColors.textDim,
                            unselectedTextColor = AtlasColors.textDim,
                            indicatorColor = AtlasColors.accent.copy(alpha = 0.14f),
                        ),
                    )
                }
            }
        }
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            val sel = selected
            if (sel != null) {
                val curPlace = places.firstOrNull { it.id == focusId } ?: places.firstOrNull()
                val usePrecise = curPlace != null && curPlace.gpsPrecise && curPlace.code == sel.county.code
                DetailScreen(sel, { selected = null },
                    preciseLat = if (usePrecise) curPlace!!.lat else null,
                    preciseLon = if (usePrecise) curPlace!!.lon else null,
                )
            } else {
            when (tab) {
                "weather" -> {
                    val mode = when {
                        places.isEmpty() -> "weather"
                        pickerMode != null -> pickerMode!!
                        else -> null
                    }
                    if (mode != null) {
                        PickerScreen(
                            initialProvince = pickerProvince,
                            showHideToggle = mode != "add",
                            hideWeather = hideWeather,
                            onHideWeatherChange = { hideWeather = it; Repo.setHideWeather(ctx, it) },
                            onSave = { place, hide ->
                                val updated = places.filter { it.id != place.id } + place
                                places = updated
                                Repo.savePlaces(ctx, updated)
                                focusId = place.id
                                pickerMode = null
                                pickerProvince = null
                                if (mode != "add") {
                                    Repo.setHideWeather(ctx, hide)
                                    hideWeather = hide
                                    tab = if (hide) "locate" else "weather"
                                } else {
                                    tab = "weather"
                                }
                                loadWeather(place)
                            },
                            onCancel = if (places.isNotEmpty() && mode != "weather") {
                                { pickerMode = null; pickerProvince = null }
                            } else null,
                        )
                    } else {
                        WeatherHome(
                            places = places,
                            weathers = weathers,
                            focusId = focusId,
                            onCurrentPlace = { currentPlace = it },
                            onReselect = { pickerProvince = null; pickerMode = "reselect" },
                            onAddPlace = { pickerProvince = null; pickerMode = "add" },
                            onRemovePlace = { p ->
                                val updated = places.filter { it.id != p.id }
                                places = updated
                                Repo.savePlaces(ctx, updated)
                            },
                            onRefresh = { p -> loadWeather(p) },
                            onOpenRadar = { p -> radarPlace = p },
                        )
                    }
                }
                "locate" -> Column(Modifier.fillMaxSize()) {
                    LiveBanner(liveState, refreshing, refreshStart) { doRefresh() }
                    Box(Modifier.weight(1f)) {
                        LocateScreen(state, { state = it }) { selected = it }
                    }
                }
                "map" -> MapTab(state, counties, liveState, refreshing, { selected = it }) { actions ->
                    downloadMenu = actions
                }
                "rank" -> RankScreen(
                    counties, currentPlace, rankProv, rankQuery,
                    { rankProv = it }, { rankQuery = it },
                    { selected = it },
                ) { actions ->
                    downloadMenu = actions
                }
                else -> AboutScreen(
                    hideWeather = hideWeather,
                    onHideWeatherChange = { hide ->
                        hideWeather = hide
                        Repo.setHideWeather(ctx, hide)
                        if (!hide) tab = "weather"
                    },
                )
            }
            // 需求7：地图/排行/关于页右上角悬浮刷新按钮；点击弹出进度卡片并自动刷新
            if (tab == "map" || tab == "rank" || tab == "about") {
                Box(
                    Modifier.fillMaxSize().padding(12.dp),
                    contentAlignment = Alignment.TopEnd,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Filled.Refresh, contentDescription = "刷新实时数据",
                            tint = if (refreshing) AtlasColors.textDim else AtlasColors.accent,
                            modifier = Modifier.size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(AtlasColors.surfaceHigh.copy(alpha = 0.9f))
                                .clickable(enabled = !refreshing) { showRefreshBanner = true; doRefresh() }
                                .padding(7.dp)
                        )
                        if (tab == "map" || tab == "rank") {
                            Icon(
                                Icons.Filled.Download, contentDescription = "下载",
                                tint = AtlasColors.accent,
                                modifier = Modifier.size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(AtlasColors.surfaceHigh.copy(alpha = 0.9f))
                                    .clickable { downloadMenu?.let { showDownloadDialog = it } }
                                    .padding(7.dp)
                            )
                        }
                    }
                }
            }
            showDownloadDialog?.let { actions ->
                AlertDialog(
                    onDismissRequest = { showDownloadDialog = null },
                    title = { Text("下载", color = AtlasColors.text, fontSize = 18.sp) },
                    containerColor = AtlasColors.surface,
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            actions.forEach { a ->
                                Text(
                                    a.label,
                                    color = AtlasColors.text,
                                    fontSize = 14.sp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            showDownloadDialog = null
                                            val app = ctx.applicationContext
                                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                                                ContextCompat.checkSelfPermission(app, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                                != PackageManager.PERMISSION_GRANTED
                                            ) {
                                                storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                                pendingAction = a
                                            } else {
                                                Downloads.toast(app, "正在保存：${a.label}")
                                                scope.launch(Dispatchers.IO) {
                                                    runCatching { a.run(app) }
                                                        .onFailure { t ->
                                                            android.util.Log.e("WeatherAtlas", "下载失败: ${a.label}", t)
                                                            Downloads.toast(app, "下载失败：${t.message ?: "未知错误"}")
                                                        }
                                                }
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 12.dp)
                                )
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { showDownloadDialog = null }) {
                            Text("取消", color = AtlasColors.textDim)
                        }
                    },
                )
            }
            // 需求7：临时进度卡片——所有页（天气页、定位页除外）刷新时显示，刷新完隐藏
            if (showRefreshBanner && tab != "weather" && tab != "locate") {
                Box(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp), contentAlignment = Alignment.TopCenter) {
                    LiveBanner(liveState, refreshing, refreshStart) { doRefresh() }
                }
            }
            }
        }
    }

    radarPlace?.let { rp ->
        androidx.activity.compose.BackHandler(enabled = true) { radarPlace = null }
        RadarScreen(
            place = rp,
            locationKey = weathers[rp.id]?.locationKey,
            onClose = { radarPlace = null },
        )
    }
}

@Composable
private fun LiveBanner(s: LiveState, refreshing: Boolean, refreshStart: Long, onRefresh: () -> Unit) {
    val inRefresh = s.loading || refreshing
    // 只在刷新中每秒 tick 估算剩余时间；平时不启动协程，避免无谓的每秒重组。
    var tick by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(inRefresh) {
        if (!inRefresh) return@LaunchedEffect
        while (true) {
            tick = System.currentTimeMillis()
            delay(1000)
        }
    }
    val elapsedSec = if (s.updatedTs > 0) ((tick - s.updatedTs) / 1000).coerceAtLeast(0) else -1
    val progress = if (s.total > 0) (s.done * 100 / s.total).coerceIn(0, 100) else 0
    // 按已完成的真实速率粗估剩余秒数，刷新中每秒更新。
    val startTs = if (s.startedTs > 0) s.startedTs else refreshStart
    val etaSec = if (inRefresh && s.done > 0 && startTs > 0 && s.total > s.done) {
        val spent = ((tick - startTs) / 1000.0).coerceAtLeast(1.0)
        val rate = s.done / spent
        if (rate > 0.02) ((s.total - s.done) / rate).toInt().coerceAtMost(3600) else -1
    } else -1
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AtlasColors.surfaceHigh.copy(alpha = 0.7f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (inRefresh) AtlasColors.warn else AtlasColors.accent2)
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                when {
                    inRefresh -> "实时刷新中 ${s.done}/${s.total}"
                    elapsedSec in 0..9 -> "实时数据刚刚更新"
                    elapsedSec in 10..59 -> "实时数据已更新"
                    else -> "实时数据未更新"
                },
                color = AtlasColors.text, fontSize = 12.sp, fontWeight = FontWeight.Medium
            )
            when {
                inRefresh -> {
                    Text(
                        "已完成 $progress% · ${s.done}/${s.total}" + if (etaSec >= 0) " · 约剩 ${etaSec} 秒" else "",
                        color = AtlasColors.textDim, fontSize = 10.sp
                    )
                    Spacer(Modifier.height(3.dp))
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier.fillMaxWidth().height(3.dp),
                        color = AtlasColors.accent,
                        trackColor = AtlasColors.textDim.copy(alpha = 0.2f),
                    )
                }
                s.updatedAt.isNotBlank() -> Text("上次更新 ${s.updatedAt} · ${if (s.covered > 0) s.covered else s.done} 个区县", color = AtlasColors.textDim, fontSize = 10.sp)
                else -> Text("尚无缓存，点右侧刷新", color = AtlasColors.textDim, fontSize = 10.sp)
            }
        }
        Text(
            if (inRefresh) "刷新中" else "刷新",
            color = if (inRefresh) AtlasColors.textDim else AtlasColors.accent,
            fontSize = 12.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = !inRefresh) { onRefresh() }
                .padding(6.dp)
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MapTab(
    state: AtlasState,
    counties: List<com.weather.atlas.data.County>,
    liveState: LiveState,
    refreshing: Boolean,
    onSelect: (MatchResult) -> Unit,
    onDownloadActions: (List<DownloadAction>) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val highlight = remember(state) {
        if (state.searched) state.results.take(15).map { it.county.code }.toSet() else emptySet()
    }
    var layer by remember { mutableStateOf("temp") } // temp / radar / sat / wind / typhoon / 新图层
    var radar by remember { mutableStateOf<List<RadarFrame>>(emptyList()) }
    var sat by remember { mutableStateOf<List<RadarFrame>>(emptyList()) }
    var wind by remember { mutableStateOf<List<RadarFrame>>(emptyList()) }
    var typhoons by remember { mutableStateOf<List<Typhoon>>(emptyList()) }
    var liveTyphoons by remember { mutableStateOf<List<Typhoon>>(emptyList()) }
    var selectedTyphoonId by remember { mutableStateOf<String?>(null) }
    var selectedPoint by remember { mutableStateOf<Pair<Typhoon, com.weather.atlas.data.TyphoonPoint>?>(null) }
    var typhoonDialog by remember { mutableStateOf(false) }
    var typhoonPlaying by remember { mutableStateOf(false) }
    var typhoonFrame by remember { mutableIntStateOf(0) }
    var allTyphoonYear by remember { mutableStateOf<Int?>(null) } // 「所有」模式：显示该年全部台风路径
    var typhoonYearDates by remember { mutableStateOf<List<Long>>(emptyList()) } // 按日时间轴的日期列表（今年1月1日～今天）
    var typhoonPlayFps by remember { mutableIntStateOf(7) } // 播放速度：默认 7x，下拉可选 1x/3x/5x/7x/10x
    var typhoonSpeedMenu by remember { mutableStateOf(false) }
    val typhoonTileEpoch by remember { mutableIntStateOf(0) } // 本次会话固定：旧错误瓦片缓存已失效，重新拼底图
    var typhoonLoadProgress by remember { mutableStateOf<String?>(null) } // 全年台风加载进度
    var loadingLayer by remember { mutableStateOf<String?>(null) }
    var preload by remember { mutableStateOf("") }
    var satLoading by remember { mutableStateOf(false) }
    var satFailed by remember { mutableStateOf(false) }
    var satReload by remember { mutableIntStateOf(0) }
    var tempCharts by remember { mutableStateOf<List<RadarFrame>>(emptyList()) }
    var showTempCharts by remember { mutableStateOf(false) }
    var windCharts by remember { mutableStateOf<List<RadarFrame>>(emptyList()) }
    var showWindCharts by remember { mutableStateOf(false) }
    var frameIndex by remember { mutableIntStateOf(0) }
    var radarTimeline by remember { mutableStateOf<List<RadarTimelineFrame>>(emptyList()) }
    var radarCacheLabel by remember { mutableStateOf("") }
    var satFrameIndex by remember { mutableIntStateOf(0) }
    var tempFrameIndex by remember { mutableIntStateOf(0) }

    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(showTempCharts) {
        if (!showTempCharts) return@LaunchedEffect
        val cached = withContext(kotlinx.coroutines.Dispatchers.IO) { Repo.mediaTempFrames(ctx) }
        if (cached.isNotEmpty() && tempCharts.isEmpty()) tempCharts = cached.sortedBy { Repo.nmcRadarEpoch(it.url) }
        val live = runCatching { Repo.fetchTempCharts() }.getOrDefault(emptyList())
        val merged = (live + cached)
            .map { it.copy(url = it.url.substringBefore("?")) }
            .distinctBy { it.url }.sortedBy { Repo.nmcRadarEpoch(it.url) }
        if (merged.isNotEmpty() && merged.map { it.url } != tempCharts.map { it.url }) tempCharts = merged
        if (merged.isNotEmpty()) scope.launch {
            runCatching { Repo.preloadImages(merged.take(24).map { it.url }) }
        }
    }
    LaunchedEffect(showWindCharts) {
        if (!showWindCharts) return@LaunchedEffect
        windCharts = runCatching { Repo.fetchWindCharts() }.getOrDefault(emptyList())
            .ifEmpty { Repo.preWind }
            .distinctBy { it.url }
            .sortedBy { Repo.nmcRadarEpoch(it.url) }
    }
    // 雷达图层缓存计数：与云图「已缓存云图 xx/xx」一致，随缓存落盘刷新
    LaunchedEffect(layer, radarTimeline, frameIndex) {
        if (layer != "radar") { radarCacheLabel = ""; return@LaunchedEffect }
        val urls = radarTimeline.map { it.url }.filter { it.isNotBlank() }
        if (urls.isEmpty()) { radarCacheLabel = ""; return@LaunchedEffect }
        while (true) {
            val n = withContext(kotlinx.coroutines.Dispatchers.IO) { urls.count { Repo.hasCachedBytes(it) } }
            radarCacheLabel = "已缓存雷达图 $n/${urls.size}"
            kotlinx.coroutines.delay(2000)
        }
    }
    LaunchedEffect(layer, Repo.frameVersion, satReload) {
        loadingLayer = layer
        when (layer) {
            "wind" -> { /* 风场改为自绘，不需要图片 */ }
            "sat" -> {
                satLoading = true
                satFailed = false
                val cached = withContext(kotlinx.coroutines.Dispatchers.IO) { Repo.mediaSatFrames(ctx) }
                val live = withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { Repo.fetchSatelliteFrames() }.getOrDefault(emptyList())
                }
                // 云图 0 号帧是最新：只合并页面抓到的真实帧与已缓存帧，不再凭时间规则编造帧
                // cached 优先：开启超清缓存时 mediaSatFrames 返回原图 URL，同一时刻去重保留高清帧
                sat = (cached + live)
                    .map { it.copy(url = it.url.substringBefore("?")) }
                    .sortedBy { Repo.nmcRadarEpoch(it.url) }
                    .distinctBy { Repo.nmcRadarEpoch(it.url) }
                satLoading = false
                satFailed = sat.isEmpty()
                if (sat.isNotEmpty()) {
                    val total = sat.size
                    val cachedCount = withContext(kotlinx.coroutines.Dispatchers.IO) {
                        sat.count { com.weather.atlas.data.Repo.hasCachedBytes(it.url) }
                    }
                    preload = "已缓存云图 $cachedCount/$total"
                    // 预取放到独立协程里，不阻塞「正在获取云图…」的结束；按真实结果刷新张数
                    val target = sat.map { it.url }
                    scope.launch {
                        runCatching {
                            Repo.preloadImages(target) { _, _ ->
                                val nowCached = withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    target.count { com.weather.atlas.data.Repo.hasCachedBytes(it) }
                                }
                                preload = "已缓存云图 $nowCached/$total"
                            }
                            val finalCached = withContext(kotlinx.coroutines.Dispatchers.IO) {
                                target.count { com.weather.atlas.data.Repo.hasCachedBytes(it) }
                            }
                            preload = "已缓存云图 $finalCached/$total"
                        }
                    }
                }
            }
            "typhoon" -> {
                Repo.refreshTyphoons()
                liveTyphoons = Repo.typhoons
                // 按今年1月1日～今天的日期轴加载，没台风的日子也算一帧
                val days = typhoonDateAxis(java.time.LocalDate.now().year, untilToday = true)
                typhoonYearDates = days
                val yearTyphoons = Repo.fetchTyphoonsThisYearToDate()
                if (selectedTyphoonId == null) {
                    typhoons = yearTyphoons
                    allTyphoonYear = null
                    // 进台风页从 1/1 开始，不自动跳到末尾
                    typhoonFrame = 0
                    typhoonPlaying = false
                } else if (allTyphoonYear != null) {
                    // 往年「所有」模式保持当前年份全部台风数据，不被今年实时列表覆盖
                }
            }
        }
        loadingLayer = null
        if (layer != "sat") preload = ""
    }

    val layers = buildList {
        add("temp" to "气温")
        add("radar" to "雷达")
        add("sat" to "云图")
        add("wind" to "风场")
        add("precip" to "降水")
        add("humidity" to "湿度")
        add("pressure" to "气压")
        add("visibility" to "能见度")
        add("aqi" to "空气质量")
        add("gust" to "阵风")
        add("dew" to "露点")
        add("feels" to "体感")
        add("typhoon" to "台风")
    }
    // 常驻「气温 / 雷达 / 云图 / 展开」，展开后显示全部图层
    var layersExpanded by remember { mutableStateOf(false) }
    val pinned = listOf("temp" to "气温", "radar" to "雷达", "sat" to "云图")
    val shownLayers = if (layersExpanded) layers else pinned

    // 下载菜单：按当前图层显示对应分组（用户指定清单），分组内顺序固定；原有打包/提示词放在末尾「其它」区。
    LaunchedEffect(layer, showTempCharts, showWindCharts, tempCharts, windCharts, sat, satFrameIndex,
        radarTimeline, frameIndex, tempFrameIndex, counties, liveState.updatedAt, onDownloadActions,
        typhoons, allTyphoonYear, selectedTyphoonId) {
        val ts = Downloads.stamp()
        val updatedStr = liveState.updatedAt.ifBlank { "实时" }
        val acts = ArrayList<DownloadAction>()
        val yearNow = LocalDate.now().year

        fun addLayerPngHtml(kind: String, name: String) {
            acts.add(DownloadAction("保存本APP自制${name}图(.png)") { cx ->
                val bmp = PngExport.buildLayerPoster(counties, Repo.provinces, Downloads.EXPORT_BOUNDS, kind, updatedStr)
                val uri = Downloads.savePngToGallery(cx, bmp, "${name}-自制-${ts}")
                Downloads.toast(cx, "已保存：$uri")
            })
            acts.add(DownloadAction("保存本APP自制${name}图(.html)") { cx ->
                val html = Downloads.buildLayerHtml(cx, counties, Repo.provinces, Downloads.EXPORT_BOUNDS, kind, updatedStr)
                Downloads.saveHtml(cx, "${name}-自制-${ts}.html", html)
            })
        }

        // 全页全国天气地图：所有图层分组的下载菜单都提供这一项（不只是温度图）。
        fun addFullPageAction() {
            acts.add(DownloadAction("保存全页全国天气地图(.html)") { cx ->
                val tFrames = Repo.mediaTempFrames(cx)
                val sFrames = Repo.mediaSatFrames(cx)
                val rFrames = Repo.mediaNmcRadarFrames(cx)
                val wFrames = windCharts.ifEmpty { Repo.preWind }
                val tyThis = Repo.fetchTyphoonsThisYearToDate().ifEmpty { typhoons.filter { it.year == yearNow } }
                val tyLast = Repo.fetchTyphoonYearDetails(yearNow - 1)
                val html = Downloads.buildFullPageHtml(
                    cx, counties, Repo.provinces, Downloads.EXPORT_BOUNDS, updatedStr,
                    tFrames, sFrames, rFrames, wFrames, tyThis, tyLast,
                )
                Downloads.saveHtml(cx, "全页全国天气地图-${ts}.html", html, "已保存全页地图（含 ${tFrames.size + sFrames.size + rFrames.size + wFrames.size} 帧缓存）")
            })
        }

        // 温度图分组的全页地图放在第一项（与原布局一致）；其余分组也都在各自菜单顶部提供。
        if (layer != "temp") addFullPageAction()
        when (layer) {
            "temp" -> {
                addFullPageAction()
                addLayerPngHtml("temp", "温度")
            }
            "radar" -> {
                val cur = radarTimeline.getOrNull(frameIndex) ?: radarTimeline.firstOrNull()
                val lowUrl = cur?.url ?: ""
                // 低清取当前帧原图 url；高清无独立参数：/small/→/medium/，/medium/→去掉 medium（无损原图），失败回退原图。
                val hdUrl = when {
                    lowUrl.contains("/small/") -> lowUrl.replace("/small/", "/medium/")
                    lowUrl.contains("/medium/") -> lowUrl.replace("/medium/", "/")
                    else -> lowUrl
                }
                acts.add(DownloadAction("保存当前雷达图(低清)(.png)") { cx ->
                    val url = lowUrl.ifBlank { throw IllegalStateException("暂无雷达帧") }
                    val b = Repo.fetchBytes(url) ?: throw IllegalStateException("雷达图下载失败")
                    val bmp = Downloads.decode(b) ?: throw IllegalStateException("图片解码失败")
                    val uri = Downloads.savePngToGallery(cx, bmp, "雷达-低清-${ts}")
                    Downloads.toast(cx, "已保存：$uri")
                })
                acts.add(DownloadAction("保存当前雷达图(高清)(.png)") { cx ->
                    val first = hdUrl.ifBlank { throw IllegalStateException("暂无雷达帧") }
                    var bytes: ByteArray? = null
                    for (u in listOf(first, lowUrl).filter { it.isNotBlank() }.distinct()) {
                        bytes = Repo.fetchBytes(u)
                        if (bytes != null) break
                    }
                    val b = bytes ?: throw IllegalStateException("高清雷达图下载失败")
                    val bmp = Downloads.decode(b) ?: throw IllegalStateException("图片解码失败")
                    val uri = Downloads.savePngToGallery(cx, bmp, "雷达-高清-${ts}")
                    Downloads.toast(cx, "已保存：$uri")
                })
                acts.add(DownloadAction("保存所有缓存雷达图(低清)(.zip)") { cx ->
                    // 缓存帧本身是低清版本；缓存索引为空时回退时间轴中的 NMC 帧
                    val frames = Repo.mediaNmcRadarFrames(cx).ifEmpty { radarTimeline.mapNotNull { it.nmc } }
                    if (frames.isEmpty()) throw IllegalStateException("暂无雷达缓存帧")
                    val f = Downloads.buildFramesZip(cx, frames, "雷达-低清全部-${frames.size}张-${ts}.zip")
                    Downloads.toast(cx, "已保存：${f.absolutePath}")
                    Downloads.shareFile(cx, f, "application/zip")
                })
                acts.add(DownloadAction("保存所有缓存雷达图(网页)(.html)") { cx ->
                    // 缓存 + 当前时间轴（国家气象网可提供 24h），保证网页至少覆盖 12 小时。
                    val cached = Repo.mediaNmcRadarFrames(cx)
                    val live = radarTimeline.mapNotNull { it.nmc }
                    val frames = (cached + live).distinctBy { it.url }
                        .sortedBy { Repo.nmcRadarEpochOf(it).let { ep -> if (ep > 0L) ep else Repo.nmcRadarEpoch(it.url) } }
                    if (frames.isEmpty()) throw IllegalStateException("暂无雷达缓存帧")
                    val html = Downloads.buildFramesHtml(cx, frames, "radar", "雷达回波缓存帧")
                    Downloads.saveHtml(cx, "雷达缓存帧-${frames.size}张-${ts}.html", html)
                })
            }
            "sat" -> {
                val cur = sat.getOrNull(satFrameIndex) ?: sat.firstOrNull()
                val lowUrl = cur?.url ?: ""
                // 云图低清就是当前 medium 地址；高清去 /medium/ 取原图，失败回退低清。
                val hdUrl = if (lowUrl.contains("/medium/")) lowUrl.replace("/medium/", "/") else lowUrl
                acts.add(DownloadAction("保存当前云图(低清)(.png)") { cx ->
                    val url = lowUrl.ifBlank { throw IllegalStateException("暂无云图帧") }
                    val b = Repo.fetchBytes(url) ?: throw IllegalStateException("云图下载失败")
                    val bmp = Downloads.decode(b) ?: throw IllegalStateException("图片解码失败")
                    val uri = Downloads.savePngToGallery(cx, bmp, "云图-低清-${ts}")
                    Downloads.toast(cx, "已保存：$uri")
                })
                acts.add(DownloadAction("保存当前云图(高清)(.png)") { cx ->
                    val first = hdUrl.ifBlank { throw IllegalStateException("暂无云图帧") }
                    var bytes: ByteArray? = null
                    for (u in listOf(first, lowUrl).filter { it.isNotBlank() }.distinct()) {
                        bytes = Repo.fetchBytes(u)
                        if (bytes != null) break
                    }
                    val b = bytes ?: throw IllegalStateException("高清云图下载失败")
                    val bmp = Downloads.decode(b) ?: throw IllegalStateException("图片解码失败")
                    val uri = Downloads.savePngToGallery(cx, bmp, "云图-高清-${ts}")
                    Downloads.toast(cx, "已保存：$uri")
                })
                acts.add(DownloadAction("保存所有缓存云图(低清)(.zip)") { cx ->
                    // 合并当前 sat 列表与本地缓存帧（按 URL 去重）
                    val local = withContext(Dispatchers.IO) { Repo.mediaSatFrames(cx) }
                    val frames = (sat + local).distinctBy { it.url }
                    if (frames.isEmpty()) throw IllegalStateException("暂无云图缓存帧")
                    val f = Downloads.buildFramesZip(cx, frames, "云图-低清全部-${frames.size}张-${ts}.zip")
                    Downloads.toast(cx, "已保存：${f.absolutePath}")
                    Downloads.shareFile(cx, f, "application/zip")
                })
                acts.add(DownloadAction("保存所有缓存云图(网页)(.html)") { cx ->
                    val local = withContext(Dispatchers.IO) { Repo.mediaSatFrames(cx) }
                    val frames = (sat + local).distinctBy { it.url }
                    if (frames.isEmpty()) throw IllegalStateException("暂无云图缓存帧")
                    val html = Downloads.buildFramesHtml(cx, frames, "cloud", "卫星云图缓存帧")
                    Downloads.saveHtml(cx, "云图缓存帧-${frames.size}张-${ts}.html", html)
                })
            }
            "wind" -> {
                acts.add(DownloadAction("保存当前国家气象网风场图(.png)") { cx ->
                    val frames = windCharts.ifEmpty { Repo.fetchWindCharts().ifEmpty { Repo.preWind } }
                    val f = frames.firstOrNull() ?: throw IllegalStateException("暂无风场图")
                    val b = Repo.fetchBytes(f.url) ?: throw IllegalStateException("风场图下载失败")
                    val bmp = Downloads.decode(b) ?: throw IllegalStateException("图片解码失败")
                    val uri = Downloads.savePngToGallery(cx, bmp, "风场-国家气象网-${ts}")
                    Downloads.toast(cx, "已保存：$uri")
                })
                acts.add(DownloadAction("保存APP自制风场图(网页)(.html)") { cx ->
                    val html = Downloads.buildWindHtml(cx, counties, Repo.provinces, Downloads.EXPORT_BOUNDS, updatedStr)
                    Downloads.saveHtml(cx, "风场-自制-${ts}.html", html)
                })
            }
            "typhoon" -> {
                val singleSelected = selectedTyphoonId != null &&
                    allTyphoonYear == null && !selectedTyphoonId!!.startsWith("all-")
                val menuYear = allTyphoonYear
                    ?: if (singleSelected) typhoons.firstOrNull { it.id == selectedTyphoonId }?.year
                        ?: typhoons.firstOrNull()?.year ?: yearNow
                    else selectedTyphoonId?.removePrefix("all-")?.toIntOrNull()
                        ?: typhoons.firstOrNull { it.year > 0 }?.year
                        ?: yearNow
                suspend fun loadYearTyphoons(): List<Typhoon> {
                    val cached = typhoons.filter { it.year == menuYear }
                    if (cached.size > 1 && !singleSelected) return cached
                    val fromYearFetch = Repo.fetchTyphoonYear(menuYear).size
                    if (cached.size >= fromYearFetch && cached.isNotEmpty() && !singleSelected) return cached
                    return Repo.fetchTyphoonYearDetails(menuYear).ifEmpty {
                        if (menuYear == yearNow) Repo.fetchTyphoonsThisYearToDate() else cached
                    }
                }
                suspend fun loadSingleTyphoon(): Typhoon? {
                    val sid = selectedTyphoonId
                    val local = typhoons.firstOrNull { it.id == sid }
                        ?: typhoons.singleOrNull()
                    val sum = Repo.typhoonIndexSnapshot().firstOrNull { it.id == sid }
                    if (sum != null) {
                        val full = Repo.fetchTyphoon(sum)
                        if (full != null && full.points.size >= (local?.points?.size ?: 0)) return full
                    }
                    return local
                }
                if (singleSelected) {
                    val localOne = typhoons.firstOrNull { it.id == selectedTyphoonId }
                        ?: typhoons.singleOrNull()
                    val tyName = (localOne?.cnName?.ifBlank { localOne.name } ?: localOne?.name)
                        ?.ifBlank { "当前" } ?: "当前"
                    acts.add(DownloadAction("保存「${tyName}」台风轨迹图(.png)") { cx ->
                        val t = loadSingleTyphoon() ?: throw IllegalStateException("暂无该台风数据")
                        val label = t.cnName.ifBlank { t.name }.ifBlank { tyName }
                        val bmp = PngExport.buildTyphoonPoster(
                            listOf(t), Repo.provinces, Downloads.TYPHOON_BOUNDS, "track", "「${label}」台风轨迹图",
                        )
                        val uri = Downloads.savePngToGallery(cx, bmp, "${label}-台风轨迹图-${ts}")
                        Downloads.toast(cx, "已保存：$uri")
                    })
                    acts.add(DownloadAction("保存「${tyName}」台风轨迹(.html)") { cx ->
                        val t = loadSingleTyphoon() ?: throw IllegalStateException("暂无该台风数据")
                        val label = t.cnName.ifBlank { t.name }.ifBlank { tyName }
                        val data = Downloads.buildTyphoonHtmlData(
                            listOf(t), Repo.provinces, Downloads.TYPHOON_BOUNDS, "single",
                            t.year.takeIf { it > 0 } ?: yearNow, listOf(t.year.takeIf { it > 0 } ?: yearNow),
                        )
                        Downloads.saveHtml(cx, "${label}-台风轨迹-${ts}.html", Downloads.buildTyphoonHtml(cx, data))
                    })
                } else {
                    acts.add(DownloadAction("保存所有台风出生点(.png)") { cx ->
                        val list = loadYearTyphoons()
                        if (list.isEmpty()) throw IllegalStateException("暂无 ${menuYear} 年台风数据")
                        val bmp = PngExport.buildTyphoonPoster(
                            list, Repo.provinces, Downloads.TYPHOON_BOUNDS, "birth", "${menuYear}年台风出生点",
                        )
                        val uri = Downloads.savePngToGallery(cx, bmp, "${menuYear}年台风出生点-${ts}")
                        Downloads.toast(cx, "已保存：$uri")
                    })
                    acts.add(DownloadAction("保存所有台风轨迹图(.html)") { cx ->
                        val list = loadYearTyphoons()
                        if (list.isEmpty()) throw IllegalStateException("暂无 ${menuYear} 年台风数据")
                        val data = Downloads.buildTyphoonHtmlData(
                            list, Repo.provinces, Downloads.TYPHOON_BOUNDS, "annual", menuYear, listOf(menuYear, menuYear - 1),
                        )
                        Downloads.saveHtml(cx, "台风轨迹-${menuYear}-${ts}.html", Downloads.buildTyphoonHtml(cx, data))
                    })
                }
            }
            else -> {
                val name = when (layer) {
                    "precip" -> "降水"
                    "humidity" -> "湿度"
                    "pressure" -> "气压"
                    "visibility" -> "能见度"
                    "aqi" -> "空气质量"
                    "gust" -> "阵风"
                    "dew" -> "露点"
                    "feels" -> "体感"
                    else -> "温度"
                }
                addLayerPngHtml(layer, name)
            }
        }

        // 其它：气温历史图网页与打包（仅温度图）
        if (layer == "temp" && tempCharts.isNotEmpty()) {
            acts.add(DownloadAction("下载国家气象逐小时气温图网页(.html)") { cx ->
                val html = Downloads.buildFramesHtml(cx, tempCharts, "history", "国家气象逐小时气温图")
                Downloads.saveHtml(cx, "气温历史帧-${tempCharts.size}张-${ts}.html", html)
            })
            acts.add(DownloadAction("下载全部(${tempCharts.size}张)国家气象气温图(.zip)") { cx ->
                val f = Downloads.buildFramesZip(cx, tempCharts, "气温-国家气象全部-${tempCharts.size}张-${ts}.zip")
                Downloads.toast(cx, "已保存：${f.absolutePath}")
            })
        }

        onDownloadActions(acts)
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("全国天气地图", color = AtlasColors.text, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    if (liveState.updatedAt.isNotBlank()) "全国${liveState.updatedAt}数据 · ${counties.count { it.hasLive }} / ${Repo.counties.size} 个区县有数据"
                    else "实时数据加载中…",
                    color = AtlasColors.textDim, fontSize = 12.sp
                )
            }
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            shownLayers.forEach { (k, lb) ->
                Pill(lb, layer == k, {
                    layer = k
                    // 点「台风」按钮后自动收起图层列表
                    if (k == "typhoon") layersExpanded = false
                })
            }
            Pill(if (layersExpanded) "收起" else "展开", false, { layersExpanded = !layersExpanded })
        }
        if (preload.isNotBlank()) {
            Text(preload, color = AtlasColors.textDim, fontSize = 11.sp)
        }
        if (radarCacheLabel.isNotBlank()) {
            Text(radarCacheLabel, color = AtlasColors.textDim, fontSize = 11.sp)
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            when (layer) {
                // 雷达拼图改回小米天气雷达（与旧版一致）
                "radar" -> XmRadarMapLayer(
                    counties = counties,
                    bounds = Repo.bounds,
                    highlightCodes = highlight,
                    selectedCode = state.results.firstOrNull()?.county?.code,
                    onSelectCounty = { c -> onSelect(emptyResult(c)) },
                    modifier = Modifier.fillMaxSize(),
                    onFrameIndex = { frameIndex = it },
                    onTimeline = { radarTimeline = it },
                )
                "sat" -> if (sat.isEmpty()) {
                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp)).background(Color(0xFF0B1526)),
                        contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                if (satLoading) "正在获取云图…" else "暂无云图数据",
                                color = AtlasColors.textDim, fontSize = 13.sp,
                            )
                            if (!satLoading) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "点击重试", color = AtlasColors.accent, fontSize = 12.sp,
                                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                                        .clickable { satReload++ }.padding(6.dp),
                                )
                            }
                        }
                    }
                } else FrameLayer(sat, "云图", Modifier.fillMaxSize(), onFrameIndex = { satFrameIndex = it })
                "wind" -> Box(Modifier.fillMaxSize()) {
                    if (!showWindCharts) {
                        ChinaMap(
                            provinces = Repo.provinces,
                            counties = counties,
                            bounds = Repo.bounds,
                            highlightCodes = highlight,
                            selectedCode = state.results.firstOrNull()?.county?.code,
                            onSelectCounty = { c -> onSelect(emptyResult(c)) },
                            showCityLabels = false,
                            showProvinceBorders = true,
                            showProvinceNames = true,
                            showCountyDots = false,
                            showWind = true,
                            layerKind = "wind",
                            liveTimeLabel = liveState.updatedAt,
                            modifier = Modifier.fillMaxSize()
                        )
                        Text(
                            "查看国家气象网图片",
                            color = AtlasColors.text, fontSize = 12.sp,
                            modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xCC0A1322))
                                .clickable { showWindCharts = true }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    } else {
                        Box(Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp)).background(Color(0xFF0B1526))) {
                            FrameLayer(windCharts, "风场", Modifier.fillMaxSize(), showControls = false)
                            Text(
                                "返回地图",
                                color = AtlasColors.text, fontSize = 12.sp,
                                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xCC0A1322))
                                    .clickable { showWindCharts = false }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
                "typhoon" -> Column(Modifier.fillMaxSize()) {
                    val tb = remember { MapBounds(95.0, 165.0, -5.0, 50.0) }
                    // 按日期时间轴：1月1日～今天/12月31日每日一帧；选中单个台风时按该台风路径点数逐帧
                    val singleTyphoon = selectedTyphoonId != null && allTyphoonYear == null
                    val dateAxisMode = selectedTyphoonId == null || allTyphoonYear != null
                    val axisDates = if (allTyphoonYear != null) {
                        remember(allTyphoonYear) { typhoonDateAxis(allTyphoonYear!!, untilToday = false) }
                    } else typhoonYearDates
                    val liveCount = typhoons.maxOfOrNull { ty -> ty.points.count { p -> !p.forecast } } ?: 0
                    val frameCount = if (dateAxisMode) axisDates.size.coerceAtLeast(1)
                    else liveCount.coerceAtLeast(1)
                    val frame = typhoonFrame.coerceIn(0, frameCount - 1)
                    val curDayMs = if (!dateAxisMode || axisDates.isEmpty()) null
                        else axisDates[frame.coerceIn(0, axisDates.size - 1)]
                    fun dayOf(t: String): Long? {
                        val s = t.trim()
                        if (s.length < 8) return null
                        val y = s.substring(0, 4).toIntOrNull() ?: return null
                        val m = s.substring(4, 6).toIntOrNull() ?: return null
                        val d = s.substring(6, 8).toIntOrNull() ?: return null
                        return try { java.time.LocalDate.of(y, m, d).toEpochDay() * 86_400_000L }
                        catch (e: Exception) { null }
                    }
                    val displayTyphoons = remember(typhoons, frame, curDayMs, dateAxisMode) {
                        typhoons.map { ty ->
                            val live = ty.points.filter { !it.forecast }
                            val kept = ArrayList<com.weather.atlas.data.TyphoonPoint>()
                            if (!dateAxisMode) {
                                kept.addAll(live.take(frame + 1))
                                if (frame >= live.size - 1) kept.addAll(ty.points.filter { it.forecast })
                            } else {
                                // 日期轴：保留该日及之前所有实况点；台风停止（最后实况点次日）立即整条消失
                                val upto = live.filter { p ->
                                    (dayOf(p.time) ?: Long.MAX_VALUE) <= (curDayMs ?: Long.MAX_VALUE)
                                }
                                val lastDay = live.lastOrNull()?.let { dayOf(it.time) }
                                val expired = lastDay != null && (curDayMs ?: Long.MAX_VALUE) > lastDay
                                if (!expired) kept.addAll(upto)
                                else if (frame == frameCount - 1 && !singleTyphoon) {
                                    // 年度最后一帧：已停止的台风只留出生点，展示全年台风总览
                                    live.firstOrNull()?.let { kept.add(it) }
                                }
                            }
                            ty.copy(points = kept)
                        }
                    }
                    LaunchedEffect(typhoonPlaying, frameCount, typhoonPlayFps) {
                        if (!typhoonPlaying) return@LaunchedEffect
                        val tickMs = 1000L / typhoonPlayFps
                        while (true) {
                            delay(tickMs)
                            if (typhoonFrame >= frameCount - 1) {
                                typhoonPlaying = false
                                break
                            }
                            typhoonFrame += 1
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Pill("选择台风", true, { typhoonDialog = true })
                        if (selectedTyphoonId != null) {
                            Pill("回到当前台风", false, {
                                selectedTyphoonId = null
                                allTyphoonYear = null
                                scope.launch {
                                    typhoons = Repo.fetchTyphoonsThisYearToDate()
                                    selectedPoint = null
                                    typhoonPlaying = false
                                    typhoonFrame = typhoonYearDates.size - 1
                                }
                            })
                        }
                    }
                    // 顶部状态：按日期显示当日活动台风（无台风日 / 单个 / 多个）
                    val dayLabel = curDayMs?.let {
                        java.time.Instant.ofEpochMilli(it)
                            .atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                            .let { d -> "${d.year}年${"%02d".format(d.monthValue)}月${"%02d".format(d.dayOfMonth)}日" }
                    }
                    val activeToday = displayTyphoons.mapNotNull { ty ->
                        val last = ty.points.lastOrNull { !it.forecast } ?: return@mapNotNull null
                        val active = if (!dateAxisMode) last
                        else ty.points.filter { !it.forecast && (dayOf(it.time) ?: -1) == curDayMs }.lastOrNull()
                        if (active == null) null else ty to active
                    }
                    Column(
                        Modifier.fillMaxWidth().padding(bottom = 6.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xCC0A1322))
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        if (singleTyphoon) {
                            val ty = typhoons.firstOrNull()
                            // 播放/拖动时用当前帧对应的实况点，不固定取最后一点
                            val last = ty?.let { t ->
                                val livePts = t.points.filter { !it.forecast }
                                livePts.getOrNull(frame.coerceIn(0, (livePts.size - 1).coerceAtLeast(0)))
                            }
                            if (ty != null && last != null) {
                                Text(
                                    buildString {
                                        val num = ty.number?.substringAfter('-') ?: ""
                                        if (num.isNotBlank()) append("${num}号 ")
                                        append(ty.cnName.ifBlank { ty.name })
                                        append(" ${ty.name} · ")
                                        append("${Repo.typhoonStatusLabel(ty.status, ty.name)} · ")
                                        append("${levelName(last.level)} · ${beaufort(last.wind)}级")
                                    },
                                    color = AtlasColors.text, fontSize = 13.sp, fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    "${fmtTyphoonTime(last.time)} · ${last.lon}°E, ${last.lat}°N",
                                    color = AtlasColors.textDim, fontSize = 11.sp
                                )
                            }
                        } else if (dayLabel != null) {
                            if (activeToday.isEmpty()) {
                                Text("$dayLabel · 当日无台风", color = AtlasColors.text, fontSize = 13.sp)
                            } else if (activeToday.size == 1) {
                                val (ty, p) = activeToday[0]
                                Text(
                                    "${fmtTyphoonTime(p.time)} · ${ty.cnName.ifBlank { ty.name }} · ${Repo.typhoonStatusLabel(ty.status, ty.name)} · ${beaufort(p.wind)}级",
                                    color = AtlasColors.text, fontSize = 13.sp, fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(2.dp))
                                Text("${p.lon}°E, ${p.lat}°N", color = AtlasColors.textDim, fontSize = 11.sp)
                            } else {
                                Text(dayLabel, color = AtlasColors.text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    activeToday.joinToString(" / ") { (ty, p) ->
                                        "${ty.cnName.ifBlank { ty.name }} · ${Repo.typhoonStatusLabel(ty.status, ty.name)} · ${beaufort(p.wind)}级"
                                    },
                                    color = AtlasColors.textDim, fontSize = 11.sp
                                )
                            }
                        }
                    }
                    ChinaMap(
                        provinces = Repo.provinces,
                        counties = counties,
                        bounds = tb,
                        highlightCodes = highlight,
                        selectedCode = state.results.firstOrNull()?.county?.code,
                        onSelectCounty = { c -> onSelect(emptyResult(c)) },
                        typhoons = displayTyphoons,
                        showTyphoons = true,
                        showCountyDots = false,
                        showCityLabels = false,
                        showProvinceBorders = false,
                        layerKind = "typhoon",
                        gaodeTiles = rememberGaodeTiles(tb, enabled = true, cacheBust = typhoonTileEpoch),
                        onSelectTyphoonPoint = { ty, pt -> selectedPoint = ty to pt },
                        selectedTyphoonId = selectedTyphoonId,
                        modifier = Modifier.fillMaxWidth().weight(1f)
                    )
                    Spacer(Modifier.height(8.dp))
                    if (typhoonLoadProgress != null) {
                        Text(
                            typhoonLoadProgress!!,
                            color = AtlasColors.text, fontSize = 12.sp,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(4.dp).padding(bottom = 6.dp),
                            color = Color(0xFF7FC4FF),
                            trackColor = Color(0xFF26354F),
                        )
                    }
                    if (typhoons.isEmpty()) {
                        Text(
                            if (loadingLayer == "typhoon") "正在获取台风路径…" else "暂无台风数据（当前西北太平洋无活动台风），可点「选择台风」查看往年台风",
                            color = AtlasColors.textDim, fontSize = 12.sp
                        )
                    }
                    if (frameCount > 1) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = { typhoonPlaying = !typhoonPlaying }) {
                                Icon(
                                    if (typhoonPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                    contentDescription = if (typhoonPlaying) "暂停" else "播放",
                                    tint = AtlasColors.text,
                                )
                            }
                            Slider(
                                value = frame.toFloat(),
                                onValueChange = { typhoonPlaying = false; typhoonFrame = it.toInt().coerceIn(0, frameCount - 1) },
                                valueRange = 0f..(frameCount - 1).toFloat(),
                                steps = 0,
                                modifier = Modifier.weight(1f),
                            )
                            Text("${frame + 1}/$frameCount", color = AtlasColors.textDim, fontSize = 11.sp)
                            Box {
                                Box(
                                    Modifier.clickable { typhoonSpeedMenu = true }
                                        .background(Color(0xFF1B2D47), RoundedCornerShape(8.dp))
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("${typhoonPlayFps}x ▾", color = AtlasColors.text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                }
                                DropdownMenu(
                                    expanded = typhoonSpeedMenu,
                                    onDismissRequest = { typhoonSpeedMenu = false },
                                ) {
                                    listOf(1, 3, 5, 7, 10).forEach { fps ->
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    "$fps" + "x",
                                                    color = if (fps == typhoonPlayFps) Color(0xFF7FC4FF) else Color(0xFFEAF2FF),
                                                    fontSize = 14.sp,
                                                )
                                            },
                                            onClick = {
                                                typhoonPlayFps = fps
                                                typhoonSpeedMenu = false
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    selectedPoint?.let { (ty, pt) ->
                        TyphoonPointCard(ty, pt, onDismiss = { selectedPoint = null })
                    }
                }
                else -> Box(Modifier.fillMaxSize()) {
                    ChinaMap(
                        provinces = Repo.provinces,
                        counties = counties,
                        bounds = Repo.bounds,
                        highlightCodes = highlight,
                        selectedCode = state.results.firstOrNull()?.county?.code,
                        onSelectCounty = { c -> onSelect(emptyResult(c)) },
                        showCityLabels = false,
                        showProvinceBorders = true,
                        layerKind = layer,
                        liveTimeLabel = liveState.updatedAt,
                        modifier = Modifier.fillMaxSize()
                    )
                    if (layer == "temp") {
                        if (!showTempCharts) {
                            Text(
                                "查看以前气温",
                                color = AtlasColors.text, fontSize = 12.sp,
                                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xCC0A1322))
                                    .clickable { showTempCharts = true }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        } else {
                            Box(Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp)).background(Color(0xFF0B1526))) {
                                FrameLayer(tempCharts, "逐小时气温", Modifier.fillMaxSize(),
                                    onFrameIndex = { tempFrameIndex = it })
                                Text(
                                    "返回地图",
                                    color = AtlasColors.text, fontSize = 12.sp,
                                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xCC0A1322))
                                        .clickable { showTempCharts = false }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
        if (typhoonDialog) {
            TyphoonPickerDialog(
                onDismiss = { typhoonDialog = false },
                onPick = { sum ->
                    typhoonDialog = false
                    scope.launch {
                        loadingLayer = "typhoon"
                        val t = Repo.fetchTyphoon(sum)
                        if (t != null) {
                            selectedTyphoonId = t.id
                            allTyphoonYear = null
                            typhoons = listOf(t)
                            selectedPoint = null
                            typhoonPlaying = false
                            typhoonFrame = 0
                        }
                        loadingLayer = null
                    }
                },
                yearEnd = if (allTyphoonYear == null) java.time.LocalDate.now() else null,
                onPickAll = { year ->
                    typhoonDialog = false
                    scope.launch {
                        loadingLayer = "typhoon"
                        typhoonLoadProgress = "正在获取 $year 年台风路径 0/…"
                        val all = Repo.fetchTyphoonYearDetails(year) { done, total ->
                            typhoonLoadProgress = "正在获取 $year 年台风路径 $done/$total"
                        }
                        if (all.isNotEmpty()) {
                            selectedTyphoonId = "all-$year"
                            allTyphoonYear = year
                            typhoons = all
                            selectedPoint = null
                            typhoonPlaying = false
                            typhoonFrame = 0
                        }
                        typhoonLoadProgress = null
                        loadingLayer = null
                    }
                },
            )
        }
        if ((layer == "temp" || layer == "precip" || layer == "aqi") && highlight.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(Color(0xFFFFD166)))
                Spacer(Modifier.width(6.dp))
                Text("金色圆点 = 定位结果前 15 名", color = AtlasColors.textDim, fontSize = 12.sp)
            }
        }
    }
}

private fun emptyResult(c: com.weather.atlas.data.County): MatchResult =
    MatchResult(c, 0.0, emptyList(), emptyList())

/** 台风等级 → 中文名。 */
private fun levelName(level: String): String = when (level.uppercase()) {
    "TD" -> "热带低压"
    "TS" -> "热带风暴"
    "STS" -> "强热带风暴"
    "TY" -> "台风"
    "STY" -> "强台风"
    "SUPERTY" -> "超强台风"
    else -> level
}

/** 蒲福风级（风速 m/s），台风业务扩展到 17 级。 */
private fun beaufort(ms: Double?): Int {
    if (ms == null || ms < 0) return 0
    val t = doubleArrayOf(
        0.3, 1.6, 3.4, 5.5, 8.0, 10.8, 13.9, 17.2, 20.8, 24.5, 28.5, // 1–11 级
        32.7, 37.0, 41.5, 46.2, 51.0, 56.1 // 12–17 级（台风）
    )
    var lv = 0
    for (v in t) if (ms >= v) lv++
    return lv.coerceAtMost(17)
}

/** 台风移向英文缩写 → 中文。 */
private fun dirText(dir: String?): String {
    val d = dir?.uppercase()?.trim() ?: return ""
    return when (d) {
        "N" -> "北"; "NNE" -> "北偏东"; "NE" -> "东北"; "ENE" -> "东偏北"
        "E" -> "东"; "ESE" -> "东偏南"; "SE" -> "东南"; "SSE" -> "南偏东"
        "S" -> "南"; "SSW" -> "南偏西"; "SW" -> "西南"; "WSW" -> "西偏南"
        "W" -> "西"; "WNW" -> "西偏北"; "NW" -> "西北"; "NNW" -> "北偏西"
        else -> d
    }
}

/** 202611110900 → 2026年11月11日09时 */
private fun fmtTyphoonTime(t: String): String {
    val s = t.trim()
    if (s.length < 12) return s
    return "${s.substring(0, 4)}年${s.substring(4, 6)}月${s.substring(6, 8)}日${s.substring(8, 10)}时"
}

/** 风圈等级标签 → 中文（30KTS=7级，50KTS=10级，64KTS=12级）。 */
private fun circleName(tag: String): String = when (tag.uppercase()) {
    "30KTS" -> "七级风圈半径"
    "50KTS" -> "十级风圈半径"
    "64KTS" -> "十二级风圈半径"
    else -> tag
}

/** 日期时间轴：目标年份 1 月 1 日～12 月 31 日（当年到今天），每天一帧。 */
private fun typhoonDateAxis(year: Int, untilToday: Boolean): List<Long> {
    val start = java.time.LocalDate.of(year, 1, 1)
    val endExclusive = if (untilToday) java.time.LocalDate.now().plusDays(1)
    else java.time.LocalDate.of(year + 1, 1, 1)
    return start.datesUntil(endExclusive).map { it.toEpochDay() * 86_400_000L }.toList()
}

/** 点击路径点后的详情卡片。 */
@Composable
private fun TyphoonPointCard(ty: Typhoon, pt: com.weather.atlas.data.TyphoonPoint, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF12213A),
        title = {
            Text(
                "${ty.cnName.ifBlank { ty.name }}  ${fmtTyphoonTime(pt.time)}" +
                    (if (pt.forecast) " · 预报 ${pt.hours} 小时" else ""),
                color = Color(0xFF7EE0C3), fontSize = 15.sp, fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                val rows = ArrayList<Pair<String, String>>()
                rows.add("中心位置" to "${pt.lon}°E, ${pt.lat}°N")
                pt.wind?.let { w ->
                    val kmh = (w * 3.6).toInt()
                    rows.add("最大风力" to "${beaufort(w)}级, ${w.toInt()}米/秒, ${kmh}公里/小时")
                }
                rows.add("强度等级" to levelName(pt.level))
                pt.pressure?.let { rows.add("中心气压" to "${it.toInt()}百帕") }
                if (!pt.forecast) {
                    val d = dirText(pt.dir)
                    if (d.isNotBlank()) rows.add("移动方向" to d)
                    pt.speed?.let { s -> if (s > 0) rows.add("移动速度" to "${s.toInt()}公里/小时") }
                }
                rows.forEach { (k, v) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Text("$k：", color = Color(0xFF9DB2CC), fontSize = 13.sp)
                        Text(v, color = Color(0xFFEAF2FF), fontSize = 13.sp)
                    }
                }
                if (pt.circles.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth()) {
                        Text("风圈方位", color = Color(0xFF9DB2CC), fontSize = 12.sp, modifier = Modifier.width(96.dp))
                        listOf("东北", "东南", "西南", "西北").forEach { h ->
                            Text(h, color = Color(0xFF9DB2CC), fontSize = 12.sp, modifier = Modifier.weight(1f))
                        }
                    }
                    pt.circles.forEach { wc ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                            Text(circleName(wc.levelTag), color = Color(0xFF9DB2CC), fontSize = 12.sp, modifier = Modifier.width(96.dp))
                            listOf(wc.ne, wc.se, wc.sw, wc.nw).forEach { r ->
                                Text(if (r > 0) "${r.toInt()}" else "--", color = Color(0xFFEAF2FF), fontSize = 12.sp, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭", color = Color(0xFF7FC4FF)) }
        },
    )
}

/** 选择台风：搜索框（匹配历史全部台风）+ 年份直接选择（1949 至今）。 */
@Composable
private fun TyphoonPickerDialog(
    yearEnd: java.time.LocalDate? = null,
    onDismiss: () -> Unit,
    onPick: (Repo.TyphoonSummary) -> Unit,
    onPickAll: (Int) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val thisYear = remember { LocalDate.now().year }
    var year by remember { mutableStateOf(thisYear) }
    var query by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<List<Repo.TyphoonSummary>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var yearMenu by remember { mutableStateOf(false) }

    val ctx = androidx.compose.ui.platform.LocalContext.current
    // 打开时确保历史名录已在缓存（首次打开会拉全部年份）
    LaunchedEffect(Unit) {
        loading = true
        withContext(Dispatchers.IO) { runCatching { Repo.ensureTyphoonIndex(ctx) } }
        loading = false
    }
    LaunchedEffect(year) {
        if (query.isBlank()) {
            loading = true; error = null; list = emptyList()
            val r = Repo.fetchTyphoonYear(year)
            list = r
            if (r.isEmpty()) error = "${year} 年没有可用的命名台风数据"
            loading = false
        }
    }
    // 目录索引加载完成后（loading 变化）重新计算搜索结果
    val searchResult = remember(query, list, loading) {
        if (query.isBlank()) emptyList() else Repo.searchTyphoons(query)
    }
    val shown = if (query.isBlank()) list else searchResult

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF12213A),
        title = { Text("选择台风", color = Color(0xFFEAF2FF), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 460.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("输入台风名字搜索历史台风", color = Color(0xFF6F86A6), fontSize = 13.sp) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color(0xFFEAF2FF), unfocusedTextColor = Color(0xFFEAF2FF),
                        focusedBorderColor = Color(0xFF7FC4FF), unfocusedBorderColor = Color(0xFF2A3A5C),
                    ),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Pill("‹", false, { if (year > 1949) year-- })
                    Box {
                        Pill("$year 年 ▾", true, { yearMenu = true })
                        DropdownMenu(expanded = yearMenu, onDismissRequest = { yearMenu = false }) {
                            (thisYear downTo 1949).forEach { y ->
                                DropdownMenuItem(
                                    text = { Text("$y 年", color = if (y == year) Color(0xFF7FC4FF) else Color(0xFFEAF2FF)) },
                                    onClick = { year = y; yearMenu = false },
                                )
                            }
                        }
                    }
                    Pill("›", false, { if (year < thisYear) year++ })
                    Text(
                        if (query.isBlank()) "共 ${shown.size} 个" else "匹配 ${shown.size} 个",
                        color = Color(0xFF9DB2CC), fontSize = 11.sp, modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(8.dp))
                when {
                    loading -> Text("正在获取台风列表…", color = Color(0xFF9DB2CC), fontSize = 13.sp)
                    error != null -> Text(error!!, color = Color(0xFF9DB2CC), fontSize = 13.sp)
                    shown.isEmpty() -> Text(
                        if (query.isNotBlank()) "没有匹配「$query」的台风" else "该年份暂无台风数据",
                        color = Color(0xFF9DB2CC), fontSize = 13.sp
                    )
                    else -> Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                        // 「所有」：显示该年全部台风叠加路径（编号 0，排最前）
                        Row(
                            Modifier.fillMaxWidth().clickable { onPickAll(year) }.padding(vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                buildString {
                                    append("$year/01 - ")
                                    val end = if (yearEnd != null && yearEnd.year == year) yearEnd
                                    else java.time.LocalDate.of(year, 12, 31)
                                    append("%04d/%02d/%02d".format(end.year, end.monthValue, end.dayOfMonth))
                                    append(" ALL")
                                },
                                color = Color(0xFFEAF2FF), fontSize = 14.sp,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        shown.forEach { t ->
                            Row(
                                Modifier.fillMaxWidth().clickable { onPick(t) }.padding(vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    buildString {
                                        val seq = t.number?.substringAfter('-') ?: ""
                                        if (seq.isNotBlank()) append("${seq}号 ")
                                        append("台风「${t.cnName}」${t.name}")
                                        if (t.year > 0 && query.isNotBlank()) append(" (${t.year})")
                                    },
                                    color = Color(0xFFEAF2FF), fontSize = 14.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                val stLabel = Repo.typhoonStatusLabel(t.status, t.name)
                                // 「选择台风」列表不显示「已停编」，只标活跃 / 已除名
                                if (stLabel != "已停编") {
                                    Text(
                                        stLabel,
                                        color = when (stLabel) {
                                            "活跃" -> Color(0xFFFF8A8A)
                                            "已除名" -> Color(0xFFFF5252)
                                            else -> AtlasColors.textDim
                                        },
                                        fontSize = 12.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭", color = Color(0xFF7FC4FF)) }
        },
    )
}
