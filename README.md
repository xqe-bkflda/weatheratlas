# 天气图鉴 WeatherAtlas

> 看清全国每一县的天，也能从一张天气截图反推它在哪。
> Android 原生 · Kotlin + Jetpack Compose · 覆盖 **34 个省级行政区 / 2883 个区县**

![Version](https://img.shields.io/badge/version-4.1.1-5AC8FA) ![Platform](https://img.shields.io/badge/platform-Android%208.0%2B%20(minSdk%2026)-3DDC84) ![Kotlin](https://img.shields.io/badge/Kotlin-2.4-7F52FF) ![Compose](https://img.shields.io/badge/Jetpack%20Compose-Material3-4285F4)

<p align="center">
  <img src="docs/screenshots/weather-home.jpg" width="180" alt="天气首页">
  <img src="docs/screenshots/map-temp.jpg" width="180" alt="全国气温地图">
  <img src="docs/screenshots/map-cloud.jpg" width="180" alt="卫星云图回放">
  <img src="docs/screenshots/map-wind.jpg" width="180" alt="全国风场图">
  <img src="docs/screenshots/typhoon-map.jpg" width="180" alt="台风路径图">
  <img src="docs/screenshots/ranking.jpg" width="180" alt="全国天气排行">
</p>

## 在线预览（无需安装，点开就看）

App 支持一键导出**完全自包含的离线 HTML**（图片转 base64 内嵌，零外部脚本与样式依赖）。下面这些是真实导出的演示页，已开启 GitHub Pages 在线预览，也可直接进入 **演示导航首页**：<https://xqe-bkflda.github.io/weatheratlas/>

| 演示页 | 在线打开 | 能玩什么 |
|---|---|---|
| 🗺️ **全国天气地图** | [打开](https://xqe-bkflda.github.io/weatheratlas/demos/national-map.html) | 多指标图层切换、区县检索、点选查看详情、台风路径与年份切换 |
| 🛰️ **卫星云图逐帧回放** | [打开](https://xqe-bkflda.github.io/weatheratlas/demos/satellite-player.html) | 144 帧缓存云图连播，0.5x–4x 倍速、进度条拖动、双指/滚轮缩放、全屏 |
| 🌡️ **全国气温图** | [打开](https://xqe-bkflda.github.io/weatheratlas/demos/temperature-layer.html) | Canvas 绘制的全国 2883 区县气温分布、区县搜索定位、缩放查看 |
| 💨 **全国风场图** | [打开](https://xqe-bkflda.github.io/weatheratlas/demos/wind-field.html) | IDW 插值流线粒子动画、多时次切换、地图缩放平移 |
| 🌀 **2026 年台风轨迹** | [打开](https://xqe-bkflda.github.io/weatheratlas/demos/typhoon-2026.html) | 台风清单、单选/全部轨迹、强度分色、风圈与预报线、逐时回放 |
| 🏆 **全国排行榜导出** | [打开](https://xqe-bkflda.github.io/weatheratlas/demos/ranking-national.html) | 全国 2883 区县实测数据静态榜单（最热 / 最冷等指标 Top 10） |

> 全部在线页均为静态快照（数据时间见页面标题/页头），不会自动刷新；实时数据请下载 App 查看。

## 下载安装

- **最新 APK（v4.1.1）**：前往 [Releases 页面](https://github.com/xqe-bkflda/weatheratlas/releases) 下载 `WeatherAtlas-V4.1.1.apk`，覆盖安装即可。
- **多天云图原始帧素材包**：Releases 中的 `cloud-frames-258.zip`（文件名对应「云图258张.zip」）（共 258 张国家气象网卫星云图原图，每 15 分钟一张，文件名 `YYYY-MM-DD-HHmm.png`），方便离线整理或做二次创作。
- **系统要求**：Android 8.0（API 26）及以上。

## 功能亮点

### 1. 天气首页：多地点与生活指标
- 保存多个省 / 市 / 区县，左右滑动卡片切换；支持全国或整市视角。
- 小米天气实况优先（温度、体感、湿度、天气现象、AQI、PM2.5、风、日出日落），缺失字段自动用中国天气网 `sk_2d` 与中央气象台补齐。
- 紫外线、湿度、体感、风速环形仪表卡；24 小时逐时曲线与 15 日 Catmull-Rom 平滑温度折线。
- 分钟级降水文案（“X 公里外正在下雨 / X 小时后下雨 / 雨渐停”）与生活指数卡片。

### 2. 天气图鉴：从一张截图反推它在哪
- 拿别人的天气截图，把「当前气温、体感、PM2.5、今日最低/最高、天气类型、省份、预警提示」填进去，实时反推最可能的区县。
- 留空字段不参与匹配；每条结果给出 0–100 匹配分与明细解释（点 `?` 查看打分规则）。
- 底部 5 个标签里的「定位」同时提供省→市→区县逐级选择、直接输入名称、IP 粗定位、GPS 精确定位。

<p align="center">
  <img src="docs/screenshots/atlas-locate.jpg" width="220" alt="天气图鉴反推">
  <img src="docs/screenshots/locate-picker.jpg" width="220" alt="保存位置与定位">
</p>

### 3. 全国地图：13 个图层与多天回放
- **13 个图层**：气温 / 雷达 / 云图 / 风场 / 降水 / 湿度 / 气压 / 能见度 / 空气质量 / 阵风 / 露点 / 体感 / 台风，点击圆点即可弹出该县天气详情。
- **雷达与云图时间轴**：支持播放、正反向切换、拖动时间轴；全量预解码 + 内存 LRU 缓存，快速从第一帧滑到最后一帧也不卡。页面实时显示「已缓存 xx/xx」。
- **降水雷达双层底图**：高德瓦片暗色底图叠加小米天气全国雷达拼图，另有独立全屏雷达页（蓝点定位、图例、复色/强度条）。
- **自绘风场**：GFS 风矢量 + IDW 插值流线粒子，流线方向即风吹去向；也可查看国家气象网原图。
- **台风路径**：NMC 台风网数据，风圈四象限、旋转风眼符号、多台风叠加回放与倍速控制。
- 双击 / 双指缩放平移（Web Mercator 统一投影，锚点不漂）。

### 4. 排行、预警与后台推送
- 全国或指定省份范围内按最热、最冷、风最大、降水最多、能见度等指标排名；所有榜单可导出为 HTML 或图片。
- **后台定时任务（WorkManager）**：
  - 新预警检查：与上次对比，达到所选等级才推送；
  - 早晚天气提醒：早 7 点 / 晚 7 点左右推送已保存地点今天/明天的天气；
  - 异常天气提醒：暴雨、暴雪、沙尘暴或橙色以上预警才打扰；
  - 夜间免打扰（23:00–次日 6:00）与后台定时拉取云图/雷达图片缓存。

### 5. 导出与缓存管理
- 地图右上角下载按钮：导出全国地图全页 HTML、图层 HTML、风场 HTML、云图/雷达/气温逐帧回放 HTML、台风动态 HTML、排行榜 HTML，以及精绘 PNG 图片。
- 设置页可按类别开启「多天云图 / 气温图 / 雷达图」缓存并设保留天数（3 / 7 / 15 天 / 无限）。
- 分类显示缓存占用，支持单项清理或一键全清；手动导出的文件单独统计。

## 数据与素材来源

| 来源 | 用途 |
|---|---|
| **中国天气网** `d1.weather.com.cn/sk_2d` / `weather_index` | 2883 区县实况主力（气温、湿度、风、24h 降水、能见度、PM2.5）、生活指数与 7 天预报 |
| **小米天气网关** `weatherapi.market.xiaomi.com/wtr-v3` | 实况、逐小时与 15 日预报、AQI/PM2.5、分钟级降水、生活指数、全国雷达拼图 |
| **中央气象台** `weather.cma.cn` / `www.nmc.cn` | 站点实况兜底、全国预警、台风路径与风圈、FY-4B 卫星云图、全国雷达拼图、逐时气温与风场 |
| **国家气象中心台风网** `typhoon.nmc.cn` | 台风实况路径、预报路径、历史台风档案 |
| **高德地图瓦片** `webrd0x.is.autonavi.com` | 地图暗色底图、坐标逆地理参考 |
| **ip-api.com** | IP 粗定位（仅用户主动点击时使用） |

> 各区县数据源 availability 不同，部分海岛或缺少 `sk_2d` 站点的区县会自动用小米坐标实况 + `sk_2d` 邻近站/区划补全；特殊区划（三沙各岛、港澳分区、新建市等）已内置映射表。

## 从源码构建

### 环境要求
- JDK 17+（本工程开发环境使用 JDK 21）
- Android SDK 36（`compileSdk = 36`，`targetSdk = 36`）
- Gradle 9.8+（AGP 9.4.1，Kotlin 2.4.21）

### 步骤
```bash
git clone https://github.com/xqe-bkflda/weatheratlas.git
cd weatheratlas

# 创建 local.properties，指向你的 Android SDK
echo "sdk.dir=/path/to/android-sdk" > local.properties

# 构建 debug 包（产物在 app/build/outputs/apk/debug/app-debug.apk）
./gradlew assembleDebug
# 或直接调用本机 gradle：
gradle assembleDebug
```

> **打包提示**：本工程依赖图较大，请使用 `assembleDebug` 构建（多 dex 布局在部分国产 ROM 上冷启动更稳）；`assembleRelease` 未开启混淆且合并 dex 后体积与加载表现较差。签名使用本机 `~/.android/debug.keystore` 即可覆盖安装测试包。

### 目录结构
```text
WeatherAtlas/
├── app/
│   └── src/main/
│       ├── assets/               # 2883 区县表、AREAID 映射、CMA 站号、边界 GeoJSON、HTML 导出模板
│       ├── res/                  # 天气图标、赞赏码等静态资源
│       └── java/com/weather/atlas/
│           ├── MainActivity.kt        # 主界面骨架、底部导航、后台初始化与雷达图层
│           ├── BackgroundRefresh.kt   # WorkManager 定时任务（预警/早晚/异常天气/媒体缓存）
│           ├── data/
│           │   ├── Models.kt          # 数据模型、数值有效性校验、天气分类与体感计算
│           │   └── Repo.kt            # 多源拉取、解析、合并、缓存、打分匹配与区县索引
│           └── ui/
│               ├── HomeScreen.kt      # 天气首页
│               ├── MapScreen.kt       # 全国地图（13 图层、时间轴、风场粒子、台风）
│               ├── RadarScreen.kt     # 全屏降水雷达
│               ├── Screens.kt         # 定位、天气图鉴、排行、设置与详情页
│               ├── PickerScreen.kt    # 省市区选择器
│               ├── WeatherVisuals.kt  # 环形仪表、分钟降水等可视化组件
│               ├── TempTrendChart.kt  # 温度趋势折线
│               ├── Downloads.kt       # 导出全页 HTML / 帧回放页 / 台风动态页
│               ├── PngExport.kt       # Canvas 精绘 PNG 导出
│               └── GaodeTiles.kt       # 高德瓦片下载与暗色滤镜
├── docs/
│   ├── demos/                   # 本 README 在线预览的 HTML（由 GitHub Pages 发布）
│   └── screenshots/             # 界面截图
├── exports/                     # HTML 模板说明与导出风格指南
└── tools/                       # 抓取/整理区县与站号辅助脚本
```

## 致谢与说明

- 风场流线可视化思路参考 [cambecc/earth](https://github.com/cambecc/earth)。
- 天气图标使用项目内置的 3D 风格图标资源；数据版权归各气象机构所有，本应用仅作聚合展示与学习交流。
- 作者：**xqe-bkflda** · 仓库：<https://github.com/xqe-bkflda/weatheratlas>
