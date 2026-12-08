package com.github.tvbox.osc.server;

import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.HawkConfig;
import com.orhanobut.hawk.Hawk;

import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

/**
 * 手机网页「配置地址 / 直播 / EPG / 代理」推送的落地处理。
 *
 * <p>服务端收到 {@code POST /action} 后只是把值 post 到 EventBus（{@code RefreshEvent}）。
 * 旧实现里只有 {@link com.github.tvbox.osc.ui.dialog.ApiDialog} 声明了 {@code @Subscribe}，
 * 而且从来没有 {@code EventBus.register(this)}，所以推送事件无人接收、被静默丢弃——
 * 表现就是「手机页面上点了保存，App 里什么都没变」。
 *
 * <p>这里在 App 启动时全局注册一份：配置页关着也能收到，写入本地后延迟重启生效。
 */
public class ApiPushReceiver {

    private static final long RESTART_DELAY_MS = 1500L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean restartScheduled = false;

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onRefresh(RefreshEvent event) {
        if (event == null || !(event.obj instanceof String)) {
            return;
        }
        String url = ((String) event.obj).trim();
        switch (event.type) {
            case RefreshEvent.TYPE_API_URL_CHANGE:
                // 留空 = 回退内置默认配置
                if (url.isEmpty()) {
                    Hawk.delete(HawkConfig.API_URL);
                } else {
                    Hawk.put(HawkConfig.API_URL, url);
                }
                break;
            case RefreshEvent.TYPE_LIVE_URL_CHANGE:
                Hawk.put(HawkConfig.LIVE_URL, url);
                break;
            case RefreshEvent.TYPE_EPG_URL_CHANGE:
                Hawk.put(HawkConfig.EPG_URL, url);
                break;
            case RefreshEvent.TYPE_PROXYS_CHANGE:
                Hawk.put(HawkConfig.PROXY_SERVER, url);
                break;
            default:
                return;
        }
        // 关键：清掉配置/直播缓存。
        // 推送的地址常常和上次相同（就是想刷一次最新列表），LiveRepository 会命中
        // live_config_<md5>.txt 缓存直接返回旧列表，表现成「推了但没变」。
        com.github.tvbox.osc.util.ConfigCacheCleaner.clearAll();

        try {
            Toast.makeText(App.getInstance(), "已收到手机推送，正在应用…", Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
        scheduleRestart();
    }

    /** 连续推送多个字段时只重启一次，避免重启把后续推送打断 */
    private static void scheduleRestart() {
        if (restartScheduled) {
            return;
        }
        restartScheduled = true;
        MAIN.postDelayed(() -> {
            restartScheduled = false;
            DefaultConfig.restartApp();
        }, RESTART_DELAY_MS);
    }
}
