package com.github.tvbox.osc.update;

import java.util.ArrayList;
import java.util.List;

/** 下载源候选管理。仅对 GitHub URL 添加代理前缀；Gitee/OSS 等自定义 URL 始终按完整 URL 使用。 */
final class UpdateMirrors {

    static final String[] PREFIXES = {
            "",
            "https://gh-proxy.com/",
            "https://ghfast.top/",
            "https://ghproxy.net/",
    };

    /** 最近一次连通的 GitHub 前缀；只对 GitHub 源生效。 */
    private static volatile String preferred = "";

    private UpdateMirrors() {
    }

    static void remember(String prefix) {
        preferred = prefix == null ? "" : prefix;
    }

    static void rememberCandidate(String originalUrl, String candidateUrl) {
        if (!isGitHubUrl(originalUrl) || candidateUrl == null) {
            remember("");
            return;
        }
        for (String prefix : PREFIXES) {
            if (!prefix.isEmpty() && candidateUrl.equals(prefix + originalUrl)) {
                remember(prefix);
                return;
            }
        }
        remember("");
    }

    /** 用于更新清单请求：返回代理前缀，非 GitHub 地址只返回直连。 */
    static List<String> candidates(String url) {
        List<String> list = new ArrayList<>();
        if (!isGitHubUrl(url)) {
            list.add("");
            return list;
        }
        addUnique(list, preferred);
        for (String prefix : PREFIXES) addUnique(list, prefix);
        return list;
    }

    /**
     * 用于 APK 下载：返回实际 HTTPS URL，而不是前缀。
     * apkUrl 是主源，JSON 的 mirrors 是按顺序尝试的备用源；GitHub 地址额外展开代理候选。
     */
    static List<String> downloadCandidates(String url, List<String> configuredMirrors) {
        List<String> result = new ArrayList<>();
        List<String> bases = new ArrayList<>();
        if (UpdateInfo.isHttpsUrl(url)) addUnique(bases, url);
        if (configuredMirrors != null) {
            for (String mirror : configuredMirrors) {
                if (UpdateInfo.isHttpsUrl(mirror)) addUnique(bases, mirror);
            }
        }

        // 先按 update.json 的顺序尝试所有“真实源站”完整 URL：主源失败后，优先切换用户自己配置的 Gitee/CDN，
        // 不要先把多个公共 GitHub 代理全部试完；国内移动网络下，自有国内镜像通常更稳定。
        for (String base : bases) addUnique(result, base);

        // 公共代理只作为 GitHub 的末级候选，且永远不会给 Gitee/OSS/CDN URL 拼代理前缀。
        for (String base : bases) {
            if (isGitHubUrl(base) && !preferred.isEmpty()) addUnique(result, preferred + base);
            if (isGitHubUrl(base)) {
                for (String prefix : PREFIXES) {
                    if (!prefix.isEmpty()) addUnique(result, prefix + base);
                }
            }
        }
        return result;
    }

    private static boolean isGitHubUrl(String url) {
        return url != null && url.startsWith("https://github.com/");
    }

    private static void addUnique(List<String> list, String value) {
        if (value != null && !list.contains(value)) list.add(value);
    }
}
