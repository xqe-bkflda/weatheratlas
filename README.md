<div align="center">
  <img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/banner.jpg" width="100%" alt="天气图鉴 WeatherAtlas">

  <br>

  <a href="https://github.com/xqe-bkflda/weatheratlas/releases/latest"><img src="https://img.shields.io/badge/下载最新版-4.1.1-5AC8FA?style=for-the-badge&logo=android&logoColor=white" alt="下载最新版"></a>
  <a href="https://xqe-bkflda.github.io/weatheratlas/"><img src="https://img.shields.io/badge/在线演示-GitHub%20Pages-7EE0C3?style=for-the-badge&logo=googlechrome&logoColor=white" alt="在线演示"></a>
  <a href="https://github.com/xqe-bkflda/weatheratlas/releases"><img src="https://img.shields.io/badge/云图原图包-258%20张-FFB86C?style=for-the-badge&logo=files&logoColor=white" alt="云图原图包"></a>

  <br><br>

  <img src="https://img.shields.io/badge/Android-8.0%2B%20(minSdk%2026)-3DDC84?style=flat-square&logo=android&logoColor=white">
  <img src="https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?style=flat-square&logo=kotlin&logoColor=white">
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white">
  <img src="https://img.shields.io/badge/覆盖范围-34%20省%20%C2%B7%202883%20区县-5AC8FA?style=flat-square">

  <p><b>看清全国每一县的天，也能从一张天气截图反推它在哪。</b><br>
  无需登录、无开屏广告的纯 Compose 国产气象聚合与可视化工具。</p>

  <p>
    <a href="#-下载与安装">下载安装</a> ·
    <a href="#-在线演示无需安装">在线演示</a> ·
    <a href="#-界面一览">界面一览</a> ·
    <a href="#-核心功能">核心功能</a> ·
    <a href="#-数据源与架构">数据源与架构</a> ·
    <a href="#-从源码构建">从源码构建</a>
  </p>
</div>

---

## ✨ 下载与安装

<table>
<tr>
<td width="50%" align="center">
  <a href="https://github.com/xqe-bkflda/weatheratlas/releases/download/v4.1.1/WeatherAtlas-V4.1.1.apk"><img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/qr-download.png" width="150" alt="APK 下载二维码"></a><br>
  <b><a href="https://github.com/xqe-bkflda/weatheratlas/releases/download/v4.1.1/WeatherAtlas-V4.1.1.apk">⬇️ 下载安装包 WeatherAtlas-V4.1.1.apk</a></b><br>
  <sub>v4.1.1 · versionCode 46 · 20.5 MB · Android 8.0+ 覆盖安装</sub>
</td>
<td width="50%" align="center">
  <a href="https://xqe-bkflda.github.io/weatheratlas/"><img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/qr-demo.png" width="150" alt="在线演示二维码"></a><br>
  <b><a href="https://xqe-bkflda.github.io/weatheratlas/">🌐 手机扫码打开在线演示站</a></b><br>
  <sub>无需下载 App，浏览器直接看 6 个导出大屏</sub>
</td>
</tr>
</table>

- 📦 **历史版本与全部附件**：[Releases 页面](https://github.com/xqe-bkflda/weatheratlas/releases)
- 🛰️ **卫星云图原图素材包**：[cloud-frames-258.zip](https://github.com/xqe-bkflda/weatheratlas/releases/download/v4.1.1/cloud-frames-258.zip)（258 张国家气象网 FY-4B 原图，每 15 分钟一张，约 30MB，对应原文件名 `云图258张.zip`）
- 🔐 **签名说明**：测试包使用 debug 签名，支持同签名覆盖安装，不需要卸载旧版清空数据。

## 🌐 在线演示（无需安装）

App 导出的 HTML 全部是**零外部依赖的自包含文件**（图片内嵌 base64，Canvas 自绘），下面直接托管在本仓库的 GitHub Pages 上，点击封面或标题即可打开：

<table>
<tr>
  <td width="50%">
    <a href="https://xqe-bkflda.github.io/weatheratlas/demos/national-map.html"><img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/covers/national-map.jpg" width="100%"></a>
    <br><b><a href="https://xqe-bkflda.github.io/weatheratlas/demos/national-map.html">🗺️ 全国天气地图</a></b>
    <br><sub>气温 / 降水 / 湿度 / 气压 / 能见度 / AQI / 阵风 / 露点 / 体感 / 台风图层切换，点选区县看详情，底部回放历史天气。</sub>
  </td>
  <td width="50%">
    <a href="https://xqe-bkflda.github.io/weatheratlas/demos/satellite-player.html"><img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/covers/satellite.jpg" width="100%"></a>
    <br><b><a href="https://xqe-bkflda.github.io/weatheratlas/demos/satellite-player.html">🛰️ 卫星云图逐帧回放</a></b>
    <br><sub>144 帧缓存云图连续播放，0.5x–4x 倍速、进度条拖动、缩略时间轴、全屏与缩放。</sub>
  </td>
</tr>
<tr>
  <td width="50%">
    <a href="https://xqe-bkflda.github.io/weatheratlas/demos/wind-field.html"><img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/covers/wind.jpg" width="100%"></a>
    <br><b><a href="https://xqe-bkflda.github.io/weatheratlas/demos/wind-field.html">💨 全国风场图</a></b>
    <br><sub>72×44 网格 IDW 反距离插值 + 粒子流线动画，风速热力、风向箭头叠加层与风场概览面板。</sub>
  </td>
  <td width="50%">
    <a href="https://xqe-bkflda.github.io/weatheratlas/demos/temperature-layer.html"><img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/covers/temp.jpg" width="100%"></a>
    <br><b><a href="https://xqe-bkflda.github.io/weatheratlas/demos/temperature-layer.html">🌡️ 全国气温图</a></b>
    <br><sub>2883 区县实时 Canvas 渲染，颜色分级、省名标注、搜索区县快速定位与悬停详情。</sub>
  </td>
</tr>
<tr>
  <td width="50%">
    <a href="https://xqe-bkflda.github.io/weatheratlas/demos/typhoon-2026.html"><img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/covers/typhoon.jpg" width="100%"></a>
    <br><b><a href="https://xqe-bkflda.github.io/weatheratlas/demos/typhoon-2026.html">🌀 2026 年台风路径动态</a></b>
    <br><sub>32 个台风全档案，按日活跃 / 全年总览 / 单选追踪，强度等级分色、预报虚线、逐帧与倍速播放。</sub>
  </td>
  <td width="50%">
    <a href="https://xqe-bkflda.github.io/weatheratlas/demos/ranking-national.html"><img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/covers/ranking.jpg" width="100%"></a>
    <br><b><a href="https://xqe-bkflda.github.io/weatheratlas/demos/ranking-national.html">🏆 全国排行榜导出</a></b>
    <br><sub>全国 2883 区县实测数据静态排行快照：最热、最冷、风最大等指标 Top 10。</sub>
  </td>
</tr>
</table>

> 演示页是 App 导出时刻的快照（数据时间显示在页面顶栏）。想看实时滚动的数据，安装上面的 APK 即可。

## 📱 界面一览

<p align="center">
  <img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/screenshots/weather-home.jpg" width="19%" alt="天气首页">
  <img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/screenshots/map-temp.jpg" width="19%" alt="全国气温">
  <img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/screenshots/map-cloud.jpg" width="19%" alt="云图回放">
  <img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/screenshots/map-wind.jpg" width="19%" alt="风场图">
  <img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/screenshots/typhoon-map.jpg" width="19%" alt="台风路径">
</p>
<p align="center">
  <img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/screenshots/atlas-locate.jpg" width="19%" alt="天气图鉴反推">
  <img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/screenshots/locate-picker.jpg" width="19%" alt="位置选择">
  <img src="https://raw.githubusercontent.com/xqe-bkflda/weatheratlas/main/docs/screenshots/ranking.jpg" width="19%" alt="全国排行">
</p>

## 🧩 核心功能

| 模块 | 说明 |
|---|---|
| **天气首页** | 保存多地点卡片左右切换；小米实况 + `sk_2d` + CMA 多源融合补齐；紫外线/湿度/体感/风环形仪表；24 小时逐时与 15 日 Catmull-Rom 平滑温度折线；分钟级降水成品文案与生活指数。 |
| **天气图鉴（招牌玩法）** | 输入别人天气截图上的温度、体感、PM2.5、高低温、天气类型、省份、预警，实时从 2883 个区县中**反推它拍在哪**。留空字段不参与匹配，附 0–100 评分与打分规则说明。 |
| **13 图层全国地图** | 气温 / 雷达 / 云图 / 风场 / 降水 / 湿度 / 气压 / 能见度 / 空气质量 / 阵风 / 露点 / 体感 / 台风；Web Mercator 统一投影；高德暗色瓦片底图；双指缩放锚点稳定。 |
| **雷达 & 云图回放** | 全量预取解码 + 内存 LRU，时间轴从头拖到尾不卡；地图雷达层叠加小米雷达与高德底图，另有全屏降水雷达页；显示「已缓存 xx/xx」。 |
| **风场流线粒子** | GFS 风矢量插值，自绘粒子流线动画，方向与吹向一致；一键对照国家气象网原图。 |
| **台风路径与风圈** | NMC 台风网实时与历史路径，四象限风圈半径、旋转风眼图标、多台风叠加与倍速回放。 |
| **排行与导出** | 全国或分省按多指标排名；右上角一键导出全页地图 HTML、图层 HTML、风场 HTML、帧回放 HTML、台风动态 HTML、排行榜 HTML 与精绘 PNG。 |
| **后台通知** | WorkManager 定时拉取；新预警按等级过滤、早晚 7 点天气提醒、暴雨/暴雪/沙尘/橙色预警异常提醒、夜间免打扰、后台预缓存图片。 |

## 🧱 数据源与架构

### 数据源
| 来源 | 负责什么 | 特点 / 注意 |
|---|---|---|
| **中国天气网** `sk_2d` / `weather_index` | 区县实况主力、24h 降水、PM2.5、生活指数、7 天预报 | GBK 编码，需带 Referer；已做 UTF-8/GB18030 自适应 |
| **小米天气网关** `weatherapi.market.xiaomi.com/wtr-v3` | 实况、逐小时、15 日、AQI、分钟级降水、全国雷达拼图 | 海岛哨兵值（0°/0%/99 天气码）已识别并回退 |
| **中央气象台** `weather.cma.cn` / `nmc.cn` | 站点实况兜底、全国预警、云图、雷达、气温、风场、台风 | 文件名 UTC 与 `data-time` 北京时间已统一解析 |
| **高德地图** | 暗色底图瓦片、逆地理道路名 | Web Mercator 瓦片 + 压暗滤镜 |
| **ip-api.com** | 用户手动点击时的 IP 粗定位 | 不自动采集位置 |

### 工程结构
```text
app/src/main/java/com/weather/atlas/
├── MainActivity.kt          # Compose 主骨架、5 Tab 切换、预加载与雷达图层
├── BackgroundRefresh.kt     # WorkManager：预警 / 早晚 / 异常天气 / 媒体缓存 Worker
├── data/
│   ├── Models.kt            # 模型、数值有效性过滤（9999/0° 哨兵值）、体感计算、打分匹配
│   └── Repo.kt              # 多源拉取、并发限流、解析、缓存合并、区县与 AREAID 映射
└── ui/
    ├── HomeScreen.kt        # 天气首页
    ├── MapScreen.kt         # 全国地图 13 图层、时间轴、风场粒子、台风
    ├── RadarScreen.kt       # 全屏降水雷达
    ├── Screens.kt           # 天气图鉴反推、定位、排行、详情与设置
    ├── PickerScreen.kt      # 省市区选择
    ├── WeatherVisuals.kt    # 仪表环、分钟降水等自定义组件
    ├── TempTrendChart.kt    # 温度趋势折线
    ├── Downloads.kt         # 自包含 HTML 导出
    ├── PngExport.kt         # Canvas 精绘 PNG 导出
    └── GaodeTiles.kt        # 高德瓦片下载与暗色处理
```

## 🛠️ 从源码构建

- **环境**：JDK 17+、Android SDK 36、Gradle 9.8+（AGP `9.4.1` / Kotlin `2.4.21`）
- **包名**：`com.weather.atlas`，`minSdk 26` / `targetSdk 36`

```bash
git clone https://github.com/xqe-bkflda/weatheratlas.git
cd weatheratlas
echo "sdk.dir=/path/to/android-sdk" > local.properties
gradle assembleDebug
# APK 输出：app/build/outputs/apk/debug/app-debug.apk
```

> ⚠️ **打包经验**：请用 `assembleDebug`（多 dex 在国产 ROM 上启动更稳）。本工程未启用 Release 混淆收缩，`assembleRelease` 合并 dex 后冷启动体验较差。

## 🙏 致谢与声明

- 风场流线可视化参考开源项目 [cambecc/earth](https://github.com/cambecc/earth)。
- 气象数据版权归中央气象台、中国天气网及各数据提供方所有，本 App 仅做聚合展示与个人学习交流，商用风险自负。
- 如果你觉得做得不错，可以在 App 设置页底部请作者喝杯咖啡 ☕。

<div align="center">
  <sub>Made with ❤️ and Jetpack Compose by <a href="https://github.com/xqe-bkflda">xqe-bkflda</a></sub>
</div>
