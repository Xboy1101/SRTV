# 星河 TV / Star River TV

面向 Android TV / 电视盒子的播放器，fork 自开源 TVBox 项目（AGPL-3.0）。

**本版本不内置任何内容源** —— 没有点播站点接口、没有解析接口、没有直播源地址、没有远程爬虫 jar、没有广告、没有统计。你需要在应用里填入自己的配置地址，内容完全由你自己决定。

## 能力

- 电视端界面，遥控器友好；深色大屏视觉体系
- 点播、直播、收藏、历史记录
- 搜索结果与线路按本机播放记录排序，支持「仅看可播」智能筛选、单击海报无感优选直达、播放失败自动换线路 / 换同名站点
- HLS 强证据去插播广告：靠 `CUE-OUT/CUE-IN`、注入标记、广告路径前缀、时长指纹等多重证据切除插播广告，并带 15% / 90s 双重熔断上限防误删
- 首片 SPS 真实画质解析：直接解 H.264/HEVC 的 SPS 拿真实分辨率，识破虚标高清的枪版源
- 探源预热 + 首片流共享：探完直接喂给播放器，零重复拉流，压低起播耗时
- 站点分级熔断与画质加权排序，本机统计、不上传

## 配置

首次启动是空态。点首页左上角的品牌标志进入「关于」，点 **配置地址**：

| 字段 | 说明 |
|---|---|
| 配置地址 | 必填。TVBox 格式的配置 JSON 地址（`http(s)://…` 或 `clan://…`） |
| 直播地址 | 选填。M3U 订阅地址；配置里已带直播源时可不填 |
| EPG 地址 | 选填。XMLTV 节目单地址 |
| 代理 | 选填 |

确认后应用会重启并加载新配置。配置只保存在本机，不会上传。

## 隐私

- 不接入任何第三方广告、统计、支付、推送 SDK，不申请 Advertising ID 权限
- 不含广告位、不含匿名统计、不含远程商业配置（上游加入的商业化层已整体移除）
- 除你配置的第三方接口与豆瓣公开接口外，应用不发起其他网络请求
- 配置、历史、收藏、缓存、播放质量统计、崩溃日志全部只在本机

## 构建

需要 JDK 17、Android SDK（`compileSdk 34`、`build-tools 34.0.0` 与 `30.0.3`）。

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
export GRADLE_USER_HOME=/path/to/gradle-home

# 首次构建
./gradlew :app:assembleUniversalGenericNormalDebug
# 之后可离线
./gradlew :app:assembleUniversalGenericNormalDebug --offline
```

产物：`app/build/outputs/apk/universalGenericNormal/debug/StarRiverTV-v<版本>-debug-*.apk`

### 测试

```bash
./gradlew :app:testUniversalGenericNormalDebugUnitTest
```

118 个用例。其中 `AboutActivityRuntimeTest` 用 **Robolectric** 在 JVM 里真正跑一遍关于页与配置弹窗（本机无设备、SDK 也没有 emulator，这是唯一的运行时验证手段）。

注意两点：

- Robolectric 首次运行会从 Maven 下载 `android-all` 运行时 jar（约 100MB），**需要网络**；之后可离线。
- 测试 JVM 的 `user.home` 已在 `app/build.gradle` 的 `testOptions` 里固定到 `app/build/robolectric-home`，因为容器/CI 里 `HOME` 常常不可写，Robolectric 默认写 `~/.m2` 会失败。

### 构建变体

三个维度：`abi × brand × mode`

- `abi`：`armeabi`（armeabi-v7a）/ `arm64`（arm64-v8a）/ `universal`（双架构，推荐）
- `brand`：`generic` / `hisense`（海信电视专用包名）
- `mode`：`normal`（Java 爬虫）/ `python`（含 Chaquo Python 爬虫，体积大很多）

日常出包用 `assembleUniversalGenericNormalDebug`。

### 踩坑备忘

- **仓库里的 `gradlew` 是 CRLF 换行**，Linux 下会报 `/usr/bin/env: 'sh\r'`。先 `sed -i 's/\r$//' gradlew` 并 `chmod +x`。
- **`pyramid` 模块声明了 `buildToolsVersion '30.0.3'`**，即使只构建 `normal` 变体，Gradle 配置阶段也会要求该版本，需先 `sdkmanager --install "build-tools;30.0.3"`。
- 首次构建需要接受 SDK 许可：`yes | sdkmanager --licenses`。
- AGP 7.4.2 官方只测到 `compileSdk 33`，本工程用 34；`gradle.properties` 已加 `android.suppressUnsupportedCompileSdk=34` 抑制警告。
- 依赖里有 jitpack 的 `nextlib-media3ext`（约 10MB），网络不稳时会报 `Premature end of Content-Length`，重试即可。

### 签名

release 构建需要 `YIWANTV_RELEASE_STORE_FILE` / `_STORE_PASSWORD` / `_KEY_ALIAS` / `_KEY_PASSWORD`（属性名沿用上游，未改名以免牵动 CI）。未配置时 release 构建会**直接失败**，不会产出未签名包 —— 这是上游有意加的闸门：用临时签名补签会导致已分发用户无法覆盖升级。

## 品牌资源

图标与 banner 由 `tools/brand/gen_art.py` 生成（纯 Python，无 Pillow 依赖，2 倍超采样抗锯齿）：

```bash
python3 tools/brand/gen_art.py tools/brand/out
# banner 文字由 ffmpeg drawtext 叠加
ffmpeg -y -i tools/brand/out/banner_bg.png -vf "drawtext=fontfile=<字体路径>:text='星河 TV':..." \
       -frames:v 1 tools/brand/out/app_banner.png
```

## 开源

本项目基于 [CatVodTVOfficial/TVBoxOSC](https://github.com/CatVodTVOfficial/TVBoxOSC)、[takagen99/Box](https://github.com/takagen99/Box) 与 [10000ge10000/Summer-Tv](https://github.com/10000ge10000/Summer-Tv)，以 **AGPL-3.0** 发布。

**获得本安装包的接收者有权获取对应的完整源码。** 详见 `LICENSE` 与 `NOTICE.md`（含本分支相对上游的完整改动清单）。

## 免责

本项目仅提供播放器、播放控制和配置管理能力，不提供影视内容的生产、存储、上传、转码或分发服务。你自行填写的配置与地址均指向第三方服务，本项目不运营、不控制、不背书。请自行确认所用内容源的合法性，并自行承担相应责任。
