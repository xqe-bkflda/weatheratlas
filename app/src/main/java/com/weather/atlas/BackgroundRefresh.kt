package com.weather.atlas

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.BitmapFactory
import com.weather.atlas.ui.weatherIconRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.weather.atlas.data.Repo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** 后台定时拉取全国实况，完成后发一条通知。 */
class WeatherRefreshWorker(
    ctx: Context,
    params: WorkerParameters,
) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        return try {
            BackgroundRefresh.ensureChannel(ctx)
            withContext(Dispatchers.IO) {
                if (!Repo.isLoaded) Repo.ensure(ctx)
                Repo.refresh(ctx) { st ->
                    if (st.loading) {
                        val pct = if (st.total > 0) (st.done * 100 / st.total).coerceIn(0, 100) else 0
                        setProgressAsync(workDataOf("done" to st.done, "total" to st.total))
                        BackgroundRefresh.notifyProgress(ctx, st.message, st.done, st.total, pct)
                    }
                }
                runCatching { Repo.refreshMediaFrames(ctx) }
            }
            val live = Repo.live
            if (live.updatedAt.isNotBlank()) {
                BackgroundRefresh.notifyUpdated(ctx, live.updatedAt, live.covered)
            }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}

/** 后台定时拉取图片：只刷新媒体帧并按开启的类别写入多天缓存，不弹通知。 */
class MediaFetchWorker(
    ctx: Context,
    params: WorkerParameters,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        return try {
            withContext(Dispatchers.IO) {
                if (!Repo.isLoaded) Repo.ensure(ctx)
                Repo.refreshMediaFrames(ctx)
            }
            Result.success()
        } catch (e: Exception) { Result.retry() }
    }
}

/** 预警定时检查：只拉全国预警，和上次比较，有新预警且等级>=所选级别就发通知。 */
class AlertCheckWorker(
    ctx: Context,
    params: WorkerParameters,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        return try {
            withContext(Dispatchers.IO) {
                val places = Repo.loadPlaces(ctx)
                val alarms = Repo.fetchNationalAlarms()
                val mine = Repo.alarmsForPlaces(alarms, places)
                val sp = ctx.getSharedPreferences("weatheratlas_prefs", Context.MODE_PRIVATE)
                val keys = mine.map { it.title + "|" + it.desc }.toMutableSet()
                // 首次运行只记录现有预警，避免刚打开开关就把当前所有预警响一遍
                if (!sp.contains("alert_seen")) {
                    sp.edit().putStringSet("alert_seen", keys.toList().takeLast(300).toSet()).apply()
                    return@withContext
                }
                val seen = sp.getStringSet("alert_seen", emptySet())?.toMutableSet() ?: mutableSetOf()
                val fresh = mine.filter { (it.title + "|" + (it.desc ?: "")) !in seen }
                if (fresh.isNotEmpty()) {
                    val top = fresh.maxByOrNull { Repo.alarmLevel(it.kind) }
                    if (top != null && Repo.alarmLevel(top.kind) >= 1) {
                        BackgroundRefresh.notifyAlert(ctx, fresh)
                    }
                }
                // 保留最近 300 条已见，防止无限增长
                val merged = (seen + keys).toList().takeLast(300).toSet()
                sp.edit().putStringSet("alert_seen", merged).apply()
            }
            Result.success()
        } catch (e: Exception) { Result.retry() }
    }
}

/** 早晚天气提醒：7:00 / 19:00 左右推送保存地点的今天/明天天气。 */
class DayNightWeatherWorker(
    ctx: Context,
    params: WorkerParameters,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        return try {
            withContext(Dispatchers.IO) {
                if (!Repo.isLoaded) Repo.ensure(ctx)
                BackgroundRefresh.checkAndNotifyDayNight(ctx)
            }
            Result.success()
        } catch (e: Exception) { Result.retry() }
    }
}

/** 异常天气提醒：降雨、空气质量等变化时推送。 */
class AbnormalWeatherWorker(
    ctx: Context,
    params: WorkerParameters,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        return try {
            withContext(Dispatchers.IO) {
                if (!Repo.isLoaded) Repo.ensure(ctx)
                BackgroundRefresh.checkAndNotifyAbnormal(ctx)
            }
            Result.success()
        } catch (e: Exception) { Result.retry() }
    }
}

object BackgroundRefresh {
    const val CHANNEL_ID = "weather_refresh"
    const val ALERT_CHANNEL_ID = "weather_alert_channel_id"
    private const val WORK_NAME = "weather_refresh_periodic"
    private const val MEDIA_WORK_NAME = "weather_media_periodic"
    private const val ALERT_WORK_NAME = "weather_alert_periodic"
    private const val DAYNIGHT_WORK_NAME = "weather_daynight_periodic"
    private const val ABNORMAL_WORK_NAME = "weather_abnormal_periodic"

    /** 是否在夜间免打扰时段（23:00 - 次日 6:00）。 */
    private fun inQuietHours(): Boolean {
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return h >= 23 || h < 6
    }

    private fun canNotify(ctx: Context): Boolean {
        if (!hasNotificationPermission(ctx)) return false
        if (Repo.quietHoursOn(ctx) && inQuietHours()) return false
        return true
    }

    fun scheduleDayNightCheck(ctx: Context) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val req = PeriodicWorkRequestBuilder<DayNightWeatherWorker>(30, TimeUnit.MINUTES)
            .setConstraints(constraints).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            DAYNIGHT_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req,
        )
    }

    fun cancelDayNightCheck(ctx: Context) {
        runCatching { WorkManager.getInstance(ctx).cancelUniqueWork(DAYNIGHT_WORK_NAME) }
    }

    fun scheduleAbnormalCheck(ctx: Context, minutes: Int) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val req = PeriodicWorkRequestBuilder<AbnormalWeatherWorker>(minutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES)
            .setConstraints(constraints).build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            ABNORMAL_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req,
        )
    }

    fun cancelAbnormalCheck(ctx: Context) {
        runCatching { WorkManager.getInstance(ctx).cancelUniqueWork(ABNORMAL_WORK_NAME) }
    }

    private fun pushWeatherNotification(
        ctx: Context, id: Int, title: String, text: String,
        iconRes: Int = com.weather.atlas.R.drawable.ic_wx_cloudy,
    ) {
        if (!canNotify(ctx)) return
        ensureAlertChannel(ctx)
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(ctx, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val large = runCatching { BitmapFactory.decodeResource(ctx.resources, iconRes) }.getOrNull()
        val b = NotificationCompat.Builder(ctx, ALERT_CHANNEL_ID)
            .setSmallIcon(iconRes)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory("weather")
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(0xFF3B82F6.toInt())
            .setShowWhen(true)
            .setWhen(System.currentTimeMillis())
        if (large != null) b.setLargeIcon(large)
        runCatching { NotificationManagerCompat.from(ctx).notify(id, b.build()) }
    }

    private fun aqiLabel(aqi: Int?): String? = when {
        aqi == null -> null
        aqi <= 50 -> "优"
        aqi <= 100 -> "良"
        aqi <= 150 -> "轻度污染"
        aqi <= 200 -> "中度污染"
        aqi <= 300 -> "重度污染"
        else -> "严重污染"
    }

    private fun windLevel(kmh: Double?): Int? {
        if (kmh == null || kmh < 0 || kmh >= 9999) return null
        val table = doubleArrayOf(1.0, 6.0, 12.0, 20.0, 29.0, 39.0, 50.0, 62.0, 75.0, 89.0, 103.0, 118.0)
        val idx = table.indexOfFirst { kmh < it }
        return if (idx < 0) 12 else idx
    }

    private val dayNightLock = Any()

    /** 早晚提醒：每天 7:00 后发今天天气，19:00 后发明天天气，同一时段只发一次；文案与小米天气一致。 */
    suspend fun checkAndNotifyDayNight(ctx: Context) {
        if (!Repo.dayNightNotifyOn(ctx) || !canNotify(ctx)) return
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        val slot = when {
            h in 7..10 -> "morning"
            h in 19..22 -> "evening"
            else -> return
        }
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA).format(java.util.Date())
        val sp = ctx.getSharedPreferences("weatheratlas_prefs", Context.MODE_PRIVATE)
        val key = "daynight_sent_$slot"
        if (sp.getString(key, "") == today) return
        val places = Repo.loadPlaces(ctx)
        val place = places.firstOrNull() ?: return
        val (lat, lon) = Repo.coordsOf(place)
        val xm = withContext(Dispatchers.IO) { Repo.xmWeather(lat, lon) }
        val w = if (xm == null) Repo.placeWeather(place) else null
        val dayIdx = if (slot == "morning") 0 else 1
        val day = xm?.daily?.getOrNull(dayIdx) ?: xm?.daily?.firstOrNull()
        val title = if (slot == "morning") "早上好，今日天气提醒" else "晚上好，明日天气提醒"
        val cond = when {
            day != null -> {
                val a = com.weather.atlas.data.weatherCodeText(day.codeDay)
                val b = com.weather.atlas.data.weatherCodeText(day.codeNight)
                if (a != "未知" && b != "未知" && a != b) "${a}转${b}" else a.takeIf { it != "未知" } ?: b
            }
            xm?.weatherText?.takeIf { it != "未知" } != null -> xm.weatherText
            w?.weather != null -> w.weather
            else -> "天气"
        }
        val high = day?.high ?: w?.hi
        val low = day?.low ?: w?.lo
        val tempText = if (high != null && low != null) "${high.toInt()}/${low.toInt()}°C" else "温度 --/--°C"
        val aqi = xm?.aqi ?: w?.aqi
        val aqiText = aqiLabel(aqi)?.let { "，空气$it" } ?: ""
        val windDir = xm?.windDir?.takeIf { it.isNotBlank() } ?: w?.windDir
        val lvl = windLevel(xm?.windSpeed ?: w?.wind)
        val windText = if (!windDir.isNullOrBlank() && lvl != null) "，${windDir}${lvl}级" else ""
        val text = "${place.name}，$cond，$tempText$aqiText$windText"
        val icon = weatherIconRes(day?.codeDay ?: xm?.weather ?: w?.weather?.let { 0 })
        // 先同步落盘再发通知：apply() 是异步写盘，MIUI 在 worker 结束后杀进程会把「已发送」标记弄丢，
        // 下一个 30 分钟周期（恰好跨过 19:00）就会再发一遍；这里加锁 + commit() 彻底避免重复。
        val first = synchronized(dayNightLock) {
            if (sp.getString(key, "") == today) false
            else { sp.edit().putString(key, today).commit(); true }
        }
        if (first) pushWeatherNotification(ctx, 2001, title, text, icon)
    }

    /** 异常天气提醒：只在暴雨/暴雪/沙尘暴等严重天气或橙色以上预警时推送，普通阴晴不打扰。 */
    suspend fun checkAndNotifyAbnormal(ctx: Context) {
        if (!Repo.abnormalNotifyOn(ctx) || !canNotify(ctx)) return
        val places = Repo.loadPlaces(ctx)
        val place = places.firstOrNull() ?: return
        val (lat, lon) = Repo.coordsOf(place)
        val xm = withContext(Dispatchers.IO) { Repo.xmWeather(lat, lon) } ?: return
        val severeCodes = setOf(11, 12, 25, 31)
        val code = xm.weather
        val severeAlert = xm.alerts.filter { a ->
            val k = a.kind + a.title + (a.desc ?: "")
            k.contains("红") || k.contains("橙")
        }
        val isSevere = (code != null && code in severeCodes) || severeAlert.isNotEmpty()
        if (!isSevere) {
            // 严重天气结束：清掉状态，下一次再出现时可以提醒
            ctx.getSharedPreferences("weatheratlas_prefs", Context.MODE_PRIVATE)
                .edit().remove("abnormal_last_state").apply()
            return
        }
        val sp = ctx.getSharedPreferences("weatheratlas_prefs", Context.MODE_PRIVATE)
        val state = (code?.toString() ?: "") + "|" + severeAlert.joinToString(",") { it.title }
        if (state == sp.getString("abnormal_last_state", "")) return
        val top = severeAlert.maxByOrNull { Repo.alarmLevel(it.kind) }
        val title = top?.title?.takeIf { it.isNotBlank() } ?: "异常天气提醒"
        val text = if (top != null) {
            "${place.name} ${top.desc?.takeIf { it.isNotBlank() } ?: top.title}"
        } else {
            "${place.name} 当前${xm.weatherText ?: "强天气"}，注意防范"
        }
        pushWeatherNotification(ctx, 2002, title, text, weatherIconRes(code))
        sp.edit().putString("abnormal_last_state", state).apply()
    }

    fun scheduleAlertCheck(ctx: Context, minutes: Int) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = PeriodicWorkRequestBuilder<AlertCheckWorker>(minutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setInitialDelay(minutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            ALERT_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req,
        )
    }

    fun cancelAlertCheck(ctx: Context) {
        runCatching { WorkManager.getInstance(ctx).cancelUniqueWork(ALERT_WORK_NAME) }
    }

    fun ensureAlertChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(ALERT_CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    ALERT_CHANNEL_ID,
                    "气象预警",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "有新预警信息时高优先级通知"
                    enableVibration(true)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    /** 发预警通知：等级越高优先级越高，MIUI 反射开启小图标（失败忽略）。 */
    fun notifyAlert(ctx: Context, alarms: List<com.weather.atlas.data.Alarm>) {
        ensureAlertChannel(ctx)
        if (!hasNotificationPermission(ctx)) return
        val top = alarms.maxByOrNull { Repo.alarmLevel(it.kind) } ?: return
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            ctx, 1, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = top.title.ifBlank { top.kind + "预警" }
        val text = (top.desc ?: "").ifBlank { "当前有 ${alarms.size} 条气象预警" }.take(200)
        val n = NotificationCompat.Builder(ctx, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .build()
        // MIUI 私有反射：setCustomizedIcon，用于系统小图标/灵动岛风格；非 MIUI 会抛异常
        runCatching {
            val f = n.javaClass.getDeclaredField("extraNotification").apply { isAccessible = true }
            val cls = Class.forName("android.app.MiuiNotification")
            cls.getMethod("setCustomizedIcon", Boolean::class.javaPrimitiveType)
                .invoke(f.get(n), true)
        }
        runCatching { NotificationManagerCompat.from(ctx).notify(0x211d2fef, n) }
    }

    /** 测试：用最高优先级发一条预警样例通知。 */
    fun notifyTestAlert(ctx: Context) {
        notifyAlert(ctx, listOf(com.weather.atlas.data.Alarm(
            "测试预警通知", "红色", "测试", "这是一条测试通知，用于验证高优先级通知是否正常显示。"
        )))
    }

    fun scheduleMediaFetch(ctx: Context, minutes: Int) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = PeriodicWorkRequestBuilder<MediaFetchWorker>(minutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setInitialDelay(minutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            MEDIA_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req,
        )
    }

    fun cancelMediaFetch(ctx: Context) {
        runCatching { WorkManager.getInstance(ctx).cancelUniqueWork(MEDIA_WORK_NAME) }
    }

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "天气数据更新",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "后台定时刷新全国天气实况后提醒"
                    setShowBadge(false)
                }
                nm.createNotificationChannel(ch)
            }
        }
    }

    fun hasNotificationPermission(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun schedule(ctx: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = PeriodicWorkRequestBuilder<WeatherRefreshWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setInitialDelay(15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            req,
        )
    }

    /** 取消后台周期刷新，并清掉通知栏里的更新通知。 */
    fun cancel(ctx: Context) {
        runCatching { WorkManager.getInstance(ctx).cancelUniqueWork(WORK_NAME) }
        runCatching { NotificationManagerCompat.from(ctx).cancel(1000) }
        runCatching { NotificationManagerCompat.from(ctx).cancel(1001) }
    }

    /** 后台刷新中：通知栏实时显示当前阶段和进度。 */
    fun notifyProgress(ctx: Context, message: String, done: Int, total: Int, pct: Int) {
        ensureChannel(ctx)
        if (!hasNotificationPermission(ctx)) return
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            ctx, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("天气图鉴 · 正在更新")
            .setContentText("$message · $done/$total")
            .setProgress(100, pct, total <= 0)
            .setContentIntent(pi)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(1000, n) }
    }

    fun notifyUpdated(ctx: Context, time: String, covered: Int) {
        ensureChannel(ctx)
        if (!hasNotificationPermission(ctx)) return
        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            ctx, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = "全国实况已更新 · $time · $covered 个区县有数据"
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("天气图鉴")
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(1001, n) }
    }
}
