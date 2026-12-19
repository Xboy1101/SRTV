package com.github.tvbox.osc.ui.activity;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.github.catvod.crawler.JsLoader;
import com.github.tvbox.osc.ui.tv.Motion;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.event.ServerEvent;
import com.github.tvbox.osc.ui.adapter.FastListAdapter;
import com.github.tvbox.osc.ui.adapter.FastSearchAdapter;
import com.github.tvbox.osc.ui.adapter.SearchWordAdapter;
import com.github.tvbox.osc.util.SearchKeywords;
import com.github.tvbox.osc.util.ContentSafetyFilter;
import com.github.tvbox.osc.util.EpisodeMatcher;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.PlaybackCandidates;
import com.github.tvbox.osc.util.PlayableStreamFilter;
import com.github.tvbox.osc.util.SearchHelper;
import com.github.tvbox.osc.util.SearchResultMerger;
import com.github.tvbox.osc.util.SiteQualityStore;
import com.github.tvbox.osc.util.SmartSourceResolver;
import com.github.tvbox.osc.util.SourceRanker;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * @author pj567
 * @date :2020/12/23
 * @description:
 */
public class FastSearchActivity extends BaseActivity {
    private LinearLayout llLayout;
    private TextView mSearchTitle;
    private TextView btnPlayableFilter;
    private PlayableStreamFilter streamFilter;
    private TvRecyclerView mGridView;
    private TvRecyclerView mGridViewFilter;
    private TvRecyclerView mGridViewWord;
    private TvRecyclerView mGridViewWordFenci;
    SourceViewModel sourceViewModel;

    private SearchWordAdapter searchWordAdapter;
    private FastSearchAdapter searchAdapter;
    private FastSearchAdapter searchAdapterFilter;
    private FastListAdapter spListAdapter;
    private String searchTitle = "";
    private HashMap<String, String> spNames;
    private boolean isFilterMode = false;
    private String searchFilterKey = "";    // 过滤的key
    private HashMap<String, ArrayList<Movie.Video>> resultVods; // 搜索结果
    private final List<String> quickSearchWord = new ArrayList<>();

    // 结果排序：先缓冲 1.2 秒再按可播性排序刷新，避免结果边到边跳；总等待最多 12 秒
    private static final long FLUSH_DELAY_MS = 1200;
    private static final long SEARCH_DEADLINE_MS = 20000;

    /**
     * 搜索线程池大小。原来写死 5：121 个站 × 2 个查询挤 5 个线程，
     * 一个慢站能占住线程 10s，12 秒截止时大量任务还没开始就被 shutdownNow 丢掉。
     * 10–16 之间取值，12 是折中；不要再往上加，弱网下并发 socket 变多会反噬。
     */
    private static final int SEARCH_POOL_SIZE = 12;
    private final List<Movie.Video> pendingVods = new ArrayList<>();
    private final HashMap<String, Long> siteElapsed = new HashMap<>();
    private final Handler rankHandler = new Handler(Looper.getMainLooper());
    private long searchStartAt = 0;
    private boolean searchDeadlineReached = false;
    private boolean showAllFocused = false;
    private boolean flushScheduled = false;
    private final Runnable flushRunnable = new Runnable() {
        @Override
        public void run() {
            flushPending();
        }
    };
    private final Runnable deadlineRunnable = new Runnable() {
        @Override
        public void run() {
            searchDeadlineReached = true;
            flushPending();
            // 截止不只是「显示层截止」：真正停工，释放线程与被占住的连接
            try {
                if (searchExecutorService != null) {
                    searchExecutorService.shutdownNow();
                    searchExecutorService = null;
                    JsLoader.stopAll();
                }
            } catch (Throwable ignored) {
            }
            try {
                OkGo.getInstance().cancelTag("search");
            } catch (Throwable ignored) {
            }
            // 搜索结束：把节流中的站点质量记录强制落盘一次
            SiteQualityStore.flush();
            if (streamFilter != null) {
                streamFilter.markSearchCompleted();
            }
            // 过滤态下在看某个站点的列表，整页的「没找到数据」不该出来
            if (!isFilterMode && searchAdapter.getData().isEmpty()
                    && (streamFilter == null || !streamFilter.isProbing())) {
                showEmpty();
            }
        }
    };
    private HashMap<String, String> mCheckSources = null;

    private final View.OnFocusChangeListener focusChangeListener = new View.OnFocusChangeListener() {
        @Override
        public void onFocusChange(View itemView, boolean hasFocus) {
            try {
                if (!hasFocus) {
                    spListAdapter.onLostFocus(itemView);
                } else {
                    int ret = spListAdapter.onSetFocus(itemView);
                    if (ret < 0) return;
                    TextView v = (TextView) itemView;
                    String sb = v.getText().toString();
                    filterResult(sb);
                }
            } catch (Exception e) {
                Toast.makeText(FastSearchActivity.this, e.toString(), Toast.LENGTH_SHORT).show();
            }
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_fast_search;
    }

    @Override
    protected void init() {
        spNames = new HashMap<String, String>();
        resultVods = new HashMap<String, ArrayList<Movie.Video>>();
        initView();
        initViewModel();
        initData();
    }

    private List<Runnable> pauseRunnable = null;

    /**
     * 搜索任务参数映射（V13）：shutdownNow() 返回的就是当初提交的同一 Runnable 对象，
     * 按对象身份查回 (sourceKey, query)，供 onResume 用新代际号重发。只在主线程读写。
     */
    private final IdentityHashMap<Runnable, String[]> searchTaskParams = new IdentityHashMap<>();

    @Override
    protected void onResume() {
        super.onResume();
        if (pauseRunnable != null && pauseRunnable.size() > 0) {
            // V13：先把代际号加一——被 shutdownNow 中断的旧任务随后补发的完成事件带旧号，
            // 会被 refresh() 的 serial 检查丢弃，不再多扣一次计数提前收尾。
            // 恢复的任务必须用新号重发：原 Runnable 闭包里是旧号，直接重跑会全被丢弃、计数永远到不了 0，
            // 所以按 searchTaskParams 的映射新建 Runnable 重发。
            final int serial = ++searchSerial;
            searchExecutorService = Executors.newFixedThreadPool(SEARCH_POOL_SIZE);
            allRunCount.set(pauseRunnable.size());
            for (Runnable runnable : pauseRunnable) {
                String[] kv = searchTaskParams.get(runnable);
                if (kv != null) {
                    final String k = kv[0];
                    final String query = kv[1];
                    searchExecutorService.execute(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                sourceViewModel.getSearch(k, query, serial);
                            } catch (Exception e) {

                            }
                        }
                    });
                } else {
                    // 理论上到不了：searchExecutorService 只接 searchResult 提交的任务
                    searchExecutorService.execute(runnable);
                }
            }
            pauseRunnable.clear();
            pauseRunnable = null;
        }
    }

    private void initView() {
        EventBus.getDefault().register(this);
        llLayout = findViewById(R.id.llLayout);
        mSearchTitle = findViewById(R.id.mSearchTitle);
        mGridView = findViewById(R.id.mGridView);
        mGridViewWord = findViewById(R.id.mGridViewWord);
        mGridViewFilter = findViewById(R.id.mGridViewFilter);
        View btnBack = findViewById(R.id.btnBack);
        if (btnBack != null) {
            btnBack.setOnClickListener(v -> finish());
        }
        btnPlayableFilter = findViewById(R.id.btnPlayableFilter);
        streamFilter = new PlayableStreamFilter(new PlayableStreamFilter.Callback() {
            @Override
            public void onVerifiedPlayable(Movie.Video video) {
                if (!streamFilter.isPlayableOnly() || isFinishing()) return;
                List<Movie.Video> single = new ArrayList<>(1);
                single.add(video);
                addWordAdapterIfNeed(video.sourceKey);
                if (SearchResultMerger.merge(searchAdapter, mGridView, single, searchTitle, siteElapsed, streamFilter)) {
                    showSuccess();
                    if (!isFilterMode) mGridView.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onProgressChanged(int playableCount, int totalCount, boolean probing) {
                updateHeaderText(playableCount, totalCount, probing);
            }

            @Override
            public void onAllFinished(int playableCount, int totalCount) {
                if (isFinishing()) return;
                if (streamFilter.isPlayableOnly() && playableCount == 0 && totalCount > 0) {
                    streamFilter.setPlayableOnly(false);
                    updateFilterButton();
                    rebuildDisplayedList();
                    Toast.makeText(FastSearchActivity.this, R.string.fs_no_playable_tip, Toast.LENGTH_SHORT).show();
                } else if (!isFilterMode && searchAdapter.getData().isEmpty()) {
                    showEmpty();
                }
            }
        });
        updateFilterButton();
        btnPlayableFilter.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) Motion.focusButton(v);
            else Motion.unfocus(v);
        });
        btnPlayableFilter.setOnClickListener(v -> {
            FastClickCheckUtil.check(v);
            streamFilter.setPlayableOnly(!streamFilter.isPlayableOnly());
            updateFilterButton();
            rebuildDisplayedList();
        });

        mGridViewWord.setHasFixedSize(true);
        mGridViewWord.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));
        spListAdapter = new FastListAdapter();
        mGridViewWord.setAdapter(spListAdapter);

//        mGridViewWord.setFocusable(true);
//        mGridViewWord.setOnFocusChangeListener(new View.OnFocusChangeListener() {
//            @Override
//            public void onFocusChange(View itemView, boolean hasFocus) {}
//        });

        mGridViewWord.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override
            public void onChildViewAttachedToWindow(@NonNull View child) {
                child.setFocusable(true);
                child.setOnFocusChangeListener(focusChangeListener);
                TextView t = (TextView) child;
                // 只在每次搜索第一次出现“全部显示”时抢焦点，之后追加站点不再打断用户
                if (!showAllFocused && getString(R.string.fs_show_all).contentEquals(t.getText())) {
                    showAllFocused = true;
                    t.requestFocus();
                }
//                if (child.isFocusable() && null == child.getOnFocusChangeListener()) {
//                    child.setOnFocusChangeListener(focusChangeListener);
//                }
            }

            @Override
            public void onChildViewDetachedFromWindow(@NonNull View view) {
                view.setOnFocusChangeListener(null);
            }
        });

        spListAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                String spName = spListAdapter.getItem(position);
                filterResult(spName);
            }
        });
        // 添加选中放大效果
        mGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
                Motion.unfocus(itemView);
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
                Motion.focusCard(itemView);
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
                openFastResultAt(searchAdapter, itemView, position);
            }
        });
        // mGridView.setHasFixedSize(true);
        mGridView.setLayoutManager(new V7GridLayoutManager(this.mContext, 5));

        searchAdapter = new FastSearchAdapter();
        searchAdapter.setQualityLabelProvider(video -> streamFilter == null ? "" : streamFilter.getQualityLabel(video));
        mGridView.setAdapter(searchAdapter);

        searchAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                openFastResultAt(searchAdapter, view, position);
            }
        });

        mGridViewFilter.setLayoutManager(new V7GridLayoutManager(this.mContext, 5));
        searchAdapterFilter = new FastSearchAdapter();
        searchAdapterFilter.setQualityLabelProvider(video -> streamFilter == null ? "" : streamFilter.getQualityLabel(video));
        mGridViewFilter.setAdapter(searchAdapterFilter);
        searchAdapterFilter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                openFastResultAt(searchAdapterFilter, view, position);
            }
        });

        setLoadSir(llLayout);

        // 分词
        searchWordAdapter = new SearchWordAdapter();
        mGridViewWordFenci = findViewById(R.id.mGridViewWordFenci);
        mGridViewWordFenci.setAdapter(searchWordAdapter);
        mGridViewWordFenci.setLayoutManager(new V7LinearLayoutManager(this.mContext, 0, false));
        searchWordAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                String str = searchWordAdapter.getData().get(position);
                search(str);
            }
        });
        searchWordAdapter.setNewData(new ArrayList<>());
    }

    private void initViewModel() {
        sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
    }

    private void filterResult(String spName) {
        if (getString(R.string.fs_show_all).equals(spName)) {
            // 选「全部」：退出过滤态，后台回调才不会再被挡回去
            isFilterMode = false;
            mGridView.setVisibility(View.VISIBLE);
            mGridViewFilter.setVisibility(View.GONE);
            if (streamFilter != null) {
                updateHeaderText(streamFilter.getPlayableCount(), streamFilter.getTotalCount(),
                        streamFilter.isProbing());
            }
            return;
        }
        String key = spNames.get(spName);
        if (key == null || key.isEmpty()) return;

        if (key.equals(searchFilterKey)) return;
        searchFilterKey = key;
        // 选具体站点：进入过滤态。否则后台 rebuildDisplayedList 看到 false
        // 会把主列表重新顶上来，表现成「又回到搜索页、标题变成全部结果 0」
        isFilterMode = true;

        refreshFilterList();
    }

    /** 用最新结果刷新「当前站点」的过滤列表，并同步标题。 */
    private void refreshFilterList() {
        if (searchFilterKey == null || searchFilterKey.isEmpty()) return;
        List<Movie.Video> list = resultVods.get(searchFilterKey);
        // 复制一份：setNewData 会直接持有传入的列表
        searchAdapterFilter.setNewData(list == null ? new ArrayList<>() : new ArrayList<>(list));
        mGridView.setVisibility(View.GONE);
        mGridViewFilter.setVisibility(View.VISIBLE);
        updateHeaderText(0, 0, streamFilter != null && streamFilter.isProbing());
    }

    private void fenci() {
        if (!quickSearchWord.isEmpty()) return; // 已有分词结果就不再重复生成
        // 本地生成候选关键词。原实现调用第三方分词接口，会把片名明文外发，
        // 且请求里带着硬编码的 app_key/sign，与隐私声明冲突。
        quickSearchWord.clear();
        quickSearchWord.addAll(SearchKeywords.from(searchTitle));
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_WORD, quickSearchWord));
    }

    private void initCheckedSourcesForSearch() {
        mCheckSources = SearchHelper.getSourcesForSearch();
    }

    private void initData() {
        initCheckedSourcesForSearch();
        Intent intent = getIntent();
        if (intent != null && intent.hasExtra("title")) {
            String title = intent.getStringExtra("title");
            showLoading();
            search(title);
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void server(ServerEvent event) {
        if (event.type == ServerEvent.SERVER_SEARCH) {
            String title = (String) event.obj;
            showLoading();
            search(title);
        }
    }

    private void updateFilterButton() {
        if (btnPlayableFilter == null || streamFilter == null) return;
        boolean playableOnly = streamFilter.isPlayableOnly();
        btnPlayableFilter.setActivated(playableOnly);
        btnPlayableFilter.setText(playableOnly ? R.string.fs_filter_playable : R.string.fs_filter_all);
    }

    private void updateHeaderText(int playableCount, int totalCount, boolean probing) {
        if (mSearchTitle == null || streamFilter == null) return;
        if (isFilterMode) {
            // 过滤态下标题只反映当前站点，避免后台回调把「全部结果 0」盖上去
            int count = searchAdapterFilter == null || searchAdapterFilter.getData() == null
                    ? 0 : searchAdapterFilter.getData().size();
            mSearchTitle.setText(getString(R.string.fs_results_site, count));
            return;
        }
        if (streamFilter.isPlayableOnly()) {
            mSearchTitle.setText(probing
                    ? getString(R.string.fs_results_probing, playableCount)
                    : getString(R.string.fs_results_playable, playableCount));
        } else {
            mSearchTitle.setText(getString(R.string.fs_results_all, totalCount));
        }
    }

    private long lastResultOpenAt = 0L;

    private void openFastResultAt(FastSearchAdapter adapter, View view, int position) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastResultOpenAt < 450L) return;
        if (adapter == null || position < 0 || position >= adapter.getData().size()) return;
        Movie.Video video = adapter.getData().get(position);
        if (video == null) return;
        lastResultOpenAt = now;
        if (view != null) FastClickCheckUtil.check(view);
        try {
            if (searchExecutorService != null) {
                pauseRunnable = searchExecutorService.shutdownNow();
                searchExecutorService = null;
                JsLoader.stopAll();
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        openDetail(video);
    }

    private void rebuildDisplayedList() {
        if (streamFilter == null) return;
        List<Movie.Video> source = streamFilter.isPlayableOnly()
                ? streamFilter.getVerifiedItems()
                : streamFilter.getAllItems();
        List<Movie.Video> ranked = SearchResultMerger.rankWithQuality(source,
                searchTitle, SiteQualityStore.quality(), siteElapsed,
                streamFilter.isPlayableOnly() ? streamFilter : null);
        searchAdapter.setNewData(ranked);
        if (isFilterMode) {
            // 过滤态：后台来新结果时只刷新当前站点的列表，主列表和标题都不动
            refreshFilterList();
            return;
        }
        if (!ranked.isEmpty()) {
            showSuccess();
            mGridView.setVisibility(View.VISIBLE);
        } else if (!streamFilter.isProbing()) {
            showEmpty();
        }
        updateHeaderText(streamFilter.getPlayableCount(), streamFilter.getTotalCount(), streamFilter.isProbing());
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_SEARCH_RESULT) {
            // 只接受本轮事件：旧一轮的迟到结果不扣计数、不参与收尾（不再放行 serial == 0）
            if (event.serial != searchSerial) return;
            try {
                searchData(event.obj == null ? null : (AbsXml) event.obj);
            } catch (Exception e) {
                searchData(null);
            }
        } else if (event.type == RefreshEvent.TYPE_QUICK_SEARCH_WORD) {
            if (event.obj != null) {
                List<String> data = (List<String>) event.obj;
                searchWordAdapter.setNewData(data);
            }
        }
    }

    private void search(String title) {
        // 代际号自增：此后旧一轮的所有结果事件都作废
        final int serial = ++searchSerial;
        // 新一次搜索：丢弃上一轮缓存的 titleKey / 匹配分
        EpisodeMatcher.resetSearchCaches();
        cancel();
        showLoading();
        this.searchTitle = title;
        fenci();
        mGridView.setVisibility(View.INVISIBLE);
        mGridViewFilter.setVisibility(View.GONE);
        searchAdapter.setNewData(new ArrayList<>());
        searchAdapterFilter.setNewData(new ArrayList<>());

        spListAdapter.reset();
        resultVods.clear();
        searchFilterKey = "";
        isFilterMode = false;
        spNames.clear();
        rankHandler.removeCallbacksAndMessages(null);
        flushScheduled = false;
        pendingVods.clear();
        siteElapsed.clear();
        searchDeadlineReached = false;
        showAllFocused = false;
        if (streamFilter != null) {
            streamFilter.reset();
            updateHeaderText(0, 0, true);
        }
        searchStartAt = SystemClock.elapsedRealtime();
        // 先派发任务再挂截止（与 SearchActivity 一致）：避免旧轮完成事件在
        // “已挂截止、计数未重置”的窗口里删掉新轮截止并误杀新搜索
        boolean hasTasks = searchResult(serial);
        if (hasTasks) {
            rankHandler.postDelayed(deadlineRunnable, SEARCH_DEADLINE_MS);
        }
    }

    private ExecutorService searchExecutorService = null;
    private final AtomicInteger allRunCount = new AtomicInteger(0);
    /**
     * 搜索代际号：每次 search() 自增，随任务透传给 SourceViewModel，结果事件带回同一个号。
     * 只处理号相同（或未标记 = 0）的事件，旧一轮的迟到结果直接丢弃——原来快速重搜时
     * 旧轮的完成事件会扣减新一轮的计数、把搜索提前收尾。
     */
    private volatile int searchSerial = 0;

    private boolean searchResult(final int serial) {
        try {
            if (searchExecutorService != null) {
                searchExecutorService.shutdownNow();
                searchExecutorService = null;
                JsLoader.stopAll();
            }
        } catch (Throwable th) {
            th.printStackTrace();
        } finally {
            searchAdapter.setNewData(new ArrayList<>());
            searchAdapterFilter.setNewData(new ArrayList<>());
            allRunCount.set(0);
            searchTaskParams.clear();
        }
        searchExecutorService = Executors.newFixedThreadPool(SEARCH_POOL_SIZE);
        List<SourceBean> searchRequestList = new ArrayList<>();
        searchRequestList.addAll(ApiConfig.get().getSourceBeanList());
        // 优先派发高分非熔断站点，让最快可播源第一时间返回并验证通过
        java.util.Collections.sort(searchRequestList, (a, b) ->
                Double.compare(SiteQualityStore.score(b.getKey()), SiteQualityStore.score(a.getKey())));

        ArrayList<String> siteKey = new ArrayList<>();
        ArrayList<String> hots = new ArrayList<>();

        spListAdapter.setNewData(hots);
        spListAdapter.addData(getString(R.string.fs_show_all));
        for (SourceBean bean : searchRequestList) {
            if (!bean.isSearchable()) {
                continue;
            }
            if (mCheckSources != null && !mCheckSources.containsKey(bean.getKey())) {
                continue;
            }
            siteKey.add(bean.getKey());
            this.spNames.put(bean.getName(), bean.getKey());
        }
        List<String> queries = EpisodeMatcher.buildSearchQueries(searchTitle);
        if (queries.isEmpty()) queries.add(searchTitle);
        // 同一个站点 + 同一个查询只入池一次：重复任务只会挤占线程，不会带来新结果
        final ArrayList<String[]> tasks = new ArrayList<>();
        final java.util.HashSet<String> queued = new java.util.HashSet<>();
        for (final String q : queries) {
            for (final String key : siteKey) {
                if (queued.add(key + "\u0000" + q)) {
                    tasks.add(new String[]{key, q});
                }
            }
        }
        allRunCount.set(tasks.size());
        if (tasks.isEmpty()) {
            // 无可搜站点：立即给空态，不白等满 12s 截止
            if (!isFilterMode) showEmpty();
            return false;
        }
        for (final String[] task : tasks) {
            final Runnable job = new Runnable() {
                @Override
                public void run() {
                    try {
                        sourceViewModel.getSearch(task[0], task[1], serial);
                    } catch (Exception e) {
                        com.github.tvbox.osc.util.LOG.e("Fast search task failed for " + task[0] + ": " + e.getMessage());
                        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, serial));
                    }
                }
            };
            // V13：登记任务参数，供 onResume 恢复时用新代际号重发
            searchTaskParams.put(job, task);
            try {
                searchExecutorService.execute(job);
            } catch (RejectedExecutionException e) {
                searchTaskParams.remove(job);
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, serial));
            }
        }
        return true;
    }

    // 向过滤栏添加有结果的spname
    private String addWordAdapterIfNeed(String key) {
        try {
            String name = "";
            for (String n : spNames.keySet()) {
                if (key != null && key.equals(spNames.get(n))) {
                    name = n;
                }
            }
            if (name.isEmpty()) return key;

            List<String> names = spListAdapter.getData();
            for (int i = 0; i < names.size(); ++i) {
                if (name.equals(names.get(i))) {
                    return key;
                }
            }

            spListAdapter.addData(name);
            return key;
        } catch (Exception e) {
            return key;
        }
    }

    private void searchData(AbsXml absXml) {
        if (absXml != null && absXml.movie != null && absXml.movie.videoList != null && absXml.movie.videoList.size() > 0) {
            long elapsed = SystemClock.elapsedRealtime() - searchStartAt;
            for (Movie.Video video : absXml.movie.videoList) {
                if (video == null) continue;
                if (ContentSafetyFilter.isBlockedRecord(video.sourceKey, video.type, video.name)) continue;
                if (!EpisodeMatcher.isRelevantSearchResult(searchTitle, video.name)) continue;
                if (video.sourceKey != null && !siteElapsed.containsKey(video.sourceKey)) {
                    siteElapsed.put(video.sourceKey, elapsed);
                }
                pendingVods.add(video);
                if (!resultVods.containsKey(video.sourceKey)) {
                    resultVods.put(video.sourceKey, new ArrayList<Movie.Video>());
                }
                resultVods.get(video.sourceKey).add(video);
            }
            if (searchDeadlineReached) {
                flushPending();
            } else if (!flushScheduled) {
                flushScheduled = true;
                rankHandler.postDelayed(flushRunnable, FLUSH_DELAY_MS);
            }
        }

        int count = allRunCount.decrementAndGet();
        if (count < 0) {
            // 多出来的完成事件（被中断任务补发、或计数已被重置）：夹回 0，不重复收尾
            allRunCount.set(0);
            return;
        }
        if (count == 0) {
            // 全部站点返回：立即刷新缓冲，再通知筛选器搜索阶段完成
            flushPending();
            rankHandler.removeCallbacks(deadlineRunnable);
            if (streamFilter != null) {
                streamFilter.markSearchCompleted();
            }
            if (!isFilterMode && searchAdapter.getData().size() <= 0
                    && (streamFilter == null || !streamFilter.isProbing())) {
                showEmpty();
            }
            cancel();
        }
    }

    /**
     * 把缓冲的结果提交给流式可播探测筛选器；若当前处于“全部源”模式则直接并入列表显示，
     * “仅看可播”模式下等待后台探测回调逐条流式展示。
     */
    private void flushPending() {
        rankHandler.removeCallbacks(flushRunnable);
        flushScheduled = false;
        if (pendingVods.isEmpty()) return;
        List<Movie.Video> incoming = SourceRanker.rank(pendingVods, SearchResultMerger.VIDEO_KEYS,
                searchTitle, SiteQualityStore.quality(), siteElapsed);
        pendingVods.clear();

        if (streamFilter != null) {
            streamFilter.submit(incoming, searchTitle);
            if (streamFilter.isPlayableOnly()) {
                return;
            }
        }
        String lastKey = null;
        for (Movie.Video v : incoming) {
            if (v.sourceKey != null && !v.sourceKey.equals(lastKey)) {
                lastKey = addWordAdapterIfNeed(v.sourceKey);
            }
        }
        if (SearchResultMerger.merge(searchAdapter, mGridView, incoming, searchTitle, siteElapsed)) {
            showSuccess();
            if (!isFilterMode) mGridView.setVisibility(View.VISIBLE);
        }
        if (streamFilter != null) {
            updateHeaderText(streamFilter.getPlayableCount(), streamFilter.getTotalCount(), streamFilter.isProbing());
        }
    }

    private void openDetail(Movie.Video video) {
        Bundle bundle = new Bundle();
        bundle.putString("id", video.id);
        bundle.putString("sourceKey", video.sourceKey);
        if (streamFilter != null) {
            PlayableStreamFilter.Preloaded pre = streamFilter.getPreloaded(video);
            if (pre != null) {
                String token = SmartSourceResolver.putPreloadedVod(pre.vodInfo);
                if (token != null) bundle.putString(SmartSourceResolver.EXTRA_PRELOADED_TOKEN, token);
                if (pre.matchedFlag != null) bundle.putString(SmartSourceResolver.EXTRA_PREFERRED_FLAG, pre.matchedFlag);
            }
        }
        // 同名的其他站点按当前排序交给播放页，播放失败时自动换源
        // 候选列表在后台算（逐条标题正则解析很耗时），先占 token 立即进详情页，不卡主线程
        String candidateToken = PlaybackCandidates.reserveToken();
        bundle.putString(PlaybackCandidates.EXTRA_TOKEN, candidateToken);
        final List<Movie.Video> all = new ArrayList<>(searchAdapter.getData());
        all.addAll(pendingVods);
        final Movie.Video selected = video;
        new Thread(() -> {
            try {
                List<PlaybackCandidates.Candidate> list = PlaybackCandidates.compute(all, SearchResultMerger.VIDEO_KEYS, SearchResultMerger.VIDEO_ID, selected);
                PlaybackCandidates.fill(candidateToken, list);
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }).start();
        jumpActivity(DetailActivity.class, bundle);
    }

    private void cancel() {
        OkGo.getInstance().cancelTag("search");
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        rankHandler.removeCallbacksAndMessages(null);
        if (streamFilter != null) {
            streamFilter.destroy();
        }
        cancel();
        try {
            if (searchExecutorService != null) {
                searchExecutorService.shutdownNow();
                searchExecutorService = null;
                JsLoader.stopAll();
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        EventBus.getDefault().unregister(this);
    }
}
