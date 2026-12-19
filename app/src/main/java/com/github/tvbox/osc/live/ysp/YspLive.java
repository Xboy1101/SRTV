package com.github.tvbox.osc.live.ysp;

import com.github.tvbox.osc.util.LOG;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 央视频取流：OTTCN（央视）+ bkliveinfo（卫视）两条链路。
 *
 * <p>播放地址缓存 5 分钟；上游接口请求全局节流，相邻两次间隔随机 700~950ms。
 * 之前央视频源就是被限流打死的，节流别去掉。失败也记 10 秒负缓存，
 * 播放器连环重试时不会把接口打爆。
 */
final class YspLive {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final long CACHE_TTL_MS = 5 * 60 * 1000L;
    private static final long FAIL_TTL_MS = 10 * 1000L;
    private static final Random RANDOM = new Random();

    private static final String Q_UA =
            "QV%3D1%26PR%3DVIDEO%26PT%3DICNNEWTV%26CHID%3D16243%26RL%3D2400*1080%26VN%3D14.2.0"
                    + "%26VN_CODE%3D1420009%26SV%3D9%26SI%3D28%26VN_BUILD%3D9%26DV%3Dmarlin"
                    + "%26MD%3DXD-SDD08-2107%26BD%3DXD-SDD08-2107%26DE%3D%26MF%3DXiaodu"
                    + "%26HOST_API%3D6%26HOST_VN%3D14.2.0%26HOST_VC%3D1420009%26HOST_VB%3D9"
                    + "%26TVKPlatform%3D4010603%26AppInfo%3D7.4.2_7420";

    private static final class CacheEntry {
        List<String> urls;
        long at;
        boolean failed;
    }

    private static final Map<String, CacheEntry> CACHE = new ConcurrentHashMap<>();
    /** 每频道最近一次取流失败原因，给网关 /diag 和失败响应体用，方便截图定位 */
    static final Map<String, String> LAST_ERROR = new ConcurrentHashMap<>();
    private static final Object GATE = new Object();
    private static long lastApiAt = 0;

    private YspLive() {
    }

    /** 上游接口节流：全局串行，相邻请求间隔随机 700~950ms */
    private static void throttle() throws InterruptedException {
        synchronized (GATE) {
            long wait = lastApiAt + 700 + RANDOM.nextInt(251) - System.currentTimeMillis();
            if (wait > 0) Thread.sleep(wait);
            lastApiAt = System.currentTimeMillis();
        }
    }

    private static List<String> cached(String cacheKey) {
        CacheEntry entry = CACHE.get(cacheKey);
        if (entry == null) return null;
        long age = System.currentTimeMillis() - entry.at;
        if (entry.failed) return age < FAIL_TTL_MS ? new ArrayList<String>() : null;
        return age < CACHE_TTL_MS ? entry.urls : null;
    }

    private static List<String> store(String cacheKey, List<String> urls) {
        CacheEntry entry = new CacheEntry();
        entry.urls = urls;
        entry.at = System.currentTimeMillis();
        entry.failed = urls == null || urls.isEmpty();
        CACHE.put(cacheKey, entry);
        return entry.failed ? new ArrayList<String>() : urls;
    }

    static void invalidate(String cacheKey) {
        CACHE.remove(cacheKey);
    }

    /**
     * 同一 cacheKey 的并发取流合并（照原 APK inflight coalesce）：切台预取、
     * 后台刷新、播放器轮询同时撞上同一频道时，只有一个真去打接口，
     * 其余等它完成直接用缓存。之前只有节流串行化「开始时刻」，
     * 并发请求还是会一个接一个真打，403 限流就是这么攒出来的。
     */
    private static final Map<String, Object> INFLIGHT_LOCKS = new ConcurrentHashMap<>();

    private static Object lockFor(String cacheKey) {
        Object lock = INFLIGHT_LOCKS.get(cacheKey);
        if (lock == null) {
            Object fresh = new Object();
            lock = INFLIGHT_LOCKS.putIfAbsent(cacheKey, fresh);
            if (lock == null) lock = fresh;
        }
        return lock;
    }

    /**
     * 胜出候选地址置顶（照原 APK bkRefresh 成功后重排 urls）：
     * 哪条 CDN 这次拉清单成功，下次刷新先试它，不再每轮从排序头
     * 把 403 的那条先挨一遍。
     */
    static void promoteBkUrl(String key, String defn, String winner) {
        CacheEntry entry = CACHE.get("bk:" + key + ":" + defn);
        if (entry == null || entry.urls == null || entry.urls.size() < 2) return;
        synchronized (entry) {
            if (entry.urls.remove(winner)) entry.urls.add(0, winner);
        }
    }

    // ---------------- OTTCN 央视 ----------------

    /** 返回带签名 m3u8 地址列表，失败返回空表 */
    static List<String> ottUrls(String key) {
        synchronized (lockFor("ott:" + key)) {
            return ottUrlsLocked(key);
        }
    }

    private static List<String> ottUrlsLocked(String key) {
        String cacheKey = "ott:" + key;
        List<String> hit = cached(cacheKey);
        if (hit != null) return hit;
        String[] row = YspChannels.OTT_BY_KEY.get(key);
        if (row == null) return new ArrayList<>();
        try {
            throttle();
            long cnlid = Long.parseLong(row[1]);
            YspCrypto.OttCKey k = YspCrypto.ottCKey(cnlid);
            String guid = YspCrypto.hexLower(YspCrypto.randomBytes(16)).toUpperCase();
            String flow = guid.substring(0, 8) + "-" + guid.substring(8, 12) + "-"
                    + guid.substring(12, 16) + "-" + guid.substring(16, 20) + "-"
                    + guid.substring(20) + "_" + k.tsMs + "_4010603";
            StringBuilder q = new StringBuilder("https://tv.t002.ottcn.com/getliveinfo/?");
            param(q, "spptype", "4,5,6,7,8,9,10,11,12");
            param(q, "format_support", "2");
            param(q, "spwm", "3");
            param(q, "appver", "V8.6.995.14200");
            param(q, "defnpayver", "3");
            param(q, "randnum", String.valueOf(Math.random()));
            param(q, "pid", row[2]);
            param(q, "platform", "4010603");
            param(q, "encrypt_ver", "4.2");
            param(q, "livedrm", "8");
            param(q, "cKey", k.cKey);
            param(q, "sprichver", "2.0.0");
            param(q, "ssv", "1");
            param(q, "abuserid", guid);
            param(q, "hdcp", "1");
            param(q, "cnlid", row[1]);
            param(q, "defnsrc", "1");
            param(q, "spau", "1");
            param(q, "net_type", "1");
            param(q, "defn", "fhd");
            param(q, "incver", "14200");
            param(q, "defnswitch", "0");
            param(q, "spm3u8tag", "16");
            param(q, "spsrt", "1");
            param(q, "sprichtype", "smart_speed");
            param(q, "appid", "1033");
            param(q, "guid", guid);
            param(q, "tm", String.valueOf(k.ts));
            param(q, "cmd", "2");
            param(q, "caplv", "1");
            param(q, "flowid", flow);
            param(q, "timeforhj", String.valueOf(k.tsMs));
            HttpResult result = httpGet(q.toString(), new String[][]{
                    {"User-Agent", "qqlive"},
                    {"single_thread_mode", "1"},
                    {"Q-UA", Q_UA},
                    {"Accept", "application/json"},
            }, 8000);
            List<String> urls = new ArrayList<>();
            if (result.code >= 200 && result.code < 300) {
                JsonObject root = JsonParser.parseString(result.bodyText()).getAsJsonObject();
                if (root.has("retcode") && root.get("retcode").getAsInt() == 0
                        && root.has("play_list")) {
                    JsonArray playList = root.getAsJsonArray("play_list");
                    if (playList.size() > 0) {
                        JsonObject first = playList.get(0).getAsJsonObject();
                        if (first.has("urls")) {
                            for (JsonElement e : first.getAsJsonArray("urls")) {
                                urls.add(e.getAsString());
                            }
                        }
                    }
                }
            }
            if (urls.isEmpty()) LOG.e("ysp ott " + key + " no urls, http=" + result.code);
            return store(cacheKey, urls);
        } catch (Throwable th) {
            LOG.e("ysp ott " + key + " failed: " + th.getMessage());
            return store(cacheKey, null);
        }
    }

    // ---------------- bkliveinfo 卫视 ----------------

    static List<String> bkUrls(String key) {
        return bkUrls(key, "fhd");
    }

    /** 返回播放地址列表（已排序），失败返回空表。defn 可传 hd 做降级兜底 */
    static List<String> bkUrls(String key, String defn) {
        synchronized (lockFor("bk:" + key + ":" + defn)) {
            return bkUrlsLocked(key, defn);
        }
    }

    private static List<String> bkUrlsLocked(String key, String defn) {
        String cacheKey = "bk:" + key + ":" + defn;
        List<String> hit = cached(cacheKey);
        if (hit != null) return hit;
        String[] row = YspChannels.BK_BY_KEY.get(key);
        if (row == null) return new ArrayList<>();
        try {
            throttle();
            YspCrypto.BkCKey k = YspCrypto.bkCKey(row[1]);
            String spvcode = YspCrypto.base64(
                    "H(30:1080,60:1080|30:1080,60:1080)".getBytes(UTF8));
            StringBuilder q = new StringBuilder("https://bkliveinfo.ysp.cctv.cn/?");
            param(q, "atime", "120");
            param(q, "livepid", row[2]);
            param(q, "cnlid", row[1]);
            param(q, "appVer", "V8.22.1035.3031");
            param(q, "app_version", "300090");
            param(q, "caplv", "1");
            param(q, "cmd", "2");
            param(q, "defn", defn);
            param(q, "device", "iPhone");
            param(q, "encryptVer", "4.2");
            param(q, "getpreviewinfo", "0");
            param(q, "hevclv", "0");
            param(q, "lang", "zh-Hans_CN");
            param(q, "livequeue", "0");
            param(q, "logintype", "1");
            param(q, "nettype", "1");
            param(q, "newnettype", "1");
            param(q, "newplatform", "4330403");
            param(q, "platform", "4330403");
            param(q, "sdtfrom", "v3021");
            param(q, "spacode", "23");
            param(q, "spaudio", "1");
            param(q, "spdemuxer", "6");
            param(q, "spdrm", "2");
            param(q, "spdynamicrange", "1");
            param(q, "spflv", "1");
            param(q, "spflvaudio", "1");
            param(q, "sphdrfps", "60");
            param(q, "sphttps", "1");
            param(q, "spvcode", spvcode);
            param(q, "spvideo", "4");
            param(q, "stream", "1");
            param(q, "system", "1");
            param(q, "sysver", "ios18.2.1");
            param(q, "uhd_flag", "0");
            param(q, "cKey", k.cKey);
            param(q, "guid", k.guid);
            param(q, "fntick", String.valueOf(k.ts));
            param(q, "flowid",
                    YspCrypto.hexLower(YspCrypto.randomBytes(16)).toUpperCase() + "_4330403");
            param(q, "playbacktime", "0");
            HttpResult result = httpGet(q.toString(), new String[][]{
                    {"User-Agent", "qqlive"},
                    {"Connection", "Keep-Alive"},
                    {"Accept", "application/json"},
            }, 8000);
            List<String> urls = new ArrayList<>();
            if (result.code >= 200 && result.code < 300) {
                String body = result.bodyText();
                int iret = -1;
                Matcher m = Pattern.compile("\"iretcode\"\\s*:\\s*(-?\\d+)").matcher(body);
                if (m.find()) iret = Integer.parseInt(m.group(1));
                if (iret == 0) {
                    Matcher play = Pattern.compile("\"playurl\"\\s*:\\s*\"([^\"]+)\"").matcher(body);
                    if (play.find()) urls.add(play.group(1).replace("\\/", "/"));
                    Matcher any = Pattern.compile("https?://[^\"'\\s,;]+").matcher(body);
                    while (any.find()) {
                        String url = any.group().replace("\\/", "/");
                        if (url.contains(".cctv.") && !urls.contains(url)) urls.add(url);
                    }
                } else {
                    LAST_ERROR.put(key, "bkliveinfo iretcode=" + iret);
                    LOG.e("ysp bk " + key + " iretcode=" + iret);
                }
            } else {
                LAST_ERROR.put(key, "bkliveinfo http=" + result.code);
            }
            if (urls.isEmpty()) {
                if (!LAST_ERROR.containsKey(key)) {
                    LAST_ERROR.put(key, "bkliveinfo no playurl http=" + result.code);
                }
                LOG.e("ysp bk " + key + " no urls, http=" + result.code);
            } else {
                // 照原 APK 排序：hlslive-tx 优先，bktlivecloud 垫底。
                // playurl 本身可能是 bktlivecloud，清单能拉到但分片常死，
                // 不排序就会一直用坏的那条，卫视黑屏。
                java.util.Collections.sort(urls, (a, b) -> {
                    int ra = a.contains("hlslive-tx") ? 0 : a.contains("bktlivecloud") ? 2 : 1;
                    int rb = b.contains("hlslive-tx") ? 0 : b.contains("bktlivecloud") ? 2 : 1;
                    return ra != rb ? ra - rb : a.compareTo(b);
                });
                LAST_ERROR.remove(key);
            }
            return store(cacheKey, urls);
        } catch (Throwable th) {
            LAST_ERROR.put(key, "bkliveinfo " + th);
            LOG.e("ysp bk " + key + " failed: " + th.getMessage());
            return store(cacheKey, null);
        }
    }

    // ---------------- HTTP ----------------

    static final class HttpResult {
        int code;
        byte[] body = new byte[0];
        String finalUrl;
        String contentType;
        // 分片 Range 透传要用的响应头，网关原样转发给播放器
        String contentRange;
        String acceptRanges;
        String etag;
        String lastModified;

        String bodyText() {
            return new String(body, UTF8);
        }
    }

    static HttpResult httpGet(String url, String[][] headers, int readTimeoutMs) throws Exception {
        return httpGet(url, headers, readTimeoutMs, null);
    }

    static HttpResult httpGet(String url, String[][] headers, int readTimeoutMs, String range)
            throws Exception {
        // 手动跟重定向（照原 APK n.g）：HttpURLConnection 自动跟随不跨
        // https<->http 协议，playurl 若 302 到 http CDN 会直接拿到 302 空体，
        // 清单判定失败、卫视黑屏。手动跟最多 6 跳，头和 Range 每跳都带。
        String current = url;
        for (int hop = 0; hop <= 6; hop++) {
            HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(readTimeoutMs);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("Connection", "close");
            for (String[] h : headers) conn.setRequestProperty(h[0], h[1]);
            if (range != null && !range.isEmpty()) conn.setRequestProperty("Range", range);
            HttpResult result = new HttpResult();
            result.code = conn.getResponseCode();
            result.finalUrl = current;
            result.contentType = conn.getContentType();
            result.contentRange = conn.getHeaderField("Content-Range");
            result.acceptRanges = conn.getHeaderField("Accept-Ranges");
            result.etag = conn.getHeaderField("ETag");
            result.lastModified = conn.getHeaderField("Last-Modified");
            String location = conn.getHeaderField("Location");
            InputStream in = result.code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                in.close();
                result.body = out.toByteArray();
            }
            conn.disconnect();
            if (result.code < 300 || result.code >= 400 || location == null || hop == 6) {
                return result;
            }
            current = new URL(new URL(current), location).toString();
        }
        throw new IllegalStateException("too many redirects");
    }

    private static void param(StringBuilder q, String name, String value) throws Exception {
        if (q.charAt(q.length() - 1) != '?') q.append('&');
        q.append(name).append('=').append(URLEncoder.encode(value, "UTF-8"));
    }
}
