package com.weather.atlas.ui

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.weather.atlas.data.County
import com.weather.atlas.data.MapBounds
import com.weather.atlas.data.ProvinceShape
import com.weather.atlas.data.RadarFrame
import com.weather.atlas.data.Repo
import com.weather.atlas.data.XmRadarFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlin.math.sqrt
import java.io.ByteArrayOutputStream
import android.util.Base64

/** 导出/下载统一工具：所有耗时工作由调用方在 Dispatchers.IO 执行，UI 只弹 Toast。 */
object Downloads {
    private val stampFmt = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.CHINA)
    private val dayTimeFmt = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.CHINA)
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.CHINA)

    /** 全国图层/风场/全页地图导出范围：中国主框，不拉进南太平洋和澳洲，让全国地图铺满画面。 */
    val EXPORT_BOUNDS = MapBounds(72.5, 136.0, 16.8, 54.2)
    /** 全年台风轨迹/出生点导出兜底范围：中国及西北太平洋台风活跃海域（不含澳洲与南太平洋）。 */
    val TYPHOON_BOUNDS = MapBounds(98.0, 164.0, 2.0, 46.0)

    fun stamp(): String = stampFmt.format(Date())

    fun safeName(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").trim().ifBlank { "全国" }

    /** 从帧 URL 或时间标签推导 yyyy-MM-dd-HHmm 文件名。 */
    fun frameStamp(f: RadarFrame): String {
        val ep = Repo.nmcRadarEpoch(f.url)
        if (ep > 0L) return dayTimeFmt.format(Date(ep * 1000L))
        return safeName(f.time).replace(Regex("[/: ]"), "-").ifBlank { stamp() }
    }

    /** 保存 PNG 到系统相册 Pictures/WeatherAtlas/，返回 MediaStore URI。 */
    fun savePngToGallery(ctx: Context, bitmap: Bitmap, name: String): Uri {
        val fileName = if (name.endsWith(".png")) name else "$name.png"
        val relative = Environment.DIRECTORY_PICTURES + "/WeatherAtlas"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, relative)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("创建相册文件失败")
            try {
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                        throw IllegalStateException("PNG 编码失败")
                } ?: throw IllegalStateException("打开相册输出流失败")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                ctx.contentResolver.update(uri, values, null, null)
                return uri
            } catch (e: Exception) {
                runCatching { ctx.contentResolver.delete(uri, null, null) }
                throw e
            }
        } else {
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "WeatherAtlas")
            if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("创建相册目录失败")
            val file = File(dir, fileName)
            FileOutputStream(file).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                    throw IllegalStateException("PNG 编码失败")
            }
            MediaStore.Images.Media.insertImage(ctx.contentResolver, file.absolutePath, fileName, null)
            android.media.MediaScannerConnection.scanFile(ctx, arrayOf(file.absolutePath), arrayOf("image/png"), null)
            return Uri.fromFile(file)
        }
    }

    /** 保存任意文件到 Download/WeatherAtlas/，避免覆盖，返回真实 File。 */
    fun saveToDownloads(ctx: Context, name: String, data: ByteArray): File {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "WeatherAtlas")
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("创建下载目录失败")
        var file = File(dir, name)
        if (file.exists()) {
            val dot = name.lastIndexOf('.')
            val base = if (dot > 0) name.substring(0, dot) else name
            val ext = if (dot > 0) name.substring(dot) else ""
            var i = 1
            while (file.exists()) file = File(dir, "${base}_$i$ext").also { i++ }
        }
        file.writeBytes(data)
        return file
    }

    /** 仅保存文件，不自动跳转外部应用（避免部分机型 FileProvider / 浏览器崩溃）。 */
    fun shareFile(ctx: Context, file: File, mime: String) {
        toast(ctx.applicationContext, "已保存：${file.absolutePath}")
    }

    fun toast(ctx: Context, msg: String) {
        val app = ctx.applicationContext
        runCatching {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                runCatching { Toast.makeText(app, msg, Toast.LENGTH_LONG).show() }
            }
        }
    }

    /** 读取 assets 中的 HTML 模板并注入 __WA_DATA__。 */
    fun renderTemplate(ctx: Context, name: String, dataJson: String): String {
        val tpl = runCatching {
            ctx.assets.open("wa_templates/$name").use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrElse { throw IllegalStateException("缺少模板 $name") }
        return tpl.replace("__WA_DATA__", dataJson)
    }

    /** 把 ByteArray 转成可离线内嵌的图片 dataUri（按魔数识别 PNG/JPEG/WebP）；失败返回空串。 */
    fun dataUri(bytes: ByteArray?): String {
        if (bytes == null || bytes.isEmpty()) return ""
        val mime = when {
            bytes.size >= 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() -> "image/png"
            bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() &&
                bytes[2] == 0xFF.toByte() -> "image/jpeg"
            bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte() -> "image/webp"
            else -> "image/png"
        }
        return "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun saveHtml(ctx: Context, name: String, html: String, msg: String? = null) {
        val f = saveToDownloads(ctx, name, html.toByteArray(Charsets.UTF_8))
        toast(ctx.applicationContext, msg ?: "已保存：${f.absolutePath}")
    }

    /** 从 ByteArray 解码 Bitmap，失败返回 null。 */
    fun decode(bytes: ByteArray?): Bitmap? = bytes?.let { runCatching {
        BitmapFactory.decodeByteArray(it, 0, it.size)
    }.getOrNull() }

    /** 图层图例（与 ChinaMap 一致）。 */
    fun layerLegend(layerKind: String): Triple<String, List<Int>, String> {
        val cs: (List<Double>) -> List<Int> = { ts -> ts.map { tempColor(it).toArgb() } }
        return when (layerKind) {
            "precip" -> Triple("降水", listOf(0xFFB8E6FF, 0xFF6FB3FF, 0xFF3B82F6, 0xFF1D4ED8, 0xFF7C3AED).map { it.toInt() }, "0 → 50+ mm")
            "cloud" -> Triple("云量", listOf(0xFF0B1526, 0xFF334155, 0xFF64748B, 0xFFCBD5E1, 0xFFF8FAFC).map { it.toInt() }, "0 → 100%")
            "humidity" -> Triple("湿度", listOf(0xFFB45309, 0xFFD97706, 0xFF84CC16, 0xFF22C55E, 0xFF0EA5E9).map { it.toInt() }, "0 → 100%")
            "pressure" -> Triple("气压", listOf(0xFF7C3AED, 0xFF2563EB, 0xFF0EA5E9, 0xFF22C55E, 0xFFF59E0B, 0xFFDC2626).map { it.toInt() }, "980 → 1040 hPa")
            "visibility" -> Triple("能见度", listOf(0xFFDC2626, 0xFFF59E0B, 0xFFFDE047, 0xFF86EFAC, 0xFF38BDF8).map { it.toInt() }, "0 → 20+ km")
            "aqi" -> Triple("空气质量", listOf(0xFF22C55E, 0xFFEAB308, 0xFFF97316, 0xFFEF4444, 0xFF7E22CE).map { it.toInt() }, "0 → 300+")
            "uv" -> Triple("紫外线", listOf(0xFF22C55E, 0xFFEAB308, 0xFFF97316, 0xFFEF4444, 0xFF7E22CE).map { it.toInt() }, "0 → 11+")
            "gust" -> Triple("阵风", listOf(0xFF6FB3FF, 0xFF4DD6A8, 0xFFFFD166, 0xFFFF9F43, 0xFFFF4D4D).map { it.toInt() }, "0 → 90+ km/h")
            "dew" -> Triple("露点", cs(listOf(-20.0, -10.0, 0.0, 10.0, 20.0, 30.0)), "-20° ~ 30°")
            "feels" -> Triple("体感", cs(listOf(-20.0, -10.0, 0.0, 10.0, 20.0, 30.0)), "-20° ~ 30°")
            "wind" -> Triple("风速", listOf(0xFF6FB3FF, 0xFF4DD6A8, 0xFFFFD166, 0xFFFF9F43, 0xFFFF4D4D).map { it.toInt() }, "0 → 60+ km/h")
            else -> Triple("气温", cs(listOf(-20.0, -10.0, 0.0, 10.0, 20.0, 30.0)), "-20° ~ 30°")
        }
    }

    /** 按当前帧绘制带标题/时间/图例的自制雷达结果图。 */
    suspend fun buildRadarImage(
        ctx: Context,
        counties: List<County>,
        provinces: List<ProvinceShape>,
        bounds: MapBounds,
        cur: RadarTimelineFrame?,
        timeLabel: String,
    ): Bitmap = withContext(Dispatchers.IO) {
        val w = 1080
        val h = 1500
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(10, 15, 26))
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(232, 238, 249); textSize = 44f; typeface = Typeface.DEFAULT_BOLD
        }
        val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(143, 163, 196); textSize = 26f }
        c.drawText("全国自制雷达图", 48f, 72f, titlePaint)
        c.drawText("天气 Atlas · $timeLabel", 48f, 116f, dimPaint)

        val mapTop = 150f
        val mapH = 1230f
        val proj = Projection(bounds)
        val scale = min((w - 60f) / proj.refW, mapH / proj.refH)
        val ox = (w - proj.refW * scale) / 2f
        val oy = mapTop + (mapH - proj.refH * scale) / 2f
        c.save()
        c.translate(ox, oy)
        c.scale(scale, scale)

        val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(52, 80, 120)
            style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(143, 180, 220); style = Paint.Style.STROKE; strokeWidth = 1.4f / scale
        }
        val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(226, 236, 248); textSize = 8f / scale
            textAlign = Paint.Align.CENTER; isFakeBoldText = true
            setShadowLayer(3f, 0f, 0f, Color.rgb(4, 10, 20))
        }
        val paths = buildPaths(provinces, proj)
        val provAvg = Repo.provinceTemp()
        paths.forEach { (name, path) ->
            pathPaint.color = android.graphics.Color.argb(
                82,
                android.graphics.Color.red(tempColor(provAvg[name]).toArgb()),
                android.graphics.Color.green(tempColor(provAvg[name]).toArgb()),
                android.graphics.Color.blue(tempColor(provAvg[name]).toArgb()),
            )
            c.drawPath(path.asAndroidPath(), pathPaint)
        }
        // 当前雷达帧观测图：优先小米透明回波（与 APP 底图同一投影），否则国家气象网拼图
        val nmcBmp = if (cur?.nmc != null) decode(Repo.fetchBytes(cur.nmc.url)) else null
        val xmBmp = if (cur?.xm != null) decode(Repo.fetchBytes(cur.xm.url)) else null
        if (cur?.nmc != null && nmcBmp != null) {
            val fit = min((w - 60f) / nmcBmp.width, mapH / nmcBmp.height)
            val dw = nmcBmp.width * fit / scale
            val dh = nmcBmp.height * fit / scale
            c.drawBitmap(nmcBmp, (proj.refW - dw) / 2f, (proj.refH - dh) / 2f, null)
        }
        if (cur?.xm != null && xmBmp != null) {
            val rf = cur.xm
            val tl = proj.pt(rf.minLon, rf.maxLat)
            val br = proj.pt(rf.maxLon, rf.minLat)
            val dst = android.graphics.RectF(tl.x, tl.y, br.x, br.y)
            val alphaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = 230 }
            c.drawBitmap(xmBmp, null, dst, alphaPaint)
        }
        paths.forEach { (_, path) -> c.drawPath(path.asAndroidPath(), borderPaint) }
        val provCenters = exportProvCenters(provinces)
        provCenters.forEach { (name, lon, lat) ->
            val p = proj.pt(lon, lat)
            c.drawText(name, p.x, p.y, namePaint)
        }
        c.restore()

        c.drawText(
            if ((cur?.epoch ?: 0L) > 0L) java.text.SimpleDateFormat("MM/dd", java.util.Locale.CHINA).format(java.util.Date(cur!!.epoch * 1000L)) else timeLabel.substringBefore(" ").ifBlank { "—" },
            48f, h - 70f, dimPaint,
        )
        c.drawText("天气 Atlas 自制 · 全国雷达回波", 48f, h - 30f, dimPaint)
        bmp
    }

    /** 按当前图层绘制与屏幕显示一致的自制全国点图（气温 / 降水 / 风场等）。 */
    fun buildLayerImage(
        counties: List<County>,
        provinces: List<ProvinceShape>,
        bounds: MapBounds,
        layerKind: String,
        title: String,
        timeLabel: String,
        legendTitle: String,
        legendColors: List<Int>,
        legendText: String,
    ): Bitmap = run {
        val w = 1080
        val h = 1500
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(10, 15, 26))
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(232, 238, 249); textSize = 44f; typeface = Typeface.DEFAULT_BOLD
        }
        val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(143, 163, 196); textSize = 26f }
        c.drawText(title, 48f, 72f, titlePaint)
        c.drawText("天气 Atlas · 全国${timeLabel}数据", 48f, 116f, dimPaint)

        val mapTop = 150f
        val mapH = 1230f
        val proj = Projection(bounds)
        val scale = min((w - 60f) / proj.refW, mapH / proj.refH)
        val ox = (w - proj.refW * scale) / 2f
        val oy = mapTop + (mapH - proj.refH * scale) / 2f
        c.save()
        c.translate(ox, oy)
        c.scale(scale, scale)
        val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(143, 180, 220); style = Paint.Style.STROKE; strokeWidth = 1.2f / scale
        }
        val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(226, 236, 248); textSize = 8f / scale
            textAlign = Paint.Align.CENTER; isFakeBoldText = true
            setShadowLayer(3f, 0f, 0f, Color.rgb(4, 10, 20))
        }
        val paths = buildPaths(provinces, proj)
        val provAvg = Repo.provinceTemp()
        paths.forEach { (name, path) ->
            val tc = tempColor(provAvg[name]).toArgb()
            pathPaint.color = android.graphics.Color.argb(
                82, android.graphics.Color.red(tc), android.graphics.Color.green(tc), android.graphics.Color.blue(tc),
            )
            c.drawPath(path.asAndroidPath(), pathPaint)
        }
        paths.forEach { (_, path) -> c.drawPath(path.asAndroidPath(), borderPaint) }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        counties.forEach { county ->
            val col = layerColorOrNull(county, layerKind) ?: return@forEach
            val p = proj.pt(county.lon, county.lat)
            dotPaint.color = col.toArgb()
            c.drawCircle(p.x, p.y, 2.6f, dotPaint)
        }
        val provCenters = exportProvCenters(provinces)
        provCenters.forEach { (name, lon, lat) ->
            val p = proj.pt(lon, lat)
            c.drawText(name, p.x, p.y, namePaint)
        }
        c.restore()

        var lx = 48f
        val ly = h - 55f
        c.drawText(legendTitle, lx, ly + 8f, dimPaint)
        lx += 90f
        legendColors.forEach { col ->
            c.drawRoundRect(lx, ly - 6f, lx + 26f, ly + 12f, 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col })
            lx += 32f
        }
        c.drawText(legendText, lx + 8f, ly + 8f, dimPaint)
        c.drawText("点击小点查看该区县的天气 · 天气 Atlas 自制", 48f, h - 18f,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.argb(160, 143, 163, 196); textSize = 20f })
        bmp
    }

    /** 省名标注位置，与 ChinaMap.provCenters 一致。 */
    fun exportProvCenters(provinces: List<ProvinceShape>): List<Triple<String, Double, Double>> {
        val gd = provinces.firstOrNull { it.name == "广东省" }
        val gdMinLat = gd?.rings?.flatten()?.minOfOrNull { it.second } ?: 21.5
        val gdMinLon = gd?.rings?.flatten()?.minOfOrNull { it.first } ?: 110.0
        val gdMaxLon = gd?.rings?.flatten()?.maxOfOrNull { it.first } ?: 116.5
        return provinces.mapNotNull { p ->
            if (p.name == "未知") return@mapNotNull null
            if (p.name == "香港特别行政区") return@mapNotNull Triple("香港", 114.17, 22.32)
            if (p.name == "澳门特别行政区") return@mapNotNull Triple("澳门", 113.55, 22.19)
            if (p.name == "内蒙古自治区") return@mapNotNull Triple("内蒙古", 111.75, 41.55)
            if (p.name == "甘肃省") return@mapNotNull Triple("甘肃", 103.80, 36.05)
            val ring = p.rings.maxByOrNull { it.size } ?: return@mapNotNull null
            if (ring.isEmpty()) return@mapNotNull null
            val cLon = (ring.minOf { it.first } + ring.maxOf { it.first }) / 2.0
            val cLat = (ring.minOf { it.second } + ring.maxOf { it.second }) / 2.0
            Triple(p.name, cLon, cLat)
        }
    }

    /** 排行分类长图（单类或全部类），暗色气象台风格：圆角卡片、青蓝强调、清晰层级。 */
    fun buildRankImage(
        cats: List<RankCat>,
        scopeLabel: String,
        updated: String,
        liveCount: Int,
        totalCount: Int,
    ): Bitmap = run {
        val w = 1080
        val margin = 48f
        val headerH = 284f
        val catHeaderH = 100f
        val rowH = 106f
        val blockGap = 28f
        val footH = 88f
        val rowsTotal = cats.fold(0f) { acc, c -> acc + max(1, c.list.size) * rowH + catHeaderH + 22f }
        val totalH = headerH + rowsTotal + blockGap * max(0, cats.size - 1) + footH
        val bmp = Bitmap.createBitmap(w, ceil(totalH).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val stamp = stamp()

        // 背景：深蓝黑渐变 + 淡网格 + 顶部/底部光晕
        val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        bg.shader = android.graphics.LinearGradient(
            0f, 0f, 0f, totalH,
            intArrayOf(Color.rgb(13, 22, 38), Color.rgb(10, 15, 26), Color.rgb(7, 11, 19)),
            floatArrayOf(0f, 0.55f, 1f), android.graphics.Shader.TileMode.CLAMP,
        )
        c.drawRect(0f, 0f, w.toFloat(), totalH, bg)
        drawRankGlow(c, w * 0.86f, 40f, w * 0.7f, 0x33487FB8)
        drawRankGlow(c, w * 0.08f, totalH * 0.9f, w * 0.6f, 0x242C6E9E)
        val gridP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(12, 255, 255, 255); strokeWidth = 1.5f
        }
        var gx = 60f
        while (gx < w) { c.drawLine(gx, 0f, gx, totalH, gridP); gx += 60f }

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(232, 238, 249); textSize = 60f; typeface = Typeface.DEFAULT_BOLD
        }
        val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(143, 163, 196); textSize = 26f }
        val eyebrow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(95, 122, 158); textSize = 20f; typeface = Typeface.DEFAULT_BOLD
            letterSpacing = 0.14f
        }
        val catPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(224, 240, 255); textSize = 38f; typeface = Typeface.DEFAULT_BOLD
        }
        val catIdxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(90, 200, 250); textSize = 22f; typeface = Typeface.DEFAULT_BOLD
        }
        val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(232, 238, 249); textSize = 32f; typeface = Typeface.DEFAULT_BOLD
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(143, 163, 196); textSize = 23f }
        val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(90, 200, 250); textSize = 36f; typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.RIGHT
        }
        val idxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(143, 163, 196); textSize = 28f; typeface = Typeface.DEFAULT_BOLD
        }

        // 头部卡片
        val headerCard = RectF(margin, 40f, w - margin, 242f)
        drawRankCard(c, headerCard, 30f, Color.rgb(22, 34, 58), Color.rgb(16, 24, 41), 0xFF26395A.toInt(), 2f)
        val barP = Paint(Paint.ANTI_ALIAS_FLAG)
        barP.shader = android.graphics.LinearGradient(
            0f, 70f, 0f, 208f,
            intArrayOf(0xFF5AC8FA.toInt(), 0xFF2D7BB0.toInt()), null, android.graphics.Shader.TileMode.CLAMP,
        )
        c.drawRoundRect(RectF(margin + 28f, 70f, margin + 36f, 208f), 4f, 4f, barP)
        val tx = margin + 58f
        c.drawText("WEATHER ATLAS · 气象排行榜", tx, 82f, eyebrow)
        c.drawText("全国排行", tx, 146f, titlePaint)
        c.drawText("全国${updated}数据 · $liveCount / $totalCount 个区县有数据", tx, 188f, dimPaint)
        c.drawText("当前范围：$scopeLabel", tx, 222f, dimPaint)

        // 头部右侧小徽标
        val badgeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(136, 222, 255); textSize = 19f; typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.1f
        }
        val badgeText = "LIVE $liveCount"
        val bw = badgeP.measureText(badgeText) + 36f
        val badgeR = RectF(w - margin - 28f - bw, 64f, w - margin - 28f, 100f)
        c.drawRoundRect(badgeR, 18f, 18f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(26, 90, 200, 250) })
        c.drawRoundRect(badgeR, 18f, 18f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; color = Color.argb(90, 90, 200, 250); strokeWidth = 1.6f
        })
        c.drawText(badgeText, badgeR.left + 18f, badgeR.centerY() - (badgeP.descent() + badgeP.ascent()) / 2f, badgeP)

        var y = headerH
        cats.forEachIndexed { ci, cat ->
            // 分类标题条
            val chip = RectF(margin + 26f, y + 12f, margin + 46f, y + 66f)
            c.drawRoundRect(chip, 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(90, 200, 250) })
            c.drawText(cat.title, margin + 60f, y + 50f, catPaint)
            val countText = "${cat.list.size} 条"
            catIdxPaint.textAlign = Paint.Align.RIGHT
            c.drawText(countText, w - margin - 8f, y + 48f, catIdxPaint)
            catIdxPaint.textAlign = Paint.Align.LEFT
            y += catHeaderH

            if (cat.list.isEmpty()) {
                val r = RectF(margin, y, w - margin, y + rowH - 12f)
                drawRankCard(c, r, 22f, Color.rgb(18, 26, 43), Color.rgb(14, 20, 34), 0xFF243A5C.toInt(), 1.6f)
                c.drawText("暂无数据", margin + 32f, y + 52f, dimPaint)
                y += rowH
            } else cat.list.forEachIndexed { i, county ->
                val r = RectF(margin, y, w - margin, y + rowH - 12f)
                val top = when {
                    i == 0 -> Color.rgb(30, 48, 78)
                    i < 3 -> Color.rgb(23, 35, 56)
                    else -> Color.rgb(18, 26, 43)
                }
                val bottom = if (i < 3) Color.rgb(18, 28, 46) else Color.rgb(14, 20, 34)
                drawRankCard(c, r, 22f, top, bottom, if (i == 0) 0x665AC8FA else 0xFF22385A.toInt(), if (i == 0) 2f else 1.4f)

                // 排名：前 3 名用强调色圆角徽章
                val idxStr = "${i + 1}"
                val cy = r.centerY()
                if (i < 3) {
                    val mCol = when (i) {
                        0 -> Color.rgb(255, 210, 63)
                        1 -> Color.rgb(196, 214, 236)
                        else -> Color.rgb(214, 152, 98)
                    }
                    c.drawCircle(margin + 40f, cy, 23f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(38, Color.red(mCol), Color.green(mCol), Color.blue(mCol)) })
                    c.drawCircle(margin + 40f, cy, 23f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE; color = mCol; strokeWidth = 2f
                    })
                    idxPaint.color = mCol
                    idxPaint.textSize = 26f
                } else {
                    idxPaint.color = Color.rgb(143, 163, 196)
                    idxPaint.textSize = 26f
                }
                idxPaint.textAlign = Paint.Align.CENTER
                c.drawText(idxStr, margin + 40f, cy - (idxPaint.descent() + idxPaint.ascent()) / 2f, idxPaint)
                idxPaint.textAlign = Paint.Align.LEFT

                val textX = margin + 78f
                val nameMaxW = (w - margin - 28f - 170f) - textX
                c.drawText(ellipsizeText(county.name, namePaint, nameMaxW), textX, y + 42f, namePaint)
                val sub = "${county.prov} · ${county.weatherText}"
                c.drawText(ellipsizeText(sub, subPaint, nameMaxW), textX, y + 72f, subPaint)

                val vText = cat.valueText(county)
                c.drawText(ellipsizeText(vText, valPaint, 150f), w - margin - 26f, y + 56f, valPaint)
                y += rowH
            }
            y += 22f + if (ci < cats.size - 1) blockGap else 0f
        }

        val footP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 143, 163, 196); textSize = 22f }
        c.drawText("天气 Atlas · 数据仅供参考", margin, totalH - 44f, footP)
        val footR = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 117, 140, 174); textSize = 20f; textAlign = Paint.Align.RIGHT }
        c.drawText("生成于 $stamp", w - margin, totalH - 44f, footR)
        bmp
    }

    private fun drawRankGlow(c: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
        if (radius <= 0f) return
        val a = Color.alpha(color); val r = Color.red(color); val g = Color.green(color); val b = Color.blue(color)
        c.drawCircle(cx, cy, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.RadialGradient(
                cx, cy, radius,
                intArrayOf(Color.argb(a, r, g, b), Color.argb(0, r, g, b)), floatArrayOf(0f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
        })
    }

    private fun drawRankCard(c: Canvas, r: RectF, radius: Float, top: Int, bottom: Int, stroke: Int, strokeW: Float) {
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        fill.shader = android.graphics.LinearGradient(
            r.left, r.top, r.left, r.bottom, intArrayOf(top, bottom), null, android.graphics.Shader.TileMode.CLAMP,
        )
        c.drawRoundRect(r, radius, radius, fill)
        if (strokeW > 0f) {
            val st = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; color = stroke; strokeWidth = strokeW
            }
            c.drawRoundRect(r, radius, radius, st)
        }
    }

    private fun ellipsizeText(text: String, paint: Paint, maxW: Float): String {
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

    /** 排行全部分类自包含 HTML：暗色气象台风格、响应式、无外部资源。 */
    fun buildRankHtml(
        cats: List<RankCat>,
        scopeLabel: String,
        updated: String,
        liveCount: Int,
        totalCount: Int,
    ): String = buildString {
        append("""<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">""")
        append("""<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">""")
        append("<title>天气 Atlas 排行榜 - ${esc(scopeLabel)}</title><style>")
        append("""
:root{--bg:#080D18;--card:#121A2B;--line:#22385A;--accent:#5AC8FA;--text:#E8EEF9;--muted:#8FA3C4;--dim:#5F7A9E}
*{box-sizing:border-box}
html{-webkit-text-size-adjust:100%}
body{margin:0;padding:0;background:radial-gradient(900px 420px at 88% -2%,rgba(72,127,184,.28),transparent 62%),radial-gradient(700px 380px at 4% 100%,rgba(44,110,158,.18),transparent 60%),linear-gradient(180deg,#0D1626 0%,#0A0F1A 55%,#070B13 100%);min-height:100vh;color:var(--text);font:14px/1.55 system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif}
.wrap{max-width:1040px;margin:0 auto;padding:22px 16px 44px}
header{padding:22px 22px 20px;margin-bottom:20px;border-radius:22px;background:linear-gradient(180deg,#16223A,#101829);border:1px solid #26395A;box-shadow:0 16px 40px rgba(0,0,0,.32);position:relative;overflow:hidden}
header:before{content:"";position:absolute;left:22px;top:34px;bottom:34px;width:4px;border-radius:3px;background:linear-gradient(180deg,var(--accent),#2D7BB0)}
.eyebrow{margin:0 0 8px;color:var(--dim);font-size:11px;font-weight:700;letter-spacing:.18em}
h1{margin:0 0 12px;font-size:32px;line-height:1.2;letter-spacing:-.01em;padding-left:18px}
.meta{margin:0;padding-left:18px;color:var(--muted);font-size:13px;display:flex;flex-wrap:wrap;gap:8px 16px}
.meta b{color:#DCE9FA;font-weight:600}
.live{display:inline-flex;align-items:center;gap:6px;color:#88DEFF;font-weight:700;font-size:11px;letter-spacing:.1em;border:1px solid rgba(90,200,250,.35);background:rgba(90,200,250,.1);border-radius:999px;padding:3px 10px;margin-left:18px}
.live i{width:6px;height:6px;border-radius:50%;background:var(--accent);display:inline-block}
section{margin-top:22px}
h2{display:flex;align-items:center;gap:10px;margin:0 0 12px;font-size:17px;font-weight:700;color:#DCE9FA}
h2:before{content:"";width:4px;height:18px;border-radius:3px;background:linear-gradient(180deg,var(--accent),#2D7BB0);flex:none}
h2 .count{margin-left:auto;color:var(--dim);font-size:12px;font-weight:600;letter-spacing:.02em}
.list{display:flex;flex-direction:column;gap:8px}
.row{display:grid;grid-template-columns:40px minmax(0,1fr) auto;align-items:center;gap:10px;padding:12px 14px;border-radius:18px;background:linear-gradient(180deg,rgba(23,35,56,.9),rgba(14,20,34,.95));border:1px solid #22385A;box-shadow:0 4px 14px rgba(0,0,0,.18)}
.row.top{background:linear-gradient(180deg,#1E304E,#121C2E);border-color:rgba(90,200,250,.4);box-shadow:0 6px 20px rgba(30,90,140,.18)}
.rank{width:32px;height:32px;border-radius:50%;display:flex;align-items:center;justify-content:center;font-size:13px;font-weight:700;color:var(--muted);background:rgba(143,163,196,.08);border:1px solid rgba(143,163,196,.18);font-variant-numeric:tabular-nums}
.row.top .rank{color:#0A1424;background:#FFD23F;border-color:#FFD23F}
.row.top:nth-child(2) .rank{background:#C4D6EC;border-color:#C4D6EC}
.row.top:nth-child(3) .rank{background:#D69862;border-color:#D69862}
.info{min-width:0}
.name{display:block;font-size:15px;font-weight:700;color:var(--text);overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.sub{display:block;margin-top:2px;color:var(--muted);font-size:12px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.value{font-size:18px;font-weight:700;color:var(--accent);font-variant-numeric:tabular-nums;white-space:nowrap;text-align:right;letter-spacing:-.01em}
.empty{padding:16px;border-radius:16px;border:1px dashed #2A4468;color:var(--muted);background:rgba(14,22,38,.6);text-align:center;font-size:13px}
footer{margin-top:28px;padding-top:16px;border-top:1px solid rgba(60,90,130,.35);display:flex;flex-wrap:wrap;gap:6px 16px;justify-content:space-between;color:var(--dim);font-size:12px}
@media (max-width:560px){.wrap{padding:14px 12px 32px}header{padding:18px 16px 16px;border-radius:18px}header:before{left:16px;top:26px;bottom:26px}h1{font-size:25px;padding-left:14px}.meta{padding-left:14px;font-size:12px}.live{margin-left:14px;margin-top:10px}.row{grid-template-columns:34px minmax(0,1fr) auto;gap:8px;padding:10px 11px;border-radius:15px}.rank{width:28px;height:28px;font-size:12px}.name{font-size:14px}.value{font-size:16px}.sub{font-size:11px}}
@media (prefers-reduced-motion:no-preference){header,.row{transition:transform .18s ease,border-color .18s ease}.row:hover{transform:translateY(-1px);border-color:rgba(90,200,250,.45)}}
@media print{body{background:#fff;color:#111}header,.row{background:#fff;border-color:#ccc;box-shadow:none}.value,h2,.eyebrow{color:#111}footer{color:#555}}
""".trimIndent())
        append("</style></head><body><div class=\"wrap\">")
        append("<header><p class=\"eyebrow\">WEATHER ATLAS · 气象排行榜</p><h1>全国排行</h1>")
        append("<p class=\"meta\"><span>全国${esc(updated)}数据 · <b>$liveCount</b> / $totalCount 个区县有数据</span><span>当前范围：${esc(scopeLabel)}</span></p>")
        append("<div class=\"live\"><i></i>LIVE $liveCount</div></header>")
        cats.forEach { cat ->
            append("<section><h2>${esc(cat.title)}<span class=\"count\">${cat.list.size} 条</span></h2><div class=\"list\">")
            if (cat.list.isEmpty()) append("<div class=\"empty\">暂无数据</div>")
            else cat.list.forEachIndexed { i, c ->
                val topCls = if (i < 3) " top" else ""
                append("<div class=\"row$topCls\"><span class=\"rank\">${i + 1}</span>")
                append("<span class=\"info\"><span class=\"name\">${esc(c.name)}</span>")
                append("<span class=\"sub\">${esc(c.prov)} · ${esc(c.weatherText)}</span></span>")
                append("<span class=\"value\">${esc(cat.valueText(c))}</span></div>")
            }
            append("</div></section>")
        }
        append("<footer><span>天气 Atlas · 数据仅供参考</span><span>生成于 ${esc(stamp())}</span></footer></div></body></html>")
    }

    /** 气温点图自包含 HTML：内联 2875 县数据，Canvas 绘点，悬停 1 秒或点击显示 tooltip。 */
    fun buildTempHtml(
        counties: List<County>,
        provinces: List<ProvinceShape>,
        bounds: MapBounds,
        timeLabel: String,
    ): String {
        val proj = Projection(bounds)
        val paths = exportProvCenters(provinces)
        val countiesJson = StringBuilder("[")
        counties.forEachIndexed { i, c ->
            if (i > 0) countiesJson.append(',')
            countiesJson.append("[").append(fmtCoord(proj.x(c.lon))).append(',').append(fmtCoord(proj.y(c.lat)))
                .append(',').append(fmtCoord(proj.refW)).append(',').append(fmtCoord(proj.refH))
                .append(",\"").append(escJs(c.name)).append("\",\"").append(escJs(c.prov)).append("\",\"")
                .append(escJs(c.city)).append("\",\"").append(escJs(c.weatherText)).append("\",")
                .append(c.t?.let { fmtNum(it) } ?: "null").append(',')
                .append(c.rh?.let { fmtNum(it.toDouble()) } ?: "null").append(',')
                .append(c.ws?.let { fmtNum(it) } ?: "null").append(",\"")
                .append(escJs(c.windDir ?: "--")).append("\",")
                .append(c.hi?.let { fmtNum(it) } ?: "null").append(',')
                .append(c.lo?.let { fmtNum(it) } ?: "null").append(',')
                .append(c.pm?.let { fmtNum(it) } ?: "null").append(']')
        }
        countiesJson.append(']')
        val pathJson = StringBuilder("[")
        paths.forEachIndexed { i, (name, lon, lat) ->
            if (i > 0) pathJson.append(',')
            pathJson.append("[\"").append(escJs(name)).append("\",")
                .append(fmtCoord(proj.x(lon))).append(',').append(fmtCoord(proj.y(lat))).append(']')
        }
        pathJson.append(']')
        val ringJson = StringBuilder("[")
        provinces.forEachIndexed { pi, p ->
            if (pi > 0) ringJson.append(',')
            ringJson.append("[")
            p.rings.forEachIndexed { ri, ring ->
                if (ri > 0) ringJson.append(',')
                ringJson.append("[")
                ring.forEachIndexed { i, (lon, lat) ->
                    if (i > 0) ringJson.append(',')
                    ringJson.append('[').append(fmtCoord(proj.x(lon))).append(',').append(fmtCoord(proj.y(lat))).append(']')
                }
                ringJson.append(']')
            }
            ringJson.append(']')
        }
        ringJson.append(']')
        val boundsJson = "[${fmtCoord(proj.refW)},${fmtCoord(proj.refH)}]"

        return buildString {
            append("""<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">""")
            append("""<meta name="viewport" content="width=device-width,initial-scale=1">""")
            append("<title>天气 Atlas 全国气温点图</title><style>")
            append("""*{box-sizing:border-box}body{margin:0;background:#0a0f1a;color:#e8eef9;font:14px/1.5 system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif}""")
            append("""header{padding:18px 24px 8px}h1{margin:0;font-size:22px}.sub{color:#8fa3c4;font-size:13px}""")
            append("""#wrap{position:relative;width:100%;height:calc(100vh - 90px);min-height:520px}canvas{width:100%;height:100%;display:block;cursor:crosshair}""")
            append("""#tip{position:absolute;display:none;pointer-events:none;background:rgba(18,26,43,.96);border:1px solid #2a3a5c;border-radius:10px;padding:10px 12px;min-width:170px;font-size:12px;box-shadow:0 8px 24px rgba(0,0,0,.45);z-index:5}""")
            append("""#tip b{font-size:14px;color:#e8eef9}#tip .t{font-size:20px;color:#5ac8fa;font-weight:700}#tip .d{color:#8fa3c4}""")
            append("""#legend{position:absolute;left:16px;bottom:16px;background:rgba(10,19,34,.85);border-radius:10px;padding:8px 12px;font-size:12px;color:#8fa3c4;display:flex;align-items:center;gap:4px}""")
            append("""#legend i{display:inline-block;width:18px;height:10px;border-radius:3px}""")
            append("</style></head><body><header><h1>全国气温点图</h1>")
            append("<div class=\"sub\">天气 Atlas · 全国${esc(timeLabel)}数据 · 共 ${counties.size} 个区县 · 鼠标悬停 1 秒或点击圆点查看详情</div></header>")
            append("<div id=\"wrap\"><canvas id=\"cv\"></canvas><div id=\"tip\"></div><div id=\"legend\">气温 ")
            listOf(-20.0, -10.0, 0.0, 10.0, 20.0, 30.0).forEach {
                val argb = tempColor(it).toArgb()
                val hex = "#%06X".format(argb and 0xFFFFFF)
                append("<i style=\"background:$hex\"></i>")
            }
            append(" -20° ~ 30°</div></div><script>")
            append("const DATA=$countiesJson,SIZE=$boundsJson,LABELS=$pathJson,RINGS=$ringJson;")
            append("""
const cv=document.getElementById('cv'),ctx=cv.getContext('2d'),tip=document.getElementById('tip'),wrap=document.getElementById('wrap');
const stops=[[0,[59,76,202]],[.3,[47,143,224]],[.5,[52,195,180]],[.7,[232,197,71]],[.85,[240,138,60]],[1,[224,69,60]]];
function tc(t){if(t==null)return '#334155';const v=Math.max(0,Math.min(1,(t+20)/50));for(let i=0;i<stops.length-1;i++){const[a,c0]=stops[i],[b,c1]=stops[i+1];if(v>=a&&v<=b){const f=(v-a)/(b-a);return 'rgb('+c0.map((x,j)=>Math.round(x+(c1[j]-x)*f)).join(',')+')'}}return '#e0453c'}
let W=0,H=0,fit=1,ox=0,oy=0,hoverTimer=null,active=-1;
function resize(){const r=wrap.getBoundingClientRect(),d=window.devicePixelRatio||1;W=r.width;H=r.height;cv.width=W*d;cv.height=H*d;ctx.setTransform(d,0,0,d,0,0);fit=Math.min((W-24)/SIZE[0],(H-24)/SIZE[1]);ox=(W-SIZE[0]*fit)/2;oy=(H-SIZE[1]*fit)/2;draw()}
function px(x){return ox+x*fit}function py(y){return oy+y*fit}
function draw(){ctx.clearRect(0,0,W,H);ctx.fillStyle='#0a0f1a';ctx.fillRect(0,0,W,H);
RINGS.forEach(r=>{r.forEach(ring=>{if(ring.length<3)return;ctx.beginPath();ring.forEach((p,i)=>i?ctx.lineTo(px(p[0]),py(p[1])):ctx.moveTo(px(p[0]),py(p[1])));ctx.closePath();ctx.fillStyle='rgba(52,80,120,.32)';ctx.fill();ctx.strokeStyle='rgba(143,180,220,.55)';ctx.lineWidth=.8;ctx.stroke()})});
DATA.forEach((d,i)=>{ctx.beginPath();ctx.arc(px(d[0]),py(d[1]),i===active?5:2.4,0,Math.PI*2);ctx.fillStyle=i===active?'#ffd166':tc(d[8]);ctx.fill()});
ctx.fillStyle='#e2ecf8';ctx.font='bold 11px sans-serif';ctx.textAlign='center';LABELS.forEach(l=>ctx.fillText(l[0],px(l[1]),py(l[2])))}
function showTip(i,clientX,clientY){active=i;draw();const d=DATA[i],r=wrap.getBoundingClientRect();
const v=(k,u)=>d[k]==null?'--':d[k]+(u||'');
tip.innerHTML='<b>'+d[4]+'</b> <span class="d">'+d[5]+'</span><div class="t">'+v(8,'°')+'</div><div class="d">'+d[7]+' · '+d[6]+'</div><div class="d">湿度 '+v(9,'%')+' · 风 '+v(10,' km/h')+' '+d[11]+'</div><div class="d">最高 '+v(12,'°')+' / 最低 '+v(13,'°')+' · PM2.5 '+v(14)+'</div>';
tip.style.display='block';const x=Math.min(Math.max(8,clientX-r.left+12),r.width-200),y=Math.min(Math.max(8,clientY-r.top+12),r.height-130);tip.style.left=x+'px';tip.style.top=y+'px'}
function hideTip(){active=-1;tip.style.display='none';draw()}
function pick(e){const r=wrap.getBoundingClientRect(),mx=e.clientX-r.left,my=e.clientY-r.top;let best=-1,bd=64;for(let i=0;i<DATA.length;i++){const dx=px(DATA[i][0])-mx,dy=py(DATA[i][1])-my,d2=dx*dx+dy*dy;if(d2<bd){bd=d2;best=i}}return best}
cv.addEventListener('mousemove',e=>{clearTimeout(hoverTimer);const i=pick(e);if(i<0){hideTip();return}if(i!==active){hideTip()}hoverTimer=setTimeout(()=>showTip(i,e.clientX,e.clientY),1000)});
cv.addEventListener('mouseleave',()=>{clearTimeout(hoverTimer);hideTip()});
cv.addEventListener('click',e=>{clearTimeout(hoverTimer);const i=pick(e);if(i>=0)showTip(i,e.clientX,e.clientY);else hideTip()});
window.addEventListener('resize',resize);resize();
            """.trimIndent())
            append("</script></body></html>")
        }
    }

    /** 打包给定 URL 列表为 zip（每张按 frameStamp 命名），返回 zip 文件。 */
    suspend fun buildFramesZip(
        ctx: Context,
        frames: List<RadarFrame>,
        fileName: String,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): File = withContext(Dispatchers.IO) {
        val data = frames.mapIndexed { idx, f ->
            val bytes = Repo.fetchBytes(f.url)
            onProgress(idx + 1, frames.size)
            frameStamp(f) to bytes
        }
        val out = java.io.ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            val used = HashSet<String>()
            data.forEach { (stamp, bytes) ->
                if (bytes == null) return@forEach
                val base = safeName(stamp)
                var name = "$base.png"
                var i = 1
                while (!used.add(name)) name = "${base}_$i.png".also { i++ }
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        val zipBytes = out.toByteArray()
        if (zipBytes.isEmpty()) throw IllegalStateException("没有可打包的图片")
        saveToDownloads(ctx, fileName, zipBytes)
    }

    private fun fmtCoord(v: Float): String = "%.2f".format(Locale.US, v)
    private fun fmtCoord(v: Double): String = "%.2f".format(Locale.US, v)
    private fun fmtNum(v: Double): String = "%.1f".format(Locale.US, v)
    private fun fmtNum(v: Float): String = "%.1f".format(Locale.US, v)
    fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;")
        .replace(">", "&gt;").replace("\"", "&quot;")
    private fun escJs(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")
        .replace("\r", "").replace("\n", " ")

    // ==================== 新版导出：数据 JSON + 模板渲染 ====================

    private fun jstr(s: String?): String = "\"" + escJs(s ?: "") + "\""
    private fun numOrNull(v: Double?): String = v?.let { fmtNum(it) } ?: "null"
    private fun numOrNull(v: Float?): String = v?.let { fmtNum(it) } ?: "null"


    /** 图层色标（与 MapScreen 一致）。 */
    private fun layerStops(kind: String): List<Pair<Double, Int>> = when (kind) {
        "precip" -> listOf(0.0 to 0xFFB8E6FF.toInt(), 1.0 to 0xFF6FB3FF.toInt(), 10.0 to 0xFF3B82F6.toInt(), 20.0 to 0xFF1D4ED8.toInt(), 50.0 to 0xFF7C3AED.toInt())
        "humidity" -> listOf(0.0 to 0xFFB45309.toInt(), 40.0 to 0xFFD97706.toInt(), 60.0 to 0xFF84CC16.toInt(), 75.0 to 0xFF22C55E.toInt(), 90.0 to 0xFF0EA5E9.toInt())
        "pressure" -> listOf(980.0 to 0xFF7C3AED.toInt(), 995.0 to 0xFF2563EB.toInt(), 1010.0 to 0xFF0EA5E9.toInt(), 1025.0 to 0xFF22C55E.toInt(), 1040.0 to 0xFFF59E0B.toInt())
        "visibility" -> listOf(0.0 to 0xFFDC2626.toInt(), 2.0 to 0xFFF59E0B.toInt(), 5.0 to 0xFFFDE047.toInt(), 10.0 to 0xFF86EFAC.toInt(), 20.0 to 0xFF38BDF8.toInt())
        "aqi" -> listOf(0.0 to 0xFF22C55E.toInt(), 50.0 to 0xFFEAB308.toInt(), 100.0 to 0xFFF97316.toInt(), 150.0 to 0xFFEF4444.toInt(), 200.0 to 0xFF7E22CE.toInt())
        "gust", "wind" -> listOf(0.0 to 0xFF6FB3FF.toInt(), 15.0 to 0xFF4DD6A8.toInt(), 30.0 to 0xFFFFD166.toInt(), 60.0 to 0xFFFF9F43.toInt(), 90.0 to 0xFFFF4D4D.toInt())
        else -> listOf(-20.0 to 0xFF3B4CCA.toInt(), -10.0 to 0xFF2F8FE0.toInt(), 0.0 to 0xFF34C3B4.toInt(), 10.0 to 0xFFE8C547.toInt(), 20.0 to 0xFFF08A3C.toInt(), 30.0 to 0xFFE0453C.toInt())
    }

    /** 省界/省名/区县投影坐标（供 HTML 模板共用）。 */
    private fun geoJson(provinces: List<ProvinceShape>, bounds: MapBounds): Pair<String, String> {
        val proj = Projection(bounds)
        val rings = StringBuilder("[")
        provinces.forEachIndexed { pi, p ->
            if (pi > 0) rings.append(',')
            rings.append('[')
            p.rings.forEachIndexed { ri, ring ->
                if (ri > 0) rings.append(',')
                rings.append('[')
                ring.forEachIndexed { i, (lon, lat) ->
                    if (i > 0) rings.append(',')
                    rings.append('[').append(fmtCoord(proj.x(lon))).append(',').append(fmtCoord(proj.y(lat))).append(']')
                }
                rings.append(']')
            }
            rings.append(']')
        }
        rings.append(']')
        val labels = StringBuilder("[")
        exportProvCenters(provinces).forEachIndexed { i, (name, lon, lat) ->
            if (i > 0) labels.append(',')
            labels.append('[').append(jstr(name)).append(',').append(fmtCoord(proj.x(lon))).append(',').append(fmtCoord(proj.y(lat))).append(']')
        }
        labels.append(']')
        return rings.toString() to labels.toString()
    }

    /** 2875 县定长数组（与模板一致）：0x 1y 2name 3prov 4city 5weather 6t 7rh 8ws 9windDir 10hi 11lo 12pm 13p 14pressure 15vis 16gust 17dew 18at 19aqi */
    private fun countiesJson(counties: List<County>, bounds: MapBounds): String {
        val proj = Projection(bounds)
        val sb = StringBuilder("[")
        counties.forEachIndexed { i, c ->
            if (i > 0) sb.append(',')
            sb.append('[')
                .append(fmtCoord(proj.x(c.lon))).append(',').append(fmtCoord(proj.y(c.lat))).append(',')
                .append(jstr(c.name)).append(',').append(jstr(c.prov)).append(',').append(jstr(c.city)).append(',')
                .append(jstr(c.weatherText)).append(',')
                .append(numOrNull(c.t)).append(',').append(c.rh?.toString() ?: "null").append(',')
                .append(numOrNull(c.ws)).append(',').append(jstr(c.windDir)).append(',')
                .append(numOrNull(c.hi)).append(',').append(numOrNull(c.lo)).append(',')
                .append(numOrNull(c.pm)).append(',').append(numOrNull(c.p)).append(',')
                .append(numOrNull(c.pressure)).append(',').append(numOrNull(c.vis)).append(',')
                .append(numOrNull(c.gust)).append(',')
                .append(numOrNull(c.dew)).append(',').append(numOrNull(c.at)).append(',')
                .append(c.pm?.let { fmtNum(it * 2.0) } ?: "null").append(']')
        }
        return sb.append(']').toString()
    }

    /** 单个图层点图 HTML 数据（适配 layer-template.html）。 */
    fun buildLayerHtmlData(
        counties: List<County>, provinces: List<ProvinceShape>, bounds: MapBounds,
        kind: String, updated: String,
    ): String {
        val proj = Projection(bounds)
        val provs = provinces.joinToString(",", prefix = "[", postfix = "]") { p ->
            val rings = p.rings.joinToString(",", prefix = "[", postfix = "]") { ring ->
                ring.joinToString(",", prefix = "[", postfix = "]") { (lon, lat) ->
                    "[${fmtCoord(proj.x(lon))},${fmtCoord(proj.y(lat))}]"
                }
            }
            "[" + jstr(p.name) + ",null," + rings + "]"
        }
        val labels = exportProvCenters(provinces).joinToString(",", prefix = "[", postfix = "]") { (name, lon, lat) ->
            "[" + jstr(name) + "," + fmtCoord(proj.x(lon)) + "," + fmtCoord(proj.y(lat)) + "]"
        }
        val title = layerLegend(kind).first
        return "{\"layer\":${jstr(kind)},\"title\":\"全国${escJs(title)}图\",\"time\":${jstr(updated)}," +
            "\"source\":\"天气 Atlas\",\"bounds\":[${fmtCoord(proj.refW)},${fmtCoord(proj.refH)}]," +
            "\"_proj\":[${fmtCoord(bounds.minLon)},${fmtCoord(bounds.minLat)},${fmtCoord(bounds.maxLon)},${fmtCoord(bounds.maxLat)}]," +
            "\"provinces\":$provs,\"labels\":$labels,\"counties\":${countiesJson(counties, bounds)}}"
    }

    fun buildLayerHtml(
        ctx: Context, counties: List<County>, provinces: List<ProvinceShape>, bounds: MapBounds,
        kind: String, updated: String,
    ): String = renderTemplate(ctx, "layer-template.html", buildLayerHtmlData(counties, provinces, bounds, kind, updated))

    /** 风场图 HTML 数据（适配 wind-template.html；投影坐标 + _proj 供模板反查经纬度）。 */
    fun buildWindHtmlData(
        counties: List<County>, provinces: List<ProvinceShape>, bounds: MapBounds, updated: String,
    ): String {
        val proj = Projection(bounds)
        val provs = provinces.joinToString(",", prefix = "[", postfix = "]") { p ->
            val rings = p.rings.joinToString(",", prefix = "[", postfix = "]") { ring ->
                ring.joinToString(",", prefix = "[", postfix = "]") { (lon, lat) ->
                    "[${fmtCoord(proj.x(lon))},${fmtCoord(proj.y(lat))}]"
                }
            }
            "[" + jstr(p.name) + ",null," + rings + "]"
        }
        val labels = exportProvCenters(provinces).joinToString(",", prefix = "[", postfix = "]") { (name, lon, lat) ->
            "[" + jstr(name) + "," + fmtCoord(proj.x(lon)) + "," + fmtCoord(proj.y(lat)) + "]"
        }
        val valid = counties.count { it.ws != null && !it.windDir.isNullOrBlank() }
        return "{\"meta\":{\"title\":\"全国风场图\",\"updated\":${jstr(updated)}," +
            "\"generated\":${jstr(stamp())},\"source\":\"天气 Atlas\",\"counties\":${counties.size}}," +
            "\"bounds\":[${fmtCoord(proj.refW)},${fmtCoord(proj.refH)}]," +
            "\"_proj\":[${fmtCoord(bounds.minLon)},${fmtCoord(bounds.minLat)},${fmtCoord(bounds.maxLon)},${fmtCoord(bounds.maxLat)}]," +
            "\"provinces\":$provs,\"labels\":$labels," +
            "\"stations\":$valid,\"counties\":${countiesJson(counties, bounds)}}"
    }

    fun buildWindHtml(
        ctx: Context, counties: List<County>, provinces: List<ProvinceShape>, bounds: MapBounds, updated: String,
    ): String = renderTemplate(ctx, "wind-template.html", buildWindHtmlData(counties, provinces, bounds, updated))

    /** 台风路径投影点数组（供全页模板）。 */
    private fun buildTyphoonsJson(typhoons: List<com.weather.atlas.data.Typhoon>, bounds: MapBounds): String {
        val proj = Projection(bounds)
        return typhoons.joinToString(",", prefix = "[", postfix = "]") { ty ->
            val pts = ty.points.joinToString(",", prefix = "[", postfix = "]") { p ->
                "[${fmtCoord(proj.x(p.lon))},${fmtCoord(proj.y(p.lat))},${numOrNull(p.wind)},${numOrNull(p.pressure)},${jstr(p.level)},${if (p.forecast) 1 else 0},${jstr(isoTyphoonTime(p.time, p.timeMs))},${p.circles.size}]"
            }
            "{\"id\":${jstr(ty.id)},\"name\":${jstr(ty.name)},\"cnName\":${jstr(ty.cnName)},\"status\":${jstr(ty.status)},\"year\":${ty.year},\"number\":${jstr(ty.number)},\"points\":$pts}"
        }
    }

    /** 全页全国天气地图 HTML：地图 + 9 图层 + 历史气温/云图/雷达/风场 + 今年与昨年台风。 */
    suspend fun buildFullPageHtml(
        ctx: Context,
        counties: List<County>,
        provinces: List<ProvinceShape>,
        bounds: MapBounds,
        updated: String,
        tempFrames: List<RadarFrame>,
        satFrames: List<RadarFrame>,
        radarFrames: List<RadarFrame>,
        windFrames: List<RadarFrame>,
        typhoonsThisYear: List<com.weather.atlas.data.Typhoon>,
        typhoonsLastYear: List<com.weather.atlas.data.Typhoon>,
    ): String {
        val (rings, labels) = geoJson(provinces, bounds)
        val history = ArrayList<String>()
        suspend fun addFrames(kind: String, frames: List<RadarFrame>, max: Int) {
            frames.sortedBy { nmcRadarEpochOf(it).let { ep -> if (ep > 0L) ep else Repo.nmcRadarEpoch(it.url) } }
                .takeLast(max).forEach { f ->
                val b = Repo.fetchBytes(f.url, persistImg = false) ?: return@forEach
                history.add("{\"kind\":${jstr(kind)},\"time\":${jstr(frameStamp(f))},\"label\":${jstr(f.time)},\"dataUri\":${jstr(dataUri(b))}}")
            }
        }
        // 全页单文件内嵌帧不能无限膨胀（手机内存有限），保留每类较新的帧：
        // 雷达 120 帧≈12h、云图 60、气温 48、风场 24。
        addFrames("history", tempFrames, 48)
        addFrames("cloud", satFrames, 60)
        addFrames("radar", radarFrames, 120)
        addFrames("wind", windFrames, 24)
        val yearNow = java.time.LocalDate.now().year
        val ty = "{\"${yearNow}\":${buildTyphoonsJson(typhoonsThisYear, bounds)},\"${yearNow - 1}\":${buildTyphoonsJson(typhoonsLastYear, bounds)}}"
        val data = "{\"meta\":{\"title\":\"全国天气地图\",\"updated\":${jstr(updated)},\"generated\":${jstr(stamp())}}," +
            "\"bounds\":{\"w\":${fmtCoord(Projection(bounds).refW)},\"h\":${fmtCoord(Projection(bounds).refH)}}," +
            "\"_proj\":[${fmtCoord(bounds.minLon)},${fmtCoord(bounds.minLat)},${fmtCoord(bounds.maxLon)},${fmtCoord(bounds.maxLat)}]," +
            "\"rings\":$rings,\"provinceLabels\":$labels,\"counties\":${countiesJson(counties, bounds)}," +
            "\"history\":[${history.joinToString(",")}],\"typhoons\":$ty}"
        return renderTemplate(ctx, "full-page-template.html", data)
    }

    /** 台风时间：yyyyMMddHHmm → ISO 本地时间字符串（供 HTML Date.parse）。 */
    private fun isoTyphoonTime(raw: String, timeMs: Long = 0L): String {
        val s = raw.trim()
        if (s.length >= 12 && s.take(12).all { it.isDigit() }) {
            return "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}T" +
                "${s.substring(8, 10)}:${s.substring(10, 12)}:00"
        }
        if (s.length >= 8 && s.take(8).all { it.isDigit() }) {
            return "${s.substring(0, 4)}-${s.substring(4, 6)}-${s.substring(6, 8)}T00:00:00"
        }
        if (s.contains("-") || s.contains("T")) return s
        if (timeMs > 0L) {
            val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
            return fmt.format(java.util.Date(timeMs))
        }
        return s
    }

    /** 台风动态 HTML 数据（适配 typhoon-template.html）。 */
    fun buildTyphoonHtmlData(
        typhoons: List<com.weather.atlas.data.Typhoon>,
        provinces: List<ProvinceShape>,
        bounds: MapBounds,
        mode: String,
        selectedYear: Int,
        availableYears: List<Int>,
    ): String {
        val rings = provinces.joinToString(",", prefix = "[", postfix = "]") { p ->
            p.rings.joinToString(",", prefix = "[", postfix = "]") { r ->
                r.joinToString(",", prefix = "[", postfix = "]") { (lon, lat) ->
                    "[${fmtCoord(lon)},${fmtCoord(lat)}]"
                }
            }
        }
        val ty = typhoons.joinToString(",", prefix = "[", postfix = "]") { t ->
            val st = when {
                t.retired -> "retired"
                t.status == "活跃" -> "active"
                t.status == "停止编号" -> "stopped"
                else -> "unknown"
            }
            val pts = t.points.joinToString(",", prefix = "[", postfix = "]") { pt ->
                val circles = pt.circles.joinToString(",", prefix = "[", postfix = "]") { wc ->
                    val lv = if (wc.levelTag.contains("50") || wc.levelTag.contains("64")) 10 else 7
                    val km = maxOf(wc.ne, wc.se, wc.sw, wc.nw)
                    "{\"level\":$lv,\"km\":${fmtNum(km)}}"
                }
                "{\"t\":${jstr(isoTyphoonTime(pt.time, pt.timeMs))},\"lon\":${fmtNum(pt.lon)},\"lat\":${fmtNum(pt.lat)}," +
                    "\"v\":${numOrNull(pt.wind)},\"p\":${numOrNull(pt.pressure)}," +
                    "\"lvl\":${typhoonLevel(pt.level)},\"kind\":${if (pt.forecast) "\"fc\"" else "\"obs\""}," +
                    "\"speed\":${numOrNull(pt.speed)},\"circles\":$circles}"
            }
            "{\"id\":${jstr(t.id)},\"cn\":${jstr(t.cnName.ifBlank { t.name })},\"en\":${jstr(t.name)}," +
            "\"year\":${t.year},\"status\":${jstr(st)},\"statusLabel\":${jstr(t.status)},\"points\":$pts}"
        }
        val dataYears = typhoons.map { it.year }.filter { it > 0 }.distinct()
        val currentYear = java.time.LocalDate.now().year
        // 选定年份必须落在真实数据里；否则回退到最新有数据的年份（避免 2026/2025 空页面）
        val fallbackYear = when {
            dataYears.contains(selectedYear) -> selectedYear
            dataYears.isNotEmpty() -> dataYears.maxOrNull()!!
            else -> selectedYear
        }
        val finalSelected = if (mode == "single") selectedYear else fallbackYear
        // 年份按钮只列真实有数据的年份，避免切到空年份看到 0 个台风
        val yearsList = (if (dataYears.isNotEmpty()) dataYears else availableYears + finalSelected)
            .distinct().sortedDescending()
        val years = yearsList.joinToString(",", prefix = "[", postfix = "]")
        val firstTy = typhoons.firstOrNull()
        val displayName = firstTy?.cnName?.ifBlank { firstTy.name } ?: ""
        val metaTitle = if (mode == "single" && displayName.isNotBlank()) "$displayName · 台风轨迹" else "${fallbackYear}年台风路径动态"
        return "{\"meta\":{\"title\":${jstr(metaTitle)},\"source\":\"中央气象台\",\"windUnit\":\"m/s\"}," +
            "\"mode\":${jstr(mode)},\"currentYear\":$currentYear," +
            "\"selectedYear\":$finalSelected,\"availableYears\":$years," +
            (if (mode == "single" && firstTy != null) "\"selectedId\":${jstr(firstTy.id)}," else "") +
            "\"map\":{\"name\":\"中国及西北太平洋\",\"bounds\":{\"minLon\":${fmtCoord(bounds.minLon)},\"maxLon\":${fmtCoord(bounds.maxLon)},\"minLat\":${fmtCoord(bounds.minLat)},\"maxLat\":${fmtCoord(bounds.maxLat)}},\"rings\":$rings}," +
            "\"typhoons\":$ty}"
    }

    fun typhoonLevel(level: String): Int {
        val s = level.uppercase()
        return when {
            s.contains("SUPER") || s == "超强台风" -> 5
            s.contains("STY") || s == "强台风" -> 4
            s == "TY" || s == "台风" -> 3
            s.contains("STS") || s == "强热带风暴" -> 2
            s == "TS" || s == "热带风暴" -> 1
            else -> 0
        }
    }

    fun buildTyphoonHtml(ctx: Context, data: String): String = renderTemplate(ctx, "typhoon-template.html", data)

    /** 雷达/云图缓存帧网页 HTML。 */
    suspend fun buildFramesHtml(ctx: Context, frames: List<RadarFrame>, kind: String, title: String): String {
        // 帧列表按时间升序排列，取最新的 240 帧（国家气象网 6 分钟一帧，240 帧约 24 小时）；
        // 旧实现 take(90) 取到的是最老的 90 帧，导致用户看到的时间停在几小时前。
        val ordered = frames.sortedBy { f ->
            val ep = Repo.nmcRadarEpochOf(f)
            if (ep > 0L) ep else Repo.nmcRadarEpoch(f.url)
        }.takeLast(144)
        val items = ordered.mapIndexed { i, f ->
            val b = Repo.fetchBytes(f.url, persistImg = false)
            "{\"time\":${jstr(frameStamp(f))},\"label\":${jstr(f.time)},\"dataUri\":${jstr(dataUri(b))}}"
        }.joinToString(",", prefix = "[", postfix = "]")
        val data = "{\"meta\":{\"title\":${jstr(title)},\"kind\":${jstr(kind)},\"updated\":${jstr(stamp())},\"generated\":${jstr(stamp())}},\"frames\":$items}"
        return renderTemplate(ctx, "frames-template.html", data)
    }

    /** 自制图层 PNG：精致气象台风格（留白、标题栏、地图、图例、脚注）。 */
    fun buildPolishedLayerPng(
        counties: List<County>, provinces: List<ProvinceShape>, bounds: MapBounds,
        kind: String, updated: String,
    ): Bitmap = run {
        val w = 1200
        val h = 1680
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(9, 14, 25))
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(232, 238, 249); textSize = 52f; typeface = Typeface.DEFAULT_BOLD
        }
        val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(143, 163, 196); textSize = 25f }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(90, 200, 250); textSize = 27f; typeface = Typeface.DEFAULT_BOLD }
        val leg = layerLegend(kind)
        c.drawRoundRect(36f, 32f, w - 36f, 164f, 24f, 24f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(18, 26, 43) })
        c.drawRoundRect(56f, 56f, 64f, 66f, 8f, 8f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(90, 200, 250) })
        c.drawText("全国${leg.first}图", 84f, 102f, titlePaint)
        c.drawText("天气 Atlas · 全国${updated}数据 · ${counties.count { it.hasLive }} 个区县", 60f, 142f, dimPaint)

        val mapTop = 190f
        val mapH = 1250f
        val proj = Projection(bounds)
        val scale = min((w - 80f) / proj.refW, mapH / proj.refH)
        val ox = (w - proj.refW * scale) / 2f
        val oy = mapTop + (mapH - proj.refH * scale) / 2f
        c.save(); c.translate(ox, oy); c.scale(scale, scale)
        val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(143, 180, 220); style = Paint.Style.STROKE; strokeWidth = 1.3f / scale
        }
        val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(226, 236, 248); textSize = 8.5f / scale
            textAlign = Paint.Align.CENTER; isFakeBoldText = true
            setShadowLayer(3f, 0f, 0f, Color.rgb(4, 10, 20))
        }
        val paths = buildPaths(provinces, proj)
        val provAvg = Repo.provinceTemp()
        paths.forEach { (name, path) ->
            val tc = tempColor(provAvg[name]).toArgb()
            pathPaint.color = android.graphics.Color.argb(
                68, android.graphics.Color.red(tc), android.graphics.Color.green(tc), android.graphics.Color.blue(tc),
            )
            c.drawPath(path.asAndroidPath(), pathPaint)
        }
        paths.forEach { (_, path) -> c.drawPath(path.asAndroidPath(), borderPaint) }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(45, 90, 200, 250) }
        counties.forEach { county ->
            val col = layerColorOrNull(county, kind) ?: return@forEach
            val p = proj.pt(county.lon, county.lat)
            c.drawCircle(p.x, p.y, 5.2f, haloPaint)
            dotPaint.color = col.toArgb()
            c.drawCircle(p.x, p.y, 2.9f, dotPaint)
        }
        exportProvCenters(provinces).forEach { (name, lon, lat) ->
            val p = proj.pt(lon, lat)
            c.drawText(name, p.x, p.y, namePaint)
        }
        c.restore()

        c.drawRoundRect(36f, 1470f, w - 36f, h - 36f, 22f, 22f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(18, 26, 43) })
        c.drawText("${leg.first}图例", 60f, 1520f, subPaint)
        var lx = 60f
        val ly = 1552f
        val sw = (w - 360f) / max(1, leg.second.size)
        leg.second.forEach { col ->
            c.drawRoundRect(lx, ly, lx + sw - 6f, ly + 24f, 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col })
            lx += sw
        }
        c.drawText(leg.third, 60f, 1618f, dimPaint)
        c.drawText("天气 Atlas 自制 · ${stamp()}", w - 460f, 1618f, dimPaint)
        bmp
    }

    /** 逐帧画台风路径 PNG（full=true 含全部实况+预报，false 仅截至当前帧；birthOnly=true 只画各台风生成点）。 */
    fun buildTyphoonPng(
        typhoons: List<com.weather.atlas.data.Typhoon>,
        provinces: List<ProvinceShape>,
        bounds: MapBounds,
        frameCount: Int,
        currentFrame: Int,
        title: String,
        full: Boolean,
        birthOnly: Boolean = false,
    ): Bitmap = run {
        val w = 1200
        val h = 1680
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.rgb(9, 14, 25))
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(232, 238, 249); textSize = 50f; typeface = Typeface.DEFAULT_BOLD
        }
        val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(143, 163, 196); textSize = 25f }
        c.drawRoundRect(36f, 32f, w - 36f, 164f, 24f, 24f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(18, 26, 43) })
        c.drawText(title, 60f, 100f, titlePaint)
        c.drawText("天气 Atlas · 中央气象台台风路径 · ${stamp()}", 60f, 142f, dimPaint)

        val mapTop = 190f
        val mapH = 1250f
        val proj = Projection(bounds)
        val scale = min((w - 80f) / proj.refW, mapH / proj.refH)
        val ox = (w - proj.refW * scale) / 2f
        val oy = mapTop + (mapH - proj.refH * scale) / 2f
        c.save(); c.translate(ox, oy); c.scale(scale, scale)
        val paths = buildPaths(provinces, proj)
        val pathPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(60, 52, 80, 120); style = Paint.Style.FILL
        }
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(143, 180, 220); style = Paint.Style.STROKE; strokeWidth = 1.3f / scale
        }
        val namePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(200, 218, 240); textSize = 8f / scale; textAlign = Paint.Align.CENTER
        }
        paths.forEach { (_, path) -> c.drawPath(path.asAndroidPath(), pathPaint); c.drawPath(path.asAndroidPath(), borderPaint) }
        exportProvCenters(provinces).forEach { (name, lon, lat) ->
            val p = proj.pt(lon, lat)
            c.drawText(name, p.x, p.y, namePaint)
        }
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3.2f / scale; strokeCap = Paint.Cap.ROUND
        }
        val fcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.4f / scale; color = Color.rgb(255, 209, 102)
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f / scale, 6f / scale), 0f)
        }
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(232, 238, 249); textSize = 9f / scale; isFakeBoldText = true
        }
        typhoons.forEach { ty ->
            val pts = ty.points.filter { p ->
                if (full) true else typhoonDayIndex(p.time, frameCount) in 0..currentFrame
            }
            if (birthOnly) {
                // 出生点模式：仅取该台风首个实况点（无实况则退首个点）
                val first = pts.firstOrNull { !it.forecast } ?: pts.firstOrNull() ?: return@forEach
                val bp = proj.pt(first.lon, first.lat)
                dotPaint.color = typhoonColor(first.level)
                c.drawCircle(bp.x, bp.y, 5.2f / scale, dotPaint)
                dotPaint.color = Color.argb(140, 255, 255, 255)
                c.drawCircle(bp.x, bp.y, 2.2f / scale, dotPaint)
                c.drawText(ty.cnName.ifBlank { ty.name }, bp.x + 8f / scale, bp.y - 8f / scale, labelPaint)
                return@forEach
            }
            if (pts.size < 2) return@forEach
            var prev: com.weather.atlas.data.TyphoonPoint? = null
            pts.forEach { p ->
                val cur = proj.pt(p.lon, p.lat)
                if (prev != null) {
                    val a = proj.pt(prev!!.lon, prev!!.lat)
                    if (p.forecast) c.drawLine(a.x, a.y, cur.x, cur.y, fcPaint)
                    else {
                        trackPaint.color = typhoonColor(p.level)
                        c.drawLine(a.x, a.y, cur.x, cur.y, trackPaint)
                    }
                }
                dotPaint.color = if (p.forecast) Color.rgb(255, 209, 102) else typhoonColor(p.level)
                c.drawCircle(cur.x, cur.y, (if (p.forecast) 2.4f else 3.4f) / scale, dotPaint)
                prev = p
            }
            val named = pts.firstOrNull { !it.forecast } ?: pts.first()
            val np = proj.pt(named.lon, named.lat)
            c.drawText(ty.cnName.ifBlank { ty.name }, np.x + 8f / scale, np.y - 8f / scale, labelPaint)
        }
        c.restore()
        c.drawRoundRect(36f, 1470f, w - 36f, h - 36f, 22f, 22f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(18, 26, 43) })
        c.drawText(if (birthOnly) "各台风生成点（首个实况位置）· 配色为生成时强度" else "强度配色：热带低压 → 超强台风", 60f, 1530f, dimPaint)
        val cols = listOf(0xFF38BDF8, 0xFF4DD6A8, 0xFFFFD166, 0xFFFF9F43, 0xFFF05252, 0xFFC026D3)
        cols.forEachIndexed { i, col ->
            c.drawRoundRect(60f + i * 100f, 1554f, 146f + i * 100f, 1580f, 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col.toInt() })
        }
        c.drawText("天气 Atlas 自制 · 共 ${typhoons.size} 个台风", 60f, 1620f, dimPaint)
        bmp
    }

    private fun typhoonDayIndex(time: String, frameCount: Int): Int {
        val d = time.trim()
        if (d.length < 8) return (frameCount - 1).coerceAtLeast(0)
        val day = d.substring(0, 8).toLongOrNull() ?: return (frameCount - 1).coerceAtLeast(0)
        val now = java.time.LocalDate.now()
        val start = java.time.LocalDate.of(now.year, 1, 1).toEpochDay()
        val cur = try {
            java.time.LocalDate.of((day / 10000).toInt(), ((day / 100) % 100).toInt(), (day % 100).toInt()).toEpochDay()
        } catch (e: Exception) { return (frameCount - 1).coerceAtLeast(0) }
        return (cur - start).toInt().coerceIn(0, (frameCount - 1).coerceAtLeast(0))
    }

    fun typhoonColor(level: String): Int = when (level.uppercase()) {
        "TD", "热带低压" -> 0xFF38BDF8.toInt()
        "TS", "热带风暴" -> 0xFF4DD6A8.toInt()
        "STS", "强热带风暴" -> 0xFFFFD166.toInt()
        "TY", "台风" -> 0xFFFF9F43.toInt()
        "STY", "强台风" -> 0xFFF05252.toInt()
        "SUPERTY", "SUPER TY", "超强台风" -> 0xFFC026D3.toInt()
        else -> 0xFF5AC8FA.toInt()
    }

    suspend fun buildTyphoonGif(
        typhoons: List<com.weather.atlas.data.Typhoon>,
        provinces: List<ProvinceShape>,
        bounds: MapBounds,
        frameCount: Int,
        ctx: Context,
    ): File {
        val frames = (0 until frameCount.coerceAtMost(40)).map { i ->
            buildTyphoonPng(typhoons, provinces, bounds, frameCount, i, "台风路径动态", false)
        }
        return saveToDownloads(ctx, "台风-动态-${stamp()}.gif", encodeGif(frames, delayMs = 180))
    }

    /** 纯 Kotlin GIF89a 编码器：216 色 6x6x6 调色板 + LZW。 */
    private fun encodeGif(frames: List<Bitmap>, delayMs: Int): ByteArray {
        if (frames.isEmpty()) throw IllegalStateException("没有可编码的帧")
        val pal = IntArray(216)
        var idx = 0
        for (r in 0..5) for (g in 0..5) for (b in 0..5) pal[idx++] = (r * 51) shl 16 or (g * 51 shl 8) or (b * 51)
        val w = frames[0].width
        val h = frames[0].height
        val out = ByteArrayOutputStream()
        fun wb(v: Int) = out.write(v and 0xFF)
        fun ws(s: String) = s.forEach { wb(it.code) }
        fun ww(v: Int) { wb(v); wb(v shr 8) }
        ws("GIF89a"); ww(w); ww(h)
        wb(0xF7); wb(0); wb(0)
        pal.forEach { col -> wb((col shr 16) and 0xFF); wb((col shr 8) and 0xFF); wb(col and 0xFF) }
        wb(0x21); wb(0xFF); wb(11); ws("NETSCAPE2.0"); wb(3); wb(1); ww(0); wb(0)
        val sample = IntArray(w * h)
        frames.forEach { bmp ->
            bmp.getPixels(sample, 0, w, 0, 0, w, h)
            val indexed = ByteArray(sample.size)
            for (i in sample.indices) {
                val col = sample[i]
                val r = (col shr 16) and 0xFF
                val g = (col shr 8) and 0xFF
                val b = col and 0xFF
                indexed[i] = (((r * 5 + 127) / 255) * 36 + ((g * 5 + 127) / 255) * 6 + ((b * 5 + 127) / 255)).toByte()
            }
            wb(0x21); wb(0xF9); wb(4); wb(4); ww(delayMs / 10); wb(0); wb(0)
            wb(0x2C); ww(0); ww(0); ww(w); ww(h); wb(0)
            wb(8)
            writeLzw(indexed, 8, out)
        }
        wb(0x3B)
        return out.toByteArray()
    }

    private fun writeLzw(data: ByteArray, minCodeSize: Int, out: ByteArrayOutputStream) {
        val clear = 1 shl minCodeSize
        val eoi = clear + 1
        var codeSize = minCodeSize + 1
        var next = eoi + 1
        val dict = HashMap<Int, Int>(4096)
        fun reset() { dict.clear(); next = eoi + 1; codeSize = minCodeSize + 1 }
        val tmp = ByteArrayOutputStream()
        var lBuf = 0
        var lCnt = 0
        fun lEmit(code: Int) {
            lBuf = lBuf or (code shl lCnt)
            lCnt += codeSize
            while (lCnt >= 8) { tmp.write(lBuf and 0xFF); lBuf = lBuf shr 8; lCnt -= 8 }
        }
        lEmit(clear)
        var prefix = data[0].toInt() and 0xFF
        for (i in 1 until data.size) {
            val k = data[i].toInt() and 0xFF
            val key = (prefix shl 8) or k
            val found = dict[key]
            if (found != null) prefix = found
            else {
                lEmit(prefix)
                if (next < 4096) {
                    dict[key] = next++
                    if (next > (1 shl codeSize) && codeSize < 12) codeSize++
                } else { lEmit(clear); reset() }
                prefix = k
            }
        }
        lEmit(prefix); lEmit(eoi)
        if (lCnt > 0) tmp.write(lBuf and 0xFF)
        out.write(minCodeSize)
        val b = tmp.toByteArray()
        var p = 0
        while (p < b.size) {
            val n = minOf(255, b.size - p)
            out.write(n); out.write(b, p, n); p += n
        }
        out.write(0)
    }
}
