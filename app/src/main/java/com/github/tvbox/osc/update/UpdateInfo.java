package com.github.tvbox.osc.update;

import com.google.gson.annotations.SerializedName;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 更新描述文件 update.json 的结构。
 * 支持每个构建变体配置多个 HTTPS APK 下载地址：首选地址失败后可切换到 Gitee、对象存储或其他自有镜像。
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

    /** 当前构建变体实际可用的备用下载 URL。 */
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

    /** 按当前构建变体挑出对应安装包；只有旧式单 APK 清单才使用顶层字段兜底。 */
    public void selectVariant(String flavor) {
        apkMirrors = new ArrayList<>();
        if (apks == null) {
            // 旧式单 APK 清单：顶层 mirrors 与顶层 apkUrl 属于同一个文件。
            apkMirrors = copyHttpsUrls(mirrors);
            return;
        }
        Asset asset = flavor == null ? null : apks.get(flavor);
        if (asset == null || asset.url == null || asset.sha256 == null) {
            // 多变体清单缺少当前 flavor 时不能退回顶层 APK（通常是标准版），避免安装错构建。
            apkUrl = null;
            sha256 = null;
            return;
        }
        apkUrl = asset.url;
        sha256 = asset.sha256.trim().toLowerCase(java.util.Locale.ROOT);
        // 有多构建变体时，不能把顶层（通常是标准版）的镜像误附给 Python/其他变体。
        // 不同 APK 必须分别维护同字节镜像，并使用各自 SHA-256。
        apkMirrors = copyHttpsUrls(asset.mirrors);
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
            if (isHttpsUrl(value) && !result.contains(value)) result.add(value);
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
