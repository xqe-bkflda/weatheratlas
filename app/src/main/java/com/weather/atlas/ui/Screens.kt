package com.weather.atlas.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import android.widget.Toast
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.weather.atlas.R
import com.weather.atlas.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 「预报提示」候选项，在本文件内扩展。
 * 原有项沿用 Repo 里的 key；新增项 Repo 的 evaluateHint 会落到默认分支做粗略匹配。
 */
private val locateHintOptions: List<Pair<String, String>> = listOf(
    "rain_stop" to "一小时后雨渐停",
    "rain_next" to "未来有雨",
    "turn_snow" to "未来转雪",
    "turn_sunny" to "未来转晴",
    "turn_sleet" to "未来有雨夹雪",
    "rain_last" to "未来持续降雨",
    "rain_up" to "降雨逐渐增强",
    "rain_none" to "未来无降水",
    "temp_up" to "气温将回升",
    "temp_down" to "气温将下降",
    "wind" to "风比较大",
    "wind_cold" to "大风降温",
)

data class AtlasState(
    val t: String = "",
    val at: String = "",
    val pm: String = "",
    val aqi: String = "",
    val uv: String = "",
    val vis: String = "",
    val air: String? = null,
    val lo: String = "",
    val hi: String = "",
    val family: String? = null,
    val humid: Boolean = false,
    val hint: String? = null,
    val alarmType: String? = null,
    val alarmLevel: String? = null,
    val prov: String? = null,
    val provText: String = "",
    val hintText: String = "",
    val alarmText: String = "",
    val results: List<MatchResult> = emptyList(),
    val searched: Boolean = false,
    val searching: Boolean = false,
    val progress: String = "",
    val error: String? = null,
)

@Composable
fun NumField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    suffix: String = "",
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { s -> onChange(s.filter { it.isDigit() || it == '.' || it == '-' }) },
        label = { Text(label, fontSize = 12.sp) },
        suffix = if (suffix.isNotEmpty()) ({ Text(suffix, fontSize = 11.sp, color = AtlasColors.textDim) }) else null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = AtlasColors.accent,
            unfocusedBorderColor = AtlasColors.outline,
            focusedLabelColor = AtlasColors.accent,
            unfocusedLabelColor = AtlasColors.textDim,
            cursorColor = AtlasColors.accent,
            focusedTextColor = AtlasColors.text,
            unfocusedTextColor = AtlasColors.text,
        ),
        modifier = modifier,
    )
}

fun AtlasState.toQuery(): MatchQuery = MatchQuery(
    t = t.toDoubleOrNull(),
    at = at.toDoubleOrNull(),
    pm = pm.toDoubleOrNull(),
    aqi = aqi.toDoubleOrNull(),
    uv = uv.toDoubleOrNull(),
    vis = vis.toDoubleOrNull(),
    air = air,
    lo = lo.toDoubleOrNull(),
    hi = hi.toDoubleOrNull(),
    family = family,
    humid = humid,
    hint = hint,
    alarm = if (alarmType != null && alarmLevel != null) alarmType + alarmLevel else null,
    prov = prov,
)

private val alarmKinds = listOf(
    "台风", "暴雨", "暴雪", "寒潮", "大风", "大雾", "道路结冰", "雷电", "高温",
    "霜冻", "冰雹", "干旱", "沙尘暴", "霾", "低温", "冰冻", "寒冷", "雷雨大风",
    "地质灾害气象风险", "山洪灾害", "中小河流洪水", "森林火险", "草原火险", "重污染天气",
)

private fun matchProvince(text: String): String? {
    val q = text.trim()
    if (q.isEmpty() || q == "全国") return null
    val all = Repo.provinceNames()
    return all.firstOrNull { it == q }
        ?: all.firstOrNull { it.contains(q) }
        ?: all.firstOrNull { q.contains(it) }
}

private fun matchHint(text: String): String? {
    val q = text.trim()
    if (q.isEmpty()) return null
    return locateHintOptions.firstOrNull { it.second == q }?.first
        ?: locateHintOptions.firstOrNull { it.second.contains(q) }?.first
}

private fun matchAlarm(text: String): String? {
    val q = text.trim()
    if (q.isEmpty()) return null
    return alarmKinds.firstOrNull { it == q }
        ?: alarmKinds.firstOrNull { it.contains(q) }
}

/** 带输入自动补全的字段：输入关键字后下方列出匹配项。 */
@Composable
private fun AutoCompleteField(
    label: String,
    value: String,
    options: List<String>,
    onValueChange: (String) -> Unit,
    onSelect: (String) -> Unit,
    placeholder: String = "",
    showLabel: Boolean = true,
) {
    val filtered = remember(value, options) {
        val q = value.trim()
        if (q.isEmpty()) emptyList()
        else options
            .filter { it.contains(q) || q.contains(it) }
            // 精确匹配排最前，其余按“选项以 q 开头 / q 以选项开头”排序，不再丢弃完全相同的项
            .sortedWith(compareBy({ if (it == q) 0 else if (it.startsWith(q)) 1 else 2 }, { it.length }))
            .take(8)
    }
    Column {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = if (showLabel) ({ Text(label, fontSize = 12.sp) }) else null,
            placeholder = if (placeholder.isNotBlank()) ({ Text(placeholder, fontSize = 12.sp, color = AtlasColors.textDim.copy(alpha = 0.6f)) }) else null,
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = AtlasColors.accent,
                unfocusedBorderColor = AtlasColors.outline,
                focusedLabelColor = AtlasColors.accent,
                unfocusedLabelColor = AtlasColors.textDim,
                cursorColor = AtlasColors.accent,
                focusedTextColor = AtlasColors.text,
                unfocusedTextColor = AtlasColors.text,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        if (filtered.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 200.dp)
                    .verticalScroll(rememberScrollState())
                    .clip(RoundedCornerShape(12.dp))
                    .background(AtlasColors.surfaceHigh.copy(alpha = 0.95f))
                    .padding(vertical = 4.dp)
            ) {
                filtered.forEach { opt ->
                    Text(
                        opt,
                        color = AtlasColors.text,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(opt) }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun LocateScreen(
    state: AtlasState,
    update: (AtlasState) -> Unit,
    onOpen: (MatchResult) -> Unit,
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val latest = rememberUpdatedState(state)
    val ctx = LocalContext.current
    var showHelp by remember { mutableStateOf(false) }
    if (showHelp) HelpDialog(onDismiss = { showHelp = false })

    if (state.searching || state.searched) {
        LocateResults(state, onBack = {
            update(state.copy(searched = false, searching = false, progress = "", error = null))
        }, onOpen = onOpen)
        return
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp)
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("天气图鉴", color = AtlasColors.text, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(Modifier.height(2.dp))
                Text("用一张天气截图，反推它拍在哪儿", color = AtlasColors.textDim, fontSize = 13.sp)
            }
            IconButton(onClick = { showHelp = true }) {
                Text("?", color = AtlasColors.textDim, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            }
        }

        // 查询卡片
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("截图信息", "留空的字段不参与匹配")
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumField("当前气温", state.t, { update(state.copy(t = it)) }, "°C", Modifier.weight(1f))
                NumField("体感", state.at, { update(state.copy(at = it)) }, "°C", Modifier.weight(1f))
                NumField("AQI", state.aqi, { update(state.copy(aqi = it)) }, "", Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumField("今日最低", state.lo, { update(state.copy(lo = it)) }, "°C", Modifier.weight(1f))
                NumField("今日最高", state.hi, { update(state.copy(hi = it)) }, "°C", Modifier.weight(1f))
                NumField("PM2.5", state.pm, { update(state.copy(pm = it)) }, "辅助", Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                NumField("紫外线", state.uv, { update(state.copy(uv = it)) }, "指数", Modifier.weight(1f))
                NumField("能见度", state.vis, { update(state.copy(vis = it)) }, "km", Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            Text("空气质量", color = AtlasColors.textDim, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                airLevelOptions.forEach { lv ->
                    Pill(lv, state.air == lv, {
                        update(state.copy(air = if (state.air == lv) null else lv))
                    })
                }
            }
            Spacer(Modifier.height(8.dp))
            Text("温度按向下取整匹配（填 6 匹配 6.0~6.99°）；AQI/PM2.5 厂商算法有差异，仅作辅助", color = AtlasColors.textDim, fontSize = 11.sp, lineHeight = 16.sp)
            Spacer(Modifier.height(14.dp))
            Text("天气", color = AtlasColors.textDim, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                familyOptions.forEach { (f, lb) ->
                    Pill(lb, state.family == f, { update(state.copy(family = f)) })
                }
            }
        }

        // 先选省（输入自动补全）
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("先选择省", "输入简称自动匹配，留空则匹配全国")
            Spacer(Modifier.height(10.dp))
            AutoCompleteField(
                label = "省份",
                value = state.provText,
                options = listOf("全国") + Repo.provinceNames(),
                onValueChange = { t ->
                    val p = matchProvince(t)
                    update(state.copy(provText = t, prov = p))
                },
                onSelect = { opt ->
                    update(state.copy(provText = opt, prov = matchProvince(opt)))
                },
                placeholder = "如：广东 / 广西",
            )
            val chosen = state.prov
            if (chosen != null || state.provText == "全国") {
                Spacer(Modifier.height(8.dp))
                Text("当前：${chosen ?: "全国"}", color = AtlasColors.accent, fontSize = 12.sp)
            }
        }

        // 预警提示
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("预警提示", "先选种类，再选颜色")
            Spacer(Modifier.height(6.dp))
            AutoCompleteField(
                label = "预警种类",
                value = state.alarmText,
                options = alarmKinds,
                onValueChange = { t ->
                    update(state.copy(alarmText = t, alarmType = matchAlarm(t), alarmLevel = if (matchAlarm(t) != null) state.alarmLevel else null))
                },
                onSelect = { opt ->
                    update(state.copy(alarmText = opt, alarmType = matchAlarm(opt)))
                },
                placeholder = "雷雨大风",
                showLabel = false,
            )
            if (state.alarmType != null) {
                Spacer(Modifier.height(8.dp))
                Text("颜色", color = AtlasColors.textDim, fontSize = 11.sp)
                Spacer(Modifier.height(4.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("红色", "橙色", "黄色", "蓝色", "白色").forEach { level ->
                        Pill(level, state.alarmLevel == level, {
                            update(state.copy(alarmLevel = if (state.alarmLevel == level) null else level))
                        })
                    }
                }
            }
            if (state.alarmType != null && state.alarmLevel != null) {
                Spacer(Modifier.height(6.dp))
                Text("已选预警：${state.alarmType}${state.alarmLevel}", color = AtlasColors.accent, fontSize = 12.sp)
            }
        }

        // 按钮
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = {
                    val resolvedProv = matchProvince(state.provText) ?: state.prov
                    val resolvedHint = matchHint(state.hintText) ?: state.hint
                    val resolvedAlarm = matchAlarm(state.alarmText) ?: state.alarmType
                    val st = state.copy(prov = resolvedProv, hint = resolvedHint, alarmType = resolvedAlarm)
                    update(st)
                    val q = st.toQuery()
                    if (q.isEmpty()) {
                        Toast.makeText(ctx, "请至少填一个条件", Toast.LENGTH_SHORT).show()
                        update(state.copy(results = emptyList(), searched = false, error = "还没有填写任何条件。请至少填一个气温、体感、天气或选择预警，再点开始定位。"))
                        return@Button
                    }
                    Toast.makeText(ctx, "开始匹配…", Toast.LENGTH_SHORT).show()
                    update(state.copy(searching = true, progress = "正在粗排候选…", searched = true, results = emptyList(), error = null))
                    scope.launch {
                        try {
                            val res = Repo.rankWithHints(q, 50) { d, t ->
                                update(latest.value.copy(progress = "正在精排 $d/$t"))
                            }
                            update(latest.value.copy(results = res, searching = false, progress = ""))
                        } catch (e: Exception) {
                            update(latest.value.copy(searching = false, progress = "", error = e.message ?: "匹配失败"))
                        }
                    }
                },
                enabled = !state.searching,
                modifier = Modifier.weight(1f).height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AtlasColors.accent, contentColor = Color(0xFF06121F))
            ) {
                Text(if (state.searching) "匹配中…" else "开始定位", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = { update(AtlasState()) },
                modifier = Modifier.height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = AtlasColors.textDim)
            ) {
                Text("清空", fontSize = 14.sp)
            }
        }

        state.error?.let {
            GlassCard(Modifier.fillMaxWidth()) {
                Text(it, color = AtlasColors.danger, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun HelpDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("天气图鉴 · 匹配规则说明", color = AtlasColors.text, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("一、三个现实因素（本规则的出发点）", color = AtlasColors.accent, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    "1. PM2.5 和 AQI 是各手机厂商自己换算的（模型、站点、时次都不同），同一位置两台手机 PM2.5 差 8、AQI 差十几都很正常——所以它们只做「辅助参考」，绝不当成硬性区分依据。\n" +
                            "2. 大部分手机天气 App 的温度不显示小数点，而且是向下取整（实际 6.9° 显示 6°，实际 -3.2° 显示 -4°）——所以填整数 6 时，本地 6.0~6.99° 直接算 0 误差。\n" +
                            "3. 有的 App 显示 AQI，有的显示 PM2.5——现在两个都能填，填哪个算哪个；两个都填也可以。",
                    color = AtlasColors.text, fontSize = 12.sp, lineHeight = 19.sp
                )

                Text("二、相似度怎么算", color = AtlasColors.accent, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    "每个填写项单独算一个 0~100% 吻合度，再按权重加权平均（不再是 100 分往下扣光）。权重如下：",
                    color = AtlasColors.text, fontSize = 12.sp, lineHeight = 19.sp
                )

                val rules = listOf(
                    "预警（权重 1.8）：种类相同且颜色同级 100%；颜色差 1 级 70%、差 2 级 40%、差 3 级以上 20%。未查到该县预警保留 15% 基础分（预警常发在市/省一级，不一票否决）。",
                    "天气大类（权重 1.5）：完全一致 100%；晴/多云/阴算相近（25%~60%）；雨夹雪与雨/雪互有交叉（45%~55%）。",
                    "当前气温（权重 1.35）：按向下取整区间匹配，填整数 6 时本地 6.0~6.99° 距离为 0；区间外还有 0.6° 容差，超出后平缓衰减到 11° 记 0%。若你填带小数点的值（如 6.5），则按精确差值匹配。",
                    "今日最低 / 今日最高（各权重 0.9）：与当前气温一样按向下取整区间匹配，并额外给 0.6° 容差。",
                    "体感（权重 1.0）：向下取整区间 + 1° 容差内满分，之后到 14° 线性下降。",
                    "AQI（权重 0.5，辅助参考）：考虑厂商计算差，差 ≤15 直接算满分，15~120 之间缓慢衰减。",
                    "PM2.5（权重 0.3，最低辅助权重）：考虑同地两台手机差 8 的情况，差 ≤10 直接满分（「厂商算法误差内」），10~85 之间缓慢衰减，绝不让 PM2.5 把小气温/天气差异的正确结果挤下去。",
                    "紫外线（权重 0.7）：手机显示指数（0~11+），不同数据源差 1~2 很常见；差 ≤1 直接满分，1~6 之间线性衰减。",
                    "能见度（权重 0.6）：按 km 填（如 18km 填 18）；差 ≤2km 直接满分，2~20km 之间线性衰减。",
                    "空气质量等级（权重 0.6）：按国标 AQI 分档（优 ≤50 / 良 ≤100 / 轻度 ≤150 / 中度 ≤200 / 重度 ≤300 / 严重 >300）；相邻档给 55%，隔一档 25%。",
                )
                rules.forEach { r ->
                    Row {
                        Text("·", color = AtlasColors.accent, fontSize = 13.sp)
                        Spacer(Modifier.width(6.dp))
                        Text(r, color = AtlasColors.text, fontSize = 12.sp, lineHeight = 19.sp)
                    }
                }

                Text("三、缺数据与预报提示", color = AtlasColors.accent, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    "· 缺数据：该县没拉到某项数据时，只按一半权重计低分并标注「本地缺」，不直接淘汰。\n" +
                            "· 预报提示：选了「雨渐停 / 转雪」等会真实拉取逐小时预报验证，吻合才保留；填了实况时最终分 = 实况相似度×65% + 预报吻合度×35%。\n" +
                            "· 填法建议：优先填「当前气温 + 天气 + 今日最高/最低」，AQI/PM2.5 看截图上有什么顺手填一个即可，不用纠结两位数的差。",
                    color = AtlasColors.text, fontSize = 12.sp, lineHeight = 19.sp
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("知道了", color = AtlasColors.accent) }
        },
        containerColor = AtlasColors.surface,
    )
}

@Composable
fun LocateResults(
    state: AtlasState,
    onBack: () -> Unit,
    onOpen: (MatchResult) -> Unit,
) {
    val scroll = rememberScrollState()
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("← 修改条件", color = AtlasColors.accent, fontSize = 14.sp,
                modifier = Modifier.clickable { onBack() }.padding(4.dp))
            Spacer(Modifier.weight(1f))
            Text(state.prov ?: "全国", color = AtlasColors.textDim, fontSize = 12.sp)
        }
        if (state.searching) {
            GlassCard(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(color = AtlasColors.accent, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(state.progress.ifBlank { "正在匹配…" }, color = AtlasColors.text, fontSize = 13.sp)
                }
            }
        }
        SectionHeader(
            if (state.searching) "匹配中" else "匹配结果",
            "共 ${Repo.counties.size} 个区县参与 · 找到 ${state.results.size} 个候选"
        )
        if (state.error != null) {
            GlassCard(Modifier.fillMaxWidth()) {
                Text(state.error!!, color = AtlasColors.danger, fontSize = 13.sp)
            }
        }
        if (!state.searching && state.results.isEmpty() && state.error == null) {
            Text("没有匹配到候选，试试放宽条件。", color = AtlasColors.textDim, fontSize = 12.sp)
        }
        state.results.forEachIndexed { idx, r ->
            MatchCard(r, idx + 1) { onOpen(r) }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
fun DetailScreen(r: MatchResult, onBack: () -> Unit, preciseLat: Double? = null, preciseLon: Double? = null) {
    val c = r.county
    val scroll = rememberScrollState()
    var live by remember(c.code) { mutableStateOf(DetailLive(loading = true)) }
    LaunchedEffect(c.code, preciseLat, preciseLon) {
        val d = Repo.detailLive(c, preciseLat, preciseLon)
        live = d.copy(loading = false)
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("← 返回", color = AtlasColors.accent, fontSize = 14.sp,
                modifier = Modifier.clickable { onBack() }.padding(4.dp))
        }
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(c.name, color = AtlasColors.text, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                    Text("${c.prov} · ${c.city}", color = AtlasColors.textDim, fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    Text("经纬度 ${c.lon}, ${c.lat}", color = AtlasColors.textDim, fontSize = 12.sp)
                    val liveTime = live.updated?.takeIf { !it.isNullOrBlank() } ?: c.updated
                    if (!liveTime.isNullOrBlank()) {
                        Text("实况 $liveTime · ${live.source ?: c.source ?: ""}", color = AtlasColors.textDim, fontSize = 11.sp)
                    }
                }
                ScoreBadge(r.score, 68)
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Stat("气温", live.temp?.let { fmt(it) + "°" } ?: c.tempText, tempColor(live.temp ?: c.t))
                Stat("体感", (live.feel ?: c.at)?.let { fmt(it) + "°" } ?: "--", AtlasColors.text)
                Stat("天气", live.nowText ?: c.weatherText, AtlasColors.accent)
                Stat("湿度", (live.hum ?: c.rh)?.let { "$it%" } ?: "--", AtlasColors.text)
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val lo = live.lo ?: c.lo
                val hi = live.hi ?: c.hi
                Stat("今日", "${lo?.let { fmt(it) } ?: "--"}~${hi?.let { fmt(it) } ?: "--"}°", AtlasColors.warn)
                Stat("PM2.5", (live.pm ?: c.pm)?.let { fmt(it) } ?: "--", AtlasColors.accent2)
                Stat("风速", (live.wind ?: c.ws)?.let { fmt(it) + " km/h" } ?: "--", AtlasColors.text)
                Stat("24h降水", (live.p24 ?: c.p24)?.let { fmt(it) + " mm" } ?: "--", AtlasColors.accent)
            }
        }

        // 更多实况：云量 / 气压 / 能见度 / 紫外线 / 阵风 / 露点（有数据才显示）
        val extras = buildList {
            c.cloud?.let { add(Triple("云量", "$it%", AtlasColors.text)) }
            (c.pressure ?: live.pressure)?.let { add(Triple("气压", "${fmt(it)} hPa", AtlasColors.text)) }
            (c.vis ?: live.visibility)?.let { add(Triple("能见度", "${fmt(it)} km", AtlasColors.text)) }
            (c.uv ?: live.uv?.toDouble())?.let { add(Triple("紫外线", fmt(it), AtlasColors.warn)) }
            c.gust?.let { add(Triple("阵风", "${fmt(it)} km/h", AtlasColors.accent2)) }
            c.dew?.let { add(Triple("露点", "${fmt(it)}°", AtlasColors.accent)) }
        }
        if (extras.isNotEmpty()) {
            GlassCard(Modifier.fillMaxWidth()) {
                SectionHeader("更多实况", "区县实况数据")
                Spacer(Modifier.height(10.dp))
                extras.forEach { (label, value, color) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, color = AtlasColors.textDim, fontSize = 12.sp, modifier = Modifier.width(96.dp))
                        Text(value, color = color, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    }
                }
            }
        }

        // 预警
        if (live.alarmList.isNotEmpty()) {
            GlassCard(Modifier.fillMaxWidth()) {
                SectionHeader("气象预警", "${live.alarmList.size} 条")
                Spacer(Modifier.height(10.dp))
                live.alarmList.forEach { a ->
                    Column(Modifier.padding(vertical = 4.dp)) {
                        Text(a.title, color = AtlasColors.warn, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        if (!a.desc.isNullOrBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(a.desc, color = AtlasColors.textDim, fontSize = 12.sp, lineHeight = 18.sp)
                        }
                    }
                }
            }
        }

        // 逐小时预报（小米天气真实数据，降水用概率）
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("未来 24 小时", "小米天气逐小时 · ${live.updated ?: "实时"} 拉取")
            Spacer(Modifier.height(12.dp))
            if (live.hourly.isEmpty()) {
                Text("加载中…", color = AtlasColors.textDim, fontSize = 13.sp)
            } else {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    live.hourly.take(8).forEach { h ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(h.time, color = AtlasColors.textDim, fontSize = 11.sp)
                            Spacer(Modifier.height(4.dp))
                            Text(h.temp?.let { fmt(it) + "°" } ?: "--", color = AtlasColors.accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Text(h.text, color = AtlasColors.text, fontSize = 12.sp)
                            Text(
                                when {
                                    (h.rain ?: 0.0) > 0.0 -> "降水 ${fmt(h.rain!!)}mm"
                                    h.pop != null -> "降水概率 ${h.pop}%"
                                    else -> "无降水"
                                },
                                color = AtlasColors.textDim, fontSize = 10.sp
                            )
                        }
                    }
                }
            }
        }

        // 分钟级降水：服务端成品文案（XX公里外正在下雨 / X小时后下雨 / 雨渐停）
        if (live.minuteRain != null && shouldShowMinuteRain(live.minuteRain)) {
            val mr = live.minuteRain!!
            val mainLine = minuteRainTitle(mr)
            val subLine = mr.subAdvise.ifBlank { mr.headDescription }
            if (mainLine.isNotBlank() || subLine.isNotBlank()) {
                GlassCard(Modifier.fillMaxWidth()) {
                    SectionHeader("分钟级降水", "小米天气 · 临近预报")
                    Spacer(Modifier.height(8.dp))
                    if (mainLine.isNotBlank()) {
                        Text(mainLine, color = AtlasColors.accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                    }
                    if (subLine.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(subLine, color = AtlasColors.text, fontSize = 12.sp)
                    }
                    if (mr.kmNum != null) {
                        Spacer(Modifier.height(3.dp))
                        Text("降水回波约 ${mr.kmNum} 公里外", color = AtlasColors.textDim, fontSize = 11.sp)
                    }
                }
            }
        }

        // 近 3 天历史天气（昨天/前天/大前天，带图标）
        if (live.history.isNotEmpty()) {
            GlassCard(Modifier.fillMaxWidth()) {
                SectionHeader("近 ${live.history.size} 天", "历史天气 · 仅供参考")
                Spacer(Modifier.height(10.dp))
                live.history.forEachIndexed { i, d ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (i == live.history.size - 1) "昨天" else d.date,
                            color = AtlasColors.text, fontSize = 12.sp,
                            modifier = Modifier.width(72.dp)
                        )
                        WeatherIcon(text = d.dayText, size = 24.dp)
                        Spacer(Modifier.width(6.dp))
                        Text(d.dayText, color = AtlasColors.text, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Text(
                            "${d.low?.let { fmt(it) } ?: "--"}° ~ ${d.high?.let { fmt(it) } ?: "--"}°",
                            color = AtlasColors.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold
                        )
                    }
                    if (i < live.history.size - 1) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(AtlasColors.outline.copy(alpha = 0.3f)))
                    }
                }
            }
        }

        // 未来 15 天天气卡片
        if (live.daily.isNotEmpty()) {
            GlassCard(Modifier.fillMaxWidth()) {
                SectionHeader("未来 ${live.daily.size} 天", "小米天气 · 逐日")
                Spacer(Modifier.height(10.dp))
                live.daily.forEachIndexed { i, d ->
                    val hi = d.high
                    val lo = d.low
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (i == 0) "今天" else d.date,
                            color = AtlasColors.text, fontSize = 12.sp,
                            modifier = Modifier.width(72.dp)
                        )
                        WeatherIcon(text = d.dayText, size = 24.dp)
                        Spacer(Modifier.width(6.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${d.dayText} → ${d.nightText}", color = AtlasColors.text, fontSize = 12.sp)
                            if (d.pop != null) {
                                Text("降水概率 ${d.pop}%", color = AtlasColors.textDim, fontSize = 10.sp)
                            }
                        }
                        Text(
                            "${lo?.let { fmt(it) } ?: "--"}° ~ ${hi?.let { fmt(it) } ?: "--"}°",
                            color = AtlasColors.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold
                        )
                    }
                    if (i < live.daily.size - 1) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(AtlasColors.outline.copy(alpha = 0.3f)))
                    }
                }
            }
        }

        if (r.reasons.isNotEmpty() || r.flags.isNotEmpty()) GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("匹配依据", "相似度 ${r.score.roundToInt()} · 吻合 ${r.matchedCount}/${r.judgedCount} 项")
            Spacer(Modifier.height(10.dp))
            r.reasons.forEach { line ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 3.dp)) {
                    Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(AtlasColors.accent))
                    Spacer(Modifier.width(8.dp))
                    Text(line, color = AtlasColors.text, fontSize = 13.sp)
                }
            }
            if (r.flags.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(r.flags.joinToString("；"), color = AtlasColors.warn, fontSize = 12.sp, lineHeight = 18.sp)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Stat(label: String, value: String, color: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = color, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(label, color = AtlasColors.textDim, fontSize = 10.sp)
    }
}

/** 排行分类（UI 与导出共用，保证榜单一致）。 */
data class RankCat(
    val title: String,
    val list: List<County>,
    val valueText: (County) -> String,
)

/** 构造当前范围的全部排行榜分类，每类前 10；降水仅取 >0。 */
fun buildRankCategories(scoped: List<County>): List<RankCat> {
    fun top(f: (County) -> Double?, asc: Boolean): List<County> {
        val v = scoped.filter { f(it) != null }
        return (if (asc) v.sortedBy { f(it) } else v.sortedByDescending { f(it) }).take(10)
    }
    return listOf(
        RankCat("最热", top({ it.t }, false), { it.tempText }),
        RankCat("最冷", top({ it.t }, true), { it.tempText }),
        RankCat("风最大", top({ it.ws }, false), { it.ws?.let { w -> fmt(w) + " km/h" } ?: "--" }),
        RankCat("降水最多", scoped.filter { (it.p24 ?: 0.0) > 0.0 }.sortedByDescending { it.p24 }.take(10),
            { it.p24?.let { p -> fmt(p) + " mm" } ?: "--" }),
        RankCat("能见度最高", top({ it.vis }, false), { it.vis?.let { v -> fmt(v) + " km" } ?: "--" }),
        RankCat("能见度最低", top({ it.vis }, true), { it.vis?.let { v -> fmt(v) + " km" } ?: "--" }),
        RankCat("气压最高", top({ it.pressure }, false), { it.pressure?.let { v -> fmt(v) + " hPa" } ?: "--" }),
        RankCat("气压最低", top({ it.pressure }, true), { it.pressure?.let { v -> fmt(v) + " hPa" } ?: "--" }),
        RankCat("湿度最高", top({ it.rh?.toDouble() }, false), { it.rh?.let { v -> "$v%" } ?: "--" }),
        RankCat("湿度最低", top({ it.rh?.toDouble() }, true), { it.rh?.let { v -> "$v%" } ?: "--" }),
        RankCat("云量最多", top({ it.cloud?.toDouble() }, false), { it.cloud?.let { v -> "$v%" } ?: "--" }),
        RankCat("紫外线最强", top({ it.uv }, false), { it.uv?.let { v -> fmt(v) } ?: "--" }),
        RankCat("阵风最大", top({ it.gust }, false), { it.gust?.let { v -> fmt(v) + " km/h" } ?: "--" }),
        RankCat("PM2.5 最高", top({ it.pm }, false), { it.pm?.let { v -> fmt(v) } ?: "--" }),
    )
}

@Composable
fun RankScreen(
    counties: List<County>,
    currentPlace: SavedPlace?,
    selProv: String?,
    provQuery: String,
    onSelProvChange: (String?) -> Unit,
    onProvQueryChange: (String) -> Unit,
    onOpen: (MatchResult) -> Unit,
    onDownloadActions: (List<com.weather.atlas.DownloadAction>) -> Unit = {},
) {
    val scroll = rememberScrollState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    // 排行筛选：状态提升到 MainActivity，进详情页/切 Tab 回来不会丢。

    val provinces = remember(counties) { Repo.provinceNames() }
    val scoped = remember(counties, selProv) {
        counties.filter { c -> selProv == null || c.prov == selProv }
    }

    // 排行分类（按钮切换，一次只显示一个列表）
    val categories = remember(scoped) { buildRankCategories(scoped) }
    var selCat by remember { mutableIntStateOf(0) }
    val updated = remember(counties) { Repo.updatedAt }
    val scopeLabel = selProv ?: "全国"

    LaunchedEffect(categories, selCat, scopeLabel, updated, onDownloadActions) {
        val cats = categories
        val cur = cats.getOrNull(selCat) ?: cats.firstOrNull()
        val hottest = cats.firstOrNull { it.title == "最热" } ?: cur
        val ts = Downloads.stamp()
        val acts = buildList {
            add(com.weather.atlas.DownloadAction("保存全国排行榜图片(长图)(.png)") { c ->
                val bmp = Downloads.buildRankImage(
                    cats, scopeLabel, updated, scoped.count { it.hasLive }, scoped.size,
                )
                val uri = Downloads.savePngToGallery(c, bmp, "排行-${scopeLabel}-全部-${ts}")
                Downloads.toast(c, "已保存排行榜长图：$uri")
            })
            if (hottest != null) add(com.weather.atlas.DownloadAction("保存全国最热排行榜图片(.png)") { c ->
                val bmp = Downloads.buildRankImage(
                    listOf(hottest), scopeLabel, updated, scoped.count { it.hasLive }, scoped.size,
                )
                val uri = Downloads.savePngToGallery(c, bmp, "排行-${scopeLabel}-最热-${ts}")
                Downloads.toast(c, "已保存最热排行榜图片：$uri")
            })
            add(com.weather.atlas.DownloadAction("保存全国排行榜(.html)") { c ->
                val html = Downloads.buildRankHtml(cats, scopeLabel, updated, scoped.count { it.hasLive }, scoped.size)
                val f = Downloads.saveToDownloads(c, "排行-${scopeLabel}-${ts}.html", html.toByteArray(Charsets.UTF_8))
                Downloads.toast(c, "已保存：${f.absolutePath}")
                Downloads.shareFile(c, f, "text/html")
            })
        }
        onDownloadActions(acts)
    }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("全国排行", color = AtlasColors.text, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
        Text(
            "全国${updated}数据 · ${scoped.count { it.hasLive }} / ${scoped.size} 个区县有数据 · 当前：$scopeLabel",
            color = AtlasColors.textDim, fontSize = 12.sp
        )

        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("排行范围", "输入省份关键字，留空则全国")
            Spacer(Modifier.height(10.dp))
            AutoCompleteField(
                label = "省份",
                value = provQuery,
                options = provinces,
                onValueChange = { t ->
                    onProvQueryChange(t)
                    onSelProvChange(matchProvince(t))
                },
                onSelect = { opt ->
                    onProvQueryChange(opt)
                    onSelProvChange(matchProvince(opt))
                },
                placeholder = "如：广东 / 广西",
            )
            Spacer(Modifier.height(8.dp))
            Text("当前排行范围：$scopeLabel", color = AtlasColors.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }

        // 排行分类按钮（横向滚动，一次只显示一个排行列表）
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            categories.forEachIndexed { i, cat ->
                Pill(cat.title, i == selCat, onClick = { selCat = i })
            }
        }

        val cat = categories[selCat]
        RankBlock(cat.title, cat.list, cat.valueText, onOpen)
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun RankBlock(
    title: String,
    list: List<County>,
    valueText: (County) -> String,
    onOpen: (MatchResult) -> Unit,
) {
    GlassCard(Modifier.fillMaxWidth()) {
        SectionHeader(title)
        Spacer(Modifier.height(8.dp))
        if (list.isEmpty()) Text("暂无数据", color = AtlasColors.textDim, fontSize = 12.sp)
        list.forEachIndexed { i, c ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { onOpen(MatchResult(c, 0.0, emptyList(), emptyList())) }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("${i + 1}", color = AtlasColors.textDim, fontSize = 12.sp, modifier = Modifier.width(24.dp))
                Column(Modifier.weight(1f)) {
                    Text(c.name, color = AtlasColors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text("${c.prov} · ${c.weatherText}", color = AtlasColors.textDim, fontSize = 11.sp)
                }
                Text(valueText(c), color = AtlasColors.accent, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun AboutScreen(
    hideWeather: Boolean,
    onHideWeatherChange: (Boolean) -> Unit,
) {
    val ctx = LocalContext.current
    val scroll = rememberScrollState()
    var cacheBytes by remember { mutableStateOf(0L) }
    var refreshMode by remember { mutableStateOf(Repo.autoRefreshMode(ctx)) }
    var dailyClear by remember { mutableStateOf(Repo.dailyClearOn(ctx)) }
    var satCache by remember { mutableStateOf(Repo.satCacheOn(ctx)) }
    var satDays by remember { mutableStateOf(Repo.satCacheDays(ctx)) }
    var tempCache by remember { mutableStateOf(Repo.tempCacheOn(ctx)) }
    var tempDays by remember { mutableStateOf(Repo.tempCacheDays(ctx)) }
    var radarCache by remember { mutableStateOf(Repo.radarCacheOn(ctx)) }
    var radarDays by remember { mutableStateOf(Repo.radarCacheDays(ctx)) }
    var autoMedia by remember { mutableStateOf(Repo.autoMediaFetchOn(ctx)) }
    var alertNotify by remember { mutableStateOf(Repo.alertNotifyOn(ctx)) }
    var dayNightNotify by remember { mutableStateOf(Repo.dayNightNotifyOn(ctx)) }
    var abnormalNotify by remember { mutableStateOf(Repo.abnormalNotifyOn(ctx)) }
    var quietHours by remember { mutableStateOf(Repo.quietHoursOn(ctx)) }
    var pendingTest by remember { mutableStateOf(false) }
    val notifPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            if (pendingTest) {
                pendingTest = false
                com.weather.atlas.BackgroundRefresh.notifyTestAlert(ctx)
            }
            if (alertNotify) com.weather.atlas.BackgroundRefresh.scheduleAlertCheck(ctx, 15)
        } else {
            pendingTest = false
            Toast.makeText(ctx, "未授予通知权限，无法发送预警通知", Toast.LENGTH_SHORT).show()
        }
    }
    fun askNotifPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    fun askBatteryExemption() {
        runCatching {
            val i = Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:" + ctx.packageName))
            ctx.startActivity(i)
        }.onFailure {
            runCatching { ctx.startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }
    var satBytes by remember { mutableStateOf(0L) }
    var tempBytes by remember { mutableStateOf(0L) }
    var radarBytes by remember { mutableStateOf(0L) }
    var normalBytes by remember { mutableStateOf(0L) }
    var manualBytes by remember { mutableStateOf(0L) }
    var msg by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    fun refreshCacheSize() {
        scope.launch {
            val r = withContext(Dispatchers.IO) { Triple(Repo.cacheSize(ctx), Repo.satCacheSize(ctx), Repo.tempCacheSize(ctx)) }
            cacheBytes = r.first; satBytes = r.second; tempBytes = r.third
            val rest = withContext(Dispatchers.IO) {
                Triple(Repo.radarCacheSize(ctx), Repo.normalCacheSize(ctx), Repo.manualDownloadSize(ctx))
            }
            radarBytes = rest.first; normalBytes = rest.second; manualBytes = rest.third
        }
    }
    LaunchedEffect(Unit) { refreshCacheSize() }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("设置", color = AtlasColors.text, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)

        // 显示/隐藏天气页
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("显示「天气」页", color = AtlasColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (hideWeather) "当前已隐藏，开启后底部重新出现天气页" else "当前已显示",
                        color = AtlasColors.textDim, fontSize = 11.sp
                    )
                }
                Switch(
                    checked = !hideWeather,
                    onCheckedChange = { onHideWeatherChange(!it) },
                    colors = SwitchDefaults.colors(checkedThumbColor = AtlasColors.accent)
                )
            }
        }

        // 数据刷新
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("数据刷新")
            Spacer(Modifier.height(10.dp))
            SettingSwitch("每次打开应用自动刷新数据", "每次启动都拉取全国实况（与前两项互斥）",
                refreshMode == "always") { on ->
                refreshMode = if (on) "always" else "off"
                Repo.setAutoRefreshMode(ctx, refreshMode)
            }
            SettingSwitch("每小时首次打开应用自动刷新数据", "同一小时内只自动刷新一次（与前两项互斥）",
                refreshMode == "hourly") { on ->
                refreshMode = if (on) "hourly" else "off"
                Repo.setAutoRefreshMode(ctx, refreshMode)
            }
            SettingSwitch("每天首次打开应用自动刷新数据", "每天首次打开自动拉取全国实况（与前两项互斥）",
                refreshMode == "daily") { on ->
                refreshMode = if (on) "daily" else "off"
                Repo.setAutoRefreshMode(ctx, refreshMode)
            }
            SettingSwitch("每天首次打开清理普通缓存", "只清理普通图片与实况缓存；多天云图/雷达缓存不受影响",
                dailyClear) {
                dailyClear = it; Repo.setDailyClearOn(ctx, it)
            }
            Spacer(Modifier.height(6.dp))
            SettingSwitch("后台定时拉取图片", "开启后每 11 小时由系统 WorkManager 定时刷新云图、雷达与气温图（已开启多天缓存的类别），应用被划掉后也会继续调度",
                autoMedia) {
                autoMedia = it; Repo.setAutoMediaFetchOn(ctx, it)
                if (it) {
                    askNotifPermission()
                    askBatteryExemption()
                    com.weather.atlas.BackgroundRefresh.scheduleMediaFetch(ctx, 660)
                } else com.weather.atlas.BackgroundRefresh.cancelMediaFetch(ctx)
            }
        }

        // 天气提醒
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("天气提醒")
            Spacer(Modifier.height(10.dp))
            SettingSwitch("天气预警提醒", "开启后，将会收到气象灾害预警推送",
                alertNotify) {
                alertNotify = it; Repo.setAlertNotifyOn(ctx, it)
                if (it) {
                    askNotifPermission()
                    com.weather.atlas.BackgroundRefresh.scheduleAlertCheck(ctx, 15)
                } else com.weather.atlas.BackgroundRefresh.cancelAlertCheck(ctx)
            }
            SettingSwitch("早晚天气提醒", "开启后，7:00/19:00 左右将会收到今天/明天天气推送",
                dayNightNotify) {
                dayNightNotify = it; Repo.setDayNightNotifyOn(ctx, it)
                if (it) {
                    askNotifPermission()
                    com.weather.atlas.BackgroundRefresh.scheduleDayNightCheck(ctx)
                } else com.weather.atlas.BackgroundRefresh.cancelDayNightCheck(ctx)
            }
            SettingSwitch("异常天气提醒", "开启后，在降雨、空气质量等天气变化时收到推送",
                abnormalNotify) {
                abnormalNotify = it; Repo.setAbnormalNotifyOn(ctx, it)
                if (it) {
                    askNotifPermission()
                    com.weather.atlas.BackgroundRefresh.scheduleAbnormalCheck(ctx, 30)
                } else com.weather.atlas.BackgroundRefresh.cancelAbnormalCheck(ctx)
            }
            SettingSwitch("夜间免打扰", "开启后，23:00-次日6:00将屏蔽天气推送",
                quietHours) {
                quietHours = it; Repo.setQuietHoursOn(ctx, it)
            }
            if (autoMedia || alertNotify || dayNightNotify || abnormalNotify) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("需要允许通知和忽略电池优化，后台才稳定", color = AtlasColors.textDim, fontSize = 11.sp, modifier = Modifier.weight(1f))
                    Text("去设置", color = AtlasColors.accent, fontSize = 12.sp,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp))
                            .clickable { askNotifPermission(); askBatteryExemption() }.padding(6.dp))
                }
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("测试", color = AtlasColors.accent, fontSize = 12.sp,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp))
                        .clickable {
                            pendingTest = true
                            askNotifPermission()
                            if (com.weather.atlas.BackgroundRefresh.hasNotificationPermission(ctx)) {
                                pendingTest = false
                                com.weather.atlas.BackgroundRefresh.notifyTestAlert(ctx)
                            }
                        }
                        .padding(6.dp))
                Spacer(Modifier.width(6.dp))
                Text("用最高优先级发一条测试通知", color = AtlasColors.textDim, fontSize = 11.sp)
            }
        }

        // 缓存设置：开关与天数在上，所有清理项统一放在下方
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("缓存设置")
            Spacer(Modifier.height(10.dp))
            SettingSwitch("缓存多天云图", "开启后保存最近云图，便于回看", satCache) {
                satCache = it; Repo.setSatCacheOn(ctx, it)
            }
            if (satCache) {
                DaysRow(satDays, { satDays = it; Repo.setSatCacheDays(ctx, it); scope.launch { withContext(Dispatchers.IO) { Repo.enforceCacheDays(ctx, "sat") }; refreshCacheSize() } })
            }
            Spacer(Modifier.height(6.dp))
            SettingSwitch("缓存多天气温图", "保存中央气象台逐小时气温图", tempCache) {
                tempCache = it; Repo.setTempCacheOn(ctx, it)
            }
            if (tempCache) {
                DaysRow(tempDays, { tempDays = it; Repo.setTempCacheDays(ctx, it); scope.launch { withContext(Dispatchers.IO) { Repo.enforceCacheDays(ctx, "temp") }; refreshCacheSize() } })
            }
            Spacer(Modifier.height(6.dp))
            SettingSwitch("缓存多天雷达图", "保存国家气象网全国雷达拼图", radarCache) {
                radarCache = it; Repo.setRadarCacheOn(ctx, it)
            }
            if (radarCache) {
                DaysRow(radarDays, { radarDays = it; Repo.setRadarCacheDays(ctx, it); scope.launch { withContext(Dispatchers.IO) { Repo.enforceCacheDays(ctx, "nmcradar"); Repo.enforceCacheDays(ctx, "xmradar") }; refreshCacheSize() } })
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("云图缓存（${formatBytes(satBytes)}）", color = AtlasColors.textDim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text("清理", color = AtlasColors.accent, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable { scope.launch { withContext(Dispatchers.IO) { Repo.clearSatCache(ctx) }; refreshCacheSize(); msg = "云图缓存已清理" } }.padding(6.dp))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("温度图缓存（${formatBytes(tempBytes)}）", color = AtlasColors.textDim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text("清理", color = AtlasColors.accent, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable { scope.launch { withContext(Dispatchers.IO) { Repo.clearTempCache(ctx) }; refreshCacheSize(); msg = "温度图缓存已清理" } }.padding(6.dp))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("雷达图缓存（${formatBytes(radarBytes)}）", color = AtlasColors.textDim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text("清理", color = AtlasColors.accent, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable { scope.launch { withContext(Dispatchers.IO) { Repo.clearRadarCache(ctx) }; refreshCacheSize(); msg = "雷达图缓存已清理" } }.padding(6.dp))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("普通缓存（${formatBytes(normalBytes)}）", color = AtlasColors.textDim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text("清理", color = AtlasColors.accent, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable { scope.launch { withContext(Dispatchers.IO) { Repo.clearCache(ctx) }; refreshCacheSize(); msg = "普通缓存已清理" } }.padding(6.dp))
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("你手动下载的图片、HTML等（${formatBytes(manualBytes)}）", color = AtlasColors.textDim, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text("清理", color = AtlasColors.accent, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable { scope.launch { withContext(Dispatchers.IO) { Repo.clearManualDownloads(ctx) }; refreshCacheSize(); msg = "手动下载文件已清理" } }.padding(6.dp))
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("当前缓存占用", color = AtlasColors.text, fontSize = 13.sp, modifier = Modifier.weight(1f))
                Text(formatBytes(cacheBytes + manualBytes), color = AtlasColors.accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.width(10.dp))
                Text("清理", color = AtlasColors.accent, fontSize = 12.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp))
                    .clickable { scope.launch { withContext(Dispatchers.IO) { Repo.clearAllCaches(ctx) }; refreshCacheSize(); msg = "所有缓存已清理" } }.padding(6.dp))
            }
            if (msg.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(msg, color = AtlasColors.textDim, fontSize = 11.sp)
            }
        }

        val versionName = remember {
            runCatching {
                val pm = ctx.packageManager
                pm.getPackageInfo(ctx.packageName, 0).versionName ?: ""
            }.getOrDefault("")
        }
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("关于")
            Spacer(Modifier.height(10.dp))
            Text("作者：xqe-bkflda", color = AtlasColors.text, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Text("仓库：github.com/xqe-bkflda/weatheratlas", color = AtlasColors.accent, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            Text("版本：${versionName.ifBlank { "3.9.5" }}", color = AtlasColors.textDim, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            Text(
                "覆盖全国 34 个省级行政区、${Repo.counties.size} 个区县。全部数据实时拉取，并保留本地缓存：\n" +
                        "· 中国天气网 sk_2d：区县实况（气温、湿度、天气现象、风向风速、降水、PM2.5）\n" +
                        "· 中央气象台：全国地图实况兜底、逐 3 小时预报、7 天预报、全国气象预警\n" +
                        "· 中国天气网 weather_index：生活指数、预警详情、7 天预报\n" +
                        "· 小米天气：实况、逐小时/15 日预报、生活指数、天气图标\n" +
                        "· 中央气象台台风网：台风实况与预报路径\n" +
                        "· 中央气象台：全国雷达拼图、风云四号云图\n" +
                        "· 高德地图：降水/台风底图地图\n" +
                        "\n风场图实现方法参考https://github.com/cambecc/earth",
                color = AtlasColors.textDim, fontSize = 13.sp, lineHeight = 20.sp
            )
            Spacer(Modifier.height(14.dp))
            DonationCard()
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** 设置页底部的赞赏卡片：渐变卡 + 柔和光晕 + 扫码图，点击可放大，另提供保存按钮。 */
@Composable
private fun DonationCard() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var zoom by remember { mutableStateOf(false) }
    fun saveCode() {
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val bmp = android.graphics.BitmapFactory.decodeResource(ctx.resources, R.drawable.donation_code)
                        ?: throw IllegalStateException("赞赏码解码失败")
                    Downloads.savePngToGallery(ctx, bmp, "天气图鉴-赞赏码")
                    bmp.recycle()
                }.isSuccess
            }
            Downloads.toast(ctx, if (ok) "赞赏码已保存到相册" else "保存失败，请重试")
        }
    }
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(
                androidx.compose.ui.graphics.Brush.linearGradient(
                    listOf(Color(0xFF1E3A5F), Color(0xFF14233C), Color(0xFF0E1728))
                )
            )
            .border(
                androidx.compose.foundation.BorderStroke(
                    1.dp,
                    androidx.compose.ui.graphics.Brush.linearGradient(
                        listOf(Color(0x555AC8FA), Color(0x227EE0C3), Color(0x225AC8FA))
                    )
                ),
                RoundedCornerShape(22.dp),
            )
            .padding(horizontal = 18.dp, vertical = 18.dp),
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("☕", fontSize = 20.sp)
                Spacer(Modifier.width(8.dp))
                Text(
                    "请作者喝杯咖啡",
                    color = AtlasColors.text, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "天气数据抓取、接口整理和界面打磨都挺费功夫的，制作不易，感谢支持",
                color = AtlasColors.textDim.copy(alpha = 0.85f), fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 6.dp),
            )
            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .size(208.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(Color(0xFFF8FBFF), Color(0xFFE8F1FF))
                        )
                    )
                    .clickable { zoom = true }
                    .padding(12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    painter = painterResource(R.drawable.donation_code),
                    contentDescription = "赞赏码",
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp)),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "点击图片可保存",
                    color = AtlasColors.textDim.copy(alpha = 0.8f), fontSize = 11.sp,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "保存",
                    color = AtlasColors.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0x335AC8FA))
                        .clickable { zoom = true }
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }
        }
    }
    if (zoom) {
        AlertDialog(
            onDismissRequest = { zoom = false },
            containerColor = Color(0xFF0E1626),
            title = { Text("扫码赞赏", color = AtlasColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(Color.White).padding(12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(R.drawable.donation_code),
                        contentDescription = "赞赏码",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    )
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = { saveCode() }) {
                        Text("保存", color = AtlasColors.accent)
                    }
                    TextButton(onClick = { zoom = false }) {
                        Text("关闭", color = AtlasColors.accent)
                    }
                }
            },
        )
    }
}

@Composable
private fun DaysRow(days: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0, 3, 7, 15).forEach { d ->
                Pill(if (d == 0) "无限" else "${d}天", days == d, onClick = { onChange(d) })
            }
        }
    }
}

@Composable
private fun SettingSwitch(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = AtlasColors.text, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(desc, color = AtlasColors.textDim, fontSize = 11.sp)
        }
        Switch(
            checked = checked,
            onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = AtlasColors.accent)
        )
    }
}

private fun formatBytes(b: Long): String = when {
    b >= 1L shl 30 -> String.format("%.2f GB", b / (1024.0 * 1024 * 1024))
    b >= 1L shl 20 -> String.format("%.1f MB", b / (1024.0 * 1024))
    b >= 1024 -> String.format("%.1f KB", b / 1024.0)
    else -> "$b B"
}
