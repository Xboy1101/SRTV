package com.github.tvbox.osc.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;

import org.junit.Test;

/** update.json 解析与按构建变体选包 */
public class UpdateInfoTest {

    private static final String SHA_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final String SHA_B = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB";

    private static final String JSON = "{"
            + "\"versionCode\":19,\"versionName\":\"1.0.19\",\"forceUpdate\":false,"
            + "\"releaseNote\":\"修复若干问题\","
            + "\"apks\":{"
            + "\"universalGenericNormal\":{\"url\":\"https://github.com/x/y/releases/download/v1.0.19/u.apk\",\"sha256\":\"" + SHA_A + "\"},"
            + "\"arm64GenericNormal\":{\"url\":\"https://github.com/x/y/releases/download/v1.0.19/a.apk\",\"sha256\":\"" + SHA_A + "\"},"
            + "\"armeabiGenericNormal\":{\"url\":\"https://github.com/x/y/releases/download/v1.0.19/b.apk\",\"sha256\":\"" + SHA_B + "\"}"
            + "}}";

    @Test
    public void selectsUniversalAssetForUniversalFlavor() {
        UpdateInfo info = new Gson().fromJson(JSON, UpdateInfo.class);
        info.selectVariant("universalGenericNormal");
        assertTrue(info.isValid());
        assertTrue(info.apkUrl.endsWith("/u.apk"));
    }

    @Test
    public void selectsAssetForCurrentFlavor() {
        UpdateInfo info = new Gson().fromJson(JSON, UpdateInfo.class);
        info.selectVariant("armeabiGenericNormal");
        assertTrue(info.isValid());
        assertEquals(19, info.versionCode);
        assertTrue(info.apkUrl.endsWith("/b.apk"));
        // 校验时按小写十六进制比对
        assertEquals(SHA_B.toLowerCase(), info.sha256);
    }

    @Test
    public void unknownFlavorIsNotValid() {
        UpdateInfo info = new Gson().fromJson(JSON, UpdateInfo.class);
        info.selectVariant("arm64HisensePython");
        // 没有对应变体、也没有顶层兜底字段时不提示更新，避免装错包
        assertFalse(info.isValid());
    }

    @Test
    public void rejectsSha256ContainingNonHexCharacters() {
        UpdateInfo info = new Gson().fromJson(JSON, UpdateInfo.class);
        info.selectVariant("universalGenericNormal");
        info.sha256 = "g" + SHA_A.substring(1);
        assertFalse(info.isValid());
    }

    @Test
    public void legacyFlatFormatStillWorks() {
        String legacy = "{\"versionCode\":19,\"apkUrl\":\"https://e.com/a.apk\",\"sha256\":\"" + SHA_A + "\"}";
        UpdateInfo info = new Gson().fromJson(legacy, UpdateInfo.class);
        info.selectVariant("arm64GenericNormal");
        assertTrue(info.isValid());
        assertEquals("https://e.com/a.apk", info.apkUrl);
    }

    @Test
    public void selectedVariantUsesOnlyItsOwnMirrors() {
        String json = "{"
                + "\"versionCode\":20,"
                + "\"mirrors\":[\"https://cdn.example.com/normal.apk\"],"
                + "\"apks\":{\"arm64GenericNormal\":{" 
                + "\"url\":\"https://gitee.com/x/y/releases/download/v20/app.apk\","
                + "\"sha256\":\"" + SHA_A + "\","
                + "\"mirrors\":[\"https://cdn.example.com/arm64.apk\"]"
                + "}}}";
        UpdateInfo info = new Gson().fromJson(json, UpdateInfo.class);
        info.selectVariant("arm64GenericNormal");
        assertTrue(info.isValid());
        assertEquals("https://gitee.com/x/y/releases/download/v20/app.apk", info.apkUrl);
        assertEquals(1, info.apkMirrors.size());
        assertEquals("https://cdn.example.com/arm64.apk", info.apkMirrors.get(0));
    }

    @Test
    public void doesNotApplyTopLevelMirrorToVariantWithoutOwnMirror() {
        String json = "{"
                + "\"versionCode\":20,"
                + "\"mirrors\":[\"https://cdn.example.com/normal-only.apk\"],"
                + "\"apks\":{\"universalGenericPython\":{" 
                + "\"url\":\"https://gitee.com/x/y/releases/download/v20/python.apk\","
                + "\"sha256\":\"" + SHA_B + "\""
                + "}}}";
        UpdateInfo info = new Gson().fromJson(json, UpdateInfo.class);
        info.selectVariant("universalGenericPython");
        assertTrue(info.isValid());
        assertTrue(info.apkMirrors.isEmpty());
    }

    @Test
    public void doesNotFallbackToNormalApkWhenVariantIsMissing() {
        String json = "{"
                + "\"versionCode\":20,"
                + "\"apkUrl\":\"https://gitee.com/x/y/normal.apk\","
                + "\"sha256\":\"" + SHA_A + "\","
                + "\"apks\":{\"universalGenericPython\":{" 
                + "\"url\":\"https://gitee.com/x/y/python.apk\","
                + "\"sha256\":\"" + SHA_B + "\""
                + "}}}";
        UpdateInfo info = new Gson().fromJson(json, UpdateInfo.class);
        info.selectVariant("universalGenericNormal");
        assertFalse(info.isValid());
        assertTrue(info.apkMirrors.isEmpty());
    }

    @Test
    public void rejectsInsecureHttpDownloadUrl() {
        UpdateInfo info = new Gson().fromJson(
                "{\"versionCode\":1,\"apkUrl\":\"http://example.com/app.apk\",\"sha256\":\"" + SHA_A + "\"}",
                UpdateInfo.class);
        assertFalse(info.isValid());
    }
}
