package com.github.tvbox.osc.live.ysp;

import com.github.tvbox.osc.live.LiveSourceParser;
import com.github.tvbox.osc.util.LOG;

import java.io.ByteArrayInputStream;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
 *   <li>{@code /seg?u=<base64url>} 分片代理，只放行 cctv 域名，防被当开放代理。</li>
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

    /** 央视：302 到带签名地址，播放器直连 CDN 拉列表和分片 */
    private Response ottRedirect(String key) {
        List<String> urls = YspLive.ottUrls(key);
        if (urls.isEmpty()) return text(502, "no stream: " + key);
        Response response = newFixedLengthResponse(Response.Status.REDIRECT,
                "text/plain", "");
        response.addHeader("Location", urls.get(0));
        return response;
    }

    /** 卫视：带头拉播放列表，分片改写成网关代理地址 */
    private Response bkPlaylist(String key) throws Exception {
        if (!YspChannels.BK_BY_KEY.containsKey(key)) return text(404, "no channel: " + key);
        for (int attempt = 0; attempt < 2; attempt++) {
            List<String> urls = YspLive.bkUrls(key);
            for (String url : urls) {
                YspLive.HttpResult result = YspLive.httpGet(url, STREAM_HEADERS, 9000);
                String body = result.bodyText();
                if (result.code == 200 && body.contains("#EXTM3U")) {
                    String rewritten = rewritePlaylist(body, result.finalUrl);
                    Response response = newFixedLengthResponse(Response.Status.OK,
                            "application/vnd.apple.mpegurl", rewritten);
                    response.addHeader("Cache-Control", "no-cache");
                    return response;
                }
            }
            // 地址过期或被拒：清缓存重新取一次流再试
            YspLive.invalidate("bk:" + key);
        }
        return text(502, "no playlist: " + key);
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

    /** 分片代理：带 qqlive UA + Referer 拉，只放行 cctv 相关域名 */
    private Response segment(String target, String range) throws Exception {
        String host = new URL(target).getHost();
        if (host == null || !(host.contains(".cctv.") || host.endsWith(".cctv.cn")
                || host.endsWith(".cctv.com"))) {
            return text(403, "host not allowed");
        }
        YspLive.HttpResult result = YspLive.httpGet(target, STREAM_HEADERS, 15000, range);
        String type = result.contentType == null ? "video/mp2t" : result.contentType;
        byte[] body = result.body == null ? new byte[0] : result.body;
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
