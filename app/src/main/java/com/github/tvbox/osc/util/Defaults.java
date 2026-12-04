package com.github.tvbox.osc.util;

import android.text.TextUtils;

/**
 * 出厂默认地址：用户没填（或清空）时生效，填了就以用户填的为准。
 *
 * <p>注意：不要把这些值写进 {@code R.string.app_source}——那个字符串被
 * {@code ApiConfig.isEmbeddedDefaultApi()} 用来判断“是否加载内置空配置”，
 * 一旦相等就会走内置的 0 站点配置，导致配置根本不去网络拉取。
 */
public final class Defaults {

    /** 数据源（点播配置） */
    public static final String CONFIG = "http://8.137.59.94/jiekou/merged.json";

    /** 直播源 */
    public static final String LIVE = "http://8.137.59.94:15566/mmtv/interface.m3u?profile=65";

    /** 直播 EPG */
    public static final String EPG = "http://8.137.59.94:15566/mmtv/playback.xml";

    private Defaults() {
    }

    /** 空值回落到默认值 */
    public static String or(String value, String fallback) {
        return TextUtils.isEmpty(value) ? fallback : value;
    }
}
