package com.github.tvbox.osc.util;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 进程内保存“同作品的其他站点”，供播放失败或用户点击「播错了」时自动换源。
 *
 * <p>放宽原有严格同名比较，使用 {@link EpisodeMatcher#isCompatibleWork} 兼容年番/区间站与全集站，
 * 同时防串季并过滤 {@link WorkExclusionStore} 已排除记录（含全排除保护）。
 */
public final class PlaybackCandidates {

    private static final int MAX_LISTS = 8;
    // accessOrder=true：get/fill 触碰即移到队尾，淘汰先淘汰最久未用的，
    // 正在播放页使用中的候选不会被新打开的详情页轻易挤掉。
    private static final Map<String, List<Candidate>> LISTS =
            new LinkedHashMap<>(16, 0.75f, true);
    private static long counter = 0;

    public static final String EXTRA_TOKEN = "candidateToken";

    public static final class Candidate {
        public final String sourceKey;
        public final String id;
        public final String name;

        public Candidate(String sourceKey, String id, String name) {
            this.sourceKey = sourceKey;
            this.id = id;
            this.name = name;
        }
    }

    private PlaybackCandidates() {
    }

    /**
     * 从已排好序的搜索结果里挑出与所选影片兼容的其他站点（保持排序），生成 token。
     * 没有其他兼容站点时返回 null。
     */
    public static <T> String put(List<T> ranked, SourceRanker.Keys<T> keys, IdOf<T> idOf, T selected) {
        return put(ranked, keys, idOf, selected, WorkExclusionStore.get());
    }

    static <T> String put(List<T> ranked, SourceRanker.Keys<T> keys, IdOf<T> idOf, T selected,
                          WorkExclusionStore exclusionStore) {
        List<Candidate> list = compute(ranked, keys, idOf, selected, exclusionStore);
        if (list == null || list.isEmpty()) return null;

        synchronized (LISTS) {
            String token = "c" + (++counter);
            LISTS.put(token, list);
            Iterator<String> it = LISTS.keySet().iterator();
            while (LISTS.size() > MAX_LISTS && it.hasNext()) {
                it.next();
                it.remove();
            }
            return token;
        }
    }

    /**
     * 只算候选列表，不存不生成 token。供后台线程调用，返回空列表表示没有兼容候选。
     * 逐条标题要跑 titleKey（Unicode 归一化 + 多个正则），不要在主线程对几百条结果调用。
     */
    public static <T> List<Candidate> compute(List<T> ranked, SourceRanker.Keys<T> keys, IdOf<T> idOf, T selected) {
        return compute(ranked, keys, idOf, selected, WorkExclusionStore.get());
    }

    static <T> List<Candidate> compute(List<T> ranked, SourceRanker.Keys<T> keys, IdOf<T> idOf, T selected,
                          WorkExclusionStore exclusionStore) {
        if (ranked == null || selected == null) return new ArrayList<>();
        String selectedTitle = keys.title(selected);
        EpisodeMatcher.TitleKey selectedKey = EpisodeMatcher.titleKey(selectedTitle);
        if (selectedKey.base.isEmpty()) return new ArrayList<>();

        List<Candidate> allCompatible = new ArrayList<>();
        for (T item : ranked) {
            if (item == selected) continue;
            String site = keys.site(item);
            String itemId = idOf.id(item);
            if (site == null || site.equals(keys.site(selected)) || itemId == null) continue;
            String itemTitle = keys.title(item);
            EpisodeMatcher.TitleKey itemKey = EpisodeMatcher.titleKey(itemTitle);
            if (!EpisodeMatcher.isCompatibleWork(selectedKey, itemKey)) continue;
            boolean dup = false;
            for (Candidate c : allCompatible) {
                if (c.sourceKey.equals(site)) {
                    dup = true;
                    break;
                }
            }
            if (!dup) allCompatible.add(new Candidate(site, itemId, itemTitle));
        }
        if (allCompatible.isEmpty()) return new ArrayList<>();

        List<Candidate> list = allCompatible;
        if (exclusionStore != null) {
            WorkExclusionStore.FilterOutcome<Candidate> outcome = exclusionStore.filterWithFallback(
                    selectedTitle, allCompatible, new WorkExclusionStore.RecordExtractor<Candidate>() {
                        @Override
                        public String sourceKey(Candidate item) {
                            return item.sourceKey;
                        }

                        @Override
                        public String vodId(Candidate item) {
                            return item.id;
                        }
                    });
            list = outcome.items;
        }
        return list;
    }

    /**
     * 预占一个 token（先放空列表），候选列表由后台线程算好后用 fill 填入。
     * 点击结果时先占 token 立即进详情页，不等后台算完，换源候选在播放失败时才用。
     */
    public static String reserveToken() {
        synchronized (LISTS) {
            String token = "c" + (++counter);
            LISTS.put(token, new ArrayList<Candidate>());
            Iterator<String> it = LISTS.keySet().iterator();
            while (LISTS.size() > MAX_LISTS && it.hasNext()) {
                it.next();
                it.remove();
            }
            return token;
        }
    }

    /** 把后台算好的候选列表填入预占的 token。 */
    public static void fill(String token, List<Candidate> list) {
        if (token == null) return;
        synchronized (LISTS) {
            // token 已被后续 reserveToken() 挤出（连续打开 8 个以上详情页）时不再复活，
            // 否则会让表超限且复活旧详情页的候选
            if (!LISTS.containsKey(token)) return;
            LISTS.put(token, list == null ? new ArrayList<Candidate>() : list);
        }
    }

    public interface IdOf<T> {
        String id(T item);
    }

    /** 返回副本；token 无效时返回空列表 */
    public static List<Candidate> get(String token) {
        if (token == null) return new ArrayList<>();
        synchronized (LISTS) {
            List<Candidate> list = LISTS.get(token);
            return list == null ? new ArrayList<Candidate>() : new ArrayList<>(list);
        }
    }
}
