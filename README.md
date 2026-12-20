# 星河 TV / Star River TV

面向 Android TV / 电视盒子的播放器，fork 自开源 TVBox 项目（AGPL-3.0）。

**本版本不内置点播内容源** —— 没有点播站点接口、没有解析接口、没有远程爬虫 jar、没有广告、没有统计。点播需在应用里填入自己的配置地址。例外：直播内置央视及部分卫视频道，由本机回环网关（127.0.0.1）向央视频相关接口取流后供播放器播放，不依赖配置里的直播源。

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
- 除你配置的第三方接口、豆瓣公开接口，以及内置央视/卫视直播向央视频接口与 CDN 的取流请求外，应用不发起其他网络请求
- 配置、历史、收藏、缓存、播放质量统计、崩溃日志全部只在本机

## 构建

需要 JDK 17、Android SDK（`compileSdk 36`、`build-tools 34.0.0` 与 `30.0.3`）。当前 Wrapper 为 Gradle 8.7，Android Gradle Plugin 为 8.6.1。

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

168 个用例（32 个测试文件）。其中 `AboutActivityRuntimeTest` 用 **Robolectric** 在 JVM 里真正跑一遍关于页与配置弹窗（本机无设备、SDK 也没有 emulator，这是唯一的运行时验证手段）。

更新下载器支持 `update.json` 的 `mirrors` 完整 HTTPS 地址列表，可配置 Gitee Release 或对象存储/CDN；具体格式与 Range 回源建议见 `docs/CHINA_DOWNLOAD_ACCELERATION.md`。

注意：

- Robolectric 首次运行会从 Maven 下载 `android-all` 运行时 jar（约 100MB），**需要网络**；之后可离线。
- 测试 JVM 的 `user.home` 已在 `app/build.gradle` 的 `testOptions` 里固定到 `app/build/robolectric-home`，因为容器/CI 里 `HOME` 常常不可写，Robolectric 默认写 `~/.m2` 会失败。
- **工具链兼容提示**：AGP 8.6 官方最高支持 API 35，本工程目前使用 `compileSdk 36`；`android.suppressUnsupportedCompileSdk=36` 只隐藏提示，不会补上官方兼容性。API 36 的官方最低 AGP 为 8.9.1（Gradle 8.11.1），但当前 Chaquopy 12.0.1 较老，升级 AGP/Chaquopy 会牵涉 Python 运行时和最低系统版本，需单独做完整构建与真机回归，不能只改一个版本号。

### 构建变体

三个维度：`abi × brand × mode`

- `abi`：`armeabi`（armeabi-v7a）/ `arm64`（arm64-v8a）/ `universal`（双架构，推荐）
- `brand`：`generic` / `hisense`（海信电视专用包名）
- `mode`：`normal`（Java 爬虫）/ `python`（含 Chaquo Python 爬虫，体积大很多）

日常出包用 `assembleUniversalGenericNormalDebug`。

### 踩坑备忘

- **首次构建需下载 Gradle Wrapper 发行版**：当前 Wrapper 配置为 Gradle 8.7，需确保 `gradle-wrapper.properties` 中配置的发行版镜像可访问；镜像 DNS/网络不可达时，Wrapper 会在下载阶段失败。
- **`pyramid` 模块声明了 `buildToolsVersion '30.0.3'`**，即使只构建 `normal` 变体，Gradle 配置阶段也会要求该版本，需先 `sdkmanager --install "build-tools;30.0.3"`。
- 首次构建需要接受 SDK 许可：`yes | sdkmanager --licenses`。
- 当前构建链为 AGP 8.6.1 + Gradle 8.7，项目使用 `compileSdk 36`；AGP 8.6 官方支持上限为 API 35，详见上方工具链兼容提示。
- 项目配置了 JitPack 仓库供部分 `com.github.*` 依赖使用；JitPack 网络不稳定时可能出现依赖下载中断，确认网络后重试即可。`nextlib-media3ext` 当前从 Maven Central 坐标 `io.github.anilbeesetti` 获取。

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
