# YONOTV 工程交接说明

> 给接管方（Codex / 其他 AI 或开发者）看的完整上下文。读完这份文件就能知道这是什么、做过什么、还差什么、怎么编。

---

## 1. 这个 App 是什么

**YONOTV** 是一个 Android TV / 电视盒子端的影视聚合播放器。用户是个人自用，装在小 米电视（MiTV-MFTR0，Android 14，纯 armeabi-v7a）上。

核心能力：

- 首页展示影视海报墙（数据来自网络采集接口，非本地片库）
- 点海报进详情页，选线路、选集，用 Media3 ExoPlayer 播放 m3u8
- 电视直播（TVBox 文本源 / M3U 源）+ 平台直播（斗鱼、虎牙、B 站、抖音、快手）
- 搜索（多源并行、拼音首字母联想）
- 观看历史、继续观看、跳过片头、倍速、画面比例
- OTA 应用内更新（GitHub Releases + 国内镜像测速）

> ⚠️ 本工程**不内置任何影视内容**，只提供客户端能力，内容是运行时从第三方采集接口拉取的。接口合法性由使用者自行负责。

---

## 2. 工程来源与沿革（重要）

这不是从零写的项目，是一条明确的演进链，接管方必须知道：

1. **最初**：用户要求自研一个 TV 影视 App，我在另一套工程（AVBox / TVBoxOSC 分支）上改，UI 一直不达标，焦点乱跳，用户否决。
2. **中间**：试过 FongMi/TV 源码，**无法独立编译**（仓库故意缺 `lib-mpvplayer-release.aar`、`lib-decoder-ffmpeg-release.aar`，资源链接也缺），已放弃。
3. **最终**：选定开源项目 **`ZxxXinI/tvbox`**（GitHub，312 star，Kotlin + Compose + Media3），完整可编译，在它基础上做品牌化 + 功能增强。**当前工程就是这个项目的 fork + 我的改动。**

上游项目地址：`https://github.com/ZxxXinI/tvbox`

---

## 3. 当前状态：已完成 / 未完成

### 已完成（均已在真机验证或编译验证）

| 项 | 状态 | 说明 |
|---|---|---|
| 品牌化 | ✅ | 应用名 YONOTV，包名 `com.yunuo.tv`，界面所有 "TVBox" 字样已替换 |
| 新 LOGO | ✅ | 金色 Y + 播放三角，程序化绘制，5 个密度位图 + 320×180 TV banner |
| 默认主题 | ✅ | 改为「影院主题」：左侧竖栏导航 + Hero 推荐（TV 上纵向操作最稳） |
| 配色 | ✅ | 暖金 `#FFC24B` + 深黑 `#0A0A0C` 极简风 |
| 拼音首字母搜索 | ✅ | 输入 `ll` 联想出「流浪地球」，内置 6763 汉字首字母表，选中即搜 |
| 多镜像 OTA | ✅ | GitHub 直连 / jsdelivr / gh-proxy / ghproxy.net，下载前测速选最快 |
| 移除「关于」模块 | ✅ | 原 QQ 群、开源项目链接已删除 |
| AI 找片输入框清空 | ✅ | 离开页面自动清空关键词 |
| 返回键双击退出 | ✅ | 非首页先回首页；首页第一次提示、2 秒内再按才退出 |
| 包体优化 | ✅ | 38MB → 5.2MB（开启 R8 + shrinkResources） |

### 未完成 / 已知问题

| 项 | 状态 | 说明 |
|---|---|---|
| 桌面图标仍显示旧图 | ⚠️ 待用户确认 | 已改为纯位图并去掉 adaptive 包装，若仍不生效是电视桌面缓存，需重启或清缓存 |
| 拼音联想覆盖度 | ⚠️ 有限 | 内置约 200 个常见片名 + 运行时累积。想要全量需要接完整拼音词库或片名库 |
| 搜索结果排序 | 未做 | 目前多源结果按返回顺序合并去重，没有相关性排序 |
| 播放器 UI | 未重做 | 仍是上游原样（Media3 自定义控制层），用户未提出明确不满 |
| 详情页 | 未重做 | 仍是上游原样 |
| 自动化测试 | 无 | 没有任何单测/UI 测试 |
| CI/CD | 无 | 目前靠本地 `gradlew assembleRelease` 手动出包 |

---

## 4. 用户的需求脉络（为什么会变成现在这样）

用户的原始诉求和反复强调的点，接管方需要知道，否则容易做反：

**UI 方面（最重要，用户因此否决过两套方案）**

- 原 AVBox 版本的顶部横向导航条，遥控器按右键**点不到「直播」**，连按会跳过。根因是 tab 之间 44dp 的间距落在了 clickable 区域之外，焦点矩形只覆盖文字。
- 首页按【下】键本意是进影视内容区，却**直接跳到「记录」tab**。根因是屏幕上同时存在两套导航（顶部一行 + 底部一条），底部那条位于内容下方，方向键按几何距离就近落上去了。
- 结论：**电视端不要底部导航，不要 Pager 叠层，屏幕上可聚焦元素越少越好**。当前采用的「左侧竖栏 + 内容区」是用户认可的形态。

**功能方面**

- 要直播、要弹幕且可关
- 要一键更新且不丢源，要国内镜像兜底
- 内置订阅源可自由切换，且要**自动测速**选最快的源
- 搜索要支持拼音首字母联想（像其他影视 App 那样）
- 返回键不能一按就退出

**其他约束**

- 只做电视版，包体尽量小
- 配音/字幕/UI 文案全部中文
- 用户极不耐烦，要直接结果，不要过程汇报

---

## 5. 第三方依赖清单

全部为公开 Maven 依赖，无私有仓库、无本地 aar、无 native .so（APK 里的 native-code 来自这些库自带的 v7a/arm64 兼容版本）。

| 库 | 版本 | 用途 |
|---|---|---|
| AGP | 9.2.0 | 构建插件 |
| Gradle | 9.4.1（wrapper 已含） | 构建工具 |
| Kotlin | 2.4.0 | 语言 |
| JDK | 21 | 编译环境 |
| androidx.compose BOM | 2026.05.01 | UI 框架 |
| androidx.activity-compose | 1.13.0 | Activity + Compose |
| androidx.core | 1.18.0 | 基础 |
| androidx.lifecycle | 2.10.0 | ViewModel / runtime-compose |
| androidx.media3 | 1.10.1 | ExoPlayer + HLS + UI |
| androidx.tv foundation / material | 1.0.0 / 1.1.0 | TV 组件 |
| io.coil-kt:coil-compose | 2.7.0 | 图片加载 |
| kotlinx-coroutines-android | 1.11.0 | 协程 |
| kotlinx-serialization-json | 1.11.0 | JSON |
| okhttp | 5.3.2 | 网络 |
| retrofit + kotlinx-serialization converter | 3.0.0 | HTTP 客户端 |
| zxing:core | 3.5.3 | 二维码（手机扫码输入） |
| junit | 4.13.2 | 测试 |

> 注：拼音功能**没有**用第三方库。原本想接 `tinypinyin`，但 mavenCentral 拉不到，改为离线生成 `HanziInitials.kt`（6763 汉字首字母对照表，内置常量）。

---

## 6. 构建配置

| 项 | 值 |
|---|---|
| applicationId | `com.yunuo.tv`（**注意：namespace 仍是 `com.tvbox.app`，这是故意的，避免改动全部 import**） |
| app 名称 | `YONOTV`（`res/values/strings.xml` 的 `app_name`） |
| versionCode | 24 |
| versionName | 1.3.0 |
| minSdk | 28 |
| targetSdk | 36 |
| compileSdk | 36 |
| ABI | 自适应（含 armeabi-v7a） |
| R8 / minify | release 开启，shrinkResources 开启 |
| 语言 | Kotlin + Jetpack Compose |

### 编译方式

```bash
# 环境
export JAVA_HOME=<jdk21>
export ANDROID_HOME=<android-sdk>
# 需要 platforms;android-36

# 出 debug 包（无需签名配置）
./gradlew assembleDebug

# 出 release 包（需要先配签名，见下）
./gradlew assembleRelease
```

### 签名

`app/build.gradle.kts` 从 `local.properties` 读四个键：

```properties
sdk.dir=<你的SDK路径>
TVBOX_RELEASE_STORE_FILE=<keystore相对路径>
TVBOX_RELEASE_STORE_PASSWORD=<你的密码>
TVBOX_RELEASE_KEY_ALIAS=<你的别名>
TVBOX_RELEASE_KEY_PASSWORD=<你的密码>
```

**本仓库不含 keystore，也不含密码**（安全考虑，已从打包中剔除 `local.properties`）。缺失时 release 会用 debug 签名或不签名。

> 若要覆盖安装已有版本，必须使用**与已装 APK 相同的签名**，否则会安装失败或数据丢失。当前线上版本签名证书 SHA-256 前缀为 `56e2711f8eaa...`。

---

## 7. 接口与密钥

### 影视采集接口

- 无固定单一接口。App 内置 22 个来源、23 个 API 地址（清单见仓库根目录 `影视线路地址整理.md`，含每个源的状态标注）。
- 首次启动会**自动测速选源**，用户也可在「设置 → 视频接口 → 首页数据源」手动切换。
- 支持用户扫码添加自定义 MacCms 接口。

### 平台直播

- 斗鱼 / 虎牙 / B 站 / 抖音 / 快手，通过 `PLATFORM_LIVE_SERVICE_URL` 配置的后端服务取流。
- 该字段由 `gradle.properties` 或 `local.properties` 的 `TVBOX_PLATFORM_LIVE_SERVICE_URL` 注入，编译期写入 BuildConfig。
- **默认值为空**。若需平台直播功能，需自建服务端，部署说明见 `platform_live_server/DEPLOYMENT.md`。

### AI 找片（大模型）

- 不在代码里硬编码任何 Key。
- 用户在 App 内「设置 → 大模型」里扫码配置：服务商、模型名、API Key，存在本机 SharedPreferences。
- 支持自定义 API Base URL（OpenAI 兼容格式）。

### OTA 更新

- 清单地址（多镜像，见 `UpdateMirrors.kt`）：
  - `https://raw.githubusercontent.com/shileyuan2/yunuo-tv-app/main/update.json`
  - `https://cdn.jsdelivr.net/gh/shileyuan2/yunuo-tv-app@main/update.json`
  - `https://gh-proxy.com/https://raw.githubusercontent.com/...`
  - `https://ghproxy.net/https://raw.githubusercontent.com/...`
- Release 资产名固定为 `yunotv.apk`。
- 更换仓库时，只需改 `UpdateMirrors.kt` 里的 `OWNER` / `REPO`。

---

## 8. 我（豆包）在这个工程里做过的改动

列出改动点，方便你 review 或回退：

**新增文件**

- `app/src/main/java/com/tvbox/app/data/UpdateMirrors.kt` —— 多镜像调度：清单顺序探测 + APK 首字节测速
- `app/src/main/java/com/tvbox/app/domain/PinyinIndex.kt` —— 拼音首字母索引与联想
- `app/src/main/java/com/tvbox/app/domain/HanziInitials.kt` —— 6763 汉字首字母对照表（离线生成）
- `update.json` —— OTA 清单
- `yono_logo_1024.png` / 各密度 mipmap / `app_banner_yono.png` —— 品牌资源

**修改文件**

| 文件 | 改动 |
|---|---|
| `app/build.gradle.kts` | applicationId → com.yunuo.tv；versionCode 24 / versionName 1.3.0 |
| `res/values/strings.xml` | app_name → YONOTV |
| `res/values/colors.xml` | launcher_background → #0A0A0C |
| `AndroidManifest.xml` | banner → @drawable/app_banner_yono |
| `domain/AppSettings.kt` | 默认 theme → TvTheme.Cinema |
| `data/AppSettingsRepository.kt` | 默认读 Cinema |
| `ui/theme/Theme.kt` | CinemaTokens 改为暖金暗黑配色 |
| `ui/DefaultHome.kt` | 左上角 "TVBox" → "YONOTV" |
| `ui/PlatformLiveBrowserScreen.kt` | 同上 |
| `ui/SettingsScreen.kt` | "使用 TVBox 默认源" → YONOTV；删除「关于」模块；检查更新行去掉 enabled=false（焦点 bug） |
| `ui/SearchScreen.kt` | 接入拼音联想条 + 候选 Chip |
| `ui/AiRecommendScreen.kt` | 离开页面清空输入框 |
| `ui/TvBoxViewModel.kt` | 新增 clearAiQuery() |
| `MainActivity.kt` | BackHandler 改为双击退出逻辑 |
| `data/UpdateApkExporter.kt` | 导出目录 TVBox → YONOTV |
| `res/mipmap-*` | 替换为新的位图图标（已删除 mipmap-anydpi-v26） |

---

## 9. 代码结构速览

```
app/src/main/java/com/tvbox/app/
├── MainActivity.kt          # 入口，Compose 挂载，返回键逻辑，OTA 安装
├── data/                    # 网络、存储、仓库层（含 AppUpdateRepository、UpdateMirrors）
├── domain/                  # 数据模型、设置、拼音索引
├── player/                  # 播放器封装
└── ui/
    ├── TvBoxApp.kt          # 主界面骨架 + 路由（TvScreen 枚举）
    ├── DefaultHome.kt       # 默认主题首页（顶部）
    ├── components/          # 通用组件（PosterCard、AppHeader、Focus 修饰符等）
    ├── theme/               # 色板与 Typography
    ├── SearchScreen.kt / DetailScreen.kt / PlayerScreen.kt
    ├── LiveScreen.kt / PlatformLiveScreen.kt
    └── SettingsScreen.kt
```

关键状态集中在 `TvBoxViewModel`：`state: StateFlow<TvBoxUiState>`，`screen: TvScreen` 控制路由。

---

## 10. 给接管方的建议（如果要继续做）

1. **改 UI 前先读 `ui/theme/Theme.kt` 的 `CinemaTokens`**，所有颜色都从这里走，不要散落硬编码。
2. **动焦点务必在真机上验**。Compose 在 TV 上的焦点是按几何距离动态算的，`enabled = false` 会直接让元素失去焦点（已踩过坑，见第 4 节）。
3. **不要加底部导航栏**。用户已明确否决。
4. **打包给用户前一定验签**，并确认 versionCode 递增，否则覆盖安装失败。
5. **包体敏感**。用户明确要求小，任何新增依赖先看体积。
6. 输出给用户的 APK 建议命名 `YONOTV_vX.Y.Z.apk`，同时更新 `update.json` 并发布 GitHub Release（资产名 `yunotv.apk`）。

---

*文档生成于 2026-12-01，对应版本 v1.3.0（versionCode 24）。*
