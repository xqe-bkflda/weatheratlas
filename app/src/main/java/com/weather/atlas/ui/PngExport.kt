package com.weather.atlas.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import com.weather.atlas.data.County
import com.weather.atlas.data.MapBounds
import com.weather.atlas.data.ProvinceShape
import com.weather.atlas.data.Repo
import com.weather.atlas.data.Typhoon
import com.weather.atlas.data.TyphoonPoint
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 天气 Atlas 高级气象海报 PNG 导出。
 * 纯 Canvas 本地绘制（不联网、不逐像素循环），统一使用工程 Projection / buildPaths 保证与屏幕地图一致。
 * 版本：深色气象台海报风（#080D18 底 / #121A2B 卡片 / #5AC8FA 强调）。
 */
object PngExport {

    // ============================== 公共 API ==============================

    /**
     * 自制图层海报：气温/降水/湿度/气压/能见度/空气质量/阵风/露点/体感。
     * 尺寸 1200 × 1680（手机竖屏 5:7）。
     */
    fun buildLayerPoster(
        counties: List<County>,
        provinces: List<ProvinceShape>,
        bounds: MapBounds,
        kind: String,
        updated: String,
    ): Bitmap {
        val lay = Layout(1200, 1680)
        val u = lay.u
        val w = lay.w
        val h = lay.h
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        drawBackdrop(c, w, h, u)

        val leg = Downloads.layerLegend(kind)
        val labels = layerLabels(kind)
        val validCount = counties.count { inBounds(it, bounds) && layerColorOrNull(it, kind) != null }
        val sub = "实况观测 · " + (if (updated.isBlank()) "更新时间待同步" else "数据时间 $updated") +
            " · 有效站点 $validCount/${counties.size}"
        drawHeader(c, lay, "全国${leg.first}图", sub, "OBSERVED")

        val mapRect = lay.mapRect
        drawMapCard(c, mapRect, u)
        val geo = fitGeo(bounds, mapRect, u, padTop = 28f * u, padBottom = 20f * u, padX = 16f * u)
        val paths = buildPaths(provinces, geo.proj)
        val tints = provinceTints(counties, kind, bounds)

        clipMapStart(c, mapRect, 26f * u)
        drawSeaAndWorldLand(c, geo, bounds, mapRect, u)
        drawMapGlowInside(c, mapRect)
        drawGraticule(c, geo, bounds, mapRect, u)
        drawProvinceFills(c, paths, geo, u, tints)
        drawProvinceBorders(c, paths, geo, u, strong = true)
        // 省名不显示，避免与密集站点重叠（用户要求）
        if (validCount > 0) {
            drawLayerDots(c, counties, kind, bounds, geo, mapRect, u)
        } else {
            drawEmptyState(c, mapRect, u, "暂无观测数据", "当前图层缺少有效站点 · 请稍后刷新")
        }
        clipMapEnd(c)

        // 地图角标
        val badgeP = tp(16.5f * u, 0xFFDCE9FA.toInt(), bold = true)
        val srcText = ellipsize("数据来源 · 全国气象观测站网", badgeP, mapRect.width() * 0.42f)
        drawPill(c, srcText, mapRect.left + 26f * u, mapRect.top + 28f * u, 34f * u, u, badgeP,
            0xCC0C1626.toInt(), 0x335F86B5.toInt(), dot = ACCENT)
        val timeText = ellipsize(
            if (updated.isBlank()) "更新时间 —" else "更新 $updated",
            badgeP, mapRect.width() * 0.32f,
        )
        drawPill(c, timeText, mapRect.right - 26f * u, mapRect.top + 28f * u, 34f * u, u, badgeP,
            0xCC0C1626.toInt(), 0x335F86B5.toInt(), alignRight = true, dot = ACCENT)

        drawCompass(c, mapRect.left + 52f * u, mapRect.bottom - 56f * u, 22f * u, u)

        drawLegendCard(c, lay, "${leg.first} · 图例", leg.third, leg.second, labels, u)
        drawFooter(c, lay, "Weather Atlas · 数据仅供参考")
        return bmp
    }

    /**
     * 自制雷达图海报：暗色底图 + 省界 + 已解码回波位图叠加 + 时间水印 + 图例。
     * cur == null 或 curBmp == null 时只输出带标题的底图海报。
     * high = true 输出 2400 × 3360（2× 清晰）。
     */
    @Suppress("UNUSED_PARAMETER")
    fun buildRadarPoster(
        ctx: Context,
        counties: List<County>,
        provinces: List<ProvinceShape>,
        bounds: MapBounds,
        cur: RadarTimelineFrame?,
        curBmp: Bitmap?,
        timeLabel: String,
        high: Boolean,
    ): Bitmap {
        val w = if (high) 2400 else 1200
        val h = if (high) 3360 else 1680
        val lay = Layout(w, h)
        val u = lay.u
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        drawBackdrop(c, w, h, u)

        val label = timeLabel.trim().ifBlank { cur?.timeLabel?.trim().orEmpty() }
        val sub = if (label.isBlank()) "组合反射率拼图 · 等待雷达帧"
        else "组合反射率拼图 · 观测时间 $label"
        drawHeader(c, lay, "全国雷达回波图", sub, if (high) "RADAR · 2K" else "RADAR MOSAIC")

        val mapRect = lay.mapRect
        drawMapCard(c, mapRect, u)
        val geo = fitGeo(bounds, mapRect, u, padTop = 28f * u, padBottom = 20f * u, padX = 16f * u)
        val paths = buildPaths(provinces, geo.proj)
        val src = when {
            cur?.xm != null -> cur.source.ifBlank { "小米天气透明回波" }
            cur?.nmc != null -> cur.source.ifBlank { "国家气象网雷达拼图" }
            else -> "小米天气 / 国家气象网"
        }
        val hasEcho = cur != null && curBmp != null && !curBmp.isRecycled && curBmp.width > 0 && curBmp.height > 0

        clipMapStart(c, mapRect, 26f * u)
        drawSeaAndWorldLand(c, geo, bounds, mapRect, u)
        drawMapGlowInside(c, mapRect)
        drawGraticule(c, geo, bounds, mapRect, u)
        drawProvinceFills(c, paths, geo, u, null)
        drawProvinceBorders(c, paths, geo, u, strong = false)
        drawStationDots(c, counties, bounds, geo, mapRect, u)

        // 回波叠加
        if (hasEcho) {
            val bm = curBmp!!
            val rp = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true; alpha = 232 }
            val xm = cur?.xm
            if (xm != null) {
                // 小米透明回波：按经纬度矩形在 Web Mercator 投影中铺放，与省界严格对齐
                val l = min(geo.X(xm.minLon), geo.X(xm.maxLon))
                val rr = max(geo.X(xm.minLon), geo.X(xm.maxLon))
                val t = min(geo.Y(xm.minLat), geo.Y(xm.maxLat))
                val b = max(geo.Y(xm.minLat), geo.Y(xm.maxLat))
                rp.alpha = 240
                c.drawBitmap(bm, null, RectF(l, t, rr, b), rp)
            } else {
                // 国家气象网整幅拼图：在地图参考范围内等比居中铺放
                val area = geo.contentRect
                val fit = min(area.width() / bm.width, area.height() / bm.height)
                val dw = bm.width * fit
                val dh = bm.height * fit
                val cl = area.left + (area.width() - dw) / 2f
                val ct = area.top + (area.height() - dh) / 2f
                rp.alpha = 244
                c.drawBitmap(bm, null, RectF(cl, ct, cl + dw, ct + dh), rp)
            }
        }

        // 回波之上再画一层省界与省名，保持可读
        drawProvinceBorders(c, paths, geo, u, strong = false)
        drawProvinceNames(c, provinces, geo, mapRect, u, 0xFFDCE9FA.toInt())

        if (cur == null) {
            val note = "未选择雷达帧 · 当前显示底图"
            val np = tp(17f * u, 0xFFD5E3F7.toInt(), bold = true)
            val nw = pillWidth(note, np, u, false)
            drawPill(c, note, mapRect.centerX() - nw / 2f, mapRect.bottom - 92f * u, 32f * u, u, np,
                0xCC0C1626.toInt(), 0x335F86B5.toInt())
        } else if (!hasEcho) {
            val note = "当前帧回波图暂缺 · 仅显示底图"
            val np = tp(17f * u, 0xFFD5E3F7.toInt(), bold = true)
            val nw = pillWidth(note, np, u, false)
            drawPill(c, note, mapRect.centerX() - nw / 2f, mapRect.bottom - 92f * u, 32f * u, u, np,
                0xCC0C1626.toInt(), 0x335F86B5.toInt())
        }
        // 时间水印（大号半透明，画在地图裁剪区内，不越过圆角）
        if (label.isNotBlank()) {
            val wmP = tp(42f * u, Color.argb(64, 232, 238, 249), bold = true, align = Paint.Align.RIGHT)
            val wm = ellipsize(label, wmP, mapRect.width() * 0.62f)
            c.drawText(wm, mapRect.right - 30f * u, mapRect.bottom - 26f * u, wmP)
        }
        clipMapEnd(c)

        // 角标
        val badgeP = tp(16.5f * u, 0xFFDCE9FA.toInt(), bold = true)
        drawPill(c, ellipsize("数据来源 · $src", badgeP, mapRect.width() * 0.42f), mapRect.left + 26f * u,
            mapRect.top + 28f * u, 34f * u, u, badgeP, 0xCC0C1626.toInt(), 0x335F86B5.toInt(), dot = ACCENT)
        val tTxt = ellipsize(if (label.isBlank()) "观测时间 —" else "观测 $label", badgeP, mapRect.width() * 0.32f)
        drawPill(c, tTxt, mapRect.right - 26f * u, mapRect.top + 28f * u, 34f * u, u, badgeP,
            0xCC0C1626.toInt(), 0x335F86B5.toInt(), alignRight = true, dot = ACCENT)
        drawCompass(c, mapRect.left + 52f * u, mapRect.bottom - 56f * u, 22f * u, u)
        if (high) {
            val hp = tp(14f * u, Color.argb(170, 143, 163, 196), bold = true, spacing = 0.1f)
            c.drawText("HIGH-RES 2400×3360 · WEATHER ATLAS", mapRect.left + 102f * u, mapRect.bottom - 48f * u, hp)
        }

        drawLegendCard(c, lay, "雷达回波强度 · dBZ", "弱回波 → 强回波", RADAR_COLORS, RADAR_LABELS, u)
        drawFooter(c, lay, "雷达回波仅供参考 · 底图：天气 Atlas 省界")
        return bmp
    }

    /**
     * 台风海报。mode = "track" 画全部轨迹（实况实线按级别着色 + 预报虚线）；
     * mode = "birth" 仅画每个台风最早实况点（按生成强度着色、按峰值大小），标明数量与名字。
     * bounds 可为全国或西北太平洋。typhoons 为空时输出「暂无台风数据」的干净海报。
     */
    fun buildTyphoonPoster(
        typhoons: List<Typhoon>,
        provinces: List<ProvinceShape>,
        bounds: MapBounds,
        mode: String,
        title: String,
    ): Bitmap = renderTyphoon(typhoons, provinces, bounds, mode, title, null, 1200, 1680, false)

    /**
     * 台风 GIF 逐帧导出：progress 0..1 表示动画进度，只把每个台风的实况路径画到该比例位置，
     * 进度 1.0 时补上预报虚线。尺寸 900 × 1200，视觉与 buildTyphoonPoster 一致。
     */
    fun buildTyphoonFrame(
        typhoons: List<Typhoon>,
        provinces: List<ProvinceShape>,
        bounds: MapBounds,
        progress: Float,
        title: String,
    ): Bitmap = renderTyphoon(typhoons, provinces, bounds, "track", title, progress, 900, 1200, true)

    // ============================== 世界陆地底图 ==============================

    private class WorldRing(
        val coords: FloatArray,
        val minLon: Float,
        val maxLon: Float,
        val minLat: Float,
        val maxLat: Float,
    )

    /** 中国（含台湾、港澳）由 china_map.json 的省级填充负责，世界底图里跳过以免重复描边。 */
    private val WORLD_EXCLUDE = setOf("China", "Taiwan", "Hong Kong S.A.R.", "Macao S.A.R")

    @Volatile
    private var worldRings: List<WorldRing>? = null
    private val worldLock = Any()

    private fun worldLand(): List<WorldRing> {
        worldRings?.let { return it }
        synchronized(worldLock) {
            worldRings?.let { return it }
            val loaded = runCatching { loadWorldLand() }.getOrNull()
            if (!loaded.isNullOrEmpty()) worldRings = loaded
            return loaded ?: emptyList()
        }
    }

    private fun loadWorldLand(): List<WorldRing> {
        val ctx = currentAppContext() ?: return emptyList()
        val text = ctx.assets.open("world_land.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val arr = JSONArray(text)
        val out = ArrayList<WorldRing>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("n").trim()
            if (name.isEmpty() || name in WORLD_EXCLUDE) continue
            val ring = obj.optJSONArray("r") ?: continue
            if (ring.length() < 3) continue
            val coords = FloatArray(ring.length() * 2)
            var minLon = Float.MAX_VALUE
            var maxLon = -Float.MAX_VALUE
            var minLat = Float.MAX_VALUE
            var maxLat = -Float.MAX_VALUE
            var ok = true
            for (j in 0 until ring.length()) {
                val pt = ring.optJSONArray(j) ?: run { ok = false; break }
                val lon = pt.optDouble(0, Double.NaN)
                val lat = pt.optDouble(1, Double.NaN)
                if (!lon.isFinite() || !lat.isFinite() || lat < -90.0 || lat > 90.0) {
                    ok = false
                    break
                }
                val flon = lon.toFloat()
                val flat = lat.toFloat()
                coords[j * 2] = flon
                coords[j * 2 + 1] = flat
                if (flon < minLon) minLon = flon
                if (flon > maxLon) maxLon = flon
                if (flat < minLat) minLat = flat
                if (flat > maxLat) maxLat = flat
            }
            if (!ok) continue
            out.add(WorldRing(coords, minLon, maxLon, minLat, maxLat))
        }
        return out
    }

    /** 优先使用 Repo 已初始化的 Application Context；尚未就绪时用 ActivityThread 反射兜底。 */
    private fun currentAppContext(): Context? {
        Repo.appContext?.let { return it }
        return runCatching {
            val cls = Class.forName("android.app.ActivityThread")
            cls.getMethod("currentApplication").invoke(null) as? Context
        }.getOrNull()
    }

    private val worldPathCache = object : LinkedHashMap<MapBounds, List<Path>>(6, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<MapBounds, List<Path>>?): Boolean = size > 6
    }

    /** 世界陆地路径（Projection 参考坐标），按 bounds 缓存；GIF 逐帧不重复建路径。 */
    private fun worldPaths(bounds: MapBounds, proj: Projection): List<Path> {
        val rings = worldLand()
        if (rings.isEmpty()) return emptyList()
        synchronized(worldPathCache) {
            worldPathCache[bounds]?.let { return it }
            val paths = ArrayList<Path>(rings.size)
            for (ring in rings) {
                if (ring.maxLon < bounds.minLon - 10.0 || ring.minLon > bounds.maxLon + 10.0 ||
                    ring.maxLat < bounds.minLat - 8.0 || ring.minLat > bounds.maxLat + 8.0
                ) continue
                val path = Path()
                val coords = ring.coords
                var i = 0
                while (i + 1 < coords.size) {
                    val x = proj.x(coords[i].toDouble())
                    val y = proj.y(coords[i + 1].toDouble())
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    i += 2
                }
                path.close()
                paths.add(path)
            }
            worldPathCache[bounds] = paths
            return paths
        }
    }

    // ============================== 配色 / 常量 ==============================

    private val ACCENT = 0xFF5AC8FA.toInt()
    private val TEXT = 0xFFE8EEF9.toInt()
    private val MUTED = 0xFF8FA3C4.toInt()
    private val BG_TOP = 0xFF0D1626.toInt()
    private val BG_MID = 0xFF0A0F1A.toInt()
    private val BG_BOT = 0xFF070B13.toInt()

    private val RADAR_COLORS = listOf(
        0xFF3B82F6.toInt(), 0xFF22C55E.toInt(), 0xFFA3E635.toInt(), 0xFFFDE047.toInt(),
        0xFFFB923C.toInt(), 0xFFEF4444.toInt(), 0xFFC026D3.toInt(),
    )
    private val RADAR_LABELS = listOf("10", "20", "30", "40", "50", "60", "65")

    private val TY_COLORS = listOf(
        0xFF3FA9F5.toInt(), 0xFF2FD47E.toInt(), 0xFFFFD23F.toInt(),
        0xFFFF8C1A.toInt(), 0xFFFF3B52.toInt(), 0xFFB44BF2.toInt(),
    )
    private val TY_LABELS = listOf("热带低压", "热带风暴", "强热带风暴", "台风", "强台风", "超强台风")

    private fun layerLabels(kind: String): List<String> = when (kind) {
        "precip" -> listOf("0–1", "1–10", "10–20", "20–50", "≥50")
        "cloud" -> listOf("0–20", "20–40", "40–60", "60–80", "80–100")
        "humidity" -> listOf("<40", "40–60", "60–75", "75–90", "≥90")
        "pressure" -> listOf("<995", "995–1005", "1005–1015", "1015–1025", "1025–1035", "≥1035")
        "visibility" -> listOf("<2", "2–5", "5–10", "10–15", "≥15")
        "aqi" -> listOf("<50", "50–100", "100–150", "150–250", "≥250")
        "uv" -> listOf("0–1", "1–3", "3–6", "6–8", "≥8")
        "gust" -> listOf("<10", "10–30", "30–50", "50–75", "≥75")
        "wind" -> listOf("0–15", "15–30", "30–45", "45–60", "≥60")
        else -> listOf("-20", "-10", "0", "10", "20", "30")
    }

    // ============================== 布局 ==============================

    private class Layout(val w: Int, val h: Int) {
        val u: Float = w / 1200f
        val margin: Float = 36f * u
        val headerTop: Float = 32f * u
        val headerBottom: Float = headerTop + 142f * u
        val mapLeft: Float = margin
        val mapRight: Float = w - margin
        val mapTop: Float = headerBottom + 20f * u
        val legendBottom: Float = h - 52f * u
        val legendTop: Float = legendBottom - 142f * u
        val legendHeight: Float = 142f * u
        val mapBottom: Float = legendTop - 18f * u
        val footerBaseline: Float = h - 16f * u
        val mapRect: RectF = RectF(mapLeft, mapTop, mapRight, mapBottom)
    }

    private class Geo(
        val proj: Projection,
        val ox: Float,
        val oy: Float,
        val scale: Float,
        val mapRect: RectF,
    ) {
        fun X(lon: Double): Float = ox + proj.x(lon) * scale
        fun Y(lat: Double): Float = oy + proj.y(lat) * scale
        val contentRect: RectF
            get() = RectF(ox, oy, ox + proj.refW * scale, oy + proj.refH * scale)
    }

    private class LabelReq(val x: Float, val y: Float, val name: String, val color: Int, val priority: Int)

    private fun fitGeo(
        bounds: MapBounds,
        mapRect: RectF,
        u: Float,
        padTop: Float,
        padBottom: Float,
        padX: Float,
    ): Geo {
        val proj = Projection(bounds)
        val availW = max(1f, mapRect.width() - 2f * padX)
        val availH = max(1f, mapRect.height() - padTop - padBottom)
        val scale = max(1e-4f, min(availW / proj.refW, availH / proj.refH))
        val cw = proj.refW * scale
        val ch = proj.refH * scale
        val ox = mapRect.left + (mapRect.width() - cw) / 2f
        val oy = mapRect.top + padTop + (availH - ch) / 2f
        return Geo(proj, ox, oy, scale, rectCopy(mapRect))
    }

    private fun rectCopy(r: RectF): RectF = RectF(r.left, r.top, r.right, r.bottom)

    private fun tp(
        size: Float,
        color: Int,
        bold: Boolean = false,
        align: Paint.Align = Paint.Align.LEFT,
        spacing: Float = 0f,
    ): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        textAlign = align
        if (spacing != 0f) letterSpacing = spacing
    }

    private fun ellipsize(text: String, paint: Paint, maxW: Float): String {
        if (text.isEmpty()) return ""
        if (maxW <= 0f) return ""
        if (paint.measureText(text) <= maxW) return text
        var lo = 0
        var hi = text.length
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (paint.measureText(text.substring(0, mid) + "…") <= maxW) lo = mid else hi = mid - 1
        }
        if (lo <= 0) return "…"
        return text.substring(0, lo).trimEnd() + "…"
    }

    private fun stamp(): String {
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
        f.timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        return f.format(Date())
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int = Color.argb(a, r, g, b)
    private fun alphaOf(c: Int): Int = Color.alpha(c)
    private fun redOf(c: Int): Int = Color.red(c)
    private fun greenOf(c: Int): Int = Color.green(c)
    private fun blueOf(c: Int): Int = Color.blue(c)

    // ============================== 背景 / 卡片 / 组件 ==============================

    private fun drawBackdrop(c: Canvas, w: Int, h: Int, u: Float) {
        val p = Paint()
        p.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(BG_TOP, BG_MID, BG_BOT), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        radialGlow(c, w * 0.86f, h * 0.08f, w * 0.62f, 0x33487FB8)
        radialGlow(c, w * 0.05f, h * 0.92f, w * 0.55f, 0x242C6E9E)
        val g = Paint(Paint.ANTI_ALIAS_FLAG)
        g.color = 0x0DFFFFFF
        g.strokeWidth = max(1f, 1f * u)
        g.style = Paint.Style.STROKE
        val step = 54f * u
        var x = step
        while (x < w) {
            c.drawLine(x, 0f, x, h.toFloat(), g)
            x += step
        }
        var y = step
        while (y < h) {
            c.drawLine(0f, y, w.toFloat(), y, g)
            y += step
        }
    }

    private fun radialGlow(c: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
        if (radius <= 0f) return
        val a = alphaOf(color)
        val r = redOf(color)
        val g = greenOf(color)
        val b = blueOf(color)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(
            cx, cy, radius,
            intArrayOf(argb(a, r, g, b), argb(0, r, g, b)), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawCircle(cx, cy, radius, p)
    }

    private fun roundCard(
        c: Canvas,
        r: RectF,
        radius: Float,
        topColor: Int,
        bottomColor: Int,
        strokeColor: Int,
        strokeWidth: Float,
    ) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                r.left, r.top, r.left, r.bottom, intArrayOf(topColor, bottomColor), null, Shader.TileMode.CLAMP,
            )
        }
        c.drawRoundRect(r, radius, radius, fill)
        if (strokeColor != 0 && strokeWidth > 0f) {
            val st = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = strokeColor
                this.strokeWidth = strokeWidth
            }
            c.drawRoundRect(r, radius, radius, st)
        }
    }

    private fun pillWidth(text: String, paint: Paint, u: Float, dot: Boolean): Float {
        val dotSpace = if (dot) 14f * u else 0f
        return paint.measureText(text) + 26f * u + dotSpace
    }

    private fun drawPill(
        c: Canvas,
        text: String,
        x: Float,
        cy: Float,
        height: Float,
        u: Float,
        paint: Paint,
        bg: Int,
        stroke: Int,
        alignRight: Boolean = false,
        dot: Int? = null,
        maxTextW: Float = 0f,
    ): RectF {
        val t = if (maxTextW > 0f) ellipsize(text, paint, maxTextW) else text
        val tw = paint.measureText(t)
        val padH = 13f * u
        val dotSpace = if (dot != null) 14f * u else 0f
        val w = tw + padH * 2f + dotSpace
        val left = if (alignRight) x - w else x
        val r = RectF(left, cy - height / 2f, left + w, cy + height / 2f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg }
        c.drawRoundRect(r, height / 2f, height / 2f, p)
        if (stroke != 0) {
            p.style = Paint.Style.STROKE
            p.strokeWidth = 1.2f * u
            p.color = stroke
            c.drawRoundRect(r, height / 2f, height / 2f, p)
        }
        var tx = left + padH
        if (dot != null) {
            val dp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dot }
            c.drawCircle(left + padH + 4f * u, cy, 4f * u, dp)
            tx += dotSpace
        }
        val base = cy - (paint.descent() + paint.ascent()) / 2f
        c.drawText(t, tx, base, paint)
        return r
    }

    private fun drawHeader(c: Canvas, lay: Layout, title: String, subtitle: String, tag: String) {
        val u = lay.u
        val l = lay.margin
        val rr = lay.w - lay.margin
        val top = lay.headerTop
        val bottom = top + 142f * u
        val cardR = RectF(l, top, rr, bottom)
        roundCard(c, cardR, 26f * u, 0xFF16223A.toInt(), 0xFF101829.toInt(), 0xFF26395A.toInt(), 1.3f * u)

        // 左侧强调竖条（渐变）
        val bar = Paint(Paint.ANTI_ALIAS_FLAG)
        bar.shader = LinearGradient(
            0f, top + 30f * u, 0f, top + 108f * u,
            intArrayOf(ACCENT, 0xFF2D7BB0.toInt()), null, Shader.TileMode.CLAMP,
        )
        c.drawRoundRect(RectF(l + 24f * u, top + 30f * u, l + 30f * u, top + 108f * u), 3f * u, 3f * u, bar)

        val eyebrow = tp(13.5f * u, 0xFF5F7A9E.toInt(), bold = true, spacing = 0.14f)
        c.drawText(
            ellipsize("WEATHER ATLAS · 气象观测海报", eyebrow, rr - 24f * u - (l + 46f * u)),
            l + 46f * u, top + 28f * u, eyebrow,
        )

        val tagP = tp(11.5f * u, 0xFF88DEFF.toInt(), bold = true, spacing = 0.12f)
        val tagRect = drawPill(c, tag, rr - 24f * u, top + 34f * u, 28f * u, u, tagP,
            0x1A5AC8FA, 0x555AC8FA, alignRight = true)

        val titleX = l + 46f * u
        val availTitle = max(60f * u, tagRect.left - 14f * u - titleX)
        val titleP = tp(45f * u, TEXT, bold = true)
        c.drawText(ellipsize(title, titleP, availTitle), titleX, top + 84f * u, titleP)

        val subP = tp(18.5f * u, MUTED)
        c.drawText(ellipsize(subtitle, subP, rr - 24f * u - titleX), titleX, top + 120f * u, subP)

        // 底部强调细线
        val hl = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f * u
            shader = LinearGradient(
                l + 26f * u, 0f, rr - 26f * u, 0f,
                intArrayOf(0x005AC8FA, 0x665AC8FA, ACCENT, 0x665AC8FA, 0x005AC8FA),
                floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f), Shader.TileMode.CLAMP,
            )
        }
        c.drawLine(l + 26f * u, bottom - 1f * u, rr - 26f * u, bottom - 1f * u, hl)
    }

    private fun drawMapCard(c: Canvas, mapRect: RectF, u: Float) {
        val outer = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0x225AC8FA
            strokeWidth = 4f * u
        }
        c.drawRoundRect(mapRect, 26f * u, 26f * u, outer)
        roundCard(c, mapRect, 26f * u, 0xFF0F1C31.toInt(), 0xFF0A1424.toInt(), 0xFF22385A.toInt(), 1.3f * u)
    }

    private fun clipMapStart(c: Canvas, rect: RectF, radius: Float) {
        val p = Path()
        p.addRoundRect(rect, radius, radius, Path.Direction.CW)
        c.save()
        c.clipPath(p)
    }

    private fun clipMapEnd(c: Canvas) {
        c.restore()
    }

    private fun drawMapGlowInside(c: Canvas, rect: RectF) {
        radialGlow(c, rect.left + rect.width() * 0.22f, rect.top + rect.height() * 0.18f, rect.width() * 0.8f, 0x222B6E9F)
        radialGlow(c, rect.right - rect.width() * 0.15f, rect.bottom - rect.height() * 0.1f, rect.width() * 0.55f, 0x18205E7A)
    }

    /** 海报底图：深蓝海面 + 周边陆地（非中国，暗青灰），网格/省界/数据随后叠加。 */
    private fun drawSeaAndWorldLand(c: Canvas, geo: Geo, bounds: MapBounds, mapRect: RectF, u: Float) {
        // 海面：低亮度深蓝柔和渐变，避免抢占数据层视觉
        val sea = Paint(Paint.ANTI_ALIAS_FLAG)
        sea.shader = LinearGradient(
            mapRect.left, mapRect.top, mapRect.right, mapRect.bottom,
            intArrayOf(0xFF0B1E33.toInt(), 0xFF0C2339.toInt(), 0xFF0D2A45.toInt()),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        c.drawRect(mapRect, sea)

        val paths = worldPaths(bounds, geo.proj)
        if (paths.isEmpty()) return
        c.save()
        c.translate(geo.ox, geo.oy)
        c.scale(geo.scale, geo.scale)
        val s = max(geo.scale, 1e-4f)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0xFF17293F.toInt()
        }
        // 陆地顶部微微提亮，接近气象底图的层次感
        fill.shader = LinearGradient(
            0f, 0f, 0f, geo.proj.refH,
            intArrayOf(0xFF1B3049.toInt(), 0xFF17293F.toInt(), 0xFF13243A.toInt()),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
        )
        for (path in paths) c.drawPath(path, fill)
        fill.shader = null
        val coast = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            color = argb(88, 94, 142, 184)
            strokeWidth = 1.1f * u / s
        }
        for (path in paths) c.drawPath(path, coast)
        c.restore()
    }

    private fun drawCompass(c: Canvas, cx: Float, cy: Float, r: Float, u: Float) {
        val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb(170, 9, 17, 30) }
        c.drawCircle(cx, cy, r, bgP)
        val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = argb(120, 90, 200, 250)
            strokeWidth = 1.2f * u
        }
        c.drawCircle(cx, cy, r, ringP)
        val north = Path().apply {
            moveTo(cx, cy - r * 0.62f)
            lineTo(cx - r * 0.2f, cy + r * 0.08f)
            lineTo(cx + r * 0.2f, cy + r * 0.08f)
            close()
        }
        c.drawPath(north, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT })
        val south = Path().apply {
            moveTo(cx, cy + r * 0.62f)
            lineTo(cx - r * 0.2f, cy - r * 0.08f)
            lineTo(cx + r * 0.2f, cy - r * 0.08f)
            close()
        }
        c.drawPath(south, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb(128, 143, 163, 196) })
        val nP = tp(12f * u, MUTED, bold = true, align = Paint.Align.CENTER)
        c.drawText("N", cx, cy - r - 5f * u, nP)
    }

    private fun drawEmptyState(c: Canvas, mapRect: RectF, u: Float, big: String, small: String) {
        val cx = mapRect.centerX()
        val cy = mapRect.top + mapRect.height() * 0.5f
        val cw = min(mapRect.width() * 0.76f, 720f * u)
        val ch = 190f * u
        val r = RectF(cx - cw / 2f, cy - ch / 2f, cx + cw / 2f, cy + ch / 2f)
        val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb(220, 12, 22, 38) }
        c.drawRoundRect(r, 24f * u, 24f * u, bg)
        val st = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = argb(100, 90, 200, 250)
            strokeWidth = 1.6f * u
        }
        c.drawRoundRect(r, 24f * u, 24f * u, st)
        val icY = cy - 50f * u
        val icP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = argb(210, 90, 200, 250)
            strokeWidth = 2.2f * u
        }
        c.drawCircle(cx, icY, 20f * u, icP)
        val lnP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = argb(210, 90, 200, 250)
            strokeWidth = 2.2f * u
            strokeCap = Paint.Cap.ROUND
        }
        c.drawLine(cx - 8f * u, icY, cx + 8f * u, icY, lnP)

        val bigP = tp(32f * u, TEXT, bold = true, align = Paint.Align.CENTER)
        c.drawText(ellipsize(big, bigP, cw - 40f * u), cx, cy + 22f * u, bigP)
        val smallP = tp(18f * u, MUTED, align = Paint.Align.CENTER)
        c.drawText(ellipsize(small, smallP, cw - 48f * u), cx, cy + 58f * u, smallP)
    }

    private fun drawLegendCard(
        c: Canvas,
        lay: Layout,
        title: String,
        rightNote: String,
        colors: List<Int>,
        labels: List<String>,
        u: Float,
    ) {
        if (colors.isEmpty()) return
        val l = lay.margin
        val r = lay.w - lay.margin
        val top = lay.legendTop
        val bottom = lay.legendBottom
        val card = RectF(l, top, r, bottom)
        roundCard(c, card, 22f * u, 0xFF131E32.toInt(), 0xFF0F1829.toInt(), 0xFF243A5C.toInt(), 1.3f * u)

        // 强调小竖条
        val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ACCENT }
        c.drawRoundRect(RectF(l + 24f * u, top + 22f * u, l + 28f * u, top + 44f * u), 2f * u, 2f * u, bar)

        val titleP = tp(21f * u, 0xFFDCE9FA.toInt(), bold = true)
        val titleX = l + 38f * u
        val noteP = tp(15f * u, MUTED, align = Paint.Align.RIGHT)
        val titleMaxW = max(60f * u, r - 26f * u - titleX)
        val titleDraw = ellipsize(title, titleP, titleMaxW)
        val noteMaxW = r - 26f * u - (titleX + titleP.measureText(titleDraw) + 18f * u)
        if (noteMaxW > 40f * u) {
            c.drawText(ellipsize(rightNote, noteP, noteMaxW), r - 26f * u, top + 40f * u, noteP)
        }
        c.drawText(titleDraw, titleX, top + 40f * u, titleP)

        val barX = l + 26f * u
        val barW = r - 26f * u - barX
        val barY = top + 54f * u
        val barH = 26f * u
        drawColorBar(c, barX, barY, barW, barH, colors, labels, u)
    }

    private fun drawColorBar(
        c: Canvas,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        colors: List<Int>,
        labels: List<String>,
        u: Float,
    ) {
        val n = colors.size
        val segW = w / n
        val rr = h / 2f
        val clip = Path()
        clip.addRoundRect(RectF(x, y, x + w, y + h), rr, rr, Path.Direction.CW)
        c.save()
        c.clipPath(clip)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 0 until n) {
            p.color = colors[i]
            val l = x + i * segW - if (i > 0) 0.6f * u else 0f
            val rgt = x + (i + 1) * segW + if (i < n - 1) 0.6f * u else 0f
            c.drawRect(l, y, rgt, y + h, p)
        }
        // 顶部高光让色条有玻璃质感
        val gloss = Paint(Paint.ANTI_ALIAS_FLAG)
        gloss.shader = LinearGradient(
            0f, y, 0f, y + h,
            intArrayOf(argb(52, 255, 255, 255), argb(0, 255, 255, 255)), null, Shader.TileMode.CLAMP,
        )
        c.drawRect(x, y, x + w, y + h, gloss)
        c.restore()

        val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = argb(60, 255, 255, 255)
            strokeWidth = 1.1f * u
        }
        c.drawRoundRect(RectF(x, y, x + w, y + h), rr, rr, border)

        // 分段刻度
        val tickP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = argb(140, 143, 163, 196)
            strokeWidth = 1.1f * u
        }
        for (i in 0 until n) {
            val bx = x + i * segW
            c.drawLine(bx, y - 5f * u, bx, y - 1f * u, tickP)
        }
        val lastX = x + w
        c.drawLine(lastX, y - 5f * u, lastX, y - 1f * u, tickP)

        // 数值标签（居中于各段，宽度不够时自动缩小字号）
        val labelP = tp(16.5f * u, 0xFFB9C9DF.toInt(), align = Paint.Align.CENTER)
        var maxLabelW = 0f
        for (s in labels) maxLabelW = max(maxLabelW, labelP.measureText(s))
        val maxAllowed = segW - 6f * u
        if (maxLabelW > maxAllowed && maxLabelW > 0f) {
            labelP.textSize = max(10f * u, labelP.textSize * maxAllowed / maxLabelW)
        }
        val baseY = y + h + 24f * u
        for (i in 0 until n) {
            val t = labels.getOrNull(i) ?: ""
            if (t.isEmpty()) continue
            val cx = x + (i + 0.5f) * segW
            c.drawText(t, cx, baseY, labelP)
        }
    }

    private fun drawFooter(c: Canvas, lay: Layout, rightText: String) {
        val u = lay.u
        val l = lay.margin
        val r = lay.w - lay.margin
        val leftP = tp(17f * u, MUTED)
        val rightP = tp(15f * u, argb(170, 117, 140, 174), align = Paint.Align.RIGHT)
        val left = "天气 Atlas 自制 · 生成于 ${stamp()}"
        c.drawText(ellipsize(left, leftP, lay.w * 0.56f), l, lay.footerBaseline, leftP)
        val rightMax = max(80f * u, r - l - lay.w * 0.56f - 12f * u)
        c.drawText(ellipsize(rightText, rightP, rightMax), r, lay.footerBaseline, rightP)
    }

    // ============================== 地图元素 ==============================

    private fun niceStep(span: Double): Double = when {
        span > 160.0 -> 30.0
        span > 80.0 -> 20.0
        span > 36.0 -> 10.0
        span > 18.0 -> 5.0
        span > 8.0 -> 2.0
        else -> 1.0
    }

    private fun drawGraticule(c: Canvas, geo: Geo, b: MapBounds, mapRect: RectF, u: Float) {
        val content = geo.contentRect
        val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = argb(26, 140, 180, 220)
            strokeWidth = max(1f, 1f * u)
            style = Paint.Style.STROKE
        }
        val lonLabelP = tp(13f * u, argb(110, 143, 163, 196), align = Paint.Align.CENTER)
        val latLabelP = tp(13f * u, argb(110, 143, 163, 196))
        val lonStep = niceStep(b.maxLon - b.minLon)
        val latStep = niceStep(b.maxLat - b.minLat)

        var lon = ceil(b.minLon / lonStep) * lonStep
        while (lon <= b.maxLon + 1e-6) {
            val x = geo.X(lon)
            if (x >= content.left && x <= content.right) {
                c.drawLine(x, content.top, x, content.bottom, lineP)
                if (x > mapRect.left + 30f * u && x < mapRect.right - 30f * u) {
                    val txt = if (lon >= 0) "${lon.roundToInt()}°E" else "${(-lon).roundToInt()}°W"
                    val ty = min(content.bottom + 17f * u, mapRect.bottom - 8f * u)
                    c.drawText(txt, x, ty, lonLabelP)
                }
            }
            lon += lonStep
        }
        var lat = ceil(b.minLat / latStep) * latStep
        while (lat <= b.maxLat + 1e-6) {
            val y = geo.Y(lat)
            if (y >= content.top && y <= content.bottom) {
                c.drawLine(content.left, y, content.right, y, lineP)
                if (y > content.top + 14f * u && y < content.bottom - 14f * u) {
                    val txt = if (lat >= 0) "${lat.roundToInt()}°N" else "${(-lat).roundToInt()}°S"
                    c.drawText(txt, content.left + 5f * u, y - 5f * u, latLabelP)
                }
            }
            lat += latStep
        }
    }

    private fun drawProvinceFills(
        c: Canvas,
        paths: List<Pair<String, androidx.compose.ui.graphics.Path>>,
        geo: Geo,
        u: Float,
        tints: Map<String, Int>?,
    ) {
        c.save()
        c.translate(geo.ox, geo.oy)
        c.scale(geo.scale, geo.scale)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val baseShader = LinearGradient(
            0f, 0f, 0f, geo.proj.refH,
            intArrayOf(0xFF223D5E.toInt(), 0xFF1A314F.toInt(), 0xFF14273F.toInt()),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )
        for ((_, path) in paths) {
            fill.shader = baseShader
            c.drawPath(path.asAndroidPath(), fill)
        }
        if (tints != null && tints.isNotEmpty()) {
            for ((name, path) in paths) {
                val t = tints[name] ?: continue
                fill.shader = null
                fill.color = t
                c.drawPath(path.asAndroidPath(), fill)
            }
        }
        c.restore()
    }

    private fun drawProvinceBorders(
        c: Canvas,
        paths: List<Pair<String, androidx.compose.ui.graphics.Path>>,
        geo: Geo,
        u: Float,
        strong: Boolean,
    ) {
        c.save()
        c.translate(geo.ox, geo.oy)
        c.scale(geo.scale, geo.scale)
        val s = max(geo.scale, 1e-4f)
        val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = argb(if (strong) 70 else 46, 90, 200, 250)
            strokeWidth = (if (strong) 5.4f else 3.4f) * u / s
        }
        val mid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = argb(if (strong) 215 else 150, 158, 205, 242)
            strokeWidth = 1.7f * u / s
        }
        val hair = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = argb(if (strong) 100 else 55, 235, 246, 255)
            strokeWidth = 0.7f * u / s
        }
        for ((_, path) in paths) {
            val ap = path.asAndroidPath()
            c.drawPath(ap, glow)
            c.drawPath(ap, mid)
            c.drawPath(ap, hair)
        }
        c.restore()
    }

    private fun shortProvince(name: String): String {
        var s = name.trim()
        val suffixes = listOf(
            "特别行政区", "维吾尔自治区", "壮族自治区", "回族自治区", "自治区", "省", "市",
        )
        for (suf in suffixes) {
            if (s.endsWith(suf) && s.length > suf.length) {
                s = s.removeSuffix(suf)
                break
            }
        }
        return s
    }

    private fun drawProvinceNames(
        c: Canvas,
        provinces: List<ProvinceShape>,
        geo: Geo,
        mapRect: RectF,
        u: Float,
        color: Int,
    ) {
        // 宽幅底图上中国省区只占一部分，字号略降；屏幕面积小的省名自动让位，避免重叠
        val wide = geo.proj.b.maxLon - geo.proj.b.minLon >= 80.0
        val p = tp((if (wide) 15f else 19f) * u, color, bold = true, align = Paint.Align.CENTER)
        p.setShadowLayer(3.2f * u, 0f, 1.6f * u, 0xC0000000.toInt())
        val centers = Downloads.exportProvCenters(provinces).toMutableList()
        val sizeBy = provinces.associate { pr ->
            var area = 0.0
            for (ring in pr.rings) {
                if (ring.size < 3) continue
                var minLonD = Double.MAX_VALUE; var maxLonD = -Double.MAX_VALUE
                var minLatD = Double.MAX_VALUE; var maxLatD = -Double.MAX_VALUE
                for ((lo, la) in ring) {
                    if (lo < minLonD) minLonD = lo; if (lo > maxLonD) maxLonD = lo
                    if (la < minLatD) minLatD = la; if (la > maxLatD) maxLatD = la
                }
                area = max(area, (maxLonD - minLonD) * (maxLatD - minLatD))
            }
            pr.name to area
        }
        centers.sortByDescending { sizeBy[it.first] ?: 0.0 }
        val used = ArrayList<RectF>()
        for ((rawName, lon, lat) in centers) {
            val name = shortProvince(rawName)
            if (name.isBlank() || name == "未知") continue
            val x = geo.X(lon)
            val y = geo.Y(lat)
            if (!mapRect.contains(x, y)) continue
            if (x < mapRect.left + 20f * u || x > mapRect.right - 20f * u) continue
            if (y < mapRect.top + 56f * u || y > mapRect.bottom - 16f * u) continue
            val tw = p.measureText(name)
            val r = RectF(x - tw / 2f - 4f * u, y - 16f * u, x + tw / 2f + 4f * u, y + 6f * u)
            if (used.any { r.left < it.right && r.right > it.left && r.top < it.bottom && r.bottom > it.top }) continue
            used.add(r)
            c.drawText(name, x, y, p)
        }
    }

    private fun drawStationDots(
        c: Canvas,
        counties: List<County>,
        bounds: MapBounds,
        geo: Geo,
        mapRect: RectF,
        u: Float,
    ) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb(72, 190, 220, 250) }
        val r = max(0.8f, 1.0f * u)
        for (co in counties) {
            if (!inBounds(co, bounds)) continue
            val x = geo.X(co.lon)
            val y = geo.Y(co.lat)
            if (x < mapRect.left + 4f * u || x > mapRect.right - 4f * u) continue
            if (y < mapRect.top + 4f * u || y > mapRect.bottom - 4f * u) continue
            c.drawCircle(x, y, r, p)
        }
    }

    private fun inBounds(c: County, b: MapBounds): Boolean =
        c.lon.isFinite() && c.lat.isFinite() &&
            c.lon >= b.minLon && c.lon <= b.maxLon && c.lat >= b.minLat && c.lat <= b.maxLat

    private fun provinceTints(counties: List<County>, kind: String, bounds: MapBounds): Map<String, Int> {
        val acc = HashMap<String, LongArray>()
        for (co in counties) {
            if (!inBounds(co, bounds)) continue
            val col = layerColorOrNull(co, kind) ?: continue
            val argb = col.toArgb()
            val a = acc.getOrPut(co.prov) { LongArray(4) }
            a[0] += redOf(argb).toLong()
            a[1] += greenOf(argb).toLong()
            a[2] += blueOf(argb).toLong()
            a[3] += 1L
        }
        val out = HashMap<String, Int>()
        for ((k, v) in acc) {
            val n = v[3].coerceAtLeast(1L)
            out[k] = argb(76, (v[0] / n).toInt(), (v[1] / n).toInt(), (v[2] / n).toInt())
        }
        return out
    }

    private fun drawLayerDots(
        c: Canvas,
        counties: List<County>,
        kind: String,
        bounds: MapBounds,
        geo: Geo,
        mapRect: RectF,
        u: Float,
    ) {
        val dotR = 2.0f * u
        val haloP = Paint(Paint.ANTI_ALIAS_FLAG)
        val coreP = Paint(Paint.ANTI_ALIAS_FLAG)
        for (co in counties) {
            if (!inBounds(co, bounds)) continue
            val col = layerColorOrNull(co, kind) ?: continue
            val argb = col.toArgb()
            val r = redOf(argb)
            val g = greenOf(argb)
            val b = blueOf(argb)
            val x = geo.X(co.lon)
            val y = geo.Y(co.lat)
            if (x < mapRect.left + 3f * u || x > mapRect.right - 3f * u) continue
            if (y < mapRect.top + 3f * u || y > mapRect.bottom - 3f * u) continue
            haloP.color = argb(16, r, g, b)
            c.drawCircle(x, y, dotR * 1.8f, haloP)
            coreP.color = argb(190, r, g, b)
            c.drawCircle(x, y, dotR, coreP)
        }
    }

    // ============================== 台风 ==============================

    private fun validPt(p: TyphoonPoint): Boolean =
        p.lon.isFinite() && p.lat.isFinite() && p.lon >= -180.0 && p.lon <= 180.0 && p.lat >= -85.0 && p.lat <= 85.0

    private fun typhoonDisplayName(ty: Typhoon): String {
        val cn = ty.cnName.trim()
        if (cn.isNotEmpty()) return cn
        return ty.name.trim().ifEmpty { "未命名" }
    }

    private fun insideMap(geo: Geo, p: TyphoonPoint, mapRect: RectF, inset: Float): Boolean {
        val x = geo.X(p.lon)
        val y = geo.Y(p.lat)
        return x >= mapRect.left + inset && x <= mapRect.right - inset &&
            y >= mapRect.top + inset && y <= mapRect.bottom - inset
    }

    private fun renderTyphoon(
        typhoons: List<Typhoon>,
        provinces: List<ProvinceShape>,
        bounds: MapBounds,
        mode: String,
        title: String,
        progress: Float?,
        w: Int,
        h: Int,
        frame: Boolean,
    ): Bitmap {
        val lay = Layout(w, h)
        val u = lay.u
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        drawBackdrop(c, w, h, u)

        val isBirth = !frame && mode.trim().equals("birth", ignoreCase = true)
        val year = typhoons.map { it.year }.filter { it > 0 }
            .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: java.time.LocalDate.now().year
        val birthCount = typhoons.count { ty ->
            val pts = ty.points.filter { validPt(it) }
            (pts.firstOrNull { !it.forecast } ?: pts.firstOrNull()) != null
        }
        val prog = (progress ?: 1f).coerceIn(0f, 1f)
        val pct = (prog * 100f).roundToInt()
        val headTitle = title.trim().ifEmpty { if (isBirth) "台风出生点" else "台风路径" }
        val sub = when {
            typhoons.isEmpty() -> "暂无台风数据"
            isBirth -> "${year} 年 · 共 $birthCount 个台风出生点 · 按生成时强度着色"
            frame -> "${year} 年 · 共 ${typhoons.size} 个台风 · 回放 $pct%"
            else -> "${year} 年 · 共 ${typhoons.size} 个台风 · 实况路径与预报"
        }
        val tag = when {
            isBirth -> "TYPHOON BIRTHS"
            frame -> "TYPHOON REPLAY"
            else -> "TYPHOON TRACK"
        }
        drawHeader(c, lay, headTitle, sub, tag)

        val mapRect = lay.mapRect
        drawMapCard(c, mapRect, u)
        // 按台风数据自适应取景（ snug 包住轨迹/出生点，避免强制 70~180 宽幅）
        val mapBounds = typhoonMapBounds(typhoons, mode, isBirth, bounds)
        val geo = fitGeo(mapBounds, mapRect, u, padTop = 34f * u, padBottom = 20f * u, padX = 16f * u)
        val paths = buildPaths(provinces, geo.proj)

        val hasTrack = typhoons.isNotEmpty() && typhoons.any { ty -> ty.points.any { validPt(it) } }
        val hasData = if (isBirth) typhoons.isNotEmpty() && birthCount > 0 else hasTrack

        clipMapStart(c, mapRect, 26f * u)
        drawSeaAndWorldLand(c, geo, mapBounds, mapRect, u)
        drawMapGlowInside(c, mapRect)
        drawGraticule(c, geo, mapBounds, mapRect, u)
        drawProvinceFills(c, paths, geo, u, null)
        drawProvinceBorders(c, paths, geo, u, strong = true)
        drawProvinceNames(c, provinces, geo, mapRect, u, 0xFFB9CCE4.toInt())

        // 角标预留区域（先算矩形，后绘制，避免路径覆盖角标）
        val badgeCy = mapRect.top + 28f * u
        val badgeP = tp(16.5f * u, 0xFFDCE9FA.toInt(), bold = true)
        val srcText = ellipsize("数据来源 · 中央气象台", badgeP, mapRect.width() * 0.4f)
        val srcW = pillWidth(srcText, badgeP, u, true)
        val srcRect = RectF(mapRect.left + 26f * u, badgeCy - 17f * u, mapRect.left + 26f * u + srcW, badgeCy + 17f * u)
        val rightText = when {
            typhoons.isEmpty() -> "暂无数据"
            isBirth -> "${year} 年 · $birthCount 个"
            frame -> "进度 $pct%"
            else -> "共 ${typhoons.size} 个台风"
        }
        val rightEll = ellipsize(rightText, badgeP, mapRect.width() * 0.34f)
        val rightW = pillWidth(rightEll, badgeP, u, true)
        val rightRect = RectF(mapRect.right - 26f * u - rightW, badgeCy - 17f * u, mapRect.right - 26f * u, badgeCy + 17f * u)

        val compX = mapRect.left + 52f * u
        val compY = mapRect.bottom - 56f * u
        val occupied = ArrayList<RectF>()
        occupied.add(RectF(srcRect.left - 3f * u, srcRect.top - 3f * u, srcRect.right + 3f * u, srcRect.bottom + 3f * u))
        occupied.add(RectF(rightRect.left - 3f * u, rightRect.top - 3f * u, rightRect.right + 3f * u, rightRect.bottom + 3f * u))
        occupied.add(RectF(compX - 28f * u, compY - 42f * u, compX + 28f * u, compY + 28f * u))

        val labels = ArrayList<LabelReq>()
        if (hasData) {
            drawTyphoonLayer(c, typhoons, isBirth, if (frame) prog else null, geo, mapRect, u, labels)
            drawTyphoonLabels(c, labels, mapRect, u, occupied, compact = isBirth)
        } else {
            drawEmptyState(c, mapRect, u, "暂无台风数据", if (isBirth) "当前范围暂无台风出生点" else "当前范围暂无台风实况记录")
        }

        // 角标 / 指北针在最上层
        drawPill(c, srcText, mapRect.left + 26f * u, badgeCy, 34f * u, u, badgeP,
            0xCC0C1626.toInt(), 0x335F86B5.toInt(), dot = ACCENT)
        drawPill(c, rightEll, mapRect.right - 26f * u, badgeCy, 34f * u, u, badgeP,
            0xCC0C1626.toInt(), 0x335F86B5.toInt(), alignRight = true, dot = ACCENT)
        drawCompass(c, compX, compY, 22f * u, u)
        clipMapEnd(c)

        val legendNote = when {
            typhoons.isEmpty() -> "暂无台风数据"
            isBirth -> "按生成时强度着色"
            else -> "实线：实况 · 虚线：预报"
        }
        drawLegendCard(c, lay, "台风强度分级", legendNote, TY_COLORS, TY_LABELS, u)
        val footerRight = when {
            frame -> "GIF 逐帧回放 · 数据来源：中央气象台"
            isBirth -> "统计口径：每个台风最早实况点 · 来源：中央气象台"
            else -> "数据仅供参考 · 来源：中央气象台"
        }
        drawFooter(c, lay, footerRight)
        return bmp
    }

    private fun typhoonMapBounds(
        typhoons: List<Typhoon>,
        mode: String,
        isBirth: Boolean,
        bounds: MapBounds,
    ): MapBounds {
        val isSingle = mode.trim().equals("single", ignoreCase = true) || (!isBirth && typhoons.size == 1)
        val pts = if (isSingle) {
            typhoons.flatMap { ty -> ty.points.filter { validPt(it) } }
        } else {
            typhoons.flatMap { ty -> ty.points.filter { validPt(it) } }
        }
        if (pts.isEmpty()) {
            // 数据为空时兜底：传入 bounds 合理则用，否则用西北太平洋常规范围
            val spanLon = bounds.maxLon - bounds.minLon
            val spanLat = bounds.maxLat - bounds.minLat
            if (spanLon in 10.0..80.0 && spanLat in 8.0..65.0) return bounds
            return MapBounds(95.0, 165.0, 0.0, 48.0)
        }
        val lon0 = pts.minOf { it.lon }
        val lon1 = pts.maxOf { it.lon }
        val lat0 = pts.minOf { it.lat }
        val lat1 = pts.maxOf { it.lat }
        if (isSingle) {
            val padLon = max(5.0, (lon1 - lon0) * 0.30)
            val padLat = max(4.0, (lat1 - lat0) * 0.30)
            return MapBounds(lon0 - padLon, lon1 + padLon, lat0 - padLat, lat1 + padLat)
        }
        val padLon = max(8.0, (lon1 - lon0) * 0.16)
        val padLat = max(6.0, (lat1 - lat0) * 0.16)
        val minLon = (lon0 - padLon).coerceIn(85.0, 170.0)
        val maxLon = (lon1 + padLon).coerceIn(minLon + 5.0, 175.0)
        val minLat = (lat0 - padLat).coerceIn(-10.0, 51.0)
        val maxLat = (lat1 + padLat).coerceIn(minLat + 5.0, 56.0)
        return MapBounds(minLon, maxLon, minLat, maxLat)
    }

    private fun drawTyphoonLayer(
        c: Canvas,
        typhoons: List<Typhoon>,
        isBirth: Boolean,
        progress: Float?,
        geo: Geo,
        mapRect: RectF,
        u: Float,
        labels: MutableList<LabelReq>,
    ) {
        if (isBirth) {
            drawTyphoonBirths(c, typhoons, geo, mapRect, u, labels)
        } else {
            drawTyphoonTracks(c, typhoons, progress, geo, mapRect, u, labels)
        }
    }

    private fun drawTyphoonBirths(
        c: Canvas,
        typhoons: List<Typhoon>,
        geo: Geo,
        mapRect: RectF,
        u: Float,
        labels: MutableList<LabelReq>,
    ) {
        val haloP = Paint(Paint.ANTI_ALIAS_FLAG)
        val coreP = Paint(Paint.ANTI_ALIAS_FLAG)
        val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        for (ty in typhoons) {
            val pts = ty.points.filter { validPt(it) }
            val birth = pts.firstOrNull { !it.forecast } ?: pts.firstOrNull() ?: continue
            val bx = geo.X(birth.lon)
            val by = geo.Y(birth.lat)
            if (bx < mapRect.left - 30f * u || bx > mapRect.right + 30f * u) continue
            if (by < mapRect.top - 30f * u || by > mapRect.bottom + 30f * u) continue

            val peakRank = pts.maxOfOrNull { Downloads.typhoonLevel(it.level) } ?: 0
            val col = Downloads.typhoonColor(birth.level)
            val rc = redOf(col)
            val gc = greenOf(col)
            val bc = blueOf(col)
            val r = (3.4f + peakRank * 0.45f) * u

            haloP.color = argb(26, rc, gc, bc)
            c.drawCircle(bx, by, r * 1.7f, haloP)
            coreP.color = col
            c.drawCircle(bx, by, r, coreP)
            ringP.color = argb(190, 10, 22, 38)
            ringP.strokeWidth = max(1f, 0.9f * u)
            c.drawCircle(bx, by, r, ringP)

            if (insideMap(geo, birth, mapRect, 8f * u)) {
                labels.add(LabelReq(bx, by, typhoonDisplayName(ty), col, peakRank))
            }
        }
    }

    private fun drawTyphoonTracks(
        c: Canvas,
        typhoons: List<Typhoon>,
        progress: Float?,
        geo: Geo,
        mapRect: RectF,
        u: Float,
        labels: MutableList<LabelReq>,
    ) {
        val lineGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 5f * u
        }
        val lineMain = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 2.2f * u
        }
        val dashP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = 0xFFFFD166.toInt()
            strokeWidth = 2.0f * u
            pathEffect = DashPathEffect(floatArrayOf(9f * u, 7f * u), 0f)
        }
        val haloP = Paint(Paint.ANTI_ALIAS_FLAG)
        val coreP = Paint(Paint.ANTI_ALIAS_FLAG)
        val ringP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val fcFillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb(255, 14, 24, 40) }
        val fcRingP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0xFFFFD166.toInt()
            strokeWidth = max(1f, 1.2f * u)
        }

        fun drawSeg(ax: Float, ay: Float, bx: Float, by: Float, col: Int) {
            lineGlow.color = argb(20, redOf(col), greenOf(col), blueOf(col))
            c.drawLine(ax, ay, bx, by, lineGlow)
            lineMain.color = col
            c.drawLine(ax, ay, bx, by, lineMain)
        }

        fun drawDot(x: Float, y: Float, col: Int, rad: Float) {
            haloP.color = argb(24, redOf(col), greenOf(col), blueOf(col))
            c.drawCircle(x, y, rad * 1.6f, haloP)
            coreP.color = col
            c.drawCircle(x, y, rad, coreP)
            ringP.color = argb(185, 10, 22, 38)
            ringP.strokeWidth = max(1f, 0.8f * u)
            c.drawCircle(x, y, rad, ringP)
        }

        fun drawForecast(prev: TyphoonPoint, fc: List<TyphoonPoint>) {
            var px = geo.X(prev.lon)
            var py = geo.Y(prev.lat)
            for (f in fc) {
                val fx = geo.X(f.lon)
                val fy = geo.Y(f.lat)
                c.drawLine(px, py, fx, fy, dashP)
                c.drawCircle(fx, fy, 2.3f * u, fcFillP)
                c.drawCircle(fx, fy, 2.3f * u, fcRingP)
                px = fx
                py = fy
            }
        }

        fun drawWindCircles(p: TyphoonPoint) {
            if (p.circles.isEmpty()) return
            for (wc in p.circles) {
                val col = when (wc.levelTag.uppercase()) {
                    "30KTS" -> 0xFFF4D000.toInt()
                    "50KTS" -> 0xFFFD8B00.toInt()
                    else -> 0xFFFD5C1C.toInt()
                }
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
                        val x = geo.X(p.lon + dLon)
                        val y = geo.Y(p.lat + dLat)
                        if (first) { path.moveTo(x, y); first = false } else path.lineTo(x, y)
                    }
                }
                if (!first) {
                    path.close()
                    c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        color = argb(25, redOf(col), greenOf(col), blueOf(col))
                    })
                    c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        color = argb(110, redOf(col), greenOf(col), blueOf(col))
                        strokeWidth = max(1f, 1.0f * u)
                    })
                }
            }
        }

        for (ty in typhoons) {
            val live = ty.points.filter { validPt(it) && !it.forecast }
            val fc = ty.points.filter { validPt(it) && it.forecast }
            if (live.isEmpty()) continue
            val name = typhoonDisplayName(ty)
            val peakRank = ty.points.maxOfOrNull { Downloads.typhoonLevel(it.level) } ?: 0

            if (progress == null) {
                // 风圈：只画最新实况点，保持画面干净
                drawWindCircles(live.last())
                // 完整轨迹：实况实线 + 实况圆点 + 预报虚线
                for (i in 1 until live.size) {
                    val a = live[i - 1]
                    val b = live[i]
                    drawSeg(geo.X(a.lon), geo.Y(a.lat), geo.X(b.lon), geo.Y(b.lat), Downloads.typhoonColor(b.level))
                }
                for (i in live.indices) {
                    val p = live[i]
                    val isLast = i == live.size - 1
                    drawDot(geo.X(p.lon), geo.Y(p.lat), Downloads.typhoonColor(p.level), if (isLast) 3.2f * u else 2.4f * u)
                }
                if (fc.isNotEmpty()) drawForecast(live.last(), fc)

                // 名字标签：优先最新实况点，超出范围则找第一个在画面内的实况点
                var anchor: TyphoonPoint? = null
                if (insideMap(geo, live.last(), mapRect, 12f * u)) anchor = live.last()
                if (anchor == null) anchor = live.firstOrNull { insideMap(geo, it, mapRect, 12f * u) }
                if (anchor != null) {
                    labels.add(LabelReq(geo.X(anchor.lon), geo.Y(anchor.lat), name, Downloads.typhoonColor(anchor.level), peakRank))
                }
            } else {
                // 回放帧：按 progress 截断实况路径
                val prog = progress.coerceIn(0f, 1f)
                var total = 0f
                for (i in 1 until live.size) {
                    val dx = geo.X(live[i].lon) - geo.X(live[i - 1].lon)
                    val dy = geo.Y(live[i].lat) - geo.Y(live[i - 1].lat)
                    total += sqrt(dx * dx + dy * dy)
                }
                val target = total * prog
                var acc = 0f
                var ax = geo.X(live[0].lon)
                var ay = geo.Y(live[0].lat)
                var hx = ax
                var hy = ay
                var headLevel = live[0].level
                drawDot(ax, ay, Downloads.typhoonColor(live[0].level), 2.6f * u)
                var completed = false
                for (i in 1 until live.size) {
                    val bx = geo.X(live[i].lon)
                    val by = geo.Y(live[i].lat)
                    val dx = bx - ax
                    val dy = by - ay
                    val seg = sqrt(dx * dx + dy * dy)
                    if (acc + seg <= target + 1e-3f) {
                        if (seg > 0f) drawSeg(ax, ay, bx, by, Downloads.typhoonColor(live[i].level))
                        drawDot(bx, by, Downloads.typhoonColor(live[i].level), 2.6f * u)
                        acc += seg
                        ax = bx
                        ay = by
                        hx = bx
                        hy = by
                        headLevel = live[i].level
                        completed = i == live.size - 1
                    } else {
                        val t = if (seg > 0f) ((target - acc) / seg).coerceIn(0f, 1f) else 0f
                        val px = ax + dx * t
                        val py = ay + dy * t
                        if (t > 0.002f) drawSeg(ax, ay, px, py, Downloads.typhoonColor(live[i].level))
                        hx = px
                        hy = py
                        headLevel = live[i].level
                        break
                    }
                }
                // 当前头部高亮（台风眼）
                val hc = Downloads.typhoonColor(headLevel)
                haloP.color = argb(56, redOf(hc), greenOf(hc), blueOf(hc))
                c.drawCircle(hx, hy, 13f * u, haloP)
                haloP.color = argb(90, redOf(hc), greenOf(hc), blueOf(hc))
                c.drawCircle(hx, hy, 7f * u, haloP)
                coreP.color = 0xFFF4F9FF.toInt()
                c.drawCircle(hx, hy, 3.2f * u, coreP)
                ringP.color = hc
                ringP.strokeWidth = max(1f, 1.6f * u)
                c.drawCircle(hx, hy, 6f * u, ringP)

                if (prog >= 0.999f) {
                    if (fc.isNotEmpty()) drawForecast(live.last(), fc)
                    hx = geo.X(live.last().lon)
                    hy = geo.Y(live.last().lat)
                }
                labels.add(LabelReq(hx, hy, name, hc, peakRank))
                if (completed && prog >= 0.999f) {
                    // 已到终点，确保头部在末点
                }
            }
        }
    }

    private fun drawTyphoonLabels(
        c: Canvas,
        labels: List<LabelReq>,
        mapRect: RectF,
        u: Float,
        occupied: MutableList<RectF>,
        compact: Boolean = false,
    ) {
        if (labels.isEmpty()) return
        val nameP = tp(
            if (compact) 13.5f * u else 19f * u,
            if (compact) argb(230, 220, 232, 248) else 0xFFF0F5FF.toInt(),
            bold = !compact,
        )
        val area = RectF(
            mapRect.left + 8f * u, mapRect.top + 54f * u,
            mapRect.right - 8f * u, mapRect.bottom - 8f * u,
        )
        val padH = if (compact) 6f * u else 10f * u
        val dotSpace = if (compact) 0f else 13f * u
        val bh = if (compact) 20f * u else 30f * u
        val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb(if (compact) 200 else 228, 10, 20, 35) }
        val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val dotP = Paint(Paint.ANTI_ALIAS_FLAG)

        val sorted = labels.sortedByDescending { it.priority }
        for (req in sorted) {
            val nm = ellipsize(req.name.ifBlank { "未命名" }, nameP, (if (compact) 96f else 160f) * u)
            val tw = nameP.measureText(nm)
            val bw = tw + padH * 2f + dotSpace
            val r = placeLabel(req.x, req.y, bw, bh, area, occupied, u) ?: continue
            c.drawRoundRect(r, bh / 2f, bh / 2f, bgP)
            strokeP.color = argb(if (compact) 90 else 150, redOf(req.color), greenOf(req.color), blueOf(req.color))
            strokeP.strokeWidth = max(1f, (if (compact) 0.9f else 1.25f) * u)
            c.drawRoundRect(r, bh / 2f, bh / 2f, strokeP)
            val cy = r.centerY()
            if (!compact) {
                dotP.color = req.color
                c.drawCircle(r.left + padH + 4f * u, cy, 3.6f * u, dotP)
            }
            val base = cy - (nameP.descent() + nameP.ascent()) / 2f
            c.drawText(nm, r.left + padH + dotSpace, base, nameP)
        }
    }

    private fun placeLabel(
        ax: Float,
        ay: Float,
        bw: Float,
        bh: Float,
        area: RectF,
        used: MutableList<RectF>,
        u: Float,
    ): RectF? {
        val g = 10f * u
        val candidates = arrayOf(
            floatArrayOf(ax + g, ay - bh - g * 0.35f),
            floatArrayOf(ax + g, ay + g * 0.35f),
            floatArrayOf(ax - g - bw, ay - bh - g * 0.35f),
            floatArrayOf(ax - g - bw, ay + g * 0.35f),
            floatArrayOf(ax - bw / 2f, ay - g - bh - 2f * u),
            floatArrayOf(ax - bw / 2f, ay + g + 2f * u),
            floatArrayOf(ax - bw - g, ay - bh / 2f),
            floatArrayOf(ax + g, ay - bh / 2f),
        )
        for (cand in candidates) {
            val r = RectF(cand[0], cand[1], cand[0] + bw, cand[1] + bh)
            if (r.left < area.left || r.top < area.top || r.right > area.right || r.bottom > area.bottom) continue
            var hit = false
            for (o in used) {
                if (r.left < o.right + 2f * u && r.right > o.left - 2f * u &&
                    r.top < o.bottom + 2f * u && r.bottom > o.top - 2f * u
                ) {
                    hit = true
                    break
                }
            }
            if (!hit) {
                used.add(r)
                return r
            }
        }
        return null
    }
}
