package com.github.tvbox.osc.update;

import java.util.ArrayList;
import java.util.List;

/**
 * 更新下载的候选源：国内网络常连不上 GitHub 或直连爬行，按顺序依次尝试，
 * 太慢或失败自动切下一个（切换逻辑在 {@link UpdateDownloader}）。
 *
 * <p>源标识有两种形态：
 * <ul>
 *   <li>前缀源：""（GitHub 直连）、加速镜像前缀（格式均为 前缀 + 原 GitHub 地址）；</li>
 *   <li>{@link #GITEE}：把上游 Release 的 APK 地址改写到 Gitee 镜像仓库
 *       （xboy1101/starriver-tv，同 tag 同文件名，国内直连）。只对
 *       releases/download/&lt;tag&gt;/&lt;*.apk&gt; 生效，其他地址不适用、自动跳过。</li>
 * </ul>
 *
 * <p>顺序：最近一次下载速度达标的源优先；其余依次 Gitee、GitHub 直连、加速镜像。
 * Gitee 排直连之前：目标用户多在国内，移动网络直连 GitHub 常爬行到慢速切换触发
 * （约 16 秒）才换源，Gitee 国内直连通常直接快；海外用户若 Gitee 慢，慢速切换
 * 会切走并记住真正快的源，下次优先。
 *
 * <p>update.json 还可为每个变体配置备用完整 URL（Gitee/OSS/CDN，见
 * {@link UpdateInfo#apkMirrors}）：{@link #downloadCandidates} 把它们与自动 Gitee 改写
 * 一起排在公共 GitHub 代理之前尝试。仅对 GitHub URL 添加代理前缀；Gitee/OSS 等
 * 自定义 URL 始终按完整 URL 使用，永不拼代理前缀。
 *
 * <p>2026-12-12 实测：gh-proxy.com、ghfast.top 可用；ghproxy.net 已连不上，删除。
 * 另测 ghproxy.cc、gh-proxy.net（停放域名）、gh.ddlc.top（429 限流）、ghproxy.cfd（跳垃圾站）、
 * gh.imciel.com、github.moeyy.xyz、gh.api.99988866.xyz 均不可用，未加入。
 * 镜像可能篡改内容；但下载有 SHA-256 校验，签名不同的包也无法覆盖安装已装的应用，篡改包装不上。
 */
final class UpdateMirrors {

    /** Gitee 镜像源标识（地址改写，见 {@link #resolve}） */
    static final String GITEE = "gitee:";

    private static final String GITHUB_RELEASE_PREFIX =
            "https://github.com/Xboy1101/starriver-tv/releases/download/";
    private static final String GITEE_RELEASE_PREFIX =
            "https://gitee.com/xboy1101/starriver-tv/releases/download/";

    /** 默认候选顺序（首选源记忆命中时排到最前） */
    static final String[] PREFIXES = {
            GITEE,
            "",
            "https://gh-proxy.com/",
            "https://ghfast.top/",
    };

    /**
     * 最近一次下载速度达标的源，下载安装包时优先使用（只由下载速度决定，不看清单连通性）；
     * null 表示尚无记录，"" 表示直连最快。
     */
    private static volatile String preferred = null;

    private UpdateMirrors() {
    }

    static void remember(String source) {
        preferred = source;
    }

    /**
     * 按实际下载成功的完整 URL 记住首选源：自动 Gitee 改写记 {@link #GITEE}，
     * 公共代理记其前缀，其余（直连或 update.json 配置的自有镜像）记 ""（直连优先）。
     */
    static void rememberCandidate(String originalUrl, String candidateUrl) {
        // 按候选地址本身分类，不依赖主源形态：清单主源可能是 Gitee 完整 URL、
        // 备用才是 GitHub，此时拿主源比对会永远记成 ""，记忆不起作用。
        if (candidateUrl == null) {
            remember("");
            return;
        }
        if (candidateUrl.startsWith(GITEE_RELEASE_PREFIX)) {
            remember(GITEE);
            return;
        }
        for (String prefix : PREFIXES) {
            if (!prefix.isEmpty() && !GITEE.equals(prefix)
                    && candidateUrl.startsWith(prefix + "https://github.com/")) {
                remember(prefix);
                return;
            }
        }
        if (isGitHubUrl(candidateUrl)) {
            remember("");
            return;
        }
        // 配置的自有镜像（OSS/CDN 等）：记 host，下次把同 host 的候选排最前
        String host = hostOf(candidateUrl);
        remember(host == null ? "" : "host:" + host);
    }

    private static String hostOf(String url) {
        if (url == null) return null;
        int start = url.indexOf("://");
        if (start < 0) return null;
        int end = url.indexOf('/', start + 3);
        return end < 0 ? url.substring(start + 3) : url.substring(start + 3, end);
    }

    /**
     * 依次尝试的候选源：只有 GitHub 地址才套镜像/Gitee，其他地址只直连；
     * 不适用于该地址的源（如 Gitee 对清单地址）直接过滤掉。
     */
    static List<String> candidates(String url) {
        List<String> list = new ArrayList<>();
        if (!isGitHubUrl(url)) {
            list.add("");
            return list;
        }
        String pref = preferred;
        if (pref != null && !pref.startsWith("host:") && resolve(pref, url) != null) {
            list.add(pref);
        }
        for (String source : PREFIXES) {
            if (!list.contains(source) && resolve(source, url) != null) {
                list.add(source);
            }
        }
        return list;
    }

    /**
     * 用于 APK 下载：返回实际 HTTPS URL，而不是源标识。
     * url 是主源，configuredMirrors 是 update.json 配置的备用完整 URL。
     *
     * <p>顺序：速度达标的首选源（若适用）→ 自动 Gitee 改写（国内直连）→ 主源与配置的
     * 自有镜像（按 update.json 顺序）→ 公共 GitHub 代理（末级候选）。先试真实源站，
     * 不要先把多个公共代理全部试完；国内移动网络下自有国内镜像通常更稳定。
     * 公共代理永远不会给 Gitee/OSS/CDN URL 拼前缀；非 HTTPS 地址一律过滤。
     */
    static List<String> downloadCandidates(String url, List<String> configuredMirrors) {
        List<String> bases = new ArrayList<>();
        if (UpdateInfo.isHttpsUrl(url)) addUnique(bases, url);
        if (configuredMirrors != null) {
            for (String mirror : configuredMirrors) {
                if (UpdateInfo.isHttpsUrl(mirror)) addUnique(bases, mirror);
            }
        }

        List<String> result = new ArrayList<>();
        String pref = preferred;
        if (pref != null && pref.startsWith("host:")) {
            String host = pref.substring("host:".length());
            for (String base : bases) {
                if (host.equals(hostOf(base))) addUnique(result, base);
            }
        } else if (pref != null && !pref.isEmpty() && !GITEE.equals(pref)) {
            // 代理前缀只拼 GitHub 地址，绝不拼到 Gitee/自有镜像上
            for (String base : bases) {
                if (isGitHubUrl(base)) addUnique(result, pref + base);
            }
        } else if (pref != null && pref.isEmpty()) {
            // 直连最快：GitHub 主源排在 Gitee 改写之前
            for (String base : bases) {
                if (isGitHubUrl(base)) addUnique(result, base);
            }
        }
        for (String base : bases) {
            String gitee = resolve(GITEE, base);
            if (gitee != null) addUnique(result, gitee);
        }
        for (String base : bases) addUnique(result, base);
        for (String base : bases) {
            if (!isGitHubUrl(base)) continue;
            if (pref != null && !pref.isEmpty() && !GITEE.equals(pref)) {
                addUnique(result, pref + base);
            }
            for (String prefix : PREFIXES) {
                if (!prefix.isEmpty() && !GITEE.equals(prefix)) {
                    addUnique(result, prefix + base);
                }
            }
        }
        return result;
    }

    /**
     * 把候选源 + 原地址解析成实际请求地址；源不适用于该地址时返回 null（调用方跳过）。
     * Gitee 只改写上游 Release 的 APK 地址（同 tag 同文件名）；清单等其他文件
     * 在 Gitee 仓库里走 raw 地址单独配置，不经这里改写。
     */
    static String resolve(String source, String url) {
        if (source == null || url == null) return null;
        if (!GITEE.equals(source)) {
            return source + url;
        }
        if (!url.startsWith(GITHUB_RELEASE_PREFIX)) return null;
        String rest = url.substring(GITHUB_RELEASE_PREFIX.length());
        int slash = rest.indexOf('/');
        if (slash <= 0 || slash == rest.length() - 1) return null;
        String tag = rest.substring(0, slash);
        String file = rest.substring(slash + 1);
        if ("latest".equals(tag) || !file.endsWith(".apk") || file.contains("/")) return null;
        return GITEE_RELEASE_PREFIX + rest;
    }

    /** 日志用源名称 */
    static String label(String source) {
        if (source == null || source.isEmpty()) return "github";
        if (GITEE.equals(source)) return "gitee";
        return source;
    }

    private static boolean isGitHubUrl(String url) {
        return url != null && url.startsWith("https://github.com/");
    }

    private static void addUnique(List<String> list, String value) {
        if (value != null && !list.contains(value)) list.add(value);
    }
}
