package com.github.tvbox.osc.util;

import com.github.tvbox.osc.base.App;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.InputStream;
import java.util.Random;

/**
 * 随机 UA 表（assets/ua.db：int 条数 + 条数个 int 偏移 + 逐条 writeUTF）。
 * 首次调用时整表读入内存，之后纯内存随机取：海报列表滚动时每张图都要一个 UA，
 * 不能每次都开 asset 读盘（旧实现还不关流，靠 GC 回收 FD）。
 */
public class UA {

    private static final String FALLBACK = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/91.0.4472.114 Safari/537.36";
    private static final Random RANDOM = new Random();

    /** 整表字节；null = 未加载，长度 0 = 加载失败（走 FALLBACK，不再重试读盘） */
    private static volatile byte[] table;
    private static volatile int count;

    public static String random() {
        byte[] data = table;
        if (data == null) {
            synchronized (UA.class) {
                data = table;
                if (data == null) {
                    data = load();
                    table = data;
                }
            }
        }
        if (data.length == 0 || count <= 0) return FALLBACK;
        try {
            int index = RANDOM.nextInt(count);
            DataInputStream dis = new DataInputStream(new ByteArrayInputStream(data));
            dis.skipBytes(4 + index * 4);
            int offset = dis.readInt();
            dis.skipBytes((count - 1 - index) * 4 + offset);
            return dis.readUTF();
        } catch (Exception e) {
            return FALLBACK;
        }
    }

    private static byte[] load() {
        try (InputStream fis = App.getInstance().getAssets().open("ua.db")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            byte[] data = out.toByteArray();
            count = new DataInputStream(new ByteArrayInputStream(data)).readInt();
            return data;
        } catch (Exception e) {
            e.printStackTrace();
            count = 0;
            return new byte[0];
        }
    }
}
