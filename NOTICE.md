# NOTICE

星河 TV（Star River TV）是一个基于开源 TVBox / Android TV 播放器项目的定制分支。

## 上游与许可证

本项目基于以下开源项目：

- [CatVodTVOfficial/TVBoxOSC](https://github.com/CatVodTVOfficial/TVBoxOSC)
- [takagen99/Box](https://github.com/takagen99/Box)
- [10000ge10000/Summer-Tv](https://github.com/10000ge10000/Summer-Tv)（直接上游，本分支 fork 自其 v1.0.23）

上游采用 **GNU Affero General Public License v3.0 (AGPL-3.0)**，本项目为其衍生作品，同样以 AGPL-3.0 发布，完整协议文本见 `LICENSE`。项目内的第三方组件（IJKPlayer、QuickJS 封装、dkplayer、Media3 等）仍适用其各自的许可证，相关声明随源码一并保留，不得移除。上游项目的贡献与版权声明予以保留。

### 源码提供义务

依据 AGPL-3.0，任何获得本项目二进制分发包的接收者，均有权获取与该二进制对应的完整源码。分发方在提供 APK 时必须同时提供源码或有效的源码获取方式。

## 本分支相对上游的改动

### 品牌

- 应用名 Summer TV → **星河 TV / Star River TV**；`applicationId` `com.yiwan.tv` → `com.starriver.tv`
- 主色由夏日珊瑚橙 `#FF8A50` 改为星蓝 `#6C8CFF`（`st_accent`、`color_theme*`、标志矢量图同步）
- 重绘启动图标与 TV banner（`tools/brand/gen_art.py` 纯 Python 生成，无第三方依赖）
- 版本号重置为 1.0.0 / versionCode 1（与上游版本线不再对应）
- Gradle 根工程名 YiWanTV → StarRiverTV；产物名 `StarRiverTV-v<版本>-<变体>.apk`

> 内部样式名（`SummerTheme`、`TextAppearance.Summer.*`）与 Java 包名（`com.github.tvbox.osc`）保持上游原样，属于内部标识、不面向用户，改动它们只会放大回归面。这是有意为之。

### 内容源：全部清空

上游内置了完整的第三方内容源，本分支全部移除：

| 项目 | 上游行为 | 本分支 |
|---|---|---|
| 远程配置地址 | `App.java` 硬编码 `https://tv2.910501.xyz/api/tvbox/config?...`，每次启动强写回，用户无法更换 | 改为空字符串；首次启动进入空态，由用户自行填写 |
| 远程直播源 | 冷启动静默下载 `iptv-api` 仓库的 `user_result.m3u` 覆盖本机缓存（3 个镜像） | 删除全部代码与常量 |
| 内置点播站点 | `res/raw/default_config_fast.json` 含 32 个采集站接口、2 个解析接口、7 个 VIP flags | 清空为 `[]` |
| 打包直播源 | `user_result.m3u`(186 频道) / `verified_live_fallback.m3u`(69) / `live_curated.m3u`(3) | 三个文件全部删除 |
| 远程爬虫 jar | 配置内置 `drpy.jar` 地址 + 9 个候选镜像，运行时下载并执行 | 删除内置地址；仍支持**用户自己配置**里声明的 jar/js，风险由用户自行承担 |

原始地址清单已导出存档（不在本仓库内分发），便于后续自查。

### 恢复配置入口

上游移除了设置页并固定使用内置配置，因此本分支必须把入口加回来，否则 App 装上就是空壳：

- 「关于」页新增 **配置地址** 按钮，打开上游原有的 `ApiDialog`（配置地址 / 直播地址 / EPG 地址 / 代理 + 局域网推送二维码）
- 确认后整进程重启，让配置、直播列表、首页缓存全部按新配置重建
- `LiveRepository` 新增一个来源：用户填写的 `HawkConfig.LIVE_URL`

### 商业化层：整体移除

上游 `commercial/` 包实现了自研远程配置下发、广告位渲染与匿名统计上报（统计**默认开启**，向自建服务端上报设备标识与播放事件）。本分支：

- 删除 `CommercialConfigRepository`、`CommercialHttp`、`CommercialSecurity`（含证书钉扎）、`RemoteAdProvider`、`QueuedAnalyticsProvider`、`AdSlot`、`AdProvider`、`AnalyticsEvent`、`AnalyticsProvider`、`CommercialConfigEnvelope` 及对应的 3 个测试类
- `MonetizationManager` 保留为**空实现**：同名方法继续存在（让上游 15 处调用点编译通过），但不发任何网络请求、不采集任何数据、不渲染任何广告，`analyticsAllowed()` 恒为 `false`
- `strings.xml` 中的 `commercial_config_url` / `commercial_config_public_key` 清空
- 「关于」页移除匿名统计开关（通道已不存在，留开关只会误导）

### 更新检查

- `update_check_url` 清空；首页静默检查因此直接返回，不联网
- 「关于 → 检查更新」在无渠道时明确提示「本版本未配置更新渠道」，而不是走空地址后谎报「已是最新版本」

### 保留的能力

以下为播放器本身的工程能力，与内容源无关，全部保留：

- HLS 强证据去插播广告（`util/hls/PlaylistFilter` + `HlsAdRules`）
- 首片 SPS 真实画质解析（`util/media/PictureSizeParser` + `VideoQuality`）
- 探源预热与首片流共享（`util/StreamProbe` + `stream/WarmMediaCache`）
- 站点分级熔断与画质加权排序（`util/SiteQualityStore`）
- 多季隔离与年番集数匹配（`util/EpisodeMatcher`）
- 直播分组归一、换台、回看（`live/*`）
- 条件触发公共 DoH（检测 `198.18.0.0/15` FakeIP 时）
- 豆瓣公开接口的首页精选（仅在配置提供内容后触发）

## 隐私

本分支不含广告位、不含统计通道、不含远程商业配置。除用户自己配置的第三方接口与豆瓣公开接口外，应用不发起其他网络请求；本机数据（配置、历史、收藏、缓存、播放质量统计、崩溃日志）均只保存在本机。

## 定位与责任

本项目仅提供播放器、播放控制和配置管理能力，**不内置任何影视内容源**，也不提供内容的生产、存储、上传、转码或分发。用户自行填写的配置、直播地址与站点接口均指向第三方服务，本项目不运营、不控制、不背书，亦不对其内容与合法性作任何保证。

使用者应自行确认所用配置与内容源的合法性，并自行承担相应责任。

## 上游安全历史（保留备查）

上游 v1.0.15 / v1.0.16 的 `res/raw/default_live.m3u` 内含第三方付费 IPTV 订阅的鉴权凭据并随签名 APK 分发，v1.0.17 已删除并加入升级期清理。本分支不含该文件；`App.purgeRevokedLiveCache()` 与 `REVOKED_LIVE_HOST` 清理逻辑作为安全网保留。
