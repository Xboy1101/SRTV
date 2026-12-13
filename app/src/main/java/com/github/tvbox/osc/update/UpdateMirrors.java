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

    /** 最近一次下载速度达标的源，下载安装包时优先使用（只由下载速度决定，不看清单连通性）；null 表示尚无记录 */
    private static volatile String preferred = null;

    private UpdateMirrors() {
    }

    static void remember(String source) {
        preferred = source;
    }

    /**
     * 依次尝试的候选源：只有 GitHub 地址才套镜像/Gitee，其他地址只直连；
     * 不适用于该地址的源（如 Gitee 对清单地址）直接过滤掉。
     */
    static List<String> candidates(String url) {
        List<String> list = new ArrayList<>();
        if (url == null || !url.startsWith("https://github.com/")) {
            list.add("");
            return list;
        }
        String pref = preferred;
        if (pref != null && resolve(pref, url) != null) {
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
}
