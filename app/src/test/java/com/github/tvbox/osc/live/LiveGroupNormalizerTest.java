package com.github.tvbox.osc.live;

import com.github.tvbox.osc.bean.LiveChannelGroup;
import com.github.tvbox.osc.bean.LiveChannelItem;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class LiveGroupNormalizerTest {

    private static LiveSourceParser.Entry entry(String group, String name, String url) {
        LiveSourceParser.Entry e = new LiveSourceParser.Entry();
        e.group = group;
        e.name = name;
        e.url = url;
        return e;
    }

    private static LiveChannelGroup group(List<LiveChannelGroup> groups, String name) {
        for (LiveChannelGroup g : groups) if (g.getGroupName().equals(name)) return g;
        return null;
    }

    private static LiveChannelItem channel(LiveChannelGroup group, String name) {
        for (LiveChannelItem item : group.getLiveChannels()) if (item.getChannelName().equals(name)) return item;
        return null;
    }

    @Test
    public void groupMapping() {
        assertEquals("央视", LiveGroupNormalizer.standardGroupOf("📺央视频道"));
        assertEquals("卫视", LiveGroupNormalizer.standardGroupOf("📡卫视频道"));
        assertEquals("国际", LiveGroupNormalizer.standardGroupOf("🌍欧美频道"));
        assertEquals("国际", LiveGroupNormalizer.standardGroupOf("🌍国际频道"));
        assertEquals("港澳台", LiveGroupNormalizer.standardGroupOf("🇭🇰港澳频道"));
        assertEquals("地方", LiveGroupNormalizer.standardGroupOf("🏙️地方频道"));
        assertEquals("体育", LiveGroupNormalizer.standardGroupOf("🏀体育频道"));
        assertEquals("新闻财经", LiveGroupNormalizer.standardGroupOf("📰新闻财经"));
        assertEquals("纪录科教", LiveGroupNormalizer.standardGroupOf("纪实"));
        assertEquals("纪录科教", LiveGroupNormalizer.standardGroupOf("教育"));
        assertEquals("影视剧场", LiveGroupNormalizer.standardGroupOf("影视"));
        assertEquals("少儿动漫", LiveGroupNormalizer.standardGroupOf("🧒少儿动漫"));
        // 原先被隐藏的分组改为显示
        assertEquals("4K超清", LiveGroupNormalizer.standardGroupOf("4K频道"));
        assertEquals("其他", LiveGroupNormalizer.standardGroupOf("熊猫"));
        assertEquals("其他", LiveGroupNormalizer.standardGroupOf("其它-MCP"));
        assertEquals("地方", LiveGroupNormalizer.standardGroupOf("湖南频道"));
        assertEquals("其他", LiveGroupNormalizer.standardGroupOf(null));
    }

    @Test
    public void channelNameNormalization() {
        assertEquals("CCTV-1综合", LiveGroupNormalizer.canonicalChannel("CCTV-1", null).display);
        assertEquals("CCTV-1综合", LiveGroupNormalizer.canonicalChannel("CCTV1综合", null).display);
        assertEquals("CCTV-5+体育赛事", LiveGroupNormalizer.canonicalChannel("CCTV5+体育赛事", null).display);
        assertEquals("CCTV-5+体育赛事", LiveGroupNormalizer.canonicalChannel("CCTV-5＋", null).display);
        assertEquals("CCTV-4K超高清", LiveGroupNormalizer.canonicalChannel("CCTV4K", null).display);
        assertEquals("4K超清", LiveGroupNormalizer.canonicalChannel("CCTV-1 4K", null).forcedGroup);
        assertEquals("cctv1", LiveGroupNormalizer.canonicalChannel("CCTV 1 HD", null).key);
        assertEquals("湖南卫视", LiveGroupNormalizer.canonicalChannel("湖南卫视HD", null).display);
        assertEquals("卫视", LiveGroupNormalizer.canonicalChannel("湖南卫视", null).forcedGroup);
        assertNull(LiveGroupNormalizer.canonicalChannel("凤凰卫视中文台", null).forcedGroup);
        assertEquals("CGTN CN", LiveGroupNormalizer.canonicalChannel("CGTN CN", null).display);
    }

    @Test
    public void cctv4EuropeAndAmericaAreNotMerged() {
        List<LiveChannelGroup> groups = LiveGroupNormalizer.normalize(Arrays.asList(
                entry("央视", "CCTV4中文国际", "http://a/4"),
                entry("央视", "CCTV4欧洲", "http://a/4eu"),
                entry("央视", "CCTV4美洲", "http://a/4am"),
                entry("📺央视频道", "CCTV-4", "http://b/4")), "线路%d", null);
        // v2.0.1 起「优先按源分组」：不同源的同名频道不再跨组合并
        LiveChannelGroup cctv = group(groups, "央视");
        assertNotNull(cctv);
        assertEquals(3, cctv.getLiveChannels().size());
        assertEquals(Arrays.asList("http://a/4"), channel(cctv, "CCTV-4中文国际").getChannelUrls());
        assertEquals(Arrays.asList("http://a/4eu"), channel(cctv, "CCTV-4欧洲").getChannelUrls());
        assertEquals(Arrays.asList("http://a/4am"), channel(cctv, "CCTV-4美洲").getChannelUrls());
        LiveChannelGroup ysp = group(groups, "央视频道");
        assertNotNull("不同源分组应各自保留", ysp);
        LiveChannelItem cctv4 = channel(ysp, "CCTV-4中文国际");
        assertNotNull("央视频道组里应有 CCTV-4", cctv4);
        assertEquals(Arrays.asList("http://b/4"), cctv4.getChannelUrls());
    }

    @Test
    public void mergesLinesKeepsNamesAndSortsGroups() {
        LiveSourceParser.Entry named = entry("📡卫视频道", "湖南卫视", "http://a/hn");
        named.lineName = "官方";
        List<LiveChannelGroup> groups = LiveGroupNormalizer.normalize(Arrays.asList(
                entry("🌍欧美频道", "AMC", "http://x/amc"),
                entry("卫视", "东南卫视", "http://a/dn"),
                named,
                entry("卫视", "湖南卫视", "http://b/hn"),
                entry("卫视", "湖南卫视", "http://a/hn"),
                entry("央视", "CCTV13新闻", "http://a/13"),
                entry("央视", "CCTV5+体育赛事", "http://a/5p"),
                entry("央视", "CCTV-5", "http://a/5"),
                entry("央视", "怀旧剧场", "http://a/hj"),
                entry("📺央视频道", "CCTV-1", "http://a/1")), "线路%d", null);
        // 分组名会被 cleanGroupName 去掉 emoji；这里只校验「每个源分组都保留下来了」
        assertEquals(new HashSet<>(Arrays.asList("欧美频道", "卫视频道", "卫视", "央视", "央视频道")),
                new HashSet<>(LiveGroupNormalizer.summary(groups).keySet()));
        LiveChannelGroup cctv = group(groups, "央视");
        assertNotNull(cctv);
        List<String> names = new ArrayList<>();
        for (LiveChannelItem item : cctv.getLiveChannels()) names.add(item.getChannelName());
        // 「📺央视频道」独立成组后，央视组只含本源的频道
        assertEquals(Arrays.asList("CCTV-5体育", "CCTV-5+体育赛事", "CCTV-13新闻", "怀旧剧场"), names);
        LiveChannelGroup satellite = group(groups, "卫视");
        assertNotNull(satellite);
        assertEquals("湖南卫视", satellite.getLiveChannels().get(0).getChannelName());
        LiveChannelItem hunan = satellite.getLiveChannels().get(0);
        // 「📡卫视频道」那条已独立成组，本组只剩「卫视」源的两条线路，按源顺序排列
        assertEquals(Arrays.asList("http://b/hn", "http://a/hn"), hunan.getChannelUrls());
        assertEquals(2, hunan.getChannelSourceNames().size());
    }

    @Test
    public void globalNumberingIsContinuous() {
        List<LiveChannelGroup> groups = LiveGroupNormalizer.normalize(Arrays.asList(
                entry("央视", "CCTV-1", "http://a/1"),
                entry("央视", "CCTV-2", "http://a/2"),
                entry("卫视", "湖南卫视", "http://a/hn"),
                entry("体育", "NBA TV", "http://a/nba")), "线路%d", null);
        int expected = 1;
        for (int g = 0; g < groups.size(); g++) {
            assertEquals(g, groups.get(g).getGroupIndex());
            for (int i = 0; i < groups.get(g).getLiveChannels().size(); i++) {
                LiveChannelItem item = groups.get(g).getLiveChannels().get(i);
                assertEquals(i, item.getChannelIndex());
                assertEquals(expected++, item.getChannelNum());
            }
        }
        assertEquals(5, expected);
    }

    @Test
    public void rankerOrdersPreferredThenLatencyThenOriginal() {
        List<LiveChannelGroup> groups = LiveGroupNormalizer.normalize(Arrays.asList(
                entry("央视", "CCTV-1", "http://u1"),
                entry("央视", "CCTV-1", "http://u2"),
                entry("央视", "CCTV-1", "http://u3"),
                entry("央视", "CCTV-1", "http://u4")), "线路%d", new LiveGroupNormalizer.LineRanker() {
            @Override
            public String preferredUrl(String channelKey) {
                return "cctv1".equals(channelKey) ? "http://u4" : null;
            }

            @Override
            public long latencyMs(String url) {
                if (url.equals("http://u3")) return 300;
                if (url.equals("http://u2")) return 900;
                return -1;
            }
        });
        LiveChannelItem item = groups.get(0).getLiveChannels().get(0);
        assertEquals(Arrays.asList("http://u4", "http://u3", "http://u2", "http://u1"), item.getChannelUrls());
        // 线路名跟随线路移动
        assertEquals(Arrays.asList("线路4", "线路3", "线路2", "线路1"), item.getChannelSourceNames());
    }

    @Test
    public void passwordGroupsStaySeparate() {
        LiveSourceParser.Entry locked = entry("私密", "CCTV-1", "http://p/1");
        locked.password = "1234";
        List<LiveChannelGroup> groups = LiveGroupNormalizer.normalize(Arrays.asList(
                entry("央视", "CCTV-1", "http://a/1"), locked), "线路%d", null);
        assertEquals(2, groups.size());
        assertEquals("1234", groups.get(1).getGroupPassword());
        assertEquals("", groups.get(0).getGroupPassword());
    }

    /**
     * 守护测试：规范化后不丢任何地址、不重复计数、每条原始记录都能在结果里找到。
     *
     * <p>上游此测试直接读打包的 user_result / verified_live_fallback / live_curated 三个 m3u 做断言。
     * 本分支不打包任何直播源（那三个文件已删除），因此改为构造等价规模的合成清单：
     * 覆盖央视 / 卫视 / 地方 / 港澳台 / 国际五类分组，同一频道在多分组重复出现（模拟上游 8 个卫视
     * 重复出现在两个分组的情况），并给部分频道挂多条线路。断言的内容与原测试一致。
     */
    @Test
    public void normalizerKeepsEveryUrlAndChannel() {
        List<LiveSourceParser.Entry> entries = new ArrayList<>();

        // 央视：每个频道 1-2 条线路
        for (int i = 1; i <= 20; i++) {
            entries.add(entry("央视", "CCTV" + i, "http://cctv.example/cctv" + i + "-a.m3u8"));
            if (i % 3 == 0) {
                entries.add(entry("央视", "CCTV" + i, "http://cctv.example/cctv" + i + "-b.m3u8"));
            }
        }
        // 卫视：同名频道在两个分组里各出现一次（上游的真实重复形态）
        String[] satellites = {"湖南卫视", "浙江卫视", "江苏卫视", "东方卫视", "北京卫视",
                "安徽卫视", "山东卫视", "广东卫视"};
        for (String name : satellites) {
            entries.add(entry("卫视频道", name, "http://sat.example/" + name + ".m3u8"));
            entries.add(entry("卫视", name, "http://sat2.example/" + name + ".m3u8"));
        }
        // 地方 / 港澳台 / 国际
        for (int i = 0; i < 12; i++) {
            entries.add(entry("地方频道", "地方台" + i, "http://local.example/" + i + ".m3u8"));
        }
        for (int i = 0; i < 8; i++) {
            entries.add(entry("港澳台", "港台台" + i, "http://hmt.example/" + i + ".m3u8"));
        }
        for (int i = 0; i < 6; i++) {
            entries.add(entry("国际", "国际台" + i, "http://intl.example/" + i + ".m3u8"));
        }

        assertTrue("合成清单应有足够条目", entries.size() >= 60);

        Set<String> inputUrls = new HashSet<>();
        for (LiveSourceParser.Entry e : entries) inputUrls.add(e.url);

        List<LiveChannelGroup> groups = LiveGroupNormalizer.normalize(entries, "线路%d", null);
        Set<String> outputUrls = new HashSet<>();
        Set<String> outputKeys = new HashSet<>();
        for (LiveChannelGroup g : groups) {
            assertFalse("分组不应为空: " + g.getGroupName(), g.getLiveChannels().isEmpty());
            assertNotNull("分组名不应为空", g.getGroupName());
            for (LiveChannelItem item : g.getLiveChannels()) {
                outputUrls.addAll(item.getChannelUrls());
                outputKeys.add(g.getGroupName() + "/" + item.getChannelKey());
                assertEquals("线路数与来源名数应一致",
                        item.getChannelUrls().size(), item.getChannelSourceNames().size());
            }
        }
        assertEquals("不能丢失任何地址", inputUrls, outputUrls);
        assertEquals("同一分组内频道键唯一", LiveGroupNormalizer.countChannels(groups), outputKeys.size());

        // 每条原始记录都能在结果里找到所在频道
        for (LiveSourceParser.Entry e : entries) {
            boolean found = false;
            for (LiveChannelGroup g : groups) {
                for (LiveChannelItem item : g.getLiveChannels()) {
                    if (item.getChannelUrls().contains(e.url)) {
                        found = true;
                        break;
                    }
                }
                if (found) break;
            }
            assertTrue("找不到原始频道 " + e, found);
        }

        // 重复的卫视应合并为同一频道的多条线路，而不是丢一条
        int satelliteLines = 0;
        for (LiveChannelGroup g : groups) {
            for (LiveChannelItem item : g.getLiveChannels()) {
                if ("湖南卫视".equals(item.getChannelName())) satelliteLines += item.getChannelUrls().size();
            }
        }
        assertTrue("重复卫视应保留全部线路，实际 " + satelliteLines, satelliteLines >= 2);
    }
}

