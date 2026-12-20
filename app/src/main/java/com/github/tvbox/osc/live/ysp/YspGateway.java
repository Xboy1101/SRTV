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
 *   <li>{@code /cctv1.m3u8} 央视 OTTCN：清单代理（照 ds 5.2.5），网关拉
 *       带签名清单、4 秒缓存、分片绝对化后播放器直连 CDN；清单拉不到
 *       回退旧清单，再不行 302 带签名地址，最后 302 央视频备线；</li>
 *   <li>{@code /bk/bjws.m3u8} 卫视 bkliveinfo：网关带 qqlive UA + Referer
 *       （加接口下发的 http_header）拉播放列表，分片改写成
 *       {@code /seg?u=&k=} 走网关代理；主线 CDN 挂了分片自动换
 *       backurl 备线 origin 重试（照 ds 5.2.5 altHosts）；</li>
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
     * 旧清单兜底上限：刷新全失败/退避中也只给 2 分钟内的旧清单。
     * 之前无上限，上游持续挂时播放器一直拿到过期清单（分片早失效），
     * 清单请求却回 200，自动换线不触发，卡死在这一条线上。
     * 超过上限回 502，播放器立刻换备线/配置源。
     */
    private static final long BK_STALE_MAX_MS = 120000;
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
    /**
     * 央视清单代理缓存（照 ds 5.2.5 ottcnPlaylist）：4 秒内直接给，
     * 过期同步刷新，刷新失败给旧清单。之前 302 直连，播放器每轮轮询
     * 都直打 CDN 清单、签名地址过期还要整线重连；代理后清单在网关
     * 合并缓存，切台命中缓存秒出，CDN 只承受网关一份请求。
     */
    private static final long OTT_PLAYLIST_CACHE_MS = 4000;
    /** 央视旧清单兜底上限，理由同卫视 BK_STALE_MAX_MS，超了走 302 备线 */
    private static final long OTT_STALE_MAX_MS = 60000;
    /** 央视清单刷新失败后歇 15 秒再试，防播放器轮询每轮都真打 CDN */
    private static final long OTT_FAIL_THROTTLE_MS = 15000;
    private static final Map<String, String> OTT_PLAYLIST_CACHE = new ConcurrentHashMap<>();
    private static final Map<String, Long> OTT_PLAYLIST_AT = new ConcurrentHashMap<>();
    private static final Map<String, Long> OTT_FAIL_AT = new ConcurrentHashMap<>();
    /**
     * 卫视 backurl 备线 origin（照 ds 5.2.5 altHosts）：上次刷新成功时
     * 候选地址里除胜出者外、路径首段相同的其它 CDN origin。
     * 分片在主线 CDN 上 403/502 时换 origin 拼同一路径重试，
     * 不用等清单刷新或播放器换线。key 是「频道|清晰度」，
     * FHD/HD 的备线 origin 不能串用（清单路径/签名都不同）。
     */
    private static final Map<String, List<String>> BK_ALT_ORIGINS = new ConcurrentHashMap<>();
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
                // 卫视真备线在主线内部：bkliveinfo 返回的 backurl 备用
                // CDN，分片失败自动换 origin（照 ds 5.2.5）。
                // /bk2/ 是再下一层：强制 hd + 重新取址，主线连 backurl
                // 都挂时播放器自动换线过来；后面还跟着配置源同名频道
                // 线路（合并顺序），三层兜底。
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
                List<String> k = params.get("k");
                String segKey = k == null || k.isEmpty() ? null : k.get(0);
                List<String> d = params.get("d");
                String segDefn = d == null || d.isEmpty() ? null : d.get(0);
                if (!"fhd".equals(segDefn) && !"hd".equals(segDefn)) segDefn = null;
                return segment(target, session.getHeaders().get("range"), segKey, segDefn);
            }
            Matcher matcher = OTT_PATH.matcher(uri);
            if (matcher.matches()) {
                String key = matcher.group(1).toLowerCase();
                if (YspChannels.OTT_BY_KEY.containsKey(key)) return ottPlaylist(key);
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
                .append(" segCache=").append(segCacheBytes / 1024).append("KB")
                .append(" bkAltOrigins=").append(BK_ALT_ORIGINS.size())
                .append(" ottPlCache=").append(OTT_PLAYLIST_CACHE.size()).append('\n');
        if (currentKey != null) {
            for (String defn : new String[]{"fhd", "hd"}) {
                List<String> origins = BK_ALT_ORIGINS.get(currentKey + "|" + defn);
                if (origins != null && !origins.isEmpty()) {
                    sb.append(currentKey).append('/').append(defn)
                            .append(" backurl origins=").append(origins).append('\n');
                }
            }
        }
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

    /**
     * 央视清单代理（照 ds 5.2.5 ottcnPlaylist）：网关拉带签名清单，
     * 分片行绝对化成 CDN 直连地址（不走 /seg，播放器 UA 已是 qqlive），
     * 4 秒缓存 + 同频道刷新合并。刷新失败先给旧清单，再不行 302
     * 带签名地址（老行为），取不到流 302 央视频备线，播放器无感。
     */
    private Response ottPlaylist(String key) {
        lastServeAt = System.currentTimeMillis();
        String cached = OTT_PLAYLIST_CACHE.get(key);
        Long at = OTT_PLAYLIST_AT.get(key);
        long age = at == null ? Long.MAX_VALUE : System.currentTimeMillis() - at;
        if (cached != null && age < OTT_PLAYLIST_CACHE_MS) {
            return playlistResponse(cached);
        }
        Long failAt = OTT_FAIL_AT.get(key);
        boolean throttled = failAt != null
                && System.currentTimeMillis() - failAt < OTT_FAIL_THROTTLE_MS;
        if (!throttled) {
            String fresh = ottRefreshCoalesced(key);
            if (fresh != null) return playlistResponse(fresh);
            cached = OTT_PLAYLIST_CACHE.get(key);
            at = OTT_PLAYLIST_AT.get(key);
            age = at == null ? Long.MAX_VALUE : System.currentTimeMillis() - at;
        }
        if (cached != null && age < OTT_STALE_MAX_MS) return playlistResponse(cached);
        List<String> urls = YspLive.ottUrls(key);
        // FOUND 是 302；REDIRECT 在 NanoHTTPD 里是 301 永久跳转，
        // 签名地址会过期，不能让播放器/中间缓存把旧地址记死
        Response response = newFixedLengthResponse(Response.Status.FOUND,
                "text/plain", "");
        // OTTCN 取不到流直接 302 到央视频备线，不用等报错再自动换线
        // （换线要重建播放器，慢几秒）。
        response.addHeader("Location",
                urls.isEmpty() ? "/bk/" + key + ".m3u8" : urls.get(0));
        return response;
    }

    /** 同频道清单刷新合并，后来者等先行者（和卫视 refreshCoalesced 一套） */
    private String ottRefreshCoalesced(String key) {
        String inflightKey = "ott:" + key;
        CountDownLatch mine = new CountDownLatch(1);
        CountDownLatch existing = INFLIGHT.putIfAbsent(inflightKey, mine);
        if (existing != null) {
            try {
                existing.await(9000, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String waited = OTT_PLAYLIST_CACHE.get(key);
            Long waitedAt = OTT_PLAYLIST_AT.get(key);
            return waited != null && waitedAt != null
                    && System.currentTimeMillis() - waitedAt < OTT_STALE_MAX_MS
                    ? waited : null;
        }
        try {
            // 等锁期间别人可能刚刷完
            String cached = OTT_PLAYLIST_CACHE.get(key);
            Long at = OTT_PLAYLIST_AT.get(key);
            if (cached != null && at != null
                    && System.currentTimeMillis() - at < OTT_PLAYLIST_CACHE_MS) {
                return cached;
            }
            return ottRefreshPlaylist(key);
        } finally {
            INFLIGHT.remove(inflightKey, mine);
            mine.countDown();
        }
    }

    private String ottRefreshPlaylist(String key) {
        StringBuilder detail = new StringBuilder();
        List<String> urls = YspLive.ottUrls(key);
        int authFails = 0;
        for (String url : urls) {
            try {
                // 拉清单只带 UA（照 ds 5.2.5），多带 Referer 反而可能被拒
                YspLive.HttpResult result = YspLive.httpGet(url,
                        new String[][]{{"User-Agent", "qqlive"}}, 8000);
                String body = result.bodyText().trim();
                if (result.code == 200 && body.startsWith("#EXTM3U")
                        && body.contains("#EXTINF")) {
                    String absolutized = absolutizePlaylist(body, result.finalUrl);
                    OTT_PLAYLIST_CACHE.put(key, absolutized);
                    OTT_PLAYLIST_AT.put(key, System.currentTimeMillis());
                    OTT_FAIL_AT.remove(key);
                    YspLive.LAST_ERROR.remove("ott:" + key);
                    return absolutized;
                }
                if (result.code == 401 || result.code == 403) authFails++;
                appendDetail(detail, hostOf(url) + "=" + result.code);
            } catch (Throwable th) {
                appendDetail(detail,
                        hostOf(url) + "=" + th.getClass().getSimpleName());
            }
        }
        if (detail.length() > 0) {
            YspLive.LAST_ERROR.put("ott:" + key, "playlist " + detail);
            LOG.e("ysp ott playlist " + key + " failed: " + detail);
        }
        OTT_FAIL_AT.put(key, System.currentTimeMillis());
        // 候选地址全被 401/403，多半签名过期：清掉签名缓存，
        // 歇完节流后重新取址，而不是拿同一批死地址反复试
        if (!urls.isEmpty() && authFails == urls.size()) {
            YspLive.invalidate("ott:" + key);
        }
        return null;
    }

    /** 清单分片行和 URI 属性绝对化成 CDN 直连（照 ds 5.2.5 absolutizePlaylist） */
    private String absolutizePlaylist(String playlist, String baseUrl) throws Exception {
        StringBuilder sb = new StringBuilder(playlist.length() + 1024);
        for (String line : playlist.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                sb.append('\n');
            } else if (trimmed.startsWith("#")) {
                Matcher matcher = Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
                StringBuffer buf = new StringBuffer();
                while (matcher.find()) {
                    matcher.appendReplacement(buf, Matcher.quoteReplacement(
                            "URI=\"" + resolve(baseUrl, matcher.group(1)) + "\""));
                }
                matcher.appendTail(buf);
                sb.append(buf).append('\n');
            } else {
                sb.append(resolve(baseUrl, trimmed)).append('\n');
            }
        }
        return sb.toString();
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
            if (cached != null && age < BK_STALE_MAX_MS) return playlistResponse(cached);
            String err = YspLive.LAST_ERROR.get(key);
            return text(502, "no playlist: " + key + " (" + err + ")");
        }
        String fresh = refreshCoalesced(key, key, true, null);
        if (fresh != null) return playlistResponse(fresh);
        if (cached != null && age < BK_STALE_MAX_MS) return playlistResponse(cached);
        String err = YspLive.LAST_ERROR.get(key);
        return text(502, "no playlist: " + key + " (" + err + ")");
    }

    /**
     * 卫视备线 /bk2/：强制 hd + 重新取址。清单缓存、退避都和主线分开
     * （cacheKey = key#hd）：之前共用缓存，切到备线可能直接拿到
     * 15 秒内的 FHD 清单，换线等于没换；备线失败的退避还会把
     * 没试过的主线一起挡住。主线退避中备线仍可试（不同尝试），
     * 但同一台备线 15 秒内只真打一轮，防自动换线连环打。
     */
    private static final Map<String, Long> BK2_LAST_TRY = new ConcurrentHashMap<>();

    private Response bkPlaylistHd(String key) throws Exception {
        if (!YspChannels.BK_BY_KEY.containsKey(key)) return text(404, "no channel: " + key);
        lastServeAt = System.currentTimeMillis();
        String cacheKey = key + "#hd";
        String cached = PLAYLIST_CACHE.get(cacheKey);
        Long at = PLAYLIST_AT.get(cacheKey);
        long age = at == null ? Long.MAX_VALUE : System.currentTimeMillis() - at;
        if (cached != null && age < PLAYLIST_CACHE_MS) return playlistResponse(cached);
        if (inBackoff(cacheKey)) {
            if (cached != null && age < BK_STALE_MAX_MS) return playlistResponse(cached);
            return text(502, "no playlist hd: " + key);
        }
        Long lastTry = BK2_LAST_TRY.get(key);
        if (lastTry != null && System.currentTimeMillis() - lastTry < 15000) {
            if (cached != null && age < BK_STALE_MAX_MS) return playlistResponse(cached);
            return text(502, "no playlist hd: " + key);
        }
        BK2_LAST_TRY.put(key, System.currentTimeMillis());
        YspLive.invalidate("bk:" + key + ":hd");
        String fresh = refreshCoalesced(cacheKey, key, true, "hd");
        if (fresh != null) return playlistResponse(fresh);
        if (cached != null && age < BK_STALE_MAX_MS) return playlistResponse(cached);
        String err = YspLive.LAST_ERROR.get(cacheKey);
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
                refreshCoalesced(key, key, true, null);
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
    private String refreshCoalesced(String cacheKey, String key,
                                    boolean prefetchSeg, String forceDefn) {
        CountDownLatch mine = new CountDownLatch(1);
        CountDownLatch existing = INFLIGHT.putIfAbsent(cacheKey, mine);
        if (existing != null) {
            try {
                existing.await(9000, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String waited = PLAYLIST_CACHE.get(cacheKey);
            Long waitedAt = PLAYLIST_AT.get(cacheKey);
            return waited != null && waitedAt != null
                    && System.currentTimeMillis() - waitedAt < BK_STALE_MAX_MS
                    ? waited : null;
        }
        try {
            return refreshPlaylist(cacheKey, key, prefetchSeg, forceDefn);
        } finally {
            INFLIGHT.remove(cacheKey, mine);
            mine.countDown();
        }
    }

    /**
     * 同步刷新清单：候选地址逐条试（403 换下一条 CDN），全挂清缓存
     * 重新取址再试，fhd 全挂降 hd。上次 hd 救回来的台先试 hd。
     * 全失败记指数退避 + 全局熔断计数；成功清退避、记胜出清晰度。
     */
    private String refreshPlaylist(String cacheKey, String key,
                                   boolean prefetchSeg, String forceDefn) {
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
                String hit = tryPlaylistUrls(cacheKey, key, defn,
                        YspLive.bkUrls(key, defn), detail, prefetchSeg);
                if (hit != null) {
                    FAIL_STREAK.remove(cacheKey);
                    BACKOFF_UNTIL.remove(cacheKey);
                    PLAYLIST_FAIL_AT.remove(cacheKey);
                    RECENT_FAILS.remove(key);
                    // 显式 /bk2/ 成功不改主线清晰度偏好：用户切备线
                    // 不等于主线以后该先试 hd
                    if (forceDefn == null) {
                        LAST_GOOD_DEFN.put(key, defn);
                        LAST_GOOD_DEFN_AT.put(key, System.currentTimeMillis());
                    }
                    return hit;
                }
                YspLive.invalidate("bk:" + key + ":" + defn);
                // 第二轮重新取址前歇一下：刚被 403 立刻再打只会续限流
                if (attempt == 0) sleepQuiet(600);
            }
        }
        String err = detail.length() == 0
                ? String.valueOf(YspLive.LAST_ERROR.get(key)) : detail.toString();
        LOG.e("ysp bk playlist " + cacheKey + " failed: " + err);
        YspLive.LAST_ERROR.put(cacheKey, err);
        long now = System.currentTimeMillis();
        PLAYLIST_FAIL_AT.put(cacheKey, now);
        int streak = (FAIL_STREAK.containsKey(cacheKey)
                ? FAIL_STREAK.get(cacheKey) : 0) + 1;
        FAIL_STREAK.put(cacheKey, streak);
        long backoff = Math.min(FAIL_BACKOFF_MAX_MS,
                FAIL_BACKOFF_BASE_MS << Math.min(streak - 1, 3));
        BACKOFF_UNTIL.put(cacheKey, now + backoff);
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

    /**
     * 基础头 + 接口下发的 http_header 合并（照 ds 5.2.5：清单和分片
     * 都带 uid / user-agent）。下发的 user-agent 覆盖写死的 qqlive。
     */
    private static String[][] mergedHeaders(String[][] base, String key, String defn) {
        Map<String, String> extra = defn == null
                ? java.util.Collections.<String, String>emptyMap()
                : YspLive.bkHeaders(key, defn);
        if (extra.isEmpty()) return base;
        List<String[]> merged = new ArrayList<>();
        for (String[] h : base) {
            boolean overridden = false;
            for (String name : extra.keySet()) {
                if (name.equalsIgnoreCase(h[0])) overridden = true;
            }
            if (!overridden) merged.add(h);
        }
        for (Map.Entry<String, String> e : extra.entrySet()) {
            merged.add(new String[]{e.getKey(), e.getValue()});
        }
        return merged.toArray(new String[0][]);
    }

    private String tryPlaylistUrls(String cacheKey, String key, String defn,
                                   List<String> urls,
                                   StringBuilder detail, boolean prefetchSeg) {
        for (String url : urls) {
            try {
                YspLive.HttpResult result = YspLive.httpGet(url,
                        mergedHeaders(STREAM_HEADERS, key, defn), 9000);
                String body = result.bodyText();
                if (result.code == 200 && body.contains("#EXTM3U")) {
                    String rewritten = rewritePlaylist(body, result.finalUrl, key, defn);
                    // 记 backurl 备线 origin：分片在胜出 CDN 上挂了
                    // 换 origin 拼同一路径重试（照 ds 5.2.5 altHosts）。
                    // 按清晰度分开存，FHD 分片不能换到 HD 的 origin 上
                    BK_ALT_ORIGINS.put(key + "|" + defn, altOrigins(urls, url));
                    PLAYLIST_CACHE.put(cacheKey, rewritten);
                    PLAYLIST_AT.put(cacheKey, System.currentTimeMillis());
                    YspLive.LAST_ERROR.remove(cacheKey);
                    YspLive.promoteBkUrl(key, defn, url);
                    if (prefetchSeg) {
                        prefetchFirstSegment(key, defn, body, result.finalUrl);
                    }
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
    private void prefetchFirstSegment(String key, String defn,
                                      String playlist, String baseUrl) {
        try {
            String prefetchKey = key + "|" + defn;
            long now = System.currentTimeMillis();
            Long last = PREFETCH_SEG_AT.get(prefetchKey);
            if (last != null && now - last < 5000) return;
            for (String line : playlist.split("\n")) {
                String trimmed = line.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                final String target = resolve(baseUrl, trimmed);
                if (segCacheGet(target) != null) return;
                if (!PREFETCHING_SEG.add(prefetchKey)) return;
                PREFETCH_SEG_AT.put(prefetchKey, now);
                Thread thread = new Thread(() -> {
                    try {
                        YspLive.HttpResult result =
                                fetchSegment(target, null, key, defn);
                        if (result != null) cacheSegment(target, result);
                    } catch (Throwable ignored) {
                    } finally {
                        PREFETCHING_SEG.remove(prefetchKey);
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

    private String rewritePlaylist(String playlist, String baseUrl,
                                   String key, String defn) throws Exception {
        StringBuilder sb = new StringBuilder(playlist.length() + 1024);
        for (String line : playlist.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                sb.append(rewriteUriAttr(line, baseUrl, key, defn)).append('\n');
            } else {
                sb.append(segUrl(resolve(baseUrl, trimmed), key, defn)).append('\n');
            }
        }
        return sb.toString();
    }

    /**
     * 分片代理地址带频道 key + 清晰度：分片失败时换哪台哪档的
     * backurl 备线、用哪档的 uid/UA，都靠它认，不能靠「上次成功
     * 清晰度」猜——FHD/HD 并发时必串。
     */
    private static String segUrl(String target, String key, String defn) {
        String url = "/seg?u=" + encodeSeg(target);
        if (key != null) url += "&k=" + key;
        if (defn != null) url += "&d=" + defn;
        return url;
    }

    /** #EXT-X-KEY / #EXT-X-MAP 里的 URI="..." 也要走代理 */
    private String rewriteUriAttr(String line, String baseUrl,
                                  String key, String defn) throws Exception {
        Matcher matcher = Pattern.compile("URI=\"([^\"]+)\"").matcher(line);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String replacement = "URI=\""
                    + segUrl(resolve(baseUrl, matcher.group(1)), key, defn) + "\"";
            matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * backurl 备线 origin 表（照 ds 5.2.5 altHosts）：候选地址里
     * 路径首段和胜出者相同、origin 不同的，记下 origin。
     * 分片路径在各 CDN 上一致，换 origin 拼同一路径就能拉。
     */
    static List<String> altOrigins(List<String> urls, String winner) {
        List<String> origins = new ArrayList<>();
        try {
            String winnerOrigin = originOf(winner);
            String winnerHead = pathHead(winner);
            for (String url : urls) {
                String origin = originOf(url);
                if (origin == null || origin.equals(winnerOrigin)) continue;
                if (!winnerHead.equals(pathHead(url))) continue;
                if (!origins.contains(origin)) origins.add(origin);
            }
        } catch (Throwable ignored) {
        }
        return origins;
    }

    private static String originOf(String url) {
        try {
            URL parsed = new URL(url);
            StringBuilder sb = new StringBuilder();
            sb.append(parsed.getProtocol()).append("://").append(parsed.getHost());
            if (parsed.getPort() >= 0) sb.append(':').append(parsed.getPort());
            return sb.toString();
        } catch (Throwable th) {
            return null;
        }
    }

    private static String pathHead(String url) {
        try {
            String path = new URL(url).getPath().replaceAll("^/+", "");
            return path.split("/", 2)[0];
        } catch (Throwable th) {
            return "";
        }
    }

    private static String pathOf(String url) {
        try {
            URL parsed = new URL(url);
            String path = parsed.getPath();
            return parsed.getQuery() == null ? path : path + "?" + parsed.getQuery();
        } catch (Throwable th) {
            return url;
        }
    }

    private static String resolve(String baseUrl, String ref) throws Exception {
        return new URL(new URL(baseUrl), ref).toString();
    }

    private static String encodeSeg(String url) {
        return YspCrypto.base64(url.getBytes(UTF8))
                .replace('+', '_').replace('/', '-').replace("=", "");
    }

    /**
     * 分片拉取带重试 + backurl 备线换 origin（照 ds 5.2.5 fetchSegment）：
     * 候选 = 原地址 + 备线 origin 拼同一路径，去重后逐个试；
     * 没备线只重试原地址一次。只认 200/206 且有体。
     * 有备线时单次超时压短（首试 3.5 秒、中间 6 秒、末试 10 秒），
     * 主线 CDN 卡死不拖着播放器一起等；没备线保持原来的 15 秒。
     * 请求头带接口下发的 http_header（uid / user-agent）。
     */
    private YspLive.HttpResult fetchSegment(String target, String range,
                                            String key, String defn) {
        // 没带清晰度的旧地址才回退猜上次成功档，新改写的都带 d=
        String effectiveDefn = defn != null ? defn
                : key == null ? null : LAST_GOOD_DEFN.get(key);
        List<String> alts = key == null || effectiveDefn == null ? null
                : BK_ALT_ORIGINS.get(key + "|" + effectiveDefn);
        List<String> candidates = segmentCandidates(target, alts);
        boolean hasAlt = false;
        for (String candidate : candidates) {
            if (!candidate.equals(target)) hasAlt = true;
        }
        String[][] headers = mergedHeaders(SEG_HEADERS, key,
                effectiveDefn == null ? "fhd" : effectiveDefn);
        YspLive.HttpResult last = null;
        for (int i = 0; i < candidates.size(); i++) {
            String candidate = candidates.get(i);
            int timeout = !hasAlt ? 15000
                    : i == 0 ? 3500 : i < candidates.size() - 1 ? 6000 : 10000;
            try {
                YspLive.HttpResult result =
                        YspLive.httpGet(candidate, headers, timeout, range);
                last = result;
                if ((result.code == 200 || result.code == 206)
                        && result.body != null && result.body.length > 0) {
                    if (i > 0) {
                        LOG.i("ysp seg failover ok key=" + key
                                + " host=" + hostOf(candidate) + " try=" + (i + 1));
                    }
                    return result;
                }
            } catch (Throwable th) {
                LOG.e("ysp seg fetch failed host=" + hostOf(candidate) + " " + th);
            }
            if (i < candidates.size() - 1) {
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

    /**
     * 分片候选地址：原地址 + 备线 origin 拼同一路径，去重、最多 6 个。
     * 没有备线时只额外重试原地址一次——之前拿同一 URL 填满 6 次，
     * 单次超时 15 秒，最坏白等 90 秒，播放器早判死了。
     */
    static List<String> segmentCandidates(String target, List<String> altOrigins) {
        List<String> candidates = new ArrayList<>();
        candidates.add(target);
        if (altOrigins != null) {
            for (String origin : altOrigins) {
                String alt = origin + pathOf(target);
                if (!candidates.contains(alt)) candidates.add(alt);
                if (candidates.size() >= 6) break;
            }
        }
        if (candidates.size() == 1) candidates.add(target);
        return candidates;
    }

    /**
     * 只有没带 Range 的请求才算完整请求、才许命中完整分片缓存。
     * bytes=0- / bytes=0-999 都是 Range，命中缓存回 200 全文
     * 会破坏播放器期望的 206/Content-Range 语义。
     */
    static boolean isFullRequest(String range) {
        return range == null || range.trim().isEmpty();
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Throwable th) {
            return "?";
        }
    }

    /** 分片代理：带 qqlive UA + Referer 拉，不做域名白名单（只绑本机） */
    private Response segment(String target, String range,
                             String key, String defn) throws Exception {
        if (!YspLive.publicUrlAllowed(target)) {
            return text(403, "target not allowed");
        }
        boolean full = isFullRequest(range);
        if (full) {
            SegEntry hit = segCacheGet(target);
            if (hit != null) {
                return newFixedLengthResponse(Response.Status.OK, hit.type,
                        new ByteArrayInputStream(hit.body), hit.body.length);
            }
        }
        YspLive.HttpResult result = fetchSegment(target, range, key, defn);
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
            return playlistResponse(rewritePlaylist(
                    result.bodyText(), result.finalUrl, key, defn));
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
                    gw.refreshCoalesced(neighbor, neighbor, false, null);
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
            if (key == null) return;
            if (YspChannels.OTT_BY_KEY.containsKey(key)) {
                // 央视清单代理后也能预取：防抖期间把清单备进 4 秒缓存，
                // 停手起播直接命中，不用等网关同步拉清单
                Long ottAt = OTT_PLAYLIST_AT.get(key);
                if (ottAt != null
                        && System.currentTimeMillis() - ottAt < OTT_PLAYLIST_CACHE_MS) {
                    return;
                }
                YspGateway ottGw = instance;
                if (ottGw == null) return;
                Thread ottThread = new Thread(() -> ottGw.ottRefreshCoalesced(key),
                        "ysp-ott-browse-prefetch");
                ottThread.setDaemon(true);
                ottThread.start();
                return;
            }
            if (inBackoff(key)) return;
            Long at = PLAYLIST_AT.get(key);
            if (at != null && System.currentTimeMillis() - at < PLAYLIST_CACHE_MS) return;
            YspGateway gw = instance;
            if (gw == null) return;
            Thread thread = new Thread(() -> gw.refreshCoalesced(key, key, false, null),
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
        // 3xx 归 FOUND(302)：REDIRECT 是 301 永久跳转，签名地址会过期不能记死
        if (code >= 300 && code < 400) return Response.Status.FOUND;
        if (code == 404) return Response.Status.NOT_FOUND;
        if (code >= 400 && code < 500) return Response.Status.BAD_REQUEST;
        return Response.Status.INTERNAL_ERROR;
    }
}
