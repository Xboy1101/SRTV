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
        assertEquals(NanoHTTPD.Response.Status.REDIRECT,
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
    public void validBkUrlDomains() {
        assertTrue(YspLive.validBkUrl("https://live.cctv.cn/a.m3u8"));
        assertTrue(YspLive.validBkUrl("https://x.citvc.com/a.m3u8"));
        assertTrue(YspLive.validBkUrl("https://x.cntv.cn/a.m3u8"));
        assertFalse(YspLive.validBkUrl("https://evil.example.com/a.m3u8"));
        assertFalse(YspLive.validBkUrl("ftp://live.cctv.cn/a.m3u8"));
    }
}
