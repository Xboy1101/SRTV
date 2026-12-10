# 发布签名说明

本工程 release 构建**必须签名**，否则构建会直接失败（见 `app/build.gradle` 的
`gradle.taskGraph.whenReady` 检查）。未签名 APK 不能覆盖升级已分发的版本，
所以不要用临时签名补签后发布。

## 方式一：正式签名（发布用）

在 `~/.gradle/gradle.properties` 或环境变量里提供下面四项：

| 配置项 | 说明 |
|---|---|
| `YIWANTV_RELEASE_STORE_FILE` | keystore 文件的绝对路径 |
| `YIWANTV_RELEASE_STORE_PASSWORD` | keystore 密码 |
| `YIWANTV_RELEASE_KEY_ALIAS` | key 别名 |
| `YIWANTV_RELEASE_KEY_PASSWORD` | key 密码 |

四项齐全且文件存在时，release 构建自动用该签名（V1 + V2 + V3 签名开启，
V4 关闭）。**密钥和密码不要写进仓库、不要贴进聊天**，只放在本机
`~/.gradle/gradle.properties` 或 CI 的 secret 里。

## 方式二：未签名构建（仅本地验证用）

确需一个未签名的产物做编译验证时，显式加参数：

```bash
./gradlew -PallowUnsigned assembleUniversalGenericNormalRelease
```

该 APK **不能用于覆盖升级**已安装的正式版，也不要上传发布。

## 构建前置

- JDK 17（AGP 8.6.1 要求；JDK 8/11 会报不支持）。
- Android SDK，需装 `compileSdk 36` 对应的平台与 build-tools。
- Gradle 8.7+（AGP 8.6.1 的最低要求；`gradle-wrapper.properties` 已指向 8.7，
  用 `./gradlew` 即可自动下载）。
- 构建命令（正式发布请用 `scripts/release.sh`，它还会处理归档、上传与更新记录）：

```bash
./gradlew assembleUniversalGenericNormalRelease assembleUniversalGenericPythonRelease
```

产物在 `app/build/outputs/apk/` 下，文件名形如
`StarRiverTV-v2.3.4-release-arm64-v8a-signed.apk`（有签名时后缀 signed，
无签名时为 unsigned）。变体说明：`normal` 是无 Python 版（默认发版用），
`python` 是带 Chaquopy 的版本；`universal` 同时含 arm64-v8a 与 armeabi-v7a，
`arm64` / `armeabi` 是单 ABI 包。
