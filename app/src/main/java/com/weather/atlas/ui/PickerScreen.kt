package com.weather.atlas.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.weather.atlas.data.IpLocation
import com.weather.atlas.data.Repo
import com.weather.atlas.data.SavedPlace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/** 选择省市区页：首次进入或从首页重新选择地点。 */
@Composable
fun PickerScreen(
    initialProvince: String?,
    showHideToggle: Boolean,
    hideWeather: Boolean,
    onHideWeatherChange: (Boolean) -> Unit,
    onSave: (SavedPlace, Boolean) -> Unit,
    onCancel: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val provinces = remember { Repo.provinceNames() }
    var prov by remember { mutableStateOf(initialProvince?.takeIf { provinces.contains(it) } ?: "") }
    var city by remember { mutableStateOf("") }
    var countyCode by remember { mutableStateOf<String?>(null) }
    var scopeMode by remember { mutableStateOf("county") } // county / city / province
    var searchText by remember { mutableStateOf("") }
    var ipLoading by remember { mutableStateOf(false) }
    var ipMessage by remember { mutableStateOf<String?>(null) }
    var gpsLoading by remember { mutableStateOf(false) }
    var gpsStreet by remember { mutableStateOf<String?>(null) } // GPS 逆地理出的街道名，仅 GPS 定位时显示
    var gpsLat by remember { mutableStateOf<Double?>(null) }
    var gpsLon by remember { mutableStateOf<Double?>(null) }
    val ctx = LocalContext.current
    val cities = remember(prov) { if (prov.isBlank()) emptyList() else Repo.cityNames(prov) }
    val counties = remember(prov, city) {
        if (prov.isBlank() || city.isBlank()) emptyList() else Repo.countyList(prov, city)
    }
    val selectedCounty = counties.firstOrNull { it.code == countyCode }

    // 名称模糊搜索：区县 > 市 > 省，最多 10 条
    val searchHits = remember(searchText) {
        val kw = searchText.trim()
        if (kw.isBlank()) emptyList()
        else {
            val countyHits = Repo.counties
                .filter { it.name.contains(kw) }
                .distinctBy { it.code }
                // 完全匹配排最前：搜「南区」时香港南区不能被同名/近名的其它「南区」挤出前 10 条
                .sortedBy { if (it.name == kw) 0 else if (it.name.startsWith(kw)) 1 else 2 }
                .map { SearchHit("county", it.prov, it.city, it.code, "${it.name} · ${it.prov} · ${it.city}") }
            val cityHits = Repo.counties
                .filter { it.city.contains(kw) }
                .map { it.city to it.prov }
                .distinct()
                .map { SearchHit("city", it.first, it.second, null, "${it.first} · ${it.second}") }
            val provHits = Repo.counties
                .filter { it.prov.contains(kw) }
                .map { it.prov }
                .distinct()
                .map { SearchHit("province", it, "", null, it) }
            (countyHits + cityHits + provHits).take(20)
        }
    }

    fun applyHit(hit: SearchHit) {
        prov = hit.prov
        city = hit.city
        countyCode = hit.countyCode
        scopeMode = hit.kind
        searchText = ""
    }

    fun applyIp(loc: IpLocation) {
        val p = loc.prov.takeIf { provinces.contains(it) } ?: return
        prov = p
        val cs = Repo.cityNames(p)
        val c = cs.firstOrNull { it == loc.city || it.startsWith(loc.city.take(2)) }
            ?: Repo.nearestIn(p, null, loc.lat, loc.lon)?.city
        if (!c.isNullOrBlank()) {
            city = c
            val nearest = Repo.nearestIn(p, c, loc.lat, loc.lon)
            if (nearest != null) {
                countyCode = nearest.code
                scopeMode = "county"
            }
        } else {
            city = ""
            scopeMode = "province"
        }
    }

    fun launchGps() {
        gpsLoading = true
        scope.launch {
            try {
                val loc = withContext(Dispatchers.IO) { obtainGpsLocation(ctx) }
                gpsLoading = false
                if (loc == null) {
                    gpsStreet = null
                    gpsLat = null; gpsLon = null
                    ipMessage = "GPS 定位失败，请确认已开启定位服务，或手动选择"
                } else {
                    applyIp(IpLocation("中国", loc.prov, loc.city, loc.lat, loc.lon))
                    gpsStreet = loc.street?.takeIf { it.isNotBlank() }
                    gpsLat = loc.lat; gpsLon = loc.lon
                    ipMessage = "GPS 定位到 ${loc.prov} ${loc.city}（${String.format("%.4f", loc.lat)}, ${String.format("%.4f", loc.lon)}）"
                }
            } catch (e: Throwable) {
                gpsLoading = false
                ipMessage = "定位异常：${e.message}"
            }
        }
    }

    val gpsPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        if (granted.values.any { it }) {
            launchGps()
        } else {
            ipMessage = "未授予定位权限，请手动选择"
        }
    }

    fun startGps() {
        val ok = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (ok) launchGps() else gpsPermLauncher.launch(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        )
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("选择您的省市区", color = AtlasColors.text, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                Text("先选省，再选市、区县；也可以只看整市或整省天气", color = AtlasColors.textDim, fontSize = 12.sp)
            }
            if (onCancel != null) {
                Text("取消", color = AtlasColors.textDim, fontSize = 13.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onCancel() }.padding(6.dp))
            }
        }

        // 名称搜索：最显眼的位置
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("直接输入位置名称", "支持省 / 市 / 区县，如：「东城区」")
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = searchText,
                onValueChange = { searchText = it },
                label = { Text("输入省 / 市 / 区名称，如：「东城区」") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AtlasColors.accent,
                    unfocusedBorderColor = AtlasColors.textDim,
                ),
            )
            if (searchText.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                if (searchHits.isEmpty()) {
                    Text("没找到匹配的位置，试试别的名字", color = AtlasColors.textDim, fontSize = 12.sp)
                } else {
                    searchHits.forEach { hit ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { applyHit(hit) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(hit.label, color = AtlasColors.text, fontSize = 14.sp)
                        }
                    }
                }
            }
        }

        // IP 定位
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("通过 IP 定位", color = AtlasColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text(
                        ipMessage ?: "自动替换当前选择。IP 可能只到省/市，也可能有偏差，选完可以手动补充。",
                        color = AtlasColors.textDim, fontSize = 11.sp
                    )
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (!ipLoading) {
                            ipLoading = true
                            ipMessage = "正在通过 IP 定位…"
                            scope.launch {
                                val loc = withContext(Dispatchers.IO) { Repo.ipLocate() }
                                ipLoading = false
                                if (loc == null) {
                                    ipMessage = "IP 定位失败，请手动选择"
                                } else {
                                    applyIp(loc)
                                    ipMessage = "已定位到 ${loc.prov} ${loc.city}（${loc.lat.toString().take(5)}, ${loc.lon.toString().take(5)}），可继续补充区县"
                                }
                            }
                        }
                    },
                    enabled = !ipLoading,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AtlasColors.accent, contentColor = Color(0xFF06121F))
                ) {
                    Text(if (ipLoading) "定位中…" else "IP 定位", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // GPS 精确定位（经纬度）
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("通过 GPS 定位", color = AtlasColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    Text("获取精确经纬度，自动匹配最近的省市区", color = AtlasColors.textDim, fontSize = 11.sp)
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = { if (!gpsLoading) startGps() },
                    enabled = !gpsLoading,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AtlasColors.accent2, contentColor = Color(0xFF06121F))
                ) {
                    Text(if (gpsLoading) "定位中…" else "GPS 定位", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        // 省
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("1. 选择省 / 自治区 / 直辖市")
            Spacer(Modifier.height(10.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                provinces.forEach { p ->
                    Pill(p, prov == p, {
                        prov = p; city = ""; countyCode = null; scopeMode = "province"
                        gpsStreet = null; gpsLat = null; gpsLon = null
                    })
                }
            }
        }

        // 市
        if (prov.isNotBlank()) {
            GlassCard(Modifier.fillMaxWidth()) {
                SectionHeader("2. 选择市 / 州", prov)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    cities.forEach { c ->
                        Pill(c, city == c, {
                            city = c; countyCode = null; scopeMode = "city"
                            gpsStreet = null; gpsLat = null; gpsLon = null
                        })
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "不选市时，默认查看整个 ${if (prov.isNotBlank()) prov else "省"}",
                    color = AtlasColors.textDim, fontSize = 11.sp
                )
            }
        }

        // 区县
        if (city.isNotBlank()) {
            GlassCard(Modifier.fillMaxWidth()) {
                SectionHeader("3. 选择区县", "不选区县则查看整个 $city")
                Spacer(Modifier.height(10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    counties.forEach { c ->
                        Pill(c.name, countyCode == c.code, {
                            countyCode = c.code; scopeMode = "county"
                            gpsStreet = null; gpsLat = null; gpsLon = null
                        })
                    }
                }
            }
        }

        // 范围：只显示全国 → 省 → 市，不显示区县
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("查看范围", "全国 → 省 → 市")
            Spacer(Modifier.height(10.dp))
            val path = listOfNotNull(
                "全国",
                prov.takeIf { it.isNotBlank() },
                city.takeIf { it.isNotBlank() },
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                path.forEachIndexed { i, label ->
                    if (i > 0) Text("›", color = AtlasColors.textDim, fontSize = 13.sp)
                    Pill(label, i == path.lastIndex && gpsStreet == null, {
                        when (i) {
                            0 -> { prov = ""; city = ""; countyCode = null; scopeMode = "province"; gpsStreet = null; gpsLat = null; gpsLon = null }
                            else -> scopeMode = "province"
                        }
                    })
                }
                // GPS 定位且逆地理返回街道名时，追加一个椭圆包裹的街道标签（无街道名则不显示）
                gpsStreet?.takeIf { it.isNotBlank() }?.let { st ->
                    Text("›", color = AtlasColors.textDim, fontSize = 13.sp)
                    Pill(st, true, {})
                }
            }
            Spacer(Modifier.height(8.dp))
            val preview = when {
                prov.isBlank() -> "全国"
                scopeMode == "province" || city.isBlank() -> prov
                scopeMode == "city" || selectedCounty == null -> "$prov · $city"
                else -> "$prov · $city · ${selectedCounty.name}"
            }
            Text("将保存：$preview", color = AtlasColors.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }

        // 不再显示天气页（仅在首次设置 / 重新选择时显示）
        if (showHideToggle) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = hideWeather,
                    onCheckedChange = { onHideWeatherChange(it) },
                    colors = SwitchDefaults.colors(checkedThumbColor = AtlasColors.accent)
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text("不再显示「天气」页", color = AtlasColors.text, fontSize = 13.sp)
                    Text("以后启动直接进「定位」页，可在关于页重新打开", color = AtlasColors.textDim, fontSize = 10.sp)
                }
            }
        }

        // 保存
        Button(
            onClick = {
                if (prov.isBlank()) return@Button
                val c = if (scopeMode == "county") selectedCounty else null
                val precise = gpsLat != null && gpsLon != null && gpsStreet != null
                val place = Repo.makePlace(prov, city.takeIf { it.isNotBlank() }, c, scopeMode)
                    .copy(
                        street = gpsStreet ?: "",
                        lat = if (precise) gpsLat!! else 0.0,
                        lon = if (precise) gpsLon!! else 0.0,
                        gpsPrecise = precise,
                    )
                onSave(place, hideWeather)
            },
            enabled = prov.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = AtlasColors.accent, contentColor = Color(0xFF06121F))
        ) {
            Text("保存并进入天气", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** 名称搜索的一条候选：kind 直接作为 scopeMode 使用。 */
private data class SearchHit(
    val kind: String,       // county / city / province
    val prov: String,
    val city: String,
    val countyCode: String?,
    val label: String,
)

/** GPS 定位结果：经纬度 + 反查到的省/市 + 街道（可能为 null）。 */
data class GpsFix(val lat: Double, val lon: Double, val prov: String, val city: String, val street: String? = null)

/** 请求一次 GPS 定位（优先最近一次缓存，最长等 8 秒）；用最近县区反查省市。 */
suspend fun obtainGpsLocation(ctx: Context): GpsFix? = withContext(Dispatchers.IO) {
    try {
        val hasFine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return@withContext null
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return@withContext null
        val providers = mutableListOf<String>()
        if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) providers.add(LocationManager.GPS_PROVIDER)
        if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) providers.add(LocationManager.NETWORK_PROVIDER)
        if (providers.isEmpty()) return@withContext null

        val fix = withTimeoutOrNull(15000L) {
            suspendCancellableCoroutine<Location?> { cont ->
                val done = java.util.concurrent.atomic.AtomicBoolean(false)
                var listener: LocationListener? = null
                fun cleanup() {
                    listener?.let { l -> try { lm.removeUpdates(l) } catch (e: Throwable) {} }
                }
                fun deliver(loc: Location) {
                    // AtomicBoolean 保证只 resume 一次，重复回调/取消后回调都被吞掉
                    if (done.compareAndSet(false, true)) {
                        cleanup()
                        if (cont.isActive) cont.resumeWith(Result.success(loc))
                    }
                }
                listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) { deliver(location) }
                    override fun onProviderDisabled(provider: String) {}
                    override fun onProviderEnabled(provider: String) {}
                    @Deprecated("deprecated")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                }
                // 先用最近一次缓存（多个 provider 取最新的一条）
                val lastKnown = providers.mapNotNull { p ->
                    try { lm.getLastKnownLocation(p) } catch (e: Throwable) { null }
                }.maxByOrNull { it.elapsedRealtimeNanos }
                if (lastKnown != null) deliver(lastKnown)
                // 关键：LocationManager 的 listener 重载需要 Looper；在 IO 线程直接调用会抛异常被吞掉，
                // 导致明明有权限、定位也开着却一直等到超时。这里显式传主线程 Looper。
                if (!done.get()) for (p in providers) {
                    try {
                        lm.requestLocationUpdates(p, 2000L, 10f, listener!!, Looper.getMainLooper())
                    } catch (e: Throwable) {}
                }
                cont.invokeOnCancellation { cleanup() }
            }
        }
        if (fix == null) return@withContext null
        val nearest = Repo.counties.minByOrNull { c ->
            val dLat = c.lat - fix.latitude
            val dLon = (c.lon - fix.longitude) * Math.cos(Math.toRadians(fix.latitude))
            dLat * dLat + dLon * dLon
        }
        // 街道名：始终使用系统 Geocoder
        val street: String? = try {
                val geocoder = Geocoder(ctx, Locale.CHINA)
                @Suppress("DEPRECATION")
                val addrs = geocoder.getFromLocation(fix.latitude, fix.longitude, 1)
                addrs?.firstOrNull()?.let { a ->
                    a.thoroughfare?.takeIf { it.isNotBlank() }
                        ?: a.subThoroughfare?.takeIf { it.isNotBlank() }
                        ?: a.featureName?.takeIf { it.isNotBlank() && it !in setOf(nearest?.name ?: "", a.locality ?: "") }
                }
            } catch (e: Throwable) { null }
        GpsFix(
            lat = fix.latitude,
            lon = fix.longitude,
            prov = nearest?.prov ?: "",
            city = nearest?.city ?: "",
            street = street,
        )
    } catch (e: Throwable) {
        // 任何异常都吞掉返回 null，由 launchGps 显示给用户，绝不让定位崩溃到 UI
        null
    }
}
