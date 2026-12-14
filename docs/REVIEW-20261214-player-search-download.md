# Star River TV v2.3.17：播放器、搜索与下载链路复核

- 审核日期：2026-12-14
- 本次依据：用户上传的源码快照 `v2.3.17` / `versionCode 53`（提交标识 `60b8ef410dc4`）。本报告不代表已重新拉取并验证 GitHub 实时分支。
- 范围：IJK / Exo 播放器请求与代理、普通搜索与快捷搜索、应用内 APK 更新下载、发布脚本与国内下载托管配置。

## 结论摘要

本轮修复集中在搜索任务收尾、播放器请求头与 SOCKS 代理容错，以及应用更新下载链路。下载器现在支持配置多个完整 HTTPS 镜像地址、Range 断点续传、断点异常后从头重试、SHA-256 校验和速度/剩余时间展示；配置镜像会先于 GitHub 公共代理尝试。

当前源码没有独立的“影视离线下载管理页面”。本轮所称的下载界面，是应用更新流程中的 APK 下载进度弹窗；项目中的迅雷/P2P SDK 相关逻辑不等同于一个独立的影视下载管理 UI。

## 发现与修复

### 1. 播放器

- IJK 自定义请求头：原实现对累积 headers 在循环中重复设置；`User-Agent` 只识别精确大小写。现改为大小写无关提取 `User-Agent`、清理非法头名称与换行字符，并一次性设置完整 headers。
- Exo SOCKS 代理回退：原配置解析对畸形地址容易中断后续备用代理。新增 `SocksProxyAddress`，校验端口、支持 `[IPv6]:port`，无效配置跳过并继续尝试后续代理。
- SOCKS 地址使用未解析地址对象，避免在播放器错误回调线程中先做代理主机 DNS 解析。
- 已静态检查 `PlayFragment` 销毁视图时停止解析、关闭播放器和关闭弹幕执行器的流程；仅靠源码不能证明不同电视芯片上的解码、HDR/DV、音轨和字幕兼容性，仍需真机验证。

### 2. 搜索界面

- 第三方 type-3 Spider 搜索从无界线程池改为固定 8 个工作线程、48 个排队任务的有界池，防止慢/不响应中断的爬虫令电视盒子线程数持续增长。
- type-3 搜索等待上限调整为 10 秒，为页面 12 秒搜索截止留出收尾时间；超时和线程中断时取消 `Future`，中断时恢复线程中断标记。
- 线程池满、站点任务异常或快捷搜索任务被拒绝时，统一发出搜索完成事件，避免计数器无法归零、页面长时间停留在加载状态。
- 搜索池有界化意味着极慢或数量过多的站点会被跳过并完成本轮计数；这是用有限设备资源换取界面可恢复性，不表示每个第三方站点都能保证返回结果。

### 3. 应用更新下载界面

- 更新清单支持顶层旧格式 `mirrors`，以及每个 `apks.<flavor>.mirrors` 的完整 HTTPS 备用 URL。
- 选中具体构建变体后只使用该变体自己的镜像；如果多变体清单缺少当前 flavor，拒绝退回顶层 APK，避免把标准版装到 Python/其他变体上。
- 下载源顺序改为：主 URL → `update.json` 中配置的自有 Gitee/CDN 备用 URL → GitHub 公共代理候选。Gitee/OSS/CDN 地址不会被错误拼接 GitHub 代理前缀。
- 支持 HTTP Range 断点续传：收到正确的 `206` / `Content-Range` 才续写；服务器返回 `200` 时覆盖旧临时文件从头下载；断点偏移收到 `416` 或范围头不匹配时，清理临时文件并对该源尝试一次完整下载。
- 网络中断时保留 `.part`，换镜像时继续尝试 Range；下载完成后重新计算整包 SHA-256，匹配后才交系统安装器。
- 进度弹窗增加实时下载速度和估算剩余时间；下载器有 256 MiB 文件大小上限。

### 4. 发布脚本

- 上传 APK 后的 `chown/chmod` 从目录通配符改为只作用于本次上传的两个 APK，避免更改服务器目录中其他文件的权限/所有者。
- 下载页更新脚本现在实际使用 `APK_INDEX_HTML` 配置路径，不再读写硬编码机器路径；路径包含空格时也作为单独参数传递。
- 远端更新脚本路径做 Shell 引号处理。
- 配置 Gitee 主源时，在推送更新清单之前检查同版本 tag、同文件名的 Gitee Release 附件是否可访问，避免发布指向尚未上传的死链接。
- `GITEE_RELEASE_BASE_URL` 仅支持 Gitee Release 附件 URL 前缀，格式为 `https://gitee.com/<namespace>/<repo>/releases/download`；脚本会追加 `/v<version>/<filename>`。

## 国内移动网络下载建议

### 当前配置状态

本次源码内的 `update.json` 仍是 `v2.3.17` / `versionCode 53`，主 APK 地址和两个变体地址都指向 GitHub Release；没有真实 Gitee 地址。源码中增加的是镜像能力和发布脚本配置入口，并没有替用户猜测 Gitee 仓库地址或伪造下载链接。

应用更新清单目前仍由 jsDelivr 主地址读取，GitHub Release `latest/download` 作为备用。若 Gitee 只托管 APK、没有托管 `update.json`，这不影响客户端读取小型清单；但实际 APK 下载只有在 `update.json` 的变体 `url` / `mirrors` 配置 Gitee 地址后才会走 Gitee。

### Gitee Release

Gitee 官方附件下载路由为：

`https://gitee.com/<namespace>/<repo>/releases/download/<git_tag>/<attach_file_path>`

要使用当前发布脚本：先在 Gitee 创建与应用版本一致的 Release（tag 形如 `v2.3.18`），上传与发布脚本生成的两个 APK 同名、字节完全一致的附件；再在本机未入库的 `deploy.env` 设置：

`GITEE_RELEASE_BASE_URL=https://gitee.com/<namespace>/<repo>/releases/download`

发布脚本会将 Gitee 设为主源，将 GitHub 对应 APK 设为备用源，并以相同 SHA-256 校验两处文件。当前 Gitee 官方帮助中心注明普通项目单个 Release 附件不超过 100 MB，仓库附件总量不超过 1 GB；若 APK 大于单附件限制，建议直接使用对象存储/CDN，而不是拆分 APK。

### 更推荐的长期方案：对象存储 + 国内 CDN

- 把 APK 放在 OSS/COS 等对象存储，绑定自有 HTTPS 域名并接 CDN；Gitee Release 可以作为国内备用，GitHub 留作源备份。
- 使用带版本号的不可变路径，例如 `/releases/v2.3.18/StarRiverTV.apk`，不要覆盖旧版本文件；缓存时间可以较长，新版本换新路径。
- CDN 开启 Range 回源前，先确认对象存储源站正确处理 `Range` 并返回 `206 Partial Content` 与匹配的 `Content-Range`。若源站忽略 Range 返回 `200`，客户端会从头覆盖下载，不能把该响应当作断点续传。
- 建议对电信、联通、中国移动分别在不同地区实测 DNS、TLS 建连、首字节时间、平均吞吐、断流率和续传成功率。当前没有可用的真实移动网络测速数据，因此本报告不承诺具体提速百分比。

推荐验证命令（替换为真实 APK 地址）：

```bash
curl -sS -L -D - -o /dev/null \\
  -H 'Range: bytes=0-1023' \\
  'https://你的下载域名/releases/v2.3.18/StarRiverTV.apk'
```

检查最终响应为 `206`，并包含 `Content-Range: bytes 0-1023/<文件总大小>`。若 CDN 回源链路出现 `200`、错误的 `Content-Range` 或断点下载超时，应先修复源站/Range 配置，再启用 CDN Range 回源。

## 验证记录

已完成：

- 修改过的 17 个 Java 源码/测试文件通过 JDK 语法解析。
- `UpdateDownloader`、`UpdateInfo`、`UpdateMirrors`、`DownloadRange` 和 SOCKS 地址解析器通过 Java 8 目标的独立编译（Android / OkHttp API 使用编译桩）。
- 8 项纯 Java 下载源、HTTPS/SHA、变体镜像隔离、Range 解析与 SOCKS 地址冒烟断言通过。
- `scripts/release.sh` 通过 `bash -n`；环境变量覆盖、远端路径引用测试通过。
- 发布脚本中的下载页更新代码已用含空格的自定义路径执行，HTML 转义断言通过。
- 发布脚本中的 `update.json` 生成代码已用临时 APK 执行，验证 Gitee 主源、GitHub 备用源和 SHA-256 内容一致。
- 当前源码含 140 个 JUnit `@Test` 用例，分布在 29 个测试文件中。

未完成：

- 完整 Gradle 单元测试和 Android APK 构建未能运行。执行 `./gradlew :app:testUniversalGenericNormalDebugUnitTest --offline` 时，Gradle Wrapper 仍尝试从 `mirrors.cloud.tencent.com` 下载 Gradle 8.7，环境 DNS 返回 `UnknownHostException`；本环境也没有 Android SDK。
- 未在真实电视盒子上验证 IJK/Exo 的具体芯片解码、4K HEVC、HDR/Dolby Vision、音轨、字幕和线路切换。
- 未使用中国移动/联通/电信真实网络对 Gitee 或 CDN 进行吞吐测速。

## 主要变更文件

修改：`SourceViewModel.java`、`SearchActivity.java`、`FastSearchActivity.java`、`IjkmPlayer.java`、`ExoMediaPlayer.java`、`ExoMediaSourceHelper.java`、`UpdateChecker.java`、`UpdateInfo.java`、`UpdateDownloader.java`、`UpdateManager.java`、`UpdateMirrors.java`、`UpdateInfoTest.java`、`UpdateMirrorTest.java`、`release.sh`、`deploy.env.example`、`README.md`。

新增：`SocksProxyAddress.java`、`DownloadRange.java`、`SocksProxyAddressTest.java`、`DownloadRangeTest.java`、`CHINA_DOWNLOAD_ACCELERATION.md`，以及本报告。
