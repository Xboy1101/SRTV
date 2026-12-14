package com.github.tvbox.osc.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** 自有 Gitee/CDN 镜像先于公共 GitHub 代理尝试；其他地址不加前缀 */
public class UpdateMirrorTest {

    @Test
    public void githubUrlTriesDirectThenMirrors() {
        List<String> list = UpdateMirrors.candidates("https://github.com/a/b/releases/latest/download/update.json");
        assertEquals(Arrays.asList(UpdateMirrors.PREFIXES), list);
        assertEquals("", list.get(0));
    }

    @Test
    public void rememberedMirrorGoesFirst() {
        UpdateMirrors.remember("https://ghfast.top/");
        try {
            List<String> list = UpdateMirrors.candidates("https://github.com/a/b/x.apk");
            assertEquals("https://ghfast.top/", list.get(0));
            assertEquals(UpdateMirrors.PREFIXES.length, list.size());
        } finally {
            UpdateMirrors.remember("");
        }
    }

    @Test
    public void otherHostsAreNotProxied() {
        assertEquals(Collections.singletonList(""), UpdateMirrors.candidates("https://example.com/update.json"));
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
}
