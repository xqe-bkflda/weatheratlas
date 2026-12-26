package com.weather.atlas.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Canvas as AndroidCanvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.weather.atlas.data.MapBounds
import com.weather.atlas.data.Repo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sinh
import kotlin.math.tan

/** 高德 Web 瓦片拼成的底图，以及这张图精确覆盖的经纬度范围（GCJ-02）。 */
data class GaodeTileImage(
    val bitmap: ImageBitmap,
    val minLon: Double, val maxLon: Double, val minLat: Double, val maxLat: Double,
)

/** 把高德亮色标准地图压暗成偏蓝的深色底图，融入 App 主题。 */
val GaodeDarkFilter = ColorMatrixColorFilter(
    ColorMatrix().apply {
        set(
            floatArrayOf(
                0.78f, 0f, 0f, 0f, 0f,
                0f, 0.84f, 0f, 0f, 0f,
                0f, 0f, 0.95f, 0f, 0f,
                0f, 0f, 0f, 0.92f, 0f,
            )
        )
    }
)

private fun lonToX(lon: Double, z: Int): Double = (lon + 180.0) / 360.0 * (1 shl z)
private fun latToY(lat: Double, z: Int): Double {
    val r = Math.toRadians(lat.coerceIn(-85.0511, 85.0511))
    return (1.0 - ln(tan(r) + 1.0 / cos(r)) / Math.PI) / 2.0 * (1 shl z)
}
private fun xToLon(x: Double, z: Int): Double = x / (1 shl z) * 360.0 - 180.0
private fun yToLat(y: Double, z: Int): Double {
    val n = Math.PI - 2.0 * Math.PI * y / (1 shl z)
    return Math.toDegrees(atan(sinh(n)))
}

/**
 * 按经纬度范围下载高德标准地图瓦片并拼成一张位图。
 * style=7 是带地名/路网/行政边界的标准底图；webrd01..04 轮询加速。
 */
private fun tileCacheFile(): File? {
    val ctx = Repo.appContext ?: return null
    // v2：旧 gaode_tiles 目录里混有损坏/错位的瓦片，换目录彻底避开；
    // 同时下面对每个瓦片校验图片魔数，坏文件一律删掉重下。
    return File(ctx.filesDir, "gaode_tiles_v2").apply { runCatching { mkdirs() } }
}

private fun tileCacheName(url: String): String =
    java.security.MessageDigest.getInstance("MD5").digest(url.toByteArray())
        .joinToString("") { "%02x".format(it) }

/** 校验瓦片字节确实是 JPEG/PNG，避免损坏缓存拼出错位方块。 */
private fun validTile(bytes: ByteArray): Boolean = bytes.size > 16 && (
    (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) ||
    (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte())
    )

private fun cachedTile(url: String): ByteArray? {
    val f = File(tileCacheFile(), tileCacheName(url)) ?: return null
    if (!f.exists() || f.length() <= 16) return null
    val bytes = runCatching { f.readBytes() }.getOrNull() ?: return null
    if (!validTile(bytes)) { runCatching { f.delete() }; return null }
    return bytes
}

private fun putTile(url: String, bytes: ByteArray) {
    if (!validTile(bytes)) return
    runCatching {
        val f = File(tileCacheFile(), tileCacheName(url)) ?: return@runCatching
        if (!f.exists()) f.writeBytes(bytes)
    }
}

/** 瓦片 URL 的 x/y/z 全在查询串里，不能走 Repo 的 cleanUrl 缓存（会去掉 ? 导致瓦片串图）。 */
private fun downloadTile(url: String): ByteArray? {
    var conn: HttpURLConnection? = null
    return try {
        conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
        if (conn.responseCode == 200) conn.inputStream.use { it.readBytes() }.takeIf { it.isNotEmpty() } else null
    } catch (e: Exception) {
        null
    } finally {
        conn?.disconnect()
    }
}

private suspend fun buildGaodeTiles(b: MapBounds): GaodeTileImage? = withContext(Dispatchers.IO) {
    val lonSpan = (b.maxLon - b.minLon).coerceAtLeast(0.01)
    // 目标：经度方向约 4~6 张瓦片宽。全国约 z=5，单省约 z=7。
    var z = (ln(1440.0 / lonSpan) / ln(2.0)).toInt().coerceIn(3, 9)
    // 控制瓦片总数不超过 64 张，避免下载过慢。
    while (z > 3) {
        val c = floor(lonToX(b.maxLon, z)) - floor(lonToX(b.minLon, z)) + 1
        val r = floor(latToY(b.minLat, z)) - floor(latToY(b.maxLat, z)) + 1
        if (c * r <= 64) break
        z--
    }
    val x0 = floor(lonToX(b.minLon, z)).toInt()
    val x1 = floor(lonToX(b.maxLon, z)).toInt()
    val y0 = floor(latToY(b.maxLat, z)).toInt()
    val y1 = floor(latToY(b.minLat, z)).toInt()
    val cols = x1 - x0 + 1
    val rows = y1 - y0 + 1
    if (cols <= 0 || rows <= 0 || cols > 12 || rows > 12) return@withContext null

    val bmp = Bitmap.createBitmap(cols * 256, rows * 256, Bitmap.Config.RGB_565)
    val cv = AndroidCanvas(bmp)
    val hosts = arrayOf("webrd01", "webrd02", "webrd03", "webrd04")
    var any = false
    for (j in 0 until rows) {
        for (i in 0 until cols) {
            val x = x0 + i
            val y = y0 + j
            val url = "https://${hosts[(i + j) % 4]}.is.autonavi.com/appmaptile" +
                    "?lang=zh_cn&size=1&scale=1&style=7&x=$x&y=$y&z=$z"
            val bytes = cachedTile(url) ?: downloadTile(url)?.also { putTile(url, it) }
            if (bytes != null) {
                val tile = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: continue
                cv.drawBitmap(tile, (i * 256).toFloat(), (j * 256).toFloat(), null)
                any = true
            }
        }
    }
    if (!any) return@withContext null
    GaodeTileImage(
        bitmap = bmp.asImageBitmap(),
        minLon = xToLon(x0.toDouble(), z),
        maxLon = xToLon((x1 + 1).toDouble(), z),
        minLat = yToLat((y1 + 1).toDouble(), z),
        maxLat = yToLat(y0.toDouble(), z),
    )
}

/** 记住一块高德底图；enabled=false 时不下载（普通气温地图不触发）。 */
@Composable
fun rememberGaodeTiles(bounds: MapBounds, enabled: Boolean = true, cacheBust: Int = 0): GaodeTileImage? {
    var img by remember(bounds, enabled, cacheBust) { mutableStateOf<GaodeTileImage?>(null) }
    LaunchedEffect(bounds, enabled, cacheBust) {
        img = if (enabled) buildGaodeTiles(bounds) else null
    }
    return img
}
