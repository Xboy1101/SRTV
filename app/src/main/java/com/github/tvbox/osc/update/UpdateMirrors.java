package com.github.tvbox.osc.update;

import java.util.ArrayList;
import java.util.List;

/**
 * 国内网络常连不上 GitHub：先直连，失败或太慢再依次走免费加速镜像（格式均为 前缀 + 原 GitHub 地址）。
 *
 * <p>2026-12-12 实测：gh-proxy.com、ghfast.top 可用；ghproxy.net 已连不上，删除。
 * 另测 ghproxy.cc、gh-proxy.net（停放域名）、gh.ddlc.top（429 限流）、ghproxy.cfd（跳垃圾站）、
 * gh.imciel.com、github.moeyy.xyz、gh.api.99988866.xyz 均不可用，未加入。
 * 镜像可能篡改内容；但下载有 SHA-256 校验，签名不同的包也无法覆盖安装已装的应用，篡改包装不上。
 */
final class UpdateMirrors {

    static final String[] PREFIXES = {
            "",
            "https://gh-proxy.com/",
            "https://ghfast.top/",
    };

    /** 最近一次下载速度达标的源，下载安装包时优先使用（只由下载速度决定，不看清单连通性） */
    private static volatile String preferred = "";

    private UpdateMirrors() {
    }

    static void remember(String prefix) {
        preferred = prefix == null ? "" : prefix;
    }

    /** 依次尝试的地址前缀：只有 GitHub 地址才走镜像，最近下载快的源排第一 */
    static List<String> candidates(String url) {
        List<String> list = new ArrayList<>();
        if (url == null || !url.startsWith("https://github.com/")) {
            list.add("");
            return list;
        }
        list.add(preferred);
        for (String prefix : PREFIXES) {
            if (!list.contains(prefix)) list.add(prefix);
        }
        return list;
    }
}
