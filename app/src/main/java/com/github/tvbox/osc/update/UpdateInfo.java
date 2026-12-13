package com.github.tvbox.osc.update;

import com.google.gson.annotations.SerializedName;

import java.util.Map;

/**
 * 更新描述文件 update.json 的结构（由 release.sh 在每次发版时生成，提交到 SRTV 仓库根目录）。
 *
 * <p>同一版本有多个构建变体（abi × brand × mode），{@link #apks} 以 BuildConfig.FLAVOR
 * （如 arm64GenericNormal）为键给出各自的下载地址和 SHA-256；顶层 apkUrl / sha256
 * 仅作兼容旧格式的兜底。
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

    @SerializedName("apks")
    public Map<String, Asset> apks;

    public static class Asset {
        @SerializedName("url")
        public String url;

        @SerializedName("sha256")
        public String sha256;
    }

    /**
     * 按当前构建变体挑出对应安装包。清单只发布 universal 两个变体时，
     * 其他 abi 的同 mode 变体兜底到 universal 同 mode 包（universal 含 arm64/armeabi，
     * 能覆盖安装）；不能让 python 变体落到顶层 normal 包（会丢 Python 运行时）。
     * hisense 变体 applicationId 不同，通用包装上是另一个应用、永远更新不完，
     * 没有对应资产时直接判无效、不提示更新。都没有时保留顶层字段（旧格式兜底）。
     */
    public void selectVariant(String flavor) {
        // 顶层兜底字段也先去空白：清单手写/脚本生成时带空格不该让 isValid 误判无效
        if (apkUrl != null) apkUrl = apkUrl.trim();
        if (sha256 != null) sha256 = sha256.trim();
        if (apks == null || flavor == null) return;
        Asset asset = apks.get(flavor);
        if (asset == null && !flavor.contains("Hisense")) {
            if (flavor.endsWith("Python")) {
                asset = apks.get("universalGenericPython");
            } else if (flavor.endsWith("Normal")) {
                asset = apks.get("universalGenericNormal");
            }
        }
        if (asset != null && asset.url != null && asset.sha256 != null) {
            apkUrl = asset.url.trim();
            sha256 = asset.sha256.trim().toLowerCase(java.util.Locale.ROOT);
            return;
        }
        if (flavor.contains("Hisense")) {
            apkUrl = null;
            sha256 = null;
        }
    }

    public boolean isValid() {
        return versionCode > 0
                && apkUrl != null && (apkUrl.startsWith("https://") || apkUrl.startsWith("http://"))
                && isSha256Hex(sha256);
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
