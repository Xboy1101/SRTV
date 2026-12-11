package com.github.tvbox.osc.event;

/**
 * @author pj567
 * @date :2021/1/6
 * @description:
 */
public class RefreshEvent {
    public static final int TYPE_PUSH_VOD = 99;
    public static final int TYPE_REFRESH = 0;
    public static final int TYPE_HISTORY_REFRESH = 1;
    public static final int TYPE_QUICK_SEARCH = 2;
    public static final int TYPE_QUICK_SEARCH_SELECT = 3;
    public static final int TYPE_QUICK_SEARCH_WORD = 4;
    public static final int TYPE_QUICK_SEARCH_WORD_CHANGE = 5;
    public static final int TYPE_SEARCH_RESULT = 6;
    public static final int TYPE_QUICK_SEARCH_RESULT = 7;
    public static final int TYPE_API_URL_CHANGE = 8;
    public static final int TYPE_PUSH_URL = 9;
    public static final int TYPE_DRIVE_REFRESH = 10;
    public static final int TYPE_LIVEPLAY_UPDATE = 11;
    public static final int TYPE_SUBTITLE_SIZE_CHANGE = 12;
    public static final int TYPE_LIVE_URL_CHANGE = 13;
    public static final int TYPE_EPG_URL_CHANGE = 14;
    public static final int TYPE_PROXYS_CHANGE = 18;
    public static final int TYPE_APP_REFRESH = 15;
    public static final int TYPE_FILTER_CHANGE = 16;
    public static final int TYPE_REFRESH_NOTIFY = 17;
    // V13：各 TYPE_ 常量值必须唯一——之前 TYPE_SET_DANMU_SETTINGS 与 TYPE_PROXYS_CHANGE 都是 18，
    // 手机推送代理地址时 PlayFragment 会误当成弹幕设置、把 String 强转 Boolean 闪退；反过来弹幕设置事件
    // 也会被当成代理变更。改为 19（未被占用；已用 0–18、30、99），各处都用常量名引用，无字面量 18 的订阅方。
    public static final int TYPE_SET_DANMU_SETTINGS = 19;
    /** 播放页因失败自动换了线路或站点；obj 为 {@link PlaySwitch} */
    public static final int TYPE_PLAY_SWITCHED = 30;

    /**
     * 搜索代际号。发起搜索时由搜索页分配并透传给 SourceViewModel，
     * 结果事件带回同一个号；页面只处理号相同的事件，旧一轮的迟到结果直接丢弃，
     * 不再污染新一轮的 allRunCount 与收尾时机。0 表示未标记（旧调用路径）。
     */
    public int serial = 0;

    public static final class PlaySwitch {
        public final String sourceKey;
        public final String vodId;

        public PlaySwitch(String sourceKey, String vodId) {
            this.sourceKey = sourceKey;
            this.vodId = vodId;
        }
    }
    public int type;
    public Object obj;

    public RefreshEvent(int type) {
        this.type = type;
    }

    public RefreshEvent(int type, Object obj) {
        this.type = type;
        this.obj = obj;
    }

    public RefreshEvent(int type, Object obj, int serial) {
        this.type = type;
        this.obj = obj;
        this.serial = serial;
    }
}