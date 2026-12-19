package com.github.tvbox.osc.live.ysp;

import org.junit.Test;

import fi.iki.elonen.NanoHTTPD;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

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
}
