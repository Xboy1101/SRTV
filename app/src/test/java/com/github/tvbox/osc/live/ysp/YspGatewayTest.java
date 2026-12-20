package com.github.tvbox.osc.live.ysp;

import org.junit.Test;

import fi.iki.elonen.NanoHTTPD;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class YspGatewayTest {

    @Test
    public void statusForNeverNull() {
        // NanoHTTPD 枚举缺 502/504/308/422 等码，lookup 返回 null，
        // 塞进 Response 会在 send() 抛 Error 崩 App（卫视闪退真机复现）。
        for (int code = 100; code < 600; code++) {
            assertNotNull("code " + code, YspGateway.statusFor(code));
        }
    }

    @Test
    public void statusForKnownCodes() {
        assertEquals(NanoHTTPD.Response.Status.OK, YspGateway.statusFor(200));
        assertEquals(NanoHTTPD.Response.Status.PARTIAL_CONTENT,
                YspGateway.statusFor(206));
        assertEquals(NanoHTTPD.Response.Status.RANGE_NOT_SATISFIABLE,
                YspGateway.statusFor(416));
        assertEquals(NanoHTTPD.Response.Status.NOT_FOUND,
                YspGateway.statusFor(404));
    }

    @Test
    public void statusForUnknownCodesByRange() {
        assertEquals(NanoHTTPD.Response.Status.OK, YspGateway.statusFor(203));
        // 3xx 归 FOUND(302)：REDIRECT 是 301，签名地址过期不能被记死
        assertEquals(NanoHTTPD.Response.Status.FOUND,
                YspGateway.statusFor(302));
        assertEquals(NanoHTTPD.Response.Status.FOUND,
                YspGateway.statusFor(308));
        assertEquals(NanoHTTPD.Response.Status.BAD_REQUEST,
                YspGateway.statusFor(422));
        assertEquals(NanoHTTPD.Response.Status.INTERNAL_ERROR,
                YspGateway.statusFor(502));
        assertEquals(NanoHTTPD.Response.Status.INTERNAL_ERROR,
                YspGateway.statusFor(504));
    }

    @Test
    public void altOriginsFromBackurl() {
        // backurl 备线：路径首段相同、origin 不同的才算备线，
        // 胜出者自己和路径对不上的不算（照 ds 5.2.5 altHosts）
        List<String> urls = Arrays.asList(
                "https://hlslive-tx-cdn.ysp.cctv.cn/2024060903/index.m3u8",
                "https://live-dtocnc-cdn.ysp.cctv.cn/2024060903/index.m3u8",
                "https://hlsliveali-cdn.ysp.cctv.cn/2024060903/index.m3u8",
                "https://other.cctv.cn/9999/index.m3u8");
        List<String> alts = YspGateway.altOrigins(urls, urls.get(0));
        assertEquals(2, alts.size());
        assertTrue(alts.contains("https://live-dtocnc-cdn.ysp.cctv.cn"));
        assertTrue(alts.contains("https://hlsliveali-cdn.ysp.cctv.cn"));
    }

    @Test
    public void segmentCandidatesDedupAndRetryOnce() {
        String target = "https://a.cdn.example.com/live/seg1.ts";
        // 没备线：原地址 + 一次重试，不再填满 6 次白等
        List<String> none = YspGateway.segmentCandidates(target, null);
        assertEquals(2, none.size());
        assertEquals(target, none.get(0));
        assertEquals(target, none.get(1));
        // 有备线：去重后逐个换 origin，最多 6 个
        List<String> alts = YspGateway.segmentCandidates(target, Arrays.asList(
                "https://b.cdn.example.com",
                "https://b.cdn.example.com",
                "https://a.cdn.example.com"));
        assertEquals(2, alts.size());
        assertEquals("https://b.cdn.example.com/live/seg1.ts", alts.get(1));
    }

    @Test
    public void rangeIsNotFullRequest() {
        assertTrue(YspGateway.isFullRequest(null));
        assertTrue(YspGateway.isFullRequest(""));
        assertTrue(YspGateway.isFullRequest("  "));
        assertFalse(YspGateway.isFullRequest("bytes=0-"));
        assertFalse(YspGateway.isFullRequest("bytes=0-999"));
        assertFalse(YspGateway.isFullRequest("bytes=1000-"));
    }

    @Test
    public void publicUrlAllowedBlocksPrivate() {
        assertTrue(YspLive.publicUrlAllowed("https://hlslive-tx-cdn.ysp.cctv.cn/a.ts"));
        assertTrue(YspLive.publicUrlAllowed("http://1.2.3.4/a.ts"));
        assertFalse(YspLive.publicUrlAllowed("http://127.0.0.1:8767/diag"));
        assertFalse(YspLive.publicUrlAllowed("http://10.10.10.160/a.ts"));
        assertFalse(YspLive.publicUrlAllowed("http://192.168.1.1/a.ts"));
        assertFalse(YspLive.publicUrlAllowed("http://172.16.0.1/a.ts"));
        assertFalse(YspLive.publicUrlAllowed("http://localhost/a.ts"));
        assertFalse(YspLive.publicUrlAllowed("file:///etc/passwd"));
    }

    @Test
    public void validBkUrlDomains() {
        assertTrue(YspLive.validBkUrl("https://live.cctv.cn/a.m3u8"));
        assertTrue(YspLive.validBkUrl("https://x.citvc.com/a.m3u8"));
        assertTrue(YspLive.validBkUrl("https://x.cntv.cn/a.m3u8"));
        assertFalse(YspLive.validBkUrl("https://evil.example.com/a.m3u8"));
        assertFalse(YspLive.validBkUrl("ftp://live.cctv.cn/a.m3u8"));
    }
}
