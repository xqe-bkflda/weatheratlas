package com.weather.atlas.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.weather.atlas.R

/** 天气编码 → 小米天气图标资源。 */
fun weatherIconRes(code: Int?): Int = when (code) {
    0 -> R.drawable.ic_wx_sunny
    1 -> R.drawable.ic_wx_cloudy
    2 -> R.drawable.ic_wx_overcast
    3 -> R.drawable.ic_wx_light_rain
    4, 5 -> R.drawable.ic_wx_t_storm
    6 -> R.drawable.ic_wx_rain_snow
    7 -> R.drawable.ic_wx_light_rain
    8 -> R.drawable.ic_wx_moderate_rain
    9, 10, 11, 12, 23, 24, 25 -> R.drawable.ic_wx_heavy_rain
    13, 14 -> R.drawable.ic_wx_light_snow
    15 -> R.drawable.ic_wx_moderate_snow
    16, 17, 27, 28 -> R.drawable.ic_wx_heavy_snow
    18 -> R.drawable.ic_wx_fog
    19 -> R.drawable.ic_wx_ice_rain
    20, 29, 30, 31 -> R.drawable.ic_wx_sand
    21, 22 -> R.drawable.ic_wx_moderate_rain
    26 -> R.drawable.ic_wx_light_snow
    53 -> R.drawable.ic_wx_fog
    else -> R.drawable.ic_wx_cloudy
}

/** 天气文本 → 小米天气图标资源。 */
fun weatherIconRes(text: String?): Int {
    val s = text ?: return R.drawable.ic_wx_cloudy
    return when {
        s.contains("雷") -> R.drawable.ic_wx_t_storm
        s.contains("雨夹雪") || s.contains("雨雪") -> R.drawable.ic_wx_rain_snow
        s.contains("冻雨") -> R.drawable.ic_wx_ice_rain
        s.contains("暴雪") || s.contains("大雪") -> R.drawable.ic_wx_heavy_snow
        s.contains("中雪") -> R.drawable.ic_wx_moderate_snow
        s.contains("雪") -> R.drawable.ic_wx_light_snow
        s.contains("暴雨") || s.contains("大雨") -> R.drawable.ic_wx_heavy_rain
        s.contains("中雨") -> R.drawable.ic_wx_moderate_rain
        s.contains("雨") -> R.drawable.ic_wx_light_rain
        s.contains("沙") || s.contains("尘") -> R.drawable.ic_wx_sand
        s.contains("雾") || s.contains("霾") -> R.drawable.ic_wx_fog
        s.contains("阴") -> R.drawable.ic_wx_overcast
        s.contains("云") -> R.drawable.ic_wx_cloudy
        s.contains("晴") -> R.drawable.ic_wx_sunny
        else -> R.drawable.ic_wx_cloudy
    }
}

@Composable
fun WeatherIcon(
    code: Int? = null,
    text: String? = null,
    size: Dp = 32.dp,
    modifier: Modifier = Modifier,
) {
    val res = if (code != null) weatherIconRes(code) else weatherIconRes(text)
    Image(
        painter = painterResource(res),
        contentDescription = text ?: "",
        contentScale = ContentScale.Fit,
        modifier = modifier.size(size),
    )
}
