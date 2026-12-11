package com.github.tvbox.osc.bean;

import com.thoughtworks.xstream.annotations.XStreamAlias;

import java.io.Serializable;

/**
 * @author pj567
 * @date :2020/12/18
 * @description:
 */
@XStreamAlias("rss")
public class AbsXml implements Serializable {
    @XStreamAlias("list")
    public Movie movie;

    @XStreamAlias("msg")
    public String msg;

    /** 详情请求代际号：DetailActivity 凭此丢弃旧一轮迟到结果，非解析字段 */
    public int detailSerial;
}
