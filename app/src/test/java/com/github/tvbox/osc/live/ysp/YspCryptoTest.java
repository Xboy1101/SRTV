package com.github.tvbox.osc.live.ysp;

import org.junit.Test;

import java.nio.charset.Charset;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class YspCryptoTest {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    @Test
    public void teaRoundtrip() {
        byte[] key = YspCrypto.hex("59b2f7cf725ef43c34fdd7c123411ed3");
        String[] samples = {"", "a", "hello yangshipin", "央视频 cKey 测试 1234567890"};
        for (String sample : samples) {
            byte[] msg = sample.getBytes(UTF8);
            byte[] dec = YspCrypto.qqTeaDecrypt(YspCrypto.qqTeaEncrypt(msg, key), key);
            assertEquals(sample, new String(dec, UTF8));
        }
    }

    @Test
    public void base64Roundtrip() {
        byte[] data = YspCrypto.randomBytes(100);
        byte[] dec = YspCrypto.base64Decode(YspCrypto.base64(data));
        assertEquals(data.length, dec.length);
        for (int i = 0; i < data.length; i++) assertEquals(data[i], dec[i]);
    }

    @Test
    public void bkCKeyShape() {
        YspCrypto.BkCKey k = YspCrypto.bkCKey("2024052703");
        assertTrue(k.cKey.startsWith("--01"));
        assertEquals(32, k.guid.length());
        assertTrue(k.ts > 0);
    }

    @Test
    public void ottCKeyShape() throws Exception {
        // 模板能解开并重打包（OTTCN 链路已用 Python 复现脚本实测拿到签名 m3u8）
        YspCrypto.OttCKey k = YspCrypto.ottCKey(1755328503L);
        assertTrue(k.cKey.startsWith("--01"));
        assertTrue(k.tsMs == k.ts * 1000);
    }

    @Test
    public void channelTables() {
        assertEquals(56, YspChannels.BK.length);
        assertEquals(18, YspChannels.OTT.length);
        assertTrue(YspChannels.BK_BY_KEY.containsKey("bjws"));
        assertTrue(YspChannels.OTT_BY_KEY.containsKey("cctv5p"));
    }
}
