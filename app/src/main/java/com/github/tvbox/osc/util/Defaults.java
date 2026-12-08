package com.github.tvbox.osc.util;

import android.text.TextUtils;

/**
 * 出厂默认地址：用户没填（或清空）时生效，填了就以用户填的为准。
 *
 * <p><b>当前三个默认值全部为空</b>——App 出厂不带任何内容源，装好后需要用户在
 * 「关于 → 配置地址」里自己填点播配置 / 直播源 / EPG。首次启动会弹提示，
 * 点「去配置」直接打开配置弹窗（见 HomeActivity.showNoConfigGuide）。
 *
 * <p>要恢复出厂的预置地址，把下面三个常量改成对应 URL 即可；调用方
 * （{@code ApiConfig.loadConfig}、{@code LiveRepository.buildGroups}）都已
 * 按「空值 = 没有默认」处理，不需要改别处。
 *
 * <p>注意：不要把这些值写进 {@code R.string.app_source}——那个字符串被
 * {@code ApiConfig.isEmbeddedDefaultApi()} 用来判断“是否加载内置空配置”，
 * 一旦相等就会走内置的 0 站点配置，导致配置根本不去网络拉取。
 */
public final class Defaults {

    /** 数据源（点播配置）：空 = 出厂不预置 */
    public static final String CONFIG = "";

    /** 直播源：空 = 出厂不预置 */
    public static final String LIVE = "";

    /** 直播 EPG：空 = 出厂不预置 */
    public static final String EPG = "";

    private Defaults() {
    }

    /** 空值回落到默认值 */
    public static String or(String value, String fallback) {
        return TextUtils.isEmpty(value) ? fallback : value;
    }
}
