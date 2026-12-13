package com.github.tvbox.osc.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** APK 地址依次走 Gitee 镜像、GitHub 直连和加速镜像；清单地址不走 Gitee 改写；其他地址不加前缀 */
public class UpdateMirrorTest {

    private static final String APK_URL =
            "https://github.com/Xboy1101/starriver-tv/releases/download/v2.3.17/StarRiverTV-v2.3.17-release-universal.apk";

    @Test
    public void apkUrlTriesGiteeThenDirectThenMirrors() {
        List<String> list = UpdateMirrors.candidates(APK_URL);
        assertEquals(Arrays.asList(UpdateMirrors.PREFIXES), list);
        assertEquals(UpdateMirrors.GITEE, list.get(0));
        assertEquals("https://gitee.com/xboy1101/starriver-tv/releases/download/v2.3.17/StarRiverTV-v2.3.17-release-universal.apk",
                UpdateMirrors.resolve(UpdateMirrors.GITEE, APK_URL));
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
}
