package com.weather.atlas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

/**
 * 地图缩放/平移状态。手势唯一入口，绘制与点击反算共用同一套数学。
 *
 * 绘制变换统一为：  screen = C + O + S*(p - Pc)
 *   C  = 画布中心 (w/2, h/2)
 *   O  = offset（本类维护）
 *   S  = scale * fit（fit 各页固定；Radar 的 px/py 已含 fit，故其 S=scale）
 *   Pc = 参考原点（MapScreen=refCenter，RadarScreen=C）
 *
 * 关键：Compose 的 detectTransformGestures 回调里 centroid 是「变化前」的质心
 * （见 foundation TransformGestureDetectorKt：calculateCentroid(event, false) 取
 * previousPosition），pan 是本帧质心位移（current - previous）。所以锚点就是 centroid，
 * 缩放后它应移动到 centroid + pan：
 *   围绕锚点 a 缩放： O' = (a-C)*(1-ratio) + ratio*O + pan   (ratio = S'/S)
 * 之前写成 (centroid - pan - C)*(1-ratio)… 相当于把锚点又往回挪了一个 pan，
 * 双指一边捏合一边移动时会累积漂移（地图/雷达/图片页都走这里，所以一起出错）。
 *
 * 与小米天气（高德地图）对齐：按钮缩放锚点=地图中心，捏合=手势焦点，双击=双击点。
 */
class MapZoomState(
    initialScale: Float = 1f,
    private val minScale: Float = 0.6f,
    private val maxScale: Float = 8f,
) {
    var scale by mutableStateOf(initialScale)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    /** 画布尺寸（像素），由地图 Modifier.onSizeChanged 写入，供按钮/双击取中心。 */
    var viewport: Size by mutableStateOf(Size.Zero)

    val center: Offset get() = Offset(viewport.width / 2f, viewport.height / 2f)

    /** 手势：centroid 为变化前质心，pan 为本帧质心位移，zoom 为相对缩放倍率。 */
    fun onGesture(centroid: Offset, pan: Offset, zoom: Float, center: Offset) {
        val old = scale
        val next = (old * zoom).coerceIn(minScale, maxScale)
        val ratio = next / old
        val ax = centroid.x - center.x
        val ay = centroid.y - center.y
        val nx = ax * (1f - ratio) + ratio * offset.x + pan.x
        val ny = ay * (1f - ratio) + ratio * offset.y + pan.y
        scale = next
        offset = clampOffset(Offset(nx, ny), center, next)
    }

    /** 以屏幕上的 anchor 为不动点做一次缩放（双击 / 按钮缩放用）。 */
    fun zoomAt(anchor: Offset, factor: Float, center: Offset) {
        val old = scale
        val next = (old * factor).coerceIn(minScale, maxScale)
        if (next == old) return
        val ratio = next / old
        val ax = anchor.x - center.x
        val ay = anchor.y - center.y
        val nx = ax * (1f - ratio) + ratio * offset.x
        val ny = ay * (1f - ratio) + ratio * offset.y
        scale = next
        offset = clampOffset(Offset(nx, ny), center, next)
    }

    /** 按钮缩放：以地图中心为锚点（高德 zoomIn/zoomOut 行为）。 */
    fun zoomBy(factor: Float) {
        if (viewport.width <= 0f) {
            scale = (scale * factor).coerceIn(minScale, maxScale)
            return
        }
        zoomAt(center, factor, center)
    }

    /** 限制平移：地图内容不会拖出画布外找不回来。 */
    private fun clampOffset(o: Offset, center: Offset, s: Float): Offset {
        val limX = abs(s - 1f) * center.x
        val limY = abs(s - 1f) * center.y
        return Offset(
            o.x.coerceIn(-limX, limX),
            o.y.coerceIn(-limY, limY),
        )
    }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    val isZoomed: Boolean get() = scale > 1.01f || scale < 0.99f || offset != Offset.Zero
}

@Composable
fun rememberMapZoom(maxScale: Float = 8f): MapZoomState = remember { MapZoomState(maxScale = maxScale) }

/** 画布尺寸同步：放到使用 zs 的 Canvas/Box 上。 */
fun Modifier.zoomViewport(zs: MapZoomState): Modifier =
    this.onSizeChanged { zs.viewport = Size(it.width.toFloat(), it.height.toFloat()) }

/**
 * 缩放控件：上下两段胶囊（上 + 下 −），对应小米天气 AqiMapZoomView。
 * 放在地图右下角；放大/缩小都围绕地图中心。
 */
@Composable
fun ZoomControls(zs: MapZoomState, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0xCC1C1C1E)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            "+", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier
                .width(36.dp).height(36.dp)
                .clickable { zs.zoomBy(1.5f) }
                .padding(top = 4.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Spacer(Modifier.width(22.dp).height(1.dp).background(Color(0x55FFFFFF)))
        Text(
            "−", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier
                .width(36.dp).height(36.dp)
                .clickable { zs.zoomBy(1f / 1.5f) }
                .padding(top = 4.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}
