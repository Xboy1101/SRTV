package com.github.tvbox.osc.update;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 更新描述文件 update.json 的结构（由 release.sh 在每次发版时生成，提交到仓库根目录）。
 *
 * <p>同一版本有多个构建变体（abi × brand × mode），{@link #apks} 以 BuildConfig.FLAVOR
 * （如 arm64GenericNormal）为键给出各自的下载地址和 SHA-256；顶层 apkUrl / sha256
 * 仅作兼容旧格式（无 apks 的单 APK 清单）的兜底。
 *
 * <p>每个构建变体可配置多个 HTTPS APK 下载地址（{@link Asset#mirrors}）：首选地址失败或
 * 太慢后可切换到 Gitee、对象存储或其他自有镜像（切换逻辑在 {@link UpdateDownloader}）。
 *
 * <p>字段显式带 {@link SerializedName}，保证 JSON 字段名稳定，不依赖 Java 字段名或混淆配置。
 */
public class UpdateInfo {

    @SerializedName("versionCode")
    public int versionCode;

    @SerializedName("versionName")
    public String versionName;

    @SerializedName("apkUrl")
    public String apkUrl;

    /** APK 的 SHA-256，十六进制小写。 */
    @SerializedName("sha256")
    public String sha256;

    @SerializedName("forceUpdate")
    public boolean forceUpdate;

    @SerializedName("releaseNote")
    public String releaseNote;

    /** 旧格式/顶层 APK 的备用完整下载 URL（不是 URL 前缀）。 */
    @SerializedName("mirrors")
    public List<String> mirrors;

    @SerializedName("apks")
    public Map<String, Asset> apks;

    /** 当前构建变体实际可用的备用下载 URL（selectVariant 后填充）。 */
    public transient List<String> apkMirrors = new ArrayList<>();

    public static class Asset {
        @SerializedName("url")
        public String url;

        @SerializedName("sha256")
        public String sha256;

        /** 该构建变体的备用完整下载 URL。 */
        @SerializedName("mirrors")
        public List<String> mirrors;
    }

    /**
     * 按当前构建变体挑出对应安装包。
     *
     * <p>清单只发布 universal 两个变体时，其他 abi 的同 mode 变体兜底到 universal 同 mode 包
     * （universal 含 arm64/armeabi，能覆盖安装）；不能让 python 变体落到顶层 normal 包
     * （会丢 Python 运行时）。hisense 变体 applicationId 不同，通用包装上是另一个应用、
     * 永远更新不完，没有对应资产时直接判无效、不提示更新。
     *
     * <p>多变体清单缺少当前 flavor（且无 universal 同 mode 兜底）时不能退回顶层 APK
     * （通常是标准版），避免安装错构建；只有旧式单 APK 清单（无 apks）才使用顶层字段兜底。
     * 备用地址只取所选变体自己的 mirrors，不能把顶层（通常是标准版）的镜像误附给
     * Python/其他变体——不同 APK 必须分别维护同字节镜像，并使用各自 SHA-256。
     */
    public void selectVariant(String flavor) {
        // 顶层兜底字段也先去空白：清单手写/脚本生成时带空格不该让 isValid 误判无效
        if (apkUrl != null) apkUrl = apkUrl.trim();
        if (sha256 != null) sha256 = sha256.trim();
        apkMirrors = new ArrayList<>();
        if (apks == null) {
            // 旧式单 APK 清单：顶层 mirrors 与顶层 apkUrl 属于同一个文件。
            apkMirrors = copyHttpsUrls(mirrors);
            return;
        }
        Asset asset = flavor == null ? null : apks.get(flavor);
        if (asset == null && flavor != null && !flavor.contains("Hisense")) {
            if (flavor.endsWith("Python")) {
                asset = apks.get("universalGenericPython");
            } else if (flavor.endsWith("Normal")) {
                asset = apks.get("universalGenericNormal");
            }
        }
        if (asset != null && asset.url != null && asset.sha256 != null) {
            apkUrl = asset.url.trim();
            sha256 = asset.sha256.trim().toLowerCase(java.util.Locale.ROOT);
            apkMirrors = copyHttpsUrls(asset.mirrors);
            return;
        }
        apkUrl = null;
        sha256 = null;
    }

    public boolean isValid() {
        return versionCode > 0 && isHttpsUrl(apkUrl) && isSha256Hex(sha256);
    }

    static boolean isHttpsUrl(String value) {
        if (value == null || !value.startsWith("https://") || value.length() <= 8) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) return false;
        }
        return true;
    }

    private static List<String> copyHttpsUrls(List<String> values) {
        List<String> result = new ArrayList<>();
        if (values == null) return result;
        for (String value : values) {
            // 与顶层字段一致先去空白，再按 HTTPS-only 过滤、去重
            String trimmed = value == null ? null : value.trim();
            if (isHttpsUrl(trimmed) && !result.contains(trimmed)) result.add(trimmed);
        }
        return result;
    }

    private static boolean isSha256Hex(String value) {
        if (value == null || value.length() != 64) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
                return false;
            }
        }
        return true;
    }
}
