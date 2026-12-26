package com.weather.atlas.data

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** 一条气象预警（来自中央气象台/中国天气网）。 */
data class Alarm(
    val title: String,
    val kind: String,      // 例如：暴雪橙色、道路结冰黄色
    val scope: String,     // 县 / 市 / 省
    val desc: String? = null,
)

/**
 * 一个县级行政区。
 * 静态字段来自 assets/counties.json；天气字段每次启动由实时接口填充，不再使用快照。
 */
data class County(
    val code: String,
    val name: String,
    val city: String,
    val prov: String,
    val lon: Double,
    val lat: Double,
    val areaId: String? = null,     // 中国天气网 AREAID
    val stationId: String? = null,  // 中央气象台站点号
    val t: Double? = null,          // 实况气温 °C
    val at: Double? = null,         // 体感 °C
    val rh: Int? = null,            // 相对湿度 %
    val ws: Double? = null,         // 风速 km/h
    val windDir: String? = null,
    val windScale: String? = null,
    val wText: String? = null,      // 天气现象文本，如 小雨 / 多云
    val lo: Double? = null,         // 今日最低
    val hi: Double? = null,         // 今日最高
    val pm: Double? = null,         // PM2.5 μg/m³
    val p: Double? = null,          // 当前降水 mm
    val p24: Double? = null,        // 24 小时降水 mm
    val cloud: Int? = null,         // 云量 %
    val pressure: Double? = null,   // 海平面气压 hPa
    val vis: Double? = null,        // 能见度 km
    val uv: Double? = null,         // 紫外线指数
    val gust: Double? = null,       // 阵风 km/h
    val dew: Double? = null,        // 露点 °C
    val alarms: List<Alarm> = emptyList(),
    val source: String? = null,     // sk / cma
    val updated: String? = null,    // 数据时间 HH:mm
) {
    val weatherText: String get() = wText?.takeIf { it.isNotBlank() } ?: "未知"
    val tempText: String get() = if (t == null) "--" else "${fmt(t)}°"
    val family: String get() = familyOf(wText)
    val hasLive: Boolean get() = t != null
}

/** 用户保存的一个地点：可以是区县、整市或整省。 */
data class SavedPlace(
    val id: String,
    val name: String,
    val prov: String,
    val city: String = "",
    val code: String? = null,   // 区县 code；整市/整省时为 null
    val lon: Double = 0.0,
    val lat: Double = 0.0,
    val street: String = "",    // GPS 逆地理出的街道/道路名，如「豪美路」
    val gpsPrecise: Boolean = false, // 保存的是 GPS 精确定位（街道+精确坐标），否则是手动选择的区县中心
) {
    val isProvince: Boolean get() = id.startsWith("P:")
    val isCity: Boolean get() = id.startsWith("C:")
    val isCounty: Boolean get() = code != null
}

/** IP 定位结果（可能只到省/市）。 */
data class IpLocation(
    val country: String,
    val prov: String,
    val city: String,
    val lat: Double,
    val lon: Double,
)

/** 小米天气网关返回的整合天气数据。 */
data class XmWeather(
    val temp: Double? = null,
    val feel: Double? = null,
    val humidity: Int? = null,
    val weather: Int? = null,
    val weatherText: String? = null,
    val windSpeed: Double? = null,
    val windDir: String? = null,
    val pressure: Double? = null,
    val uv: Int? = null,
    val pm25: Double? = null,
    val aqi: Int? = null,
    val pubTime: String? = null,
    val hourly: List<XmHour> = emptyList(),
    val visibility: Double? = null,
    val daily: List<XmDay> = emptyList(),
    /** 日出/日落 HH:mm，来自 weather/all 的 forecastDaily.sunRiseSet.value[0].from / .to（字符串自带 offset）。 */
    val sunrise: String? = null,
    val sunset: String? = null,
    val alerts: List<Alarm> = emptyList(),
    val indices: List<LifeIndex> = emptyList(),
    val typhoon: Boolean = false,
)

data class XmHour(val time: String, val temp: Double?, val code: Int?, val pop: Int?, val wind: Double?)

/** 小米分钟级降水（2 小时，逐分钟）。 */
data class MinuteRain(
    val description: String = "",
    val headDescription: String = "",
    val shortDescription: String = "",
    val subtitle: String = "",
    /** 服务端成品主文案（"13公里外正在下雨" / "2小时内无降雨"），原样显示，客户端不算距离。 */
    val probabilityDescV2: String = "",
    /** 服务端成品副文案（"放心出行吧" 等），原样显示。 */
    val subAdvise: String = "",
    val kmNum: Int? = null,
    /** 逐分钟降水强度（mm/min，浮点；小米下发 0.03542 这类小数）。 */
    val values: List<Double> = emptyList(),
    val probability: List<Double> = emptyList(),
    val isRainOrSnow: Int = 0,
    val headIconType: String = "",
    val pubTime: String? = null,
    val isShow: Boolean? = null,
)

/** 小米雷达回波帧（transparent PNG + 经纬度范围）。 */
data class XmRadarFrame(
    val url: String,
    val epoch: Long,
    val minLat: Double,
    val minLon: Double,
    val maxLat: Double,
    val maxLon: Double,
)

data class XmDay(val date: String, val high: Double?, val low: Double?, val codeDay: Int?, val codeNight: Int?, val pop: Int?, val aqi: Int? = null)

/** 合法的气象数值：过滤 9999、-9999 等缺测值。 */
fun validTemp(v: Double?): Double? = v?.takeIf { it > -90.0 && it < 70.0 && it != 9999.0 && it != -9999.0 }
fun validPct(v: Double?): Int? = v?.takeIf { it >= 0.0 && it <= 100.0 && it != 9999.0 }?.toInt()
fun validWind(v: Double?): Double? = v?.takeIf { it >= 0.0 && it < 300.0 && it != 9999.0 }
fun validPm(v: Double?): Double? = v?.takeIf { it >= 0.0 && it < 3000.0 && it != 9999.0 }
fun validPressure(v: Double?): Double? = v?.takeIf { it > 400.0 && it < 1200.0 && it != 9999.0 }
fun validRain(v: Double?): Double? = v?.takeIf { it >= 0.0 && it < 2000.0 && it != 9999.0 }

fun windDirText(deg: Double?): String? {
    if (deg == null || deg == 9999.0) return null
    val dirs = listOf("北风", "东北风", "东风", "东南风", "南风", "西南风", "西风", "西北风")
    val i = (((deg % 360 + 360) % 360 + 22.5) / 45).toInt() % 8
    return dirs[i]
}

/** 天气现象编码（小米 / 中国天气网通用）→ 中文。 */
fun weatherCodeText(code: Int?): String {
    if (code == null) return "未知"
    return when (code) {
        0 -> "晴"; 1 -> "多云"; 2 -> "阴"; 3 -> "阵雨"; 4 -> "雷阵雨"; 5 -> "雷阵雨伴有冰雹"
        6 -> "雨夹雪"; 7 -> "小雨"; 8 -> "中雨"; 9 -> "大雨"; 10 -> "暴雨"; 11 -> "大暴雨"
        12 -> "特大暴雨"; 13 -> "阵雪"; 14 -> "小雪"; 15 -> "中雪"; 16 -> "大雪"; 17 -> "暴雪"
        18 -> "雾"; 19 -> "冻雨"; 20 -> "沙尘暴"; 21 -> "小到中雨"; 22 -> "中到大雨"
        23 -> "大到暴雨"; 24 -> "暴雨到大暴雨"; 25 -> "大暴雨到特大暴雨"; 26 -> "小到中雪"
        27 -> "中到大雪"; 28 -> "大到暴雪"; 29 -> "浮尘"; 30 -> "扬沙"; 31 -> "强沙尘暴"
        53 -> "霾"; else -> "未知"
    }
}

fun fmt(v: Double): String {
    val r = Math.round(v * 10.0) / 10.0
    return if (r == Math.floor(r)) r.toInt().toString() else r.toString()
}

private fun round1(v: Double): Double = Math.round(v * 10.0) / 10.0

/** 天气大类，按中文天气现象文本判断。 */
fun familyOf(text: String?): String {
    val s = text ?: return "unknown"
    if (s.isBlank() || s == "--") return "unknown"
    return when {
        s.contains("雨夹雪") || s.contains("雨雪") -> "sleet"
        s.contains("雪") -> "snow"
        s.contains("雨") || s.contains("雷") || s.contains("冰雹") -> "rain"
        s.contains("雾") || s.contains("霾") || s.contains("沙") || s.contains("尘") -> "fog"
        s.contains("阴") -> "overcast"
        s.contains("云") -> "cloud"
        s.contains("晴") -> "sun"
        else -> "other"
    }
}

fun familyLabel(f: String): String = when (f) {
    "sun" -> "晴"
    "cloud" -> "多云"
    "overcast" -> "阴"
    "fog" -> "雾/霾"
    "rain" -> "雨"
    "snow" -> "雪"
    "sleet" -> "雨夹雪"
    else -> "不限"
}

val familyOptions: List<Pair<String?, String>> = listOf(
    null to "不限",
    "sun" to "晴",
    "cloud" to "多云",
    "overcast" to "阴",
    "rain" to "雨",
    "snow" to "雪",
    "sleet" to "雨夹雪",
    "fog" to "雾/霾",
)

/**
 * 体感温度估算（中央气象台实况会给出官方体感，用于精排时覆盖这里的估算）：
 * 低温有风用 Wind Chill，高温用 Heat Index，其余取气温。
 */
fun apparentTemp(t: Double?, rh: Int?, wsKmh: Double?): Double? {
    if (t == null) return null
    val wind = wsKmh ?: 0.0
    if (t <= 10.0 && wind >= 4.8) {
        val v = wind.pow(0.16)
        return round1(13.12 + 0.6215 * t - 11.37 * v + 0.3965 * t * v)
    }
    if (t >= 27.0) {
        val r = (rh ?: 50).toDouble()
        val hi = -8.78469475556 + 1.61139411 * t + 2.33854883889 * r - 0.14611605 * t * r -
                0.012308094 * t * t - 0.0164248277778 * r * r + 0.002211732 * t * t * r +
                0.00072546 * t * r * r - 0.000003582 * t * t * r * r
        return round1(hi)
    }
    return round1(t)
}

/** 用户在截图里读到的字段。null 表示不参与匹配。 */
data class MatchQuery(
    val t: Double? = null,
    val at: Double? = null,
    val pm: Double? = null,
    val lo: Double? = null,
    val hi: Double? = null,
    val family: String? = null,
    val humid: Boolean = false,     // 截图有“湿度较高”提示
    val hint: String? = null,       // rain_stop / turn_sunny / turn_snow / rain_next / wind
    val alarm: String? = null,      // 例如 暴雪橙色、台风红色
    val prov: String? = null,       // 先选省再匹配（null = 全国）
) {
    fun isEmpty(): Boolean =
        t == null && at == null && pm == null && lo == null && hi == null &&
                family == null && !humid && hint == null && alarm == null &&
                prov.isNullOrBlank()
}

data class MatchResult(
    val county: County,
    val score: Double,      // 0..100
    val reasons: List<String>,
    val flags: List<String>,
)

val hintOptions: List<Pair<String, String>> = listOf(
    "rain_stop" to "一小时后雨渐停",
    "rain_next" to "未来有雨",
    "turn_snow" to "未来转雪",
    "turn_sunny" to "未来转晴",
    "wind" to "风比较大",
)

fun hintLabel(hint: String): String =
    hintOptions.firstOrNull { it.first == hint }?.second ?: hint

object Matcher {

    /** 实况类打分条件（省份只是筛选范围，不算打分条件）。 */
    fun hasLiveCriteria(q: MatchQuery): Boolean =
        q.t != null || q.at != null || q.pm != null || q.lo != null || q.hi != null ||
                q.family != null || q.humid || q.hint == "wind" || !q.alarm.isNullOrBlank()

    /** 是否填了任何条件（含预报提示）。没填时调用方已提示“请至少填一个条件”。 */
    fun hasCriteria(q: MatchQuery): Boolean =
        hasLiveCriteria(q) || !q.hint.isNullOrBlank()

    fun score(c: County, q: MatchQuery): MatchResult {
        // 纯预报提示（无实况条件）时不靠实况打分，统一给中间分，由 rankWithHints 用真实预报判定。
        if (!hasLiveCriteria(q) && !q.hint.isNullOrBlank()) {
            return MatchResult(c, 50.0, emptyList(), emptyList())
        }
        // 没有任何打分条件时不生成“区域特征”补位结果（旧逻辑按稳定伪随机凑满 50 条，
        // 北京区县排在前面，看起来就是用北京补位）；返回 0 分空依据，调用方直接过滤掉。
        if (!hasCriteria(q)) {
            return MatchResult(c, 0.0, emptyList(), emptyList())
        }

        var s = 100.0
        val reasons = ArrayList<String>()
        val flags = ArrayList<String>()

        // 各平台观测时次/站点不同，同一地点差 1~3°C 很常见，扣分放宽、只拉相对差距，避免一刀切淘汰。
        // 实况气温：差 1°C 扣 8
        q.t?.let { qt ->
            val ct = c.t
            if (ct == null) { s -= 12; flags.add("缺气温") }
            else {
                val d = abs(ct - qt)
                s -= d * 8.0
                reasons.add("气温 ${fmt(ct)}° (Δ${fmt(d)})")
            }
        }
        // 体感：差 1°C 扣 6
        q.at?.let { qa ->
            val ca = c.at
            if (ca == null) { s -= 8; flags.add("缺体感") }
            else {
                val d = abs(ca - qa)
                s -= d * 6.0
                reasons.add("体感 ${fmt(ca)}° (Δ${fmt(d)})")
            }
        }
        // PM2.5：差 1 扣 0.8，上限 20（PM2.5 波动大，容差更宽）
        q.pm?.let { qp ->
            val cp = c.pm
            if (cp == null) { s -= 5; flags.add("缺PM2.5") }
            else {
                val d = abs(cp - qp)
                s -= min(d * 0.8, 20.0)
                reasons.add("PM2.5 ${fmt(cp)} (Δ${fmt(d)})")
            }
        }
        // 天气大类：不符扣 16（边界现象易误判，不再重罚）
        q.family?.let { qf ->
            val cf = c.family
            if (cf != qf) { s -= 16.0; flags.add("天气不符") }
            else reasons.add("天气 ${c.weatherText}")
        }
        // 今日区间：每差 1°C 扣 3
        q.lo?.let { ql ->
            val cl = c.lo
            if (cl == null) { s -= 3; flags.add("缺最低温") }
            else {
                val d = abs(cl - ql); s -= d * 3.0
                reasons.add("最低 ${fmt(cl)}° (Δ${fmt(d)})")
            }
        }
        q.hi?.let { qh ->
            val ch = c.hi
            if (ch == null) { s -= 3; flags.add("缺最高温") }
            else {
                val d = abs(ch - qh); s -= d * 3.0
                reasons.add("最高 ${fmt(ch)}° (Δ${fmt(d)})")
            }
        }
        // 湿度较高
        if (q.humid) {
            val rh = c.rh
            when {
                rh == null -> s -= 6
                rh >= 85 -> { s += 4; reasons.add("湿度 ${rh}%") }
                rh >= 75 -> s -= 2
                else -> s -= 10
            }
        }
        // 风比较大：≥20 km/h 算大风
        if (q.hint == "wind") {
            val ws = c.ws
            when {
                ws == null -> s -= 4
                ws >= 20.0 -> { s += 6; reasons.add("风速 ${fmt(ws)} km/h") }
                else -> s -= 8
            }
        }
        // 预警
        q.alarm?.let { want ->
            val hit = c.alarms.any { it.kind == want }
            if (hit) { s += 20; reasons.add("预警 $want") } else { s -= 50; flags.add("无该预警") }
        }

        val finalScore = max(0.0, min(100.0, s))
        return MatchResult(c, finalScore, reasons, flags)
    }
}
