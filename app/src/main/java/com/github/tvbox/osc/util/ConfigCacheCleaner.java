package com.github.tvbox.osc.util;

import com.github.tvbox.osc.base.App;
import com.orhanobut.hawk.Hawk;

import java.io.File;

/**
 * 配置保存后清空所有缓存，保证「改完立刻按新配置重新拉取」。
 *
 * <p>涉及两类缓存：
 * <ul>
 *     <li>点播配置缓存：文件名为 MD5(配置地址)，32 位十六进制，直接放在 files 目录下；</li>
 *     <li>直播源缓存：live_config_&lt;MD5&gt;.txt。</li>
 * </ul>
 * 另外要把「配置源当天只拉一次」的日期标记清掉，否则重启后仍会走缓存。
 */
public final class ConfigCacheCleaner {

    private ConfigCacheCleaner() {
    }

    public static void clearAll() {
        try {
            File dir = App.getInstance().getFilesDir();
            File[] files = dir == null ? null : dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (!f.isFile()) continue;
                    String name = f.getName();
                    boolean isLiveCache = name.startsWith("live_config_") && name.endsWith(".txt");
                    boolean isConfigCache = name.matches("[0-9a-fA-F]{32}");
                    if (isLiveCache || isConfigCache) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            }
            Hawk.delete(HawkConfig.CONFIG_FETCH_DAY);
            LOG.i("Config caches cleared");
        } catch (Throwable th) {
            LOG.e("clearAll caches failed: " + th.getMessage());
        }
    }
}
