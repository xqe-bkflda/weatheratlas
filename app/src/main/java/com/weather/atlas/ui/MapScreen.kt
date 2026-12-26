package com.weather.atlas.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.weather.atlas.data.County
import com.weather.atlas.data.MapBounds
import com.weather.atlas.data.ProvinceShape
import com.weather.atlas.data.RadarFrame
import com.weather.atlas.data.Repo
import com.weather.atlas.data.Typhoon
import com.weather.atlas.data.TyphoonPoint
import com.weather.atlas.data.XmRadarFrame
import com.weather.atlas.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withPermit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.min

private fun radarClock(epoch: Long): String =
    SimpleDateFormat("MM/dd HH:mm", Locale.getDefault()).format(Date(epoch * 1000L))

/**
 * 统一投影：所有省份边界、区县点、台风路径都用同一套 (refW, refH) 参考坐标，
 * 绘制时再整体等比缩放到画布，保证点与边界严格重合。
 */
class Projection(val b: MapBounds) {
    // 小米/墨迹雷达 PNG 是 Web Mercator(4326 bbox) 投影：经度线性、纬度按墨卡托拉伸。
    // 省界、区县点、台风、雷达必须用同一套投影才能严格对齐。
    private fun my(lat: Double): Double =
        Math.log(Math.tan(Math.PI / 4 + Math.toRadians(lat.coerceIn(-85.0, 85.0)) / 2))
    private val minX = Math.toRadians(b.minLon)
    private val maxX = Math.toRadians(b.maxLon)
    private val myTop = my(b.maxLat)
    private val myBottom = my(b.minLat)
    // 两者都必须是弧度：经度弧度跨度 vs 墨卡托 y 弧度跨度，单位一致 refH 才对。
    val spanX = (maxX - minX).toFloat().coerceAtLeast(0.001f)
    val spanY = (myTop - myBottom).toFloat().coerceAtLeast(0.001f)
    val refW = 1000f
    val refH = refW * spanY / spanX

    fun x(lon: Double): Float = ((Math.toRadians(lon) - minX) / spanX * refW).toFloat()
    fun y(lat: Double): Float = ((myTop - my(lat)) / (myTop - myBottom) * refH).toFloat()
    fun pt(lon: Double, lat: Double): Offset = Offset(x(lon), y(lat))

    /** 参考坐标 → 经纬度（粒子在屏幕坐标移动时反查风场用）。 */
    fun lonAt(rx: Float): Double = b.minLon + rx / refW * (b.maxLon - b.minLon)
    fun latAt(ry: Float): Double {
        val my = myTop - ry / refH * (myTop - myBottom)
        return Math.toDegrees(2.0 * Math.atan(Math.exp(my)) - Math.PI / 2.0)
    }
}

fun buildPaths(provinces: List<ProvinceShape>, proj: Projection): List<Pair<String, Path>> =
    provinces.map { p ->
        val path = Path()
        for (ring in p.rings) {
            if (ring.size < 3) continue
            ring.forEachIndexed { i, (lon, lat) ->
                val pt = proj.pt(lon, lat)
                if (i == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
            }
            path.close()
        }
        p.name to path
    }

/** 该图层需要的数据是否齐全；缺测返回 null，地图上不画这个点。 */
/** 导出用的图层颜色映射（与屏幕显示共用）。 */
fun layerColorOrNull(c: County, kind: String): Color? = when (kind) {
    "precip" -> if (c.p == null) null else when {
        (c.p ?: 0.0) >= 50 -> Color(0xFF7C3AED)
        (c.p ?: 0.0) >= 20 -> Color(0xFF1D4ED8)
        (c.p ?: 0.0) >= 10 -> Color(0xFF3B82F6)
        (c.p ?: 0.0) >= 1 -> Color(0xFF6FB3FF)
            else -> Color(0xFFB8E6FF)
        }
    "cloud" -> if (c.cloud == null) null else {
        val v = c.cloud.coerceIn(0, 100) / 100f
        // 0% 也要可见：底色比地图背景亮一些（#334155 → #F8FAFC），不再用接近背景的暗色
        Color(0.20f + 0.77f * v, 0.26f + 0.72f * v, 0.36f + 0.63f * v)
    }
    "humidity" -> if (c.rh == null) null else {
        val v = c.rh.coerceIn(0, 100) / 100f
        when {
            v >= 0.9 -> Color(0xFF0EA5E9)
            v >= 0.75 -> Color(0xFF22C55E)
            v >= 0.6 -> Color(0xFF84CC16)
            v >= 0.4 -> Color(0xFFD97706)
            else -> Color(0xFFB45309)
        }
    }
    "pressure" -> if (c.pressure == null) null else {
        val v = c.pressure.coerceIn(980.0, 1040.0)
        when {
            v >= 1035 -> Color(0xFFDC2626)
            v >= 1025 -> Color(0xFFF59E0B)
            v >= 1015 -> Color(0xFF22C55E)
            v >= 1005 -> Color(0xFF0EA5E9)
            v >= 995 -> Color(0xFF2563EB)
            else -> Color(0xFF7C3AED)
        }
    }
    "visibility" -> if (c.vis == null) null else {
        val v = c.vis.coerceIn(0.0, 20.0)
        when {
            v >= 15 -> Color(0xFF38BDF8)
            v >= 10 -> Color(0xFF86EFAC)
            v >= 5 -> Color(0xFFFDE047)
            v >= 2 -> Color(0xFFF59E0B)
            else -> Color(0xFFDC2626)
        }
    }
    "aqi" -> if (c.pm == null) null else {
        val v = c.pm.coerceIn(0.0, 300.0)
        when {
            v >= 250 -> Color(0xFF7E22CE)
            v >= 150 -> Color(0xFFEF4444)
            v >= 100 -> Color(0xFFF97316)
            v >= 50 -> Color(0xFFEAB308)
            else -> Color(0xFF22C55E)
        }
    }
    "uv" -> if (c.uv == null) null else {
        val v = c.uv.coerceIn(0.0, 11.0)
        when {
            v >= 8 -> Color(0xFF7E22CE)
            v >= 6 -> Color(0xFFEF4444)
            v >= 3 -> Color(0xFFF97316)
            v >= 1 -> Color(0xFFEAB308)
            else -> Color(0xFF22C55E)
        }
    }
    "dew" -> c.dew?.let { tempColor(it) }
    "feels" -> c.at?.let { tempColor(it) }
    "gust" -> if (c.gust == null && c.ws == null) null else {
        val v = (c.gust ?: c.ws ?: 0.0).coerceAtLeast(0.0)
        when {
            v >= 75 -> Color(0xFFFF4D4D)
            v >= 50 -> Color(0xFFFF9F43)
            v >= 30 -> Color(0xFFFFD166)
            v >= 10 -> Color(0xFF4DD6A8)
            else -> Color(0xFF6FB3FF)
        }
    }
    "wind" -> if (c.ws == null) null else {
        val v = c.ws.coerceAtLeast(0.0)
        // 与风场粒子/图例「0 → 60+ km/h」共用同一 5 档映射（参考 earth windIntensityColorScale）
        when (minOf(4, (v / 60.0 * 4.0).toInt())) {
            4 -> Color(0xFFFF4D4D)
            3 -> Color(0xFFFF9F43)
            2 -> Color(0xFFFFD166)
            1 -> Color(0xFF4DD6A8)
            else -> Color(0xFF6FB3FF)
        }
    }
    else -> c.t?.let { tempColor(it) }
}

private fun layerColor(c: County, kind: String): Color = layerColorOrNull(c, kind) ?: Color(0xFF334155)

/** 风向文字或气象来向角（从哪里来）→ 数学去向角（0=东 u+，90=北 v+）；静风/微风/不可识别返回 null。 */
private fun windDestDeg(dir: String): Double? {
    val raw = dir.trim()
    if (raw.isEmpty()) return null
    val candidates = ArrayList<String>(3).apply {
        add(raw)
        runCatching {
            val fixed = String(raw.toByteArray(Charsets.UTF_8), charset("GB18030"))
            if (fixed.indexOf('\uFFFD') < 0 && fixed != raw) add(fixed)
        }
        runCatching {
            val fixed = String(raw.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
            if (fixed.indexOf('\uFFFD') < 0 && fixed != raw) add(fixed)
        }
    }
    for (cand in candidates) {
        val s0 = cand.trim().uppercase(Locale.ROOT).substringBefore("转")
        s0.removeSuffix("°").removeSuffix("度").trim().toDoubleOrNull()?.let { deg ->
            if (deg in -1.0..360.0) return ((270.0 - ((deg % 360.0 + 360.0) % 360.0)) % 360.0 + 360.0) % 360.0
        }
        val fromDeg = when {
            s0 == "NNE" || s0 == "NNE风" -> 22.5
            s0 == "NE" || s0 == "NE风" -> 45.0
            s0 == "ENE" || s0 == "ENE风" -> 67.5
            s0 == "E" || s0 == "E风" -> 90.0
            s0 == "ESE" || s0 == "ESE风" -> 112.5
            s0 == "SE" || s0 == "SE风" -> 135.0
            s0 == "SSE" || s0 == "SSE风" -> 157.5
            s0 == "S" || s0 == "S风" -> 180.0
            s0 == "SSW" || s0 == "SSW风" -> 202.5
            s0 == "SW" || s0 == "SW风" -> 225.0
            s0 == "WSW" || s0 == "WSW风" -> 247.5
            s0 == "W" || s0 == "W风" -> 270.0
            s0 == "WNW" || s0 == "WNW风" -> 292.5
            s0 == "NW" || s0 == "NW风" -> 315.0
            s0 == "NNW" || s0 == "NNW风" -> 337.5
            s0 == "N" || s0 == "N风" -> 0.0
            s0 == "C" || s0 == "NWW" || s0.contains("静风") || s0.contains("无风") ||
                s0.contains("微风") || s0.contains("无持续") || s0.contains("不定") -> return null
            s0.contains("东北偏北") -> 22.5
            s0.contains("东北偏东") -> 67.5
            s0.contains("东南偏东") -> 112.5
            s0.contains("东南偏南") -> 157.5
            s0.contains("西南偏南") -> 202.5
            s0.contains("西南偏西") -> 247.5
            s0.contains("西北偏西") -> 292.5
            s0.contains("西北偏北") -> 337.5
            s0.contains("东北") -> 45.0
            s0.contains("东南") -> 135.0
            s0.contains("西南") -> 225.0
            s0.contains("西北") -> 315.0
            s0.contains("北") -> 0.0
            s0.contains("东") -> 90.0
            s0.contains("南") -> 180.0
            s0.contains("西") -> 270.0
            else -> null
        } ?: continue
        return ((270.0 - fromDeg) % 360.0 + 360.0) % 360.0
    }
    return null
}

/**
 * 中央气象台「全国逐小时极大风速图」颜色等级网格。
 * 官方图是无旋转 Lambert 圆锥投影（lon0=105°E，标准纬线 20°N/50°N，849x718）：
 * 像素颜色即官方风级（白=6级以下，青=6级，蓝=7级，深蓝=8级，黄=9级，橙=10级，红=11/12/13级）。
 * 这里按像素识别等级色（不做单像素噪声直通，改用 5x5 邻域众数投票），再映射到本 App
 * 的 Web Mercator 参考坐标网格，让自绘风区的位置、形状、强弱等级与官方图一致。
 */
private class OfficialWindGrid private constructor(
    private val levels: ByteArray,   // gw*gh 网格存 6..13，0=无 6 级及以上风区
    val gw: Int,
    val gh: Int,
) {
    /** 网格索引 -> 6..13 级，0 表示官方图上无 >=6 级风区。 */
    fun levelAt(gx: Int, gy: Int): Int {
        if (gx < 0 || gy < 0 || gx >= gw || gy >= gh) return 0
        return levels[gy * gw + gx].toInt()
    }

    companion object {
        private const val NMC_LON0 = 105.0
        // 官方图配准参数（30 个地级市黑点实测 RMS ≈ 1.4px，跨帧恒定）
        private const val NMC_S = 1114.7
        private const val NMC_X0 = 458.79
        private const val NMC_Y0 = -1136.85
        private val NMC_N: Double = run {
            val p1 = Math.toRadians(20.0); val p2 = Math.toRadians(50.0)
            kotlin.math.ln(kotlin.math.cos(p1) / kotlin.math.cos(p2)) /
                kotlin.math.ln(Math.tan(Math.PI / 4 + p2 / 2) / Math.tan(Math.PI / 4 + p1 / 2))
        }
        private val NMC_F: Double = kotlin.math.cos(Math.toRadians(20.0)) *
            Math.pow(Math.tan(Math.PI / 4 + Math.toRadians(20.0) / 2), NMC_N) / NMC_N

        // 官方图例色卡 RGB（6/7/8/9/10/11/12/13 级），与 levelColors 下标一一对应
        private val cardR = intArrayOf(6, 8, 3, 251, 250, 246, 243, 197)
        private val cardG = intArrayOf(206, 124, 27, 207, 144, 94, 5, 5)
        private val cardB = intArrayOf(249, 246, 244, 9, 8, 96, 7, 5)

        /** App 参考坐标 -> 官方图像素坐标（849x718）。 */
        private fun nmcXY(proj: Projection, rx: Float, ry: Float): Pair<Double, Double> {
            val lon = proj.lonAt(rx)
            val lat = proj.latAt(ry)
            val rho = NMC_F / Math.pow(Math.tan(Math.PI / 4 + Math.toRadians(lat) / 2), NMC_N)
            val th = Math.toRadians(NMC_N * (lon - NMC_LON0))
            return (NMC_S * rho * kotlin.math.sin(th) + NMC_X0) to (NMC_S * rho * kotlin.math.cos(th) + NMC_Y0)
        }

        /** 单像素 RGB -> 风级 6..13；0=未匹配；匹配不上但饱和度够的青蓝像素做遮挡恢复（风羽/文字压色边缘）。 */
        private fun pixelLevel(px: Int): Int {
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            var bestD = 46 * 46
            var bestIdx = -1
            for (i in 0 until 8) {
                val dr = r - cardR[i]; val dg = g - cardG[i]; val db = b - cardB[i]
                val d = dr * dr + dg * dg + db * db
                if (d < bestD) { bestD = d; bestIdx = i }
            }
            if (bestIdx >= 0) return 6 + bestIdx
            // 只做快速预筛再算 HSV，避免 60 万像素全算浮点 HSV
            if (b < 55 || b - r < 15 || b - g < 5) return 0
            val rf = r / 255.0; val gf = g / 255.0; val bf = b / 255.0
            val mx = maxOf(rf, gf, bf); val mn = minOf(rf, gf, bf)
            val d = mx - mn
            val h = if (d <= 1e-9) 0.0 else if (mx == rf) (60.0 * ((gf - bf) / d)) % 360.0
                else if (mx == gf) 60.0 * ((bf - rf) / d) + 120.0
                else 60.0 * ((rf - gf) / d) + 240.0
            val hh = if (h < 0) h + 360.0 else h
            val s = if (mx > 1e-9) d / mx else 0.0
            if (hh < 180.0 || hh > 248.0 || s < 0.45 || mx < 0.22) return 0
            return when {
                hh < 201.0 -> 6
                hh < 222.0 -> 7
                else -> 8
            }
        }

        fun fromBitmap(bmp: Bitmap, proj: Projection): OfficialWindGrid? {
            val w = bmp.width; val h = bmp.height
            if (w < 100 || h < 100) return null
            // 只识别经度纬度落在官方底图合理范围内的像素；左下角图例框整块跳过。
            val raw = ByteArray(w * h)
            val pixels = IntArray(w)
            // 官方图图例框固定在左下角 x∈[0, ~210), y∈[~495, 718)（849x718 下实测），附南海小图也在框内
            val lx0 = (w * 0.247).toInt()
            val ly0 = (h * 0.689).toInt()
            for (y in 0 until h) {
                bmp.getPixels(pixels, 0, w, 0, y, w, 1)
                val row = y * w
                val inLegend = y >= ly0
                for (x in 0 until w) {
                    if (inLegend && x < lx0) continue
                    val c = pixels[x]
                    val r = (c ushr 16) and 0xFF
                    val g = (c ushr 8) and 0xFF
                    val b = c and 0xFF
                    // 白/灰/黑底（未着色的 6 级以下区域）和黑白细线风羽直接 0，省算力
                    if (maxOf(r, g, b) - minOf(r, g, b) < 12) continue
                    raw[row + x] = pixelLevel(c).toByte()
                }
            }
            // 先建官方图像素级等级图，再按参考坐标反查 5x5 邻域众数投票
            val gw = 320
            val gh = (gw * proj.refH / proj.refW).toInt().coerceAtLeast(1)
            val levels = ByteArray(gw * gh)
            var validCount = 0
            val votes = IntArray(14)
            for (gy in 0 until gh) {
                val ry = (gy + 0.5f) / gh * proj.refH
                for (gx in 0 until gw) {
                    val rx = (gx + 0.5f) / gw * proj.refW
                    val (nx, ny) = nmcXY(proj, rx, ry)
                    val cx = kotlin.math.round(nx).toInt()
                    val cy = kotlin.math.round(ny).toInt()
                    if (cx < 2 || cy < 2 || cx >= w - 2 || cy >= h - 2) continue
                    java.util.Arrays.fill(votes, 0)
                    for (dy in -2..2) for (dx in -2..2) {
                        val lv = raw[(cy + dy) * w + (cx + dx)].toInt()
                        if (lv in 6..13) votes[lv]++
                    }
                    var bestLv = 0; var bestVotes = 0; var sumVotes = 0
                    for (lv in 6..13) {
                        val v = votes[lv]
                        sumVotes += v
                        if (v > bestVotes) { bestVotes = v; bestLv = lv }
                    }
                    // 6-8 级至少 3/25 票才认作风区；9 级及以上要求 >=6 票，挡住「北京」红字边缘 JPEG 色偏
                    val need = if (bestLv >= 9) 6 else 3
                    if (bestLv >= 6 && bestVotes >= need && sumVotes >= need) {
                        levels[gy * gw + gx] = bestLv.toByte()
                        validCount++
                    }
                }
            }
            if (validCount == 0) return null
            return OfficialWindGrid(levels, gw, gh)
        }

        /** RadarFrame 的 epoch：time 形如 "12/25 10:00"（北京时间，用北京时间当天年份算），失败退 0。 */
        private fun windFrameEpoch(f: RadarFrame): Long {
            val t = f.time.trim()
            val m = Regex("""(\d{1,2})/(\d{1,2})\s+(\d{1,2}):(\d{2})""").find(t)
            if (m != null) {
                val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT+8"))
                val curYear = cal.get(java.util.Calendar.YEAR)
                cal.clear()
                cal.set(curYear, m.groupValues[1].toInt() - 1, m.groupValues[2].toInt(),
                    m.groupValues[3].toInt(), m.groupValues[4].toInt(), 0)
                return cal.timeInMillis / 1000L
            }
            return Repo.nmcRadarEpochOf(f)
        }

        /** 后台下载/读取最新一期中央气象台极大风速图并解析为等级网格；失败返回 null 由调用方兜底。 */
        suspend fun loadLatest(proj: Projection, preferEpoch: Long? = null): Pair<String, OfficialWindGrid>? {
            return withContext(Dispatchers.IO) {
                runCatching {
                    // preWind 由主界面启动时填充；列表页只在 preWind 为空时才会重抓，
                    // 所以这里直接重抓 NMC 列表页刷新本时次 URL（避免 preWind 缓存住旧一帧），失败再用 preWind。
                    var frames = Repo.preWind
                    val fresh = runCatching {
                        val conn = java.net.URL("https://www.nmc.cn/publish/observations/hourly-winds.html").openConnection() as java.net.HttpURLConnection
                        conn.connectTimeout = 8000
                        conn.readTimeout = 10000
                        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36")
                        conn.setRequestProperty("Referer", "https://www.nmc.cn/")
                        val html = try { conn.inputStream.bufferedReader().use { it.readText() } } finally { conn.disconnect() }
                        Repo.parseFrames(html)
                    }.getOrNull().orEmpty()
                    if (fresh.isNotEmpty()) frames = fresh
                    if (frames.isEmpty()) return@withContext null
                    // 优先跟当前县实况同一整点（差 1 小时内），否则用最新一帧
                    val sorted = frames.sortedByDescending { windFrameEpoch(it) }
                    val chosen = if (preferEpoch != null) {
                        sorted.firstOrNull { kotlin.math.abs(windFrameEpoch(it) - preferEpoch) <= 5400 } ?: sorted.first()
                    } else sorted.first()
                    val bytes = Repo.fetchBytes(chosen.url, persistImg = false) ?: return@withContext null
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withContext null
                    val grid = fromBitmap(bmp, proj)
                    if (grid != null) chosen.url to grid else null
                }.getOrNull()
            }
        }
    }
}

/**
 * 二维风矢量场（对齐 earth.nullschool.net 的 GFS 规则格点矢量场模型）：
 * 直接对真实风矢量网格 (u, v) 双线性插值，不做最小风速放大或方向涂抹，保留真实切变与涡旋。
 * 粒子位置始终为投影参考坐标 (rx, ry)，平移缩放跟随地图。
 */
private class WindField(
    private val proj: Projection,
    val grid: Repo.WindVectorGrid,
) {
    private val vec = FloatArray(2)
    fun sampleTo(rx: Float, ry: Float, out: FloatArray): Boolean {
        if (rx < 0f || ry < 0f || rx > proj.refW || ry > proj.refH) return false
        if (!grid.sample(proj.lonAt(rx), proj.latAt(ry), vec)) return false
        out[0] = vec[0]; out[1] = vec[1]
        if (out.size > 2) out[2] = kotlin.math.hypot(vec[0].toDouble(), vec[1].toDouble()).toFloat()
        return true
    }

    /** 墨卡托保角：屏幕位移 = (u, -v) * sec(lat) * baseStep，方向即真实风去向。 */
    fun displaceStep(rx: Float, ry: Float, u: Float, v: Float, baseStepPerMps: Float, out: FloatArray) {
        val lat = proj.latAt(ry).coerceIn(-75.0, 75.0)
        val invCos = 1.0 / kotlin.math.cos(Math.toRadians(lat))
        val k = (baseStepPerMps * invCos).toFloat()
        out[0] = u * k
        out[1] = -v * k
    }
}

/**
 * cambecc/earth（earth.nullschool.net）风格粒子风场渲染器：
 * 1. 透明粒子画布叠风速填色画布：粒子为不透明银灰（85..255，随风速变亮）1 CSS px 细线，
 *    每帧 DST_IN alpha=0.97 长渐隐，lineCap=BUTT、maxAge=100；上层盖 alpha=0.44 的 extended-sinebow 风速色层。
 * 2. 粒子存参考坐标，位图窗口绑定参考坐标 (destRectRef)，平移缩放跟随地图；缩放只影响流场步速与线宽比例，不增加粒子数。
 * 3. 速度预计算在平滑槽网格上，粒子双线性插值槽速度，无折角；窗口重建时迁移旧尾迹不闪白。
 */
private class WindRenderer(
    private val field: WindField,
    private val proj: Projection,
) {
    private val maxParticles = 22000
    private val maxAge = 100
    private var baseCssPerMps = 0f
    private var lastSlotCssPerMps = -1f

    private var count = 0
    private val px = FloatArray(maxParticles)
    private val py = FloatArray(maxParticles)
    private val age = IntArray(maxParticles)
    private val rnd = java.util.Random(42L)

    // 位图窗口（参考坐标，不硬裁 refW/refH，保证任何屏幕比例下完整覆盖可见视野）与分辨率
    private var winMinX = 0f; private var winMinY = 0f
    private var winMaxX = proj.refW; private var winMaxY = proj.refH
    private var canvasScale = 1f
    private var scrCssPerRef = 1f
    private var buildScrCss = 1f
    private var frameSeq = 0
    @Volatile var destRectRef = android.graphics.RectF(0f, 0f, proj.refW, proj.refH)
        private set
    @Volatile var frontBitmap: android.graphics.Bitmap? = null
        private set

    private var bmp: android.graphics.Bitmap? = null
    private var cvs: android.graphics.Canvas? = null
    private val freeBitmaps = ArrayList<android.graphics.Bitmap>(4)
    private val retiredBitmaps = ArrayList<Pair<android.graphics.Bitmap, Int>>()

    // 平滑速度槽网格（单帧 CSS px 位移 + 风速标量 m/s），重建窗口时预计算一次
    private var swCols = 0
    private var swRows = 0
    private var swStepX = 1f
    private var swStepY = 1f
    private var slotVx = FloatArray(0)
    private var slotVy = FloatArray(0)
    private var slotMag = FloatArray(0)
    private val slotTmp = FloatArray(3)

    private val fadePaint = android.graphics.Paint().apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        color = android.graphics.Color.argb(247, 0, 0, 0)
        isAntiAlias = false
    }
    private val strokePaint = android.graphics.Paint().apply {
        isAntiAlias = true
        strokeCap = android.graphics.Paint.Cap.BUTT
        color = android.graphics.Color.WHITE
    }
    private val overlayPaint = android.graphics.Paint().apply { isFilterBitmap = true }

    // 按风速灰度分 171 桶（灰度 85..255）收集线段并批量 drawLines，零临时对象分配
    private class SegBuckets {
        private val seg = Array(171) { FloatArray(2048) }
        private val len = IntArray(171)
        fun clear() { java.util.Arrays.fill(len, 0) }
        fun add(bi: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
            val n = len[bi]
            if (n + 4 > seg[bi].size) {
                if (seg[bi].size >= 65536) return
                seg[bi] = seg[bi].copyOf(seg[bi].size * 2)
            }
            seg[bi][n] = x0; seg[bi][n + 1] = y0; seg[bi][n + 2] = x1; seg[bi][n + 3] = y1
            len[bi] = n + 4
        }
        fun drawInto(c: android.graphics.Canvas, paint: android.graphics.Paint) {
            for (bi in 0 until 171) {
                val n = len[bi]
                if (n <= 0) continue
                val g = 85 + bi
                paint.color = android.graphics.Color.argb(255, g, g, g)
                c.drawLines(seg[bi], 0, n, paint)
            }
        }
    }
    private val buckets = SegBuckets()

    // 风速填色层（earth y1: extendedSinebow(m/100)，opacity=0.44），透明底叠在 #303030 背景上
    @Volatile var overlayBitmap: android.graphics.Bitmap? = null
        private set
    @Volatile var overlayRectRef = android.graphics.RectF()
        private set

    init {
        buildOverlay()
    }

    private fun buildOverlay() {
        val g = field.grid
        // 色层覆盖整个大区域且恒为 alpha=112（0.44），网格外风速平滑过渡到静风蓝(3.5 m/s)而非透明露出灰底，
        // 彻底消除 GFS 边界处「蓝底变灰底」造成的矩形带与色差。
        val ol = (g.minLon - 50.0).coerceAtLeast(-175.0)
        val or = (g.maxLon + 50.0).coerceAtMost(185.0)
        val ob = (g.minLat - 45.0).coerceAtLeast(-80.0)
        val ot = (g.maxLat + 40.0).coerceAtMost(82.0)
        val lRef = proj.x(ol); val rRef = proj.x(or)
        val tRef = proj.y(ot); val bRef = proj.y(ob)
        overlayRectRef = android.graphics.RectF(lRef, tRef, rRef, bRef)
        val ow = 600
        val oh = (ow * (bRef - tRef) / (rRef - lRef)).toInt().coerceAtLeast(32)
        val pixels = IntArray(ow * oh)
        val uv = FloatArray(2)
        for (iy in 0 until oh) {
            val lat = proj.latAt(tRef + (iy + 0.5f) / oh * (bRef - tRef))
            for (ix in 0 until ow) {
                val lon = ol + (ix + 0.5f) / ow * (or - ol)
                val dx = maxOf(0.0, maxOf(g.minLon - lon, lon - g.maxLon))
                val dy = maxOf(0.0, maxOf(g.minLat - lat, lat - g.maxLat))
                val outDeg = kotlin.math.hypot(dx, dy)
                val cl = lon.coerceIn(g.minLon, g.maxLon)
                val ct = lat.coerceIn(g.minLat, g.maxLat)
                val mEdge = if (g.sample(cl, ct, uv)) {
                    kotlin.math.hypot(uv[0].toDouble(), uv[1].toDouble()).toFloat()
                } else 3.5f
                val w = (outDeg / 10.0).coerceIn(0.0, 1.0)
                val m = (mEdge * (1.0 - w) + 3.5 * w).toFloat()
                val idx = (m.coerceIn(0f, 100f) / 100f * 3999f + 0.5f).toInt().coerceIn(0, 3999)
                val rgb = LUT[idx]
                pixels[iy * ow + ix] = (112 shl 24) or (rgb and 0xFFFFFF)
            }
        }
        val bmp = android.graphics.Bitmap.createBitmap(ow, oh, android.graphics.Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, ow, 0, 0, ow, oh)
        overlayBitmap = bmp
    }

    /** 从槽网格双线性插值粒子当前位置的单帧速度（out[0], out[1] 为 CSS px 位移，out[2] 为 m/s）；出界或无数据返回 false。 */
    private fun sampleSlotVel(rx: Float, ry: Float, out: FloatArray): Boolean {
        if (swCols < 2 || swRows < 2) return false
        val fx = ((rx - winMinX) * canvasScale) / swStepX - 0.5f
        val fy = ((ry - winMinY) * canvasScale) / swStepY - 0.5f
        if (fx < -0.5f || fy < -0.5f || fx > swCols - 0.5f || fy > swRows - 0.5f) return false
        val cx = fx.coerceIn(0f, (swCols - 1).toFloat())
        val cy = fy.coerceIn(0f, (swRows - 1).toFloat())
        val x0 = cx.toInt(); val y0 = cy.toInt()
        val x1 = minOf(x0 + 1, swCols - 1); val y1 = minOf(y0 + 1, swRows - 1)
        val tx = cx - x0; val ty = cy - y0
        val w00 = (1f - tx) * (1f - ty); val w10 = tx * (1f - ty)
        val w01 = (1f - tx) * ty; val w11 = tx * ty
        val k00 = y0 * swCols + x0; val k10 = y0 * swCols + x1
        val k01 = y1 * swCols + x0; val k11 = y1 * swCols + x1
        val ok00 = !slotVx[k00].isNaN(); val ok10 = !slotVx[k10].isNaN()
        val ok01 = !slotVx[k01].isNaN(); val ok11 = !slotVx[k11].isNaN()
        if (!ok00 && !ok10 && !ok01 && !ok11) return false
        var vx = 0f; var vy = 0f; var m = 0f; var wsum = 0f
        if (ok00) { vx += w00 * slotVx[k00]; vy += w00 * slotVy[k00]; m += w00 * slotMag[k00]; wsum += w00 }
        if (ok10) { vx += w10 * slotVx[k10]; vy += w10 * slotVy[k10]; m += w10 * slotMag[k10]; wsum += w10 }
        if (ok01) { vx += w01 * slotVx[k01]; vy += w01 * slotVy[k01]; m += w01 * slotMag[k01]; wsum += w01 }
        if (ok11) { vx += w11 * slotVx[k11]; vy += w11 * slotVy[k11]; m += w11 * slotMag[k11]; wsum += w11 }
        if (wsum < 0.2f) return false
        out[0] = vx / wsum; out[1] = vy / wsum; out[2] = m / wsum
        return true
    }

    private fun spawn(i: Int, randomAge: Boolean = true) {
        val l = winMinX; val t = winMinY
        val w = (winMaxX - winMinX).coerceAtLeast(1f); val h = (winMaxY - winMinY).coerceAtLeast(1f)
        for (attempt in 0 until 10) {
            val rx = l + rnd.nextFloat() * w
            val ry = t + rnd.nextFloat() * h
            if (sampleSlotVel(rx, ry, slotTmp)) {
                px[i] = rx; py[i] = ry
                age[i] = if (randomAge) rnd.nextInt(maxAge) else 0
                return
            }
        }
        age[i] = maxAge
    }

    /**
     * 同步位图窗口与粒子数。粒子数只取决于屏幕 CSS 尺寸（与放大倍数无关），
     * 平移超出窗口余量时迁移旧位图尾迹并在新窗口预计算速度槽。
     */
    fun syncViewport(viewRef: androidx.compose.ui.geometry.Rect, scrPxPerRef: Float, screenDensity: Float = 3f, force: Boolean = false) {
        val spanX = viewRef.width.coerceAtLeast(1f)
        val spanY = viewRef.height.coerceAtLeast(1f)
        val dens = screenDensity.coerceAtLeast(0.5f)
        val newScrCss = (scrPxPerRef / dens).coerceAtLeast(0.02f)
        scrCssPerRef = newScrCss

        // 粒子总数只取决于屏幕 CSS 尺寸与固定窗口比例，与 zoom、pan 完全无关（放大不增加粒子）
        // 单帧 CSS px 步速按 earth T=(ln(scale)/ln100)^5 同型随缩放舒展，使全国视野与局部放大下尾迹都呈长丝
        val scaleMerc = (newScrCss * proj.refW / proj.spanX).coerceAtLeast(60f)
        val logF = java.lang.Math.pow(Math.log(scaleMerc.toDouble()) / Math.log(100.0), 4.0)
        baseCssPerMps = ((Math.PI / 180.0) * logF * speedK).toFloat().coerceIn(0.06f, 0.32f)
        val visCssW = (spanX * scrPxPerRef / dens).coerceIn(120f, 2000f)
        val visCssH = (viewRef.height * scrPxPerRef / dens).coerceIn(120f, 2000f)
        val winRatio = (1f + 2f * winPad) * (1f + 2f * winPad)
        val wantCount = (kotlin.math.sqrt(visCssW * visCssH) * kVisible * winRatio).toInt().coerceIn(1200, maxParticles)

        // 窗口不硬裁 0..refW/refH：确保 1.6 倍窗口始终完整覆盖屏幕，消灭上下/左右矩形边界
        val nMinX = viewRef.left - spanX * winPad
        val nMaxX = viewRef.right + spanX * winPad
        val nMinY = viewRef.top - spanY * winPad
        val nMaxY = viewRef.bottom + spanY * winPad

        val marginLow = bmp == null ||
            (viewRef.left - winMinX) / spanX < 0.12f || (winMaxX - viewRef.right) / spanX < 0.12f ||
            (viewRef.top - winMinY) / spanY < 0.12f || (winMaxY - viewRef.bottom) / spanY < 0.12f
        // 分辨率变化判断基于 CSS 尺度本身（纯平移时 newScrCss 不变 → 不触发重建；连续捏合缩放由外层 GPU 矩阵平滑跟随，累计变化 >42% 再重建位图，避免手势中频繁重算）
        val resChanged = bmp == null || kotlin.math.abs(newScrCss - buildScrCss) / buildScrCss > 0.42f

        if (!marginLow && !resChanged && !force) {
            strokePaint.strokeWidth = (0.85f * canvasScale / scrCssPerRef).coerceIn(0.4f, 10f)
            if (wantCount != count) {
                val oldCount = count
                count = wantCount
                if (count > oldCount) for (i in oldCount until count) spawn(i)
            }
            // 缩放改变步速时按新比例刷新速度槽；纯平移时不重算槽，保持低功耗
            if (kotlin.math.abs(baseCssPerMps - lastSlotCssPerMps) / lastSlotCssPerMps > 0.05f) {
                fillSpeedSlots(targetBwOfCurrent())
            }
            return
        }

        // 回收已退役超过 25 帧的位图到空闲池（保证 UI 线程绝不再读取它们，杜绝花屏且零重复分配）
        val it = retiredBitmaps.iterator()
        while (it.hasNext()) {
            val (rb, rf) = it.next()
            if (frameSeq - rf > 25) {
                if (rb.width == 0 || rb.isRecycled) it.remove()
                else { freeBitmaps.add(rb); it.remove() }
            }
        }

        val firstBuild = force || bmp == null
        val oldBmp = bmp
        val oldMinX = winMinX; val oldMinY = winMinY; val oldScale = canvasScale
        winMinX = nMinX; winMaxX = nMaxX; winMinY = nMinY; winMaxY = nMaxY
        // 1 位图像素 ≈ 1 CSS px（earth 10_animation 画布尺度），位图边长上限 1024
        val targetScale = (newScrCss * targetCssMul).coerceIn(0.25f, 2.2f)
        val targetBw = ((winMaxX - winMinX) * targetScale).toInt().coerceIn(96, 1024)
        val targetBh = ((winMaxY - winMinY) * targetScale).toInt().coerceIn(96, 1024)
        canvasScale = targetBw.toFloat() / (winMaxX - winMinX).coerceAtLeast(1f)
        buildScrCss = newScrCss

        var nb: android.graphics.Bitmap? = null
        for (i in freeBitmaps.indices.reversed()) {
            val cand = freeBitmaps[i]
            if (!cand.isRecycled && cand !== oldBmp) {
                freeBitmaps.removeAt(i)
                if (cand.width == targetBw && cand.height == targetBh) { nb = cand; break }
            }
        }
        if (nb == null) nb = android.graphics.Bitmap.createBitmap(targetBw, targetBh, android.graphics.Bitmap.Config.ARGB_8888)
        val nc = android.graphics.Canvas(nb)
        nc.drawColor(android.graphics.Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
        if (oldBmp != null && !force) {
            synchronized(oldBmp) {
                val m = android.graphics.Matrix()
                m.postScale(canvasScale / oldScale, canvasScale / oldScale)
                m.postTranslate((oldMinX - winMinX) * canvasScale, (oldMinY - winMinY) * canvasScale)
                nc.drawBitmap(oldBmp, m, overlayPaint)
            }
            retiredBitmaps.add(Pair(oldBmp, frameSeq))
        }
        bmp = nb
        cvs = nc
        frontBitmap = nb
        destRectRef = android.graphics.RectF(winMinX, winMinY, winMaxX, winMaxY)

        // 预计算速度槽：176x176 平滑槽网格（约 3.1 万点），后台线程 ~4~10ms 完成
        swCols = 176
        swRows = 176
        swStepX = (targetBw - 1f) / (swCols - 1)
        swStepY = (targetBh - 1f) / (swRows - 1)
        fillSpeedSlots(targetBw)

        // 线宽保证屏幕上恒约 0.85 CSS px（canvasScale 为位图像素/参考单位，scrCssPerRef 为 CSS px/参考单位）
        strokePaint.strokeWidth = (0.85f * canvasScale / scrCssPerRef).coerceIn(0.4f, 10f)

        val prevCount = count
        count = wantCount
        for (i in 0 until count) {
            val inWin = px[i] in winMinX..winMaxX && py[i] in winMinY..winMaxY
            val keepOld = oldBmp != null && !force && i < prevCount && inWin && age[i] < maxAge
            if (!keepOld) spawn(i)
        }
        if (firstBuild) {
            repeat(60) { stepFrame(viewRef, warmup = true) }
        }
    }

    private fun targetBwOfCurrent(): Int = bmp?.width ?: 512

    /**
     * 网格边界外以最近边缘风向量做 C0 连续外推（边界处速度与内部严格相等、跨边界连续无台阶），
     * 使流线自然穿出 GFS 网格线继续延伸、由寿命到期自然重生，彻底消除 maxLat/minLon 处的矩形断口。
     */
    private fun sampleGridExtended(lon: Double, lat: Double, out: FloatArray): Boolean {
        val g = field.grid
        val cl = lon.coerceIn(g.minLon, g.maxLon)
        val ct = lat.coerceIn(g.minLat, g.maxLat)
        return g.sample(cl, ct, out)
    }

    private fun fillSpeedSlots(targetBw: Int) {
        val ns = swCols * swRows
        if (ns <= 0) return
        lastSlotCssPerMps = baseCssPerMps
        if (slotVx.size < ns) {
            slotVx = FloatArray(ns); slotVy = FloatArray(ns); slotMag = FloatArray(ns)
        }
        for (sy in 0 until swRows) {
            val ry = winMinY + (sy * swStepY) / canvasScale
            val lat = proj.latAt(ry).coerceIn(-78.0, 78.0)
            val kCss = (baseCssPerMps / kotlin.math.cos(Math.toRadians(lat))).toFloat()
            for (sx in 0 until swCols) {
                val rx = winMinX + (sx * swStepX) / canvasScale
                val idx = sy * swCols + sx
                if (sampleGridExtended(proj.lonAt(rx), lat, slotTmp)) {
                    val u = slotTmp[0]; val v = slotTmp[1]
                    slotVx[idx] = u * kCss
                    slotVy[idx] = -v * kCss
                    slotMag[idx] = kotlin.math.hypot(u.toDouble(), v.toDouble()).toFloat()
                } else {
                    slotVx[idx] = Float.NaN
                    slotVy[idx] = Float.NaN
                    slotMag[idx] = Float.NaN
                }
            }
        }
    }

    fun stepFrame(viewRef: androidx.compose.ui.geometry.Rect, warmup: Boolean = false) {
        frameSeq++
        val b = bmp ?: return
        val c = cvs ?: return
        synchronized(b) {
            buckets.clear()
            val wx0 = winMinX; val wy0 = winMinY; val cs = canvasScale
            val cssToRef = 1f / scrCssPerRef
            val l = winMinX; val r = winMaxX; val t = winMinY; val bt = winMaxY
            for (i in 0 until count) {
                var x0 = px[i]; var y0 = py[i]
                if (age[i] >= maxAge || x0 < l || x0 > r || y0 < t || y0 > bt) {
                    spawn(i, randomAge = false)
                    if (age[i] >= maxAge) continue
                    x0 = px[i]; y0 = py[i]
                }
                if (!sampleSlotVel(x0, y0, slotTmp)) { age[i] = maxAge; continue }
                val xt = x0 + slotTmp[0] * cssToRef
                val yt = y0 + slotTmp[1] * cssToRef
                if (xt < l || xt > r || yt < t || yt > bt) { age[i] = maxAge; continue }
                px[i] = xt; py[i] = yt
                val m = slotTmp[2]
                val bi = (m.coerceIn(0f, 15f) * (170f / 15f) + 0.5f).toInt().coerceIn(0, 170)
                buckets.add(bi, (x0 - wx0) * cs, (y0 - wy0) * cs, (xt - wx0) * cs, (yt - wy0) * cs)
                age[i]++
            }
            c.drawRect(0f, 0f, b.width.toFloat(), b.height.toFloat(), fadePaint)
            buckets.drawInto(c, strokePaint)
        }
    }

    companion object {
        // 风场固定参数：粒子密度只按屏幕 CSS 尺寸计算（与缩放无关）；窗口外扩 28% 供余量尾迹绘制
        private const val winPad = 0.28f
        private const val kVisible = 4.8f
        private const val speedK = 1.4
        private const val targetCssMul = 1.2f

        private val LUT = IntArray(4000) { idx -> sinebowColor(idx / 3999.0) }

        private fun sinebow(e: Double): IntArray {
            val t = e * Math.PI * (5.0 / 6.0) * 0.75
            val r = kotlin.math.sin(t); val n = kotlin.math.cos(t)
            return intArrayOf(
                kotlin.math.floor(maxOf(0.0, -n) * 255.0).toInt(),
                kotlin.math.floor(maxOf(r, 0.0) * 255.0).toInt(),
                kotlin.math.floor(maxOf(maxOf(n, 0.0), -r) * 255.0).toInt(),
            )
        }

        private fun sinebowColor(e: Double): Int {
            if (e <= 0.45) {
                val c = sinebow(e / 0.45)
                return (0xFF shl 24) or (c[0] shl 16) or (c[1] shl 8) or c[2]
            }
            val s1 = sinebow(1.0)
            val f = ((e - 0.45) / 0.55).coerceIn(0.0, 1.0)
            val r = (s1[0] + f * (255 - s1[0])).toInt()
            val g = (s1[1] + f * (255 - s1[1])).toInt()
            val b = (s1[2] + f * (255 - s1[2])).toInt()
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }

        /** 图例色与 overlay 色标完全一致：[0, 4, 8, 12, 16] m/s 处的 extendedSinebow 颜色。 */
        val legendColors = listOf(0f, 4f, 8f, 12f, 16f).map { m ->
            val idx = (m / 100f * 3999f + 0.5f).toInt().coerceIn(0, 3999)
            LUT[idx]
        }
    }
}

@Composable
fun ChinaMap(
    provinces: List<ProvinceShape>,
    counties: List<County>,
    bounds: MapBounds,
    highlightCodes: Set<String>,
    selectedCode: String?,
    onSelectCounty: (County) -> Unit,
    modifier: Modifier = Modifier,
    typhoons: List<Typhoon> = emptyList(),
    showTyphoons: Boolean = false,
    radarFrame: XmRadarFrame? = null,
    radarBitmap: ImageBitmap? = null,
    showCountyDots: Boolean = true,
    showCityLabels: Boolean = true,
    /** 雷达拼图模式下用高德标准地图作底图（普通气温地图不传）。 */
    gaodeTiles: GaodeTileImage? = null,
    /** 是否自绘省界。高德瓦片自带行政边界，雷达拼图页传 false 避免重复绘制。 */
    showProvinceBorders: Boolean = true,
    /** 自绘风场：按区县实况风速/风向画箭头，替代 NMC 白底风场图。 */
    showWind: Boolean = false,
    /** 实况时间（HH:mm），用于提示“全国16:01数据”。 */
    liveTimeLabel: String? = null,
    /** 新增图层：降水、云量、湿度、气压、能见度、空气质量、紫外线、阵风。 */
    layerKind: String = "temp",
    /** 自绘底图时在省界中心画省名。 */
    showProvinceNames: Boolean = true,
    /** 点击台风路径点回调（台风详情卡片用）。 */
    onSelectTyphoonPoint: (Typhoon, TyphoonPoint) -> Unit = { _, _ -> },
    /** 当前选中的单个台风 id（仅它旋转中心符号）。 */
    selectedTyphoonId: String? = null,
    /** 最大放大倍数（雷达拼图传入较小值，避免放大后盖住顶部按钮）。 */
    maxScale: Float = 8f,
    /** 当前位置经纬度（雷达页显示蓝点）。 */
    userLat: Double? = null,
    userLon: Double? = null,
) {
    val zs = rememberMapZoom(maxScale)
    val provAvg = remember(counties) { Repo.provinceTemp() }
    val proj = remember(bounds) { Projection(bounds) }
    val paths = remember(provinces, bounds) { buildPaths(provinces, proj) }
    // 省名位置：取每个省最大环的外接矩形中心（足够贴近视觉中心）。
    val provCenters = remember(provinces, bounds) {
        // 先找出广东省的外接矩形，港澳标注放到它下方海面上，避免挡住广东
        val gd = provinces.firstOrNull { it.name == "广东省" }
        val gdMinLat = gd?.rings?.flatten()?.minOfOrNull { it.second } ?: 21.5
        val gdMinLon = gd?.rings?.flatten()?.minOfOrNull { it.first } ?: 110.0
        val gdMaxLon = gd?.rings?.flatten()?.maxOfOrNull { it.first } ?: 116.5
        provinces.mapNotNull { p ->
            if (p.name == "未知") return@mapNotNull null
            if (p.name == "香港特别行政区") return@mapNotNull Triple("香港", 114.17, 22.32)
            if (p.name == "澳门特别行政区") return@mapNotNull Triple("澳门", 113.55, 22.19)
            // 内蒙古狭长、甘肃弯月形，外接矩形中心会落到省外，改用省内代表点
            if (p.name == "内蒙古自治区") return@mapNotNull Triple("内蒙古", 111.75, 41.55)
            if (p.name == "甘肃省") return@mapNotNull Triple("甘肃", 103.80, 36.05)
            val ring = p.rings.maxByOrNull { it.size } ?: return@mapNotNull null
            if (ring.isEmpty()) return@mapNotNull null
            val cLon = (ring.minOf { it.first } + ring.maxOf { it.first }) / 2.0
            val cLat = (ring.minOf { it.second } + ring.maxOf { it.second }) / 2.0
            Triple(p.name, cLon, cLat)
        }
    }
    // 每个地级市取一个代表点，用于叠加城市名标注（高德瓦片自带标注稀疏，这里补全所有市区）
    val cityLabels = remember(counties) {
        val seen = HashSet<String>()
        counties.mapNotNull { c ->
            // 港澳不单独画城市名，避免和广东省标注叠在一起
            if (c.prov.contains("香港") || c.prov.contains("澳门")) return@mapNotNull null
            val key = "${c.prov}|${c.city}"
            if (c.city.isBlank() || !seen.add(key)) null
            else {
                val short = c.city.replace(Regex("(市|地区|自治州|盟|特别行政区)$"), "")
                Triple(short, c.lon, c.lat)
            }
        }
    }

    var windRenderer by remember { mutableStateOf<WindRenderer?>(null) }
    var windFrame by remember { mutableIntStateOf(0) }
    val windBmpPaint = remember { android.graphics.Paint().apply { isFilterBitmap = true } }
    // 中央气象台台风网官方旋转 GIF（images/tf1.gif），由 AnimatedImageDrawable 原生逐帧播放
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val context = androidx.compose.ui.platform.LocalContext.current
    val typhoonSymbol = remember(context) {
        runCatching {
            val d = androidx.core.content.ContextCompat.getDrawable(context, R.raw.typhoon_symbol)
            if (android.os.Build.VERSION.SDK_INT >= 28) (d as? AnimatedImageDrawable)?.apply {
                repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                start()
            } else d
        }.getOrNull()
    }
    DisposableEffect(typhoonSymbol) {
        onDispose { if (android.os.Build.VERSION.SDK_INT >= 28) (typhoonSymbol as? AnimatedImageDrawable)?.stop() }
    }
    // 风场数据与粒子渲染全部在后台线程：二维 GFS 风矢量网格 + 粒子位图只在视野窗口变化时重定位，
    // 平移/缩放只改外层变换矩阵，手势跟手、不堆点。
    var windInfoLabel by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(showWind, bounds) {
        if (!showWind) { windRenderer = null; windInfoLabel = null; return@LaunchedEffect }
        var grid = Repo.fetchGfsWindGrid()
        var retry = 0
        while (grid == null && retry < 4) {
            delay(15000L)
            grid = Repo.fetchGfsWindGrid(true)
            retry++
        }
        if (grid != null) {
            val f = WindField(proj, grid)
            val r = withContext(Dispatchers.Default) { WindRenderer(f, proj) }
            val vp0 = zs.viewport
            val scrPx0 = if (vp0.width > 1f) min(vp0.width / proj.refW, vp0.height / proj.refH) * zs.scale else 0.72f
            val view0 = androidx.compose.ui.geometry.Rect(0f, 0f, proj.refW, proj.refH)
            withContext(Dispatchers.Default) { r.syncViewport(view0, scrPx0, density, force = true) }
            windRenderer = r
            windInfoLabel = grid.sourceLabel
            windFrame++
        }
    }
    LaunchedEffect(showWind, windRenderer) {
        val r = windRenderer ?: return@LaunchedEffect
        if (!showWind) return@LaunchedEffect
        while (true) {
            val t0 = android.os.SystemClock.uptimeMillis()
            val vp = zs.viewport
            if (vp.width > 1f && vp.height > 1f) {
                val fit = min(vp.width / proj.refW, vp.height / proj.refH)
                val scrPxPerRef = (fit * zs.scale).coerceAtLeast(0.01f)
                val cx = proj.refW / 2f - zs.offset.x / scrPxPerRef
                val cy = proj.refH / 2f - zs.offset.y / scrPxPerRef
                val viewRef = androidx.compose.ui.geometry.Rect(
                    cx - vp.width / (2f * scrPxPerRef), cy - vp.height / (2f * scrPxPerRef),
                    cx + vp.width / (2f * scrPxPerRef), cy + vp.height / (2f * scrPxPerRef),
                )
                withContext(Dispatchers.Default) {
                    r.syncViewport(viewRef, scrPxPerRef, density)
                    r.stepFrame(viewRef)
                }
                windFrame++
            }
            delay((40L - (android.os.SystemClock.uptimeMillis() - t0)).coerceAtLeast(8L))
        }
    }
    Box(modifier.clip(RoundedCornerShape(18.dp)).background(if (showWind) Color(0xFF303030) else Color(0xFF0B1526))) {
        Canvas(
            Modifier
                .fillMaxSize()
                .zoomViewport(zs)
                .pointerInput(bounds) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        // 统一数学（见 MapZoomState）：centroid 是变化前质心（Compose 源码），
                        // 锚点保持公式 = 百度 zoomMap 的 anchor，Pc/fit 全部抵消。
                        zs.onGesture(centroid, pan, zoom, Offset(size.width / 2f, size.height / 2f))
                    }
                }
                .pointerInput(counties, bounds, typhoons) {
                    detectTapGestures(
                        onDoubleTap = { tap ->
                            val c = Offset(size.width / 2f, size.height / 2f)
                            zs.zoomAt(tap, 1.5f, c)
                        },
                        onTap = { tap ->
                        // 与绘制同一套变换反算：屏幕 → 参考坐标
                        val fit = min(size.width / proj.refW, size.height / proj.refH)
                        val s = fit * zs.scale
                        val cx = size.width / 2f
                        val cy = size.height / 2f
                        val rx = (tap.x - cx - zs.offset.x) / s + proj.refW / 2f
                        val ry = (tap.y - cy - zs.offset.y) / s + proj.refH / 2f
                        // 台风路径点优先：命中则弹详情卡片
                        var hitTy: Typhoon? = null
                        var hitPt: TyphoonPoint? = null
                        var hitD = Float.MAX_VALUE
                        if (showTyphoons) {
                            typhoons.forEach { ty ->
                                ty.points.forEach { p ->
                                    val pt = proj.pt(p.lon, p.lat)
                                    val dx = (pt.x - rx) * s
                                    val dy = (pt.y - ry) * s
                                    val d = dx * dx + dy * dy
                                    if (d < hitD) { hitD = d; hitTy = ty; hitPt = p }
                                }
                            }
                        }
                        val tr = 20f * density
                        val hty = hitTy; val hpt = hitPt
                        if (showTyphoons && hty != null && hpt != null && hitD <= tr * tr) {
                            onSelectTyphoonPoint(hty, hpt)
                        } else {
                        var best: County? = null
                        var bestD = Float.MAX_VALUE
                        counties.forEach { c ->
                            val p = proj.pt(c.lon, c.lat)
                            val dx = (p.x - rx) * s
                            val dy = (p.y - ry) * s
                            val d = dx * dx + dy * dy
                            if (d < bestD) { bestD = d; best = c }
                        }
                        // 命中半径：24dp 屏幕像素
                        val maxR = 24f * density
                        if (best != null && bestD <= maxR * maxR) {
                            onSelectCounty(Repo.findCounty(best.code) ?: best)
                        }
                        }
                    }
                )
                }
        ) {
            val w = size.width
            val h = size.height
            val fit = min(w / proj.refW, h / proj.refH)
            withTransform({
                // DrawTransform.scale 的 pivot 默认是画布中心，不是原点。
                // 不传 Offset.Zero 会多出一次绕中心缩放，把整张图往左上推（放大后右下角露出来）。
                translate(w / 2f, h / 2f)
                scale(zs.scale, zs.scale, pivot = Offset.Zero)
                translate(zs.offset.x / zs.scale, zs.offset.y / zs.scale)
                scale(fit, fit, pivot = Offset.Zero)
                translate(-proj.refW / 2f, -proj.refH / 2f)
            }) {
                // 底图：旧版气温图不用高德瓦片，保持省界+温度填色；雷达等仍可用高德瓦片。
                val gt = gaodeTiles
                if (gt != null) {
                    val tl = proj.pt(gt.minLon, gt.maxLat)
                    val br = proj.pt(gt.maxLon, gt.minLat)
                    val paint = Paint().apply { colorFilter = GaodeDarkFilter }
                    drawIntoCanvas { canvas ->
                        canvas.nativeCanvas.drawBitmap(
                            gt.bitmap.asAndroidBitmap(), null,
                            android.graphics.RectF(tl.x, tl.y, br.x, br.y), paint,
                        )
                    }
                } else if (layerKind != "wind") {
                    paths.forEach { (name, path) ->
                        val t = provAvg[name]
                        drawPath(path, color = tempColor(t).copy(alpha = 0.32f))
                    }
                }
                // 雷达回波与省界共用同一投影，严格对齐（跟随缩放/平移）
                val rf = radarFrame
                val rb = radarBitmap
                if (rf != null && rb != null) {
                    val tl = proj.pt(rf.minLon, rf.maxLat)
                    val br = proj.pt(rf.maxLon, rf.minLat)
                    drawImage(
                        rb,
                        dstOffset = IntOffset(tl.x.toInt(), tl.y.toInt()),
                        dstSize = IntSize((br.x - tl.x).toInt().coerceAtLeast(1), (br.y - tl.y).toInt().coerceAtLeast(1)),
                        alpha = 0.9f,
                    )
                }
                // 当前位置蓝点：白边 + 半透明光圈
                if (userLat != null && userLon != null) {
                    val up = proj.pt(userLon, userLat)
                    val r = 5f / (fit * zs.scale) * 1.6f
                    drawCircle(Color(0x334FA8F7), radius = r * 3.2f, center = up)
                    drawCircle(Color.White, radius = r * 1.35f, center = up)
                    drawCircle(Color(0xFF2F8BFF), radius = r, center = up)
                }
                // 高德瓦片自带行政边界和地名，雷达拼图页不再自绘，避免满屏文字+每帧重绘卡顿。
                if (showProvinceBorders && gt == null && !showWind) {
                    paths.forEach { (_, path) ->
                        drawPath(path, color = Color(0x668FB4DC), style = Stroke(width = 1.2f / (fit * zs.scale)))
                    }
                }
                // 自绘底图：省名（只画省名，不画市/县名）
                if (showProvinceNames && gt == null && !showWind) drawIntoCanvas { canvas ->
                    val namePaint = android.graphics.Paint().apply {
                        color = android.graphics.Color.rgb(226, 236, 248)
                        textSize = 7.5f / fit
                        isAntiAlias = true
                        isFakeBoldText = true
                        textAlign = android.graphics.Paint.Align.CENTER
                        setShadowLayer(3f, 0f, 0f, android.graphics.Color.rgb(4, 10, 20))
                    }
                    provCenters.forEach { (name, lon, lat) ->
                        val p = proj.pt(lon, lat)
                        canvas.nativeCanvas.drawText(name, p.x, p.y, namePaint)
                    }
                }
                // 城市名标注只在无高德底图时自绘；高德瓦片已带地名，重复绘制会又糊又卡。
                if (showCityLabels && gt == null) drawIntoCanvas { canvas ->
                    val labelPaint = android.graphics.Paint().apply {
                        color = android.graphics.Color.rgb(214, 228, 244)
                        textSize = 10.5f / fit
                        isAntiAlias = true
                        textAlign = android.graphics.Paint.Align.CENTER
                        setShadowLayer(2f, 0f, 0f, android.graphics.Color.rgb(6, 12, 22))
                    }
                    cityLabels.forEach { (name, lon, lat) ->
                        val p = proj.pt(lon, lat)
                        canvas.nativeCanvas.drawText(name, p.x, p.y, labelPaint)
                    }
                }
                // 叠加雷达回波时隐藏区县温度小圆点，避免和回波混在一起（需求3）
                if (showCountyDots) {
                    counties.forEach { c ->
                        val base = layerColorOrNull(c, layerKind)?.copy(alpha = 0.9f) ?: return@forEach
                        val pt = proj.pt(c.lon, c.lat)
                        val hl = c.code in highlightCodes
                        val r = 2.6f
                        if (hl) {
                            drawCircle(Color(0xFFFFD166).copy(alpha = 0.35f), radius = r * 2.6f, center = pt)
                            drawCircle(Color(0xFFFFD166), radius = r * 1.3f, center = pt)
                        } else {
                            drawCircle(base, radius = r, center = pt)
                        }
                    }
                }
                if (showTyphoons) {
                    val px = 1f / (fit * zs.scale)
                    fun strengthColor(level: String): Color = when (level.uppercase()) {
                        "TD" -> Color(0xFFEED139)
                        "TS" -> Color(0xFF0000FF)
                        "STS" -> Color(0xFF0F8000)
                        "TY" -> Color(0xFFFE9C45)
                        "STY" -> Color(0xFFFE00FE)
                        "SUPERTY" -> Color(0xFFFE0000)
                        else -> Color(0xFF00FF03)
                    }
                    fun circleColor(tag: String): Color = when (tag.uppercase()) {
                        "30KTS" -> Color(0xFFF4D000)
                        "50KTS" -> Color(0xFFFD8B00)
                        else -> Color(0xFFFD5C1C)
                    }
                    // 风圈：四象限半径（km），照 NMC leaflet-typhoon 的经纬度换算画近似弧
                    fun drawWindCircles(p: TyphoonPoint) {
                        if (p.circles.isEmpty()) return
                        p.circles.forEachIndexed { idx, wc ->
                            val col = circleColor(wc.levelTag)
                            val radii = doubleArrayOf(wc.ne, wc.se, wc.sw, wc.nw)
                            val path = Path()
                            var first = true
                            for (q in 0 until 4) {
                                val r = radii[q]
                                if (r <= 0.0) continue
                                for (a in 0..6) {
                                    val bearing = Math.toRadians((q * 90 + a * 15).toDouble())
                                    val dLat = r / 40075.0 * 360.0 * Math.cos(bearing)
                                    val dLon = r / 40075.0 * 360.0 * Math.sin(bearing) /
                                        Math.cos(Math.toRadians(p.lat)).coerceAtLeast(0.2)
                                    val pt = proj.pt(p.lon + dLon, p.lat + dLat)
                                    if (first) { path.moveTo(pt.x, pt.y); first = false } else path.lineTo(pt.x, pt.y)
                                }
                            }
                            if (!first) {
                                path.close()
                                drawPath(path, color = col.copy(alpha = 0.30f))
                                drawPath(path, color = col, style = Stroke(width = 1f * px))
                            }
                        }
                    }
                    typhoons.forEach { ty ->
                        val pts = ty.points
                        val live = pts.filter { !it.forecast }
                        // 今年日期轴滑到末尾后，历史台风只保留出生点（点和名字），不画风圈/连线
                        val originOnly = ty.points.size == 1
                        if (!originOnly) {
                            // 风圈：只画最新实况点的风圈（与 NMC 原站一致，历史点风圈不叠加）
                            live.lastOrNull()?.let { drawWindCircles(it) }
                            // 实况线：颜色取当前点强度色，间隔 >1 天用虚线
                            for (i in 0 until live.size - 1) {
                                val a = live[i]; val b = live[i + 1]
                                val gap = b.timeMs - a.timeMs
                                val dash = if (gap > 86_400_000L) PathEffect.dashPathEffect(floatArrayOf(5f * px, 5f * px)) else null
                                drawLine(
                                    strengthColor(b.level),
                                    proj.pt(a.lon, a.lat), proj.pt(b.lon, b.lat),
                                    strokeWidth = 2f * px, cap = StrokeCap.Round, pathEffect = dash,
                                )
                            }
                        }
                        // 实况点：NMC 原站 circleMarker 半径 3（带预报）/4，填充=描边=强度色
                        live.forEachIndexed { i, p ->
                            val c = proj.pt(p.lon, p.lat)
                            val col = strengthColor(p.level)
                            val r = if (i == live.size - 1 && !originOnly) 4f else 3f
                            drawCircle(col, radius = r * px, center = c)
                        }
                        // 预报路径：红色虚线，宽 1，逐段
                        val fc = pts.filter { it.forecast }
                        if (fc.isNotEmpty()) {
                            val start = live.lastOrNull()
                            var prev = start?.let { proj.pt(it.lon, it.lat) }
                            val dash = PathEffect.dashPathEffect(floatArrayOf(5f * px, 5f * px))
                            fc.forEach { p ->
                                val c = proj.pt(p.lon, p.lat)
                                prev?.let { pv ->
                                    drawLine(Color.Red, pv, c, strokeWidth = 1.2f * px, pathEffect = dash)
                                }
                                drawCircle(strengthColor(p.level), radius = 3f * px, center = c)
                                prev = c
                            }
                        }
                        // 台风中心：官方 GIF 原生旋转，固定 20dp 居中；所有台风一律显示（含热带低压）
                        val head = live.lastOrNull()
                        val sym = typhoonSymbol
                        if (head != null && sym != null) {
                            val c = proj.pt(head.lon, head.lat)
                            // px = 每屏幕像素对应的参考坐标数，乘 10dp 得到恒定屏幕半径
                            val half = 10f * density * px
                            sym.setBounds(
                                (c.x - half).toInt(), (c.y - half).toInt(),
                                (c.x + half).toInt(), (c.y + half).toInt(),
                            )
                            drawIntoCanvas { canvas -> sym.draw(canvas.nativeCanvas) }
                        }
                        // 标签：首点中文名（右侧）
                        drawIntoCanvas { canvas ->
                            val tp = android.graphics.Paint().apply {
                                color = android.graphics.Color.WHITE
                                textSize = 11f * px
                                isAntiAlias = true
                                isFakeBoldText = true
                                setShadowLayer(3f, 0f, 0f, android.graphics.Color.BLACK)
                            }
                            live.firstOrNull()?.let { p ->
                                val c = proj.pt(p.lon, p.lat)
                                canvas.nativeCanvas.drawText(ty.cnName.ifBlank { ty.name }, c.x + 6f * px, c.y - 4f * px, tp)
                            }
                        }
                    }
                }
                // 风场：与 earth.nullschool.net 图层序一致（透明粒子丝 → 0.44 alpha 风速色层 → 细经纬网/淡省界）
                // 位图窗口本身绑定参考坐标 (destRectRef)，与地图同一 withTransform 下平移缩放。
                if (showWind) {
                    @Suppress("UNUSED_VARIABLE")
                    val tick = windFrame
                    val wr = windRenderer
                    val wb = wr?.frontBitmap
                    if (wr != null && wb != null && !wb.isRecycled) {
                        drawIntoCanvas { canvas ->
                            synchronized(wb) {
                                val dr = wr.destRectRef
                                canvas.nativeCanvas.drawBitmap(
                                    wb, null,
                                    android.graphics.RectF(dr.left, dr.top, dr.right, dr.bottom),
                                    windBmpPaint,
                                )
                            }
                        }
                    }
                    val ob = wr?.overlayBitmap
                    if (wr != null && ob != null && !ob.isRecycled) {
                        drawIntoCanvas { canvas ->
                            val dr = wr.overlayRectRef
                            canvas.nativeCanvas.drawBitmap(
                                ob, null,
                                android.graphics.RectF(dr.left, dr.top, dr.right, dr.bottom),
                                windBmpPaint,
                            )
                        }
                    }
                    val px = 1f / (fit * zs.scale)
                    for (lon in 80..130 step 10) {
                        val x = proj.x(lon.toDouble())
                        drawLine(Color(0x24B4B4B4), Offset(x, 0f), Offset(x, proj.refH), strokeWidth = 0.75f * density * px)
                    }
                    for (lat in 20..50 step 10) {
                        val y = proj.y(lat.toDouble())
                        drawLine(Color(0x24B4B4B4), Offset(0f, y), Offset(proj.refW, y), strokeWidth = 0.75f * density * px)
                    }
                    if (showProvinceBorders && gt == null) {
                        paths.forEach { (_, path) ->
                            drawPath(path, color = Color(0x38F5FAFF), style = Stroke(width = 0.85f * density * px))
                        }
                    }
                    if (showProvinceNames && gt == null) drawIntoCanvas { canvas ->
                        val namePaint = android.graphics.Paint().apply {
                            color = android.graphics.Color.argb(155, 214, 230, 248)
                            textSize = 6.2f * density * px
                            isAntiAlias = true
                            textAlign = android.graphics.Paint.Align.CENTER
                            setShadowLayer(2f * density * px, 0f, 0f, android.graphics.Color.argb(145, 6, 14, 34))
                        }
                        val skipTiny = zs.scale < 1.8f
                        provCenters.forEach { (name, lon, lat) ->
                            if (skipTiny && (name == "香港" || name == "澳门" || name == "天津市" || name == "上海市" || name == "北京市")) return@forEach
                            val shortName = name.removeSuffix("省").removeSuffix("市")
                                .replace("壮族自治区", "").replace("回族自治区", "")
                                .replace("维吾尔自治区", "").replace("自治区", "")
                            val p = proj.pt(lon, lat)
                            canvas.nativeCanvas.drawText(shortName, p.x, p.y, namePaint)
                        }
                    }
                }
            }
        }
        // 图例
        val (legendTitle, legendColors, legendText) = when (layerKind) {
            "precip" -> Triple("降水", listOf(Color(0xFFB8E6FF), Color(0xFF6FB3FF), Color(0xFF3B82F6), Color(0xFF1D4ED8), Color(0xFF7C3AED)), "0 → 50+ mm")
            "cloud" -> Triple("云量", listOf(Color(0xFF0B1526), Color(0xFF334155), Color(0xFF64748B), Color(0xFFCBD5E1), Color(0xFFF8FAFC)), "0 → 100%")
            "humidity" -> Triple("湿度", listOf(Color(0xFFB45309), Color(0xFFD97706), Color(0xFF84CC16), Color(0xFF22C55E), Color(0xFF0EA5E9)), "0 → 100%")
            "pressure" -> Triple("气压", listOf(Color(0xFF7C3AED), Color(0xFF2563EB), Color(0xFF0EA5E9), Color(0xFF22C55E), Color(0xFFF59E0B), Color(0xFFDC2626)), "980 → 1040 hPa")
            "visibility" -> Triple("能见度", listOf(Color(0xFFDC2626), Color(0xFFF59E0B), Color(0xFFFDE047), Color(0xFF86EFAC), Color(0xFF38BDF8)), "0 → 20+ km")
            "aqi" -> Triple("空气质量", listOf(Color(0xFF22C55E), Color(0xFFEAB308), Color(0xFFF97316), Color(0xFFEF4444), Color(0xFF7E22CE)), "0 → 300+")
            "uv" -> Triple("紫外线", listOf(Color(0xFF22C55E), Color(0xFFEAB308), Color(0xFFF97316), Color(0xFFEF4444), Color(0xFF7E22CE)), "0 → 11+")
            "gust" -> Triple("阵风", listOf(Color(0xFF6FB3FF), Color(0xFF4DD6A8), Color(0xFFFFD166), Color(0xFFFF9F43), Color(0xFFFF4D4D)), "0 → 90+ km/h")
            "dew" -> Triple("露点", listOf(-20.0, -10.0, 0.0, 10.0, 20.0, 30.0).map { tempColor(it) }, "-20° ~ 30°")
            "feels" -> Triple("体感", listOf(-20.0, -10.0, 0.0, 10.0, 20.0, 30.0).map { tempColor(it) }, "-20° ~ 30°")
            "wind" -> Triple("风速", WindRenderer.legendColors.map { Color(it) }, "0  4  8  12  16 m/s")
            "typhoon" -> Triple("台风", listOf(Color(0xFFFF6B6B), Color(0xFFFFD166)), "实况 / 预报")
            "radar" -> Triple("雷达", emptyList(), "")
            else -> Triple("气温", listOf(-20.0, -10.0, 0.0, 10.0, 20.0, 30.0).map { tempColor(it) }, "-20° ~ 30°")
        }
        if (layerKind != "typhoon" && layerKind != "radar") {
            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xCC0A1322))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(legendTitle, color = AtlasColors.textDim, fontSize = 11.sp)
                Spacer(Modifier.width(6.dp))
                legendColors.forEach { c ->
                    Box(Modifier.padding(horizontal = 2.dp).size(14.dp, 10.dp).clip(RoundedCornerShape(3.dp)).background(c))
                }
                Spacer(Modifier.width(4.dp))
                Text(legendText, color = AtlasColors.textDim, fontSize = 11.sp)
            }
        }
        if (zs.isZoomed) {
            Text(
                "复位",
                color = AtlasColors.textDim, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                    .clip(RoundedCornerShape(8.dp)).background(Color(0xCC0A1322))
                    .clickable { zs.reset() }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
        if (layerKind != "typhoon") {
            Text(
                if (layerKind == "wind") "全国风场 · GFS 10m 风矢量 · 流线吹向为风的去向"
                else if (layerKind == "gust") "箭头指向风的去向 · 颜色为风速"
                else if (layerKind == "radar") "小米天气省级雷达 · 蓝点为当前位置"
                else "点击小点查看该区县的天气 · 全国${liveTimeLabel?.takeIf { it.isNotBlank() } ?: "实时"}数据",
                color = AtlasColors.textDim.copy(alpha = 0.7f),
                fontSize = 10.sp,
                modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
            )
        }
    }
}

/** 已解码 ImageBitmap 的 LRU：整段时间轴一次性预解码进内存，拖动/播放时切帧零等待。 */
private const val DECODED_CACHE_CAP = 192
private val decodedFrameCache = object : LinkedHashMap<String, ImageBitmap>(32, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = size > DECODED_CACHE_CAP
}
private val decodedFrameLock = Any()

private fun putDecodedFrame(key: String, value: ImageBitmap) {
    synchronized(decodedFrameLock) { decodedFrameCache[key] = value }
}
private fun getDecodedFrame(key: String): ImageBitmap? = synchronized(decodedFrameLock) { decodedFrameCache[key] }

/** 帧 URL 的降级候选：低清缺失时依次尝试中清、原图（新帧刚发布时可能还没有低清版本）。 */
private fun frameUrlCandidates(url: String): List<String> {
    val clean = url.substringBefore("?")
    val out = LinkedHashSet<String>()
    out.add(clean)
    if (clean.contains("/small/")) {
        out.add(clean.replace("/small/", "/medium/"))
        out.add(clean.replace("/small/", "/"))
    }
    return out.toList()
}

private suspend fun decodeFrameBytes(bytes: ByteArray, key: String = ""): ImageBitmap? =
    withContext(Dispatchers.Default) {
        val opts = BitmapFactory.Options()
        // 云图/气温图是 JPG，没有透明通道，RGB_565 解码内存直接减半。
        if (key.endsWith(".jpg", true) || key.endsWith(".jpeg", true)) opts.inPreferredConfig = Bitmap.Config.RGB_565
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
    }

/** 先查内存/磁盘缓存，未命中再下载；低清缺失时回退中清/原图。 */
private suspend fun loadFrameBytes(url: String, persist: Boolean): ByteArray? {
    val key = url.substringBefore("?")
    Repo.memBytes(key)?.let { return it }
    val cached = withContext(Dispatchers.IO) { Repo.cachedBytes(key) }
    if (cached != null) return cached
    for (u in frameUrlCandidates(key)) {
        val b = withContext(Dispatchers.IO) { Repo.fetchBytes(u, persistImg = persist) }
        if (b != null) return b
    }
    return null
}

/** 把时间轴上的所有帧一次性并发下载并解码进内存 LRU；解码不再串行，拖动时当前帧不必排队。 */
suspend fun preloadDecodedFrames(urls: List<String>, persist: Boolean = false) {
    val keys = urls.map { it.substringBefore("?") }.filter { it.isNotBlank() }.distinct()
    if (keys.isEmpty()) return
    val sem = kotlinx.coroutines.sync.Semaphore(4)
    kotlinx.coroutines.coroutineScope {
        keys.forEach { key ->
            launch(Dispatchers.IO) {
                if (getDecodedFrame(key) != null) return@launch
                sem.withPermit {
                    if (getDecodedFrame(key) != null) return@withPermit
                    val bytes = loadFrameBytes(key, persist = persist) ?: return@withPermit
                    val decoded = runCatching { decodeFrameBytes(bytes, key) }.getOrNull() ?: return@withPermit
                    putDecodedFrame(key, decoded)
                }
            }
        }
    }
}

/** 图片加载结果：bitmap 是当前显示图（加载新帧期间保留上一张），loadedKey 表示当前帧是否已就绪。 */
class RemoteFrameImage(val bitmap: ImageBitmap?, val loadedKey: String?)

/**
 * 加载网络图片为 ImageBitmap（用于雷达拼图 / 云图）。所有读盘和解码都放到 IO，不在主线程阻塞。
 */
@Composable
fun rememberRemoteBitmapState(url: String?, persist: Boolean = true): RemoteFrameImage {
    // 不按 url 重置：切帧时先保留上一张已解码的图，新图解码完再替换。
    // 否则每一帧都会先回到 null，界面闪一下「图片加载中…」（雷达/云图播放时每帧闪）。
    var bmp by remember { mutableStateOf<ImageBitmap?>(null) }
    var loadedKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(url) {
        if (url == null) return@LaunchedEffect
        val key = url.substringBefore("?")
        // 第一优先：已解码位图 LRU。命中直接交换引用，零 IO 零解码，快滑跟手。
        val hit = getDecodedFrame(key)
        if (hit != null) { bmp = hit; loadedKey = key; return@LaunchedEffect }
        // 磁盘/内存命中直接解码返回，不再等待。
        val cached = withContext(Dispatchers.IO) { Repo.cachedBytes(url) }
        if (cached != null) {
            val decoded = runCatching { decodeFrameBytes(cached, key) }.getOrNull()
            if (decoded != null) { putDecodedFrame(key, decoded); bmp = decoded; loadedKey = key; return@LaunchedEffect }
        }
        // 未命中才下载；下载和解码都在 IO 里完成
        val loaded = withContext(Dispatchers.IO) {
            val bytes = loadFrameBytes(url, persist) ?: return@withContext null
            val decoded = try { decodeFrameBytes(bytes, key) } catch (e: Exception) { null }
            if (decoded == null) runCatching { Repo.invalidateCached(url) }
            else if (persist) runCatching { Repo.rememberFrame(url) }
            decoded
        }
        if (loaded != null) { putDecodedFrame(key, loaded); bmp = loaded; loadedKey = key }
    }
    return RemoteFrameImage(bmp, loadedKey)
}

@Composable
fun rememberRemoteBitmap(url: String?, persist: Boolean = true): ImageBitmap? =
    rememberRemoteBitmapState(url, persist).bitmap

/**
 * 小米全国雷达叠加层：与气温地图共用 ChinaMap 投影与省界，
 * 回波按经纬度包围盒叠加，支持逐帧播放/时间轴（需求3）。
 */
@Composable
fun XmRadarMapLayer(
    counties: List<County>,
    bounds: MapBounds,
    highlightCodes: Set<String>,
    selectedCode: String?,
    onSelectCounty: (County) -> Unit,
    modifier: Modifier = Modifier,
    onFrameIndex: (Int) -> Unit = {},
    onTimeline: (List<RadarTimelineFrame>) -> Unit = {},
) {
    // 时间轴帧：当前时间前后 6 分钟内用小米雷达，其余时间全部用国家气象网拼图（含缓存）。
    var frames by remember { mutableStateOf<List<RadarTimelineFrame>>(emptyList()) }
    var index by remember { mutableStateOf(0) }
    var playing by remember { mutableStateOf(true) }
    var newestFirst by remember { mutableStateOf(true) }
    var loading by remember { mutableStateOf(true) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val zs = rememberMapZoom(maxScale = 4f)
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        Repo.setRadarPageActive(true)
        onDispose { Repo.setRadarPageActive(false) }
    }

    fun buildTimeline(list: List<RadarFrame>): List<RadarTimelineFrame> = buildRadarTimeline(list)

    LaunchedEffect(Repo.frameVersion) {
        // 先用已缓存的多天雷达帧立即出图，再后台刷新实时列表；避免每次进入都等网络十几秒
        val cached = withContext(Dispatchers.IO) {
            runCatching { Repo.mediaNmcRadarFrames(ctx) }.getOrDefault(emptyList())
        }
        if (cached.isNotEmpty()) {
            frames = buildTimeline(cached)
            index = frames.lastIndex.coerceAtLeast(0)
            loading = false
            frames.getOrNull(index)?.let { f -> withContext(Dispatchers.IO) { Repo.fetchBytes(f.url) } }
        }
        val live = withContext(Dispatchers.IO) {
            runCatching { Repo.fetchRadarFrames() }.getOrDefault(emptyList())
        }
        if (live.isNotEmpty()) {
            // 页面会给出约 240 帧（一天），但缓存任务只保存最近 96 帧（约 10 小时）。
            // 只把会缓存的最近 96 帧放进时间轴，其余帧交给已落盘的缓存，避免翻到未缓存帧时逐页等下载。
            val smallLive = live.map { it.copy(url = if (it.url.contains("/medium/")) it.url.replace("/medium/", "/small/") else it.url) }
                .map { it.copy(url = it.url.substringBefore("?")) }
                .distinctBy { it.url }
            // cached 在前：开启超清雷达缓存时缓存帧是原图，同一时刻去重保留高清帧
            val merged = buildTimeline((cached + smallLive).distinctBy { it.url })
            frames = merged
            index = merged.lastIndex.coerceAtLeast(0)
            if (cached.isEmpty()) { loading = false }
            // 与云图一致：缓存交给后台按序补齐，不在进入页面时再开一路并发预取抢 IO
            Repo.scheduleRadarCache(ctx, smallLive.distinctBy { it.url })
        } else if (cached.isEmpty()) {
            loading = false
        }
    }
    val cur = frames.getOrNull(index)
    LaunchedEffect(index, frames) { onFrameIndex(index) }
    LaunchedEffect(frames) { onTimeline(frames) }
    val xmState = rememberRemoteBitmapState(cur?.xm?.url)
    val nmcState = rememberRemoteBitmapState(cur?.nmc?.url)
    val xmBitmap = xmState.bitmap
    val nmcBitmap = nmcState.bitmap
    // 进入页面后一次性把全部帧下载并解码进内存，之后连续切帧不再读盘/解码。
    LaunchedEffect(frames.map { it.url }) {
        preloadDecodedFrames(frames.mapNotNull { it.url }.filter { it.isNotBlank() })
    }
    LaunchedEffect(playing, frames.size) {
        if (!playing || frames.size <= 1) return@LaunchedEffect
        while (playing) {
            delay(700)
            index = if (newestFirst) (index - 1 + frames.size) % frames.size else (index + 1) % frames.size
        }
    }

    Column(modifier) {
        Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(18.dp)).background(Color(0xFF0B1526))) {
            val c = cur
            if (c?.xm != null) {
                ChinaMap(
                    provinces = Repo.provinces,
                    counties = counties,
                    bounds = bounds,
                    highlightCodes = highlightCodes,
                    selectedCode = selectedCode,
                    onSelectCounty = onSelectCounty,
                    radarFrame = c.xm,
                    radarBitmap = xmBitmap,
                    showCountyDots = false,
                    showCityLabels = false,
                    showProvinceBorders = true,
                    showProvinceNames = true,
                    gaodeTiles = null,
                    maxScale = 4f,
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(18.dp)),
                )
            } else if (c?.nmc != null && nmcBitmap != null) {
                androidx.compose.foundation.Image(
                    bitmap = nmcBitmap,
                    contentDescription = "全国雷达拼图",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .zoomViewport(zs)
                        .pointerInput(Unit) {
                            detectTransformGestures { centroid, panDelta, zoomDelta, _ ->
                                zs.onGesture(centroid, panDelta, zoomDelta, Offset(size.width / 2f, size.height / 2f))
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(onDoubleTap = { tap ->
                                zs.zoomAt(tap, 1.5f, Offset(size.width / 2f, size.height / 2f))
                            })
                        }
                        .graphicsLayer {
                            scaleX = zs.scale; scaleY = zs.scale
                            translationX = zs.offset.x; translationY = zs.offset.y
                        },
                )
            }
            if (loading) {
                Text("正在获取全国雷达…", color = AtlasColors.text, fontSize = 13.sp,
                    modifier = Modifier.align(Alignment.TopCenter).padding(10.dp)
                        .clip(RoundedCornerShape(8.dp)).background(Color(0xCC0A1322)).padding(8.dp))
            } else if (cur != null && cur.nmc != null && nmcBitmap == null) {
                Text("图片加载中…", color = AtlasColors.textDim, fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.Center))
            }
            val shown = cur != null && (if (cur.xm != null) xmBitmap != null else nmcBitmap != null)
            if (shown) {
                Text(
                    java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(cur.epoch * 1000L)),
                    color = AtlasColors.text, fontSize = 11.sp,
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                        .clip(RoundedCornerShape(8.dp)).background(Color(0xCC0A1322)).padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            if (zs.isZoomed) {
                Text(
                    "复位", color = AtlasColors.textDim, fontSize = 10.sp,
                    modifier = Modifier.align(Alignment.TopEnd).padding(10.dp)
                        .clip(RoundedCornerShape(8.dp)).background(Color(0xCC0A1322))
                        .clickable { zs.reset() }.padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
        if (frames.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill(if (playing) "暂停" else "播放", playing, { playing = !playing })
                Spacer(Modifier.width(8.dp))
                if (frames.size > 1) {
                    val last = frames.lastIndex
                    // 默认新→旧：滑块最左是最新帧；点击后旧→新：滑块最左是最旧帧。
                    val ordered = if (newestFirst) frames.indices.toList().reversed()
                    else frames.indices.toList()
                    val sliderIndex = ordered.indexOf(index.coerceIn(0, last)).coerceAtLeast(0)
                    androidx.compose.material3.Slider(
                        value = sliderIndex.toFloat(),
                        onValueChange = { v ->
                            index = ordered[v.toInt().coerceIn(0, last)]
                            playing = false
                        },
                        valueRange = 0f..last.coerceAtLeast(1).toFloat(),
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (frames.size > 1) {
                    Spacer(Modifier.width(8.dp))
                    Pill(if (newestFirst) "新→旧" else "旧→新", false, {
                        newestFirst = !newestFirst
                        playing = false
                    })
                }
            }
        }
    }
}

/** 雷达时间轴帧：小米回波（叠加在自绘底图上）或国家气象网整幅拼图。 */
data class RadarTimelineFrame(
    val epoch: Long,
    val source: String,
    val xm: XmRadarFrame?,
    val nmc: RadarFrame?,
    val timeLabel: String,
) {
    val url: String get() = xm?.url ?: nmc?.url ?: ""
}

/** 国家气象网雷达帧时间（秒）：优先 data-time（MM/dd HH:mm，北京时间），否则用文件名 UTC+8。 */
fun nmcRadarEpochOf(f: RadarFrame): Long = Repo.nmcRadarEpochOf(f)

/** 雷达时间轴构建：当前时间前后 6 分钟内用小米雷达，其余时间全部用国家气象网拼图（含缓存）。 */
fun buildRadarTimeline(list: List<RadarFrame>, xmList: List<XmRadarFrame> = emptyList()): List<RadarTimelineFrame> {
    val out = LinkedHashMap<String, RadarTimelineFrame>()
    list.forEach { f ->
        val ep = nmcRadarEpochOf(f)
        val key = "nmc:${ep / 360}"
        if (key !in out) out[key] = RadarTimelineFrame(
            epoch = ep, source = "国家气象网", xm = null, nmc = f,
            timeLabel = SimpleDateFormat("MM/dd HH:mm", Locale.CHINA).format(Date(ep * 1000)),
        )
    }
    if (xmList.isNotEmpty()) {
        val now = System.currentTimeMillis() / 1000
        val near = xmList.filter { kotlin.math.abs(it.epoch - now) <= 360L }
            .sortedByDescending { it.epoch }
        if (near.isNotEmpty()) {
            // 去掉与小米帧同一时段（±6 分钟）的 NMC 帧，避免时间轴出现两张同一时刻的图
            val xmEpochs = near.map { it.epoch }
            out.values.filter { it.nmc != null && xmEpochs.any { e -> kotlin.math.abs(e - it.epoch) <= 360L } }
                .forEach { out.remove("nmc:${it.epoch / 360}") }
            near.forEach { f ->
                out["xm:${f.epoch / 360}"] = RadarTimelineFrame(
                    epoch = f.epoch, source = "小米天气", xm = f, nmc = null,
                    timeLabel = SimpleDateFormat("MM/dd HH:mm", Locale.CHINA).format(Date(f.epoch * 1000)),
                )
            }
        }
    }
    return out.values.sortedBy { it.epoch }
}

/** 雷达 / 云图图层：NMC 官方拼图，逐帧回放，支持双指缩放 / 拖动放大。 */
@Composable
fun FrameLayer(
    frames: List<RadarFrame>,
    label: String,
    modifier: Modifier = Modifier,
    startAtLatest: Boolean = true,
    showControls: Boolean = true,
    onFrameIndex: (Int) -> Unit = {},
) {
    var index by remember(frames.map { it.url }) {
        mutableStateOf(if (startAtLatest && frames.isNotEmpty()) frames.lastIndex.coerceAtLeast(0) else 0)
    }
    var newestFirst by remember { mutableStateOf(true) }
    // 当前帧索引上报，供下载菜单保存「当前帧」
    LaunchedEffect(index, frames) { onFrameIndex(index) }
    var playing by remember { mutableStateOf(false) }
    val zs = rememberMapZoom(maxScale = 4f)

    if (frames.isEmpty()) {
        Box(modifier.clip(RoundedCornerShape(18.dp)).background(Color(0xFF0B1526)), contentAlignment = Alignment.Center) {
            Text("正在获取$label…", color = AtlasColors.textDim, fontSize = 13.sp)
        }
        return
    }
    val frame = frames.getOrNull(index) ?: frames.first()
    val state = rememberRemoteBitmapState(frame.url)
    val bmp = state.bitmap
    // 进入页面后一次性把全部帧下载并解码进内存，之后连续切帧不再读盘/解码。
    LaunchedEffect(frames.map { it.url }) {
        preloadDecodedFrames(frames.map { it.url })
    }

    LaunchedEffect(playing, frames.size) {
        if (!playing || frames.isEmpty()) return@LaunchedEffect
        while (playing) {
            kotlinx.coroutines.delay(700)
            index = if (newestFirst) (index - 1 + frames.size) % frames.size else (index + 1) % frames.size
        }
    }
    Column(modifier) {
        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0B1526)),
            contentAlignment = Alignment.Center
        ) {
            val display = bmp
            if (display != null) {
                androidx.compose.foundation.Image(
                    bitmap = display,
                    contentDescription = label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .zoomViewport(zs)
                        .pointerInput(Unit) {
                            detectTransformGestures { centroid, panDelta, zoomDelta, _ ->
                                // graphicsLayer: screen = C + translation + scale*(p-C)，Pc=C，符合统一公式。
                                zs.onGesture(centroid, panDelta, zoomDelta, Offset(size.width / 2f, size.height / 2f))
                            }
                        }
                        .pointerInput(Unit) {
                            detectTapGestures(
                                onDoubleTap = { tap ->
                                    zs.zoomAt(tap, 1.5f, Offset(size.width / 2f, size.height / 2f))
                                }
                            )
                        }
                        .graphicsLayer {
                            scaleX = zs.scale
                            scaleY = zs.scale
                            translationX = zs.offset.x
                            translationY = zs.offset.y
                        }
                )
            } else {
                Text("图片加载中…", color = AtlasColors.textDim, fontSize = 13.sp)
            }
            if (display != null) {
                Text(
                    frame.time + if (zs.scale > 1f) " · ${"%.1f".format(zs.scale)}x" else "",
                    color = AtlasColors.text,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xCC0A1322))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            if (zs.isZoomed) {
                Text(
                    "复位",
                    color = AtlasColors.textDim, fontSize = 10.sp,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xCC0A1322))
                        .clickable { zs.reset() }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
        if (showControls) {
            Spacer(Modifier.height(8.dp))
            if (frames.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Pill(if (playing) "暂停" else "播放", playing, { playing = !playing })
                    Spacer(Modifier.width(8.dp))
                    val last = frames.lastIndex.coerceAtLeast(0)
                    // 默认新→旧：滑块最左是最新帧；点击后旧→新：滑块最左是最旧帧。
                    val ordered = if (newestFirst) frames.indices.toList().reversed()
                    else frames.indices.toList()
                    val sliderIndex = ordered.indexOf(index.coerceIn(0, last)).coerceAtLeast(0)
                    androidx.compose.material3.Slider(
                        value = sliderIndex.toFloat(),
                        onValueChange = { v ->
                            index = ordered[v.toInt().coerceIn(0, last)]
                            playing = false
                        },
                        valueRange = 0f..last.coerceAtLeast(1).toFloat(),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Pill(if (newestFirst) "新→旧" else "旧→新", false, {
                        newestFirst = !newestFirst
                        playing = false
                    })
                }
            }
        }
    }
}
