package com.github.tvbox.osc.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * APK 地址依次走 Gitee 镜像、GitHub 直连和加速镜像；清单地址不走 Gitee 改写；
 * 自有 Gitee/CDN 镜像先于公共 GitHub 代理尝试；其他地址不加前缀。
 */
public class UpdateMirrorTest {

    private static final String APK_URL =
            "https://github.com/Xboy1101/starriver-tv/releases/download/v2.3.17/StarRiverTV-v2.3.17-release-universal.apk";
    private static final String GITEE_APK_URL =
            "https://gitee.com/xboy1101/starriver-tv/releases/download/v2.3.17/StarRiverTV-v2.3.17-release-universal.apk";

    @Test
    public void apkUrlTriesGiteeThenDirectThenMirrors() {
        List<String> list = UpdateMirrors.candidates(APK_URL);
        assertEquals(Arrays.asList(UpdateMirrors.PREFIXES), list);
        assertEquals(UpdateMirrors.GITEE, list.get(0));
        assertEquals(GITEE_APK_URL, UpdateMirrors.resolve(UpdateMirrors.GITEE, APK_URL));
    }

    @Test
    public void manifestUrlSkipsGitee() {
        // 清单在 Gitee 走 raw 地址单独配置，不经 releases/download 改写
        List<String> list = UpdateMirrors.candidates("https://github.com/Xboy1101/starriver-tv/releases/latest/download/update.json");
        assertEquals(Arrays.asList("", "https://gh-proxy.com/", "https://ghfast.top/"), list);
        assertNull(UpdateMirrors.resolve(UpdateMirrors.GITEE,
                "https://github.com/Xboy1101/starriver-tv/releases/download/v2.3.17/update.json"));
    }

    @Test
    public void githubUrlTriesDirectThenMirrors() {
        // 非上游仓库清单地址不适用 Gitee 改写：直连后依次加速镜像
        List<String> list = UpdateMirrors.candidates("https://github.com/a/b/releases/latest/download/update.json");
        assertEquals(Arrays.asList("", "https://gh-proxy.com/", "https://ghfast.top/"), list);
        assertEquals("", list.get(0));
    }

    @Test
    public void rememberedMirrorGoesFirst() {
        UpdateMirrors.remember("https://ghfast.top/");
        try {
            List<String> list = UpdateMirrors.candidates(APK_URL);
            assertEquals("https://ghfast.top/", list.get(0));
            assertEquals(UpdateMirrors.PREFIXES.length, list.size());
        } finally {
            UpdateMirrors.remember(null);
        }
    }

    @Test
    public void rememberedMirrorGoesFirstForOtherGithubApk() {
        UpdateMirrors.remember("https://ghfast.top/");
        try {
            List<String> list = UpdateMirrors.candidates("https://github.com/a/b/x.apk");
            assertEquals("https://ghfast.top/", list.get(0));
            // 非上游仓库 APK 不适用 Gitee 改写，比 PREFIXES 少一个
            assertEquals(UpdateMirrors.PREFIXES.length - 1, list.size());
        } finally {
            UpdateMirrors.remember(null);
        }
    }

    @Test
    public void rememberedGiteeFilteredForManifest() {
        UpdateMirrors.remember(UpdateMirrors.GITEE);
        try {
            List<String> list = UpdateMirrors.candidates("https://github.com/a/b/x.apk");
            // 非上游仓库的 APK 不改写到 Gitee，首选源被过滤
            assertEquals("", list.get(0));
        } finally {
            UpdateMirrors.remember(null);
        }
    }

    @Test
    public void otherHostsAreNotProxied() {
        assertEquals(Collections.singletonList(""), UpdateMirrors.candidates("https://example.com/update.json"));
        assertEquals(Collections.singletonList(""),
                UpdateMirrors.candidates("https://gitee.com/xboy1101/starriver-tv/raw/main/update.json"));
    }

    @Test
    public void customGiteeUrlIsUsedAsFullUrlWithoutProxyPrefix() {
        String gitee = "https://gitee.com/example/tv/releases/download/v2/app.apk";
        List<String> urls = UpdateMirrors.downloadCandidates(gitee,
                Arrays.asList("https://cdn.example.com/app.apk", "http://insecure.example.com/app.apk"));
        assertEquals(Arrays.asList(gitee, "https://cdn.example.com/app.apk"), urls);
    }

    @Test
    public void configuredMirrorIsTriedBeforeGithubAndDuplicatesAreRemoved() {
        String github = "https://github.com/a/b/releases/download/v2/app.apk";
        String gitee = "https://gitee.com/a/b/releases/download/v2/app.apk";
        List<String> urls = UpdateMirrors.downloadCandidates(github, Arrays.asList(gitee, gitee));
        assertEquals(github, urls.get(0));
        assertEquals(gitee, urls.get(1));
        assertTrue(urls.size() > 2);
    }

    @Test
    public void downloadCandidatesTryAutoGiteeBeforeGithubAndProxies() {
        // 上游 Release APK 未配置 mirrors 时也自动改写 Gitee 国内直连，排在直连与公共代理之前
        List<String> urls = UpdateMirrors.downloadCandidates(APK_URL, null);
        assertEquals(GITEE_APK_URL, urls.get(0));
        assertEquals(APK_URL, urls.get(1));
        assertEquals("https://gh-proxy.com/" + APK_URL, urls.get(2));
        assertEquals("https://ghfast.top/" + APK_URL, urls.get(3));
        assertEquals(4, urls.size());
    }

    @Test
    public void rememberCandidateRecordsGiteeRewrite() {
        UpdateMirrors.rememberCandidate(APK_URL, GITEE_APK_URL);
        try {
            assertEquals(UpdateMirrors.GITEE, UpdateMirrors.candidates(APK_URL).get(0));
            assertEquals(GITEE_APK_URL,
                    UpdateMirrors.downloadCandidates(APK_URL, null).get(0));
        } finally {
            UpdateMirrors.remember(null);
        }
    }

    @Test
    public void rememberCandidateClassifiesByCandidateWhenPrimaryIsGitee() {
        // 清单主源是 Gitee 完整 URL、备用 GitHub：经代理下完应记住代理，
        // 且下次代理只拼 GitHub 地址、不拼 Gitee
        UpdateMirrors.rememberCandidate(GITEE_APK_URL, "https://ghfast.top/" + APK_URL);
        try {
            List<String> urls = UpdateMirrors.downloadCandidates(
                    GITEE_APK_URL, Collections.singletonList(APK_URL));
            assertEquals("https://ghfast.top/" + APK_URL, urls.get(0));
            for (String u : urls) {
                assertTrue(!u.contains("ghfast.top/https://gitee.com"));
            }
        } finally {
            UpdateMirrors.remember(null);
        }
        // 经 Gitee 下完应记住 Gitee，而不是空值被忽略
        UpdateMirrors.rememberCandidate(GITEE_APK_URL, GITEE_APK_URL);
        try {
            assertEquals(GITEE_APK_URL, UpdateMirrors.downloadCandidates(
                    GITEE_APK_URL, Collections.singletonList(APK_URL)).get(0));
        } finally {
            UpdateMirrors.remember(null);
        }
    }
}
