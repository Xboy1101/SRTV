package com.github.tvbox.osc.live.ysp;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;

/**
 * 央视频 cKey 生成（bkliveinfo 卫视链路 + OTTCN 央视链路共用）。
 *
 * <p>算法逆向自 ds.xinghe.tv 4.8.6，Python 复现脚本验证过 OTTCN 链路可拿到
 * 带签名 m3u8；本类是逐行翻译：QQ TEA 变体（16 轮、CBC 式链式异或）+
 * 131 哈希校验 + 循环异或 + 自定义 Base64（+→_、/→-、去填充），前缀 --01。
 * 纯 Java 无 Android 依赖，可单测。
 */
final class YspCrypto {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final byte[] KEY_A = hex("59b2f7cf725ef43c34fdd7c123411ed3"); // bk outer
    private static final byte[] KEY_B = hex("110dbec10c23e7d2e56a1cad6914ef1b"); // bk guard inner
    private static final byte[] KEY_OTTCN = hex("81c73e8fb867c65f0f68d61d8b6fda8c");
    private static final byte[] XOR_C = hex("842eed08f066e6ea48b4caa991ed6ff3");
    private static final byte[] XOR_D = hex("b3c953a06913ad4d");

    private YspCrypto() {
    }

    // ---------------- 基础件 ----------------

    static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    static String hexLower(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format("%02x", b & 0xff));
        return sb.toString();
    }

    static byte[] randomBytes(int n) {
        byte[] out = new byte[n];
        RANDOM.nextBytes(out);
        return out;
    }

    static byte[] xor(byte[] data, byte[] key) {
        byte[] out = new byte[data.length];
        for (int i = 0; i < data.length; i++) out[i] = (byte) (data[i] ^ key[i % key.length]);
        return out;
    }

    static int cksum(byte[] data) {
        int h = 0;
        for (byte b : data) h = (h * 131 + (b & 0xff)) & 0x7fffffff;
        return h;
    }

    private static void putBe16(ByteArrayOutputStream out, int v) {
        out.write((v >>> 8) & 0xff);
        out.write(v & 0xff);
    }

    private static void putBe32(ByteArrayOutputStream out, long v) {
        out.write((int) (v >>> 24) & 0xff);
        out.write((int) (v >>> 16) & 0xff);
        out.write((int) (v >>> 8) & 0xff);
        out.write((int) v & 0xff);
    }

    private static byte[] be32(long v) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(4);
        putBe32(out, v);
        return out.toByteArray();
    }

    /** 长度前缀字符串：be16(len) + bytes */
    private static void putLp(ByteArrayOutputStream out, byte[] data) {
        putBe16(out, data.length);
        out.write(data, 0, data.length);
    }

    private static void putLp(ByteArrayOutputStream out, String s) {
        putLp(out, s.getBytes(UTF8));
    }

    private static int getBe16(byte[] data, int off) {
        return ((data[off] & 0xff) << 8) | (data[off + 1] & 0xff);
    }

    private static long getBe32(byte[] data, int off) {
        return ((long) (data[off] & 0xff) << 24) | ((data[off + 1] & 0xff) << 16)
                | ((data[off + 2] & 0xff) << 8) | (data[off + 3] & 0xff);
    }

    // ---------------- Base64（自带实现，minSdk 23 没有 java.util.Base64） ----------------

    private static final char[] B64 =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    static String base64(byte[] data) {
        StringBuilder sb = new StringBuilder((data.length + 2) / 3 * 4);
        for (int i = 0; i < data.length; i += 3) {
            int b0 = data[i] & 0xff;
            int b1 = i + 1 < data.length ? data[i + 1] & 0xff : 0;
            int b2 = i + 2 < data.length ? data[i + 2] & 0xff : 0;
            sb.append(B64[b0 >>> 2]);
            sb.append(B64[((b0 & 3) << 4) | (b1 >>> 4)]);
            sb.append(i + 1 < data.length ? B64[((b1 & 15) << 2) | (b2 >>> 6)] : '=');
            sb.append(i + 2 < data.length ? B64[b2 & 63] : '=');
        }
        return sb.toString();
    }

    static byte[] base64Decode(String s) {
        String clean = s.replaceAll("[^A-Za-z0-9+/]", "");
        ByteArrayOutputStream out = new ByteArrayOutputStream(clean.length() * 3 / 4);
        int buffer = 0;
        int bits = 0;
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            int v;
            if (c >= 'A' && c <= 'Z') v = c - 'A';
            else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
            else if (c >= '0' && c <= '9') v = c - '0' + 52;
            else if (c == '+') v = 62;
            else v = 63;
            buffer = (buffer << 6) | v;
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buffer >>> bits) & 0xff);
            }
        }
        return out.toByteArray();
    }

    /** cKey 外层编码：--01 + Base64 后 +→_、/→-、去填充 */
    private static String encodeCKey(byte[] encWithCksum) {
        return "--01" + base64(xor(encWithCksum, XOR_C))
                .replace('+', '_').replace('/', '-').replace("=", "");
    }

    // ---------------- QQ TEA 变体 ----------------

    private static int[] teaKey(byte[] key) {
        int[] k = new int[4];
        for (int i = 0; i < 4; i++) k[i] = (int) getBe32(key, i * 4);
        return k;
    }

    private static int[] teaEncBlock(int v0, int v1, int[] k) {
        int s = 0;
        for (int i = 0; i < 16; i++) {
            s += 0x9e3779b9;
            v0 += (((v1 << 4) + k[0]) ^ (v1 + s) ^ ((v1 >>> 5) + k[1]));
            v1 += (((v0 << 4) + k[2]) ^ (v0 + s) ^ ((v0 >>> 5) + k[3]));
        }
        return new int[]{v0, v1};
    }

    private static int[] teaDecBlock(int v0, int v1, int[] k) {
        int s = 0xe3779b90;
        for (int i = 0; i < 16; i++) {
            v1 -= (((v0 << 4) + k[2]) ^ (v0 + s) ^ ((v0 >>> 5) + k[3]));
            v0 -= (((v1 << 4) + k[0]) ^ (v1 + s) ^ ((v1 >>> 5) + k[1]));
            s += 1640531527;
        }
        return new int[]{v0, v1};
    }

    static byte[] qqTeaEncrypt(byte[] data, byte[] key) {
        int pad = (8 - ((data.length + 10) % 8)) % 8;
        byte[] head = randomBytes(pad + 3);
        head[0] = (byte) ((head[0] & 248) | pad);
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        plain.write(head, 0, head.length);
        plain.write(data, 0, data.length);
        plain.write(new byte[7], 0, 7);
        byte[] p = plain.toByteArray();
        int[] k = teaKey(key);
        ByteArrayOutputStream out = new ByteArrayOutputStream(p.length);
        byte[] prevCipher = new byte[8];
        byte[] prevM = new byte[8];
        for (int i = 0; i < p.length; i += 8) {
            byte[] m = new byte[8];
            for (int j = 0; j < 8; j++) m[j] = (byte) (p[i + j] ^ prevCipher[j]);
            int[] v = teaEncBlock((int) getBe32(m, 0), (int) getBe32(m, 4), k);
            byte[] c = new byte[8];
            byte[] enc = new byte[8];
            System.arraycopy(be32(v[0]), 0, enc, 0, 4);
            System.arraycopy(be32(v[1]), 0, enc, 4, 4);
            for (int j = 0; j < 8; j++) c[j] = (byte) (enc[j] ^ prevM[j]);
            out.write(c, 0, 8);
            prevCipher = c;
            prevM = m;
        }
        return out.toByteArray();
    }

    static byte[] qqTeaDecrypt(byte[] cipher, byte[] key) {
        int[] k = teaKey(key);
        ByteArrayOutputStream out = new ByteArrayOutputStream(cipher.length);
        byte[] prevCipher = new byte[8];
        byte[] prevM = new byte[8];
        for (int i = 0; i < cipher.length; i += 8) {
            byte[] c = new byte[8];
            System.arraycopy(cipher, i, c, 0, 8);
            byte[] x = new byte[8];
            for (int j = 0; j < 8; j++) x[j] = (byte) (c[j] ^ prevM[j]);
            int[] v = teaDecBlock((int) getBe32(x, 0), (int) getBe32(x, 4), k);
            byte[] m = new byte[8];
            System.arraycopy(be32(v[0]), 0, m, 0, 4);
            System.arraycopy(be32(v[1]), 0, m, 4, 4);
            for (int j = 0; j < 8; j++) out.write(m[j] ^ prevCipher[j]);
            prevCipher = c;
            prevM = m;
        }
        byte[] plain = out.toByteArray();
        int pad = plain[0] & 7;
        byte[] result = new byte[plain.length - (pad + 3) - 7];
        System.arraycopy(plain, pad + 3, result, 0, result.length);
        return result;
    }

    // ---------------- bkliveinfo（卫视，platform=4330403，cKey v4.2） ----------------

    static final class BkCKey {
        String cKey;
        String guid;
        long ts;
    }

    static BkCKey bkCKey(String cnlid) {
        long ts = System.currentTimeMillis() / 1000;
        String guid = hexLower(randomBytes(16));

        ByteArrayOutputStream inner = new ByteArrayOutputStream();
        putBe32(inner, ts);
        putLp(inner, guid.substring(guid.length() - 5));
        putLp(inner, "");
        putLp(inner, "");
        putLp(inner, "-1");
        byte[] innerBytes = inner.toByteArray();
        ByteArrayOutputStream innerPkt = new ByteArrayOutputStream();
        putBe16(innerPkt, innerBytes.length);
        innerPkt.write(innerBytes, 0, innerBytes.length);
        byte[] innerPktBytes = innerPkt.toByteArray();
        ByteArrayOutputStream guardEnc = new ByteArrayOutputStream();
        byte[] guardCipher = qqTeaEncrypt(innerPktBytes, KEY_B);
        guardEnc.write(guardCipher, 0, guardCipher.length);
        byte[] guardChk = be32(cksum(innerPktBytes));
        guardEnc.write(guardChk, 0, 4);
        String guard = hexLower(xor(guardEnc.toByteArray(), XOR_D)).toUpperCase();

        ByteArrayOutputStream body = new ByteArrayOutputStream();
        byte[] prefix = hex("0000004200000004000004d2");
        body.write(prefix, 0, prefix.length);
        putBe32(body, 4330403);
        putBe32(body, 0);
        putBe32(body, ts);
        putLp(body, "dcgh");
        putLp(body, "_zj1A5Gh6QYcxWjIUGos2w==");
        putLp(body, "V8.22.1035.3031");
        putLp(body, cnlid);
        putLp(body, guid);
        putBe32(body, 1);
        putBe32(body, 1);
        putLp(body, "2622783A");
        putLp(body, "nil");
        putLp(body, "57eab0c4-2c58-44c6-8ae9-dd2757525dc5");
        putLp(body, "nil");
        putLp(body, "v0.1.000");
        putLp(body, "com.cctv.yangshipin.app.iphone");
        putLp(body, "4330403");
        putLp(body, "ex_json_bus");
        putLp(body, "ex_json_vs");
        putLp(body, guard);
        byte[] bodyBytes = body.toByteArray();

        ByteArrayOutputStream pkt = new ByteArrayOutputStream();
        putBe16(pkt, bodyBytes.length);
        pkt.write(bodyBytes, 0, bodyBytes.length);
        byte[] pktBytes = pkt.toByteArray();
        byte[] chk = be32(cksum(pktBytes));
        System.arraycopy(chk, 0, pktBytes, 18, 4);

        ByteArrayOutputStream enc = new ByteArrayOutputStream();
        byte[] cipher = qqTeaEncrypt(pktBytes, KEY_A);
        enc.write(cipher, 0, cipher.length);
        byte[] pktChk = be32(cksum(pktBytes));
        enc.write(pktChk, 0, 4);

        BkCKey result = new BkCKey();
        result.cKey = encodeCKey(enc.toByteArray());
        result.guid = guid;
        result.ts = ts;
        return result;
    }

    // ---------------- OTTCN（央视，platform=4010603，模板重打包） ----------------

    private static final String TEMPLATE_B64URL =
            "XWAzdCx7PJ_ed-XTFM1eRa9kEP6Gmdm30xHM11xY4BxTBhfWpO-VrMX1K5DGsxg7crYUsiR7tMKGWx0Em3NHzQVEJKch0PJVjw9OwUuiec60zanawzFt2UBKOpAT5dPMX3yJ_EiOsAfTG58R6refdJDMIIHUDaiRONgQXV71YZgJd1KOcHLT1fBrCMDzwvKvWx7Bn-ttS-Q2cossvDU5nV_ZfZ9B-_isDmvt7V0DnRwxKmYCxIt2B-sSaiARNFH9VbvJV1rw0UWyKSba3agb0CCt6mc0mtM13fHrhkcTmueQ2a-vgt_FOdYMJOfAINHvNezZqZ8QCcXgjck4yZ_IG0_6Wanmb2Bwi8Bsia3xFG7an0NeQAwyMja7mdxa946Qi250rYazqlJTMQbZy53Gp1VUl2m_alvc1YdHMJRKZWwL67HeD0BdFvyI6TV5grYB5LdUSQfa_Q7VKNYEa6zWv9gNio9qnzNi6YDGUCOieyFygVj_4mLSJa-e7PkqguPU1qLZq-muQ7y5jAnzp3dYGL4CgHkbgb9BsjFid8-avL6LFDf1-iTgDgq-0YyHwNlvkV_njjXlXxqYTA40OlDIlqcwf-H39hXQs34CiKmcbJQfAc9z_olqCG9NoryqbW9Tz0XgjJydvc5eY0IdVsLkZQ5feJIZ--8XYjId6kMqYkPDCxz77RVtRDStNrNZFuNDdrsCJ9Zb3oOGLH3eocezqTYuQldxzhhccjlq0vfUjPhBZ_T2JfnusWrRRd4";

    /** 模板解析结果：6 个 int（最后一个是时间戳占位）、STR1 6 段、int 向量、STR2 19 段 */
    private static final class Template {
        long[] ints;
        List<byte[]> str1;
        int vectorMarker;
        long[] vector;
        List<byte[]> str2;
    }

    private static volatile Template template;

    private static Template template() {
        Template t = template;
        if (t != null) return t;
        synchronized (YspCrypto.class) {
            if (template != null) return template;
            byte[] raw = base64Decode(TEMPLATE_B64URL.replace('_', '+').replace('-', '/'));
            byte[] plainHead = xor(raw, XOR_C);
            byte[] cipher = new byte[plainHead.length - 4];
            System.arraycopy(plainHead, 0, cipher, 0, cipher.length);
            byte[] body = qqTeaDecrypt(cipher, KEY_OTTCN);
            t = new Template();
            int off = 2;
            t.ints = new long[6];
            for (int i = 0; i < 6; i++) {
                t.ints[i] = getBe32(body, off);
                off += 4;
            }
            t.str1 = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                int len = getBe16(body, off);
                off += 2;
                byte[] s = new byte[len];
                System.arraycopy(body, off, s, 0, len);
                off += len;
                t.str1.add(s);
            }
            t.vectorMarker = getBe16(body, off);
            off += 2;
            t.vector = new long[3];
            for (int i = 0; i < 3; i++) {
                t.vector[i] = getBe32(body, off);
                off += 4;
            }
            t.str2 = new ArrayList<>();
            while (off < body.length) {
                int len = getBe16(body, off);
                off += 2;
                byte[] s = new byte[len];
                System.arraycopy(body, off, s, 0, len);
                off += len;
                t.str2.add(s);
            }
            template = t;
            return t;
        }
    }

    private static int aFunc(int i) {
        int i8 = i & 255;
        int x = ((i & 8) << 1) | (((i8 << 5) & 64) | (i8 << 7) | ((i & 4) << 3));
        x = x + ((i8 >>> 1) & 8) + ((i8 >>> 3) & 4) + ((i8 >>> 5) & 2);
        return (x ^ ((i8 >>> 7) + 26)) & 255;
    }

    static final class OttCKey {
        String cKey;
        long ts;
        long tsMs;
    }

    static OttCKey ottCKey(long cnlid) throws Exception {
        Template t = template();
        long ts = System.currentTimeMillis() / 1000;
        long tsMs = ts * 1000;
        byte[] digest = MessageDigest.getInstance("MD5")
                .digest((ts + "," + cnlid + ",0").getBytes(UTF8));
        byte[] k4 = randomBytes(16);
        byte[] k5 = randomBytes(16);
        byte[] k6 = randomBytes(12);
        byte[] b7 = new byte[]{digest[0], digest[4], digest[8], digest[15], 0, 0, 0, 0,
                k4[1], k4[5], k4[9], k4[14], 72, 71, 70, 69};
        int i33 = ((digest[5] & 255) << 8) | (k4[7] & 255);
        byte[] b9 = new byte[16];
        for (int i = 0; i < 16; i++) b9[i] = (byte) ((k5[i] ^ k6[i % 12]) ^ b7[i]);
        int[] iarr = new int[32];
        for (int i = 0; i < 15; i++) {
            int v = ((((b9[i] & 255) << 4) & 240) | ((b9[i] & 255) >>> 4)) ^ (b9[i + 1] & 255);
            v &= 255;
            iarr[i * 2] = v;
            iarr[i * 2 + 1] = aFunc(v);
        }
        int v = (~((((b9[15] & 255) >>> 4) | (((b9[15] & 255) << 4) & 240)) ^ iarr[1])) & 255;
        iarr[30] = v;
        iarr[31] = aFunc(v);
        byte[] b10 = new byte[16];
        b10[0] = (byte) (~iarr[1]);
        for (int i = 1; i < 16; i++) b10[i] = (byte) iarr[i * 2 + 1];
        ByteArrayOutputStream guard = new ByteArrayOutputStream();
        guard.write('L');
        guard.write('K');
        guard.write(0x85);
        guard.write(1);
        putBe16(guard, i33);
        putBe32(guard, RANDOM.nextInt(1000000));
        guard.write(b10, 0, b10.length);

        String nonce = tsMs + hexLower(randomBytes(8));
        String rand8 = hexLower(randomBytes(8));

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        putBe16(out, 0);
        for (int i = 0; i < 5; i++) putBe32(out, t.ints[i]);
        putBe32(out, ts);
        for (byte[] s : t.str1) putLp(out, s);
        putBe16(out, t.vectorMarker);
        for (long value : t.vector) putBe32(out, value);
        // STR2 前 16 段照抄模板（第 16 段 string_arg_a16 原 APK 重打包时写 "0"），
        // 最后 3 段换成本次的 guard / nonce / rand8
        for (int i = 0; i < t.str2.size() - 3; i++) {
            if (i == 15) putLp(out, "0");
            else putLp(out, t.str2.get(i));
        }
        putLp(out, guard.toByteArray());
        putLp(out, nonce);
        putLp(out, rand8);
        byte[] pkt = out.toByteArray();
        int len = pkt.length - 2;
        pkt[0] = (byte) (len >>> 8);
        pkt[1] = (byte) len;

        ByteArrayOutputStream enc = new ByteArrayOutputStream();
        byte[] cipher = qqTeaEncrypt(pkt, KEY_OTTCN);
        enc.write(cipher, 0, cipher.length);
        byte[] chk = be32(cksum(pkt));
        enc.write(chk, 0, 4);

        OttCKey result = new OttCKey();
        result.cKey = encodeCKey(enc.toByteArray());
        result.ts = ts;
        result.tsMs = tsMs;
        return result;
    }
}
