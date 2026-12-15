# 变更记录

本文件顶部是本分支（星河 TV）的变更；下方「上游历史」保留 Summer TV v1.0.17 – v1.0.24 的原始记录，供追溯。

## v2.3.20（自动换源遮罩残留 + 候选详情请求竞态修复）

来源：审核包 `v2.3.17-failover-state-guarded`，仅取其中 `PlayFragment` 的换源状态机修复，
合到 v2.3.19 底座上（VLC 外置播放器、Exo 首帧/SOCKS/渐进式回退、IJK 头清理等改动原样保留）。

- **起播成功立即清理遮罩**：`onFirstFrame()` 在确认 `STATE_PLAYING` 后 `hideTip()`，并取消当前候选详情
  timeout、使在途候选请求代际失效，终止自动失败链；剩余候选保留，仍可手动换源。
- **候选详情请求带代际号**：`getDetail(sourceKey, id, serial)` 的响应与 `MSG_SITE_TIMEOUT`
  都绑定请求序号，旧候选迟到的详情或超时不再推进当前候选状态机。
- **换集/重播/新起播**清理旧候选请求，排队到主线程的旧提示按 `playbackSessionSerial` 丢弃。
- **失败提示最终保护**：显示「线路和候选站点都无法播放」前再次检查是否已在播放；
  已在播放则只清理提示，不显示失败文案。
- **提示 View 生命周期保护**：`setTip()` / `hideTip()` 到主线程后重新检查 Fragment 与 View，
  避免视图销毁后的异步 UI 更新。
- **活动播放判定**：新增 `isCurrentPlaybackActive()`，结合 `STATE_PLAYING`、`isPlaying()`
  与播放位置推进（2.5 秒窗口兜底）判断；`STATE_ERROR/IDLE/PREPARING/COMPLETED/START_ABORT`
  立即清除历史进度证据并判为不活跃，避免首帧后短时间内的真实故障被当成仍在播放而吞掉自动恢复。
  旧播放器/解析回调的迟到失败不再触发重试、换线或消耗候选站点。
- **手动换源保护**：用户手动换源期间保留当前画面，起播看门狗与旧流的黑屏检测不抢占该请求；
  手动候选全部失败按画面是否仍在播给出对应提示（在播才提示「保留当前画面」），不盖全屏失败遮罩。
- **提示时序**：新增 `tipSerial`，`hideTip()` 自增后使此前排队中的 `setTip/setFailoverTip` 失效，
  避免后台线程的提示在隐藏之后才落到界面。

本地检查：`compileUniversalGenericNormalReleaseJavaWithJavac` 编译通过，单元测试通过。

## v2.3.19（播放器专项：VLC 外置播放器 + Exo 首帧/代理/渐进式回退 + IJK 头清理）

来源：审核包 `v2.3.17-player-audit-fixed`（基于 v2.3.17 快照），本版合到 v2.3.18 底座上；
v2.3.18 的搜索有界池、更新下载多镜像/Range、发布脚本加固等改动原样保留。

### 外部播放器

- 新增 **VLC 外部播放器**（播放器菜单第 13 项）：Manifest 声明 `org.videolan.vlc` 可见性；
  仅对**不需要自定义 HTTP 头**的片源启用（VLC 的 ACTION_VIEW 无法稳定携带 Referer），
  支持 http/https/rtsp/rtmp/rtmps/rtp/udp/ftp/sftp/smb/file/content 等 scheme。
- 外部播放器未安装、启动失败或片源需要自定义头时，**改回用户上次选择的内置播放器**并提示，
  不再让 10+ 类型落入系统播放器兜底。

### Exo

- **首帧通知**：`STATE_READY` 不再直接当成起播完成；有视频轨时等 `onRenderedFirstFrame`
  才发 `MEDIA_INFO_RENDERING_START`，音频-only 资源才在 READY 通知。黑屏/起播看门狗保留。
- **SOCKS 代理**：支持多端点（逗号/分号/中文逗号/空白分隔，兼容 `socks5://` 与 `[IPv6]:port`），
  坏条目跳过并继续尝试后续代理；代理按本次播放请求独立传入 MediaSource，
  详情页预览与全屏播放互不污染；地址保持**未解析**（连接时才做 DNS），不在播放回调线程阻塞。
- 无扩展名 / 错误 MIME 的**渐进式解析回退单独计数**，不消耗 SOCKS 代理重试次数。

### IJK

- 自定义请求头：`User-Agent` 大小写无关识别且只设置一次；过滤空名、含冒号/换行的非法头名，
  值中的换行归一为空格；完整 headers **一次性**设置（原实现循环里反复覆盖同一选项）。
- release 时同时清 timedText / nativeInvoke 监听，释放线程命名。

### 兼容判定

- 容器/清单解析错误（Media3 3001–3004）不再判为解码兼容错误，避免 3003 被提前分流到内核降级；
  新增 7000–7099 视频帧处理错误为兼容错误信号。

### 打包

- 审核包把 `模板.js` 转义成 `#U6a21#U677f.js`，本版继续使用 `模板.js`（内容一致），不采纳转义文件名。

测试 140 → 141 用例（29 个测试类）。真机仍需回归：VLC 外置播放、4K HEVC/HDR/DV、音轨字幕、
线路切换、详情页预览与全屏同时播放。

## v2.3.18（播放器/搜索/更新下载三项复核 + 国内下载双源）

审核报告：`docs/REVIEW-20261214-player-search-download.md`，加速方案：`docs/CHINA_DOWNLOAD_ACCELERATION.md`。
审核方未跑 Gradle（无 SDK/网络），构建与单元测试由发版方补齐。

### 应用更新下载（主要变化）

- **多变体镜像**：`update.json` 支持每个构建变体各自的 `mirrors`（完整 HTTPS URL）。选中变体后只用该变体的镜像，
  **多变体清单缺当前 flavor 时直接不更新**，不再退回顶层（通常是标准版）APK —— 避免把标准版装到 Python 版上。
- **下载源顺序**：主 URL → 清单里的自有镜像（Gitee/CDN）→ GitHub 公共代理。Gitee/OSS 地址不会被拼上 GitHub 代理前缀。
- **Range 断点续传**：只有收到正确 `206` + 匹配的 `Content-Range` 才续写；服务器正常返回 `200` 时覆盖临时文件从头下；
  `416` 或范围不匹配时清理 `.part` 并整包重试一次。网络中断保留 `.part`，换镜像继续续传。
- 下载完成重新计算整包 SHA-256，匹配后才交系统安装器；保留 256 MiB 体积上限。
- 进度弹窗新增**实时速度与剩余时间**。
- 清单校验收紧为 HTTPS-only（`UpdateInfo.isValid()` 要求 `apkUrl` 是 HTTPS 且 SHA-256 为 64 位十六进制）。

### 播放器

- **IJK 自定义请求头**：原实现循环里重复设置累积 headers，`User-Agent` 只认精确大小写。改为大小写无关提取、
  清理非法头名与换行、一次性设置完整 headers。
- **Exo SOCKS 代理**：新增 `SocksProxyAddress` 解析器（校验端口、支持 `[IPv6]:port`、拒绝空白与非法值），
  畸形代理配置只跳过该条并继续尝试后面的代理，不再中断整条回退链；使用未解析地址对象，避免在错误回调线程做 DNS。

### 搜索

- type-3（第三方 JS）搜索从无界缓存线程池改为**固定 8 线程 + 48 队列的有界池**，队列满快速失败并补发完成事件，
  慢爬虫不再让盒子线程数无限增长。
- type-3 等待上限调到 10 秒，为页面 12 秒截止留出收尾时间；超时/中断时取消 Future 并恢复中断标记。
- 线程池满、站点任务异常、快搜任务被拒时统一发搜索完成事件，避免计数不归零卡在加载态。

### 发布与下载渠道

- `release.sh`：上传后 `chown/chmod` 只作用于本次两个 APK（原来对目录通配符操作）；远端脚本路径与下载页路径做引号处理；
  配置 Gitee 主源时**先校验同 tag 同名附件可访问**，否则不允许推送指向死链的清单。
- 新增 `GITEE_RELEASE_BASE_URL`（本机 `deploy.env`，不入库）：设为主源后清单里 Gitee 为主、GitHub 为备，两者同一 SHA-256。
- 保留发版后**代码镜像到 Gitee**（`main` + tags），失败只告警。

测试 128 → 140 用例（29 个测试类）。真机仍需回归：IJK/Exo 芯片解码、4K HEVC/HDR/DV、音轨字幕、线路切换、搜索页卡死恢复。

## 优化轮（2026-12-13，版本号未动 2.3.17/53）

只做安全、可论证的优化，不改用户可见行为。**代码级改动，未真机验证。**详细报告见审计记录。

更新/下载链路收尾：
- **.part 跨进程续传**：`cleanupOldApks` 原先连当前版本的 `.part` 一起删，进程被杀/重启后重新下载只能从零下几十 MB；改为保留当前版本 `.part`，内容对不对由最终 SHA-256 校验兜底（拼坏走逐源纯净重下）。
- **sha 校验纵深**：清单 sha256 异常（长度非 64）时下载器原先会跳过校验直接把包交给安装器；改为下载前直接失败，尝试内也无条件校验。同版本缓存校验不过的旧包顺手删掉腾空间。
- **顶层字段 trim**：清单顶层 apkUrl/sha256 带空白时不再被误判无效（+1 单测）。
- 清单读取限量 1MB、读超时 60→20 秒（爬行源早点失败切渠道）；下载/校验缓冲 16KB→64KB；Gson 改静态单例。

启动与列表热路径：
- **UA 表内存缓存**：`UA.random()` 原先每张海报开一次 658K asset 读盘且不关流；改为首次整表读入内存（5406 条，格式实测），之后纯内存随机取。`ImgUtil.getUrl` 懒取 UA（自带 @User-Agent=/@Headers= 时不再白抽），后缀解析改 indexOf（不再 split 现场编译正则）。
- **EPG 后台预加载**：136K JSON 解析从 Application.onCreate 主线程移到后台线程，建好整表再发布；首页不依赖它。
- **启动缓存清理移后台**：递归删三个缓存目录不再堵主线程。
- 直播频道名清理正则预编译复用（每条频道多次 replaceAll 现场编译）；asset 文本（js/lib）读后缓存且补关流/短读；RegexUtils 缓存改并发安全且键含 flag（旧实现同正则不同 flag 会串）并加上限；主题选择只读一次 Hawk；DoH 列表防重复 init 翻倍。

内存与泄漏：
- UserFragment 静态 View/Adapter 字段在 onDestroy 判等置空，不再钉住已销毁的 View 层级；HomeActivity 引用处加空判；豆瓣详情缓存加上限 256。
- EXOmPlayer 字幕 listener 设新前先摘旧（同实例重试/重播时回调不再叠加）；BaseVideoView.initPlayer 防御性释放旧实例。
- 附带崩溃修复：libp2p.so 已被 packaging 排除，`App.getp2p()` 只 catch Exception，播磁力/荐片地址会因 UnsatisfiedLinkError 直接崩；改为 catch Throwable 并记不可用，走无 P2P 路径。

包体积清理（删 66 个文件，共 764,863 字节源文件）：
- 未用资源 30 个（含 app_bg.png 367KB、fragment_model.xml 81KB、advent_pro 字体 79KB，引用全量核查为零，含动态拼接排查）。
- minSdk 23 下被 -v21 版恒覆盖的 6 个 base 版资源。
- 死代码：BackupDialog/HomeIconDialog 两簇（含布局）、SpiderJS、TLSSocketFactory、urlhttp 死簇 8 文件 + 其唯一使用的 dec-0.1.2.jar（98KB）、acsbendi 整包、若干无引用小类。
- 播放器死代码 encodeSpaceChinese（唯一调用点早已注释）。

未动的大项（需决策/实测，见报告）：三套 FFmpeg 并存（lib-decoder-ffmpeg aar 约 2.85MB 进包）、universal 双 ABI 分发策略、无 import 依赖（conscrypt 可能在为老盒子 TLS 兜底，勿盲删）、大图转 WebP、resConfigs、minify/shrinkResources、配置/jar 解析移后台线程、搜索解析移 convertResponse。

## Gitee 下载镜像接入（2026-12-13，版本号未动 2.3.17/53）

移动网络直连 GitHub 下载慢，新增 Gitee 镜像仓库 xboy1101/starriver-tv（公开）作国内下载源。**代码级改动，未真机验证。**

- **APK 下载候选**：顺序改为 Gitee → GitHub 直连 → gh-proxy.com → ghfast.top，首选源记忆（只记下载速度达标的源）仍排最前。Gitee 源把上游 `releases/download/<tag>/<*.apk>` 地址改写为同 tag 同文件名的 Gitee 地址；清单等非 APK 地址不改写。慢速切换、Range 断点续传、SHA-256 校验、256MB 限流全部保留；Gitee 滞后/缺失时 404 立即切下一源。
- **清单渠道**：新增 Gitee raw update.json 作第三兜底（jsDelivr → GitHub Release → Gitee raw）。Gitee 清单靠发版脚本同步、可能滞后，放最后避免滞后清单挡住新版。
- **release.sh**：新增 Gitee 同步步（update.json 到镜像仓库 main + 同 tag Release + 两个 APK 附件），令牌只读环境变量 `GITEE_TOKEN`（须 projects 权限），没设或失败只警告不阻断 GitHub 主渠道。
- 镜像仓库当前只有 update.json 与 Release 附件（令牌无 keys scope，未做代码全量镜像）；发版仍走上游 starriver-tv，Gitee 只是下载镜像。

## 合并上游 v2.3.15–v2.3.17 + 更新链路复核（2026-12-13，版本号跟随上游 2.3.17/53）

上游已先后并入我们的 B1–B10（v2.3.15）与播放器 18 项（v2.3.16），v2.3.17 并入源码复核 8 项（IJK 配置容错、清单 SHA-256 十六进制校验、发布脚本 6 项安全加固）。本次把上游合并回 SRTV：**慢速切换（fff361d）上游没有，合并版完整保留**——官方 2.3.17 直连爬行不切源，移动网络下载慢；合并版宽限 4 秒 + 连续 2 个 6 秒窗口低于 100KB/s 且剩余 >2MB 主动切源、Range 断点续传、首选源只记下载快的源。镜像清单仍为直连/gh-proxy.com/ghfast.top，未改顺序、未加新源。冲突处理：UpdateDownloader/UpdateChecker 取 SRTV 版（慢速切换 + 首选源语义），IjkmPlayer 取上游 IJKOptionParser 版，ExoMediaPlayer 错误码常量取上游 `ERROR_CODE_DECODING_FORMAT_UNSUPPORTED`（上游已编译通过的写法），release.sh 取上游版。

复核新修两处（代码级，未真机验证）：

- **flavor 兜底选包**：清单只发布 universal 两变体时，arm64/armeabi 的 python 变体原先落到顶层 normal 包（更新完丢 Python 运行时），改为兜底 universal 同 mode 包；hisense 变体 applicationId 不同、没有对应资产时原先会下载通用包装成另一个应用，改为判无效不提示。+2 个回归测试。
- **release.sh 部署配置优先级**：注释声称环境变量优先于 deploy.env，但脚本无条件 source deploy.env 会覆盖环境变量；改为 source 前保存、source 后恢复环境变量原值（已用假 deploy.env 实测）。

实测：官方 v2.3.17 universal APK（43,515,017 字节）下载后 SHA-256 与清单一致（a7035a66…）。真机必验：移动网络更新下载切源时机与进度不回退、python 版更新后仍为 python 包、取消下载可停。

## 更新下载慢速切换（2026-12-12，基于 v2.3.14，版本号未动）

移动网络上直连 GitHub 不失败、只是爬（有数据 trickle，readTimeout 不触发），旧逻辑只在失败时切镜像，下载就一直耗在直连上。**以下均为代码级修复，未跑完整 Gradle 构建、未真机验证，需移动网络真机实测。**

- **慢速主动切换**：下载中监测吞吐，首字节后宽限 4 秒，每 6 秒一个测速窗口，连续 2 个窗口平均低于 100KB/s 且剩余超过 2MB，就主动掐掉切下一个源；切换时用 Range 断点续传（服务器不支持 Range 回 200 就用当前连接从头下），已下字节不丢。全部源都慢时按实测速度从快到慢再试一遍且不再因慢切换，用最快的源下完，不无限循环。
- **拼源校验兜底**：多源拼字节后 SHA-256 不符（有源给了坏字节）时，逐源纯净重下（不拼源），坏镜像拖不死整个下载。
- **镜像清单清理**：删除已连不上的 ghproxy.net，保留 gh-proxy.com、ghfast.top（2026-12-12 实测可用）；另测 7 个候选镜像（ghproxy.cc、gh-proxy.net、gh.ddlc.top、ghproxy.cfd、gh.imciel.com、github.moeyy.xyz、gh.api.99988866.xyz）均不可用，未加入。
- **首选源记忆修正**：清单检查连通不再记为首选（小文件直连能通不代表大文件直连不爬）；只有下载成功且平均速度达到 100KB/s 的源才记为首选，下次优先。

## v2.3.17（源码复核 8 项：发布链路安全加固 + IJK 配置容错）

审核报告：`docs/REVIEW-20261213.md`。以下为审核方结论，构建与测试由发版方补齐（见本节末）。

- **IJK 配置容错**：新增纯 Java `IJKOptionParser`。配置键格式异常、类别不是数字、名称为空、
  值为 null/空白时逐条跳过，不再让整个播放器初始化抛异常中断；空 `option` 原实现已有空值保护。
  新增 4 个回归测试。
- **更新清单校验**：`UpdateInfo.isValid()` 原来只查 SHA-256 长度是否为 64，含非十六进制字符的
  错误清单会被当成有效更新，直到下载才失败。现在要求恰好 64 个十六进制字符，新增回归测试。
- **发布脚本安全**（6 项）：
  1. `--skip-build` 支持任意参数位置（原来放第一个会被当成发布说明，照常触发构建）；
  2. 发布说明 Base64 编码后再进远端 shell，含单引号/换行不再破坏远程命令（原存在命令注入）；
  3. 发布说明写入下载页前做 HTML 转义（原来含标签可形成存储型脚本注入）；
  4. 发布前要求工作区干净 + 当前在 `main`，提交范围收窄为 `update.json`（原 `git add -A` 会把
     构建机上无关文件一起提交）；
  5. 恢复 SSH 主机指纹校验（`known_hosts`），不再用 `StrictHostKeyChecking=no` —— 上传链路可被中间人替换；
  6. 缺少 GitHub token 时直接失败（原来只跳过 Release 仍会推送清单，用户会看到指向不存在资产的更新）。
- **清理**：删除误入源码包的 `tools/brand/__pycache__`，`.gitignore` 增加 `__pycache__/`、`*.py[cod]`。
- **文档/配置**：`gradle.properties` 的 compileSdk 抑制值同步到 36（原 34，实际用 36）；
  README 更新 SDK/AGP/Gradle 与用例数，补充工具链兼容说明。未升级 AGP/Gradle/Chaquopy。

测试用例 123 → 128（+4 IJK、+1 更新清单）。真机仍需回归：4K HEVC HDR / 杜比视界、DTS 音轨、硬解降级链。

## v2.3.16（播放器专项：18 项修复，治 4K HEVC HDR / 杜比视界黑屏）

起因：电视盒子播 4K HEVC HDR / 杜比视界黑屏（手机能播），由此做播放器专项审计，共 18 个问题（黑屏 6、卡死 4、功能错 5、小问题 3）。

- 合入底座：审核包基于 **v2.3.14**，本版只取其中的播放器文件，合到 **v2.3.15** 上，v2.3.15 的 10 项更新链路修复（B1–B10）原样保留，未被回退。
- 边界：盒子无杜比视界授权、硬解不支持 Main10 属硬件限制，代码补不了。
- 审核方未跑完整 Gradle 构建、未真机验证；构建与单元测试由发版方补齐（见本节末）。

- **P-01**：Exo「硬解」档固定核心渲染器优先（MODE_ON）、软解档固定 FFmpeg 优先，不再读全局扩展模式；非法存储值回 MODE_ON，FFmpeg 不再抢 4K 视频解码，DTS 音频仍由扩展兜底。
- **P-02**：轨道选择记录选中轨编码/分辨率/HDR 色彩信息与支持状态；选中 DV 轨且存在兼容基础层时自动重选兼容轨；无任何受支持视频轨时明确报错触发降级，不再有声黑下去。按设备能力设 maxVideoSize/Bitrate 未做（需逐设备能力数据 + 真机验证，一刀切会误伤能播的设备）。
- **P-03**：黑屏检测改周期检测（确认出画前每 2 秒），覆盖 Exo/IJK/系统；暂停/隐藏/缓冲时重排不消费；累计「播放中位置推进但无画面」满 6 秒才降级。出画后的中途解码卡死/seek 后黑屏无可靠信号，未覆盖。
- **P-04**：降级阶梯扩展为 HW/ON → HW/OFF 纯硬解 → HW Texture → IJK 软解 → Exo 软解 → 系统；DASH 同时跳过 IJK 与系统。IJK 硬解档未设：部分盒子 IJK 硬解灰屏且首帧/位置检测查不出来（默认软解正源于此）。
- **P-05**：Surface 生命周期补齐（created/changed 挂载、destroyed/release 解绑置空、attach 时 surface 已就绪立即挂载、PlayerView 先挂载后 init 补挂、replay 后重挂）；不再固定 RGBA_8888 挡 HDR 直出。
- **P-06**：IJK 探测参数点播提高到 5 秒/5MB、直播保持 1 秒/1MB；用户配置写了的 analyzeduration/probesize/framedrop 不再被覆盖。
- **P-07**：Exo 非兼容错误无限重试修复——`setDataSource()` 不再清重试计数，错误到上限必须上抛，代理重试能逐个试完。
- **P-08**：起播看门狗暂停/隐藏时重排（上限 180 次）；已进播放态但无首帧时转入黑屏周期检测，不直接放行。
- **P-09**：点播 LoadControl 加时长+字节双上限（15s/30s/48MB，快速起播保留 1 秒开播阈值，直播短缓冲不变）。数值需目标盒子实测后再调。
- **P-10**：播放器封装全面判空；IJK release 用局部变量防误放新 player；IjkmPlayer 不再污染调用方 headers、出错误后不继续 prepare；BaseVideoView.release 不再被 idle 状态短路。
- **P-11**：降级模式写全局默认需真出画 + 位置推进 + 稳定满 30 秒，复查 6 次不满足则放弃持久化，特殊片源不再污染整机默认。
- **P-12**：Exo 实例复用时 init 前释放旧 player，release 清空 factory/selector/loadControl/source，轨道 override 不残留到下一条。
- **P-13**：IJK/系统错误保留原始 what/extra 并纳入降级入口（IO/超时走换线）；纯音频错误且画面已出不降级视频模式；错误分类去掉裸 codec/surface 关键词误判。
- **P-14**：headers 每次起播复制更新，同 URL 换签名后降级重播不再用旧 headers；模式 key 含扩展模式与 IJK 档。
- **P-15**：媒体源类型按 Uri path 扩展名判断，query 里的 .mpd/m3u8 字样不再误判；forceProgressive 改单次请求参数，不再是单例全局标志；Progressive 与回退路径统一 extractors 配置（含 HDMV DTS flag）。
- **P-16**：Hawk 渲染器/模式/偏好存储值钳制，设置页不再越界；IJK codec 空列表守卫；模式标签补 IJK/纯硬解。
- **P-17**：PlayerView 切回默认缩放恢复视频原始比例，裁剪模式防除零。
- **P-18**：PlayerHelper 单参 updateCfg 委托完整版（处理 IJK/scale）；过时注释修正；Exo FD 数据源明确报错并清旧 source；duration/position 的 TIME_UNSET 归一化为 0。

验证：改动 Java 文件 javac 语法检查（缺符号错误除外）；diff 通读。真机必验：盒子上 4K HEVC HDR10、DV Profile 5、DV Profile 8.1、DTS 音轨、弱网高码率五组样本的选中轨/解码器/首帧/降级行为；非兼容网络错误只重试一次后上抛；起播后暂停/切后台恢复看门狗与黑屏检测仍执行；连续切换不同编码/音轨/字幕轨道 override 不残留。

## v2.3.15 审计修复（2026-12-12，基于上游 v2.3.14，版本号未动）

审计报告见 `~/workspace/starriver-tv-review/review-v2.3.14-20261212.md`。审计上游 v2.3.10 → v2.3.14 的增量找出 10 个新问题（B1–B10），已全部修完；34 项旧修复（J1–J13、U1–U8、V1–V13）与 media3 1.11.1 在上游的并入经核对与 SRTV 完全一致（仅 JsSpider 一处多重 catch 编译修正不同），无漏修、无回归。以下为代码级修复（审核方：未跑完整 Gradle 构建、未真机验证）。
本版由发版方合入到 **v2.3.15 底座**上：审核包基于 v2.3.14，只取其中的播放器文件，v2.3.15 的 10 项更新链路修复（B1–B10）原样保留。构建与单元测试由发版方补齐。

- **B1（U3 回归，上游 e9e52a4/e7814ca 引入）**：`release.sh` 建 Release 失败又变回 `sys.exit(0)`，上传失败也不退出，校验只警告——v2.3.11 CHANGELOG 声称"改为非零退出"与代码不符。本次真正修好：建 Release 失败 exit 1，任一资产上传失败 exit 1；自建服务器三个文件非 200 即失败，SRTV Release 资产非 302 即失败。
- **B2**：`UpdateChecker` 主渠道 jsDelivr 一 404 就直接判"没有新版本"，兜底渠道永远没机会——新版刚推送时 jsDelivr 缓存滞后 404 正是兜底该生效的时候。改为：404 只记"本渠道无清单"，继续试下一个渠道；全部渠道都无结论才报检查失败。
- **B3**：上游某次提交去掉了 `gradlew` 的可执行位（100755 → 100644），fresh clone 后 `./gradlew` 直接 Permission denied。已恢复。
- **B4**：`UpdateDownloader` 下载无体积上限，异常镜像可无限灌包。加 256MB 上限（Content-Length 超限或下载中途超限都换下一个镜像）。
- **B5**：`UpdateManager.checkOnHome` 启动时断网失败后，本进程内不再自动重试。检查失败时复位 `autoCheckStarted`，下次回到首页再试。
- **B6/B7**：`LayoutScrollChildTest` 里 `NestedScrollView` 重复写了两遍（第二遍 `.replace(".", ".")` 是 no-op），已删；下载进度回调包 try/catch，Activity 销毁中途不抛错。
- **B8（SRTV 适配）**：合并后 `release.sh` 仍指向上游（GH_REPO、推 origin、Release 建在上游），在 SRTV 跑它会发到上游去。已改回 SRTV：GH_REPO=Xboy1101/SRTV，只推 srtv，Release 建在 SRTV，jsDelivr 刷新 SRTV 清单。
- **B9**：jsDelivr purge 只试一次且不验返回状态。恢复 3 次重试 + 验 `"status": "finished"`，失败只警告。
- **B10（说明）**：`UpdateManager` 注释声称的"首次使用声明"流程在代码里根本不存在（全仓无声明/隐私同意逻辑），注释已改回实情；不新增声明流程（产品决策）。
- **SRTV 更新渠道说明**：主渠道仍为 SRTV jsDelivr 清单；兜底渠道新增 `update_check_url_fallback`，SRTV 暂无 Release，兜底先用上游 starriver-tv 的清单（与主渠道同一版本）；SRTV 有 Release 后改回 SRTV。`update.json` 取上游 v2.3.14（apkUrl 仍指向上游 Release 资产）。

验证：改动的 4 个 Java 文件 javac 语法检查通过（缺符号错误除外）；`release.sh` 经 `bash -n`，三段内嵌 Python 经 `py_compile`；上游 v2.3.14 APK 实测 sha256 与 update.json 一致，签名证书指纹 375dae37… 与声称一致。真机必验：应用内更新全流程（双渠道、404 兜底、下载取消、未授权安装引导）、release.sh 全流程（待 dsh 在发版机上跑）。

## v2.3.14（修：点 logo 进关于页闪退）

- **根因**：v2.3.13 改关于页排版时，把 9 个 TextView 直接放进了 `ScrollView`。
  `ScrollView` 重写了 `addView`，多于一个直接子控件就抛
  `IllegalStateException: ScrollView can host only one direct child`，而 AAPT 不校验这一点、
  编译期完全看不出问题——所以运行时在 `setContentView` 就崩，表现为点 logo 直接闪退。
  （v2.3.12 只有一个控件，所以没暴露。）
- **修法**：给 9 个正文控件加一层竖向 `LinearLayout` 包起来，`ScrollView` 只剩一个直接子控件。
  段落排版与文案不变。
- **加防回归测试**：`LayoutScrollChildTest` 静态检查所有 `layout*` 下的
  `ScrollView` / `HorizontalScrollView` / `NestedScrollView` 直接子控件数，多于一个就让构建失败。
  这类错误编译器不查、只在真机崩，只能靠测试兜住。

验证：单元测试（含新测试）+ release 构建通过。真机确认：点 logo 进关于页正常显示、可滚动。

## v2.3.13（关于页再压缩 + 真分段排版）

- 正文再砍一半：中文 500 → 299 字（含小标题），英文 1317 → 671 字。
- 排版从「一整块 TextView 靠换行」改为**分段结构**：顶部一句简介（次要色），下面四组
  「小标题 + 正文」——小标题用主题色、加字距、加粗，正文用主色，组间留 12–14mm 间距。
  遥控器上下键在右栏滚动，层级比原来清楚。
- 四条内容各自收成一句：内容（只做播放、不内置源）、隐私（无 SDK、数据只在本机）、
  联网（豆瓣接口 / HTTPS 更新检查 / FakeIP 才 DoH）、开源（TVBoxOSC + takagen99/Box，
  源码获取见 LICENSE 与 NOTICE.md）。

验证：编译 + release 构建通过。真机确认：关于页右栏四段层次清晰、可滚动、不留大片空白。

## v2.3.12（关于页精简）

关于页正文原来一大屏（中文 843 字 / 英文 2065 字），多数是重复的合规细节；而且其中一条**已经过时**：
写着「应用更新：本版本不联网检查更新」，但 v2.2.3 起就有更新检查、v2.3.10 还改成了应用内下载安装。

现在压成四条，各一句：
- **内容**：只是播放器，不生产/不存储/不分发内容，也不内置任何源；站点与直播源来自用户自己的配置。
- **隐私**：无广告/统计/支付/推送 SDK、不申请广告 ID、不上传使用数据；配置、历史、收藏、偏好、
  崩溃日志与「站点/线路质量统计」都只存本机。
- **联网**：豆瓣公开接口取榜单海报（不带账号或设备标识）；检查更新走 HTTPS（jsDelivr + GitHub Releases），
  也可用下方按钮手动检查；仅 FakeIP 环境下才按需查公共 DoH。
- **开源**：AGPL-3.0，基于 TVBoxOSC 与 takagen99/Box 经 Summer TV 衍生，保留「有权获取完整源码」的声明。

中文 843 → 500 字，英文 2065 → 1317 字；LICENSE 与 NOTICE.md 里的完整披露不变。

验证：编译 + release 构建通过。真机确认：关于页正文四条、版本号与播放内核行正常。

## v2.3.11（34 项审计修复 + 更新渠道改 HTTPS + 签名凭据脱离脚本）

本版并入外部审计（`review-v2.3.10-20261211.md`）的全部 34 项修复，并处理两件安全/基础设施问题。

### 更新渠道改走 HTTPS（审计 U1）

- 清单不再从明文 `http://8.137.59.94/apk/update.json` 取。现在有两条 HTTPS 渠道：
  - **主渠道**：`https://cdn.jsdelivr.net/gh/Xboy1101/starriver-tv@main/update.json`（jsDelivr 分发本仓库根目录的清单，国内可达）；
  - **兜底渠道**：`https://github.com/Xboy1101/starriver-tv/releases/latest/download/update.json`（随 Release 上传，`UpdateMirrors` 会自动套加速镜像）。
- 两条都失败才报「检查更新失败」。这堵住了「中间人同时替换清单与 APK、把 sha256 改成篡改后的值」的绕过路径。
- `release.sh` 现在每次发版都会：生成仓库根 `update.json`（APK 地址指向 GitHub Release 资产）→ 随提交推送 →
  刷新 jsDelivr 缓存（`purge.jsdelivr.net`）→ 作为 Release 资产上传。
- 自建服务器那份清单仍保留（内网/离线场景），但应用不再查它。

### 签名凭据不再写在脚本里（安全）

- `scripts/release.sh` 曾把 keystore 的 storePassword / keyPassword 写死，而仓库是公开的。
  现已改为从 `keystore/signing.env`（被 `.gitignore` 的 `/keystore/` 忽略）或环境变量读取，缺失时报错退出。
- keystore 密码已轮换（旧密码作废）。**证书与密钥材料未变，签名指纹仍是 `375dae37…`，老版本可直接覆盖升级。**

### 审计修复清单（34 项）

- **更新流程 U2–U8**：`release.sh` 重试不再重试确定性 HTTP 错误（404/422 立即失败，不再白等 50 秒）；
  上传/建 Release 失败改为非零退出；「连不上 GitHub」文案改为「连不上更新服务器」；
  强制更新按返回键不再能绕过；`update.json` 损坏时报「检查失败」而不是谎报「已是最新」；
  `RefreshEvent` 注释乱码与行尾修正；`BaseController`/`VodController` 补 `onAttachedToWindow()` 恢复定时器。
- **JsSpider J1–J13**：`destroy()` 加幂等标志并用 `shutdown()` 排空（消除 use-after-destroy）；
  JS 线程标记改为实例级（消除跨源误判）；重入异步调用改为记日志返回 null；
  排队与 Promise 等待共用单一 deadline（单次上限回到 6.6s，不再 13.2s/19.8s/26.4s）；
  排队超时用 `submit()/cancel(true)` 撤掉孤儿任务；超时取消打通到网络层（每请求级 `Call.cancel()`）；
  `init` 的 `ctx.parse` 移进 executor；初始化超时单列 15s 并在失败时清理 ctx/executor；
  连续排队超时 3 次判定实例已死并交由 JsLoader 重建；`Global` 的 `Timer` 改守护线程且可关闭；
  线程名用 `floorMod`；删除死代码 `getContent()`；`Async` 注册 reject 回调（Promise reject 不再等满超时）。
- **搜索与详情 V1–V12**：`PlayFragment` 嗅探重试与两处 `loadedUrls` 竞态加判空（本轮 ConcurrentHashMap 引入的空指针）；
  `DetailActivity` 详情请求加代际号、Room 回调加生命周期与「本轮对象」校验（防旧轮回调覆盖新详情）；
  快搜失败事件改发 `TYPE_QUICK_SEARCH_RESULT`（原来错发普通搜索事件，会提前结束后台搜索）；
  `ApiConfig` 各数组字段先 `isJsonArray()` 再取（字段类型错不再拖垮整份配置）；
  `getSearch` type-3 改用共用守护线程池；`FastSearchActivity` 截止里的 `cancelTag` 加 try/catch；
  `TYPE_SET_DANMU_SETTINGS` 由 18 改为 19（与 `TYPE_PROXYS_CHANGE` 撞值的真实串线 bug）。

验证：编译 + release 构建通过；单元测试 25 个测试类 / 122 用例全通过。**真机未验证。**

## v2.3.10（应用内下载安装更新，部分电视没有浏览器也能升级）

起因：部分电视调不起浏览器，原来「发现新版本 → 用浏览器打开下载页」这条路走不通。

- 新增 `update/UpdateDownloader.java`：应用内下载安装包，**带进度、SHA-256 校验、镜像自动容错**
  （GitHub 直连 → gh-proxy / ghfast / ghproxy），下完先写 `.part` 再原子改名；
  已校验完整的缓存会直接复用，不重复下载；支持取消并清理临时文件。
- 新增 `res/xml/update_file_paths.xml` + `AndroidManifest` 的 FileProvider（`${applicationId}.fileprovider`），
  用 content:// 把 APK 交给系统安装器（file:// 从 Android 7 起会被拦截）。
- `UpdateManager` 改成三步：检查 → 提示 → **应用内下载（ProgressDialog 显示 MB 进度）→ 交系统安装器**。
  - Android 8+ 未授予「安装未知应用」时：提示并直接跳到本应用的授权设置页；授权后再点「检查更新」
    会复用已校验的缓存，立刻安装。
  - 下载失败、系统没有安装器可用、跳转异常：都回退到浏览器下载（原逻辑保留）。
- 新增权限 `REQUEST_INSTALL_PACKAGES`。这是本分支第一次申请安装类权限，**仅在已授权时使用**，
  未授权一律走设置页引导或浏览器兜底。
- 相关文案中英文各补 7 条，并把「去下载」的说明改成应用内下载。

验证：编译 + release 构建通过。真机需验：电视上点「检查更新」→ 下载进度 → 系统安装器弹出 → 覆盖安装成功。

## v2.3.9（内置配置页品牌更正为 星河 TV）

- 应用内置的局域网页面（`res/raw/index.html`，就是电视上「设置 → 配置」打开的 /
  手机扫二维码访问的那张网页）标题仍是 **Summer TV**，现全部改为 **星河 TV**：
  浏览器标题、搜索页标题、推送页标题、配置页标题、页脚署名。
  分隔符顺带从 `.` 改成 `·`，与 App 内其他标题一致。
- App 自身的名称在中文环境本来就是「星河 TV」（`values-zh/strings.xml` 的 `app_name`），
  英文环境是 Star River TV，这次只影响那张内置网页。

验证：编译通过、release 构建通过。真机确认：打开配置页应显示「星河 TV · 配置」。

## v2.3.8（配置页历史点选不落库的主 BUG + 三处加固）

改动集中在 `ApiDialog.java`。

- **主 BUG：配置页「历史记录」里点选点播配置地址后，重启还是旧配置。**
  原因是历史点选只调了 `listener.onchange()`（调用方直接重启进程），根本没落库。
  现抽出 `saveAllAndNotify()`，提交按钮与历史点选走同一条路：先把配置/直播/EPG/代理四项
  无条件落库、更新历史、清缓存，最后才回调重启。
- **直播/EPG 历史点选**原来立即落库但不重启：改完不生效，且「没点提交就退出」也会悄悄改掉地址。
  现只填输入框，保存统一走提交按钮。
- **`file://` / `./` → `clan://localhost/` 的转换改为只换前缀**（`toClanLocal()`）。
  原来用 `String.replace`，会把地址中间出现的 `file://`/`./` 也一并替换掉。
- **`refresh()` 的 `(String) event.obj` 加 `instanceof` 守卫**，防以后有发送方传非 String
  导致主线程 ClassCastException（当前发送方只传 String，无实际崩溃）。

验证：`testUniversalGenericNormalReleaseUnitTest` 25 个测试类 / 122 用例全通过；
release 签名构建通过。**真机未验证**——四项验收点见下，需在电视上实测。

## v2.3.7（播放器内核升级 media3 1.11.1 + 看门狗判空）

合并外部 AI 提供的 v2.3.4 审核包增强版，但**只取其两项真实增量**——那份包的基线是 v2.3.4/v2.3.5，
不含本仓库 v2.3.6 的四项修复（JsSpider 死锁、搜索代际隔离、getFixUrl、详情页 Room 读），
若整包覆盖会把这四项回退，故按文件逐项判断后只合入下面两项。

- **播放器升级**：`androidx.media3` 七个产物 1.4.1 → **1.11.1**；nextlib 由
  `com.github.anilbeesetti.nextlib:nextlib-media3ext:0.8.2`（JitPack）改为
  **`io.github.anilbeesetti:nextlib-media3ext:1.11.1-0.19.0`**（Maven Central）。
  minSdk 23 / compileSdk 36 / Kotlin 2.2.10 均已满足，Java import 不用改，IJK 兜底保留。
  本仓库代码未使用 1.11.1 已移除的 `setExperimentalEnableHagcPlayback`，编译无改动。
- **N1 加固**：`PlayFragment.onStartWatchdog()` 开头补 `mVodInfo == null` 直接返回——
  `tryNextLine()` 第一行就取 `mVodInfo.seriesFlags`，小窗 8 秒看门狗走到换线时会撞上 NPE。

验证（外部包自述「未跑完整 Gradle 构建」，本次补齐）：
`testUniversalGenericNormalReleaseUnitTest` 25 个测试类 / 122 用例全通过；release 构建（含 R8）通过；
已确认 Gradle 实际解析到 1.11.1 与 nextlib 1.11.1-0.19.0（缓存与资源合并产物均有记录）。

APK 体积 36,723,764 → 43,495,542 字节（+6.8 MB，来自新版 media3 本身）。

**真机验证结果（2026-12-11）**：起播正常（用户实测确认），播放器升级可用。
其余项（H.265 源、异常 TS 流、断网起播走 8 秒看门狗、ffmpeg 音频扩展兼容性）尚未验证。

**其余待验（播放器升级的实际风险点）**：
1. 1.9.0 起「起播不动」会抛 `StuckPlayerException`（以前是无限缓冲），要看慢源换线逻辑是否
   走到预期分支——起播正常不等于慢源换线分支正常。
2. H.265 源、异常 TS 流、断网起播（看 8 秒看门狗换线）。
3. `app/libs/lib-decoder-ffmpeg-release.aar`（media3 FFmpeg 音频扩展）与新版的运行时兼容性
   未验证——它编译期无碍，但运行时若音频异常，优先怀疑这里。

## v2.3.6（根治四项已知问题）

承接 v2.3.5 的审核结论，把「已知未修的问题」里最严重的四项修掉。

- **JsSpider 结构性死锁（根治）**：`call()` 原来把「等待 Promise」提交到**同一个单线程 executor**，
  而 `_http` 的 `complete` 回调也要排进这个 executor，回调永远轮不上、Promise 永远不完成——
  用 `_http(url, {complete})` 的 JS 站每次必定等满超时失败。现在 JS 仍在 executor 上跑，
  等待放在调用线程；并给该线程加标记，JS 回调里重入 `call()` 时不自等。
  顺带纠正：`Async.run()`（真正执行 JS）原来跑在调用线程上，不符合 QuickJS 的线程约束。
- **搜索代际隔离**：`RefreshEvent` 加 `serial`，`getSearch(key, wd, serial)` 贯穿到结果事件；
  两个搜索页按代际号丢弃旧一轮迟到结果，不再污染 `allRunCount` 与收尾时机；计数扣到负数时夹回 0；
  12 秒截止时真正停工（`shutdownNow` + `JsLoader.stopAll` + `OkGo.cancelTag`）。
- **`getFixUrl()` 不再阻塞主线程**：详情与分类请求改为「extend 就绪后再发」——非 http 或缓存命中时
  同步返回，需联网时后台取回再回主线程继续（原来主线程最多卡 5 秒）。
- **详情页 Room 读移出主线程**：历史记录恢复整段改为后台读完后回主线程渲染。

验证：`testUniversalGenericNormalReleaseUnitTest` 25 个测试类 / 122 用例全通过；release 构建通过。
真机需回归：JS 站搜索/详情、快速重搜两次、搜一半进详情再返回、type 4 站点详情与分类、
详情页「继续观看」位置恢复。

## v2.3.5（并入 Muse 审核版：稳定性与崩溃修复）

审核全文见 [docs/REVIEW-20261210.md](docs/REVIEW-20261210.md)。本次把审核版的 11 个 Java 文件、
gradle wrapper（7.5 → 8.7，AGP 8.6.1 要求 8.7+）和 docs/SIGNING.md 合入，**未采纳审核包里那份更旧的
scripts/release.sh**（会回退 v2.3.4 的推送重试与 Release 前置校验）。

- **搜索**：`getSearch()` 的非法 type 分支补发完成事件（原来 `allRunCount` 永久少扣 1、整轮搜索收不了尾）；
  type-3 jar 爬虫搜索包进 15s 超时，挂死的 jar 站不再占满 12 个池线程；无可搜站点时立即给空态，不白等 12s。
- **配置解析**：B7 补齐 parses / ijk / ads 三个循环的逐条隔离；缺 `sites` 字段按空数组处理；
  `";pk;"` 分割与 `clanToAddress()` 加长度守卫；`getIJKCodec()` 的 name 判空。
- **JS 爬虫**：`JsSpider` 其余 7 处无界 `.get()` 全部补 6600ms 超时（含构造器里加载 JS 模块那次），
  超时后 `cancel(true)` 避免任务继续占队列。
- **播放与 WebView**：`PlayFragment` 补清嗅探消息 100/200/300；销毁 WebView 前先从父布局摘掉；
  新增 `onRenderProcessGone()` 处理渲染器死亡（v2.3.1 无日志闪退的根因之一）；
  嗅探集合改并发集合并在 `initParseLoadFound()` 里只 `clear()` 不重建；`loadedUrls` 加 500 上限；
  `play()` / `setPlayTitle()` / `startPlayUrl()` 补集数数据三重守卫。
- **控制器泄漏**：`BaseController.onDetachedFromWindow()` 停掉构造方法里启动的 1 秒网速循环；
  `VodController.onDetachedFromWindow()` 补清 4 个 runnable 与消息 1000–1004。
- **播放器**：`ExoMediaPlayer.reset()` 复位 `retriedTimes`（重播后第一次出错不再直接失败）。
- **未升级播放器内核**：Media3 保持 1.4.1、NextLib 0.8.2、IJK FFmpeg 4.0 不动，理由见审核文档。
- **已知未修**（详见审核文档「已知未修的问题」）：搜索代际隔离、`getFixUrl()` 主线程最多阻塞 5s、
  JsSpider 结构性死锁（`_http complete` 回调类站点现为「必定 6.6s 失败」）、`DetailActivity` 一处 Room 读仍在主线程。

验证：`testUniversalGenericNormalReleaseUnitTest` 25 个测试类 / 122 用例全通过；
release 构建通过（审核版自述从未跑通 Gradle 构建，本次补齐）。

## v2.3.4（删启动动画 + 换新图标与 banner）

- **删除 App 启动动画**：开屏遮罩（旋转图标 + 字标上浮，最短 0.9s / 最长 2.5s）整块移除，
  冷启动直接进首页。原本动画结束后才做的两件事保留——焦点交给今日精选、检查一次应用内更新，
  只是改成延迟 300ms 执行。
- **换用新的应用图标**：`res/mipmap-{mdpi…xxxhdpi}/ic_launcher.png`（48/72/96/144/192），
  清单 `android:icon` 改指向它；`drawable/app_icon.png` 同步换成 512 版，通知小图标、
  内置 Web 服务 favicon、通知栏播放器一并跟着变。
- **电视 banner 换新**：Android TV 桌面格子用的是 `android:banner` 而不是 icon，所以单独处理。
  用户提供的 1920×1280 原图居中裁成 16:9 再缩放到 1280×720（裁掉的上下两条是纯背景，
  实测强内容像素 0.00%）。
- 应用内顶栏与关于页的品牌标记统一改指向新图标（旧的 `st_logo_mark.xml` 保留未删，可一行还原）。

## v2.3.3（性能与稳定性改造 B1–B11）

按探索报告整理出的修改方案逐项落地，一项一个提交。**所有收益数字均未经真机实测**，只做了编译与单元测试验证。

- **B1** 搜索线程池 5 → 12，并按「站点 + 查询词」给入池任务去重：原来 121 站 × 2 查询挤 5 个线程，12 秒截止时大量任务还没开始就被丢弃。
- **B2** 失败路径超时收紧：嗅探 15s → 8s、起播看门狗 15s → 8s、换站详情 20s → 12s；详情页小窗新增「只换线路不换站」的轻量看门狗（原来小窗慢源无限缓冲）。
- **B3** 标题匹配分加搜索级缓存：排序比较器原本每比较一次要算 4 次 `titleKey` + 8 次归一化，全部在主线程。
- **B4** 站点质量统计改为内存累积 + 500ms 尾随节流落盘，搜索结束再 flush：原来每记一次就全量序列化 + 落盘一次。
- **B5** 可播探测改为先排序、分批懒探测（每批 5 个，全坏才续探）：原来一次搜索最多探 36 个流，而用户只看得到前几名。
- **B6** 删掉详情页 `VodInfo` 的序列化往返（改为逐字段复制），收藏状态的 Room 读移出主线程，剧集名宽度不再重复测量。
- **B7** 配置解析逐条隔离：一条坏站只跳过自己并记日志，不再让整份配置解析失败。
- **B8** `JsSpider.call()` 两处等待加 6600ms 超时，`SearchActivity` 补 12 秒搜索截止：挂死的 JS 站不再永久占住线程。
- **B9** `checkThunder` 回调加空集/越界保护（3 处），磁力详情返回空列表不再崩溃。
- **B10** `OkHttpUtil.getRedirectLocation` 加空列表保护，无重定向或空值不再越界。
- **B11** 预载缓存改为 LRU 有界淘汰（上限仍 8 条），不再一超上限就全清、把刚启动详情页要用的 token 一起清掉。

三处未照方案改，理由写在对应提交里：B2 的换站超时取 12s 而非 10s（源码真实请求超时是 10s，取等会踩「必须大于请求超时」的约束）；B6 未把 `startLineProbe` 改成渐进探测（收尾回调依赖全量结果，部分探测会误判线路）；B6 未移动 `getVodInfo` 那处 Room 读（会牵动一大段同步状态赋值，属方案禁止的重构）。

## v2.3.2（清空出厂默认配置，App 不再预置任何内容源）

- `Defaults.CONFIG` / `Defaults.LIVE` / `Defaults.EPG` 三条出厂地址**全部清空**，App 装好后不带任何点播配置、直播源、EPG。
- 首次启动会弹「还没有配置内容源」，点「去配置」直接打开配置弹窗（`HomeActivity.showNoConfigGuide`，原本就有这条路径）。
- 相关路径本就按「空值 = 没有默认」处理，无需改调用方：
  - `ApiConfig.loadConfig()` 空值 → `error("-1")` → 走上面的引导；
  - `LiveRepository.buildGroups()` 空值 → 跳过用户直播地址，仍会合并配置 JSON 自带的 `lives`；
  - EPG 空值 → `StringUtils.isBlank()` 判断已覆盖。
- 应用内更新渠道（`update_check_url`）保持不变。
- 下载页文案同步改成「需要手动配置」。

## v2.3.1（同步外部修订版 FastSearchActivity / PlaybackCandidates）

- 合入外部修订的两个文件：`FastSearchActivity.java`、`PlaybackCandidates.java`。
- `PlaybackCandidates`：`put()` 移到 `compute()` 之前，补充说明「逐条标题要跑 titleKey（Unicode 归一化 + 多个正则），不要在主线程对几百条结果调用」；行尾统一为 LF。
- `FastSearchActivity`：import 顺序整理，异步取候选那段保持 `reserveToken → compute → fill` 不变。

## v2.3.0（点搜索结果不再卡顿：同名候选改后台计算）

- 点搜索结果进详情页时，原来要在主线程逐条跑 `EpisodeMatcher` 标题正则挑「同名的其他站点」，
  搜索结果多时点一下要顿半秒。
- `PlaybackCandidates` 拆出 `compute()`（纯计算）、`reserveToken()`（预占 token 放空列表）、
  `fill()`（后台算好填进去），`put()` 改为内部调用 `compute()`，行为不变。
- `FastSearchActivity.openDetail()` 改为：先占 token 立即进详情页，候选列表后台算好再填入。
- 同类路径一并处理，新增 `SearchResultMerger.putCandidatesAsync()` 并在
  `SearchActivity`、`SmartSourceResolver`（两处）改用它——都是「点结果进详情」的同一段逻辑。

## v2.2.9（过滤态不再弹「没找到数据」+ 网页推送直播配置即时生效）

- 三处 `showEmpty()` 加 `!isFilterMode` 守卫：`deadlineRunnable`、`onAllFinished`、`searchData` 全部站点返回段。
  过滤态下在看某个站点的列表，整页的「没找到数据」不该出来。
- **修复网页推送直播配置不生效**：`ApiPushReceiver` 收到推送只写了 `HawkConfig.LIVE_URL` 就重启，
  没有清缓存；推送的地址常和上次相同，`LiveRepository` 会命中 `live_config_<md5>.txt` 直接返回旧列表。
  现在推送后先 `ConfigCacheCleaner.clearAll()` 再重启。

## v2.2.8（快速搜索过滤态彻底修好）

- 承接 v2.2.7：`isFilterMode` 之后，把过滤态下其它会「抢画面 / 抢标题」的路径一并堵掉。
- `updateHeaderText()`：过滤态下标题显示「当前站点 : N」，不再被后台的全局计数覆盖成「全部结果 0」。
- `rebuildDisplayedList()`：过滤态下后台来新结果时只刷新当前站点的列表（`refreshFilterList()`），主列表和标题都不动。
- 新增 `refreshFilterList()`：`filterResult()` 与后台回调共用，切站点/来新结果都走同一套刷新逻辑。
- 选「全部」时把标题恢复成全局计数，不会停留在「当前站点」。

## v2.2.7（修复快速搜索按站点过滤被主列表顶掉）

- `FastSearchActivity.filterResult()` 之前从不设置 `isFilterMode`，全 App 只有 `search()` 会把它设回 false。
- 结果：点某个站点后过滤列表刚出来，后台一回调 `rebuildDisplayedList()`，看到 `isFilterMode == false` 就把主列表重新顶上来，表现成「又回到搜索页」；再叠一次刷新，标题变成「全部结果 0」。
- 修法：选「全部」时 `isFilterMode = false`，选具体站点时 `isFilterMode = true`。

## v2.2.6（修复 getIJKCodec 列表为空时越界）

- 配置里没带 `ijk` 段（或解析失败）时 `ijkCodes` 为空，`getIJKCodec()` 原来会 `get(0)` 越界、或对 null 列表遍历空指针。
- 现在先判空，返回一个空 `IJKCode`；`IjkmPlayer.setOptions()` 里 `option == null` 会跳过，只用内置默认参数，不会崩。

## v2.2.5（修复启动早期 getRes() 空指针）

- `HomeActivity.getRes()` 原来直接返回静态 `res`，只有首页跑过才会赋值；而配置加载（`ApiConfig.isEmbeddedDefaultApi`）等**启动早期**路径也会调用它，`res` 为 null 时直接空指针闪退——用带数据源的配置时必现。
- 改为 `res == null` 时回退 `App.getInstance().getResources()`（Application 进程启动即存在），全 App 31 处 `getRes()` 调用点一并修好。

## v2.2.4（崩溃日志查看 + 配置解析加固）

- **长按「关于」页版本号**：弹出最近一次崩溃堆栈（来自本机 `files/crash/`），方便在电视上直接截图反馈。
- `ApiConfig` 的 `rules` 解析整体加 try/catch：个别畸形规则不再影响整份配置加载。

## v2.2.3（接入应用内更新）

- 应用内更新渠道打通：更新检查地址配置为 `http://8.137.59.94/apk/update.json`，进首页静默检查，发现新版本弹窗提示后跳浏览器下载。
- 放宽更新检查与 APK 地址的协议限制：允许 `http://`（此前强制 https），以便使用自建服务器托管更新包。
- versionCode 28 → 29。

## v2.2.2（直播起播提速）

- Exo 直播专用缓冲：最短 6 秒、最长 20 秒、**攒够 0.8 秒就开播**（原来用默认的 2.5 秒起播阈值、50 秒缓冲）。
- 直播页初始化播放器时显式传 `liveMode`，点播路径不受影响（点播仍用原来的 fastStart）。
- 服务端重新开启 ysp 网关预热（8 个热门频道），首次打开不再等引擎冷启动。

## v2.2.1（支持把 .py / .js 爬虫当直播源）

- `lives` 里带 `api` 字段（指向 `.py` / `.js` 爬虫）的条目，现在会加载 spider 并调用 `liveContent()` 取 M3U，和普通订阅地址一起合并进直播列表。
- 前提是装 **Python 版**（或该脚本为 .js 时标准版也行）；标准版没有 Python 运行时，这类源会静默跳过，不影响其他源。
- 配套：`http://8.137.59.94/jiekou/py.json` 里已加入「央视频·爬虫」直播源（脚本托管在 `http://8.137.59.94/py/yangshipin.py`）。

## v2.2.0-python（Python 版：支持 .py 爬虫脚本）

- 仓库本身带 `python` 构建变体（Chaquopy + pyramid 模块），之前一直只出 `normal` 版，`pyLoader` 是空实现。
- 修好 Python 版的构建：`buildPython` 原来写死成作者本机的 Windows 路径，改为可用 `CHAQUOPY_BUILD_PYTHON` 覆盖、默认 `/usr/bin/python3`；`pyquery` 锁 1.4.3（2.x 依赖的 cssselect>=1.5 不在 Chaquopy 源里）、`jsonpath` 锁 0.82。
- 产物 `StarRiverTV-v2.2.0-release-universal-python.apk`（52.6 MB，标准版 34.2 MB），内含 CPython 3.8 + lxml/requests/pyquery/pycryptodome 等。
- 配置里 `api` 指向 `.py` 的站点即可直接用（脚本会被下载到本地再由 `SourceFileLoader` 加载 `Spider` 类）。

## v2.2.0（合并上游 Summer TV v1.0.26）

### 从上游带入

- **全链路成人内容过滤**：`ContentSafetyFilter` 下沉到 `SourceViewModel` 公共解析层和搜索/快搜入口，采集站的伦理片、理论片、三级、里番等分类和条目会被直接剔除。
- **多季搜索防串片**：新增 `EpisodeMatcher`，搜「某某第二季」不会混入其他季或采集站兜底吐出的无关列表。
- **修复搜索结果无法点击**：去掉文字列表子项的焦点吞噬，统一点击回调防重入。
- **首页分类冷启动秒出**：顶栏分类不再等采集站首源回调；修复扩展分类异步到达时重建 ViewPager 导致首页空白。
- **详情页焦点修复**：数据就绪后焦点交给「播放」按钮（与本分支的自动起播并存）。
- 清晰度角标（4K/1080P/720P）与高清早停。

### 本分支保留不变

- 包名 `com.starriver.tv`、品牌、空内容配置、不拉远程配置、无统计与设备标识
- 关于页只留「配置地址」与「检查更新」，不加匿名统计开关，不加使用声明
- 自动起播、去广告（`HlsAdRules` + `PlaylistFilter`）、IJK 软解默认、直播分组优先源分组

## v2.1.4（修复 IJK 有声无画 / 灰屏）

- **IJK 默认解码方式改为「软解码」**：部分电视盒子的 MediaCodec 硬解只出声音、画面一直灰屏，软解正常。
- **一次性迁移**：装过老版本且解码方式为「硬解码」的，升级后自动切成「软解码」（只执行一次，之后手动改的值不会被覆盖）。
- 其余不变。

## v2.1.3（IJK 起播提速）

- IJK 内核默认的探测参数（analyzeduration / probesize）在 10Mbps 直播流上要先啃十几秒数据才出画面。改为 **1 秒 / 1MB**，并开启 `framedrop` 追直播进度。
- 用 IJK 播高码率直播时，黑屏时间明显缩短。
- 其余不变。

## v2.1.2（配置保存后立即按新配置刷新）

- 「关于 → 配置地址」点保存后，先**清空点播配置缓存与直播源缓存**（含「配置当天只拉一次」的日期标记），再重启进程——改完立刻就是新配置，不用等 30 分钟 TTL，也不会读到上一份列表。
- 新增 `util/ConfigCacheCleaner`：统一清理 `files/` 下的配置缓存（32 位 MD5 文件）与 `live_config_*.txt`。
- 其余不变。

## v2.1.1（直播源缓存不再"永远用旧的"）

- **直播源缓存加 30 分钟有效期**：之前只要订阅地址没变，App 就一直用第一次下载的缓存，服务端列表更新了也看不到。现在超过 30 分钟会同步拉一次最新的，失败才退回旧缓存。
- **换订阅地址时清空旧缓存**：在「关于 → 配置地址」改了直播地址后，旧地址的缓存文件会一并删除，立刻生效。
- 其余不变。

## v2.1.0（恢复 IJK 播放内核）

- **IJK 内核回归**：恢复打包 `libijkffmpeg.so` / `libijkplayer.so` / `libijksdl.so`（约 27.7MB），作为 ExoPlayer 播不了时的兜底内核（H.265、异常 TS 流、特殊封装等）。
- 点播：播放页「播放器」菜单新增 **IJK**（Exo 硬解 / IJK / Exo 软解 / 系统）。
- 直播：直播内设置「解码」新增 **IJK**（系统 / Exo / IJK），切换后立即重启播放。
- APK 体积 23.8MB → **约 50MB**（与同类带完整 FFmpeg 的播放器持平）。

## v2.0.2（修复无扩展名直播地址无法播放）

- 问题：部分直播源返回的是 **无扩展名的重定向地址**（如 `http://8.137.59.94:15566/mmtv/608807420`，302 跳转到 migu 的 m3u8）。播放器原来只按 URL 里有没有 `m3u8` 判断类型，这类地址会被当成普通文件解析，直接失败 → 黑屏/无法播放。这就是 720P 频道（migu H.265 源）播不了的原因。
- 修复：`ExoMediaSourceHelper.inferContentType()`
  - 明确的渐进式扩展名（mp4/flv/mkv/mov/avi/webm/ts/mp3/aac/m4a/wma）仍按普通文件处理；
  - **其余 http(s) 地址一律先按 HLS 处理**；
  - 若判断错了（解析容器失败），`ExoMediaPlayer` 会自动回退一次渐进式解析，不会卡死。
- 另：720P 那批频道编码是 **H.265/HEVC**（实测 PMT stream_type=0x24），解码依赖设备的 HEVC 硬解或 nextlib 软解；若个别老设备仍黑屏，可在播放页把播放器切到「Exo 软解」。

## v2.0.1（直播分组：优先按源分组）

- 直播分组逻辑调整：**源里写了 group-title 就原样沿用**，分组名和排列顺序都跟源一致；
- 只有源里**没有分组**（缺 `group-title` 或标为「未分组」）的频道，才按频道名自动归类（CCTV→央视、xx卫视→卫视、CCTV-4K→4K超清、其余→其他）；
- 排序：源分组按源里的出现顺序在前，自动归类的分组按标准顺序排在后面；
- 带密码的分组仍独立保留，不并入其他分组。

## v2.0.0（首个正式版：内置数据源 / 直播 / EPG 默认地址）

### 出厂默认（可在「关于 → 配置地址」里随时改回或换成别的）

| 项 | 默认地址 |
|---|---|
| 数据源 | `http://8.137.59.94/jiekou/merged.json` |
| 直播源 | `http://8.137.59.94:15566/mmtv/interface.m3u?profile=65` |
| 直播 EPG | `http://8.137.59.94:15566/mmtv/playback.xml` |

- 新增 `util/Defaults`：三个地址只在**用户没填或清空**时生效；填了就以用户填的为准。
- 配置地址输入框会预填默认值，方便查看和修改。
- 特意没有写进 `R.string.app_source`——那个字符串被 `isEmbeddedDefaultApi()` 用来判断是否加载内置空配置，一旦相等就会变成 0 站点，配置根本不会去网络拉。

### 累计改动（相对上游 v1.0.24）

- 品牌化：包名 `com.starriver.tv`、名称 Star River TV、无内置内容站、无统计与设备标识；
- 播放内核 Media3 **1.4.1**（1.11.1 与 dkplayer 3.3.7 不兼容）；
- 开屏动画缩短（最短 0.9s / 兜底 2.5s）、配置源按天缓存、优选直连等待 6s；
- 详情页异常兜底 + 站点错误弹窗；移除使用声明与 MPV 内核；
- 自建接口服务：测速榜页面、合并配置、每日 04:17 自动重建。

## v1.7.1（缩短优选等待）

- 单击海报的「优选直连」总超时 **12s → 6s**、部分匹配接受 6s → 3s。之前源普遍没有直链时，用户要干等 12 秒才切到聚合搜索页。
- 其余不变。

## v1.7.0（回退播放内核到 Media3 1.4.1）

- **media3 1.11.1 → 1.4.1**，nextlib 0.8.4 → 0.8.2。
- 原因：同一份配置在别的播放器（OK影视）能正常播放，本机不能，判定为播放层不兼容。dkplayer 3.3.7 是编译在 media3 1.3 时代的，跨到 1.11 运行期 API 不匹配的概率很高；1.4.1 与它只差一个次版本，且此前验证可用。
- 其余改进全部保留：开屏提速、配置源按天缓存、详情页异常兜底与站点错误提示。
- 构建链保持 AGP 8.6.1 / Kotlin 2.2.10 / compileSdk 36（与播放无关，只为能编译）。

## v1.6.2（详情页不再闪退，站点错误明确提示）

- **详情页解析加兜底**：`DetailActivity` 的数据回调整体包了 try/catch，站点返回异常数据（缺字段、分隔符错乱）时退回空状态并记日志，不再闪退。
- **站点错误弹窗**：站点返回「资源无效」这类 msg 时，除了原来的 Toast，再弹一个对话框写明「站点「xxx」返回：资源无效，这是该站点自身的数据问题，换一个站点或线路再试」——避免被误认为 App 崩溃。
- 顺带确认：配置里唯一的解析接口 `jx.xmflv.com` 已失效（返回 HTML 而非视频地址），依赖解析的站点播不了属预期。

## v1.6.1（移除 MPV 内核）

- **移除 MPV**：兼容性与可用性不达预期（黑屏/花屏、遥控器操作受限、体积 +15MB），整体回退。
  - 删除 `MpvPlayActivity`、播放页「播放器」菜单里的 MPV 项、关于页「播放内核」开关、`PLAYER_CORE` 配置。
  - 恢复 **nextlib-media3ext 0.8.4**（FFmpeg 软解渲染器），设置里的「软解」选项重新可用。
- 保留 v1.6.0 的两项体验优化：**开屏缩短**（最短 0.9s / 兜底 2.5s）、**配置源当天只拉一次**。
- APK 体积回到 **27.9MB**（此前含 MPV 为 44.8MB）。

## v1.6.0（启动更快、配置每天只拉一次、播放页可选内核）

### 启动体验

- 开屏动画时长：最短停留 **2.4s → 0.9s**，兜底 **5.3s → 2.5s**；图标动画 1280ms→560ms、字标延迟 880ms→320ms、淡出 440ms→220ms。

### 配置源

- **配置源当天只拉一次**：新增 `CONFIG_FETCH_DAY`（yyyyMMdd）。当天已成功拉取过配置，后续启动直接读缓存，不再请求配置源；跨天后自动恢复一次拉取。

### 播放内核

- 播放页「播放器」菜单新增 **MPV 内核** 选项（Android 8.0+ 且当前有直链时出现）：
  - 选中后立即用 MPV 打开当前正在播的地址，并记住选择；
  - 选回 Exo/系统播放器时，内核自动切回 ExoPlayer。
- 关于页的内核开关保留，两处共用同一个设置项。

## v1.5.1（播放内核改为可选项，关于页可视化切换）

- 关于页新增 **「播放内核：ExoPlayer / MPV」** 按钮，点开是二选一弹窗，选择后持久保存：
  - **ExoPlayer（默认）**：优选、HLS 去广告、首片流共享等功能完整；
  - **MPV**：兜底内核，特殊编码/异常流兼容性更好。
- 选 MPV 后，详情页点「播放」/ 海报自动起播都会走 MPV 播放页（预览模式仍走 ExoPlayer）。
- 保留详情页「长按播放」快速用 MPV 打开当前选集（临时覆盖设置，不改全局）。
- 关于页内核版本行同步显示 `Media3 x.y.z · MPV 0.5.1`（不再显示已移除的 nextlib）。
- Android 8.0 以下设备选 MPV 会提示并自动回退 ExoPlayer。

## v1.5.0（新增 MPV 兜底播放内核）

### 新增

- 引入 **libmpv 0.5.1**（`dev.jdtech.mpv:libmpv`）作为**备用播放内核**，不替换默认的 ExoPlayer。
- 新增 `MpvPlayActivity`：SurfaceView + libmpv，遥控器支持「确认=暂停/继续、左右=±10 秒、返回=退出」。
- 入口：**详情页长按「播放」按钮** → 确认弹窗 → 用 MPV 播放当前选集。

### 取舍说明

- libmpv 声明 **minSdk 26**（Android 8.0）。manifest 用 `tools:overrideLibrary` 放行，代码里用 `Build.VERSION.SDK_INT >= 26` 守住入口；Android 6/7 设备仍可安装，只是没有 MPV 入口。
- **移除 nextlib-media3ext**：它的 `libavcodec.so` 与 libmpv 的同名库冲突，无法共存。影响是 ExoPlayer 的「FFmpeg 软解」渲染器（设置里的软解选项）退化为 media3 默认渲染器 + 解码器回退；需要软解的片源改用 MPV 内核。
- APK 体积 29.7MB → **45.3MB**（arm64 + armv7 两套 mpv/ffmpeg 原生库）。

## v1.4.1（移除使用声明）

- 删除首次启动的「使用声明」弹窗（`DisclaimerDialog` 类、布局、文案一并移除），启动不再被拦截。
- 关于页移除「使用声明」按钮。
- 首页自动更新检查不再依赖「是否同意声明」，开屏结束后直接检查。
- `LICENSE` / `NOTICE.md` 保留（AGPL-3.0 归属声明与源码获取方式，属许可证义务，不是使用声明）。

## v1.4.0（播放内核跃升：Media3 1.4.1 → 1.11.1，构建链整体升级）

> ⚠️ 本版改动面较大，属于**跳跃式升级**，请重点回归播放功能。

### 内核

- Media3 / ExoPlayer 全系 **1.4.1 → 1.11.1**（当前最新稳定版）。
- nextlib-media3ext 0.8.2 → **0.8.4**（官方最新，目标 media3 1.5.1，向前兼容 1.11 需真机验证）。

### 构建链（media3 1.11 强制要求）

| 项 | 原 | 现 |
|---|---|---|
| compileSdk | 34 | **36**（media3 1.11 要求 minCompileSdk=36） |
| AGP | 7.4.2 | **8.6.1** |
| Gradle | 7.5（wrapper） | **8.7**（用本机 8.7 构建） |
| Kotlin | 1.9.25 | **2.2.10**（nextlib 0.8.4 的 metadata 为 2.1，1.9 编译器读不了） |
| minSdk | 21 | **23**（media3 1.11 不再支持 API 21/22） |

### 兼容性处理

- `buildConfig = true`（AGP 8 默认关闭，`BuildConfig.VERSION_NAME` 依赖它）。
- `android.nonTransitiveRClass=false`（项目跨库引用 dkplayer / file-chooser 的 R 资源）。
- `kotlinOptions.jvmTarget = 1.8`（与 Java 编译目标对齐，避免 kapt 报 JVM target 不一致）。
- `pyramid` / `quickjs` 模块补 `namespace`、compileSdk 提到 36（AGP 8 强制）。
- 移除 manifest 里的 `android:extractNativeLibs`。

### 已知风险

- `dkplayer 3.3.7` 是编译在 media3 1.3 时代的，官方已无更新版本；与 1.11.1 属**跨 8 个大版本**运行，存在 `NoSuchMethodError` 风险，需真机验证播放/切线路/缓存。
- 如果播放异常，回退方案：用 v1.3.1（media3 1.4.1，构建链不变）。

## v1.3.1（关于页显示播放内核版本）

- 关于页在版本号下方新增一行「播放内核：Media3 x.y.z · nextlib x.y.z」，运行时读取 Media3 真实版本，方便确认内核是否已更新。
- 内核版本本身仍为 Media3 **1.4.1**（v1.3.0 已升级），本版只增加可见性，不改播放逻辑。

## v1.3.0（播放内核升级：Media3 1.3.1 → 1.4.1）

- ExoPlayer / Media3 全系（exoplayer、ui、dash、hls、rtsp、rtmp、common）从 **1.3.1 升到 1.4.1**。
- 扩展 `nextlib-media3ext` 0.7.1 → **0.8.2**（对应 media3 1.4.x，播放时画面增强/缩放相关）。
- 构建链未改动（AGP 7.4.2 / Gradle 7.5 / compileSdk 34），自研的 `ExoMediaSourceHelper`、`WarmMediaDataSource`（首片流共享）、`PlaylistFilter`（HLS 去广告）无需改动即可编译通过。
- 依赖解析确认：运行时 classpath 上所有 media3 组件统一为 1.4.1，无版本混用。

## v1.2.3（修复手机网页推送配置不生效）

- **根因**：`/action` 推送只是往 EventBus post 事件，而唯一声明了 `@Subscribe` 的 `ApiDialog` 从未 `EventBus.register(this)`，事件无人接收被静默丢弃——所以手机上点了保存，App 里毫无变化。
- 新增 `ApiPushReceiver`，在 App 启动时全局注册：配置地址 / 直播 / EPG / 代理四类推送都会落库，随后延迟 1.5 秒重启生效（连续推送只重启一次）。
- `ApiDialog` 同时注册 EventBus，推送值会实时回填到输入框；关闭时注销。
- 点播地址推送空值 = 回退内置默认配置。

## v1.2.2（修复局域网打不开配置页）

- **根因**：`RemoteServer` 从上游 v1.0.20 起只绑定 `127.0.0.1`，局域网设备根本连不上，二维码扫出来必然打不开。
- 改为绑定全部网卡；访问控制仍由 `isPrivateClient()` 把关（只接受回环 / 私有网段 / 链路本地地址，公网 IP 一律 403）。
- 修复局域网地址探测：原先只看 `WifiManager`（有线盒子恒为 0），回退分支只认 `eth\d+` / `wlan0`，取不到就返回 `0.0.0.0`。现在优先用系统「当前活动网络」的链路地址，再回退遍历网卡并跳过 tun/docker/veth/rmnet/p2p，优先私有网段。
- 打开配置页时若服务未启动会自动拉起；地址不可用时不再画二维码，改为明确提示。

## v1.2.1（修复只改直播源保存不成功）

- **修复**：配置弹窗先回调再写库，调用方在回调里重启进程（`Process.killProcess`），导致排在后面的直播地址 / EPG / 代理字段被丢弃——表现为「已有点播源时，单独改直播源保存不生效」。
- 现在先把所有字段无条件落库，最后才回调并重启。
- 点播配置地址留空 = 回退内置默认配置（删除该键，而不是写入空串）。

## v1.2.0（升级底座到上游 v1.0.24）

> 底座从 Summer TV v1.0.23 升级到 **v1.0.24**（commit `0e00a75`），品牌与「不内置任何内容源」策略保持不变。

### 随上游带来的

- **4 层内容安全硬拦截**（`ContentSafetyFilter`）：站点黑名单、成人域名、伦理/成人/三级分类与电影解说条目、超短 VOD 假片，覆盖站点加载 / 搜索选源 / 流探测 / 播放层。
- 修复小米电视等设备主界面双返回无法退出（2 秒内第二次返回直接退出）。
- 片源页与详情页新增「‹ 返回」按钮。

### 本分支的处理

- **不启用上游的「云端配置静默热更新」**：本分支不拉取任何远程配置，配置只来自内置空壳或用户手动填写（关于 → 配置地址）。
- 移除异常源 `myzy` 的黑名单规则保留在 `ContentSafetyFilter` 中生效。
- 保留 v1.1.0 的全部播放体验修复：优选超时 12s / 部分匹配 6s、搜索线程 12、海报所属站点兜底、详情页自动起播、失效线路回退。

## v1.1.0（自动起播与优选链路修复）

> 同步上游 Summer TV v1.0.24 之后仍保留的播放体验修复（本分支在 1.0.23 基础上独立实现）。

### 单击海报：更快、更少绕路

- **优选超时放宽**：总超时 5.5s → **12s**，部分匹配接受 3.2s → **6s**。上游站点搜索单次连接超时 2.8s、读取超时 3.8s，原来的 5.5s 经常在搜索结果回来之前就到期，导致明明有可播源却降级。
- **搜索线程 6 → 12**：32 个站点一轮内全部发出，结果回来更快。
- **降级顺序改为「优先回自己的站点」**：优选失败时，先打开海报所属站点的详情页；其次打开跨站搜到的同名结果详情页；只有一条结果都没有才回落到聚合搜索页。
- **详情页直接起播**：海报点进去的详情页（含多集 / 多线路场景）加载完立即起播第一集；有观看历史则续播上次那集/那条线路。
- **线路失效兜底**：历史记录里的线路在当前站点已不存在时，自动回退到第一条有剧集的线路，不再出现「点了没反应」。

## v1.0.0（星河 TV 首个版本）

> fork 自 [10000ge10000/Summer-Tv](https://github.com/10000ge10000/Summer-Tv) v1.0.23，AGPL-3.0。
> 版本号独立重置，与上游版本线不再对应。

### 品牌

- 应用名 Summer TV → 星河 TV / Star River TV；`applicationId` `com.yiwan.tv` → `com.starriver.tv`
- 主色夏日珊瑚橙 `#FF8A50` → 星蓝 `#6C8CFF`，标志矢量图改为「星蓝播放三角 + 四芒星」
- 重绘 512×512 启动图标与 1280×720 电视 banner，由 `tools/brand/gen_art.py` 生成（纯 Python，无 Pillow 依赖）
- 根工程名 YiWanTV → StarRiverTV；产物名改为 `StarRiverTV-v<版本>-<变体>.apk`
- 海信变体包名 `com.github.hisense.osc.tk` → `com.starriver.tv.hisense`

### 内容源：全部清空

- **移除硬编码的第三方配置地址**（`App.java` 的 `DEFAULT_API_URL`，上游每次启动强写回，用户无法更换），改为空字符串
- **移除远程直播源拉取**：`ApiConfig` 里的 3 个 `iptv-api` 镜像、`REMOTE_LIVE_CACHE_FILE`、`refreshRemoteLiveCache()` / `requestRemoteLive()` / `isValidRemoteLive()` 全部删除
- **清空内置配置**：`res/raw/default_config_fast.json` 里的 32 个点播站点、2 个解析接口、7 个 flags、`drpy.jar` 远程地址与 9 个候选镜像全部移除
- **删除打包直播源**：`user_result.m3u`(186 频道)、`verified_live_fallback.m3u`(69)、`live_curated.m3u`(3) 及 `LiveRepository.readRaw()` 一并删除
- 移除 `migrateSimplifiedSettings()` 里对 `API_URL` / `LIVE_URL` 的强制重置 —— 那是为「默认值即第三方服务」设计的，我们的默认值是空、配置由用户填，任何迁移都不能清掉它

### 恢复配置入口

- 「关于」页新增 **配置地址** 按钮，复用上游原有的 `ApiDialog`（配置地址 / 直播地址 / EPG / 代理 + 局域网推送二维码）
- 确认后 `DefaultConfig.restartApp()` 整进程重启，配置、直播列表、首页缓存全部按新配置重建
- `LiveRepository` 新增「用户填写的直播地址」（`HawkConfig.LIVE_URL`）作为来源，让弹窗里的直播地址输入框真正生效

### 商业化层：整体移除

- 删除 `commercial/` 下的 `CommercialConfigRepository`、`CommercialHttp`、`CommercialSecurity`（含证书钉扎）、`RemoteAdProvider`、`QueuedAnalyticsProvider`、`AdSlot`、`AdProvider`、`AnalyticsEvent`、`AnalyticsProvider`、`CommercialConfigEnvelope`，以及 3 个对应测试类
- `MonetizationManager` 改为**空实现**：同名方法保留（让上游 15 处调用点继续编译），但不发网络请求、不采集数据、不渲染广告，`analyticsAllowed()` 恒 `false`
- `commercial_config_url` / `commercial_config_public_key` 字符串清空；「关于」页移除匿名统计开关

### 更新检查

- `update_check_url` 清空，首页静默检查直接返回、不联网
- 「检查更新」在无渠道时提示「本版本未配置更新渠道」，不再走空地址后谎报「已是最新版本」

### 文档

- 重写 `README.md`（配置方式、构建步骤、踩坑备忘）与 `NOTICE.md`（上游谱系、改动清单、AGPL 源码义务）
- `about_content`（中英）按实际行为重写：不内置内容源、无广告、无统计

---

## 上游历史（Summer TV）

## v1.0.26（2026-12-06）

> 签名证书与 v1.0.19 – v1.0.25 相同，已有设备可直接覆盖升级。最低系统要求：Android 5.0+（API 21+）。

### 安全与核心修复

- **全链路成人内容硬过滤（#17）**：将 `ContentSafetyFilter` 下沉至 `SourceViewModel` 公共解析层及搜索/快搜入口，自动剔除采集站中的伦理、理论片、港台三级、日本/韩国/西方伦理、里番动漫、写真热舞等成人分类及条目，堵死搜索与列表漏网。
- **修复多季剧搜索串片与无关兜底污染（#18）**：新增 `EpisodeMatcher` 多季双词检索与相关度硬过滤，搜「怪奇物语第二季」等带季号剧集时不再混入采集站兜底吐出的无关最新列表或其他季条目。
- **修复搜索结果无法点击问题**：移除文字搜索列表子项的焦点吞噬属性，统一 `TvRecyclerView` 与适配器点击回调防重入，并保持全局搜索原横屏默认样式。
- **首页顶栏分类冷启动秒出**：顶栏豆瓣解耦分类（首页 / 电影 / 剧集 / 综艺 / 动漫 / 纪录片）冷启动即刻渲染，不再等待采集站首源回调，彻底避免弱网或首源异常时看不到分类。

### 功能与体验升级

- **重新开放「自定义配置源」与「恢复内置默认源」（#2 / #5 / #6 / #11）**：保持首页极简不动，在「关于」页新增自定义源入口（支持手动填写与局域网扫码推送）及一键恢复内置默认源按钮。
- **搜索/片源清晰度角标与高清早停（#8）**：卡片角标直接展示首片实测清晰度（`4K` / `1080P` / `720P`），按清晰度与试播测速综合排序，凑够 5 个 1080P+ 可用源自动早停以提速省流。

## v1.0.25（2026-12-04）

> 签名证书与 v1.0.19 – v1.0.24 相同，已有设备可直接覆盖升级。

### 兼容性与 Bug 修复

- **修复 Android 5.x（API 21/22）老电视移动焦点闪退（#13）**：`PosterFocusController` 兼容 API 23 以下设备，改为显式调用 `FrameLayout.setForeground`，彻底解决老电视按方向键触发 `NoSuchMethodError` 崩溃的问题。
- **开启 `coreLibraryDesugaringEnabled true`（#12）**：引入 `desugar_jdk_libs:2.0.4`，增强当贝 F1 等老系统设备的播放与标准库兼容性。
- **修复电视端详情页按 OK 误退回首页问题**：详情页与聚合片源页顶部「‹ 返回」按钮改为仅响应触屏点击、不抢占遥控器方向键焦点，确保进入详情页后初始焦点稳稳落在「播放」按钮上。

### 体验增强

- **记忆上次播放倍速（#7）**：调整播放倍速后自动持久化保存，切换下一集或打开新影片自动沿用上次倍速，无需重复调节。
- **手机端搜索页支持竖屏**：非电视设备进入搜索页允许竖屏并自动切换纵向布局（隐藏电视虚拟键盘与侧栏），提升手机竖屏输入与浏览体验；电视端保持原三栏横屏不变。
- **剧集分类新增「泰剧」「海外剧」（#15）**：顶栏「剧集」子分类补充泰剧与海外剧标签。

## v1.0.24（2026-12-01）


### v1.0.24（2026-12-01）

- 移除异常第三方源 `myzy` 并上线 4 层内容安全硬拦截（站点黑名单 / 成人域名 / 伦理成人分类与电影解说 / 超短 VOD 假片）。
- 云端配置静默热更新（本分支不启用）。
- 修复小米电视等设备主界面双返回无法退出；片源页与详情页新增返回按钮。

### v1.0.23（2026-11-30）

> 签名证书与 v1.0.19 – v1.0.22 相同，已有设备可直接覆盖升级。

### 新增与体验升级

- **HLS 强证据去插播广告（`PlaylistFilter`）**：引入 8 类高风险清单前置守卫、5 类强证据（`CUE-OUT..CUE-IN`、`# ppvod-ad-injected`、强广告路径前缀、实测非均等时长指纹、`foreign` 非主目录短块）、15% / 90s 双重安全熔断上限以及 AES-128 隐式 IV 修复，支持无误伤精准切除博彩插播广告。
- **首片流共享（探完直接喂给播放器）**：新增 `SharedSegmentStream`、`WarmMediaCache` 与 Media3 自定义 `WarmMediaDataSource`，打通探源预热清单、16B 密钥与首片流到播放器的零重拉接管，显著压低起播耗时；同步修复 `ExoMediaSourceHelper` 反射污染单例 Header 隐患。
- **首片 SPS 真实画质解析 + 旁路由 FakeIP 优化**：探源阶段从首片 TS/MP4（支持 AES-128 前段解密）直接解码 H.264/HEVC SPS 真实分辨率，识破虚标 1080P 枪版源并给高清候选留竞速窗；网络层检测到系统 DNS 返回 `198.18.0.0/15` 透明代理 FakeIP 时自动按需通过阿里/腾讯直连 IP DoH 解析国内 CDN，直连失败自动回退系统代理（跳过内网、GitHub 更新与自建安全通道）。
- **站点分级熔断 + 作品级错配排除 + 年番集数精准匹配**：`SiteQualityStore` 区分搜索短冷却与播放阶梯冷却并接入画质加权；播控栏新增遥控器可达的「播错了」按钮，仅记录本机作品级错配排除（`WorkExclusionStore`）并立即换源，不连累站点全局熔断；`EpisodeMatcher` 实现多季隔离与长篇年番集数区间双向对齐。
- **首页与全站分类解耦无限浏览**：首页固定为豆瓣电影 + 电视剧双通道无限流（剔除动漫/综艺/纪录片，不再被旧版站点推荐锁死 20 条）；顶栏「电影 / 剧集 / 综艺 / 动漫 / 纪录片」及全部子分类统一解耦为豆瓣高质量片库无限翻页，修复电影「热播推荐」无法无限下滑问题；取消点击「首页」与菜单键弹出切换数据源弹窗，改为启动时后台自动优选最快健康列表源。

### v1.0.22（2026-11-27）

> 签名证书与 v1.0.19 – v1.0.21 相同，已有设备可直接覆盖升级。

### 修复与优化

- **修复电视端切换子分类自动跳去「搜索」的问题**：将子分类栏 `SubCategoryAdapter` 改为稳定 ID + 局部 payload 刷新，关闭 ItemAnimator 并在切换加载期间主动守护焦点，彻底避免焦点丢失回退到左侧导航栏「搜索」；仅在首个子分类按左键时才切向左侧栏，对已选中子分类再次按确认键直接进入下方海报网格。
- **分类与首页海报网格升级为一屏完整两排（5 列 × 2 排）**：海报封面尺寸调整为 `178×226mm`、收紧子分类栏与网格顶边距及行间距，16:9 电视一屏内可完整呈现两排共 10 张海报及完整标题与副标题，并同步更新加载骨架屏为 5 列对齐。

### v1.0.21（2026-11-25）

> 签名证书与 v1.0.19 / v1.0.20 相同，已有设备可直接覆盖升级；新增 64/32 双架构通用包以解决索尼等 64 位 Android TV 安装失败问题。

### 安装包

- `SummerTV-v1.0.21-universal.apk`：电视/手机通用版（内置 `arm64-v8a` + `armeabi-v7a` 双架构，推荐索尼、小米、当贝等所有主流电视及手机优先安装）。
- `SummerTV-v1.0.21-phone-arm64.apk`：纯 64 位精简版（`arm64-v8a`）。
- `SummerTV-v1.0.21-tv-armv7.apk`：32 位兼容版（`armeabi-v7a`）。
- `SummerTV-v1.0.21-tv-hisense-armv7.apk`：海信电视专用版（独立包名 `com.github.hisense.osc.tk`）。

### 新增与体验升级

- **64 位电视安装兼容**：新增 `universal` 双架构构建变体，并为 `android.hardware.wifi`、`android.hardware.screen.landscape` 显式声明 `required="false"`，解决仅支持 64 位或无内置 Wi-Fi 特性声明的 Android TV（如索尼电视）安装失败问题。
- **智能筛选可播源**：新增轻量流探测（HLS 索引与首分片探测、直链范围探测、10 分钟内存缓存）与站点连续失败 6 小时短期熔断机制；手动搜索与长按海报进入的聚合搜索页默认开启「仅看可播」，后台边测边流式显示可用结果，顶部支持一键切回「全部源」。
- **单击海报无感优选直达**：首页精选与分类页单击海报后自动在后台并发聚合并优选可播源——单集电影直接全屏起播，多集剧集/综艺/动漫直接进入预加载好的优选详情页（并后台隐藏失效线路），历史记录继续观看直接续播；长按海报保留进入聚合搜索页手动选源。
- **全站界面美化与对比度修正**：统一全应用 `st_*` 深色大屏视觉体系与高亮文字对比度（珊瑚橙主按钮配深棕黑字、当前播放集聚焦白底黑字）；首页左上角品牌标志合并为一体聚焦胶囊；修复快速搜索与直播密码弹窗深底黑字、详情页背景遮挡流光以及搜索键盘/关于页底部裁切问题。

### 修复

- **老旧电视/盒子播放黑屏兼容修复**：默认渲染改为 `SurfaceView`、关闭与 `TextureView` 冲突且易导致老芯片黑屏的 Exo `Tunneling` 模式、默认启用内置 FFmpeg 扩展软解回退（`NextRenderersFactory` + `setEnableDecoderFallback(true)` + 硬解优先）；新增解码失败/有声黑屏自动降级自愈（`Exo+Surface` → `Exo+Texture` → `Exo软解` → `系统播放器`）并自动记住本机最佳模式；清理播控栏失效的 IJK/阿里假选项并补齐「Exo软解」与 `Surface/Texture` 渲染切换（切换后同步记为本机默认）。
- 修复 R8 混淆对 Gson `TypeToken` 匿名子类执行水平类合并导致首页分类解析静默失败、顶栏只剩「首页」的问题，补充 `TypeToken` 与相关 JSON 模型类的混淆保留规则并增加异常日志。

### v1.0.20（2026-11-11）

> 针对 v1.0.19 在部分手机上被 Play 保护机制拦截的问题，去掉了几项容易被判为风险的能力。
> 签名与 v1.0.19 相同，可直接覆盖安装。

- 在线升级只做提醒：发现新版本后弹窗说明更新内容，点「去下载」用浏览器打开下载地址（GitHub 不通时走加速镜像）。应用不再自行下载、安装 APK，也不再申请「安装未知应用」权限。
- 移除内置的局域网 HTTP 服务（AndServer）及手机扫码推送、远程搜索功能；搜索页「远程」键改为「清空」，详情页「推送」按钮隐藏。内部代理服务只监听本机 127.0.0.1。
- 删除未使用的 root shell 工具类。
- 首次启动增加「使用前请阅读」声明，需同意后才能使用；可在「关于 → 使用声明」重新查看。
- 修复升级等提示弹窗文字太暗看不清的问题。

### v1.0.19（2026-11-09，首个公开发布版）

> **更换了发布签名**：旧发布密钥口令遗失，自本版起使用新证书
> （SHA-256 `46:03:09:88:0A:AC:C9:C4:D5:D4:DC:40:D1:60:B8:1B:62:7F:58:05:45:BD:DB:5A:42:2A:62:13:56:DD:FE:C4`）。
> 已安装 v1.0.15 / v1.0.16 正式包或 v1.0.18 测试包的设备**需先卸载旧版再安装**（历史与收藏会丢失），之后的版本可在线覆盖升级。

### 安装包

- `SummerTV-v1.0.19-phone-arm64.apk`：手机版（64 位）。
- `SummerTV-v1.0.19-tv-armv7.apk`：电视通用版（armeabi-v7a），32 位与 64 位 ARM 电视、盒子都能安装，32 位手机也可用。
- `SummerTV-v1.0.19-tv-hisense-armv7.apk`：海信电视专用版（独立包名 `com.github.hisense.osc.tk`），通用版装不上时再用。
- 最低系统 Android 5.0。

### 主要变化（相对 v1.0.15/16）

- 全新界面：全屏今日精选（每日一换）、左侧导航（搜索 / 历史 / 收藏 / 直播）、滑动时顶栏自动隐藏、开屏动画。
- 播放：可播源排前、失败自动换线路和换源，起播更快。
- 直播：分组重写、新增经测试的内置源（只增不删）、换台与回看缺陷修复。
- 设置页移除，点左上角 Summer TV 标志进入「关于」。
- 在线升级：启动静默检查 GitHub Releases，后台下载并校验后提示安装；连不上 GitHub 时自动走国内加速镜像。
- 匿名统计默认开启，可在「关于」中关闭。

### v1.0.18（未公开发布，内容并入 v1.0.19）

> 本版基于 `release/v1.0.17` 基线重建：回退了 dev 线上"默认配置改服务端下发"的试验性改动
> （该改动令新装机对服务端形成硬依赖，离线首启无内容源、冷启动强制联网最长挂 10-20 秒），
> 并将项目全面更名为 Summer TV。详见 ops 仓库 `docs/code-review-2026-08.md`。

### 品牌

- **全面更名 Summer TV**。应用名、关于页、设置页标题、README/NOTICE、9978 本地推送页、
  构建产物命名同步更新；applicationId 保持 `com.yiwan.tv` 不变，存量设备覆盖升级链路不受影响。
- **重绘启动图标与 TV banner**：电视机 + 夏日太阳 + 海浪的扁平风格，暗底暖色。
- **新增"夏日"主题并设为默认**（日落珊瑚橙 `#FF8A50`），原"奈飞"主题仍可在设置中选用。

### 修复

- 自定义配置地址不含协议头时拼接错误（`configUrl` 误用空变量，改为 `apiUrl`），
  此前非 http 非 clan 开头的地址必然请求失败。
- 移除阿里云播放器编译依赖（native 库未打包、设置项已删，纯死重）；
  `updateCfg` 另一重载补上不可用播放类型的回退保护，历史记录残留 `pl=3` 时回退 Exo。
- 商业配置刷新标志补 `volatile`（主线程与网络线程并发读写可能导致重复刷新）。
- `ApiConfig` 中 6 处 `System.out.println` 改为统一日志。
- **jar 校验失败的启动提示静默化**：spider jar 的 md5 强校验照常工作（删除拒载并记日志），
  但不再在冷启动时弹 Toast——加载失败不可由用户补救且不影响 JSON 源使用，
  弹提示只会每次打扰（2026-08-22 真机反馈）。

### 工程与服务端（ops 仓库同批）

- 服务端：GET 端点限流、admin 连续失败锁定来源 IP、恢复最小访问日志、
  数值环境变量启动校验、建库 DDL 移出请求热路径、compose 端口映射修正、基础镜像 pin digest。
- 工具链：凭据扫描范围扩至服务端/工具/文档/CI，发布脚本对成品 APK 增加扫描闸门，
  CI 修复 submodule 接入并新增服务端测试与镜像构建步骤。
- 服务端新增 pytest 测试套件（16 例），App 侧保留 v1.0.17 后新增的 7 个纯逻辑测试类。

### v1.0.17（未发布）

### 安全

- **移除第三方付费 IPTV 订阅凭据**。`res/raw/default_live.m3u` 的 359 行中有 179 行
  包含两个第三方账号的 `userid` / `sign` / `auth_token`，随已签名 APK 分发。
  该文件及其在 `ApiConfig` 中的引用、`App` 中的明文常量已全部删除。
- **清除本机残留**。旧版把含凭据的完整地址写入 Hawk，而原迁移逻辑用精确字符串比对，
  只覆盖第一个账号且随后会把旧值写回。改为按 host 匹配清除，并一次性清理直播缓存文件。
- 服务端 admin 接口加令牌鉴权，上报接口加体积上限与限流；容器改非 root 运行，
  端口改绑回环，强制由 TLS 反代前置。
- 准备商业客户端的双 pin 证书校验机制；当前与备用 pin 均为空时保持默认关闭，
  不填入未经人工确认的真实 pin。轮换步骤见 `docs/CERT-PINNING.md`。

### 新增

- **匿名统计的用户同意开关**（设置 → 匿名统计）。默认关闭；未开启时不采集、不入队、
  不上报，服务端配置无法绕过。首次开启前会说明采集范围，关闭时立即清空未发送队列。
- **修复统计与广告管道**。此前 `AdSlot` 与 `AnalyticsEvent` 缺少序列化注解，
  release 混淆后字段名被改写，服务端取值全部落空并整条丢弃——这意味着
  v1.0.16 及更早版本从未成功上报过任何事件，广告位也从未展示。
- **补齐播放埋点**。服务端日报一直在统计播放成功率，但客户端从未产生对应事件，
  该指标此前恒为 0。
- **应用内更新**。本应用不经应用商店分发，此前没有任何触达存量设备的手段。
  新增版本检查、下载、校验与安装引导。下载走独立 HTTP 客户端与系统信任链，
  完成后校验 SHA-256，并在安装前比对下载包与已安装应用的签名证书。
- **崩溃日志落盘**。未捕获异常的堆栈保存到应用私有目录，保留最近 20 份，不自动上传。

### 修复

- **恢复自定义配置中的 csp 爬虫源**。此前 spider 字段被强制置空、QuickJS 初始化被移除，
  导致依赖它们的站点搜索与详情返回空结果且无任何提示。现已恢复，QuickJS 改为按需初始化。
- **强制校验远程 jar**。此前声明的 md5 只用于判断本地缓存能否复用，新下载的 jar
  一律无条件加载执行。现在声明了 md5 就必须匹配，否则删除并放弃加载。
- **移除快速搜索的第三方分词调用**。原实现把片名明文发往 api.yesapi.cn 并携带
  硬编码密钥，改为本地生成候选关键词，无网络请求。
- **播放器选项与实际能力对齐**。IJK 与阿里云播放器的 native 库未随包分发，
  选中即崩溃；现已从设置中移除，并为选中它们的老用户迁移到 Exo。
  同时恢复了 QuickJS、FFmpeg 音频解码与 RTMP 的 native 库——这些在此前版本中
  同样不可用，只是无声失败。APK 由 10.2MB 增至 14.6MB。
- **直播不再无条件覆盖 User-Agent**。该写法原为适配已移除的内置源，
  却使配置中的 livePlayHeaders 失效，导致用户自有的需特定 UA 鉴权的直播源拉流失败。
- **首页广告位不再下推布局**，且仅在有跳转地址时才进入遥控焦点链。
- **本机 9978 服务收口**。该服务用于局域网推送，此前监听全部网卡且无鉴权，
  可读写外部存储。改为只接受来自私有网段的请求——局域网推送照常，
  设备拿到公网地址时不再对外可达。
- **修复路径穿越**。zip 解压与 `/file/` 读取均直接拼接路径，条目名或 URL 片段
  含 `../` 时可写入或读取目标目录之外。现统一校验规范化路径未逃出根目录。
- **直播线路改为按频道记忆**。此前是单一全局索引，为某个卡顿频道换线路会连带
  改掉所有频道各自的线路，而线路序号在频道之间并无对应关系。

- **恢复设置页配置入口**。此前配置地址整行被隐藏，而全应用唯一的配置对话框调用点
  就在其中，导致用户无法添加或更换配置。历史记录与备份恢复入口一并恢复。
- **无配置时给出指引**。此前直接进入空首页只显示"没找到数据"，用户无从判断原因；
  现在会提示并可直接跳转设置页。
- release 构建缺少签名配置时直接失败，不再静默产出未签名包。
- 产物文件名按实际签名状态区分 `signed` / `unsigned`，此前未签名包也被命名为 signed。
- 关于页版本号改为运行时读取，不再依赖手改字符串。

### 文档

- README、NOTICE、关于页全面重写，使表述与实际行为一致。
  此前声称"默认不内置内容源""不采集或上传观看记录、搜索记录"，与实现不符。
  现已如实披露内置的默认配置范围、自建统计的采集字段、以及快速搜索的第三方分词调用。

---

## 历史版本说明

v1.0.15 与 v1.0.16 期间的多个变体（`playback-fixed`、`embedded-live`、
`updatable-live`、`vod-exo-live-system`、`live-order-source-fix`，以及 SummerTV 品牌包）
均由临时手工修改源码后出包，**没有对应的提交或标签，源码状态已无法回溯**。

因此不为这些产物补打标签——清洗后的代码树并非它们的对应源码，贴同名标签属于不实标注。
已知差异记录于此，作为唯一可靠的说明。

2026-07-27 复核结果：在 `snapshot/pre-sanitize` 与 `release/v1.0.17` 的源码和提交历史中，
没有找到这些变体名称对应的源码、构建参数或提交；当前 `app/build.gradle` 也只有
`abi × brand × mode` 八个通用变体。ops 仓库 `release/` 中的 APK 文件名只能证明产物存在，
不能证明其源码差异，因此本轮不臆造 `productFlavor` 参数，也不为历史包补打标签。

这些版本共同的已知问题：

- 内含第三方付费订阅凭据（见上方 v1.0.17 安全条目）
- 设置页配置入口不可达，用户无法更换配置
- 无自更新通道，无崩溃日志
- 统计与广告管道因 R8 混淆改写字段名而端到端失效，从未成功上报过事件

**若你持有 v1.0.15 或 v1.0.16 的安装包，请勿继续传播。**

v1.0.15 与 v1.0.16 的全部变体共用同一签名证书与包名 `com.yiwan.tv`，
因此单个 v1.0.17 安装包可覆盖升级所有这些版本。SummerTV 品牌的用户升级后，
桌面显示名会变为「10000 TV」。
