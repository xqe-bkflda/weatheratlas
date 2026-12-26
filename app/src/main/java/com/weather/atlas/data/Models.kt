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
    val aqi: Int? = null,           // AQI 指数（0~500）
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

/** AQI → 中国空气质量等级（优/良/轻度污染/中度污染/重度污染/严重污染）。 */
fun aqiLevelName(aqi: Int?): String? = when {
    aqi == null || aqi < 0 || aqi > 500 -> null
    aqi <= 50 -> "优"
    aqi <= 100 -> "良"
    aqi <= 150 -> "轻度污染"
    aqi <= 200 -> "中度污染"
    aqi <= 300 -> "重度污染"
    else -> "严重污染"
}

/** 空气质量等级中文列表（用于定位页选择）。 */
val airLevelOptions: List<String> = listOf("优", "良", "轻度污染", "中度污染", "重度污染", "严重污染")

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
    val aqi: Double? = null,
    val lo: Double? = null,
    val hi: Double? = null,
    val family: String? = null,
    val humid: Boolean = false,     // 截图有“湿度较高”提示
    val hint: String? = null,       // rain_stop / turn_sunny / turn_snow / rain_next / wind
    val alarm: String? = null,      // 例如 暴雪橙色、台风红色
    val prov: String? = null,       // 先选省再匹配（null = 全国）
    val uv: Double? = null,         // 紫外线指数
    val vis: Double? = null,        // 能见度 km
    val air: String? = null,        // 空气质量等级：优/良/轻度污染/中度污染/重度污染/严重污染
) {
    fun isEmpty(): Boolean =
        t == null && at == null && pm == null && aqi == null && lo == null && hi == null &&
                family == null && !humid && hint == null && alarm == null &&
                uv == null && vis == null && air.isNullOrBlank() &&
                prov.isNullOrBlank()
}

data class MatchResult(
    val county: County,
    val score: Double,      // 0..100 加权相似度百分比
    val reasons: List<String>,
    val flags: List<String>,
    val coverage: Double = 0.0,      // 实际参与评分的权重占比（0..1）
    val matchedCount: Int = 0,       // 吻合字段数（差值在满分容差内）
    val judgedCount: Int = 0,        // 有本地数据可比的字段数
    val missingFields: List<String> = emptyList(), // 截图填了但该县缺失数据的字段
    val mismatchFields: List<String> = emptyList(), // 偏差明显的字段名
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

    /** 实况类条件（省份只是过滤范围，不计入相似度）。 */
    fun hasLiveCriteria(q: MatchQuery): Boolean =
        q.t != null || q.at != null || q.pm != null || q.aqi != null || q.lo != null || q.hi != null ||
                q.family != null || q.humid || q.hint == "wind" || !q.alarm.isNullOrBlank() ||
                q.uv != null || q.vis != null || !q.air.isNullOrBlank()

    fun hasCriteria(q: MatchQuery): Boolean =
        hasLiveCriteria(q) || !q.hint.isNullOrBlank()

    /** 子项得分 → 中文档位文案，给人看得懂的解释而不是黑盒扣分。 */
    fun simLevel(sim: Double): String = when {
        sim >= 0.9 -> "几乎一致"
        sim >= 0.7 -> "很接近"
        sim >= 0.45 -> "接近"
        sim >= 0.25 -> "有偏差"
        else -> "偏差明显"
    }

    /**
     * 单指标相似度曲线：梯形衰减。
     * 在 tol（容差）以内 = 1.0；从 tol 到 maxD（最大容忍差）线性衰减到 0；超过 maxD 得 0。
     */
    fun simLinear(d: Double, tol: Double, maxD: Double): Double {
        if (d <= tol) return 1.0
        if (d >= maxD) return 0.0
        return 1.0 - (d - tol) / (maxD - tol)
    }

    /** 温差专用：小容差 + 平缓衰减（平台/时次差 1~2°C 很正常）。 */
    fun simTemp(d: Double, tol: Double = 1.5, maxD: Double = 14.0): Double = simLinear(d, tol, maxD)

    /**
     * 温度匹配（兼容手机天气「向下取整、不显示小数点」的显示规则）：
     * 若用户填的是整数 qt（例如 6），对应实际温度区间 [qt, qt+1.0)（如 6.0~6.99 显示都是 6°；
     * 负数同样向下取整：-3.2° 显示为 -4°，属于 [-4, -3)）。
     * 本地温度落在该区间内距离为 0；若填的是带小数点的值，则按精确值比较。
     */
    fun floorDist(ct: Double, qt: Double): Double {
        val isInt = abs(qt - kotlin.math.floor(qt)) < 1e-6
        if (!isInt) return abs(ct - qt)
        val lo = kotlin.math.floor(qt)
        return max(0.0, max(lo - ct, ct - (lo + 1.0)))
    }

    fun floorSim(ct: Double, qt: Double): Double = simLinear(floorDist(ct, qt), 0.6, 11.0)

    /** 天气大类接近度：晴/多云/阴同属天空状况，雨/雪/雨夹雪互有交叉，雾/霾自成一类。 */
    fun familyAffinity(a: String, b: String): Double {
        if (a == b) return 1.0
        val sunCloud = setOf("sun", "cloud", "overcast")
        if (a in sunCloud && b in sunCloud) {
            return if ((a == "sun" || b == "sun") && (a == "overcast" || b == "overcast")) 0.25 else 0.6
        }
        if (setOf(a, b) == setOf("rain", "sleet")) return 0.45
        if (setOf(a, b) == setOf("snow", "sleet")) return 0.55
        if (setOf(a, b) == setOf("rain", "snow")) return 0.15
        if ("fog" in setOf(a, b)) return 0.08
        return 0.15
    }

    /** 预警相似度：种类、颜色分级判，不再“无预警一刀切扣 50”。 */
    private val alarmNames = listOf(
        "雷雨大风", "沙尘暴", "道路结冰", "道路积雪", "地质灾害气象风险", "山洪灾害",
        "中小河流洪水", "森林火险", "草原火险", "重污染天气", "海上大风",
        "台风", "暴雨", "暴雪", "寒潮", "大风", "大雾", "雷电", "高温",
        "霜冻", "冰雹", "干旱", "霾", "低温", "冰冻", "寒冷", "强对流", "雷暴",
    )
    private val colorOrder = listOf("白色", "蓝色", "黄色", "橙色", "红色")

    private fun parseAlarm(s: String): Pair<String, Int> {
        val name = alarmNames.firstOrNull { s.contains(it) } ?: s.take(6)
        val lv = colorOrder.indexOfFirst { s.contains(it) }.takeIf { it >= 0 } ?: -1
        return name to lv
    }

    /** 预警匹配：未发布预警只降一部分权重（预警时效性强），返回 Pair<相似度0..1, 说明文字>。 */
    fun alarmSim(qa: String, alarms: List<Alarm>): Pair<Double, String> {
        val (wantName, wantLv) = parseAlarm(qa)
        val sameKind = alarms.filter { parseAlarm(it.kind).first == wantName || parseAlarm(it.title).first == wantName }
        if (sameKind.isEmpty()) {
            // 预警发布有地域单元差异（省/市/县），没查到不等于一定没有，给 0.15 基础分而非 0
            return 0.15 to "未查到${wantName}预警（预警可能发布在市/省一级）"
        }
        if (wantLv < 0) return 1.0 to "预警吻合（${sameKind.first().kind}）"
        // 颜色等级差：同级 1.0，差一级 0.7，差两级 0.4，差三级及以上 0.2
        val best = sameKind.maxOf { a ->
            val lv = parseAlarm(a.kind).second.takeIf { it >= 0 } ?: run {
                val (_, l2) = parseAlarm(a.title); l2
            }
            if (lv < 0) 0.8 else when (abs(lv - wantLv)) {
                0 -> 1.0
                1 -> 0.7
                2 -> 0.4
                else -> 0.2
            }
        }
        val gotKind = sameKind.first().kind
        return best to if (best >= 0.9) "预警吻合（$gotKind）" else "预警等级接近（截图 $qa / 本地 $gotKind）"
    }

    /**
     * 全新加权相似度模型：
     * 1) 不再是“100 分起扣”，而是每个字段独立算 [0,1] 吻合度，再按权重加权平均；
     *    没填的字段权重直接为 0，缺数据的字段也不硬扣分，只从分母中剔除并如实提示。
     * 2) 权重反映区分度：预警/天气大类/实况气温区分度最高，PM2.5 和日较差波动大、权重较低。
     * 3) score = 加权吻合度 × 100。只有“所有填写项全部 100% 吻合”才会接近 100。
     */
    fun score(c: County, q: MatchQuery): MatchResult {
        if (!hasCriteria(q)) {
            return MatchResult(c, 0.0, emptyList(), emptyList())
        }

        // (权重, 吻合度, 字段名, 说明文字, 是否接近满分)
        data class Item(val w: Double, val sim: Double, val label: String, val text: String)

        val items = ArrayList<Item>()
        val missing = ArrayList<String>()

        fun addItem(w: Double, sim: Double, label: String, text: String) {
            items.add(Item(w, sim.coerceIn(0.0, 1.0), label, text))
        }
        fun addMissing(w: Double, label: String) {
            // 本地缺失字段：权重计入分母但只给 0.35 中性偏低分，避免无数据县靠“不扣分”反超有数据县
            items.add(Item(w * 0.5, 0.0, label, "$label 无本地数据（未计满权重）"))
            missing.add(label)
        }

        q.t?.let { qt ->
            val ct = c.t
            if (ct == null) addMissing(1.35, "气温")
            else {
                val d = floorDist(ct, qt)
                val sim = floorSim(ct, qt)
                val ds = if (abs(qt - kotlin.math.floor(qt)) < 1e-6) "取整差 ${fmt(d)}°" else "差 ${fmt(d)}°"
                addItem(1.35, sim, "气温", "气温 ${fmt(ct)}°（${if (d == 0.0) "向下取整后同为 ${fmt(kotlin.math.floor(qt))}°" else ds} · ${simLevel(sim)}）")
            }
        }

        q.at?.let { qa ->
            val ca = c.at
            if (ca == null) addMissing(1.0, "体感")
            else {
                val d = floorDist(ca, qa)
                val sim = simLinear(d, 1.0, 14.0)
                addItem(1.0, sim, "体感", "体感 ${fmt(ca)}°（${if (d == 0.0) "取整后一致" else "差 ${fmt(d)}°"} · ${simLevel(sim)}）")
            }
        }

        q.family?.let { qf ->
            val cf = c.family
            if (c.weatherText == "未知" || cf == "unknown") {
                addMissing(1.5, "天气")
            } else {
                val aff = familyAffinity(qf, cf)
                val qlb = familyOptions.firstOrNull { it.first == qf }?.second ?: qf
                val text = if (aff >= 0.95) "天气一致（${c.weatherText}）"
                    else if (aff >= 0.4) "天气相近：截图「$qlb」/ 本地「${c.weatherText}」"
                    else "天气不符：截图「$qlb」/ 本地「${c.weatherText}」"
                addItem(1.5, aff, "天气", text)
            }
        }

        q.lo?.let { ql ->
            val cl = c.lo
            if (cl == null) addMissing(0.9, "今日最低")
            else {
                val d = floorDist(cl, ql)
                val sim = floorSim(cl, ql)
                addItem(0.9, sim, "最低温", "最低 ${fmt(cl)}°（${if (d == 0.0) "向下取整后一致" else "差 ${fmt(d)}°"} · ${simLevel(sim)}）")
            }
        }

        q.hi?.let { qh ->
            val ch = c.hi
            if (ch == null) addMissing(0.9, "今日最高")
            else {
                val d = floorDist(ch, qh)
                val sim = floorSim(ch, qh)
                addItem(0.9, sim, "最高温", "最高 ${fmt(ch)}°（${if (d == 0.0) "向下取整后一致" else "差 ${fmt(d)}°"} · ${simLevel(sim)}）")
            }
        }

        // PM2.5 由手机厂商自己算法换算：同一地点两台手机差 8 很正常。
        // 因此把权重压到很低（0.3）作辅助参考，且差 ≤10 直接给满分，绝不让它左右大局。
        q.pm?.let { qp ->
            val cp = c.pm
            if (cp == null) addMissing(0.3, "PM2.5")
            else {
                val d = abs(cp - qp)
                val sim = simLinear(d, 10.0, 85.0)
                addItem(0.3, sim, "PM2.5", "PM2.5 本地 ${fmt(cp)}（截图 ${fmt(qp)}，差 ${fmt(d)} · ${if (d <= 10.0) "厂商算法误差内" else simLevel(sim)}）")
            }
        }

        // AQI 由厂商按不同污染物分指数取最大值，模型/时次差 ±15 很常见：差 ≤15 满分，给参考权重 0.5。
        q.aqi?.let { qa ->
            val ca = c.aqi
            if (ca == null) addMissing(0.5, "AQI")
            else {
                val d = abs(ca - qa).toDouble()
                val sim = simLinear(d, 15.0, 120.0)
                addItem(0.5, sim, "AQI", "AQI 本地 ${ca}（截图 ${fmt(qa)}，差 ${fmt(d)} · ${if (d <= 15.0) "厂商算法误差内" else simLevel(sim)}）")
            }
        }

        // 紫外线指数：手机 App 显示整数或一位小数，不同源差 1~2 很常见；差 ≤1 满分，权重 0.7。
        q.uv?.let { quv ->
            val cuv = c.uv
            if (cuv == null) addMissing(0.7, "紫外线")
            else {
                val d = abs(cuv - quv)
                val sim = simLinear(d, 1.0, 6.0)
                addItem(0.7, sim, "紫外线", "紫外线本地 ${fmt(cuv)}（截图 ${fmt(quv)}，差 ${fmt(d)} · ${simLevel(sim)}）")
            }
        }

        // 能见度：手机 App 通常显示 km 整数（如 18km），观测站点/时次差 2~3km 很正常；差 ≤2 满分，权重 0.6。
        q.vis?.let { qv ->
            val cv = c.vis
            if (cv == null) addMissing(0.6, "能见度")
            else {
                val d = abs(cv - qv)
                val sim = simLinear(d, 2.0, 20.0)
                addItem(0.6, sim, "能见度", "能见度本地 ${fmt(cv)} km（截图 ${fmt(qv)} km，差 ${fmt(d)} · ${simLevel(sim)}）")
            }
        }

        // 空气质量等级：AQI 按国标换算，但厂商/时次差一档常见；相邻等级给 0.55 部分分，权重 0.6。
        if (!q.air.isNullOrBlank()) {
            val level = aqiLevelName(c.aqi)
            if (level == null) addMissing(0.6, "空气质量")
            else {
                val idx = airLevelOptions.indexOf(level)
                val wantIdx = airLevelOptions.indexOf(q.air)
                val sim = if (wantIdx < 0) 0.5 else {
                    when (abs(idx - wantIdx)) {
                        0 -> 1.0
                        1 -> 0.55
                        2 -> 0.25
                        else -> 0.05
                    }
                }
                addItem(0.6, sim, "空气质量", "空气质量本地 $level（AQI ${c.aqi} · 截图 ${q.air} · ${simLevel(sim)}）")
            }
        }

        if (q.humid) {
            val rh = c.rh
            when {
                rh == null -> addMissing(0.5, "湿度")
                else -> {
                    val sim = simLinear((90 - rh).toDouble().coerceAtLeast(0.0), 5.0, 30.0)
                    addItem(0.5, sim, "湿度", "湿度 ${rh}%（${if (rh >= 85) "潮湿吻合" else "偏干，与截图潮湿提示不符"}）")
                }
            }
        }

        if (q.hint == "wind") {
            val ws = c.ws
            if (ws == null) addMissing(0.8, "风")
            else {
                val sim = simLinear((25.0 - ws).coerceAtLeast(0.0), 5.0, 20.0)
                addItem(0.8, sim, "风", "风速 ${fmt(ws)} km/h（${if (ws >= 20) "风力较大吻合" else "风偏小"}）")
            }
        }

        q.alarm?.let { want ->
            val (sim, text) = alarmSim(want, c.alarms)
            addItem(1.8, sim, "预警", text)
        }

        // 纯预报提示（无实况条件）或提示字段由 rankWithHints 精排：这里给一个中性基准分
        val finalScore = if (items.isEmpty()) 50.0 else {
            items.sumOf { it.w * it.sim } / items.sumOf { it.w } * 100.0
        }

        // reasons 按吻合度从高到低排，优先展示最像的证据；flags 汇总偏差明显与缺失项
        val sorted = items.sortedByDescending { it.sim }
        val goodReasons = sorted.filter { it.sim >= 0.45 }.map { it.text }
        val badTexts = sorted.filter { it.sim < 0.45 && it.label !in missing }.map { it.text }
        val reasons = (goodReasons + badTexts).distinct()

        val flags = ArrayList<String>()
        val mismatch = sorted.filter { it.sim < 0.25 && it.label !in missing }.map { it.label }
        if (mismatch.isNotEmpty()) flags.add("偏差明显：" + mismatch.distinct().joinToString("、"))
        if (missing.isNotEmpty()) flags.add("本地缺：" + missing.joinToString("、"))

        val judged = items.count { it.label !in missing }
        val matched = items.count { it.label !in missing && it.sim >= 0.7 }
        val coverage = (judged.toDouble() / max(items.size, 1))

        return MatchResult(
            county = c,
            score = finalScore.coerceIn(0.0, 100.0),
            reasons = reasons,
            flags = flags,
            coverage = coverage,
            matchedCount = matched,
            judgedCount = judged,
            missingFields = missing.distinct(),
            mismatchFields = mismatch.distinct(),
        )
    }
}
