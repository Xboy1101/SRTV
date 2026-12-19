package com.github.tvbox.osc.live.ysp;

import com.github.tvbox.osc.live.LiveSourceParser;
import com.github.tvbox.osc.util.LOG;

import java.io.ByteArrayInputStream;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import fi.iki.elonen.NanoHTTPD;

/**
 * 内置央视 / 卫视直播源的本地网关，只绑 127.0.0.1。
 *
 * <p>融入方式照原 APK 的 8767 网关：频道地址全部指向本机，播放器看到的是
 * 普通 m3u8，取流签名、缓存、节流都在网关里做，直播列表 / EPG / 换线
 * 全部走星河TV现有逻辑，不用改播放器。
 *
 * <ul>
 *   <li>{@code /cctv1.m3u8} 央视 OTTCN：302 跳带签名地址，播放器直连 CDN；</li>
 *   <li>{@code /bk/bjws.m3u8} 卫视 bkliveinfo：网关带 qqlive UA + Referer 拉
 *       播放列表，分片改写成 {@code /seg?u=} 走网关代理（分片也要这两个头）；</li>
 *   <li>{@code /seg?u=<base64url>} 分片代理。网关只绑 127.0.0.1，不做域名
 *       白名单（照原 APK）：卫视分片在腾讯 CDN 等非 cctv 域名上，
 *       白名单拦掉就是黑屏。</li>
 *   <li>{@code /diag} 诊断：每频道最近失败原因。</li>
 * </ul>
 */
public final class YspGateway extends NanoHTTPD {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int FIRST_PORT = 8767;
    private static final Pattern OTT_PATH = Pattern.compile("^/([\\w-]+)\\.m3u8$");
    private static final String[][] STREAM_HEADERS = {
            {"User-Agent", "qqlive"},
            {"Referer", "https://live.cctv.cn/"},
            {"Accept", "application/vnd.apple.mpegurl,application/json,*/*"},
    };
    // 分片头照原 APK relayRaw：Accept 给星号斜杠星号
    private static final String[][] SEG_HEADERS = {
            {"User-Agent", "qqlive"},
            {"Referer", "https://live.cctv.cn/"},
            {"Accept", "*/*"},
    };

    /**
     * 改写后播放列表缓存，照原 APK：15 秒内直接给，6 秒后后台刷新，
     * 30 秒内旧清单先给播放器、刷新在后台跑。之前缓存只有 4 秒且
     * 同步刷新，播放器轮询 + 失败重试把上游 CDN 打到 403 限流，
     * 一片卫视清单全 403（真机 diag 实证）。
     */
    private static final long PLAYLIST_CACHE_MS = 15000;
    private static final long BACKGROUND_REFRESH_AFTER_MS = 6000;
    private static final long STALE_PLAYLIST_MAX_MS = 30000;
    /**
     * 刷新全失败后的指数退避：首败歇 20 秒，连败翻倍、上限 120 秒，
     * 成功清零。之前固定 20 秒，CDN 限流期一过就又一轮齐射，
     * 403 反复横跳；退避让上游有时间把限流放掉。
     */
    private static final long FAIL_BACKOFF_BASE_MS = 20000;
    private static final long FAIL_BACKOFF_MAX_MS = 120000;
    private static final Map<String, Long> PLAYLIST_FAIL_AT = new ConcurrentHashMap<>();
    private static final Map<String, Integer> FAIL_STREAK = new ConcurrentHashMap<>();
    private static final Map<String, Long> BACKOFF_UNTIL = new ConcurrentHashMap<>();
    /**
     * 全局熔断：60 秒内 3 个以上不同频道刷新全失败（大面积 403 的样子），
     * 后台刷新/预取暂停 30 秒，只留用户当前台的同步请求。
     * 限流是按 IP 的，一个台 403 时其他台的后台请求只会火上浇油。
     */
    private static final Map<String, Long> RECENT_FAILS = new ConcurrentHashMap<>();
    private static volatile long globalCooldownUntil = 0;
    /** 同频道刷新合并（照原 APK inflight latch）：后来者等先行者，不重复打上游 */
    private static final Map<String, CountDownLatch> INFLIGHT = new ConcurrentHashMap<>();
    private static final Map<String, String> PLAYLIST_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> PLAYLIST_AT = new ConcurrentHashMap<>();
    /** 上次成功的清晰度：hd 救回来的台 10 分钟内先试 hd，不再每轮先挨 fhd 的 403 */
    private static final Map<String, String> LAST_GOOD_DEFN = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_GOOD_DEFN_AT = new ConcurrentHashMap<>();
    private static final long DEFN_PREF_TTL_MS = 10 * 60 * 1000L;
    /** 首片预取单飞 + 每台 5 秒节流（照原 APK requestCurrentFirstSegment） */
    private static final java.util.Set<String> PREFETCHING_SEG =
            Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final Map<String, Long> PREFETCH_SEG_AT = new ConcurrentHashMap<>();
    /**
     * 分片 RAM 缓存照原 APK tsCache：LRU + 字节上限 + 5 分钟 TTL。
     * 之前 48 条满了整表清空，正在播的台首片也一起没了；
     * LRU 只淘汰最久没用的，当前台的分片留得住。
     */
    private static final long SEG_CACHE_MAX_BYTES = 32L * 1024 * 1024;
    private static final long SEG_CACHE_TTL_MS = 5 * 60 * 1000L;

    private static final class SegEntry {
        final byte[] body;
        final String type;
        final long at;

        SegEntry(byte[] body, String type) {
            this.body = body;
            this.type = type;
            this.at = System.currentTimeMillis();
        }
    }

    private static final LinkedHashMap<String, SegEntry> SEG_CACHE =
            new LinkedHashMap<>(64, 0.75f, true);
    private static long segCacheBytes = 0;
    /** 播放计数/当前台：相邻预取和常用台保活靠它 */
    private static final Map<String, Integer> PLAY_COUNT = new ConcurrentHashMap<>();
    private static volatile String currentKey = null;
    private static volatile long lastServeAt = 0;
    private static volatile boolean keepaliveStarted = false;

    private static YspGateway instance;
    private static int port = -1;

    private YspGateway(int port) {
        super("127.0.0.1", port);
    }

    /** 确保网关在跑，返回端口；起不来返回 -1（内置源就不注入） */
    public static synchronized int ensureStarted() {
        if (instance != null && instance.isAlive()) return port;
        for (int p = FIRST_PORT; p < FIRST_PORT + 20; p++) {
            try {
                YspGateway gateway = new YspGateway(p);
                gateway.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true);
                instance = gateway;
                port = p;
                LOG.i("ysp gateway started on 127.0.0.1:" + p);
                return port;
            } catch (Throwable th) {
                LOG.e("ysp gateway port " + p + " failed: " + th.getMessage());
            }
        }
        return -1;
    }

    public static String baseUrl() {
        int p = ensureStarted();
        return p < 0 ? null : "http://127.0.0.1:" + p;
    }

    /**
     * 内置频道条目，喂给 LiveRepository 和配置源一起合并。
     * 央视 1~17 主线 OTTCN、备线央视频；4K / 8K / CGTN 和 34 路卫视走央视频。
     * 分组名给「央视 / 卫视」，LiveGroupNormalizer 会自动归类排序。
     */
    public static List<LiveSourceParser.Entry> builtinEntries() {
        List<LiveSourceParser.Entry> entries = new ArrayList<>();
        String base = baseUrl();
        if (base == null) return entries;
        for (String[] row : YspChannels.BK) {
            String key = row[0];
            String name = row[3];
            String group = "卫视".equals(row[4]) ? "卫视" : "央视";
            if (YspChannels.OTT_BY_KEY.containsKey(key)) {
                entries.add(entry(group, name, base + "/" + key + ".m3u8", "央视"));
                entries.add(entry(group, name, base + "/bk/" + key + ".m3u8", "央视频"));
            } else {
                entries.add(entry(group, name, base + "/bk/" + key + ".m3u8", "央视频"));
                // 卫视备线：原 APK 频道表没有第二套 ID，OTTCN 也只有央视。
                // 备线走 /bk2/：强制 hd + 重新取址，和主线是真不同的尝试，
                // 主线 403 黑屏时播放器自动换线过来不用手动；后面还跟着
                // 配置源同名频道线路（合并顺序），三层兜底。
                entries.add(entry(group, name, base + "/bk2/" + key + ".m3u8", "央视频HD"));
            }
        }
        return entries;
    }

    private static LiveSourceParser.Entry entry(String group, String name, String url, String line) {
        LiveSourceParser.Entry entry = new LiveSourceParser.Entry();
        entry.group = group;
        entry.name = name;
        entry.url = url;
        entry.lineName = line;
        entry.userAgent = "qqlive";
        if (name.startsWith("CCTV")) {
            entry.logo = "https://live.fanmingming.com/tv/" + name.replace("-", "") + ".png";
            entry.tvgName = name;
        }
        return entry;
    }

    @Override
    public Response serve(IHTTPSession session) {
        String uri = "/";
        try {
            if (session.getUri() != null) uri = session.getUri();
            if (uri.equals("/diag")) {
                return text(200, diagText());
            }
            if (uri.startsWith("/bk2/")) {
                String key = uri.substring(5).replace(".m3u8", "").toLowerCase();
                return bkPlaylistHd(key);
            }
            if (uri.startsWith("/bk/")) {
                String key = uri.substring(4).replace(".m3u8", "").toLowerCase();
                return bkPlaylist(key);
            }
            if (uri.equals("/seg")) {
                Map<String, List<String>> params = session.getParameters();
                List<String> u = params.get("u");
                if (u == null || u.isEmpty()) return text(400, "missing u");
                String target = new String(YspCrypto.base64Decode(
                        u.get(0).replace('_', '+').replace('-', '/')), UTF8);
                return segment(target, session.getHeaders().get("range"));
            }
            Matcher matcher = OTT_PATH.matcher(uri);
            if (matcher.matches()) {
                String key = matcher.group(1).toLowerCase();
                if (YspChannels.OTT_BY_KEY.containsKey(key)) return ottRedirect(key);
                if (YspChannels.BK_BY_KEY.containsKey(key)) return bkPlaylist(key);
            }
            return text(404, "not found");
        } catch (Throwable th) {
            // 网关线程绝不能把异常抛出去：NanoHTTPD 的 send() 在 serve()
            // 返回之后执行，那边抛 Error 会直接崩掉整个 App。包括 Error
            // 在内全部兜住，统一回 500 文本让播放器自己换线/重试。
            try {
                LOG.e("ysp gateway " + uri + " failed: " + th);
            } catch (Throwable ignored) {
            }
            return text(500, "gateway error");
        }
    }

    private String diagText() {
        StringBuilder sb = new StringBuilder("ysp gateway diag\n");
        sb.append("current=").append(currentKey)
                .append(" cooldown=").append(Math.max(0,
                        (globalCooldownUntil - System.currentTimeMillis()) / 1000)).append("s")
                .append(" segCache=").append(segCacheBytes / 1024).append("KB\n");
        if (YspLive.LAST_ERROR.isEmpty()) sb.append("no errors recorded\n");
        for (Map.Entry<String, String> e : YspLive.LAST_ERROR.entrySet()) {
            sb.append(e.getKey()).append(": ").append(e.getValue());
            Integer streak = FAIL_STREAK.get(e.getKey());
            Long until = BACKOFF_UNTIL.get(e.getKey());
            if (streak != null) sb.append(" streak=").append(streak);
            if (until != null) {
                sb.append(" backoff=")
                        .append(Math.max(0, (until - System.currentTimeMillis()) / 1000))
                        .append('s');
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /** 央视：302 到带签名地址，播放器直连 CDN 拉列表和分片 */
    private Response ottRedirect(String key) {
        lastServeAt = System.currentTimeMillis();
        List<String> urls = YspLive.ottUrls(key);
        if (urls.isEmpty()) {
            // OTTCN 取不到流直接 302 到央视频备线，播放器无感，
            // 不用等报错再自动换线（换线要重建播放器，慢几秒）。
            Response fallback = newFixedLengthResponse(Response.Status.REDIRECT,
                    "text/plain", "");
            fallback.addHeader("Location", "/bk/" + key + ".m3u8");
            return fallback;
        }
        Response response = newFixedLengthResponse(Response.Status.REDIRECT,
                "text/plain", "");
        response.addHeader("Location", urls.get(0));
        return response;
    }

    /** 卫视：带头拉播放列表，分片改写成网关代理地址 */
    private Response bkPlaylist(String key) throws Exception {
        if (!YspChannels.BK_BY_KEY.containsKey(key)) return text(404, "no channel: " + key);
        lastServeAt = System.currentTimeMillis();
        String cached = PLAYLIST_CACHE.get(key);
        Long at = PLAYLIST_AT.get(key);
        long age = at == null ? Long.MAX_VALUE : System.currentTimeMillis() - at;
        if (cached != null && age < PLAYLIST_CACHE_MS) {
            if (age > BACKGROUND_REFRESH_AFTER_MS) triggerBackgroundRefresh(key);
            return playlistResponse(cached);
        }
        if (cached != null && age < STALE_PLAYLIST_MAX_MS) {
            // 旧清单先给，后台刷新（照原 APK），播放器不卡在同步刷新上
            triggerBackgroundRefresh(key);
            return playlistResponse(cached);
        }
        if (inBackoff(key)) {
            if (cached != null) return playlistResponse(cached);
            String err = YspLive.LAST_ERROR.get(key);
            return text(502, "no playlist: " + key + " (" + err + ")");
        }
        String fresh = refreshCoalesced(key, true);
        if (fresh != null) return playlistResponse(fresh);
        if (cached != null) return playlistResponse(cached);
        String err = YspLive.LAST_ERROR.get(key);
        return text(502, "no playlist: " + key + " (" + err + ")");
    }

    /**
     * 卫视备线 /bk2/：强制 hd + 重新取址。主线退避中也允许试一次
     * （换清晰度换地址是不同尝试），但同一台备线 15 秒内只真打一轮，
     * 防播放器自动换线连环打。清单缓存和主线共用，成功了主线也受益。
     */
    private static final Map<String, Long> BK2_LAST_TRY = new ConcurrentHashMap<>();

    private Response bkPlaylistHd(String key) throws Exception {
        if (!YspChannels.BK_BY_KEY.containsKey(key)) return text(404, "no channel: " + key);
        lastServeAt = System.currentTimeMillis();
        String cached = PLAYLIST_CACHE.get(key);
        Long at = PLAYLIST_AT.get(key);
        long age = at == null ? Long.MAX_VALUE : System.currentTimeMillis() - at;
        if (cached != null && age < PLAYLIST_CACHE_MS) return playlistResponse(cached);
        Long lastTry = BK2_LAST_TRY.get(key);
        if (lastTry != null && System.currentTimeMillis() - lastTry < 15000) {
            if (cached != null) return playlistResponse(cached);
            return text(502, "no playlist hd: " + key);
        }
        BK2_LAST_TRY.put(key, System.currentTimeMillis());
        YspLive.invalidate("bk:" + key + ":hd");
        String fresh = refreshCoalesced(key, true, "hd");
        if (fresh != null) return playlistResponse(fresh);
        if (cached != null) return playlistResponse(cached);
        String err = YspLive.LAST_ERROR.get(key);
        return text(502, "no playlist hd: " + key + " (" + err + ")");
    }

    private static boolean inBackoff(String key) {
        Long until = BACKOFF_UNTIL.get(key);
        return until != null && System.currentTimeMillis() < until;
    }

    private void triggerBackgroundRefresh(final String key) {
        if (inBackoff(key)) return;
        if (System.currentTimeMillis() < globalCooldownUntil) return;
        if (INFLIGHT.containsKey(key)) return;
        Thread thread = new Thread(() -> {
            try {
                refreshCoalesced(key, true);
            } catch (Throwable ignored) {
            }
        }, "ysp-bk-refresh");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * 同频道刷新合并：第一个进来的是先行者真刷新，后来者等 latch
     * （最多 9 秒，照原 APK 冷启动等待）然后直接用新缓存。
     * 切台预取 + 播放器请求 + 保活刷新撞同一台只打一轮上游。
     */
    private String refreshCoalesced(String key, boolean prefetchSeg) {
        return refreshCoalesced(key, prefetchSeg, null);
    }

    private String refreshCoalesced(String key, boolean prefetchSeg, String forceDefn) {
        CountDownLatch mine = new CountDownLatch(1);
        CountDownLatch existing = INFLIGHT.putIfAbsent(key, mine);
        if (existing != null) {
            try {
                existing.await(9000, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return PLAYLIST_CACHE.get(key);
        }
        try {
            return refreshPlaylist(key, prefetchSeg, forceDefn);
        } finally {
            INFLIGHT.remove(key, mine);
            mine.countDown();
        }
    }

    /**
     * 同步刷新清单：候选地址逐条试（403 换下一条 CDN），全挂清缓存
     * 重新取址再试，fhd 全挂降 hd。上次 hd 救回来的台先试 hd。
     * 全失败记指数退避 + 全局熔断计数；成功清退避、记胜出清晰度。
     */
    private String refreshPlaylist(String key, boolean prefetchSeg, String forceDefn) {
        StringBuilder detail = new StringBuilder();
        List<String> defns = new ArrayList<>();
        if (forceDefn != null) {
            defns.add(forceDefn);
        } else if ("hd".equals(LAST_GOOD_DEFN.get(key))
                && System.currentTimeMillis()
                        - (LAST_GOOD_DEFN_AT.containsKey(key)
                                ? LAST_GOOD_DEFN_AT.get(key) : 0L) < DEFN_PREF_TTL_MS) {
            defns.add("hd");
            defns.add("fhd");
        } else {
            defns.add("fhd");
            defns.add("hd");
        }
        for (String defn : defns) {
            for (int attempt = 0; attempt < 2; attempt++) {
                String hit = tryPlaylistUrls(key, defn, YspLive.bkUrls(key, defn),
                        detail, prefetchSeg);
                if (hit != null) {
                    FAIL_STREAK.remove(key);
                    BACKOFF_UNTIL.remove(key);
                    PLAYLIST_FAIL_AT.remove(key);
                    RECENT_FAILS.remove(key);
                    LAST_GOOD_DEFN.put(key, defn);
                    LAST_GOOD_DEFN_AT.put(key, System.currentTimeMillis());
                    return hit;
                }
                YspLive.invalidate("bk:" + key + ":" + defn);
                // 第二轮重新取址前歇一下：刚被 403 立刻再打只会续限流
                if (attempt == 0) sleepQuiet(600);
            }
        }
        String err = detail.length() == 0
                ? String.valueOf(YspLive.LAST_ERROR.get(key)) : detail.toString();
        LOG.e("ysp bk playlist " + key + " failed: " + err);
        YspLive.LAST_ERROR.put(key, err);
        long now = System.currentTimeMillis();
        PLAYLIST_FAIL_AT.put(key, now);
        int streak = (FAIL_STREAK.containsKey(key) ? FAIL_STREAK.get(key) : 0) + 1;
        FAIL_STREAK.put(key, streak);
        long backoff = Math.min(FAIL_BACKOFF_MAX_MS,
                FAIL_BACKOFF_BASE_MS << Math.min(streak - 1, 3));
        BACKOFF_UNTIL.put(key, now + backoff);
        RECENT_FAILS.put(key, now);
        Iterator<Map.Entry<String, Long>> failIt = RECENT_FAILS.entrySet().iterator();
        while (failIt.hasNext()) {
            if (now - failIt.next().getValue() > 60000) failIt.remove();
        }
        if (RECENT_FAILS.size() >= 3) {
            globalCooldownUntil = now + 30000;
            LOG.e("ysp global cooldown 30s, recent fails=" + RECENT_FAILS.keySet());
        }
        return null;
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String tryPlaylistUrls(String key, String defn, List<String> urls,
                                   StringBuilder detail, boolean prefetchSeg) {
        for (String url : urls) {
            try {
                YspLive.HttpResult result = YspLive.httpGet(url, STREAM_HEADERS, 9000);
                String body = result.bodyText();
                if (result.code == 200 && body.contains("#EXTM3U")) {
                    String rewritten = rewritePlaylist(body, result.finalUrl);
                    PLAYLIST_CACHE.put(key, rewritten);
                    PLAYLIST_AT.put(key, System.currentTimeMillis());
                    YspLive.LAST_ERROR.remove(key);
                    YspLive.promoteBkUrl(key, defn, url);
                    if (prefetchSeg) prefetchFirstSegment(key, body, result.finalUrl);
                    return rewritten;
                }
                appendDetail(detail, hostOf(url) + "=" + result.code);
            } catch (Throwable th) {
                appendDetail(detail, hostOf(url) + "=" + th.getClass().getSimpleName());
            }
        }
        return null;
    }

    private static void appendDetail(StringBuilder detail, String item) {
        if (detail.length() > 0) detail.append(' ');
        detail.append(item);
    }

    private Response playlistResponse(String playlist) {
        Response response = newFixedLengthResponse(Response.Status.OK,
                "application/vnd.apple.mpegurl", playlist);
        response.addHeader("Cache-Control", "no-cache");
        return response;
    }

    /**
     * 首片预取（照原 APK requestCurrentFirstSegment）：清单一出就后台带
     * 重试拉第一片进缓存，播放器来拉直接命中，起播不黑屏。
     * 单飞 + 每台 5 秒节流，清单高频刷新不会重复预取同一片。
     */
    private void prefetchFirstSegment(String key, String playlist, String baseUrl) {
        try {
            long now = System.currentTimeMillis();
            Long last = PREFETCH_SEG_AT.get(key);
            if (last != null && now - last < 5000) return;
            for (String line : playlist.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                final String target = resolve(baseUrl, trimmed);
                if (segCacheGet(target) != null) return;
                if (!PREFETCHING_SEG.add(key)) return;
                PREFETCH_SEG_AT.put(key, now);
                Thread thread = new Thread(() -> {
                    try {
                        YspLive.HttpResult result = fetchSegment(target, null);
                        if (result != null) cacheSegment(target, result);
                    } catch (Throwable ignored) {
                    } finally {
                        PREFETCHING_SEG.remove(key);
                    }
                }, "ysp-prefetch");
                thread.setDaemon(true);
                thread.start();
                return;
            }
        } catch (Throwable ignored) {
        }
    }

    private static synchronized SegEntry segCacheGet(String target) {
        SegEntry entry = SEG_CACHE.get(target);
        if (entry == null) return null;
        if (System.currentTimeMillis() - entry.at > SEG_CACHE_TTL_MS) {
            SEG_CACHE.remove(target);
            segCacheBytes -= entry.body.length;
            return null;
        }
        return entry;
    }

    private static synchronized void cacheSegment(String target, YspLive.HttpResult result) {
        if (result.code != 200 || result.body == null || result.body.length == 0) return;
        if (result.body.length > SEG_CACHE_MAX_BYTES) return;
        SegEntry old = SEG_CACHE.put(target, new SegEntry(result.body,
                result.contentType == null ? "video/mp2t" : result.contentType));
        segCacheBytes += result.body.length - (old == null ? 0 : old.body.length);
        Iterator<Map.Entry<String, SegEntry>> it = SEG_CACHE.entrySet().iterator();
        while (segCacheBytes > SEG_CACHE_MAX_BYTES && it.hasNext()) {
            Map.Entry<String, SegEntry> eldest = it.next();
            segCacheBytes -= eldest.getValue().body.length;
            it.remove();
        }
    }

    private String rewritePlaylist(String playlist, String baseUrl) throws Exception {
        StringBuilder sb = new StringBuilder(playlist.length() + 1024);
        for (String line : playlist.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                sb.append(rewriteUriAttr(line, baseUrl)).append('\n');
            } else {
                sb.append("/seg?u=").append(encodeSeg(resolve(baseUrl, trimmed))).append('\n');
            }
        }
        return sb.toString();
    }

    /** #EXT-X-KEY / #EXT-X-MAP 里的 URI="..." 也要走代理 */
    private String rewriteUriAttr(String line, String baseUrl) throws Exception {
        Matcher matcher = Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String replacement = "URI=\"/seg?u=" + encodeSeg(resolve(baseUrl, matcher.group(1))) + "\"";
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String resolve(String baseUrl, String ref) throws Exception {
        return new URL(new URL(baseUrl), ref).toString();
    }

    private static String encodeSeg(String url) {
        return YspCrypto.base64(url.getBytes(UTF8))
                .replace('+', '_').replace('/', '-').replace("=", "");
    }

    /**
     * 分片拉取带重试（照原 APK relayTry）：上游分片 CDN 经常先回
     * 403/502/空体，单次请求把错误码直接给播放器就是黑屏。
     * 只认 200/206 且有体，最多 6 次，间隔 120ms 起递增。
     */
    private YspLive.HttpResult fetchSegment(String target, String range) {
        YspLive.HttpResult last = null;
        for (int i = 0; i < 6; i++) {
            try {
                YspLive.HttpResult result =
                        YspLive.httpGet(target, SEG_HEADERS, 15000, range);
                last = result;
                if ((result.code == 200 || result.code == 206)
                        && result.body != null && result.body.length > 0) {
                    return result;
                }
            } catch (Throwable th) {
                LOG.e("ysp seg fetch failed host=" + hostOf(target) + " " + th);
            }
            if (i < 5) {
                try {
                    Thread.sleep(120L + i * 100L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return last;
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Throwable th) {
            return "?";
        }
    }

    /** 分片代理：带 qqlive UA + Referer 拉，不做域名白名单（只绑本机） */
    private Response segment(String target, String range) throws Exception {
        String scheme = new URL(target).getProtocol();
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            return text(403, "scheme not allowed");
        }
        boolean full = range == null || range.isEmpty()
                || range.trim().startsWith("bytes=0-");
        if (full) {
            SegEntry hit = segCacheGet(target);
            if (hit != null) {
                return newFixedLengthResponse(Response.Status.OK, hit.type,
                        new ByteArrayInputStream(hit.body), hit.body.length);
            }
        }
        YspLive.HttpResult result = fetchSegment(target, range);
        if (result == null || ((result.code != 200 && result.code != 206)
                || result.body == null || result.body.length == 0)) {
            int code = result == null ? -1 : result.code;
            LOG.e("ysp seg upstream failed code=" + code + " host=" + hostOf(target));
            YspLive.LAST_ERROR.put("seg:" + hostOf(target), "code=" + code);
            return text(502, "upstream seg failed code=" + code
                    + " host=" + hostOf(target));
        }
        // 二级清单（master playlist 的 variant）也会走 /seg 进来：
        // 里面分片行必须再改写一遍，不然播放器拿相对路径去本机根目录找，404 黑屏
        if (result.body.length < 1024 * 1024 && result.bodyText().contains("#EXTM3U")) {
            return playlistResponse(rewritePlaylist(result.bodyText(), result.finalUrl));
        }
        if (full) cacheSegment(target, result);
        String type = result.contentType == null ? "video/mp2t" : result.contentType;
        byte[] body = result.body;
        Response response = newFixedLengthResponse(
                statusFor(result.code), type,
                new ByteArrayInputStream(body), body.length);
        response.addHeader("Cache-Control", "no-cache");
        // Range 透传：上游回 206 时必须把 Content-Range 一起给播放器，
        // 不然播放器不知道这段字节对应文件哪一段，会反复重试甚至判流损坏。
        if (result.contentRange != null) {
            response.addHeader("Content-Range", result.contentRange);
        }
        if (result.acceptRanges != null) {
            response.addHeader("Accept-Ranges", result.acceptRanges);
        }
        if (result.etag != null) response.addHeader("ETag", result.etag);
        if (result.lastModified != null) {
            response.addHeader("Last-Modified", result.lastModified);
        }
        return response;
    }

    // ---------------- 预热 / 预取 / 保活（原 APK 没有，优化项） ----------------

    /** 从网关 URL 里认频道 key；不是内置源返回 null */
    private static String keyOfUrl(String url) {
        if (url == null || !url.contains("127.0.0.1")) return null;
        int bk = url.indexOf("/bk/");
        int bk2 = url.indexOf("/bk2/");
        String tail = null;
        if (bk2 >= 0) tail = url.substring(bk2 + 5);
        else if (bk >= 0) tail = url.substring(bk + 4);
        else {
            int slash = url.lastIndexOf('/');
            if (slash >= 0) tail = url.substring(slash + 1);
        }
        if (tail == null) return null;
        String key = tail.replace(".m3u8", "").toLowerCase();
        return YspChannels.BK_BY_KEY.containsKey(key) ? key : null;
    }

    /**
     * 进直播页/开始播放时调用（LivePlayActivity）：记当前台和播放计数，
     * 延迟 1.5 秒预取相邻卫视台清单（上下换台秒出），启动保活线程。
     * 预取只拉清单不拉首片、走合并+退避+熔断，不抢当前台带宽也不打爆上游。
     */
    public static void onChannelPlaying(String url) {
        try {
            ensureStarted();
            startKeepalive();
            String key = keyOfUrl(url);
            if (key == null) return;
            currentKey = key;
            lastServeAt = System.currentTimeMillis();
            PLAY_COUNT.put(key, PLAY_COUNT.containsKey(key) ? PLAY_COUNT.get(key) + 1 : 1);
            YspGateway gw = instance;
            if (gw == null) return;
            Thread thread = new Thread(() -> {
                sleepQuiet(1500);
                if (!key.equals(currentKey)) return;
                for (String neighbor : neighborsOf(key)) {
                    if (System.currentTimeMillis() < globalCooldownUntil) return;
                    if (inBackoff(neighbor)) continue;
                    Long at = PLAYLIST_AT.get(neighbor);
                    if (at != null && System.currentTimeMillis() - at < PLAYLIST_CACHE_MS) {
                        continue;
                    }
                    gw.refreshCoalesced(neighbor, false);
                }
            }, "ysp-neighbor-prefetch");
            thread.setDaemon(true);
            thread.start();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 上下键翻台防抖期间调用：目标台清单先后台备好，停手起播时直接命中。
     * 只备清单不记播放计数，快速划过一排台不会挨个真打（合并+缓存年龄挡着）。
     */
    public static void onChannelBrowsing(String url) {
        try {
            String key = keyOfUrl(url);
            if (key == null || YspChannels.OTT_BY_KEY.containsKey(key)) return;
            if (inBackoff(key)) return;
            Long at = PLAYLIST_AT.get(key);
            if (at != null && System.currentTimeMillis() - at < PLAYLIST_CACHE_MS) return;
            YspGateway gw = instance;
            if (gw == null) return;
            Thread thread = new Thread(() -> gw.refreshCoalesced(key, false),
                    "ysp-browse-prefetch");
            thread.setDaemon(true);
            thread.start();
        } catch (Throwable ignored) {
        }
    }

    /** BK 表顺序里的相邻卫视台（央视不预取，OTTCN 直连本来就快） */
    private static List<String> neighborsOf(String key) {
        List<String> out = new ArrayList<>();
        String[][] rows = YspChannels.BK;
        for (int i = 0; i < rows.length; i++) {
            if (!rows[i][0].equals(key)) continue;
            if (i > 0 && "卫视".equals(rows[i - 1][4])) out.add(rows[i - 1][0]);
            if (i + 1 < rows.length && "卫视".equals(rows[i + 1][4])) out.add(rows[i + 1][0]);
            break;
        }
        return out;
    }

    /**
     * 保活线程：当前台清单老了后台续上（切回来/长时间看不卡刷新），
     * 常用台（播过 2 次以上、最多 2 个）清单保持温热。
     * 5 分钟没人用网关就停手，不在后台无休止打上游。
     */
    private static synchronized void startKeepalive() {
        if (keepaliveStarted) return;
        keepaliveStarted = true;
        Thread thread = new Thread(() -> {
            while (true) {
                sleepQuiet(20000);
                try {
                    YspGateway gw = instance;
                    if (gw == null) continue;
                    if (System.currentTimeMillis() - lastServeAt > 5 * 60 * 1000L) continue;
                    if (System.currentTimeMillis() < globalCooldownUntil) continue;
                    String cur = currentKey;
                    if (cur != null && !YspChannels.OTT_BY_KEY.containsKey(cur)) {
                        Long at = PLAYLIST_AT.get(cur);
                        if (at == null || System.currentTimeMillis() - at > 10000) {
                            gw.triggerBackgroundRefresh(cur);
                        }
                    }
                    List<Map.Entry<String, Integer>> frequent =
                            new ArrayList<>(PLAY_COUNT.entrySet());
                    frequent.sort((a, b) -> b.getValue() - a.getValue());
                    int warmed = 0;
                    for (Map.Entry<String, Integer> e : frequent) {
                        if (warmed >= 2) break;
                        if (e.getValue() < 2 || e.getKey().equals(cur)) continue;
                        if (YspChannels.OTT_BY_KEY.containsKey(e.getKey())) continue;
                        Long at = PLAYLIST_AT.get(e.getKey());
                        if (at != null && System.currentTimeMillis() - at < 40000) continue;
                        gw.triggerBackgroundRefresh(e.getKey());
                        warmed++;
                    }
                } catch (Throwable ignored) {
                }
            }
        }, "ysp-keepalive");
        thread.setDaemon(true);
        thread.start();
    }

    private Response text(int code, String body) {
        return newFixedLengthResponse(statusFor(code),
                "text/plain; charset=utf-8", body == null ? "" : body);
    }

    /**
     * 状态码映射，永不返回 null。
     *
     * <p>NanoHTTPD 2.3.1 的 Status 枚举没有 502 / 504 / 308 / 422 等码，
     * {@code Status.lookup} 查不到返回 null，塞进 Response 后 send() 时
     * 抛 {@code Error: Status can't be null}，网关线程直接把整个 App 带崩
     * （卫视看一会分片上游回 502 就闪退，真机已复现）。查不到就按码段
     * 归到最接近的枚举值。
     */
    static Response.Status statusFor(int code) {
        Response.Status status = Response.Status.lookup(code);
        if (status != null) return status;
        if (code >= 200 && code < 300) return Response.Status.OK;
        if (code >= 300 && code < 400) return Response.Status.REDIRECT;
        if (code == 404) return Response.Status.NOT_FOUND;
        if (code >= 400 && code < 500) return Response.Status.BAD_REQUEST;
        return Response.Status.INTERNAL_ERROR;
    }
}
