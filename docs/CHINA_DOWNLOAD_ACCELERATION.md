# 国内 APK 下载加速配置（Gitee / OSS / CDN）

## 当前代码的实际状态

应用内更新目前从 `update.json` 读取 APK 地址。原有清单只有 `apkUrl` 或每个构建变体的 `apks.<flavor>.url`，没有 Gitee/OSS 的备用下载地址。因此，即使 APK 已经上传到 Gitee，只要 `update.json` 仍指向 GitHub，客户端就不会自动改走 Gitee。

当前版本增加了 `mirrors` 字段支持。它接受**完整 HTTPS 下载 URL**，不是域名前缀；按配置顺序尝试，失败时继续下一个地址。每个镜像必须提供完全相同的 APK 字节，SHA-256 统一填写同一个值。

## update.json 示例

顶层兼容旧格式：

```json
{
  "versionCode": 54,
  "versionName": "2.3.18",
  "apkUrl": "https://gitee.com/<namespace>/<repo>/releases/download/v2.3.18/StarRiverTV.apk",
  "mirrors": [
    "https://<your-cdn-domain>/releases/v2.3.18/StarRiverTV.apk",
    "https://github.com/<owner>/<repo>/releases/download/v2.3.18/StarRiverTV.apk"
  ],
  "sha256": "<64位小写SHA-256>",
  "forceUpdate": false,
  "releaseNote": "..."
}
```

多 ABI / 品牌 / 模式构建时，必须在每个 `apks.<flavor>` 项内配置该变体自己的备用 URL。顶层 `mirrors` 只用于旧式单 APK 清单，不会被复用到其他构建变体；如果多变体清单缺少当前设备的 flavor，客户端会拒绝下载，而不是退回顶层标准版 APK：

```json
{
  "versionCode": 54,
  "versionName": "2.3.18",
  "apks": {
    "arm64GenericNormal": {
      "url": "https://gitee.com/<namespace>/<repo>/releases/download/v2.3.18/arm64GenericNormal.apk",
      "mirrors": [
        "https://<your-cdn-domain>/v2.3.18/arm64GenericNormal.apk",
        "https://github.com/<owner>/<repo>/releases/download/v2.3.18/arm64GenericNormal.apk"
      ],
      "sha256": "<64位小写SHA-256>"
    }
  }
}
```

请把 `<...>` 替换为真实仓库、域名、文件名和 SHA-256，不能原样使用。当前客户端只接受 HTTPS 下载 URL，并会在安装前校验 SHA-256。

Gitee Release 附件有单文件大小上限；官方帮助中心当前说明普通项目单个附件不超过 100 MB，仓库附件总量也有限制。若某个 APK 超过限制，需要用对象存储/CDN 或其他文件托管作为主下载地址。

## 推荐的国内移动网络方案

1. **主源：自有对象存储 + CDN 加速域名。** 把 APK 放在 OSS/COS 等对象存储，绑定自己的 HTTPS 域名并启用 CDN。用户首次下载时 CDN 回源，后续尽量由边缘节点命中缓存，降低源站和跨境链路压力。
2. **备用源：Gitee Release。** 把相同 APK 再上传 Gitee，作为国内备用或主源。确认 Release 附件 URL 可匿名下载且最终响应不是登录页/HTML 页面。
3. **末级备用：GitHub Release。** 保留 GitHub 作为源文件备份，不建议把未经控制的公共代理当成唯一分发链路。
4. **缓存策略：** 使用带版本号的不可变文件路径，例如 `/releases/v2.3.18/arm64GenericNormal.apk`；成功发布后不覆盖同名文件。可对 APK 配较长缓存时间（例如 30 天），发新版本使用新路径，避免旧缓存与新文件冲突。
5. **Range / 断点续传：** CDN 与源站都需要正确支持 `Range` 请求并返回 `206 Partial Content`、匹配的 `Content-Range`。客户端现已支持断点续传；如果服务器忽略 Range 并返回 `200`，客户端会覆盖临时文件重新下载，避免重复拼接。
6. **移动网络测速：** 分别用中国移动 4G/5G、联通、电信在不同省份测试 DNS、TLS 建连时间、首字节时间、平均吞吐、失败率和断点续传成功率。不要仅凭办公室 Wi-Fi 的一次速度选 CDN。

## 发布前检查清单

- [ ] 每个 ABI / flavor 的文件名与 `update.json` 完全对应。
- [ ] 主源和所有备用源的文件长度、SHA-256 完全一致。
- [ ] 下载 URL 可匿名访问，返回 APK 二进制而非 HTML 错误页。
- [ ] 对 APK 执行 `curl -I`，检查 `Content-Length`、`Accept-Ranges`；再用 `Range: bytes=0-1023` 检查是否返回正确的 `206` 与 `Content-Range`。
- [ ] CDN 对带版本号的 APK 路径缓存时间足够长，源站开启 Range 回源（若所用 CDN 支持）。
- [ ] 用真实移动网络验证 Gitee / CDN / GitHub 每个源；不能把“地址可打开”当成“下载速度稳定”。

## 设计说明

当前下载器按 `update.json` 的 URL 顺序尝试镜像，遇到短暂断流时保留临时文件并尝试 Range 续传；源站不支持 Range 时从头覆盖；下载完成后重新计算整包 SHA-256，匹配才会保存为 APK 并交给系统安装器。进度页显示本次下载速度与估算剩余时间。速度显示是当前下载会话的即时估算，不代表运营商侧的稳定带宽。
