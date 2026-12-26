# 台风轨迹图模板说明 · typhoon-template.html

天气 Atlas App 的自包含离线台风动态轨迹模板。纯 HTML + CSS + Canvas + JS，无任何外部依赖与网络请求。

## 1. 使用方法

模板内唯一数据占位符：

```html
<script id="wa-data" type="application/json">__WA_DATA__</script>
```

App 层把 `__WA_DATA__` 整体替换为该次渲染的 JSON 文本即可。注意：

- JSON 内不能包含裸字符串 `</script>`，请转义为 `<\/script>`；
- 占位符未被替换（保持 `__WA_DATA__`）或 JSON 解析失败时，模板自动回退到内置演示数据（杜苏芮 / 卡努 / 梅花），并弹出提示；
- 单台风 / 全年两种模式由数据区分，无需改模板。

## 2. 顶层 JSON Schema

```json
{
  "meta": { "title": "2023年西北太平洋台风路径", "source": "CMA", "windUnit": "m/s" },
  "mode": "annual",
  "currentYear": 2023,
  "availableYears": [2023, 2022],
  "selectedYear": 2023,
  "map": {
    "name": "中国东部及西北太平洋",
    "bounds": { "minLon": 105, "maxLon": 142, "minLat": 12, "maxLat": 45 },
    "rings": [
      { "pts": [[116.3, 39.9], [117.0, 39.5]],
        "ll": true,
        "fill": "rgba(36,52,88,.32)",
        "stroke": "rgba(110,170,255,.55)",
        "width": 1.2 }
    ]
  },
  "typhoons": [ { "id": "2023-05", "cn": "杜苏芮", "en": "DOKSURI",
                  "year": 2023, "status": "retired",
                  "points": [ /* 见 §4 */ ] } ]
}
```

### 2.1 字段说明

| 字段 | 类型 | 必填 | 说明 |
|---|---|---|---|
| `meta.title` | string | 否 | 顶栏标题；缺省自动生成（如「2023年台风轨迹」） |
| `meta.windUnit` | string | 否 | 风速单位，默认 `m/s` |
| `meta.source` | string | 否 | 数据来源标注，仅展示用 |
| `mode` | string | 否 | `"single"` 或 `"annual"`；缺省时按 typhoons 数量自动判断（>1 → annual） |
| `currentYear` | number | 否 | 「今年」，用于年份按钮显示「今年/去年」 |
| `availableYears` | number[] | 否 | 可切换年份列表；缺省取各台风 year 去重降序 |
| `selectedYear` | number | 否 | 初始年份；缺省 `currentYear` 或 years[0] |
| `map.bounds` | object | 是* | `{minLon, maxLon, minLat, maxLat}`，地图显示范围（°）；缺省时按省界+轨迹自算 |
| `map.rings` | array | 否 | 省界/海岸线轮廓 rings，见 §3 |
| `typhoons` | array | 是 | 台风列表，见 §4 |

\*：不提供 bounds 时由模板根据省界与轨迹自动计算范围，但建议始终提供以获得稳定构图。

## 3. map.rings（省界轮廓）

每个 ring 三种写法，可混用：

```jsonc
// 写法 A：经纬度，需 ll:true
{ "pts": [[lon, lat], [lon, lat]], "ll": true,
  "fill": "rgba(...)", "stroke": "rgba(...)", "width": 1.2 }

// 写法 B：Web Mercator 投影坐标 [x, y]（单位：米）
{ "pts": [[x, y], [x, y]] }

// 写法 C：裸数组 = 写法 B 的简写
[[x, y], [x, y]]
```

- 投影：Web Mercator（EPSG:3857），`R = 6378137`：
  - `x = R · lon · π/180`
  - `y = R · ln(tan(π/4 + lat · π/360))`
- ring 自动闭合；`fill`/`stroke`/`width` 省略时有默认值（描边 `rgba(110,170,255,.4)`，无填充）。
- 填充色如 `rgba(36,52,88,.32)` 为海面推挤感，可按需要调。

## 4. typhoons[] 与 points[]（台风轨迹点）

```jsonc
{
  "id": "2023-05",            // 必填，唯一标识（侧栏定位、选中态）
  "cn": "杜苏芮",              // 中文名（必填）
  "en": "DOKSURI",            // 英文名
  "year": 2023,               // 归属年份（annual 模式按此过滤）
  "status": "retired",        // active|stopped|retired|unknown
  "statusLabel": "已除名",     // 可选，覆盖状态显示文案
  "points": [
    {
      "t": "2023-07-28T12:00:00+08:00", // 必填，ISO 时间（Date.parse 可解析即可）
      "lon": 123.6, "lat": 24.2,        // 经纬度（与 x/y 二选一给）
      "x": 13763606, "y": 2767890,      // 或 Web Mercator 投影坐标（米）
      "v": 50,                          // 近中心最大风速（v 或 wind）
      "p": 938,                         // 中心气压 hPa（p 或 pressure）
      "lvl": 5,                         // 强度等级 0-5（见 §5）；缺省 3
      "kind": "obs",                    // "obs" 实况 | "fc" 预报；缺省 obs
      "circles": [ { "level": 7, "km": 350 } ]  // 风圈半径，见 §6
    }
  ]
}
```

- 单个台风内 `obs` 与 `fc` 各自按时间排序；实况实线、预报虚线；
- 预报点只在播放推进到最后一个实况点后才绘制虚线；
- 播放时进行线性插值：位置/风速/气压/等级连续变化，风圈取该段首点。

## 5. 强度等级配色（lvl 0–5）

| lvl | 中文 | EN | 颜色 |
|---|---|---|---|
| 0 | 热带低压 | TD | `#3fa9f5` |
| 1 | 热带风暴 | TS | `#2fd47e` |
| 2 | 强热带风暴 | STS | `#ffd23f` |
| 3 | 台风 | TY | `#ff8c1a` |
| 4 | 强台风 | STY | `#ff3b52` |
| 5 | 超强台风 | SuperTY | `#b44bf2` |

等级为小数时相邻颜色自动插值。轨迹逐段取两端较高等级着色。

## 6. 风圈 circles

```jsonc
"circles": [
  { "level": 7, "km": 350 },    // level=几级风圈（7/10/12 级），km=半径公里
  { "type": "OW", "r": 120 }    // 兼容写法：type=级别名，r=半径
]
```

- 圆按 km 换算像素：`px = km · 1000 · scale / max(cos(lat),0.1)`（纬度修正 Web Mercator 面积失真）；
- 半透明填充 + 描边，半径越大越淡，逐圈标注「7级 350km」；
- 仅当前/选中台风绘制风圈（全年模式其他台风降透明度）。

## 7. 状态 status

| 值 | 显示 | 样式 |
|---|---|---|
| `active` | 活跃 | 绿色胶囊 |
| `stopped` | 停止编号 | 灰蓝胶囊 |
| `retired` | 已除名 | 紫色胶囊 + 名称删除线 |
| `unknown` | 未知 | 灰蓝胶囊 |

可用 `statusLabel` 覆盖显示文字。

## 8. 交互与行为清单（模板自带）

- 播放 / 暂停（按钮、空格键）、循环开关；
- 速度 0.5× / 1× / 2× / 4×；拖动进度条（拖动时暂定播放，松开恢复）；
- 点选轨迹点：悬停 tooltip + 详情卡（时间、经纬度、风速、气压、等级、移速、风圈）；
- 全年模式：年份切换（今年/去年）、侧栏台风清单（点选定位 + 高亮 + 其余轨迹降透明度）、「定位该台风」「跟随播放」；
- 手机端：侧栏抽屉化（☰ 打开）、详情卡底部弹层、控件堆叠底部；
- 顶栏显示标题 + 当前台风；图例显示各等级出现次数（未出现的置灰）。

## 9. 性能注意（供 App 层参考）

- Canvas 尺寸按 DPR 缩放，上限 2.5；
- 逐帧全量重绘，无缓存；单页超过约 2000 个点建议在数据侧预降采样（保留拐点/等级变化点），或按可视范围剔除；
- 风圈绘制占主要开销，数据侧仅在等级变化点附带 circles。
