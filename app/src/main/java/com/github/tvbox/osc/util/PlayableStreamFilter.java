package com.github.tvbox.osc.util;

import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.util.media.VideoQuality;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 搜索页 / 聚合搜索页共用的「仅看可播」后台流式探测筛选器。
 *
 * <p>默认开启仅看可播：
 * <ul>
 *     <li>收到的搜索结果全量保存在 {@code allItems}（切回“全部源”时 0 延迟秒切）；</li>
 *     <li>跳过处于短期熔断冷却的站点，最多 4 线程并发做 {@link SourceFetcher#ensureDetail} + {@link StreamProbe#probeVod}；</li>
 *     <li>测通一条即刻回调主线程流式显示，同时缓存已测通的 {@link VodInfo} 和最快线路，点击进详情页秒开；</li>
 *     <li>全部搜索与探测结束后若可播数为 0 但总结果 > 0，回调通知 UI 自动回退显示全部源，绝不留空白。</li>
 * </ul>
 */
public final class PlayableStreamFilter {

    public interface Callback {
        void onVerifiedPlayable(Movie.Video video);

        void onProgressChanged(int playableCount, int totalCount, boolean probing);

        void onAllFinished(int playableCount, int totalCount);
    }

    public static final class Preloaded {
        public final VodInfo vodInfo;
        public final String matchedFlag;
        public final VideoQuality quality;
        public final long latencyMs;

        Preloaded(VodInfo vodInfo, String matchedFlag, VideoQuality quality, long latencyMs) {
            this.vodInfo = vodInfo;
            this.matchedFlag = matchedFlag;
            this.quality = quality == null ? VideoQuality.UNKNOWN : quality;
            this.latencyMs = latencyMs;
        }
    }

    private static final int PROBE_THREADS = 4;
    private static final int MAX_PROBES_PER_SEARCH = 36;
    /**
     * 探测兜底时限：第一批结果到达后这么久仍无一条测通，就通知 UI 回退显示全部结果。
     * 没有这个兜底时，结果全被扣在探测队列里（最多 36 条、4 线程逐条拉详情+测流），
     * 慢源/坏源多时几分钟都看不到任何结果，用户只会觉得「搜不出来」。
     */
    private static final long PROBE_FALLBACK_MS = 8000;
    private boolean fallbackFired = false;
    private final Runnable fallbackRunnable = new Runnable() {
        @Override
        public void run() {
            final int p;
            final int t;
            synchronized (PlayableStreamFilter.this) {
                if (fallbackFired || cancelled.get()) return;
                p = verifiedItems.size();
                t = allItems.size();
                if (p > 0 || t == 0) return;
                fallbackFired = true;
            }
            if (callback != null) {
                callback.onProgressChanged(p, t, isProbing());
                callback.onAllFinished(p, t);
            }
        }
    };
    /** 懒探测批大小：先只探排在最前的这么多，全坏再往下探下一批（B5） */
    private static final int PROBE_BATCH = 5;
    private static final int EARLY_STOP_FHD_COUNT = 5;

    private final Callback callback;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private boolean playableOnly = true;
    private boolean searchCompleted = false;

    private final List<Movie.Video> allItems = new ArrayList<>();
    private final List<Movie.Video> verifiedItems = new ArrayList<>();
    private final Set<String> seenKeys = new HashSet<>();
    private final ConcurrentHashMap<String, Preloaded> preloadedMap = new ConcurrentHashMap<>();

    /** 待探测候选（每次 submit 合并后重排） */
    private final List<Movie.Video> pendingProbes = new ArrayList<>();
    /** 下一批从 pendingProbes 的哪个下标开始 */
    private int probeCursor = 0;
    /** submit 时记下的当前查询词，供排序器使用 */
    private String queryText = null;

    /** 探测优先级：片名匹配度高者优先，其次站点质量分高的 */
    private final Comparator<Movie.Video> PROBE_ORDER = new Comparator<Movie.Video>() {
        @Override
        public int compare(Movie.Video a, Movie.Video b) {
            int m = Integer.compare(SourceRanker.titleMatch(queryText, b.name),
                    SourceRanker.titleMatch(queryText, a.name));
            if (m != 0) return m;
            return Double.compare(SiteQualityStore.score(b.sourceKey), SiteQualityStore.score(a.sourceKey));
        }
    };

    private ExecutorService probePool;
    private AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicInteger activeProbes = new AtomicInteger(0);
    private final AtomicInteger submittedProbes = new AtomicInteger(0);
    private final AtomicInteger fhdVerifiedCount = new AtomicInteger(0);

    public PlayableStreamFilter(Callback callback) {
        this.callback = callback;
    }

    public boolean isPlayableOnly() {
        return playableOnly;
    }

    public void setPlayableOnly(boolean playableOnly) {
        this.playableOnly = playableOnly;
    }

    public boolean isProbing() {
        return !searchCompleted || activeProbes.get() > 0;
    }

    public synchronized List<Movie.Video> getAllItems() {
        return new ArrayList<>(allItems);
    }

    public synchronized List<Movie.Video> getVerifiedItems() {
        return new ArrayList<>(verifiedItems);
    }

    public synchronized int getTotalCount() {
        return allItems.size();
    }

    public synchronized int getPlayableCount() {
        return verifiedItems.size();
    }

    public Preloaded getPreloaded(Movie.Video video) {
        if (video == null) return null;
        return preloadedMap.get(itemKey(video));
    }

    public String getQualityLabel(Movie.Video video) {
        Preloaded pre = getPreloaded(video);
        return pre == null || pre.quality == null ? "" : pre.quality.label();
    }

    public int getQualityRank(Movie.Video video) {
        Preloaded pre = getPreloaded(video);
        return pre == null || pre.quality == null ? VideoQuality.Tier.UNKNOWN.rank : pre.quality.tier.rank;
    }

    public long getLatencyMs(Movie.Video video) {
        Preloaded pre = getPreloaded(video);
        return pre == null || pre.latencyMs <= 0 ? Long.MAX_VALUE : pre.latencyMs;
    }

    public boolean isEarlyStopped() {
        return fhdVerifiedCount.get() >= EARLY_STOP_FHD_COUNT;
    }

    /** 开始新搜索前重置全部状态与探测线程 */
    public synchronized void reset() {
        cancelPool();
        allItems.clear();
        verifiedItems.clear();
        seenKeys.clear();
        preloadedMap.clear();
        pendingProbes.clear();
        probeCursor = 0;
        queryText = null;
        searchCompleted = false;
        activeProbes.set(0);
        submittedProbes.set(0);
        fhdVerifiedCount.set(0);
        cancelled = new AtomicBoolean(false);
        fallbackFired = false;
        mainHandler.removeCallbacks(fallbackRunnable);
        probePool = Executors.newFixedThreadPool(PROBE_THREADS);
    }

    /** 提交一批新到达的搜索结果 */
    public void submit(List<Movie.Video> incoming, final String query) {
        if (incoming == null || incoming.isEmpty()) return;
        final List<Movie.Video> toProbe = new ArrayList<>();
        final int totalAfter;
        final int playableAfter;
        final AtomicBoolean token;
        final ExecutorService pool;

        synchronized (this) {
            if (cancelled.get() || probePool == null) return;
            token = cancelled;
            pool = probePool;
            for (Movie.Video v : incoming) {
                if (v == null || TextUtils.isEmpty(v.sourceKey)) continue;
                String k = itemKey(v);
                if (!seenKeys.add(k)) continue;
                allItems.add(v);
                if (!SiteQualityStore.isSearchCircuitOpen(v.sourceKey)
                        && !WorkExclusionStore.isExcluded(query, v.sourceKey, v.id)) {
                    toProbe.add(v);
                }
            }
            totalAfter = allItems.size();
            playableAfter = verifiedItems.size();
        }

        // 懒探测（B5）：不再把一批候选全探一遍，先按排序只探最前的 PROBE_BATCH 个，
        // 这一批全坏再探下一批；探测总量仍受 MAX_PROBES_PER_SEARCH 硬上限约束。
        synchronized (this) {
            if (cancelled.get() || probePool == null) return;
            queryText = query;
            pendingProbes.addAll(toProbe);
            Collections.sort(pendingProbes, PROBE_ORDER);
        }
        pumpProbes();
        // 第一批结果到达即挂兜底计时（只挂一次）：到时仍无可播就回退显示全部
        synchronized (this) {
            if (!fallbackFired && totalAfter > 0 && playableAfter == 0
                    && !mainHandler.hasCallbacks(fallbackRunnable)) {
                mainHandler.postDelayed(fallbackRunnable, PROBE_FALLBACK_MS);
            }
        }

        mainHandler.post(() -> {
            if (!token.get() && callback != null) {
                callback.onProgressChanged(playableAfter, totalAfter, isProbing());
            }
        });
    }

    /**
     * 取下一批候选并提交探测。返回 true 表示又提交了新的探测任务。
     *
     * <p>规则（B5）：排好序后一次只探 PROBE_BATCH 条；这一批全部跑完且仍无可播结果时，
     * 才继续探下一批。已经探出可播结果就不再往下探——用户只看得到前几名，剩下的探测只是白花流量。
     * 探测总量仍受 MAX_PROBES_PER_SEARCH 硬上限约束。
     */
    private boolean pumpProbes() {
        if (cancelled.get() || probePool == null) return false;
        // 已经有可播结果：停止继续探测
        if (getPlayableCount() > 0) return false;

        final List<Movie.Video> batch = new ArrayList<>();
        synchronized (this) {
            while (probeCursor < pendingProbes.size() && batch.size() < PROBE_BATCH) {
                if (submittedProbes.get() >= MAX_PROBES_PER_SEARCH) break;
                batch.add(pendingProbes.get(probeCursor));
                probeCursor++;
            }
        }
        if (batch.isEmpty()) return false;

        for (final Movie.Video video : batch) {
            submittedProbes.incrementAndGet();
            activeProbes.incrementAndGet();
            try {
                probePool.execute(() -> runProbe(video, cancelled));
            } catch (Throwable rejected) {
                activeProbes.decrementAndGet();
            }
        }
        return true;
    }

    /** 单条候选的探测任务（原来的内联逻辑，原样搬出来） */
    private void runProbe(final Movie.Video video, final AtomicBoolean token) {
        try {
            if (token.get() || isEarlyStopped()) return;
            VodInfo info = SourceFetcher.ensureDetail(video, token);
            if (info == null || token.get() || isEarlyStopped()) {
                return;
            }
            StreamProbe.Result res = StreamProbe.probeVod(
                    info, video.sourceKey, 2, StreamProbe.ProbeMode.LIGHT, null, token);
            if (res.isPlayable() && !token.get()) {
                preloadedMap.put(itemKey(video), new Preloaded(info, res.matchedFlag, res.quality, res.latencyMs));
                if (res.quality != null
                        && (res.quality.tier == VideoQuality.Tier.UHD_4K
                        || res.quality.tier == VideoQuality.Tier.FHD_1080P)) {
                    fhdVerifiedCount.incrementAndGet();
                }
                int pCount;
                int tCount;
                synchronized (PlayableStreamFilter.this) {
                    if (token.get()) return;
                    verifiedItems.add(video);
                    pCount = verifiedItems.size();
                    tCount = allItems.size();
                }
                final int finalP = pCount;
                final int finalT = tCount;
                mainHandler.post(() -> {
                    if (token.get() || callback == null) return;
                    callback.onVerifiedPlayable(video);
                    callback.onProgressChanged(finalP, finalT, isProbing());
                });
            }
        } finally {
            int left = activeProbes.decrementAndGet();
            if (left <= 0 && !token.get()) {
                checkFinished(token);
            }
        }
    }

    /** 通知站点搜索阶段已全部返回或超时结束 */
    public void markSearchCompleted() {
        searchCompleted = true;
        AtomicBoolean token = cancelled;
        checkFinished(token);
    }

    private void checkFinished(final AtomicBoolean token) {
        if (!searchCompleted || activeProbes.get() > 0 || token.get()) return;
        // 这一批全坏、队列里还有候选：先续探下一批，别急着报「搜完了」
        if (pumpProbes()) return;
        synchronized (this) {
            // 兜底已回退显示全部时不再重复回调，避免 UI 二次切模式/弹提示
            if (fallbackFired) return;
            fallbackFired = true;
        }
        mainHandler.removeCallbacks(fallbackRunnable);
        final int p = getPlayableCount();
        final int t = getTotalCount();
        mainHandler.post(() -> {
            if (token.get() || callback == null) return;
            callback.onProgressChanged(p, t, false);
            callback.onAllFinished(p, t);
        });
    }

    public synchronized void destroy() {
        cancelPool();
        mainHandler.removeCallbacksAndMessages(null);
    }

    private void cancelPool() {
        cancelled.set(true);
        if (probePool != null) {
            try {
                probePool.shutdownNow();
            } catch (Throwable ignored) {
            }
            probePool = null;
        }
    }

    private static String itemKey(Movie.Video v) {
        return (v.sourceKey == null ? "" : v.sourceKey) + "#" + (v.id == null ? v.name : v.id);
    }
}
