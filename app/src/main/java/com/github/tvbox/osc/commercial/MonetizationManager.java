package com.github.tvbox.osc.commercial;

import android.app.Activity;
import android.content.Context;
import android.view.ViewGroup;

import java.util.Map;

/**
 * 商业化层空实现（本分支已整体移除广告位、匿名统计与远程商业配置）。
 *
 * <p>上游在 {@code commercial/} 包里实现了一套自研的远程配置下发、广告位渲染与匿名统计上报，
 * 统计默认开启，并会向自建服务端上报设备标识与播放事件。本分支把这些能力全部移除，
 * 只保留这个同名空壳类，让原有的调用点（播放埋点、页面埋点、广告位挂载）继续编译通过、
 * 但**不产生任何网络请求、不采集任何数据、不渲染任何广告**。
 *
 * <p>因此：
 * <ul>
 *   <li>{@link #analyticsAllowed()} 恒为 false；</li>
 *   <li>{@link #getConfig()} 恒返回 {@link CommercialConfig#disabled()}；</li>
 *   <li>所有 {@code track*} / {@code showAd} / {@code refreshIfNeeded} 都是空方法。</li>
 * </ul>
 *
 * <p>后续若要做自己的运营能力，请在此重新实现，并同步更新关于页与隐私说明。
 */
public class MonetizationManager {

    private static final MonetizationManager INSTANCE = new MonetizationManager();

    private MonetizationManager() {
    }

    public static MonetizationManager get() {
        return INSTANCE;
    }

    /** 本分支不采集任何统计数据，恒为 false。 */
    public static boolean analyticsAllowed() {
        return false;
    }

    public void setAnalyticsConsent(boolean granted) {
        // 无统计通道，无需记录
    }

    public void init(Context context) {
    }

    public void refreshIfNeeded(Context context, boolean force) {
    }

    public CommercialConfig getConfig() {
        return CommercialConfig.disabled();
    }

    public String getDeviceId() {
        return "";
    }

    public void showAd(Activity activity, ViewGroup parent, AdPlacement placement) {
    }

    public void trackPlayStart(String scene) {
    }

    public void trackPlaySuccess(String scene) {
    }

    public void trackPlayFail(String scene) {
    }

    public void trackScreen(String screenName) {
    }

    public void trackAdRequest(AdPlacement placement) {
    }

    public void trackAdShow(AdPlacement placement) {
    }

    public void trackAdClick(AdPlacement placement) {
    }

    public void track(String eventName, Map<String, String> params) {
    }

    public void flushAnalytics() {
    }
}
