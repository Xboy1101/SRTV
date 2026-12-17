package com.github.tvbox.osc.player;

public class TrackInfoBean {
    /** 列表内唯一 ID（DiffUtil/选中标记用）；Exo 的 format 下标见 formatIndex */
    public int trackId;
    /** Exo 组内 format 下标，-1 表示非 Exo 轨道（此时 trackId 即真实下标） */
    public int formatIndex = -1;
    //渲染器ID（exo）
    public int renderId;
    //分组ID（exo）
    public int trackGroupId;

    public String name;
    public String language;
    public boolean selected;
}
