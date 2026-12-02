package com.github.tvbox.osc.commercial;

/**
 * 商业配置的只读快照。本分支没有远程下发通道，恒为 {@link #disabled()}。
 */
public class CommercialConfig {
    public boolean adsEnabled;
    public boolean analyticsEnabled;
    public boolean forceAds;
    public String reportEndpoint;
    public String minAppVersion;

    public static CommercialConfig disabled() {
        CommercialConfig config = new CommercialConfig();
        config.adsEnabled = false;
        config.analyticsEnabled = false;
        config.forceAds = false;
        config.reportEndpoint = "";
        config.minAppVersion = "";
        return config;
    }
}
