package com.weather.atlas.data

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.text.SimpleDateFormat
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 省级边界：名称 + 多边形环（经度/纬度）。 */
data class ProvinceShape(val name: String, val rings: List<List<Pair<Double, Double>>>)

data class MapBounds(val minLon: Double, val maxLon: Double, val minLat: Double, val maxLat: Double)

data class LiveState(
    val loading: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val message: String = "",
    val updatedAt: String = "",
    val updatedTs: Long = 0L,
    val startedTs: Long = 0L,
    val covered: Int = 0,
    val failed: Boolean = false,
)

/** 首页展示用的地点聚合天气。 */
data class PlaceWeather(
    val place: SavedPlace,
    val temp: Double? = null,
    val feel: Double? = null,
    val humidity: Int? = null,
    val weather: String = "未知",
    val hi: Double? = null,
    val lo: Double? = null,
    val wind: Double? = null,
    val windDir: String? = null,
    val pm: Double? = null,
    val aqi: Int? = null,
    val hourly: List<XmHour> = emptyList(),
    val daily: List<XmDay> = emptyList(),
    val sunrise: String? = null,
    val sunset: String? = null,
    val alerts: List<Alarm> = emptyList(),
    val indices: List<LifeIndex> = emptyList(),
    val updated: String? = null,
    val count: Int = 1,
    val loading: Boolean = true,
    val uv: Int? = null,
    val pressure: Double? = null,
    val visibility: Double? = null,
    val minuteRain: MinuteRain? = null,
    val locationKey: String? = null,
)

/** 详情页的实时补充数据。 */
data class DetailLive(
    val temp: Double? = null,          // 小米实况气温（优先于区县缓存）
    val nowText: String? = null,       // 实况天气现象
    val feel: Double? = null,          // 官方体感
    val hum: Int? = null,              // 实况湿度 %
    val alarmList: List<Alarm> = emptyList(),
    val wind: Double? = null,           // 实况风速 km/h（小米优先）
    val hourly: List<HourPoint> = emptyList(),
    val daily: List<DayPoint> = emptyList(),
    val indices: List<LifeIndex> = emptyList(),
    val minuteRain: MinuteRain? = null, // 分钟级降水（服务端成品文案）
    val updated: String? = null,
    val source: String? = null,
    val pressure: Double? = null,      // 气压 hPa
    val visibility: Double? = null,    // 能见度 km
    val uv: Int? = null,               // 紫外线指数
    val cloud: Int? = null,            // 云量 %
    val gust: Double? = null,          // 阵风 km/h
    val dew: Double? = null,           // 露点 °C
    val hi: Double? = null,            // 今日最高 °C
    val lo: Double? = null,            // 今日最低 °C
    val pm: Double? = null,            // PM2.5 μg/m³
    val p24: Double? = null,           // 24 小时降水 mm
    val history: List<DayPoint> = emptyList(), // 近 3 天历史天气（Open-Meteo past_days）
    val loading: Boolean = false,
)

data class HourPoint(
    val time: String,      // 12/18 17:00
    val temp: Double?,
    val text: String,
    val rain: Double?,     // mm
    val rh: Int?,
    val wind: String?,
    val pop: Int? = null,  // 降水概率 %（小米逐小时）
)

data class DayPoint(
    val date: String,
    val high: Double?,
    val low: Double?,
    val dayText: String,
    val nightText: String,
    val pop: Int? = null,
    val codeDay: Int? = null,
)

data class LifeIndex(val name: String, val hint: String, val desc: String)

data class RadarFrame(val url: String, val time: String)

/** 台风风圈：四个象限半径（km），levelTag 如 30KTS / 50KTS。 */
data class WindCircle(val levelTag: String, val ne: Double, val se: Double, val sw: Double, val nw: Double)

data class TyphoonPoint(
    val time: String,
    val lon: Double,
    val lat: Double,
    val wind: Double?,
    val pressure: Double?,
    val level: String,
    val forecast: Boolean,
    val timeMs: Long = 0L,
    val circles: List<WindCircle> = emptyList(),
    val hours: Int = 0,
    /** 移向（WNW 等）与移速（km/h），来自台风实况点第 8、9 个字段。 */
    val dir: String? = null,
    val speed: Double? = null,
)

data class Typhoon(
    val id: String,
    val name: String,
    val cnName: String,
    val status: String,
    val points: List<TyphoonPoint>,
    val year: Int = 0,
    val number: String? = null,
    /** 是否列入 WMO/台风委员会除名决议（接口无此字段，按英文名匹配权威名单）。 */
    val retired: Boolean = false,
)

object Repo {
    @Volatile private var loaded = false
    val isLoaded: Boolean get() = loaded
    var counties: List<County> = emptyList(); private set
    var provinces: List<ProvinceShape> = emptyList(); private set
    var bounds: MapBounds = MapBounds(73.0, 135.5, 17.5, 54.0); private set
    var live: LiveState = LiveState(); private set
    var updatedAt: String = ""; private set
    var liveSource: String = ""; private set
    var typhoons: List<Typhoon> = emptyList(); private set
    var typhoonError: String? = null; private set
    /** ensure() 判定为当天首次打开时为 true，供 UI 决定要不要自动刷新全国实况。 */
    var shouldAutoRefresh: Boolean = false
    private var areaIds: Map<String, String> = emptyMap()
    private var stationIds: Map<String, String> = emptyMap()
    private var provinceAlarms: Map<String, List<Alarm>> = emptyMap()
    private var cityAlarms: Map<String, List<Alarm>> = emptyMap()
    private var countyAlarms: Map<String, List<Alarm>> = emptyMap()
    private var cacheDir: File? = null
    private val imgMem = ConcurrentHashMap<String, ByteArray>()

    private const val UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36"

    var appContext: Context? = null
        private set

    // 启动后预取的帧列表缓存，避免每次进地图页重复请求 NMC 页面。
    @Volatile var preRadar: List<RadarFrame> = emptyList()
    @Volatile var preSat: List<RadarFrame> = emptyList()
    @Volatile var preWind: List<RadarFrame> = emptyList()
    @Volatile var preTemp: List<RadarFrame> = emptyList()
    /** 媒体帧版本：Compose 可观察，刷新云图/雷达后自动触发地图页重载。 */
    var frameVersion: Int by mutableStateOf(0)
        private set
    /** 后台任务作用域：云图/雷达缓存与台风名录刷新不再阻塞全国实况刷新进度。 */
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun ensure(ctx: Context) {
        appContext = ctx.applicationContext
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            areaIds = parseStringMap(readAsset(ctx, "areaids.json"))
            stationIds = parseStringMap(readAsset(ctx, "cma_station.json"))
            counties = loadCounties(ctx)
            val p = loadProvinces(ctx)
            provinces = p.first
            bounds = p.second
            cacheDir = File(ctx.filesDir, "img").apply { runCatching { mkdirs() } }
            // 旧版图片放在 cacheDir，会被系统当垃圾清掉；启动时搬到 filesDir 并去掉 URL 的 ?v= 参数。
            migrateImageCaches(ctx)
            bgScope.launch { runCatching { recompressRadarCache(ctx) } }
            // 只在跨天（当天首次打开）时删旧缓存并提示更新；同一天再次打开保留缓存，不再自动刷新。
            val mode = autoRefreshMode(ctx)
            val dayNeed = if (mode == "daily") needDailyRefresh(ctx) else false
            val hourNeed = if (mode == "hourly") needHourlyRefresh(ctx) else false
            val need = when (mode) {
                "daily" -> dayNeed
                "hourly" -> hourNeed
                "always" -> true
                else -> false
            }
            shouldAutoRefresh = need
            if (dayNeed && dailyClearOn(ctx)) {
                runCatching { File(ctx.cacheDir, "atlas_live_cache.json").delete() }
                runCatching {
                    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .remove("om_cache").apply()
                }
                // 只清普通图片缓存，保留 atlas_media 里的多天云图/雷达缓存
                cacheDir?.let { dir ->
                    runCatching { dir.listFiles()?.forEach { f -> if (f.isFile) f.delete() } }
                }
            }
            // 加载缓存（跨天时文件已删，直接返回）
            runCatching { loadLiveCache(ctx) }
            runCatching { loadTyphoonIndex(ctx) }
            if (need) {
                updatedAt = ""
                liveSource = ""
                live = LiveState(loading = true, message = "更新中")
            }
            loaded = true
        }
    }

    // ---------------------------------------------------------------- 实况缓存

    private fun loadLiveCache(ctx: Context) {
        // ensure() 中已按用户要求清掉持久缓存，这里保留函数以兼容其它调用路径。
        val f = File(ctx.cacheDir, "atlas_live_cache.json")
        if (!f.exists()) return
        val o = try { JSONObject(f.readText()) } catch (e: Exception) { return }
        val ts = o.optLong("ts", 0L)
        val arr = o.optJSONArray("data") ?: return
        val map = HashMap<String, County>(arr.length())
        for (i in 0 until arr.length()) {
            val j = arr.optJSONObject(i) ?: continue
            val code = j.optString("code")
            if (code.isBlank()) continue
            val base = counties.firstOrNull { it.code == code } ?: continue
            map[code] = base.copy(
                t = j.optDoubleOrNull("t"), at = j.optDoubleOrNull("at"),
                rh = j.optIntOrNull("rh"), ws = j.optDoubleOrNull("ws"),
                windDir = j.optString("windDir").takeIf { it.isNotBlank() && it != "null" },
                windScale = j.optString("windScale").takeIf { it.isNotBlank() && it != "null" },
                wText = j.optString("wText").takeIf { it.isNotBlank() && it != "null" },
                lo = j.optDoubleOrNull("lo"), hi = j.optDoubleOrNull("hi"),
                pm = j.optDoubleOrNull("pm"), aqi = j.optIntOrNull("aqi"),
                p = j.optDoubleOrNull("p"), p24 = j.optDoubleOrNull("p24"),
                cloud = j.optIntOrNull("cloud"), pressure = j.optDoubleOrNull("pressure"),
                vis = j.optDoubleOrNull("vis"), uv = j.optDoubleOrNull("uv"),
                gust = j.optDoubleOrNull("gust"), dew = j.optDoubleOrNull("dew"),
                source = j.optString("source").takeIf { it.isNotBlank() && it != "null" },
                updated = j.optString("updated").takeIf { it.isNotBlank() && it != "null" },
            )
        }
        if (map.isEmpty()) return
        counties = counties.map { map[it.code] ?: it }
        val time = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(ts))
        updatedAt = time
        liveSource = "本地缓存"
        live = LiveState(loading = false, done = map.size, total = counties.size, updatedAt = time, updatedTs = ts, covered = map.size, message = "缓存 $time")
    }

    private fun saveLiveCache(ctx: Context, list: List<County>, ts: Long) {
        val arr = JSONArray()
        for (c in list) {
            if (c.t == null && c.wText == null) continue
            arr.put(JSONObject().apply {
                put("code", c.code)
                put("t", c.t ?: JSONObject.NULL); put("at", c.at ?: JSONObject.NULL)
                put("rh", c.rh ?: JSONObject.NULL); put("ws", c.ws ?: JSONObject.NULL)
                put("windDir", c.windDir ?: JSONObject.NULL); put("windScale", c.windScale ?: JSONObject.NULL)
                put("wText", c.wText ?: JSONObject.NULL)
                put("lo", c.lo ?: JSONObject.NULL); put("hi", c.hi ?: JSONObject.NULL)
                put("pm", c.pm ?: JSONObject.NULL); put("aqi", c.aqi ?: JSONObject.NULL)
                put("p", c.p ?: JSONObject.NULL); put("p24", c.p24 ?: JSONObject.NULL)
                put("cloud", c.cloud ?: JSONObject.NULL); put("pressure", c.pressure ?: JSONObject.NULL)
                put("vis", c.vis ?: JSONObject.NULL); put("uv", c.uv ?: JSONObject.NULL)
                put("gust", c.gust ?: JSONObject.NULL); put("dew", c.dew ?: JSONObject.NULL)
                put("source", c.source ?: JSONObject.NULL); put("updated", c.updated ?: JSONObject.NULL)
            })
        }
        runCatching {
            File(ctx.cacheDir, "atlas_live_cache.json").writeText(
                JSONObject().apply { put("ts", ts); put("data", arr) }.toString()
            )
        }
    }

    private fun readAsset(ctx: Context, name: String): String =
        ctx.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun parseStringMap(json: String): Map<String, String> {
        val o = JSONObject(json)
        val m = HashMap<String, String>(o.length())
        for (k in o.keys()) m[k] = o.optString(k)
        return m
    }

    private fun loadCounties(ctx: Context): List<County> {
        val arr = JSONArray(readAsset(ctx, "counties.json"))
        val out = ArrayList<County>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val code = o.optString("code")
            out.add(
                County(
                    code = code,
                    name = o.optString("name"),
                    city = o.optString("city"),
                    prov = o.optString("prov"),
                    lon = o.optDouble("lon", 0.0),
                    lat = o.optDouble("lat", 0.0),
                    areaId = areaIds[code],
                    stationId = stationIds[code],
                )
            )
        }
        return out
    }

    private fun loadProvinces(ctx: Context): Pair<List<ProvinceShape>, MapBounds> {
        val arr = JSONArray(readAsset(ctx, "china_map.json"))
        val out = ArrayList<ProvinceShape>(arr.length())
        var minLon = 180.0; var maxLon = -180.0; var minLat = 90.0; var maxLat = -90.0
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val name = o.optString("name")
            val polys = o.optJSONArray("polys") ?: continue
            val rings = ArrayList<List<Pair<Double, Double>>>(polys.length())
            for (p in 0 until polys.length()) {
                val ringArr = polys.optJSONArray(p) ?: continue
                val ring = ArrayList<Pair<Double, Double>>(ringArr.length())
                for (k in 0 until ringArr.length()) {
                    val pt = ringArr.optJSONArray(k) ?: continue
                    val lon = pt.optDouble(0); val lat = pt.optDouble(1)
                    ring.add(lon to lat)
                    // “未知”省装的是南海诸岛附图，lat 最低到 3.4°，画在地图右下角。
                    // 把它算进 bounds 会把全国主体压到中下部、上方留一大块空白。
                    // 默认视野只按大陆 + 海南 + 台湾计算，附图仍会绘制，只是落在视野外。
                    if (name != "未知") {
                        if (lon < minLon) minLon = lon
                        if (lon > maxLon) maxLon = lon
                        if (lat < minLat) minLat = lat
                        if (lat > maxLat) maxLat = lat
                    }
                }
                rings.add(ring)
            }
            out.add(ProvinceShape(o.optString("name"), rings))
        }
        if (minLon >= maxLon) return out to MapBounds(73.0, 135.5, 17.5, 54.0)
        return out to MapBounds(minLon, maxLon, minLat, maxLat)
    }

    // ---------------------------------------------------------------- 网络

    private fun get(url: String, referer: String? = null, timeout: Int = 8000): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection)
            conn.connectTimeout = timeout
            conn.readTimeout = timeout
            conn.setRequestProperty("User-Agent", UA)
            if (referer != null) conn.setRequestProperty("Referer", referer)
            if (conn.responseCode != 200) null
            else conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** 读取中国天气网页面：现在 sk_2d 等已返回 UTF-8，老页面仍可能是 GB18030；按 UTF-8 严格解码优先，失败再退 GB18030。 */
    private fun getGbk(url: String, referer: String? = null, timeout: Int = 8000): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection)
            conn.connectTimeout = timeout
            conn.readTimeout = timeout
            conn.setRequestProperty("User-Agent", UA)
            if (referer != null) conn.setRequestProperty("Referer", referer)
            if (conn.responseCode != 200) null
            else {
                val bytes = conn.inputStream.use { it.readBytes() }
                // String(bytes, UTF_8) 对非法字节会替换成 U+FFFD 而不抛异常，用替换符判定再退 GB18030
                val utf8 = String(bytes, Charsets.UTF_8)
                if (utf8.indexOf('\uFFFD') >= 0) String(bytes, charset("GB18030")) else utf8
            }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun getJson(url: String, referer: String? = null): JSONObject? {
        val s = get(url, referer) ?: return null
        return try { JSONObject(s) } catch (e: Exception) { null }
    }

    private fun parseJsVar(s: String?, name: String): JSONObject? {
        if (s == null) return null
        val m = Regex("var\\s+$name\\s*=\\s*(\\{.*?\\});", RegexOption.DOT_MATCHES_ALL).find(s) ?: return null
        return try { JSONObject(m.groupValues[1]) } catch (e: Exception) { null }
    }

    private fun round1(v: Double): Double = (v * 10).roundToInt() / 10.0

    private fun optD(o: JSONObject?, k: String): Double? =
        if (o != null && o.has(k) && !o.isNull(k)) o.optDouble(k) else null

    private fun nowHm(): String = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())

    private fun numOf(s: String?): Double? {
        val t = s?.trim()?.replace("℃", "")?.replace("°C", "")?.replace("°", "") ?: return null
        if (t.isEmpty()) return null
        // sk_2d 里带单位："72%"、"1025hPa"、"9km"、"2km/h"，直接 toDoubleOrNull 会失败
        val m = Regex("-?\\d+(?:\\.\\d+)?").find(t) ?: return null
        return m.value.toDoubleOrNull()
    }

    /**
     * 风力等级 → km/h 兜底估算。
     * sk_2d 的 wse / Open-Meteo 的 wind_speed_10m 经常缺测，但 WS（如"微风""3级"）常有值。
     * 数字等级按 1级4,2级8,3级13,4级20,5级28,6级35,7级43,8级52,9级61,10级70+ 映射；
     * 中文等级（蒲福风级对应）及"北风3级"等复合描述均可解析。
     */
    private fun windScaleToKmh(scale: String?): Double? {
        if (scale.isNullOrBlank() || scale == "9999") return null
        val t = scale.trim()
        // 数字等级：优先匹配"N级"/"N 级"，其次纯数字
        val num = Regex("(\\d{1,2})\\s*级").find(t)?.groupValues?.get(1)?.toIntOrNull()
            ?: t.toIntOrNull()
        if (num != null) {
            val table = intArrayOf(0, 4, 8, 13, 20, 28, 35, 43, 52, 61)
            return if (num <= 0) null else if (num >= 10) 70.0 else table[num].toDouble()
        }
        // 中文蒲福风级：无风/软风/轻风/微风/和风/清风/强风/疾风/大风/烈风/狂风/暴风/飓风
        val cn = arrayOf(
            "无风" to 0, "软风" to 1, "轻风" to 2, "微风" to 3, "和风" to 4,
            "清风" to 5, "强风" to 6, "疾风" to 7, "大风" to 8, "烈风" to 9,
            "狂风" to 10, "暴风" to 11, "飓风" to 12,
        )
        val level = cn.firstOrNull { t.contains(it.first) }?.second ?: return null
        val table = intArrayOf(0, 4, 8, 13, 20, 28, 35, 43, 52, 61)
        return if (level <= 0) 0.0 else if (level >= 10) 70.0 + (level - 10) * 12.0 else table[level].toDouble()
    }

    // ---------------------------------------------------------------- 实时刷新

    /**
     * 启动时全量拉实时数据：
     * 1) 中国天气网 sk_2d（区县 AREAID）拿实况：气温、湿度、天气现象、风向风速、降水、PM2.5
     * 2) 中央气象台 /api/map/weather/1 拿今日高低温和预报文本（兜底无 AREAID 的区县）
     * 3) 中央气象台 /api/now/{站号} 补无 AREAID 的区县实况
     * 4) 中央气象台 /api/alarm?type=1 全国预警，按省/市/县挂到区县
     */
    private data class NowObs(
        val t: Double? = null, val at: Double? = null, val rh: Int? = null,
        val ws: Double? = null, val code: Int? = null,
        val cloud: Int? = null, val pressure: Double? = null, val vis: Double? = null,
        val uv: Double? = null, val gust: Double? = null, val dew: Double? = null,
        val pcp: Double? = null,
    )

    private fun wmoText(code: Int?): String? = when (code) {
        0 -> "晴"; 1 -> "晴间多云"; 2 -> "多云"; 3 -> "阴"
        45, 48 -> "雾"; 51, 53, 55 -> "毛毛雨"; 56, 57 -> "冻雨"
        61 -> "小雨"; 63 -> "中雨"; 65 -> "大雨"; 66, 67 -> "冻雨"
        71 -> "小雪"; 73 -> "中雪"; 75 -> "大雪"; 77 -> "米雪"
        80 -> "阵雨"; 81 -> "强阵雨"; 82 -> "暴雨"; 85 -> "阵雪"; 86 -> "强阵雪"
        95 -> "雷阵雨"; 96, 99 -> "雷阵雨伴冰雹"; else -> null
    }

    private fun loadOmCache(ctx: Context): Pair<Long, Map<String, NowObs>> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("om_cache", null) ?: return 0L to emptyMap()
        return try {
            val o = JSONObject(raw)
            val ts = o.optLong("ts", 0L)
            val data = o.optJSONObject("data") ?: return ts to emptyMap()
            val m = HashMap<String, NowObs>(data.length())
            for (k in data.keys()) {
                val a = data.optJSONArray(k) ?: continue
                m[k] = NowObs(
                    t = a.optDoubleOrNull(0), at = a.optDoubleOrNull(1),
                    rh = if (a.isNull(2)) null else a.optInt(2),
                    ws = a.optDoubleOrNull(3), code = if (a.isNull(4)) null else a.optInt(4),
                    cloud = if (a.length() > 5 && !a.isNull(5)) a.optInt(5) else null,
                    pressure = if (a.length() > 6) a.optDoubleOrNull(6) else null,
                    vis = if (a.length() > 7) a.optDoubleOrNull(7) else null,
                    uv = if (a.length() > 8) a.optDoubleOrNull(8) else null,
                    gust = if (a.length() > 9) a.optDoubleOrNull(9) else null,
                    dew = if (a.length() > 10) a.optDoubleOrNull(10) else null,
                    pcp = if (a.length() > 11) a.optDoubleOrNull(11) else null,
                )
            }
            ts to m
        } catch (e: Exception) { 0L to emptyMap() }
    }

    private fun saveOmCache(ctx: Context, ts: Long, m: Map<String, NowObs>) {
        val data = JSONObject()
        m.forEach { (k, v) ->
            data.put(k, JSONArray().apply {
                put(v.t ?: JSONObject.NULL); put(v.at ?: JSONObject.NULL)
                put(v.rh ?: JSONObject.NULL); put(v.ws ?: JSONObject.NULL)
                put(v.code ?: JSONObject.NULL); put(v.cloud ?: JSONObject.NULL)
                put(v.pressure ?: JSONObject.NULL); put(v.vis ?: JSONObject.NULL)
                put(v.uv ?: JSONObject.NULL); put(v.gust ?: JSONObject.NULL)
                put(v.dew ?: JSONObject.NULL); put(v.pcp ?: JSONObject.NULL)
            })
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("om_cache", JSONObject().apply { put("ts", ts); put("data", data) }.toString()).apply()
    }

    /** Open-Meteo 批量实况：按区县坐标 50 个一批，逐批串行请求（免费限流，禁止并发），结果缓存 30 分钟。 */
    private suspend fun fetchOmCurrent(ctx: Context, onProgress: suspend (Int, Int) -> Unit): Map<String, NowObs> {
        val pts = counties.map { Triple(it.code, it.lat, it.lon) }
        val chunks = pts.chunked(50)
        val cached = loadOmCache(ctx)
        if (System.currentTimeMillis() - cached.first < 30 * 60_000L && cached.second.size >= counties.size * 8 / 10) {
            // 缓存命中：也要把进度补满，否则上层进度条会停在阶段交界处
            onProgress(chunks.size, chunks.size)
            return cached.second
        }
        // 用户要求：Open-Meteo 有免费限流，禁止并发。逐批串行请求，批间隔 1200ms。
        val out = HashMap<String, NowObs>()
        var d = 0
        for (chunk in chunks) {
            val lats = chunk.joinToString(",") { it.second.toString() }
            val lons = chunk.joinToString(",") { it.third.toString() }
            val url = "https://api.open-meteo.com/v1/forecast?latitude=$lats&longitude=$lons" +
                    "&current=temperature_2m,relative_humidity_2m,apparent_temperature,wind_speed_10m,weather_code" +
                    ",cloud_cover,pressure_msl,visibility,uv_index,wind_gusts_10m,dew_point_2m,precipitation&timezone=Asia%2FShanghai"
            var txt: String? = null
            for (attempt in 0 until 3) {
                txt = get(url, null, 30000)
                if (txt != null) break
                try { Thread.sleep(1500L * (attempt + 1)) } catch (e: Exception) { }
            }
            if (txt != null) {
                try {
                    val arr = JSONArray(txt)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val la = o.optDouble("latitude", Double.NaN)
                        val lo = o.optDouble("longitude", Double.NaN)
                        val cur = o.optJSONObject("current") ?: continue
                        if (la.isNaN() || lo.isNaN()) continue
                        val best = chunk.minByOrNull { (_, plat, plon) ->
                            val dLat = plat - la
                            val dLon = (plon - lo) * Math.cos(Math.toRadians(la))
                            dLat * dLat + dLon * dLon
                        } ?: continue
                        out[best.first] = NowObs(
                            t = validTemp(cur.optDoubleOrNull("temperature_2m")),
                            at = validTemp(cur.optDoubleOrNull("apparent_temperature")),
                            rh = validPct(cur.optDoubleOrNull("relative_humidity_2m")),
                            ws = validWind(cur.optDoubleOrNull("wind_speed_10m")),
                            code = cur.optIntOrNull("weather_code"),
                            cloud = validPct(cur.optDoubleOrNull("cloud_cover")),
                            pressure = validPressure(cur.optDoubleOrNull("pressure_msl")),
                            vis = cur.optDoubleOrNull("visibility")?.let { it / 1000.0 },
                            uv = cur.optDoubleOrNull("uv_index"),
                            gust = validWind(cur.optDoubleOrNull("wind_gusts_10m")),
                            dew = validTemp(cur.optDoubleOrNull("dew_point_2m")),
                            pcp = cur.optDoubleOrNull("precipitation"),
                        )
                    }
                } catch (e: Exception) { }
            }
            d++
            withContext(Dispatchers.Main) { onProgress(d, chunks.size) }
            if (d < chunks.size) try { kotlinx.coroutines.delay(1200L) } catch (e: Exception) { }
        }
        if (out.size >= counties.size / 2) saveOmCache(ctx, System.currentTimeMillis(), out)
        return out
    }

    private fun loadUvCache(ctx: Context): Pair<Long, Map<String, Double>> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("uv_cache", null) ?: return 0L to emptyMap()
        return try {
            val o = JSONObject(raw)
            val ts = o.optLong("ts", 0L)
            val data = o.optJSONObject("data") ?: return ts to emptyMap()
            val m = HashMap<String, Double>(data.length())
            for (k in data.keys()) {
                val v = data.optDoubleOrNull(k) ?: continue
                m[k] = v
            }
            ts to m
        } catch (e: Exception) { 0L to emptyMap() }
    }

    private fun saveUvCache(ctx: Context, ts: Long, m: Map<String, Double>) {
        val data = JSONObject()
        m.forEach { (k, v) -> data.put(k, v) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("uv_cache", JSONObject().apply { put("ts", ts); put("data", data) }.toString()).apply()
    }

    /**
     * 紫外线补齐：中国天气网 sk_2d 没有紫外线字段，全量用 Open-Meteo 批量 uv_index 覆盖 2875 个区县。
     * 100 点/请求，串行限速请求（避免限流），结果缓存 30 分钟；返回 code -> uv。
     */
    private suspend fun fetchUvAll(ctx: Context, onProgress: suspend (Int, Int) -> Unit): Map<String, Double> {
        val pts = counties.map { Triple(it.code, it.lat, it.lon) }
        val chunks = pts.chunked(100)
        val cached = loadUvCache(ctx)
        if (System.currentTimeMillis() - cached.first < 30 * 60_000L && cached.second.size >= counties.size * 8 / 10) {
            onProgress(chunks.size, chunks.size)
            return cached.second
        }
        // 用户要求：Open-Meteo 有免费限流，禁止并发。逐批串行请求，批间隔 1200ms。
        val out = HashMap<String, Double>()
        var d = 0
        for (chunk in chunks) {
            val lats = chunk.joinToString(",") { it.second.toString() }
            val lons = chunk.joinToString(",") { it.third.toString() }
            val url = "https://api.open-meteo.com/v1/forecast?latitude=$lats&longitude=$lons&current=uv_index&timezone=Asia%2FShanghai"
            var txt: String? = null
            for (attempt in 0 until 3) {
                txt = get(url, null, 30000)
                if (txt != null) break
                try { Thread.sleep(1500L * (attempt + 1)) } catch (e: Exception) { }
            }
            if (txt != null) {
                try {
                    val arr = JSONArray(txt)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val la = o.optDouble("latitude", Double.NaN)
                        val lo = o.optDouble("longitude", Double.NaN)
                        val cur = o.optJSONObject("current") ?: continue
                        if (la.isNaN() || lo.isNaN()) continue
                        val uv = cur.optDoubleOrNull("uv_index") ?: continue
                        val best = chunk.minByOrNull { (_, plat, plon) ->
                            val dLat = plat - la
                            val dLon = (plon - lo) * Math.cos(Math.toRadians(la))
                            dLat * dLat + dLon * dLon
                        } ?: continue
                        out[best.first] = uv
                    }
                } catch (e: Exception) { }
            }
            d++
            withContext(Dispatchers.Main) { onProgress(d, chunks.size) }
            if (d < chunks.size) try { kotlinx.coroutines.delay(1200L) } catch (e: Exception) { }
        }
        if (out.size >= counties.size / 2) saveUvCache(ctx, System.currentTimeMillis(), out)
        return out
    }

    suspend fun refresh(ctx: Context, onState: (LiveState) -> Unit) = withContext(Dispatchers.IO) {
        if (counties.isEmpty()) ensure(ctx)
        // 刷新只更新实况数据，保留图片/云图缓存，避免云图反复闪烁和重复下载。
        val countyTotal = counties.size
        // 进度分母 = 阶段3实况请求数 + 阶段4风速批次数，两段连续计满，不会卡在某个数。
        val targets = counties
        val total = countyTotal.coerceAtLeast(1)
        val started = System.currentTimeMillis()
        live = LiveState(loading = true, done = 0, total = total, message = "拉取全国预报与预警…", startedTs = started)
        withContext(Dispatchers.Main) { onState(live) }

        // 1) 中央气象台地图：今日高低温 + 文本 + 站点号 + 实况温度
        val mapInfo = HashMap<String, StationInfo>() // stationId -> info
        val areaInfo = HashMap<String, StationInfo>() // areaCode -> info
        val mapJson = getJson("https://weather.cma.cn/api/map/weather/1", "https://weather.cma.cn/")
        val mapUpdate = mapJson?.optJSONObject("data")?.optString("lastUpdate") ?: ""
        mapJson?.optJSONObject("data")?.optJSONArray("city")?.let { arr ->
            for (i in 0 until arr.length()) {
                val a = arr.optJSONArray(i) ?: continue
                val sid = a.optString(0)
                val info = StationInfo(
                    sid = sid,
                    name = a.optString(1),
                    lat = a.optDouble(4, 0.0),
                    lon = a.optDouble(5, 0.0),
                    // 地图接口第 6 项是今日最高气温，不是当前气温；当前气温走 sk_2d / 站点实况补齐，
                    // 否则无 sk_2d 的区县会把最高温（如 31°）当成实时气温显示。
                    now = null,
                    hi = a.optDoubleOrNull(6),
                    dayText = a.optString(7),
                    lo = a.optDoubleOrNull(11),
                    nightText = a.optString(12),
                )
                mapInfo[sid] = info
                val ac = a.optString(17)
                if (ac.isNotBlank()) areaInfo[ac] = info
            }
        }

        // 2) 全国预警
        val alarmsJson = getJson("https://weather.cma.cn/api/alarm?type=1", "https://weather.cma.cn/")
        val rawAlarms = ArrayList<Alarm>()
        alarmsJson?.optJSONArray("data")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val title = o.optString("title")
                val kind = parseAlarmKind(title)
                rawAlarms.add(Alarm(title = title, kind = kind, scope = scopeOf(title), desc = o.optString("description")))
            }
        }
        attachAlarms(rawAlarms)

        // 3) 中国天气网 sk_2d 全国区县实况（并发 16，带重试），覆盖不了的点用中央气象台地图兜底
        live = live.copy(message = "拉取全国实况…")
        withContext(Dispatchers.Main) { onState(live) }
        val nowMap = java.util.concurrent.ConcurrentHashMap<String, Sk>()
        val doneCount = java.util.concurrent.atomic.AtomicInteger(0)
        val sem = Semaphore(128)
        coroutineScope {
            targets.map { c ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val aid = c.areaId
                        var sk: Sk? = null
                        if (aid != null) {
                            sk = parseSk(getGbk("http://d1.weather.com.cn/sk_2d/$aid.html", "http://www.weather.com.cn/", 3500))
                        }
                        if (sk != null) nowMap[c.code] = sk
                        val d = doneCount.incrementAndGet()
                        if (d % 10 == 0 || d == targets.size) {
                            live = live.copy(done = d, total = total, message = "实况 $d/$total")
                            withContext(Dispatchers.Main) { onState(live) }
                        }
                    }
                }
            }.awaitAll()
        }

        // 4) Open-Meteo 已停用：免费额度每天耗尽（429）。
        //    sk_2d 没数据的区县（约 250 个）用小米天气网关补齐湿度/气压/紫外线等，走全国覆盖。
        val omMap = java.util.concurrent.ConcurrentHashMap<String, NowObs>()
        val missing = targets.filter { nowMap[it.code] == null }
        if (missing.isNotEmpty()) {
            val xmSem = Semaphore(24)
            val xmDone = java.util.concurrent.atomic.AtomicInteger(0)
            coroutineScope {
                missing.map { c ->
                    async(Dispatchers.IO) {
                        xmSem.withPermit {
                            val xw = xmWeather(c.lat, c.lon)
                            val xd = xmDone.incrementAndGet()
                            if (xd % 10 == 0 || xd == missing.size) {
                                live = live.copy(done = doneCount.get(), total = total, message = "补齐 $xd/${missing.size}")
                                withContext(Dispatchers.Main) { onState(live) }
                            }
                            if (xw == null) return@withPermit
                            omMap[c.code] = NowObs(
                                t = xw.temp, at = xw.feel, rh = xw.humidity, ws = xw.windSpeed,
                                pressure = xw.pressure, vis = xw.visibility, uv = xw.uv?.toDouble(),
                                cloud = null, gust = null, dew = null, pcp = null,
                            )
                        }
                    }
                }.awaitAll()
            }
        }

        // 5) 合并到区县
        val merged = arrayOfNulls<County>(countyTotal)
        counties.forEachIndexed { idx, c ->
            val info = c.stationId?.let { mapInfo[it] } ?: areaInfo[c.code]
            val sk = nowMap[c.code]
            val om = omMap[c.code]
            // Open-Meteo 按区县坐标逐点返回，覆盖全部 2875 个区县：sk_2d / CMA 缺测的县用它补齐实况
            val temp = validTemp(sk?.temp) ?: validTemp(info?.now) ?: validTemp(om?.t) ?: validTemp(c.t)
            val rh = sk?.rh ?: om?.rh ?: c.rh
            val windScale = sk?.windScale?.takeIf { it.isNotBlank() } ?: c.windScale
            // 风速兜底：实况数值缺测时用 WS 风力等级（中文/数字）估算，保证排行"风最大"有数据
            // 中国天气网 sk_2d 的 wse 偶尔会给出明显偏大的阵风级风速（如 9 级 74km/h，而中央气象台/小米只有 20~25km/h），
        // 这里优先 Open-Meteo 的 10m 风速，缺失再用 sk_2d，避免排行/详情出现离谱风速。
        val ws = validWind(om?.ws) ?: validWind(sk?.ws) ?: validWind(c.ws)
                ?: windScaleToKmh(windScale)
            merged[idx] = c.copy(
                hi = validTemp(info?.hi) ?: validTemp(c.hi),
                lo = validTemp(info?.lo) ?: validTemp(c.lo),
                t = temp,
                at = validTemp(apparentTemp(temp, rh, ws)) ?: validTemp(om?.at) ?: validTemp(c.at),
                rh = rh,
                ws = ws,
                windDir = sk?.windDir ?: c.windDir,
                windScale = windScale,
                wText = sk?.weather?.takeIf { it.isNotBlank() } ?: info?.dayText?.takeIf { it.isNotBlank() }
                    ?: wmoText(om?.code) ?: c.wText,
                pm = sk?.pm ?: c.pm,
                aqi = sk?.aqi ?: c.aqi,
                p24 = sk?.rain24h ?: c.p24,
                cloud = om?.cloud ?: c.cloud,
                pressure = sk?.pressure ?: om?.pressure ?: c.pressure,
                vis = sk?.vis ?: om?.vis ?: c.vis,
                uv = om?.uv ?: c.uv,
                gust = om?.gust ?: c.gust ?: ws,
                dew = om?.dew ?: c.dew ?: dewPoint(temp, rh),
                p = sk?.rain ?: om?.pcp ?: c.p,
                source = if (sk != null) "sk" else if (info != null) "cma" else if (om != null) "om" else c.source,
                updated = sk?.time ?: c.updated,
                alarms = alarmsFor(c),
            )
        }
        counties = merged.filterNotNull()
        val now = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date())
        updatedAt = now
        liveSource = "中国天气网 · 中央气象台"
        saveLiveCache(ctx, counties, started)
        val covered = counties.count { it.t != null }
        live = LiveState(loading = false, done = total, total = total, updatedAt = now, updatedTs = System.currentTimeMillis(), covered = covered, message = "已更新 $now · $covered 个区县")
        withContext(Dispatchers.Main) { onState(live) }
        // 云图/雷达帧与气温图由调用方在刷新按钮/后台任务里显式拉取并等待完成。
        bgScope.launch { runCatching { refreshTyphoonIndexThisYear(ctx) } }
    }

    /** Magnus 公式由温度与相对湿度反算露点（℃）。 */
    private fun dewPoint(t: Double?, rh: Int?): Double? {
        if (t == null || rh == null || rh <= 0) return null
        val a = 17.62; val b = 243.12
        val g = Math.log(rh / 100.0) + a * t / (b + t)
        val d = b * g / (a - g)
        return if (d > -90.0 && d < 70.0) Math.round(d * 10) / 10.0 else null
    }

    private data class StationInfo(
        val sid: String, val name: String, val lat: Double, val lon: Double,
        val now: Double?, val hi: Double?, val dayText: String, val lo: Double?, val nightText: String,
    )

    private fun parseAlarmKind(title: String): String {
        val t = title.substringAfter("发布", "")
        val colors = listOf("红色", "橙色", "黄色", "蓝色", "白色")
        val names = listOf(
            "台风", "暴雨", "暴雪", "寒潮", "大风", "大雾", "霾", "道路结冰", "雷电", "高温",
            "霜冻", "冰雹", "干旱", "雷电", "沙尘暴", "霾", "低温", "冰冻", "寒冷", "雷雨大风",
            "地质灾害气象风险", "山洪灾害", "中小河流洪水", "森林火险", "草原火险", "重污染天气",
        )
        var nm: String? = null
        var bestLen = 0
        for (n in names) {
            if (t.contains(n) && n.length > bestLen) { nm = n; bestLen = n.length }
        }
        val color = colors.firstOrNull { t.contains(it) } ?: ""
        return if (nm != null) nm + color else t.trim()
    }

    private fun scopeOf(title: String): String {
        val head = title.substringBefore("发布")
        // 省 + 市 + 县 发布
        return when {
            head.contains("省气象台") || head.contains("自治区气象台") || head.contains("市气象台发布") && !head.contains("县") -> {
                if (head.count { it == '市' } >= 1 && head.contains("省")) "市" else "省"
            }
            else -> "县"
        }
    }

    private fun attachAlarms(alarms: List<Alarm>) {
        val provMap = HashMap<String, MutableList<Alarm>>()
        val cityMap = HashMap<String, MutableList<Alarm>>()
        val countyMap = HashMap<String, MutableList<Alarm>>()
        val provinceNames = counties.map { it.prov }.toSet()
        val cityNames = counties.map { it.city }.toSet()
        val countyNames = counties.map { it.name }.toSet()
        for (a in alarms) {
            val head = a.title.substringBefore("发布")
            val provName = provinceNames.firstOrNull { head.contains(it.take(2)) } ?: ""
            // 找最具体的一级（限定在同省内）
            val cName = counties.firstOrNull {
                it.prov == provName && (head.endsWith(it.name) || head.endsWith(it.name.removeSuffix("区")))
            }?.takeIf { it.prov == provName }?.name
            // 省外发布（标题含别的省名）直接丢弃，防止省名短前缀误匹配
            val cityName = counties.firstOrNull {
                it.prov == provName && it.city.length > 2 && head.contains(it.city)
            }?.city
            when {
                cName != null -> {
                    val a2 = a.copy(scope = "县")
                    countyMap.getOrPut("$provName|$cName") { ArrayList() }.add(a2)
                }
                cityName != null -> {
                    val a2 = a.copy(scope = "市")
                    cityMap.getOrPut("$provName|$cityName") { ArrayList() }.add(a2)
                }
                // 只有省级气象台/气象局发布、或正文明确“全省”的才挂到省级；
                // 其它匹配不到区县/市名的预警（如不在区县库里的海陵区）直接不挂，避免被当成全省预警串到别的市县。
                provName.isNotEmpty() && (head.trim() == provName || head.trim() == provName.removeSuffix("省") ||
                    head.contains(provName.removeSuffix("省").take(2) + "气象台") ||
                    head.contains(provName.removeSuffix("省").take(2) + "省气象台") ||
                    a.desc?.contains("全省") == true) -> {
                    val a2 = a.copy(scope = "省")
                    provMap.getOrPut(provName) { ArrayList() }.add(a2)
                }
                else -> {}
            }
        }
        provinceAlarms = provMap
        cityAlarms = cityMap
        countyAlarms = countyMap
    }

    private fun alarmsFor(c: County): List<Alarm> {
        val county = countyAlarms["${c.prov}|${c.name}"].orEmpty()
        val city = cityAlarms["${c.prov}|${c.city}"].orEmpty()
        val province = provinceAlarms[c.prov].orEmpty()
        // 原来只要本市没预警就把整省预警挂到这个县，导致几百公里外的地市/县预警显示在南海区。
        // 现在县级预警只给本县，市级给本市，省级兜底只保留确实面向全省的预警。
        return county + city + province
    }

    private fun fetchCountyLive(c: County, mapInfo: Map<String, StationInfo>): County {
        val info = c.stationId?.let { mapInfo[it] }
        var out = c.copy(
            hi = info?.hi ?: c.hi,
            lo = info?.lo ?: c.lo,
            wText = info?.dayText?.takeIf { it.isNotBlank() },
            alarms = alarmsFor(c),
        )
        val area = c.areaId
        if (area != null) {
            val s = getGbk("http://d1.weather.com.cn/sk_2d/$area.html", "http://www.weather.com.cn/", 7000)
            val sk = parseSk(s)
            if (sk != null) {
                val rh = sk.rh
                val ws = sk.ws
                val temp = validTemp(sk.temp)
                out = out.copy(
                    t = temp,
                    at = validTemp(apparentTemp(temp, rh, ws)),
                    rh = rh,
                    ws = ws,
                    windDir = sk.windDir,
                    windScale = sk.windScale,
                    wText = sk.weather ?: out.wText,
                    pm = sk.pm,
                    aqi = sk.aqi ?: out.aqi,
                    p = sk.rain,
                    p24 = sk.rain24h,
                    source = "sk",
                    updated = sk.time,
                )
                if (temp != null) return out
            }
        }
        // 无 AREAID 或 sk 失败：中央气象台站点实况
        val sid = c.stationId
        if (sid != null) {
            val j = getJson("https://weather.cma.cn/api/now/$sid", "https://weather.cma.cn/")?.optJSONObject("data")
            val now = j?.optJSONObject("now")
            if (now != null) {
                val t = validTemp(optD(now, "temperature"))
                val rh = validPct(optD(now, "humidity"))
                val ws = validWind(optD(now, "windSpeed"))
                val feel = validTemp(optD(now, "feelst"))
                val windKmh = if (ws != null) ws * 3.6 else null
                val text = now.optString("weather").takeIf { it.isNotBlank() && it != "null" }
                    ?: out.wText
                val alarms = ArrayList<Alarm>()
                j.optJSONArray("alarm")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val a = arr.optJSONObject(i) ?: continue
                        val kind = a.optString("signaltype") + a.optString("signallevel")
                        alarms.add(Alarm(a.optString("title"), kind, "县", null))
                    }
                }
                out = out.copy(
                    t = t, at = feel, rh = rh, ws = windKmh,
                    windDir = now.optString("windDirection").takeIf { it.isNotBlank() && it != "9999" },
                    windScale = now.optString("windScale").takeIf { it.isNotBlank() && it != "9999" },
                    wText = text,
                    p = validRain(optD(now, "precipitation")),
                    alarms = if (alarms.isNotEmpty()) alarms else out.alarms,
                    source = "cma",
                    updated = j.optString("lastUpdate").substringAfter(" "),
                )
            }
        }
        return out
    }

    data class Sk(val temp: Double?, val rh: Int?, val ws: Double?, val windDir: String?, val windScale: String?,
                  val weather: String?, val pm: Double?, val rain: Double?, val rain24h: Double?, val time: String?,
                  val pressure: Double? = null, val vis: Double? = null, val aqi: Int? = null)

    // ---------------------------------------------------------------- 小米天气网关（聚合多家源，一次拿全）

    private const val XM_BASE = "https://weatherapi.market.xiaomi.com/wtr-v3/"
    private const val XM_QUERY = "&appKey=weather20151024&sign=zUFJoAR2ZVrDy1vF3D07&romVersion=&appVersion=17000328&alpha=&isGlobal=false&device=&modDevice=&locale=zh_CN&oaid="

    private fun xmNumber(o: JSONObject?, key: String): Double? {
        val v = o?.optJSONObject(key)?.optString("value") ?: return null
        return v.toDoubleOrNull()
    }

    /** 调用小米天气 /weather/all，失败返回 null（调用方会退回 CMA / 中国天气网）。 */
    fun xmWeather(lat: Double, lon: Double): XmWeather? {
        val url = "${XM_BASE}weather/all?latitude=$lat&longitude=$lon&isLocated=false&locationKey=&days=15$XM_QUERY"
        val o = getJson(url, "https://weather.mi.com/") ?: return null
        val cur = o.optJSONObject("current") ?: return null
        // 小米接口在部分海岛/无站点坐标会返回哨兵值：温度 0、体感 0、湿度 0、weather=99。
        // 不识别的话会被 validTemp/validPct 当成真实数据（0°C、0%、未知），把区县兜底实况全部覆盖掉。
        val rawTemp = xmNumber(cur, "temperature")
        val rawFeel = xmNumber(cur, "feelsLike")
        val rawHum = xmNumber(cur, "humidity")
        val rawCode = cur.optString("weather").toIntOrNull()
        val sentinel = rawCode == 99 ||
            (rawTemp == 0.0 && rawFeel == 0.0 && rawHum == 0.0)
        val temp = if (sentinel) null else validTemp(rawTemp)
        val feel = if (sentinel) null else validTemp(rawFeel)
        val hum = if (sentinel) null else validPct(rawHum)
        val windObj = cur.optJSONObject("wind")
        val windSpeed = validWind(windObj?.optJSONObject("speed")?.optString("value")?.toDoubleOrNull())
        val windDir = windDirText(windObj?.optJSONObject("direction")?.optString("value")?.toDoubleOrNull())
        val pressure = validPressure(xmNumber(cur, "pressure"))
        val uv = cur.optString("uvIndex").toIntOrNull()
        val visibility = cur.optJSONObject("visibility")?.optString("value")?.toDoubleOrNull()
        val code = rawCode?.takeIf { weatherCodeText(it) != "未知" }
        val aqiObj = o.optJSONObject("aqi")
        val pm25 = validPm(aqiObj?.optString("pm25")?.toDoubleOrNull())
        val aqi = aqiObj?.optString("aqi")?.toIntOrNull()

        // 逐小时
        val fh = o.optJSONObject("forecastHourly")
        val hTemp = fh?.optJSONObject("temperature")?.optJSONArray("value")
        val hWeather = fh?.optJSONObject("weather")?.optJSONArray("value")
        val hPop = fh?.optJSONObject("precipitationProbability")?.optJSONArray("value")
        val hWind = fh?.optJSONObject("wind")?.optJSONArray("value")
        val hourly = ArrayList<XmHour>()
        if (hTemp != null) {
            val pub = fh?.optJSONObject("temperature")?.optString("pubTime")?.take(13)?.substringAfter("T")
                ?: fh?.optString("pubTime")?.take(13)?.substringAfter("T") ?: ""
            val hour = pub.take(2).toIntOrNull()
            for (i in 0 until hTemp.length()) {
                val t = validTemp(hTemp.optDouble(i, Double.NaN).takeIf { !it.isNaN() })
                val wt = hWeather?.optInt(i)
                val pop = hPop?.optInt(i)
                val windAt = hWind?.optJSONObject(i)
                val wv = validWind(windAt?.optString("speed")?.toDoubleOrNull())
                val dt = windAt?.optString("datetime")?.take(13)?.substringAfter("T")
                val label = if (dt?.length == 2) "${dt}:00" else hour?.let { String.format("%02d:00", (it + i) % 24) } ?: "+$i"
                hourly.add(XmHour(label, t, wt, pop, wv))
            }
        }

        // 15 日
        val fd = o.optJSONObject("forecastDaily")
        val dTemp = fd?.optJSONObject("temperature")?.optJSONArray("value")
        val dWeather = fd?.optJSONObject("weather")?.optJSONArray("value")
        val dPop = fd?.optJSONObject("precipitationProbability")?.optJSONArray("value")
        val dAqi = fd?.optJSONObject("aqi")?.optJSONArray("value")
        val sun = fd?.optJSONObject("sunRiseSet")?.optJSONArray("value")
        // 日出/日落：小米给的是带 offset 的成品字符串（from=日出，to=日落），只解析不自行计算
        val sunToday = sun?.optJSONObject(0)
        val fmtHm = DateTimeFormatter.ofPattern("HH:mm")
        val sunrise = sunToday?.optString("from")?.takeIf { it.isNotBlank() }?.let {
            runCatching { OffsetDateTime.parse(it).format(fmtHm) }.getOrNull()
        }
        val sunset = sunToday?.optString("to")?.takeIf { it.isNotBlank() }?.let {
            runCatching { OffsetDateTime.parse(it).format(fmtHm) }.getOrNull()
        }
        val daily = ArrayList<XmDay>()
        if (dTemp != null) {
            val sdf = SimpleDateFormat("MM/dd", Locale.CHINA)
            for (i in 0 until dTemp.length()) {
                val oo = dTemp.optJSONObject(i) ?: continue
                val high = validTemp(oo.optString("from").toDoubleOrNull())
                val low = validTemp(oo.optString("to").toDoubleOrNull())
                val wd = dWeather?.optJSONObject(i)
                val dayCode = wd?.optString("from")?.toIntOrNull()
                val nightCode = wd?.optString("to")?.toIntOrNull()
                val pop = dPop?.optString(i)?.toIntOrNull()
                val aqi = dAqi?.optInt(i)?.takeIf { it in 0..500 }
                val dateStr = sun?.optJSONObject(i)?.optString("from")?.take(10)
                val label = dateStr?.let { runCatching { sdf.format(SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).parse(it)!!) }.getOrNull() }
                    ?: if (i == 0) "今天" else "第${i + 1}天"
                daily.add(XmDay(label, high, low, dayCode, nightCode, pop, aqi))
            }
        }

        // 预警
        val alerts = ArrayList<Alarm>()
        o.optJSONArray("alerts")?.let { arr ->
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                val type = a.optString("type")
                val level = a.optString("level")
                alerts.add(Alarm(a.optString("title"), type + level, "县", a.optString("detail")))
            }
        }

        // 生活指数
        val idx = ArrayList<LifeIndex>()
        val idxNames = mapOf(
            "uvIndex" to "紫外线", "humidity" to "湿度", "feelsLike" to "体感",
            "pressure" to "气压", "carWash" to "洗车", "sports" to "运动", "dressing" to "穿衣",
            "comfort" to "舒适度", "travel" to "旅游", "allergy" to "过敏",
        )
        o.optJSONObject("indices")?.optJSONArray("indices")?.let { arr ->
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                val type = a.optString("type")
                val v = a.optString("value").trim()
                if (type.isBlank() || v.isBlank()) continue
                val nm = idxNames[type] ?: type
                val (hint, desc) = when (type) {
                    "uvIndex" -> {
                        val n = v.toIntOrNull()
                        val text = when {
                            n == null -> v
                            n <= 2 -> "最弱"
                            n <= 4 -> "弱"
                            n <= 6 -> "中等"
                            n <= 9 -> "强"
                            else -> "很强"
                        }
                        text to "紫外线指数 $v"
                    }
                    "humidity" -> "$v%" to "相对湿度"
                    "feelsLike" -> "${v}°" to "体感温度"
                    "pressure" -> "$v hPa" to "气压"
                    "carWash" -> when (v) {
                        "0" -> "适宜"
                        "1" -> "较适宜"
                        "2" -> "较不宜"
                        "3" -> "不宜"
                        else -> v
                    } to ""
                    "sports" -> when (v) {
                        "0" -> "适宜"
                        "1" -> "较适宜"
                        "2" -> "较不宜"
                        "3" -> "不宜"
                        else -> v
                    } to ""
                    "dressing" -> when (v) {
                        "0" -> "炎热"; "1" -> "热"; "2" -> "舒适"; "3" -> "较冷"; "4" -> "冷"; "5" -> "寒冷"
                        else -> v
                    } to ""
                    "comfort" -> when (v) {
                        "0" -> "舒适"; "1" -> "较舒适"; "2" -> "较不舒适"; "3" -> "不舒适"
                        else -> v
                    } to ""
                    "travel" -> when (v) {
                        "0" -> "适宜"; "1" -> "较适宜"; "2" -> "较不宜"; "3" -> "不宜"
                        else -> v
                    } to ""
                    "allergy" -> when (v) {
                        "0" -> "极不易发"; "1" -> "不易发"; "2" -> "较易发"; "3" -> "易发"; "4" -> "极易发"
                        else -> v
                    } to ""
                    else -> v to ""
                }
                idx.add(LifeIndex(nm, hint, desc))
            }
        }

        val typhoon = o.opt("typhoon") != null && o.opt("typhoon").toString() != "[]" && o.opt("typhoon").toString() != "{}"

        return XmWeather(
            temp = temp, feel = feel, humidity = hum, weather = code, weatherText = weatherCodeText(code),
            windSpeed = windSpeed, windDir = windDir, pressure = pressure, uv = uv,
            pm25 = pm25, aqi = aqi, pubTime = cur.optString("pubTime"),
            visibility = visibility,
            sunrise = sunrise, sunset = sunset,
            hourly = hourly, daily = daily, alerts = alerts, indices = idx, typhoon = typhoon,
        )
    }

    /** 地点中心坐标：整市/整省用其中区县均值。 */
    fun coordsOf(place: SavedPlace): Pair<Double, Double> {
        if (place.lat != 0.0 || place.lon != 0.0) return place.lat to place.lon
        val scope = when {
            place.isProvince -> counties.filter { it.prov == place.prov }
            place.isCity -> counties.filter { it.prov == place.prov && it.city == place.city }
            else -> counties.filter { it.prov == place.prov }.let { if (place.city.isNotBlank()) it.filter { c -> c.city == place.city } else it }
        }.ifEmpty { counties.filter { it.prov == place.prov } }
        if (scope.isEmpty()) return 0.0 to 0.0
        return scope.map { it.lat }.average() to scope.map { it.lon }.average()
    }

    /** 区县 code → 中国天气网 AREAID（小米接口的 locationKey）；整市/整省取最近区县。 */
    fun locationKeyFor(place: SavedPlace): String? {
        if (place.code != null) return areaIds[place.code]
        val (lat, lon) = coordsOf(place)
        if (lat == 0.0 && lon == 0.0) return null
        val near = nearestIn(place.prov, if (place.isProvince) null else place.city, lat, lon) ?: return null
        return areaIds[near.code]
    }

    /** 高德网页逆地理取最近道路名（与小米天气使用的高德定位同源）。失败返回 null。 */
    fun amapRoadName(lat: Double, lon: Double): String? {
        val s = get("https://ditu.amap.com/service/regeo?longitude=$lon&latitude=$lat", "https://ditu.amap.com/", 8000) ?: return null
        return try {
            val o = JSONObject(s)
            val data = o.optJSONObject("data") ?: return null
            val roads = data.optJSONArray("road_list")
            if (roads != null && roads.length() > 0) {
                val r = roads.optJSONObject(0)
                r?.optString("name")?.takeIf { it.isNotBlank() }
            } else data.optString("desc").substringAfterLast(",").takeIf { it.isNotBlank() }
        } catch (e: Exception) { null }
    }

    /** 小米分钟级降水（2 小时逐分钟）。失败返回 null。 */
    fun minuteRain(lat: Double, lon: Double, locationKey: String?, isLocated: Boolean = false): MinuteRain? {
        if (locationKey.isNullOrBlank()) return null
        val url = "${XM_BASE}weather/xm/forecast/minutely?latitude=$lat&longitude=$lon&locale=zh_CN&locationKey=$locationKey&isLocated=$isLocated$XM_QUERY"
        val o = getJson(url, "https://weather.mi.com/") ?: return null
        val p = o.optJSONObject("precipitation") ?: return null
        val vals = p.optJSONArray("value")
        val probs = p.optJSONArray("probability")
        return MinuteRain(
            description = p.optString("description"),
            headDescription = p.optString("headDescription"),
            shortDescription = p.optString("shortDescription"),
            subtitle = p.optString("subtitle"),
            probabilityDescV2 = p.optString("probabilityDescV2"),
            subAdvise = p.optString("subAdvise"),
            kmNum = p.optString("kmNum").let { it.toIntOrNull() ?: it.toDoubleOrNull()?.toInt() },
            values = List(vals?.length() ?: 0) { i -> vals?.optDouble(i, 0.0) ?: 0.0 },
            probability = List(probs?.length() ?: 0) { i -> probs?.optDouble(i, 0.0) ?: 0.0 },
            isRainOrSnow = p.optString("isRainOrSnow").toIntOrNull() ?: 0,
            headIconType = p.optString("headIconType"),
            pubTime = p.optString("pubTime").takeIf { it.isNotBlank() },
            isShow = if (p.has("isShow")) p.optBoolean("isShow") else null,
        )
    }

    /**
     * 小米全国雷达回波（zoom<=7 返回 type=big 的 china1000x1000 全国帧，约 23 帧含未来 2 小时预报）。
     * 坐标与 locationKey 对 big 帧无影响，传北京兜底。
     */
    fun xmRadarNational(): List<XmRadarFrame> = xmRadar(39.9042, 116.4074, 3, "")

    /** 小米雷达回波时间序列（6 分钟一帧，未来 2 小时 + 过去 30 分钟）。失败返回空。 */
    fun xmRadar(lat: Double, lon: Double, zoom: Int = 8, locationKey: String? = null): List<XmRadarFrame> {
        val lk = locationKey ?: ""
        val url = "${XM_BASE}weather/xm/radar?latitude=$lat&longitude=$lon&zoom=$zoom&locationKey=$lk&isLocated=false$XM_QUERY"
        val o = getJson(url, "https://weather.mi.com/") ?: return emptyList()
        val arr = o.optJSONArray("imgs") ?: return emptyList()
        val out = ArrayList<XmRadarFrame>()
        for (i in 0 until arr.length()) {
            val a = arr.optJSONArray(i) ?: continue
            val u = a.optString(0)
            val ep = a.optString(1).toLongOrNull() ?: continue
            val b = a.optJSONArray(2) ?: continue
            if (u.isBlank() || b.length() < 4) continue
            out.add(XmRadarFrame(
                url = u, epoch = ep,
                minLat = b.optString(0).toDoubleOrNull() ?: continue,
                minLon = b.optString(1).toDoubleOrNull() ?: continue,
                maxLat = b.optString(2).toDoubleOrNull() ?: continue,
                maxLon = b.optString(3).toDoubleOrNull() ?: continue,
            ))
        }
        return out.sortedBy { it.epoch }
    }

    private fun currentCountyPatch(code: String, xm: XmWeather) {
        val idx = counties.indexOfFirst { it.code == code }
        if (idx < 0) return
        val c = counties[idx]
        val patched = c.copy(
            t = validTemp(xm.temp) ?: c.t,
            at = xm.feel ?: c.at,
            rh = xm.humidity ?: c.rh,
            ws = xm.windSpeed ?: c.ws,
            windDir = xm.windDir ?: c.windDir,
            wText = xm.weatherText?.takeIf { it != "未知" } ?: c.wText,
            pm = xm.pm25 ?: c.pm,
            aqi = xm.aqi ?: c.aqi,
            vis = xm.visibility ?: c.vis,
            uv = xm.uv?.toDouble() ?: c.uv,
            source = if (xm.temp != null || xm.weatherText?.let { it != "未知" } == true) "小米天气" else c.source,
            updated = nowHm(),
        )
        val list = ArrayList(counties)
        list[idx] = patched
        counties = list
    }

    // ---------------------------------------------------------------- 地点保存与聚合天气

    private const val PREFS = "weatheratlas_prefs"
    private const val KEY_LAST_REFRESH_DAY = "last_refresh_day"

    /** 当天首次打开返回 true 并记下日期；同一天再次打开返回 false。 */
    fun needDailyRefresh(ctx: Context): Boolean {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = sp.getString(KEY_LAST_REFRESH_DAY, "")
        sp.edit().putString(KEY_LAST_REFRESH_DAY, today).apply()
        return last != today
    }

    fun loadPlaces(ctx: Context): List<SavedPlace> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("places", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                SavedPlace(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    prov = o.optString("prov"),
                    city = o.optString("city", ""),
                    code = o.optString("code").takeIf { it.isNotBlank() },
                    lon = o.optDouble("lon", 0.0),
                    lat = o.optDouble("lat", 0.0),
                    street = o.optString("street", ""),
                    gpsPrecise = o.optBoolean("gpsPrecise", false),
                )
            }
        } catch (e: Exception) { emptyList() }
    }

    fun savePlaces(ctx: Context, places: List<SavedPlace>) {
        val arr = JSONArray()
        places.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id); put("name", p.name); put("prov", p.prov); put("city", p.city)
                put("code", p.code ?: ""); put("lon", p.lon); put("lat", p.lat); put("street", p.street); put("gpsPrecise", p.gpsPrecise)
            })
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("places", arr.toString()).apply()
    }

    fun hideWeather(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("hide_weather", false)

    fun setHideWeather(ctx: Context, hide: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("hide_weather", hide).apply()
    }

    fun findCounty(code: String?): County? = code?.let { c -> counties.firstOrNull { it.code == c } }

    fun provinceNames(): List<String> = counties.map { it.prov }.distinct().sorted()

    fun cityNames(prov: String): List<String> =
        counties.filter { it.prov == prov }.map { it.city }.distinct()

    fun countyList(prov: String, city: String): List<County> =
        counties.filter { it.prov == prov && it.city == city }.sortedBy { it.name }

    fun makePlace(prov: String, city: String?, county: County?, scope: String): SavedPlace {
        return when {
            county != null && scope == "county" -> SavedPlace(
                id = "D:${county.code}", name = county.name, prov = county.prov,
                city = county.city, code = county.code, lon = county.lon, lat = county.lat,
            )
            !city.isNullOrBlank() && scope != "province" -> {
                val list = counties.filter { it.prov == prov && it.city == city }
                SavedPlace(
                    id = "C:$prov|$city", name = city, prov = prov, city = city,
                    code = null, lon = list.map { it.lon }.average(), lat = list.map { it.lat }.average(),
                )
            }
            else -> {
                val list = counties.filter { it.prov == prov }.ifEmpty { counties }
                SavedPlace(
                    id = "P:$prov", name = prov, prov = prov, city = "",
                    code = null, lon = list.map { it.lon }.average(), lat = list.map { it.lat }.average(),
                )
            }
        }
    }

    /** 合并多个来源的预警：标题可能不同（如“南海寒冷黄色预警”与“广东省佛山市南海区发布寒冷黄色预警”），
     *  但同一类型+同一正文视为同一条，保留先出现的（小米优先）。 */
    fun mergeAlarms(primary: List<Alarm>, fallback: List<Alarm>): List<Alarm> {
        val out = LinkedHashMap<String, Alarm>()
        (primary + fallback).forEach { a ->
            val desc = (a.desc ?: "").replace(Regex("\\s+"), "")
            // 同一预警在不同来源标题/类型写法可能不同，但正文一致；正文相同即视为同一条
            val key = if (desc.isNotBlank()) desc else a.title.replace(Regex("\\s+"), "")
            if (key.isNotBlank()) out.putIfAbsent(key, a) else out.putIfAbsent(a.title, a)
        }
        return out.values.toList()
    }

    /** 某个地点（区县/整市/整省）的聚合天气。 */
    suspend fun placeWeather(place: SavedPlace): PlaceWeather = withContext(Dispatchers.IO) {
        val scope = when {
            place.isProvince -> counties.filter { it.prov == place.prov }
            place.isCity -> counties.filter { it.prov == place.prov && it.city == place.city }
            else -> listOfNotNull(findCounty(place.code))
        }.ifEmpty { counties.filter { it.prov == place.prov }.ifEmpty { counties } }

        val lat = if (place.lat != 0.0) place.lat else scope.map { it.lat }.average()
        val lon = if (place.lon != 0.0) place.lon else scope.map { it.lon }.average()
        val xm = xmWeather(lat, lon)
        var locKey = locationKeyFor(place)
        if (locKey.isNullOrBlank()) {
            val near = nearestIn(place.prov, if (place.isProvince) null else place.city, lat, lon)
            locKey = near?.let { areaIds[it.code] }
        }
        val minute = minuteRain(lat, lon, locKey, place.gpsPrecise)
        val temps = scope.mapNotNull { validTemp(it.t) }
        val feels = scope.mapNotNull { validTemp(it.at) }
        val rh = scope.mapNotNull { it.rh }
        val pm = scope.mapNotNull { validPm(it.pm) }
        val hi = scope.mapNotNull { validTemp(it.hi) }
        val lo = scope.mapNotNull { validTemp(it.lo) }
        val ws = scope.mapNotNull { validWind(it.ws) }
        val single = if (scope.size == 1) scope.first() else null

        PlaceWeather(
            place = place,
            temp = validTemp(xm?.temp) ?: (if (single != null) validTemp(single.t) else temps.average().takeIf { temps.isNotEmpty() }),
            feel = if (single != null) xm?.feel ?: validTemp(single.at) else feels.average().takeIf { feels.isNotEmpty() } ?: xm?.feel,
            humidity = if (single != null) xm?.humidity ?: single.rh else rh.average().toInt().takeIf { rh.isNotEmpty() } ?: xm?.humidity,
            weather = if (single != null) (xm?.weatherText?.takeIf { it != "未知" } ?: single.wText ?: "未知") else (xm?.weatherText ?: "未知"),
            hi = if (single != null) (xm?.daily?.firstOrNull()?.high ?: validTemp(single.hi)) else (hi.maxOrNull() ?: xm?.daily?.firstOrNull()?.high),
            lo = if (single != null) (xm?.daily?.firstOrNull()?.low ?: validTemp(single.lo)) else (lo.minOrNull() ?: xm?.daily?.firstOrNull()?.low),
            wind = if (single != null) xm?.windSpeed ?: single.ws else ws.average().takeIf { ws.isNotEmpty() } ?: xm?.windSpeed,
            windDir = if (single != null) xm?.windDir ?: single.windDir else xm?.windDir,
            pm = if (single != null) single.pm ?: xm?.pm25 else pm.average().takeIf { pm.isNotEmpty() } ?: xm?.pm25,
            aqi = xm?.aqi,
            hourly = xm?.hourly ?: emptyList(),
            daily = xm?.daily ?: emptyList(),
            sunrise = xm?.sunrise,
            sunset = xm?.sunset,
            // 小米实时预警优先，合并中国天气网/CMA 缓存兜底；同一条预警可能两边标题不同，按类型+正文去重
            alerts = mergeAlarms(xm?.alerts ?: emptyList(), scope.flatMap { it.alarms }),
            indices = xm?.indices ?: emptyList(),
            updated = if (xm != null) nowHm() else scope.mapNotNull { it.updated }.firstOrNull(),
            count = scope.size,
            uv = xm?.uv,
            visibility = xm?.visibility,
            minuteRain = minute,
            locationKey = locKey,
        )
    }

    // ---------------------------------------------------------------- IP 定位

    /** 通过 IP 定位到省/市（可能只到省级）。失败返回 null。 */
    fun ipLocate(): IpLocation? {
        val s = get("http://ip-api.com/json/?lang=zh-CN&fields=status,country,regionName,city,lat,lon", null, 6000) ?: return null
        val o = try { JSONObject(s) } catch (e: Exception) { return null }
        if (o.optString("status") != "success") return null
        val prov = normalizeProv(o.optString("regionName"))
        val city = o.optString("city")
        return IpLocation(
            country = o.optString("country"),
            prov = prov,
            city = city,
            lat = o.optDouble("lat", 0.0),
            lon = o.optDouble("lon", 0.0),
        )
    }

    private fun normalizeProv(p: String): String {
        val raw = p.trim()
        if (raw.isEmpty()) return ""
        val provinces = counties.map { it.prov }.distinct()
        return provinces.firstOrNull { it.startsWith(raw) || raw.startsWith(it.removeSuffix("省").removeSuffix("市").removeSuffix("自治区").removeSuffix("特别行政区")) }
            ?: (raw + if (raw.endsWith("省") || raw.endsWith("市") || raw.endsWith("自治区")) "" else "省")
    }

    /** 按省+市找最近区县（用于整省/整市、IP 定位回填）。 */
    fun nearestIn(prov: String, city: String?, lat: Double, lon: Double): County? {
        val pool = counties.filter { it.prov == prov && (city.isNullOrBlank() || it.city == city) }
            .ifEmpty { counties.filter { it.prov == prov } }
            .ifEmpty { counties }
        return pool.minByOrNull { c ->
            val dLat = c.lat - lat
            val dLon = (c.lon - lon) * Math.cos(Math.toRadians(lat))
            dLat * dLat + dLon * dLon
        }
    }

    /** 英文风向缩写（sk_2d wde）→ 中文风向，供界面显示与风场 windDestDeg 统一解析。 */
    private fun windDirCn(code: String): String? = when (code.trim().uppercase(java.util.Locale.ROOT)) {
        "N" -> "北风"
        "NNE" -> "东北偏北风"
        "NE" -> "东北风"
        "ENE" -> "东北偏东风"
        "E" -> "东风"
        "ESE" -> "东南偏东风"
        "SE" -> "东南风"
        "SSE" -> "东南偏南风"
        "S" -> "南风"
        "SSW" -> "西南偏南风"
        "SW" -> "西南风"
        "WSW" -> "西南偏西风"
        "W" -> "西风"
        "WNW" -> "西北偏西风"
        "NW" -> "西北风"
        "NNW" -> "西北偏北风"
        else -> null
    }

    private fun parseSk(s: String?): Sk? {
        if (s == null) return null
        val i = s.indexOf('{'); val j = s.lastIndexOf('}')
        if (i < 0 || j <= i) return null
        val o = try { JSONObject(s.substring(i, j + 1)) } catch (e: Exception) { return null }
        val temp = validTemp(numOf(o.optString("temp")))
        if (temp == null) return null
        val rh = validPct(numOf(o.optString("SD")))
        val ws = validWind(numOf(o.optString("wse")))
        val pm = validPm(numOf(o.optString("aqi_pm25")))
        val aqiVal = o.optString("aqi").toDoubleOrNull()?.takeIf { it in 0.0..500.0 }?.toInt()
        // sk_2d 的 wde 是纯 ASCII 英文方位（N/NE/E/SE/S/SW/W/NW），不受编码影响，优先用它；
        // 映射成中文供首页直接显示，方向语义与英文一致；wde 缺失或无法识别时才退回 WD。
        val wde = o.optString("wde").trim()
        val wd = o.optString("WD").trim()
        return Sk(
            temp = temp,
            rh = rh,
            ws = ws,
            windDir = windDirCn(wde) ?: wd.takeIf { it.isNotBlank() && it != "null" },
            windScale = o.optString("WS").takeIf { it.isNotBlank() },
            weather = o.optString("weather").takeIf { it.isNotBlank() },
            pm = pm,
            rain = validRain(o.optString("rain").toDoubleOrNull()),
            rain24h = validRain(o.optString("rain24h").toDoubleOrNull()),
            pressure = validPressure(numOf(o.optString("qy"))),
            vis = numOf(o.optString("njd"))?.let { if (it >= 0) it else null },
            // sk_2d 的 time 是 24 小时制，偶发返回 "13:45" 之类的陈旧值；
            // 明显落后当前时间 1 小时以上时改用当前时间，避免"18:42 刷新显示实况 13:45"。
            time = o.optString("time").takeIf { it.isNotBlank() && isFreshHour(it) }
                ?: SimpleDateFormat("HH:mm", Locale.CHINA).format(Date()),
            aqi = aqiVal,
        )
    }

    /** sk_2d 的 time 字段是否接近当前时间（允许 90 分钟误差；跨零点按 24 小时回绕）。 */
    private fun isFreshHour(hhmm: String): Boolean {
        val m = Regex("^(\\d{1,2}):(\\d{2})").find(hhmm.trim()) ?: return false
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai"))
        val nowMin = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
        val gotMin = m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
        val diff = ((nowMin - gotMin + 1440) % 1440).coerceAtMost((gotMin - nowMin + 1440) % 1440)
        return diff <= 90
    }

    // ---------------------------------------------------------------- 匹配

    private fun scoreAll(q: MatchQuery): List<MatchResult> {
        val pool = if (q.prov.isNullOrBlank()) counties else counties.filter { it.prov == q.prov }
        val out = ArrayList<MatchResult>(pool.size)
        for (c in pool) out.add(Matcher.score(c, q))
        out.sortByDescending { it.score }
        return out
    }

    fun rank(q: MatchQuery, topN: Int = 50): List<MatchResult> = scoreAll(q).take(topN)

    /** 依赖真实逐小时预报打分的提示（wind 走实况扣分逻辑，不在此列）。 */
    private val forecastHints = setOf(
        "rain_stop", "rain_next", "turn_snow", "turn_sunny", "turn_sleet",
        "rain_last", "rain_up", "rain_none", "temp_up", "temp_down", "wind_cold",
    )

    /**
     * 统一匹配入口（V2 加权相似度）：
     * 1. 粗排用 Matcher.score 计算「实况加权相似度」（0..100），只保留至少有 1 项本地可对比数据的区县。
     * 2. 若选了预报类提示（雨渐停、转雪、未来转晴等），对粗排靠前的候选并发拉取逐小时预报，
     *    用 [forecastSim] 计算 0..1 的预报吻合度，与实况相似度按 65% : 35% 融合，预报明显不符的直接剔除。
     * 3. 若只选了预报提示没填实况，则纯按预报吻合度排序并做全国均匀抽样，避免全是排名靠前的省份凑数。
     */
    suspend fun rankWithHints(q: MatchQuery, topN: Int = 50, onProgress: (Int, Int) -> Unit = { _, _ -> }): List<MatchResult> =
        withContext(Dispatchers.IO) {
            // 紫外线只有 Open-Meteo 全量批量能覆盖全国：用户填了紫外线时才懒加载（30 分钟缓存），
            // 避免每次刷新都串行请求几十批拖慢实况。
            if (q.uv != null) {
                val ctx = appContext
                val cached = if (ctx != null) loadUvCache(ctx) else (0L to emptyMap())
                val uvMap = if (ctx != null && cached.second.size >= counties.size * 8 / 10 &&
                    System.currentTimeMillis() - cached.first < 30 * 60_000L) cached.second
                else if (ctx != null) fetchUvAll(ctx, onProgress) else emptyMap()
                if (uvMap.isNotEmpty()) {
                    counties = counties.map { c -> uvMap[c.code]?.let { c.copy(uv = it) } ?: c }
                }
            }
            val coarse = scoreAll(q).filter { it.judgedCount > 0 }
            val hint = q.hint
            if (hint == null) {
                return@withContext scoreAll(q)
                    .filter { it.judgedCount > 0 }
                    .take(topN)
            }

            if (hint == "wind") {
                // wind 已在 Matcher.score 的实况风速项里打分
                return@withContext coarse.take(topN)
            }

            val hasLive = Matcher.hasLiveCriteria(q)
            val baseRanked = scoreAll(q)
            val pool = if (!hasLive) {
                // 纯预报提示：在全国（或所选省）按列表等间距抽样 150 个区县，覆盖全国各纬度带
                val all = baseRanked.filter { it.county.t != null || it.county.ws != null || it.county.rh != null }
                val src = if (all.size >= 30) all else baseRanked
                val step = (src.size / 150.0).coerceAtLeast(1.0)
                (0 until minOf(150, src.size)).map { src[(it * step).toInt().coerceIn(0, src.lastIndex)] }
            } else {
                baseRanked.filter { it.judgedCount > 0 }.take(110)
            }

            val sem = Semaphore(16)
            val done = java.util.concurrent.atomic.AtomicInteger(0)
            val forecastResults = coroutineScope {
                pool.map { r ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            val pts = hourlyFor(r.county)
                            val f3 = forecastSim(hint, r.county, pts)
                            val fsim = f3.first; val pass = f3.second; val note = f3.third
                            val d = done.incrementAndGet()
                            withContext(Dispatchers.Main) { onProgress(d, pool.size) }
                            Triple(r, fsim to pass to note, d)
                        }
                    }
                }.awaitAll().associate { it.first.county.code to Triple(it.first, it.second.first, it.second.second) }
            }

            val out = ArrayList<MatchResult>()
            for (r in pool) {
                val pack = forecastResults[r.county.code] ?: continue
                val base = pack.first
                val fsim = pack.second.first; val pass = pack.second.second; val note = pack.third
                if (!pass) continue
                val fReason = "预报「${hintLabel(hint)}」吻合" + if (note.isNotBlank()) "（$note）" else ""
                if (hasLive) {
                    val mergedScore = (base.score * 0.65 + fsim * 100.0 * 0.35).coerceIn(0.0, 100.0)
                    out.add(
                        base.copy(
                            score = mergedScore,
                            reasons = listOf(fReason) + base.reasons,
                            flags = base.flags,
                        )
                    )
                } else {
                    out.add(
                        base.copy(
                            score = (fsim * 100.0).coerceIn(0.0, 99.0),
                            reasons = listOf(fReason),
                            flags = base.missingFields.takeIf { it.isNotEmpty() }?.let { listOf("本地缺：${it.joinToString("、")}") } ?: emptyList(),
                        )
                    )
                }
            }
            out.sortByDescending { it.score }
            out.take(topN)
        }

    /** 预报吻合度：返回 Triple(吻合度0..1, 是否达到保留门槛, 简短数据依据)。 */
    private fun forecastSim(hint: String, c: County, pts: List<HourPoint>): Triple<Double, Boolean, String> {
        if (pts.isEmpty()) return Triple(0.0, false, "")
        return when (hint) {
            "rain_stop" -> {
                val curRain = (c.p ?: 0.0) > 0.0 || c.family in listOf("rain", "snow", "sleet")
                val nextDry = pts.firstOrNull()?.let { !hourWet(it) } == true
                when {
                    curRain && nextDry -> Triple(1.0, true, "当前有降水，下一时段转干")
                    !curRain -> Triple(0.0, false, "当前无降水")
                    else -> Triple(0.2, false, "下一时段仍有雨")
                }
            }
            "rain_next" -> {
                val wet = pts.take(2).count { hourWet(it) }
                if (wet >= 1) Triple(0.75 + 0.25 * wet / 2.0, true, "未来 ${wet}/2 个时段有降水") else Triple(0.0, false, "")
            }
            "turn_snow" -> {
                val snowNext = pts.take(3).any { familyOf(it.text) == "snow" }
                val curSnow = c.family == "snow"
                if (snowNext && !curSnow) Triple(1.0, true, "当前未下雪，未来有雪")
                else if (snowNext && curSnow) Triple(0.75, true, "当前已下雪，未来持续")
                else Triple(0.0, false, "")
            }
            "turn_sunny" -> {
                val sun = pts.take(3).any { familyOf(it.text) == "sun" }
                if (sun && c.family != "sun") Triple(1.0, true, "未来转晴")
                else if (sun) Triple(0.65, true, "已是晴天，未来晴好")
                else Triple(0.0, false, "")
            }
            "turn_sleet" -> {
                val sleet = pts.take(3).any { familyOf(it.text) == "sleet" }
                if (sleet) Triple(1.0, true, "未来有雨夹雪") else Triple(0.0, false, "")
            }
            "rain_last" -> {
                val wet = pts.take(3).count { hourWet(it) }
                if (wet >= 2) Triple(0.65 + 0.175 * (wet - 1), true, "未来 3 段有 $wet 段降水") else Triple(0.0, false, "")
            }
            "rain_up" -> {
                val mid = (pts.size / 2).coerceAtLeast(1)
                fun strength(h: HourPoint): Double = h.rain ?: ((h.pop ?: 0).toDouble() / 100.0) * 0.5
                val early = pts.take(mid).sumOf { strength(it) }
                val late = pts.drop(mid).sumOf { strength(it) }
                if (late > early + 0.05 && late > 0.05) Triple(1.0, true, "后段降水强度高于前段") else Triple(0.0, false, "")
            }
            "rain_none" -> {
                val anyRain = pts.any { hourWet(it) }
                val curWet = (c.p ?: 0.0) > 0.05 || c.family in listOf("rain", "snow", "sleet")
                if (!anyRain && !curWet) Triple(1.0, true, "当前与未来均无降水") else if (!anyRain) Triple(0.65, true, "当前有雨但未来转停") else Triple(0.0, false, "")
            }
            "temp_up" -> {
                val a = pts.firstOrNull()?.temp; val b = pts.lastOrNull()?.temp
                if (a != null && b != null) {
                    val d = b - a
                    when { d >= 2.0 -> Triple(1.0, true, "回升 ${fmt(d)}°"); d >= 0.8 -> Triple(0.75, true, "小幅回升 ${fmt(d)}°"); else -> Triple(0.0, false, "") }
                } else Triple(0.0, false, "")
            }
            "temp_down" -> {
                val a = pts.firstOrNull()?.temp; val b = pts.lastOrNull()?.temp
                if (a != null && b != null) {
                    val d = a - b
                    when { d >= 2.0 -> Triple(1.0, true, "降温 ${fmt(d)}°"); d >= 0.8 -> Triple(0.75, true, "小幅降温 ${fmt(d)}°"); else -> Triple(0.0, false, "") }
                } else Triple(0.0, false, "")
            }
            "wind_cold" -> {
                val windy = (c.ws ?: 0.0) >= 20.0
                val a = pts.firstOrNull()?.temp; val b = pts.lastOrNull()?.temp
                val cool = a != null && b != null && a - b >= 1.0
                if (windy && cool) Triple(1.0, true, "风大且降温") else Triple(0.0, false, "")
            }
            else -> {
                val (bonus, ok, flag) = evaluateHint(hint, c, pts)
                Triple(if (ok) 0.8 else 0.0, ok, flag ?: "")
            }
        }
    }

    /** 某小时是否降水：优先真实 mm，其次降水概率 ≥50%，最后看天气文本。 */
    private fun hourWet(h: HourPoint): Boolean =
        (h.rain ?: 0.0) > 0.05 || (h.pop ?: 0) >= 50 ||
                familyOf(h.text).let { it == "rain" || it == "snow" || it == "sleet" }

    private fun evaluateHint(hint: String, c: County, pts: List<HourPoint>): Triple<Double, Boolean, String?> {
        if (pts.isEmpty()) return Triple(-10.0, false, "无逐小时数据")
        return when (hint) {
            "rain_stop" -> {
                val curRain = (c.p ?: 0.0) > 0.0 || c.family == "rain" || c.family == "snow" || c.family == "sleet"
                val next = pts.firstOrNull()
                val nextDry = next != null && !hourWet(next)
                if (curRain && nextDry) Triple(18.0, true, null) else if (curRain) Triple(-6.0, false, null) else Triple(-18.0, false, null)
            }
            "rain_next" -> {
                val wet = pts.take(2).any { hourWet(it) }
                if (wet) Triple(14.0, true, null) else Triple(-14.0, false, null)
            }
            "turn_snow" -> {
                val cur = c.family
                val snowNext = pts.take(3).any { familyOf(it.text) == "snow" }
                if (cur != "snow" && snowNext) Triple(16.0, true, null) else if (snowNext) Triple(6.0, true, null) else Triple(-16.0, false, null)
            }
            "turn_sunny" -> {
                val sunny = pts.take(3).any { familyOf(it.text) == "sun" }
                if (sunny && c.family != "sun") Triple(14.0, true, null) else if (sunny) Triple(4.0, true, null) else Triple(-14.0, false, null)
            }
            "turn_sleet" -> {
                // 未来有雨夹雪 / 雨雪：逐小时文本出现雨夹雪家族
                val sleet = pts.take(3).any { familyOf(it.text) == "sleet" }
                if (sleet) Triple(15.0, true, null) else Triple(-15.0, false, null)
            }
            "rain_last" -> {
                // 未来持续降雨：前 3 小时里至少 2 小时有雨
                val wetCount = pts.take(3).count { hourWet(it) }
                if (wetCount >= 2) Triple(15.0, true, null) else if (wetCount == 1) Triple(2.0, true, null) else Triple(-15.0, false, null)
            }
            "rain_up" -> {
                // 降雨逐渐增强：后半段降水概率/雨量 > 前半段
                val mid = pts.size / 2
                fun strength(h: HourPoint): Double = h.rain ?: ((h.pop ?: 0).toDouble() / 100.0) * 0.5
                val early = pts.take(mid).sumOf { strength(it) }
                val late = pts.drop(mid).sumOf { strength(it) }
                if (late > early + 0.05 && late > 0.05) Triple(14.0, true, null) else Triple(-12.0, false, null)
            }
            "rain_none" -> {
                // 未来无降水：所有逐小时都无雨
                val anyRain = pts.any { hourWet(it) }
                if (!anyRain && (c.p ?: 0.0) <= 0.05) Triple(14.0, true, null) else Triple(-14.0, false, null)
            }
            "temp_up" -> {
                // 气温将回升：末段气温高于首段
                val first = pts.firstOrNull()?.temp
                val last = pts.lastOrNull()?.temp
                if (first != null && last != null) {
                    if (last >= first + 1.0) Triple(14.0, true, null)
                    else if (last <= first - 1.0) Triple(-10.0, false, null)
                    else Triple(0.0, true, null)
                } else Triple(0.0, true, null)
            }
            "temp_down" -> {
                // 气温将下降：末段气温低于首段
                val first = pts.firstOrNull()?.temp
                val last = pts.lastOrNull()?.temp
                if (first != null && last != null) {
                    if (last <= first - 1.0) Triple(14.0, true, null)
                    else if (last >= first + 1.0) Triple(-10.0, false, null)
                    else Triple(0.0, true, null)
                } else Triple(0.0, true, null)
            }
            "wind_cold" -> {
                // 大风降温：风较大且气温下降
                val windy = (c.ws ?: 0.0) >= 25.0 || pts.any { it.wind?.contains("km/h") == true }
                val first = pts.firstOrNull()?.temp
                val last = pts.lastOrNull()?.temp
                val cooling = first != null && last != null && last <= first - 1.0
                if (windy && cooling) Triple(16.0, true, null)
                else if (windy || cooling) Triple(4.0, true, null)
                else Triple(-14.0, false, null)
            }
            else -> Triple(0.0, true, null)
        }
    }

    // ---------------------------------------------------------------- 详情

    suspend fun detailLive(c: County, lat: Double? = null, lon: Double? = null): DetailLive = withContext(Dispatchers.IO) {
        val useLat = lat?.takeIf { it != 0.0 } ?: c.lat
        val useLon = lon?.takeIf { it != 0.0 } ?: c.lon
        var out = DetailLive(
            alarmList = c.alarms,
            nowText = c.wText,
            feel = c.at,
            wind = c.ws,
            updated = c.updated,
            source = c.source,
        )
        // 近 3 天历史天气（Open-Meteo past_days，失败静默，不影响详情页）
        val hist = history3d(useLat, useLon)
        if (hist.isNotEmpty()) out = out.copy(history = hist)
        // 小米天气网关：一次拿全实况/逐小时/15 日/AQI/预警/指数
        val xm = xmWeather(useLat, useLon)
        if (xm != null) {
            val hourly = xm.hourly.map { h ->
                HourPoint(
                    time = h.time,
                    temp = h.temp,
                    text = weatherCodeText(h.code),
                    rain = null,
                    rh = null,
                    wind = h.wind?.let { fmt(it) + "km/h" },
                    pop = h.pop,
                )
            }
            val daily = xm.daily.map { d ->
                DayPoint(
                    date = d.date,
                    high = d.high,
                    low = d.low,
                    dayText = weatherCodeText(d.codeDay),
                    nightText = weatherCodeText(d.codeNight),
                    pop = d.pop,
                    codeDay = d.codeDay,
                )
            }
            // 分钟级降水：服务端成品文案（"XX公里外正在下雨" / "X小时后下雨" / "雨渐停"）
            val minRain = minuteRain(useLat, useLon, areaIds[c.code], lat != null && lon != null)
            // 小米接口没有 24h 降水，海岛/部分区县 PM2.5 也可能为空：补一条 sk_2d（三沙各岛已补 areaId）
            val aid = areaIds[c.code]
            val sk2 = if (aid != null) parseSk(getGbk("http://d1.weather.com.cn/sk_2d/$aid.html", "http://www.weather.com.cn/", 3500)) else null
            val today = xm.daily.firstOrNull()
            var hi = today?.high ?: c.hi
            var lo = today?.low ?: c.lo
            // 小米 15 日预报偶发为空（如精确定位坐标）：退回中国天气网 7 天预报第一天
            val aid0 = areaIds[c.code]
            if ((hi == null || lo == null) && aid0 != null) {
                val fc0 = parseFc(getGbk("http://d1.weather.com.cn/weather_index/$aid0.html", "http://www.weather.com.cn/", 8000)).firstOrNull()
                hi = hi ?: validTemp(fc0?.high)
                lo = lo ?: validTemp(fc0?.low)
            }
            val pm = xm.pm25 ?: sk2?.pm ?: c.pm
            val p24 = sk2?.rain24h ?: c.p24
            out = out.copy(
                temp = validTemp(xm.temp) ?: out.temp,
                nowText = xm.weatherText?.takeIf { it != "未知" } ?: out.nowText,
                feel = xm.feel ?: out.feel,
                hum = xm.humidity ?: out.hum,
                alarmList = mergeAlarms(xm.alerts, out.alarmList),
                wind = validWind(xm.windSpeed) ?: out.wind,
                hourly = if (hourly.isNotEmpty()) hourly else out.hourly,
                daily = if (daily.isNotEmpty()) daily else out.daily,
                indices = if (xm.indices.isNotEmpty()) xm.indices else out.indices,
                minuteRain = minRain,
                updated = nowHm(),
                source = "小米天气",
                pressure = xm.pressure ?: out.pressure,
                visibility = xm.visibility ?: sk2?.vis ?: out.visibility,
                uv = xm.uv ?: out.uv,
                hi = hi,
                lo = lo,
                pm = pm,
                p24 = p24,
            )
            // 实况温度/湿度/风/PM2.5 也回填到县区对象
            currentCountyPatch(c.code, xm)
            return@withContext out
        }
        // 中国天气网天气指数 + 预警
        val area = c.areaId
        if (area != null) {
            val s = getGbk("http://d1.weather.com.cn/weather_index/$area.html", "http://www.weather.com.cn/", 8000)
            val sk = parseSk(s)
            val idxJson = parseJsVar(s, "dataZS")
            val zs = idxJson?.optJSONObject("zs")
            val list = ArrayList<LifeIndex>()
            if (zs != null) {
                val keys = zs.keys().asSequence().filter { it.endsWith("_name") }.sorted()
                for (k in keys) {
                    val prefix = k.removeSuffix("_name")
                    val nm = zs.optString(k)
                    val hint = zs.optString(prefix + "_hint")
                    val desc = zs.optString(prefix + "_des_s")
                    if (nm.isNotBlank()) list.add(LifeIndex(nm, hint, desc))
                }
            }
            val daily = parseFc(s)
            val alarmJson = parseJsVar(s, "alarmDZ")
            val alarms = ArrayList<Alarm>()
            alarmJson?.optJSONArray("w")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val kind = o.optString("w5") + o.optString("w7")
                    val title = (o.optString("w1") + o.optString("w2") + o.optString("w3") + "发布" + kind + "预警").trim()
                    alarms.add(Alarm(title, kind, "县", o.optString("w9")))
                }
            }
            out = out.copy(
                nowText = sk?.weather ?: out.nowText,
                feel = out.feel ?: apparentTemp(sk?.temp, sk?.rh, sk?.ws),
                indices = list,
                daily = if (daily.isNotEmpty()) daily else out.daily,
                alarmList = if (alarms.isNotEmpty()) alarms else out.alarmList,
                pressure = sk?.pressure ?: out.pressure,
                visibility = sk?.vis ?: out.visibility,
                pm = sk?.pm ?: out.pm,
                p24 = sk?.rain24h ?: out.p24,
                hi = out.hi ?: validTemp(daily.firstOrNull()?.high),
                lo = out.lo ?: validTemp(daily.firstOrNull()?.low),
            )
        }
        // 中央气象台：官方体感 + 预警 + 逐 3 小时预报
        val sid = c.stationId
        if (sid != null) {
            val nowJ = getJson("https://weather.cma.cn/api/now/$sid", "https://weather.cma.cn/")?.optJSONObject("data")
            if (nowJ != null) {
                val feel = optD(nowJ.optJSONObject("now"), "feelst")
                val alarms = ArrayList<Alarm>()
                nowJ.optJSONArray("alarm")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val a = arr.optJSONObject(i) ?: continue
                        alarms.add(Alarm(a.optString("title"), a.optString("signaltype") + a.optString("signallevel"), "县", null))
                    }
                }
                out = out.copy(
                    feel = feel ?: out.feel,
                    alarmList = if (alarms.isNotEmpty()) alarms else out.alarmList,
                    updated = nowJ.optString("lastUpdate").substringAfter(" ") + "（中央气象台）",
                    source = "sk+cma",
                )
            }
            val h = hourlyFor(c)
            if (h.isNotEmpty()) out = out.copy(hourly = h)
        }
        // 兜底：小米不可用或当日预报缺高低温时，用 7 天预报第一天补上，避免详情页显示 "--~--°"
        if (out.hi == null || out.lo == null) {
            val d0 = out.daily.firstOrNull()
            out = out.copy(
                hi = out.hi ?: validTemp(d0?.high),
                lo = out.lo ?: validTemp(d0?.low),
            )
        }
        out
    }

    private val historyCache = ConcurrentHashMap<String, Pair<Long, List<DayPoint>>>()

    /** 近 3 天历史天气：Open-Meteo forecast API past_days=3，30 分钟内存缓存，失败返回空。 */
    private fun history3d(lat: Double, lon: Double): List<DayPoint> {
        val key = "%.2f,%.2f".format(lat, lon)
        val now = System.currentTimeMillis()
        historyCache[key]?.let { (ts, list) ->
            if (now - ts < 30 * 60_000L && list.isNotEmpty()) return list
        }
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                "&daily=weather_code,temperature_2m_max,temperature_2m_min&past_days=3&forecast_days=1&timezone=Asia%2FShanghai"
        val txt = get(url, null, 8000) ?: return historyCache[key]?.second ?: emptyList()
        return try {
            val o = JSONObject(txt).optJSONObject("daily") ?: return emptyList()
            val times = o.optJSONArray("time") ?: return emptyList()
            val codes = o.optJSONArray("weather_code")
            val highs = o.optJSONArray("temperature_2m_max")
            val lows = o.optJSONArray("temperature_2m_min")
            val out = ArrayList<DayPoint>()
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date())
            for (i in 0 until times.length()) {
                val d = times.optString(i)
                if (d.isBlank() || d >= today) continue // 只要过去 3 天，不含今天
                val code = codes?.optInt(i)
                out.add(
                    DayPoint(
                        date = d,
                        high = highs?.optDouble(i, Double.NaN)?.takeIf { !it.isNaN() },
                        low = lows?.optDouble(i, Double.NaN)?.takeIf { !it.isNaN() },
                        dayText = wmoText(code) ?: "未知",
                        nightText = wmoText(code) ?: "未知",
                        pop = null,
                        codeDay = wmoToXmCode(code),
                    )
                )
            }
            if (out.isNotEmpty()) historyCache[key] = now to out
            out
        } catch (e: Exception) { emptyList() }
    }

    /** WMO 天气码 → 小米/中国天气网两位码（仅用于图标显示）。 */
    private fun wmoToXmCode(code: Int?): Int? = when (code) {
        0 -> 0; 1 -> 1; 2 -> 1; 3 -> 2
        45, 48 -> 18
        51, 53, 55 -> 7; 56, 57 -> 19
        61 -> 7; 63 -> 8; 65 -> 9; 66, 67 -> 19
        71 -> 14; 73 -> 15; 75 -> 16; 77 -> 14
        80 -> 3; 81 -> 8; 82 -> 10
        85 -> 13; 86 -> 16
        95 -> 4; 96, 99 -> 5
        else -> null
    }

    private fun parseFc(s: String?): List<DayPoint> {
        val fc = parseJsVar(s, "fc") ?: return emptyList()
        val arr = fc.optJSONArray("f") ?: return emptyList()
        val out = ArrayList<DayPoint>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(
                DayPoint(
                    date = o.optString("fi") + " " + o.optString("fj"),
                    high = o.optString("fc").toDoubleOrNull(),
                    low = o.optString("fd").toDoubleOrNull(),
                    dayText = weatherCodeText(o.optString("fa")),
                    nightText = weatherCodeText(o.optString("fb")),
                    codeDay = o.optString("fa").toIntOrNull(),
                )
            )
        }
        return out
    }

    /** 中国天气网两位天气码 → 中文（如 14=小雪，01=多云，00=晴）。 */
    private fun weatherCodeText(code: String): String = when (code.trimStart('0').ifEmpty { "0" }) {
        "0" -> "晴"; "1" -> "多云"; "2" -> "阴"; "3" -> "阵雨"; "4" -> "雷阵雨"; "5" -> "雷阵雨伴有冰雹"
        "6" -> "雨夹雪"; "7" -> "小雨"; "8" -> "中雨"; "9" -> "大雨"; "10" -> "暴雨"; "11" -> "大暴雨"
        "12" -> "特大暴雨"; "13" -> "阵雪"; "14" -> "小雪"; "15" -> "中雪"; "16" -> "大雪"; "17" -> "暴雪"
        "18" -> "雾"; "19" -> "冻雨"; "20" -> "沙尘暴"; "21" -> "小到中雨"; "22" -> "中到大雨"
        "23" -> "大到暴雨"; "24" -> "暴雨到大暴雨"; "25" -> "大暴雨到特大暴雨"; "26" -> "小到中雪"
        "27" -> "中到大雪"; "28" -> "大到暴雪"; "29" -> "浮尘"; "30" -> "扬沙"; "31" -> "强沙尘暴"
        "53" -> "霾"; else -> if (code.isBlank()) "--" else code
    }

    // 逐小时预报缓存：按区县 code 缓存，避免精排 80 个候选时重复请求。
    private val hourlyCache = ConcurrentHashMap<String, List<HourPoint>>()

    /** 小米逐小时 → HourPoint。真实接口数据，用于预报提示匹配（需求7）。 */
    private fun xmHourPoints(lat: Double, lon: Double): List<HourPoint> {
        val xm = xmWeather(lat, lon) ?: return emptyList()
        return xm.hourly.map { h ->
            HourPoint(
                time = h.time,
                temp = h.temp,
                text = weatherCodeText(h.code),
                // 小米逐小时只给降水概率 pop，不给 mm；不伪造雨量，匹配按 pop/text 判断
                rain = null,
                rh = null,
                wind = h.wind?.let { "${it} km/h" },
                pop = h.pop,
            )
        }
    }

    private fun hourlyFor(c: County): List<HourPoint> {
        hourlyCache[c.code]?.let { return it }
        // 优先用中央气象台站点；多数区县没有 stationId，退回小米逐小时真实预报。
        val sid = c.stationId
        val out = if (sid != null) {
            val h = getJson("https://weather.cma.cn/api/hourly/$sid", "https://weather.cma.cn/")?.optJSONArray("data")
            if (h == null) emptyList() else parseCmaHourly(h)
        } else emptyList()
        val result = if (out.isNotEmpty()) out else xmHourPoints(c.lat, c.lon)
        hourlyCache[c.code] = result
        return result
    }

    private fun parseCmaHourly(h: org.json.JSONArray): List<HourPoint> {
        val out = ArrayList<HourPoint>()
        val nowMs = System.currentTimeMillis()
        for (i in 0 until h.length()) {
            val day = h.optJSONObject(i) ?: continue
            val list = day.optJSONArray("list") ?: continue
            for (j in 0 until list.length()) {
                val o = list.optJSONObject(j) ?: continue
                val ft = o.optString("forecastTime") // 2026/12/18 17:00
                val ms = parseTime(ft)
                if (ms != null && ms < nowMs - 3600_000L) continue
                out.add(
                    HourPoint(
                        time = ft.substringAfter(" "),
                        temp = optD(o, "temperature"),
                        text = o.optString("text"),
                        rain = optD(o, "precipitation"),
                        rh = optD(o, "humidity")?.toInt(),
                        wind = o.optString("windDirectionText") + " " + o.optString("windSpeed") + "m/s",
                    )
                )
                if (out.size >= 10) return out
            }
        }
        return out
    }

    private fun parseTime(s: String): Long? = try {
        SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.CHINA).parse(s)?.time
    } catch (e: Exception) { null }

    // ---------------------------------------------------------------- 地图影像

    /** 解析 NMC 雷达/云图页面里的帧列表（最新在前）。 */
    fun parseFrames(html: String?): List<RadarFrame> {
        if (html == null) return emptyList()
        // 同一个标签内的 data-img 与 data-time 才是一对。旧逻辑全局交替配对，页面顶部
        // <img id=imgpath data-time=...> 会把时间轴整体错开一帧（云图快 15 分钟、雷达快 6 分钟）。
        val out = LinkedHashMap<String, RadarFrame>()
        val re = Regex("<[^>]*?(?:data-img=\"([^\"]+)\"[^>]*?data-time=\"([^\"]+)\"|data-time=\"([^\"]+)\"[^>]*?data-img=\"([^\"]+)\")[^>]*>")
        for (m in re.findAll(html)) {
            val img = m.groupValues[1].ifBlank { m.groupValues[4] }
            val time = m.groupValues[2].ifBlank { m.groupValues[3] }
            if (img.isBlank() || time.isBlank()) continue
            val u = cleanUrl(img)
            out.putIfAbsent(u, RadarFrame(u, time))
        }
        if (out.isNotEmpty()) return out.values.toList()
        // 兜底：去掉顶部当前帧 img 标签后，再按出现顺序配对
        val cleaned = html.replace(Regex("<img[^>]*id=imgpath[^>]*>"), "")
        var pendingImg: String? = null
        var pendingTime: String? = null
        val re2 = Regex("data-(img|time)=\"([^\"]*)\"")
        for (m in re2.findAll(cleaned)) {
            val kind = m.groupValues[1]
            val v = m.groupValues[2]
            if (v.isBlank()) continue
            if (kind == "img") {
                val u = cleanUrl(v)
                if (pendingTime != null && pendingImg == null) {
                    out.putIfAbsent(u, RadarFrame(u, pendingTime!!)); pendingTime = null
                } else pendingImg = u
            } else {
                if (pendingImg != null) {
                    out.putIfAbsent(pendingImg!!, RadarFrame(pendingImg!!, v)); pendingImg = null
                } else pendingTime = v
            }
        }
        return out.values.toList()
    }

    private fun utcDateFmt(pattern: String) = SimpleDateFormat(pattern, Locale.CHINA).apply { timeZone = TimeZone.getTimeZone("UTC") }

    /** 按 NMC 文件命名规则构造指定 UTC 时刻的云图 URL（15 分钟一帧）。 */
    private fun satUrlFor(epochSec: Long): String {
        val d = Date(epochSec * 1000L)
        return "https://image.nmc.cn/product/${utcDateFmt("yyyy/MM/dd").format(d)}/WXBL/medium/" +
            "SEVP_NSMC_WXBL_FY4B_ETCC_ACHN_LNO_PY_${utcDateFmt("yyyyMMddHHmmss").format(d)}000.JPG"
    }

    /** 按 NMC 文件命名规则构造指定 UTC 时刻的雷达小图 URL（6 分钟一帧）。 */
    private fun radarUrlFor(epochSec: Long): String {
        val d = Date(epochSec * 1000L)
        return "https://image.nmc.cn/product/${utcDateFmt("yyyy/MM/dd").format(d)}/RDCP/small/" +
            "SEVP_AOC_RDCP_SLDAS3_ECREF_ACHN_L88_PI_${utcDateFmt("yyyyMMddHHmmss").format(d)}000.PNG"
    }

    private fun httpExists(url: String): Boolean {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = "HEAD"
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.setRequestProperty("User-Agent", UA)
            conn.responseCode == 200
        } catch (e: Exception) { false } finally { runCatching { conn?.disconnect() } }
    }

    /** 用页面里真实存在的帧做种子，补齐最近 24 小时缺失的帧（只保留 HEAD 200 的 URL）。 */
    private suspend fun expandSatTo24h(base: List<RadarFrame>): List<RadarFrame> {
        val latest = base.maxByOrNull { epochOfSat(it.url) } ?: return base
        val latestEp = epochOfSat(latest.url)
        if (latestEp <= 0L) return base
        val known = LinkedHashMap<String, RadarFrame>()
        base.forEach { known[cleanUrl(it.url)] = it }
        val missing = ArrayList<RadarFrame>()
        for (i in 0 until 96) {
            val u = satUrlFor(latestEp - i * 900L)
            if (u !in known) missing.add(RadarFrame(u, frameTimeLabel(u)))
        }
        if (missing.isNotEmpty()) {
            val sem = Semaphore(16)
            coroutineScope {
                missing.map { f ->
                    async(Dispatchers.IO) {
                        sem.withPermit { if (httpExists(f.url)) synchronized(known) { known[f.url] = f } }
                    }
                }.awaitAll()
            }
        }
        return known.values.sortedByDescending { epochOfSat(it.url) }
    }

    private suspend fun expandRadarTo24h(base: List<RadarFrame>): List<RadarFrame> {
        val latest = base.maxByOrNull { epochOfSat(it.url) } ?: return base
        val latestEp = epochOfSat(latest.url)
        if (latestEp <= 0L) return base
        val known = LinkedHashMap<String, RadarFrame>()
        base.forEach { known[cleanUrl(it.url)] = it }
        if (known.size >= 240) return known.values.sortedByDescending { epochOfSat(it.url) }
        val missing = ArrayList<RadarFrame>()
        for (i in 0 until 240) {
            val u = radarUrlFor(latestEp - i * 360L)
            if (u !in known) missing.add(RadarFrame(u, frameTimeLabel(u)))
        }
        if (missing.isNotEmpty()) {
            val sem = Semaphore(16)
            coroutineScope {
                missing.map { f ->
                    async(Dispatchers.IO) {
                        sem.withPermit { if (httpExists(f.url)) synchronized(known) { known[f.url] = f } }
                    }
                }.awaitAll()
            }
        }
        return known.values.sortedByDescending { epochOfSat(it.url) }
    }

    suspend fun fetchRadarFrames(force: Boolean = false): List<RadarFrame> = withContext(Dispatchers.IO) {
        if (!force) preRadar.takeIf { it.isNotEmpty() }?.let { return@withContext it }
        val page = parseFrames(get("https://www.nmc.cn/publish/radar/chinaall.html", "https://www.nmc.cn/", 10000))
        val list = if (page.isNotEmpty()) expandRadarTo24h(page) else page
        if (list.isNotEmpty()) preRadar = list
        list
    }

    /** 国家气象网当前时刻高清雷达拼图（原图，不缓存）。 */
    suspend fun fetchNmcRadarLatestHd(): RadarFrame? = withContext(Dispatchers.IO) {
        val page = parseFrames(get("https://www.nmc.cn/publish/radar/chinaall.html", "https://www.nmc.cn/", 10000))
        val latest = page.maxByOrNull { nmcRadarEpochOf(it) } ?: return@withContext null
        val medium = latest.url
        val hd = if (medium.contains("/medium/")) medium.replace("/medium/", "/") else medium
        val url = if (httpExists(hd)) hd else medium
        RadarFrame(url, latest.time)
    }

    /** 直接下载图片字节，不读也不写任何缓存（用于高清雷达单帧）。 */
    suspend fun fetchBytesNoCache(url: String): ByteArray? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 10000
            conn.readTimeout = 20000
            conn.setRequestProperty("User-Agent", UA)
            if (conn.responseCode != 200) null
            else conn.inputStream.use { it.readBytes() }.takeIf { it.isNotEmpty() }
        } catch (e: Exception) { null } finally { runCatching { conn?.disconnect() } }
    }

    suspend fun fetchSatelliteFrames(force: Boolean = false): List<RadarFrame> = withContext(Dispatchers.IO) {
        if (!force) preSat.takeIf { it.isNotEmpty() }?.let { return@withContext it }
        val page = parseFrames(get("https://www.nmc.cn/publish/satellite/fy4b-visible.htm", "https://www.nmc.cn/", 10000))
        val list = if (page.isNotEmpty()) expandSatTo24h(page) else page
        if (list.isNotEmpty()) preSat = list
        list
    }

    /** 中央气象台逐小时气温图（STFC ET0，文件名 UTC 时间，data-time 为北京时间）。 */
    suspend fun fetchTempCharts(force: Boolean = false): List<RadarFrame> = withContext(Dispatchers.IO) {
        if (!force) preTemp.takeIf { it.isNotEmpty() }?.let { return@withContext it }
        val list = parseFrames(get("https://www.nmc.cn/publish/observations/hourly-temperature.html", "https://www.nmc.cn/", 10000))
        if (list.isNotEmpty()) preTemp = list
        list
    }

    private suspend fun cacheTempCharts(ctx: Context, list: List<RadarFrame>) {
        val idx = mediaIndex(ctx)
        val existing = LinkedHashMap<String, JSONObject>()
        idx.optJSONArray("temp")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { existing[it.optString("url")] = it }
        }
        val pending = ArrayDeque(list.take(48))
        repeat(2) {
            val retry = ArrayList<RadarFrame>()
            while (pending.isNotEmpty()) {
                val chunk = ArrayList<RadarFrame>()
                while (chunk.size < 16 && pending.isNotEmpty()) chunk.add(pending.removeFirst())
                coroutineScope {
                    chunk.map { f ->
                        async(Dispatchers.IO) {
                            val b = fetchBytes(f.url, persistImg = false)
                            if (b == null) { synchronized(retry) { retry.add(f) }; return@async }
                            runCatching { mediaFile(f.url)?.writeBytes(b) }
                            runCatching { imgFile(f.url)?.delete() }
                            val ep = epochOfSat(f.url)
                            synchronized(existing) {
                                existing[f.url] = JSONObject().apply {
                                    put("url", f.url); put("time", f.time); put("epoch", ep)
                                }
                            }
                        }
                    }.awaitAll()
                }
            }
            pending.addAll(retry)
        }
        pruneAndSave(ctx, idx, "temp", existing.values.sortedByDescending { it.optLong("epoch") })
    }

    /** 已缓存的历史逐小时气温图帧（按时间升序）。 */
    fun mediaTempFrames(ctx: Context): List<RadarFrame> {
        val idx = mediaIndex(ctx)
        val out = ArrayList<RadarFrame>()
        idx.optJSONArray("temp")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url"); if (url.isBlank()) continue
                out.add(RadarFrame(url, frameTimeLabel(url).ifBlank { o.optString("time") }))
            }
        }
        return out.sortedBy { epochOfSat(it.url) }
    }

    /** 已废弃：旧版按时间规则编造最近 24 小时云图帧，会产生未来/不存在的图，现返回空列表。 */
    fun satelliteHistoryFrames(nowSec: Long = System.currentTimeMillis() / 1000): List<RadarFrame> = emptyList()

    private fun satHistoryUrls(nowSec: Long = System.currentTimeMillis() / 1000): List<RadarFrame> {
        val out = ArrayList<RadarFrame>()
        val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.CHINA).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val day = SimpleDateFormat("yyyy/MM/dd", Locale.CHINA).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val disp = SimpleDateFormat("MM/dd HH:mm", Locale.CHINA).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
        var t = (nowSec / 900) * 900
        val start = nowSec - 24 * 3600L
        while (t > start) {
            val d = Date(t * 1000L)
            val name = "SEVP_NSMC_WXBL_FY4B_ETCC_ACHN_LNO_PY_${fmt.format(d)}000.JPG"
            val url = "https://image.nmc.cn/product/${day.format(d)}/WXBL/medium/$name"
            out.add(RadarFrame(url, disp.format(d)))
            t -= 900
        }
        return out
    }

    suspend fun prefetchNonCounty() {
        withContext(Dispatchers.IO) {
            runCatching {
                val p = parseFrames(get("https://www.nmc.cn/publish/satellite/fy4b-visible.htm", "https://www.nmc.cn/", 10000))
                preSat = if (p.isNotEmpty()) expandSatTo24h(p) else p
            }
            runCatching {
                val p = parseFrames(get("https://www.nmc.cn/publish/radar/chinaall.html", "https://www.nmc.cn/", 10000))
                preRadar = if (p.isNotEmpty()) expandRadarTo24h(p) else p
            }
            appContext?.let { c -> if (preRadar.isNotEmpty()) scheduleRadarCache(c, preRadar) }
            runCatching { preWind = fetchWindCharts() }
            appContext?.let { c -> runCatching { ensureTyphoonIndex(c) } }
            runCatching { refreshTyphoons() }
            // 启动时把真实存在的云图帧全部写入缓存，快滑时间轴不再边划边等下载
            coroutineScope {
                preSat.chunked(8).forEach { chunk ->
                    chunk.map { u -> async(Dispatchers.IO) { runCatching { fetchBytes(u.url) } } }.awaitAll()
                }
            }
            withContext(Dispatchers.Main) { frameVersion++ }
        }
    }

    /** 自绘风场用的一条真实站点风观测（来自 sk_2d，风向为中文或英文方位，风速 km/h）。 */
    data class WindObs(val code: String, val lon: Double, val lat: Double, val windDir: String, val wsKmh: Double)

    /**
     * 二维风矢量场（U=向东 m/s，V=向北 m/s）规则经纬网格。
     * 数据来自 NOAA GFS 0.25°（约 25 km）10 米风分析/短时效预报场，覆盖 70°E~138°E、2°N~56°N。
     */
    class WindVectorGrid(
        val nx: Int,
        val ny: Int,
        val minLon: Double,
        val maxLon: Double,
        val minLat: Double,
        val maxLat: Double,
        val u: FloatArray,
        val v: FloatArray,
        val sourceLabel: String,
    ) {
        private val dx = (maxLon - minLon) / (nx - 1)
        private val dy = (maxLat - minLat) / (ny - 1)

        /** 双线性插值 (u, v) 到 out[0], out[1]；超出网格范围返回 false。 */
        fun sample(lon: Double, lat: Double, out: FloatArray): Boolean {
            if (nx < 2 || ny < 2) return false
            val fx = (lon - minLon) / dx
            val fy = (lat - minLat) / dy
            if (fx < -0.001 || fy < -0.001 || fx > nx - 1 + 0.001 || fy > ny - 1 + 0.001) return false
            val cx = fx.coerceIn(0.0, (nx - 1).toDouble())
            val cy = fy.coerceIn(0.0, (ny - 1).toDouble())
            val x0 = cx.toInt(); val y0 = cy.toInt()
            val x1 = minOf(x0 + 1, nx - 1); val y1 = minOf(y0 + 1, ny - 1)
            val tx = (cx - x0).toFloat(); val ty = (cy - y0).toFloat()
            val a = (1f - tx) * (1f - ty); val b = tx * (1f - ty)
            val c = (1f - tx) * ty; val d = tx * ty
            out[0] = u[y0 * nx + x0] * a + u[y0 * nx + x1] * b + u[y1 * nx + x0] * c + u[y1 * nx + x1] * d
            out[1] = v[y0 * nx + x0] * a + v[y0 * nx + x1] * b + v[y1 * nx + x0] * c + v[y1 * nx + x1] * d
            return true
        }
    }

    @Volatile private var gfsWindCache: WindVectorGrid? = null
    @Volatile private var gfsWindCacheTs: Long = 0L

    private suspend fun downloadBytesNoCache(url: String): ByteArray? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 9000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", UA)
            if (conn.responseCode != 200) null
            else conn.inputStream.use { it.readBytes() }.takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** 解码 GRIB2 Simple Packing（数据模板 5.0）10 米 UGRD(0,2,2) 与 VGRD(0,2,3)，行 0 统一对齐 minLat。 */
    private fun parseGrib2Wind(bytes: ByteArray): WindVectorGrid? {
        return try {
            fun u32(o: Int): Long =
                ((bytes[o].toLong() and 0xFF) shl 24) or ((bytes[o + 1].toLong() and 0xFF) shl 16) or
                    ((bytes[o + 2].toLong() and 0xFF) shl 8) or (bytes[o + 3].toLong() and 0xFF)
            fun i32(o: Int): Int { val v = u32(o); return (if (v and 0x80000000L != 0L) v - 0x100000000L else v).toInt() }
            fun u16(o: Int): Int = ((bytes[o].toInt() and 0xFF) shl 8) or (bytes[o + 1].toInt() and 0xFF)
            fun i16(o: Int): Int { val v = u16(o); return if (v and 0x8000 != 0) v - 0x10000 else v }
            val bb = java.nio.ByteBuffer.allocate(4)
            fun f32(o: Int): Float { bb.clear(); bb.put(bytes, o, 4).flip(); return bb.getFloat() }

            var pos = 0
            var nx = 0; var ny = 0
            var minLon = 0.0; var maxLon = 0.0; var minLat = 0.0; var maxLat = 0.0
            var firstRowLat = 0.0
            var refEpochMs = 0L
            var uArr: FloatArray? = null
            var vArr: FloatArray? = null

            while (pos + 16 < bytes.size) {
                if (!(bytes[pos] == 0x47.toByte() && bytes[pos + 1] == 0x52.toByte() &&
                        bytes[pos + 2] == 0x49.toByte() && bytes[pos + 3] == 0x42.toByte())) break
                val mlen = u32(pos + 12).toInt()
                if (mlen < 32 || pos + mlen > bytes.size) break
                var p = pos + 16
                var cat = -1; var pnum = -1
                while (p + 5 <= pos + mlen) {
                    if (bytes[p] == 55.toByte() && bytes[p + 1] == 55.toByte() &&
                        bytes[p + 2] == 55.toByte() && bytes[p + 3] == 55.toByte()) break
                    val slen = u32(p).toInt()
                    if (slen < 5 || p + slen > pos + mlen) break
                    val st = bytes[p + 4].toInt() and 0xFF
                    when (st) {
                        1 -> if (slen >= 18) {
                            val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
                            cal.clear()
                            cal.set(u16(p + 12), (bytes[p + 14].toInt() and 0xFF) - 1, bytes[p + 15].toInt() and 0xFF,
                                bytes[p + 16].toInt() and 0xFF, bytes[p + 17].toInt() and 0xFF)
                            refEpochMs = cal.timeInMillis
                        }
                        3 -> if (u16(p + 12) == 0 && slen >= 72) {
                            nx = u32(p + 30).toInt(); ny = u32(p + 34).toInt()
                            val la1 = i32(p + 46).toDouble(); val lo1 = i32(p + 50).toDouble()
                            val la2 = i32(p + 55).toDouble(); val lo2 = i32(p + 59).toDouble()
                            firstRowLat = la1 / 1e6
                            minLat = minOf(la1, la2) / 1e6; maxLat = maxOf(la1, la2) / 1e6
                            minLon = minOf(lo1, lo2) / 1e6; maxLon = maxOf(lo1, lo2) / 1e6
                        }
                        4 -> if (slen >= 11) {
                            cat = bytes[p + 9].toInt() and 0xFF
                            pnum = bytes[p + 10].toInt() and 0xFF
                        }
                        5 -> if (u16(p + 9) == 0 && slen >= 21 && nx > 1 && ny > 1 &&
                            u32(p + 5).toInt() == nx * ny && cat == 2 && (pnum == 2 || pnum == 3)) {
                            val refV = f32(p + 11)
                            val scaleE = i16(p + 15); val scaleD = i16(p + 17)
                            val nbits = bytes[p + 19].toInt() and 0xFF
                            val l6 = if (p + slen + 5 <= bytes.size) u32(p + slen).toInt() else 0
                            val p7 = p + slen + l6
                            if (l6 >= 6 && p7 + 5 <= bytes.size && (bytes[p7 + 4].toInt() and 0xFF) == 7 && nbits <= 24) {
                                val l7 = u32(p7).toInt() - 5
                                val dataStart = p7 + 5
                                val npts = nx * ny
                                val out = FloatArray(npts)
                                val mult = java.lang.Math.pow(10.0, (-scaleD).toDouble()).toFloat()
                                val binMul = java.lang.Math.pow(2.0, scaleE.toDouble()).toFloat()
                                if (nbits == 0) java.util.Arrays.fill(out, refV * mult)
                                else {
                                    val mask = (1L shl nbits) - 1L
                                    var acc = 0L; var nAcc = 0; var bitPos = 0
                                    val totalBits = l7 * 8
                                    for (i in 0 until npts) {
                                        while (nAcc < nbits) {
                                            if (bitPos >= totalBits) break
                                            acc = (acc shl 8) or (bytes[dataStart + (bitPos / 8)].toLong() and 0xFFL)
                                            bitPos += 8; nAcc += 8
                                        }
                                        nAcc -= nbits
                                        val code = ((acc ushr nAcc) and mask).toInt()
                                        out[i] = (refV + code * binMul) * mult
                                        acc = if (nAcc > 0) acc and ((1L shl nAcc) - 1L) else 0L
                                    }
                                }
                                // 若首行是北侧纬度（纬度递减），翻转为第 0 行 = minLat
                                if (kotlin.math.abs(firstRowLat - minLat) > 1e-4) {
                                    val flipped = FloatArray(npts)
                                    for (j in 0 until ny) System.arraycopy(out, (ny - 1 - j) * nx, flipped, j * nx, nx)
                                    if (pnum == 2) uArr = flipped else vArr = flipped
                                } else {
                                    if (pnum == 2) uArr = out else vArr = out
                                }
                            }
                        }
                    }
                    p += slen
                }
                pos += mlen
            }
            val uu = uArr ?: return null
            val vv = vArr ?: return null
            val sdf = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).apply { timeZone = TimeZone.getTimeZone("GMT+8") }
            val label = if (refEpochMs > 0L) "GFS · ${sdf.format(Date(refEpochMs))}" else "GFS 10m"
            WindVectorGrid(nx, ny, minLon, maxLon, minLat, maxLat, uu, vv, label)
        } catch (e: Exception) {
            null
        }
    }

    /** 拉取 NOAA GFS 0.25° 10 米风矢量网格（NOMADS filter 子区域 GRIB2，15 分钟内存缓存，不落盘）。 */
    suspend fun fetchGfsWindGrid(force: Boolean = false): WindVectorGrid? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!force) gfsWindCache?.takeIf { now - gfsWindCacheTs < 15 * 60_000L }?.let { return@withContext it }

        val baseCal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        baseCal.add(java.util.Calendar.MINUTE, -150)
        val latestHour = (baseCal.get(java.util.Calendar.HOUR_OF_DAY) / 6) * 6
        baseCal.set(java.util.Calendar.MINUTE, 0)
        baseCal.set(java.util.Calendar.HOUR_OF_DAY, latestHour)
        val f0 = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        for (backH in intArrayOf(0, 6, 12, 18, 24)) {
            val c = baseCal.clone() as java.util.Calendar
            c.add(java.util.Calendar.HOUR_OF_DAY, -backH)
            val ymd = f0.format(c.time)
            val rh = String.format(Locale.US, "%02d", c.get(java.util.Calendar.HOUR_OF_DAY))
            val url = "https://nomads.ncep.noaa.gov/cgi-bin/filter_gfs_0p25.pl?dir=%2Fgfs.$ymd%2F$rh%2Fatmos" +
                "&file=gfs.t${rh}z.pgrb2.0p25.f000&lev_10_m_above_ground=on&var_UGRD=on&var_VGRD=on" +
                "&subregion=&toplat=56&leftlon=70&rightlon=138&bottomlat=2"
            val b = downloadBytesNoCache(url)
            if (b != null && b.size > 10000 && b[0] == 0x47.toByte()) {
                val grid = parseGrib2Wind(b)
                if (grid != null) {
                    gfsWindCache = grid
                    gfsWindCacheTs = now
                    return@withContext grid
                }
            }
        }
        gfsWindCache
    }

    /** 中央气象台近地面风场填色图（STFC EDA，带流线箭头）。 */
    suspend fun fetchWindCharts(): List<RadarFrame> = withContext(Dispatchers.IO) {
        preWind.takeIf { it.isNotEmpty() }?.let { return@withContext it }
        val list = parseFrames(get("https://www.nmc.cn/publish/observations/hourly-winds.html", "https://www.nmc.cn/", 10000))
        if (list.isNotEmpty()) preWind = list
        list
    }

    private fun imgFile(url: String): File? {
        val dir = cacheDir ?: return null
        val u = cleanUrl(url)
        val name = Integer.toHexString(u.hashCode()) + "_" + u.length + ".img"
        return File(dir, name)
    }

    /** 丢弃某个 URL 的缓存（图片解码失败时调用，避免坏文件被永久复用）。 */
    fun invalidateCached(url: String) {
        val key = cleanUrl(url)
        imgMem.remove(key)
        runCatching { imgFile(key)?.takeIf { it.exists() }?.delete() }
        runCatching { mediaFile(key)?.takeIf { it.exists() }?.delete() }
    }

    /** 内存里已解码/下载过的字节（不读磁盘、不阻塞主线程）。 */
    fun memBytes(url: String): ByteArray? = imgMem[cleanUrl(url)]

    fun cachedBytes(url: String): ByteArray? {
        val key = cleanUrl(url)
        imgMem[key]?.let { return it }
        val f = imgFile(key)?.takeIf { it.exists() && it.length() > 0 }
            ?: mediaFile(key)?.takeIf { it.exists() && it.length() > 0 }
            ?: return null
        val b = runCatching { f.readBytes() }.getOrNull() ?: return null
        if (imgMem.size > 128) imgMem.clear()
        imgMem[key] = b
        return b
    }

    /** 只检查是否已有缓存文件，不把内容读进内存（避免统计张数时把所有图片塞进内存）。 */
    fun hasCachedBytes(url: String): Boolean {
        val key = cleanUrl(url)
        val f = imgFile(key)?.takeIf { it.exists() && it.length() > 0 }
            ?: mediaFile(key)?.takeIf { it.exists() && it.length() > 0 }
            ?: return false
        return f.length() > 0
    }

    /** 把已经下载到内存的 NMC 云图/雷达/气温帧写入多天缓存：看过的帧也能留下。 */
    fun rememberFrame(url: String, time: String = "") {
        val key = cleanUrl(url)
        val satHd = key.contains("/WXBL/") && !key.contains("/medium/") && !key.contains("/small/")
        val radarHd = key.contains("/RDCP/") && !key.contains("/medium/") && !key.contains("/small/")
        val kind = when {
            satHd -> "sathd"
            radarHd -> "nmcradarhd"
            key.contains("/WXBL/") -> "sat"
            key.contains("/RDCP/") -> "nmcradar"
            key.contains("ET0") || key.contains("/month/") && key.contains("TEM") -> "temp"
            else -> return
        }
        val ctx = appContext ?: return
        if (kind == "sat" && !satCacheOn(ctx)) return
        if (kind == "sathd" && !satHdCacheOn(ctx)) return
        if (kind == "nmcradar" && !radarCacheOn(ctx)) return
        if (kind == "nmcradarhd" && !radarHdCacheOn(ctx)) return
        if (kind == "temp" && !tempCacheOn(ctx)) return
        val b = imgMem[key] ?: runCatching { cachedBytes(key) }.getOrNull() ?: return
        if (b.isEmpty()) return
        synchronized(mediaLock) {
            val f = mediaFile(key)
            if (f != null && !(f.exists() && f.length() == b.size.toLong())) runCatching { f.writeBytes(b) }
            val idx = mediaIndex(ctx)
            val arr = idx.optJSONArray(kind) ?: JSONArray()
            val list = LinkedHashMap<String, JSONObject>()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { list[it.optString("url")] = it }
            if (!list.containsKey(key)) {
                list[key] = JSONObject().apply {
                    put("url", key); put("time", time); put("epoch", epochOfSat(key))
                }
                val newArr = JSONArray()
                list.values.sortedByDescending { it.optLong("epoch") }.forEach { newArr.put(it) }
                idx.put(kind, newArr)
                saveMediaIndex(ctx, idx)
            }
        }
    }

    suspend fun fetchBytes(url: String, persistImg: Boolean = true): ByteArray? = withContext(Dispatchers.IO) {
        val key = cleanUrl(url)
        cachedBytes(key)?.let { return@withContext it }
        var conn: HttpURLConnection? = null
        try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", UA)
            if (conn.responseCode != 200) null
            else {
                val b = conn.inputStream.use { it.readBytes() }
                if (b.isNotEmpty()) {
                    if (imgMem.size > 192) imgMem.clear()
                    imgMem[key] = b
                    // 国家气象网的云图/雷达图写入普通图片缓存：用户看过的图就能留下，不再“看了却没缓存”。
                    if (persistImg) runCatching {
                        val inMedia = mediaFile(key)?.let { it.exists() && it.length() > 0 } == true
                        if (!inMedia) { trimImgCache(); imgFile(key)?.writeBytes(b) }
                    }
                }
                b
            }
        } catch (e: Exception) { null } finally { conn?.disconnect() }
    }

    /** 后台预加载若干帧到内存/磁盘缓存，播放时不闪。多线程并发下载。 */
    suspend fun preloadImages(urls: List<String>, onProgress: suspend (Int, Int) -> Unit = { _, _ -> }) =
        withContext(Dispatchers.IO) {
            var done = 0
            urls.chunked(8).forEach { batch ->
                // 每批 8 张并发，避免一次开太多连接；进度只统计真正下到图片的张数
                val results = coroutineScope {
                    batch.map { u -> async { fetchBytes(u, persistImg = false) } }.awaitAll()
                }
                batch.forEach { runCatching { rememberFrame(it) } }
                done += results.count { it != null && it.isNotEmpty() }
                withContext(Dispatchers.Main) { onProgress(done, urls.size) }
            }
        }

    /** 清理普通图片缓存（内存与磁盘 img 目录）与实况缓存；多天媒体缓存由单独函数清理。 */
    fun clearCache(ctx: Context) {
        imgMem.clear()
        cacheDir?.let { dir -> runCatching { dir.listFiles()?.forEach { f -> if (f.isFile) f.delete() } } }
        runCatching { File(ctx.cacheDir, "atlas_live_cache.json").delete() }
    }

    /** 普通图片缓存（img 目录）大小。 */
    fun normalCacheSize(ctx: Context): Long {
        var total = 0L
        fun walk(f: File) {
            if (f.isFile) { total += f.length(); return }
            f.listFiles()?.forEach { walk(it) }
        }
        runCatching { walk(File(ctx.filesDir, "img")) }
        runCatching { File(ctx.cacheDir, "atlas_live_cache.json").let { if (it.exists()) total += it.length() } }
        return total
    }

    /** 某一类多天缓存（index key：sat / temp / nmcradar / xmradar）占用的字节数。 */
    fun mediaTypeSize(ctx: Context, key: String): Long {
        val idx = mediaIndex(ctx)
        val urls = HashSet<String>()
        idx.optJSONArray(key)?.let { arr ->
            for (i in 0 until arr.length()) idx.optJSONArray(key)?.optJSONObject(i)?.optString("url")?.let { if (it.isNotBlank()) urls.add(it) }
        }
        var total = 0L
        urls.forEach { u -> mediaFile(u)?.takeIf { it.exists() }?.let { total += it.length() } }
        return total
    }

    fun satCacheSize(ctx: Context): Long = mediaTypeSize(ctx, "sat") + mediaTypeSize(ctx, "sathd")
    fun tempCacheSize(ctx: Context): Long = mediaTypeSize(ctx, "temp")
    /** 雷达图缓存只统计雷达页真正会读的国家气象网帧；旧的小米缓存已废弃不再计入。 */
    fun radarCacheSize(ctx: Context): Long = mediaTypeSize(ctx, "nmcradar") + mediaTypeSize(ctx, "nmcradarhd")

    private fun clearMediaKey(ctx: Context, key: String) {
        val idx = mediaIndex(ctx)
        idx.optJSONArray(key)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("url")
                if (u.isNotBlank()) runCatching { mediaFile(u)?.takeIf { it.exists() }?.delete() }
            }
        }
        idx.remove(key)
        saveMediaIndex(ctx, idx)
    }

    fun clearSatCache(ctx: Context) { clearMediaKey(ctx, "sat"); clearMediaKey(ctx, "sathd") }
    fun clearTempCache(ctx: Context) { clearMediaKey(ctx, "temp") }
    fun clearRadarCache(ctx: Context) { clearMediaKey(ctx, "nmcradar"); clearMediaKey(ctx, "xmradar"); clearMediaKey(ctx, "nmcradarhd") }

    /** 当前缓存占用（字节）：普通图片缓存 + 多天媒体缓存 + 实况缓存。 */
    fun cacheSize(ctx: Context): Long {
        var total = 0L
        fun walk(f: File) {
            if (f.isFile) { total += f.length(); return }
            f.listFiles()?.forEach { walk(it) }
        }
        runCatching { walk(File(ctx.filesDir, "img")) }
        runCatching { walk(File(ctx.filesDir, "atlas_media")) }
        runCatching { File(ctx.cacheDir, "atlas_live_cache.json").let { if (it.exists()) total += it.length() } }
        return total
    }

    /** 用户手动导出的图片/HTML/zip/gif 占用（相册 Pictures/WeatherAtlas + 下载 Download/WeatherAtlas）。 */
    fun manualDownloadSize(ctx: Context): Long {
        var total = 0L
        fun walk(f: File) {
            if (f.isFile) { total += f.length(); return }
            f.listFiles()?.forEach { walk(it) }
        }
        listOf(
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "WeatherAtlas"),
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "WeatherAtlas"),
        ).forEach { runCatching { if (it.exists()) walk(it) } }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val cursor = ctx.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Images.Media.SIZE),
                    "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?",
                    arrayOf("${Environment.DIRECTORY_PICTURES}/WeatherAtlas%"),
                    null,
                )
                cursor?.use { c ->
                    while (c.moveToNext()) total += c.getLong(0)
                }
            }
        }
        return total
    }

    fun clearManualDownloads(ctx: Context) {
        listOf(
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "WeatherAtlas"),
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "WeatherAtlas"),
        ).forEach { dir -> runCatching { dir.listFiles()?.forEach { it.deleteRecursively() } } }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val cursor = ctx.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Images.Media._ID),
                    "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?",
                    arrayOf("${Environment.DIRECTORY_PICTURES}/WeatherAtlas%"),
                    null,
                )
                cursor?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        runCatching { ctx.contentResolver.delete(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id), null, null) }
                    }
                }
            }
        }
    }

    /** 清理所有缓存：普通缓存、多天云图/气温/雷达缓存，以及用户手动导出的文件。 */
    fun clearAllCaches(ctx: Context) {
        clearCache(ctx)
        clearSatCache(ctx)
        clearTempCache(ctx)
        clearRadarCache(ctx)
        runCatching {
            mediaDirOf(ctx).listFiles()?.forEach { f -> if (f.name != "index.json") f.delete() }
        }
        clearManualDownloads(ctx)
    }

    /** 普通 img 缓存上限约 60MB，超出删除最久未改的文件。 */
    private fun trimImgCache() {
        val dir = cacheDir ?: return
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var total = files.sumOf { it.length() }
        for (f in files) {
            if (total <= 60L * 1024 * 1024) break
            runCatching { if (f.delete()) total -= f.length() }
        }
    }

    // ---------------------------------------------------------------- 设置项与多天媒体缓存

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 自动刷新模式：daily / hourly / always / off，三种开关互斥（默认每天首次）。 */
    fun autoRefreshMode(ctx: Context): String {
        val p = sp(ctx)
        if (!p.getBoolean("auto_refresh_on", true)) return "off"
        return p.getString("auto_refresh_mode", "daily") ?: "daily"
    }
    fun setAutoRefreshMode(ctx: Context, mode: String) {
        sp(ctx).edit().putString("auto_refresh_mode", mode).putBoolean("auto_refresh_on", mode != "off").apply()
    }
    fun dailyRefreshOn(ctx: Context): Boolean = autoRefreshMode(ctx) == "daily"
    fun setDailyRefreshOn(ctx: Context, on: Boolean) { setAutoRefreshMode(ctx, if (on) "daily" else "off") }
    fun hourlyRefreshOn(ctx: Context): Boolean = autoRefreshMode(ctx) == "hourly"
    fun alwaysRefreshOn(ctx: Context): Boolean = autoRefreshMode(ctx) == "always"
    private const val KEY_LAST_REFRESH_HOUR = "last_refresh_hour"
    /** 每小时首次打开返回 true 并记下小时；同一小时再次打开返回 false。 */
    fun needHourlyRefresh(ctx: Context): Boolean {
        val hour = SimpleDateFormat("yyyy-MM-dd-HH", Locale.CHINA).format(Date())
        val p = sp(ctx)
        val last = p.getString(KEY_LAST_REFRESH_HOUR, "")
        p.edit().putString(KEY_LAST_REFRESH_HOUR, hour).apply()
        return last != hour
    }

    /** 每天首次打开时自动清理普通缓存（默认开；多天媒体缓存不受影响）。 */
    fun dailyClearOn(ctx: Context): Boolean = sp(ctx).getBoolean("daily_clear_on", true)
    fun setDailyClearOn(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("daily_clear_on", on).apply() }

    // 三类多天缓存各自独立开关与天数；旧版单一开关作为后备读取，保证升级后保留用户设置。
    private fun oldMediaOn(ctx: Context) = sp(ctx).getBoolean("media_cache_on", true)
    private fun oldMediaDays(ctx: Context) = sp(ctx).getInt("media_cache_days", 3)

    fun satCacheOn(ctx: Context): Boolean = sp(ctx).getBoolean("sat_cache_on", true)
    fun setSatCacheOn(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("sat_cache_on", on).apply() }
    fun satCacheDays(ctx: Context): Int = sp(ctx).getInt("sat_cache_days", oldMediaDays(ctx)).coerceAtLeast(0)
    fun setSatCacheDays(ctx: Context, days: Int) { sp(ctx).edit().putInt("sat_cache_days", days.coerceAtLeast(0)).apply() }

    /** 超清云图（NMC 原始大图，去掉 /medium/，一张约 1MB+）。独立缓存键 sathd。 */
    fun satHdCacheOn(ctx: Context): Boolean = sp(ctx).getBoolean("sat_hd_cache_on", false)
    fun setSatHdCacheOn(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("sat_hd_cache_on", on).apply() }

    fun tempCacheOn(ctx: Context): Boolean = sp(ctx).getBoolean("temp_cache_on", true)
    fun setTempCacheOn(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("temp_cache_on", on).apply() }
    fun tempCacheDays(ctx: Context): Int = sp(ctx).getInt("temp_cache_days", oldMediaDays(ctx)).coerceAtLeast(0)
    fun setTempCacheDays(ctx: Context, days: Int) { sp(ctx).edit().putInt("temp_cache_days", days.coerceAtLeast(0)).apply() }

    fun radarCacheOn(ctx: Context): Boolean = sp(ctx).getBoolean("radar_cache_on", true)
    fun setRadarCacheOn(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("radar_cache_on", on).apply() }
    fun radarCacheDays(ctx: Context): Int = sp(ctx).getInt("radar_cache_days", oldMediaDays(ctx)).coerceAtLeast(0)
    fun setRadarCacheDays(ctx: Context, days: Int) { sp(ctx).edit().putInt("radar_cache_days", days.coerceAtLeast(0)).apply() }

    /** 超清雷达图（NMC 原始大图，去掉 /small/ 或 /medium/，一张约 0.5-1MB）。独立缓存键 nmcradarhd。 */
    fun radarHdCacheOn(ctx: Context): Boolean = sp(ctx).getBoolean("radar_hd_cache_on", false)
    fun setRadarHdCacheOn(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("radar_hd_cache_on", on).apply() }

    /** 兼容旧调用。 */
    fun mediaCacheOn(ctx: Context): Boolean = satCacheOn(ctx)
    fun setMediaCacheOn(ctx: Context, on: Boolean) { setSatCacheOn(ctx, on) }
    fun mediaDays(ctx: Context): Int = satCacheDays(ctx)
    fun setMediaDays(ctx: Context, days: Int) { setSatCacheDays(ctx, days) }

    /** 后台定时拉取图片（WorkManager）。 */
    fun autoMediaFetchOn(ctx: Context): Boolean = sp(ctx).getBoolean("auto_media_fetch_on", false)
    fun setAutoMediaFetchOn(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("auto_media_fetch_on", on).apply() }

    /** 有新预警时自动发通知。 */
    fun alertNotifyOn(ctx: Context): Boolean = sp(ctx).getBoolean("alert_notify_on", false)
    fun setAlertNotifyOn(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("alert_notify_on", on).apply() }

    /** 早晚天气提醒：7:00 / 19:00 左右推送今天/明天天气。 */
    fun dayNightNotifyOn(ctx: Context): Boolean = sp(ctx).getBoolean("daynight_notify_on", false)
    fun setDayNightNotifyOn(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("daynight_notify_on", on).apply() }

    /** 异常天气提醒：降雨、空气质量等变化时推送。 */
    fun abnormalNotifyOn(ctx: Context): Boolean = sp(ctx).getBoolean("abnormal_notify_on", false)
    fun setAbnormalNotifyOn(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("abnormal_notify_on", on).apply() }

    /** 夜间免打扰：23:00 - 次日 7:00 屏蔽天气推送。 */
    fun quietHoursOn(ctx: Context): Boolean = sp(ctx).getBoolean("quiet_hours_on", false)
    fun setQuietHoursOn(ctx: Context, on: Boolean) { sp(ctx).edit().putBoolean("quiet_hours_on", on).apply() }

    /** 拉取中央气象台全国预警列表（实时）。 */
    fun fetchNationalAlarms(): List<Alarm> {
        val alarmsJson = getJson("https://weather.cma.cn/api/alarm?type=1", "https://weather.cma.cn/")
        val out = ArrayList<Alarm>()
        alarmsJson?.optJSONArray("data")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val title = o.optString("title")
                if (title.isBlank()) continue
                out.add(Alarm(title = title, kind = parseAlarmKind(title), scope = scopeOf(title), desc = o.optString("description")))
            }
        }
        return out
    }

    private fun shortProv(prov: String): String =
        prov.replace("特别行政区", "").replace("自治区", "").replace("省", "").replace("市", "").take(2)

    /** 把全国预警按用户保存的地点筛选（省/市/县都按标题里的地名匹配）。 */
    fun alarmsForPlaces(alarms: List<Alarm>, places: List<SavedPlace>): List<Alarm> {
        if (places.isEmpty()) return emptyList()
        val out = LinkedHashMap<String, Alarm>()
        for (a in alarms) {
            val head = a.title.substringBefore("发布")
            for (p in places) {
                val provKey = p.prov.replace("特别行政区", "").removeSuffix("省").removeSuffix("市").take(2)
                val provHit = provKey.isNotEmpty() && head.contains(provKey)
                val cityKey = p.city.replace("市", "").take(2)
                val countyKey = p.name.replace("县", "").replace("区", "").replace("市", "").take(2)
                val hit = when {
                    p.isProvince -> provHit
                    p.isCounty -> provHit && (
                        (countyKey.isNotEmpty() && head.contains(countyKey)) ||
                        (cityKey.isNotEmpty() && head.contains(cityKey) && a.scope != "县")
                    )
                    else -> provHit && cityKey.isNotEmpty() && head.contains(cityKey)
                }
                if (hit) { out[a.title + "|" + (a.desc ?: "")] = a; break }
            }
        }
        return out.values.toList()
    }

    /** 预警等级（红>橙>黄>蓝），用于决定通知优先级。 */
    fun alarmLevel(kind: String): Int = when {
        kind.contains("红色") || kind.contains("红") -> 4
        kind.contains("橙色") || kind.contains("橙") -> 3
        kind.contains("黄色") || kind.contains("黄") -> 2
        kind.contains("蓝色") || kind.contains("蓝") -> 1
        kind.contains("白色") || kind.contains("白") -> 0
        else -> 0
    }
    fun mediaFetchInterval(ctx: Context): Int = 660
    fun setMediaFetchInterval(ctx: Context, minutes: Int) { sp(ctx).edit().putInt("media_fetch_interval", minutes.coerceAtLeast(15)).apply() }

    private fun mediaDirOf(ctx: Context): File =
        File(ctx.filesDir, "atlas_media").apply { runCatching { mkdirs() } }

    private fun mediaDir(): File? = appContext?.let { mediaDirOf(it) }

    private fun mediaFileName(url: String): String {
        val u = cleanUrl(url)
        return Integer.toHexString(u.hashCode()) + "_" + u.length + ".img"
    }

    private fun mediaFile(url: String): File? {
        val dir = mediaDir() ?: return null
        return File(dir, mediaFileName(url))
    }

    private val mediaLock = Any()

    private fun mediaIndex(ctx: Context): JSONObject = synchronized(mediaLock) {
        runCatching { JSONObject(File(mediaDirOf(ctx), "index.json").readText()) }.getOrElse { JSONObject() }
    }

    private fun saveMediaIndex(ctx: Context, o: JSONObject) {
        synchronized(mediaLock) {
            runCatching {
                val d = mediaDirOf(ctx)
                val tmp = File(d, "index.json.tmp")
                tmp.writeText(o.toString())
                if (!tmp.renameTo(File(d, "index.json"))) {
                    File(d, "index.json").writeText(o.toString()); tmp.delete()
                }
            }
        }
    }

    /** NMC 页面每次刷新都会给同一张图换 ?v= 号，去掉它缓存键才对得上。 */
    private fun cleanUrl(url: String): String = url.substringBefore("?")

    private fun moveDir(from: File, to: File) {
        if (!from.exists()) return
        runCatching {
            to.mkdirs()
            from.listFiles()?.forEach { f ->
                if (!f.isFile) return@forEach
                val dest = File(to, f.name)
                if (dest.exists()) { runCatching { f.delete() }; return@forEach }
                if (!f.renameTo(dest)) runCatching { f.copyTo(dest, overwrite = true); f.delete() }
            }
            runCatching { from.deleteRecursively() }
        }
    }

    /** 旧缓存目录 -> filesDir（固化，避免系统清缓存）；旧索引里的 ?v= 链接同步规范并重命名文件。 */
    private fun migrateImageCaches(ctx: Context) {
        moveDir(File(ctx.cacheDir, "img"), File(ctx.filesDir, "img"))
        moveDir(File(ctx.cacheDir, "atlas_media"), File(ctx.filesDir, "atlas_media"))
        val d = mediaDirOf(ctx)
        val idxFile = File(d, "index.json")
        if (!idxFile.exists()) return
        runCatching {
            val idx = JSONObject(idxFile.readText())
            var changed = false
            val keys = idx.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val arr = idx.optJSONArray(k) ?: continue
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val u = o.optString("url")
                    val nu = cleanUrl(u)
                    if (nu != u) {
                        val of = File(d, mediaFileName(u))
                        val nf = File(d, mediaFileName(nu))
                        if (of.exists()) {
                            if (!nf.exists() && !of.renameTo(nf)) runCatching { of.copyTo(nf, overwrite = true) }
                            if (of.exists()) runCatching { of.delete() }
                        }
                        o.put("url", nu)
                        changed = true
                    }
                }
            }
            // 旧版小米雷达缓存（xmradar）已不再被雷达页使用，清掉，避免设置页虚报占用。
            idx.optJSONArray("xmradar")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val u = o.optString("url")
                    if (u.isNotBlank()) runCatching { File(d, mediaFileName(u)).takeIf { it.exists() }?.delete() }
                }
                idx.remove("xmradar")
                changed = true
            }
            if (changed) idxFile.writeText(idx.toString())
        }
    }

    /** 从 NMC 帧 URL 文件名解析观测时间（秒）。NMC 文件名一律是 UTC，显示时再换算为北京时间。 */
    private fun epochOfSat(url: String): Long {
        val m = Regex("_(\\d{14})\\d*\\.(?:JPG|PNG)", RegexOption.IGNORE_CASE).find(url) ?: return 0L
        val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.CHINA).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return runCatching { fmt.parse(m.groupValues[1])?.time?.div(1000) ?: 0L }.getOrDefault(0L)
    }

    private fun pruneAndSave(ctx: Context, idx: JSONObject, key: String, entries: List<JSONObject>) = synchronized(mediaLock) {
        val days = when (key) {
            "sat", "sathd" -> satCacheDays(ctx)
            "temp" -> tempCacheDays(ctx)
            else -> radarCacheDays(ctx)
        }
        val cutoff = if (days > 0) System.currentTimeMillis() / 1000 - days * 86400L else Long.MIN_VALUE
        val kept = entries.filter { it.optLong("epoch") >= cutoff }
        val keptUrls = kept.map { it.optString("url") }.toSet()
        entries.filter { it.optString("url") !in keptUrls }.forEach { o ->
            runCatching { mediaFile(o.optString("url"))?.takeIf { it.exists() }?.delete() }
        }
        // 重新读最新索引再只更新本类别，避免云图/雷达协程并发写回时互相覆盖丢帧
        val latest = runCatching { JSONObject(File(mediaDirOf(ctx), "index.json").readText()) }.getOrElse { JSONObject() }
        latest.put(key, JSONArray().also { a -> kept.forEach { a.put(it) } })
        saveMediaIndex(ctx, latest)
    }

    /** 设置页改了天数后立刻按新天数裁剪（比如 7 天改 3 天，多出来的 4 天当场删掉）。 */
    fun enforceCacheDays(ctx: Context, key: String) {
        runCatching {
            val idx = mediaIndex(ctx)
            val arr = idx.optJSONArray(key) ?: return
            val entries = ArrayList<JSONObject>()
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { entries.add(it) }
            pruneAndSave(ctx, idx, key, entries.sortedByDescending { it.optLong("epoch") })
        }
    }

    private suspend fun cacheSatFrames(ctx: Context, list: List<RadarFrame>) {
        if (satCacheOn(ctx)) {
        val idx = mediaIndex(ctx)
        val existing = LinkedHashMap<String, JSONObject>()
        idx.optJSONArray("sat")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { existing[it.optString("url")] = it }
        }
        val pending = ArrayDeque(list.distinctBy { it.url }.take(96))
        repeat(2) {
            val retry = ArrayList<RadarFrame>()
            while (pending.isNotEmpty()) {
                val chunk = ArrayList<RadarFrame>()
                while (chunk.size < 16 && pending.isNotEmpty()) chunk.add(pending.removeFirst())
                coroutineScope {
                    chunk.map { f ->
                        async(Dispatchers.IO) {
                            val b = fetchBytes(f.url, persistImg = false)
                            if (b == null) { synchronized(retry) { retry.add(f) }; return@async }
                            runCatching { mediaFile(f.url)?.writeBytes(b) }
                            runCatching { imgFile(f.url)?.delete() }
                            val o = JSONObject().apply {
                                put("url", f.url); put("time", f.time); put("epoch", epochOfSat(f.url))
                            }
                            synchronized(existing) { existing[f.url] = o }
                        }
                    }.awaitAll()
                }
            }
            pending.addAll(retry)
        }
        pruneAndSave(ctx, idx, "sat", existing.values.sortedByDescending { it.optLong("epoch") })
        }
        // 超清云图：去 /medium/ 取 NMC 原图，单独存 sathd 索引（与普通云图互不覆盖）。
        if (satHdCacheOn(ctx)) {
            val hdIdx = mediaIndex(ctx)
            val hdExisting = LinkedHashMap<String, JSONObject>()
            hdIdx.optJSONArray("sathd")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { hdExisting[it.optString("url")] = it }
            }
            val hdPending = ArrayDeque(
                list.distinctBy { it.url }
                    .map { f -> f to cleanUrl(f.url.replace("/medium/", "/")) }
                    .filter { (_, hd) -> mediaFile(hd)?.let { it.exists() && it.length() > 0 } != true }
            )
            hdPending.take(96).forEach { (f, hdUrl) ->
                val b = fetchBytes(hdUrl, persistImg = false)
                if (b != null) {
                    runCatching { mediaFile(hdUrl)?.writeBytes(b) }
                    runCatching { imgFile(hdUrl)?.delete() }
                    synchronized(hdExisting) {
                        hdExisting[hdUrl] = JSONObject().apply {
                            put("url", hdUrl); put("time", f.time); put("epoch", epochOfSat(hdUrl))
                        }
                    }
                }
            }
            // 已在缓存里的条目不重复下载，但保留索引记录
            list.distinctBy { it.url }.forEach { f ->
                val hdUrl = cleanUrl(f.url.replace("/medium/", "/"))
                if (hdExisting.containsKey(hdUrl) && mediaFile(hdUrl)?.let { it.exists() && it.length() > 0 } == true) return@forEach
                if (mediaFile(hdUrl)?.let { it.exists() && it.length() > 0 } == true) {
                    synchronized(hdExisting) {
                        if (!hdExisting.containsKey(hdUrl)) hdExisting[hdUrl] = JSONObject().apply {
                            put("url", hdUrl); put("time", f.time); put("epoch", epochOfSat(hdUrl))
                        }
                    }
                }
            }
            pruneAndSave(ctx, hdIdx, "sathd", hdExisting.values.sortedByDescending { it.optLong("epoch") })
        }
    }

    private suspend fun cacheXmRadarFrames(ctx: Context, list: List<XmRadarFrame>) {
        val idx = mediaIndex(ctx)
        val existing = LinkedHashMap<String, JSONObject>()
        idx.optJSONArray("xmradar")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { existing[it.optString("url")] = it }
        }
        list.chunked(8).forEach { chunk ->
            coroutineScope {
                chunk.map { f ->
                    async(Dispatchers.IO) {
                        val b = fetchBytes(f.url, persistImg = false) ?: return@async
                        runCatching { mediaFile(f.url)?.writeBytes(b) }
                        val ep = if (f.epoch > 100_000_000_000L) f.epoch / 1000 else f.epoch
                        existing[f.url] = JSONObject().apply {
                            put("url", f.url); put("epoch", ep)
                            put("minLat", f.minLat); put("minLon", f.minLon)
                            put("maxLat", f.maxLat); put("maxLon", f.maxLon)
                            put("time", SimpleDateFormat("MM/dd HH:mm", Locale.CHINA).format(Date(ep * 1000)))
                        }
                    }
                }.awaitAll()
            }
        }
        pruneAndSave(ctx, idx, "xmradar", existing.values.sortedByDescending { it.optLong("epoch") })
    }

    /** 把帧文件名里的 UTC 时间转成北京时间显示标签（MM/dd HH:mm）。 */
    fun frameTimeLabel(url: String): String {
        val ep = epochOfSat(url)
        if (ep <= 0L) return ""
        val fmt = SimpleDateFormat("MM/dd HH:mm", Locale.CHINA).apply { timeZone = TimeZone.getTimeZone("Asia/Shanghai") }
        return fmt.format(Date(ep * 1000))
    }

    /** 国家气象网雷达拼图帧的观测时间（秒）。 */
    fun nmcRadarEpoch(url: String): Long = epochOfSat(url)

    /** 国家气象网雷达帧时间（秒）：优先 data-time（MM/dd HH:mm，北京时间），否则用文件名。 */
    fun nmcRadarEpochOf(f: RadarFrame): Long {
        val m = Regex("(\\d{1,2})/(\\d{1,2})\\s+(\\d{1,2}):(\\d{2})").find(f.time.trim())
        if (m != null) {
            val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai"))
            cal.set(cal.get(java.util.Calendar.YEAR), m.groupValues[1].toInt() - 1, m.groupValues[2].toInt(),
                m.groupValues[3].toInt(), m.groupValues[4].toInt(), 0)
            cal.set(java.util.Calendar.MILLISECOND, 0)
            return cal.timeInMillis / 1000
        }
        return nmcRadarEpoch(f.url)
    }

    /** 雷达小图 PNG 体积大，落盘前转 WebP 保留透明通道；压缩失败或更大时保留原图。 */
    private fun compressRadarBytes(bytes: ByteArray): ByteArray {
        return try {
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return bytes
            val out = ByteArrayOutputStream()
            val ok = if (Build.VERSION.SDK_INT >= 30) {
                bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, 70, out)
            } else {
                @Suppress("DEPRECATION")
                bmp.compress(Bitmap.CompressFormat.WEBP, 70, out)
            }
            bmp.recycle()
            val c = out.toByteArray()
            if (ok && c.isNotEmpty() && c.size < bytes.size) c else bytes
        } catch (e: Exception) { bytes }
    }

    /** 启动后把旧版未压缩的雷达缓存重新压一遍，降低已有缓存占用。 */
    private fun recompressRadarCache(ctx: Context) {
        val idx = mediaIndex(ctx)
        val arr = idx.optJSONArray("nmcradar") ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val u = o.optString("url"); if (u.isBlank()) continue
            val f = mediaFile(u) ?: continue
            if (!f.exists() || f.length() < 120_000L) continue
            runCatching {
                val b = f.readBytes()
                val c = compressRadarBytes(b)
                if (c.size < b.size) f.writeBytes(c)
            }
        }
    }

    private suspend fun cacheNmcRadarFrames(ctx: Context, list: List<RadarFrame>, force: Boolean = false) = radarCacheMutex.withLock {
        if (radarCacheOn(ctx)) {
        val idx = mediaIndex(ctx)
        val existing = LinkedHashMap<String, JSONObject>()
        idx.optJSONArray("nmcradar")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { existing[it.optString("url")] = it }
        }
        // 缓存最近 24 小时全部雷达帧（6 分钟一帧，共 240 帧）；用 small 图并压缩为 WebP，控制体积。
        val pending = ArrayDeque(list.distinctBy { it.url }.map { it to cleanUrl(it.url.replace("/medium/", "/small/")) })
        repeat(2) {
            val retry = ArrayList<Pair<RadarFrame, String>>()
            while (pending.isNotEmpty()) {
                if (!kotlinx.coroutines.currentCoroutineContext().isActive) { pruneAndSave(ctx, idx, "nmcradar", existing.values.sortedByDescending { it.optLong("epoch") }); return@withLock }
                val chunk = ArrayList<Pair<RadarFrame, String>>()
                while (chunk.size < 16 && pending.isNotEmpty()) chunk.add(pending.removeFirst())
                coroutineScope {
                    chunk.map { (f, smallUrl) ->
                        async(Dispatchers.IO) {
                            if (mediaFile(smallUrl)?.let { it.exists() && it.length() > 0 } != true) {
                                val b = fetchBytes(smallUrl, persistImg = false)
                                if (b == null) { synchronized(retry) { retry.add(f to smallUrl) }; return@async }
                                runCatching { mediaFile(smallUrl)?.writeBytes(compressRadarBytes(b)) }
                            }
                            runCatching { imgFile(smallUrl)?.delete() }
                            val ep = nmcRadarEpochOf(f)
                            synchronized(existing) {
                                existing[smallUrl] = JSONObject().apply {
                                    put("url", smallUrl); put("time", f.time); put("epoch", ep)
                                }
                            }
                        }
                    }.awaitAll()
                }
                // 每 8 张落一次盘：中途离开页面或被杀掉也能留下已经下好的帧
                pruneAndSave(ctx, idx, "nmcradar", existing.values.sortedByDescending { it.optLong("epoch") })
            }
            pending.addAll(retry)
        }
        pruneAndSave(ctx, idx, "nmcradar", existing.values.sortedByDescending { it.optLong("epoch") })
        }
        // 超清雷达图：去 /small/ 或 /medium/ 取 NMC 原图，单独存 nmcradarhd 索引。
        if (radarHdCacheOn(ctx)) {
            val hdIdx = mediaIndex(ctx)
            val hdExisting = LinkedHashMap<String, JSONObject>()
            hdIdx.optJSONArray("nmcradarhd")?.let { arr ->
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { hdExisting[it.optString("url")] = it }
            }
            val hdList = list.distinctBy { it.url }.take(96)
            hdList.forEach { f ->
                val hdUrl = cleanUrl(f.url.replace("/small/", "/").replace("/medium/", "/"))
                if (mediaFile(hdUrl)?.let { it.exists() && it.length() > 0 } == true) {
                    synchronized(hdExisting) {
                        if (!hdExisting.containsKey(hdUrl)) hdExisting[hdUrl] = JSONObject().apply {
                            put("url", hdUrl); put("time", f.time); put("epoch", nmcRadarEpochOf(f))
                        }
                    }
                    return@forEach
                }
                val b = fetchBytes(hdUrl, persistImg = false)
                if (b != null) {
                    runCatching { mediaFile(hdUrl)?.writeBytes(b) }
                    runCatching { imgFile(hdUrl)?.delete() }
                    synchronized(hdExisting) {
                        hdExisting[hdUrl] = JSONObject().apply {
                            put("url", hdUrl); put("time", f.time); put("epoch", nmcRadarEpochOf(f))
                        }
                    }
                }
            }
            pruneAndSave(ctx, hdIdx, "nmcradarhd", hdExisting.values.sortedByDescending { it.optLong("epoch") })
        }
    }

    private val radarCacheMutex = Mutex()
    @Volatile private var radarCacheJob: Job? = null
    @Volatile private var radarPageActive: Boolean = false

    /** 只有雷达页在前台时才后台缓存雷达帧，离开页面立刻停。 */
    fun setRadarPageActive(active: Boolean) {
        // 雷达缓存现在在后台持续进行，离开雷达页不再取消任务
        radarPageActive = active
    }
    fun isRadarPageActive(): Boolean = radarPageActive

    /** 雷达页打开时交给后台协程写入多天缓存；同一时间只跑一轮。 */
    fun scheduleRadarCache(ctx: Context, list: List<RadarFrame>) {
        if (list.isEmpty() || (!radarCacheOn(ctx) && !radarHdCacheOn(ctx))) return
        if (radarCacheJob?.isActive == true) return
        radarCacheJob = bgScope.launch { runCatching { cacheNmcRadarFrames(ctx, list) } }
    }

    /** 已缓存的国家气象网雷达帧（按时间升序）。 */
    fun mediaNmcRadarFrames(ctx: Context): List<RadarFrame> {
        val idx = mediaIndex(ctx)
        val out = ArrayList<RadarFrame>()
        idx.optJSONArray("nmcradar")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url"); if (url.isBlank()) continue
                val small = preferHdRadarUrl(url.replace("/medium/", "/small/"))
                out.add(RadarFrame(small, o.optString("time").ifBlank { frameTimeLabel(small) }))
            }
        }
        // 索引里残留但文件已被清掉的帧不放进时间轴，避免翻到它时又要重新下载。
        return out.filter { mediaFile(it.url)?.let { f -> f.exists() && f.length() > 0 } == true }
            .sortedBy { nmcRadarEpochOf(it) }
    }

    private val mediaRefreshMutex = Mutex()

    /** 刷新云图/雷达帧列表并写入多天缓存；刷新按钮与后台定时任务共用，串行执行。 */
    suspend fun refreshMediaFrames(ctx: Context) = withContext(Dispatchers.IO) {
        mediaRefreshMutex.withLock {
            runCatching {
                val sat = fetchSatelliteFrames(force = true)
                if (sat.isNotEmpty() && (satCacheOn(ctx) || satHdCacheOn(ctx))) cacheSatFrames(ctx, sat.distinctBy { it.url })
            }
            runCatching {
                val nr = fetchRadarFrames(force = true)
                if (nr.isNotEmpty() && (radarCacheOn(ctx) || radarHdCacheOn(ctx))) cacheNmcRadarFrames(ctx, nr.distinctBy { it.url }, force = true)
            }
            runCatching {
                val tc = fetchTempCharts(force = true)
                if (tc.isNotEmpty() && tempCacheOn(ctx)) cacheTempCharts(ctx, tc)
            }
            withContext(Dispatchers.Main) { frameVersion++ }
        }
    }

    /** 已缓存的历史云图帧（按时间升序）。 */
    fun mediaSatFrames(ctx: Context): List<RadarFrame> {
        val idx = mediaIndex(ctx)
        val out = ArrayList<RadarFrame>()
        idx.optJSONArray("sat")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val raw = o.optString("url"); if (raw.isBlank()) continue
                val url = preferHdSatUrl(raw)
                out.add(RadarFrame(url, frameTimeLabel(url).ifBlank { o.optString("time") }))
            }
        }
        return out.sortedBy { epochOfSat(it.url) }
    }

    /** 开启超清云图缓存且高清文件已落盘时优先返回超清 URL。 */
    fun preferHdSatUrl(url: String): String {
        val ctx = appContext ?: return url
        if (!satHdCacheOn(ctx)) return url
        val hd = cleanUrl(url.replace("/medium/", "/"))
        return if (hd != url && mediaFile(hd)?.let { it.exists() && it.length() > 0 } == true) hd else url
    }

    /** 开启超清雷达图缓存且高清文件已落盘时优先返回超清 URL。 */
    fun preferHdRadarUrl(url: String): String {
        val ctx = appContext ?: return url
        if (!radarHdCacheOn(ctx)) return url
        val hd = cleanUrl(url.replace("/small/", "/").replace("/medium/", "/"))
        return if (hd != url && mediaFile(hd)?.let { it.exists() && it.length() > 0 } == true) hd else url
    }

    /** 已缓存的历史雷达帧（按时间升序）。 */
    fun mediaXmRadarFrames(ctx: Context): List<XmRadarFrame> {
        val idx = mediaIndex(ctx)
        val out = ArrayList<XmRadarFrame>()
        idx.optJSONArray("xmradar")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val url = o.optString("url"); if (url.isBlank()) continue
                out.add(XmRadarFrame(
                    url = url, epoch = o.optLong("epoch"),
                    minLat = o.optDouble("minLat", 0.0), minLon = o.optDouble("minLon", 0.0),
                    maxLat = o.optDouble("maxLat", 0.0), maxLon = o.optDouble("maxLon", 0.0),
                ))
            }
        }
        return out.sortedBy { it.epoch }
    }

    // ---------------------------------------------------------------- 台风

    /**
     * 台风网 list/view 接口的 status 只有 start/stop，没有"除名"字段。
     * 已除名的台风按 WMO/台风委员会决议名单（英文名）判定：内置名单是离线基线，
     * 运行时再抓 WMO 当前页自动补最新决议并缓存，失败则静默用基线。
     * 名单用归一化后的英文名（大写、去连字符/空格）匹配。
     */
    private val RETIRED_TYPHOON_NAMES: Set<String> = setOf(
        "HAIYAN", "MANGKHUT", "LEKIMA", "VONGFONG", "LINFA", "MOLAVE",
        "GONI", "VAMCO", "RAI", "DOKSURI", "SAOLA", "HAIKUI",
        "EWINIAR", "YAGI", "KRATHON", "TRAMI", "KONGREY", "TORAJI",
        "USAGI", "MANYI", "WIPHA", "COMAY", "MATMO", "MITAG",
        "RAGASA", "BUALOI", "KALMAEGI", "FUNGWONG",
    )

    /** 实际生效的除名名单：内置基线 + 本地缓存 + WMO 运行时抓取。 */
    @Volatile private var effectiveRetiredNames: Set<String> = RETIRED_TYPHOON_NAMES
    @Volatile private var wmoRetiredFetchedAt = 0L

    private fun normTyphoonName(name: String): String =
        name.trim().uppercase().replace("-", "").replace(" ", "")

    /** 台风状态中文：start=活跃；其余英文名在除名名单=已除名；否则=已停编。 */
    fun typhoonStatusLabel(status: String, name: String): String = when {
        status == "start" -> "活跃"
        normTyphoonName(name) in effectiveRetiredNames -> "已除名"
        else -> "已停编"
    }

    private const val WMO_RETIRED_FILE = "wmo_retired_names.json"
    private const val WMO_NAMES_URL =
        "https://wmo.int/content/tropical-cyclone-naming/western-north-pacific-and-south-china-sea-names"

    /** 从 WMO 决议正文抓 "retirement of the names A, B, C and D and requested ..." 里的名字。 */
    private fun parseWmoRetiredNames(html: String): Set<String> {
        val out = LinkedHashSet<String>()
        val sentence = Regex(
            """retirement\s+of\s+the\s+names\s+([A-Z][A-Z0-9,\-\s]+?)\s+and\s+(?:requested|the)""",
            RegexOption.IGNORE_CASE
        )
        val token = Regex("""[A-Z][A-Z\-]{1,}""")
        val stopWords = setOf("AND", "THE")
        for (m in sentence.findAll(html)) {
            val seg = m.groupValues[1]
            for (t in token.findAll(seg)) {
                val n = normTyphoonName(t.value)
                if (n.length >= 3 && n !in stopWords) out.add(n)
            }
        }
        return out
    }

    private fun loadWmoRetiredNames(ctx: Context): Set<String> {
        val f = File(ctx.filesDir, WMO_RETIRED_FILE)
        if (!f.exists()) return emptySet()
        val arr = try { JSONArray(f.readText()) } catch (e: Exception) { return emptySet() }
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i)
            if (s.isNotBlank()) out.add(normTyphoonName(s))
        }
        return out
    }

    private fun saveWmoRetiredNames(ctx: Context, names: Set<String>) {
        runCatching {
            val arr = JSONArray()
            names.sorted().forEach { arr.put(it) }
            File(ctx.filesDir, WMO_RETIRED_FILE).writeText(arr.toString())
        }
    }

    /** 运行时补全除名名单：本地缓存立即生效，网络抓取成功后合并更新缓存（24h 内不重复抓）。 */
    suspend fun ensureWmoRetiredNames(ctx: Context) = withContext(Dispatchers.IO) {
        val cached = loadWmoRetiredNames(ctx)
        if (cached.isNotEmpty()) effectiveRetiredNames = RETIRED_TYPHOON_NAMES + cached
        val now = System.currentTimeMillis()
        if (now - wmoRetiredFetchedAt < 24L * 60 * 60 * 1000) return@withContext
        val html = get(WMO_NAMES_URL, timeout = 12000) ?: return@withContext
        val fetched = parseWmoRetiredNames(html)
        // 只有真正抓到名字才更新时间戳，抓空/改版时下次启动仍会重试。
        if (fetched.isNotEmpty()) {
            wmoRetiredFetchedAt = now
            effectiveRetiredNames = RETIRED_TYPHOON_NAMES + cached + fetched
            saveWmoRetiredNames(ctx, effectiveRetiredNames)
        }
    }

    /** 台风列表项（按年份或实时列表返回，未取路径详情）。 */
    data class TyphoonSummary(
        val id: String,
        val name: String,
        val cnName: String,
        val status: String,
        val year: Int = 0,
        /** 编号，例如 2026-1（源数据里的 2601 之类，统一转成 年-序号）。 */
        val number: String? = null,
    )

    private fun parseTyphoonPoints(t: JSONArray): List<TyphoonPoint> {
        val pts = ArrayList<TyphoonPoint>()
        t.optJSONArray(8)?.let { pa ->
            for (k in 0 until pa.length()) {
                val p = pa.optJSONArray(k) ?: continue
                val circles = ArrayList<WindCircle>()
                p.optJSONArray(10)?.let { ca ->
                    for (c in 0 until ca.length()) {
                        val w = ca.optJSONArray(c) ?: continue
                        circles.add(
                            WindCircle(
                                levelTag = w.optString(0),
                                ne = w.optDouble(1, 0.0),
                                se = w.optDouble(2, 0.0),
                                sw = w.optDouble(3, 0.0),
                                nw = w.optDouble(4, 0.0),
                            )
                        )
                    }
                }
                pts.add(
                    TyphoonPoint(
                        time = p.optString(1),
                        lon = p.optDouble(4),
                        lat = p.optDouble(5),
                        wind = p.optDoubleOrNull(7),
                        pressure = p.optDoubleOrNull(6),
                        level = p.optString(3),
                        forecast = false,
                        timeMs = p.optLong(2, 0L),
                        circles = circles,
                        dir = p.optString(8).takeIf { it.isNotBlank() && it != "null" },
                        speed = p.optDoubleOrNull(9),
                    )
                )
                // 中央气象台预报点：只取最后一个实况点携带的预报表（与 NMC 原站一致）
                if (k == pa.length() - 1) p.optJSONObject(11)?.optJSONArray("BABJ")?.let { fa ->
                    for (q in 0 until fa.length()) {
                        val f = fa.optJSONArray(q) ?: continue
                        pts.add(
                            TyphoonPoint(
                                time = f.optString(1),
                                lon = f.optDouble(2),
                                lat = f.optDouble(3),
                                wind = f.optDoubleOrNull(5),
                                pressure = f.optDoubleOrNull(4),
                                level = f.optString(7),
                                forecast = true,
                                hours = f.optInt(0, 0),
                            )
                        )
                    }
                }
            }
        }
        return pts
    }

    private fun typhoonFromList(a: JSONArray, year: Int): TyphoonSummary? {
        val id = a.optString(0)
        val en = a.optString(1)
        var cn = a.optString(2)
        if (id.isBlank() || en == "nameless" || en == "(nameless)" || en == "null") return null
        if (cn == "null") cn = ""
        if (cn.isBlank() && en.isBlank()) return null
        // 老年份（2000 年前）接口只给英文名，中文名缺省时用英文名占位
        val display = cn.ifBlank { en.trim() }
        val status = a.optString(7).ifBlank { "stop" }
        val number = typhoonNumberFrom(a.optString(3), year) ?: typhoonNumberFrom(a.optString(4), year)
        return TyphoonSummary(id, en, display, status, year, number)
    }

    /** "2601" → "2026-1"，"8024" → "1980-24"，"0023" → "2000-23"；"1900" 是占位无编号。 */
    private fun typhoonNumberFrom(raw: String, year: Int): String? {
        val s = raw.trim()
        if (s.length != 4 || !s.all { it.isDigit() } || s == "1900") return null
        val seq = s.substring(2).toIntOrNull() ?: return null
        if (seq <= 0) return null
        return "$year-$seq"
    }

    /** 台风名录缓存（全部年份，只存名字/编号/状态），首次打开应用拉取一次。 */
    private const val TYPHOON_INDEX_FILE = "typhoon_index.json"
    @Volatile private var typhoonIndex: List<TyphoonSummary> = emptyList()

    fun typhoonIndexSnapshot(): List<TyphoonSummary> = typhoonIndex

    private fun loadTyphoonIndex(ctx: Context) {
        val f = File(ctx.filesDir, TYPHOON_INDEX_FILE)
        if (!f.exists()) return
        val arr = try { JSONArray(f.readText()) } catch (e: Exception) { return }
        val out = ArrayList<TyphoonSummary>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isBlank()) continue
            out.add(
                TyphoonSummary(
                    id = id,
                    name = o.optString("name"),
                    cnName = o.optString("cnName"),
                    status = o.optString("status").ifBlank { "stop" },
                    year = o.optInt("year"),
                    number = o.optString("number").takeIf { it.isNotBlank() && it != "null" },
                )
            )
        }
        if (out.isNotEmpty()) typhoonIndex = out
    }

    private fun saveTyphoonIndex(ctx: Context) {
        runCatching {
            val arr = JSONArray()
            for (t in typhoonIndex) {
                arr.put(JSONObject().apply {
                    put("id", t.id); put("name", t.name); put("cnName", t.cnName)
                    put("status", t.status); put("year", t.year)
                    put("number", t.number ?: JSONObject.NULL)
                })
            }
            File(ctx.filesDir, TYPHOON_INDEX_FILE).writeText(arr.toString())
        }
    }

    /** 首次打开应用时缓存全部年份（1949–今年）的台风名录；已缓存的年份不重复请求。 */
    suspend fun ensureTyphoonIndex(ctx: Context) = withContext(Dispatchers.IO) {
        // 除名名单自动补全（内置基线 + WMO 当前页抓取），失败静默用基线。
        runCatching { ensureWmoRetiredNames(ctx) }
        val thisYear = java.time.LocalDate.now().year
        if (typhoonIndex.isEmpty()) loadTyphoonIndex(ctx)
        val existing = typhoonIndex.map { it.year }.toHashSet()
        val missing = (1949..thisYear).filter { it !in existing }
        if (missing.isEmpty()) return@withContext
        val fetched = ArrayList<TyphoonSummary>()
        val perYear = coroutineScope {
            val sem = Semaphore(8)
            missing.map { y ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        runCatching { fetchTyphoonYear(y) }.getOrElse { emptyList() }
                    }
                }
            }.awaitAll()
        }
        perYear.forEach { fetched.addAll(it) }
        val okYears = missing.filter { y -> fetched.any { it.year == y } }.toSet()
        val merged = typhoonIndex.filter { it.year !in okYears } + fetched
        typhoonIndex = merged.sortedWith(typhoonSummaryDesc)
        saveTyphoonIndex(ctx)
    }

    /** 刷新时只刷新今年名录，替换缓存里今年的部分。 */
    suspend fun refreshTyphoonIndexThisYear(ctx: Context) = withContext(Dispatchers.IO) {
        val thisYear = java.time.LocalDate.now().year
        val list = runCatching { fetchTyphoonYear(thisYear) }.getOrElse { emptyList() }
        if (list.isEmpty()) return@withContext
        if (typhoonIndex.isEmpty()) loadTyphoonIndex(ctx)
        typhoonIndex = (typhoonIndex.filter { it.year != thisYear } + list).sortedWith(typhoonSummaryDesc)
        saveTyphoonIndex(ctx)
    }

    /** 按名字搜索历史全部台风（含今年），按年份倒序。 */
    fun searchTyphoons(q: String): List<TyphoonSummary> {
        val key = q.trim()
        if (key.isEmpty()) return emptyList()
        return typhoonIndex.filter {
            it.cnName.contains(key, ignoreCase = true) || it.name.contains(key, ignoreCase = true)
        }.sortedWith(typhoonSummaryDesc)
    }

    suspend fun refreshTyphoons() = withContext(Dispatchers.IO) {
        typhoonError = null
        val s = get("https://typhoon.nmc.cn/weatherservice/typhoon/jsons/list_default", "https://typhoon.nmc.cn/", 10000)
        val list = parseJsonp(s)
        val out = ArrayList<Typhoon>()
        val arr = list?.optJSONArray("typhoonList")
        val thisYear = java.time.LocalDate.now().year
        if (arr != null) {
            val items = (0 until arr.length()).mapNotNull { arr.optJSONArray(it) }
            // 台风网 list_default 的 status 只有 start/stop，只展示真正活跃的台风。
            val shown = items.filter { it.optString(7) == "start" }
            for (a in shown) {
                val status = a.optString(7).ifBlank { "stop" }
                val id = a.optString(0)
                if (id.isBlank() || id == "null") continue
                val cn = a.optString(2)
                val en = a.optString(1)
                if (en == "nameless" || en == "(nameless)") continue
                val v = parseJsonp(get("https://typhoon.nmc.cn/weatherservice/typhoon/jsons/view_$id", "https://typhoon.nmc.cn/", 10000))
                val t = v?.optJSONArray("typhoon") ?: continue
                out.add(
                    Typhoon(
                        id, en, cn, status, parseTyphoonPoints(t), thisYear,
                        typhoonNumberFrom(a.optString(3), thisYear) ?: typhoonNumberFrom(a.optString(4), thisYear),
                    )
                )
            }
        }
        typhoons = out
        appContext?.let { runCatching { refreshTyphoonIndexThisYear(it) } }
    }

    /** 某一年份（含今年）的全部命名台风，过滤无名扰动。 */
    suspend fun fetchTyphoonYear(year: Int): List<TyphoonSummary> = withContext(Dispatchers.IO) {
        val s = get("https://typhoon.nmc.cn/weatherservice/typhoon/jsons/list_$year", "https://typhoon.nmc.cn/", 10000)
        val arr = parseJsonp(s)?.optJSONArray("typhoonList")
        val out = ArrayList<TyphoonSummary>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val a = arr.optJSONArray(i) ?: continue
                typhoonFromList(a, year)?.let { out.add(it) }
            }
        }
        out.sortedWith(typhoonSummaryDesc)
    }

    /** 编号数值排序：按年份、序号倒序，避免字符串排序把 2026-9 排在 2026-32 前。 */
    private val typhoonSummaryDesc = compareByDescending<TyphoonSummary> { it.year }
        .thenByDescending { ty -> ty.number?.substringAfter('-')?.toIntOrNull() ?: -1 }
        .thenByDescending { it.id }

    /** 取单个台风的历史路径详情。 */
    suspend fun fetchTyphoon(sum: TyphoonSummary): Typhoon? = withContext(Dispatchers.IO) {
        val v = parseJsonp(get("https://typhoon.nmc.cn/weatherservice/typhoon/jsons/view_${sum.id}", "https://typhoon.nmc.cn/", 10000))
        val t = v?.optJSONArray("typhoon") ?: return@withContext null
        Typhoon(
            sum.id, sum.name, sum.cnName, sum.status, parseTyphoonPoints(t), sum.year, sum.number,
            retired = normTyphoonName(sum.name) in effectiveRetiredNames,
        )
    }

    /** 取某一年全部台风的路径详情（「所有」模式），过滤无名扰动、并发受限，可回报进度。 */
    suspend fun fetchTyphoonYearDetails(
        year: Int,
        onProgress: ((done: Int, total: Int) -> Unit)? = null,
    ): List<Typhoon> = withContext(Dispatchers.IO) {
        val sums = fetchTyphoonYear(year)
        val sem = Semaphore(6)
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        coroutineScope {
            sums.map { sum ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        val r = runCatching { fetchTyphoon(sum) }.getOrNull()
                        val d = done.incrementAndGet()
                        onProgress?.invoke(d, sums.size)
                        r
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    /** 台风路径点的时间串（yyyyMMddHHmm）→ 日期毫秒，用于按日对齐时间轴。 */
    private fun typhoonDayMs(t: String): Long? {
        val s = t.trim()
        if (s.length < 8) return null
        val y = s.substring(0, 4).toIntOrNull() ?: return null
        val m = s.substring(4, 6).toIntOrNull() ?: return null
        val d = s.substring(6, 8).toIntOrNull() ?: return null
        return try {
            java.time.LocalDate.of(y, m, d).toEpochDay() * 86_400_000L
        } catch (e: Exception) {
            null
        }
    }

    /** 取今年 1 月 1 日至今天的所有命名台风路径（用于按日期时间轴）。 */
    suspend fun fetchTyphoonsThisYearToDate(): List<Typhoon> = withContext(Dispatchers.IO) {
        val now = java.time.LocalDate.now()
        val startDay = java.time.LocalDate.of(now.year, 1, 1).toEpochDay() * 86_400_000L
        val endDay = now.toEpochDay() * 86_400_000L
        val sums = fetchTyphoonYear(now.year)
        val sem = Semaphore(6)
        coroutineScope {
            sums.map { sum ->
                async(Dispatchers.IO) {
                    sem.withPermit {
                        runCatching { fetchTyphoon(sum) }.getOrNull()
                            ?.let { ty ->
                                val pts = ty.points.filter { p ->
                                    val dm = typhoonDayMs(p.time) ?: return@filter false
                                    dm in startDay..endDay
                                }
                                if (pts.isEmpty()) null else ty.copy(points = pts)
                            }
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private fun parseJsonp(s: String?): JSONObject? {
        if (s == null) return null
        val i = s.indexOf('('); val j = s.lastIndexOf(')')
        if (i < 0 || j <= i) return null
        var inner = s.substring(i + 1, j).trim()
        while (inner.startsWith("(") && inner.endsWith(")")) inner = inner.substring(1, inner.length - 1).trim()
        return try { JSONObject(inner) } catch (e: Exception) { null }
    }

    // ---------------------------------------------------------------- 排行

    fun provinceTemp(): Map<String, Double> {
        val acc = HashMap<String, DoubleArray>() // sum, count
        for (c in counties) {
            val t = c.t ?: continue
            val a = acc.getOrPut(c.prov) { DoubleArray(2) }
            a[0] += t; a[1] += 1.0
        }
        return acc.mapValues { it.value[0] / it.value[1] }
    }

    /** 根据实况与未来逐 3 小时预报生成提示文案（对应截图里的“湿度较高…”“一小时后雨渐停”等）。 */
    fun tipsFor(c: County, hourly: List<HourPoint>): List<String> {
        val out = ArrayList<String>()
        val rh = c.rh
        if (rh != null) {
            when {
                rh >= 90 -> out.add("湿度很高（${rh}%），注意通风换气、保持室内干燥")
                rh >= 80 -> out.add("湿度较高（${rh}%），注意通风换气、保持室内干燥")
                rh <= 30 -> out.add("空气干燥（${rh}%），注意补水")
            }
        }
        val wetNow = (c.p ?: 0.0) > 0.0 || c.family == "rain" || c.family == "snow" || c.family == "sleet"
        val next = hourly.firstOrNull()
        if (wetNow && next != null) {
            val nf = familyOf(next.text)
            val dry = (next.rain ?: 0.0) <= 0.05 && (nf == "sun" || nf == "cloud" || nf == "overcast")
            if (dry) {
                val prefix = if (c.family == "snow") "三小时后雪渐停" else "三小时后雨渐停"
                out.add("$prefix（${next.time} 转${next.text}）")
            }
        }
        // 未来 9 小时内的转折
        val snowAt = hourly.take(3).firstOrNull { familyOf(it.text) == "snow" }
        if (snowAt != null && c.family != "snow") out.add("${snowAt.time} 起转雪")
        val sunAt = hourly.take(3).firstOrNull { familyOf(it.text) == "sun" }
        if (sunAt != null && c.family != "sun") out.add("${sunAt.time} 起转晴")
        val rainAt = hourly.take(2).firstOrNull { (it.rain ?: 0.0) > 0.05 || familyOf(it.text) == "rain" }
        if (rainAt != null && !wetNow) out.add("${rainAt.time} 前后有雨")
        val ws = c.ws
        if (ws != null && ws >= 30.0) out.add("风速较大（${fmt(ws)} km/h）")
        if (c.alarms.isNotEmpty()) out.add("当前有预警：" + c.alarms.joinToString("、") { it.kind + "预警" })
        if (out.isEmpty()) out.add("未来几小时天气平稳")
        return out
    }

    fun hottest(n: Int = 10): List<County> = counties.filter { it.t != null }.sortedByDescending { it.t }.take(n)
    fun coldest(n: Int = 10): List<County> = counties.filter { it.t != null }.sortedBy { it.t }.take(n)
    fun mostRain(n: Int = 10): List<County> = counties.filter { (it.p24 ?: 0.0) > 0.0 }.sortedByDescending { it.p24 }.take(n)
    fun mostWind(n: Int = 10): List<County> = counties.filter { it.ws != null }.sortedByDescending { it.ws }.take(n)
}

private fun JSONArray.optDoubleOrNull(i: Int): Double? =
    if (i < length() && !isNull(i)) optDouble(i) else null

private fun JSONObject.optDoubleOrNull(k: String): Double? =
    if (has(k) && !isNull(k)) optDouble(k) else null

private fun JSONObject.optIntOrNull(k: String): Int? =
    if (has(k) && !isNull(k)) optInt(k) else null
