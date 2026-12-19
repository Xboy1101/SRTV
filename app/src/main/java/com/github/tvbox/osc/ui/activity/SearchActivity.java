package com.github.tvbox.osc.ui.activity;

import android.app.Activity;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.DiffUtil;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.github.catvod.crawler.JsLoader;
import com.github.tvbox.osc.ui.tv.Motion;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.cache.SearchHistory;
import com.github.tvbox.osc.data.SearchPresenter;
import com.github.tvbox.osc.event.InputMsgEvent;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.event.ServerEvent;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.ui.adapter.PinyinAdapter;
import com.github.tvbox.osc.ui.adapter.SearchAdapter;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.dialog.RemoteDialog;
import com.github.tvbox.osc.ui.dialog.SearchCheckboxDialog;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.ui.tv.QRCodeGen;
import com.github.tvbox.osc.ui.tv.widget.CustomEditText;
import com.github.tvbox.osc.ui.tv.widget.SearchKeyboard;
import com.github.tvbox.osc.util.ContentSafetyFilter;
import com.github.tvbox.osc.util.EpisodeMatcher;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.PlayableStreamFilter;
import com.github.tvbox.osc.util.SearchHelper;
import com.github.tvbox.osc.util.SearchResultMerger;
import com.github.tvbox.osc.util.SettingsUtil;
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
import com.orhanobut.hawk.Hawk;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;
import com.yang.flowlayoutlibrary.FlowLayout;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import me.jessyan.autosize.utils.AutoSizeUtils;

/**
 * @author pj567
 * @date :2020/12/23
 * @description:
 */
public class SearchActivity extends BaseActivity {
    private LinearLayout llLayout;
    private TvRecyclerView mGridView;
    private TvRecyclerView mGridViewWord;
    private SourceViewModel sourceViewModel;
    private CustomEditText etSearch;
    private TextView tvSearch;
    private TextView tvClear;
    private View searchResultBar;
    private TextView tvSearchResultTitle;
    private TextView btnPlayableFilter;
    private PlayableStreamFilter streamFilter;
    private SearchKeyboard keyboard;
    private TextView tvAddress;
    private ImageView ivQRCode;
    private SearchAdapter searchAdapter;
    private PinyinAdapter wordAdapter;
    private String searchTitle = "";
    private long searchStartAt = 0;
    private final HashMap<String, Long> siteElapsed = new HashMap<>();
    private ImageView tvSearchCheckbox;
    private TextView filterBtn;

    private RelativeLayout searchTips;
    private FlowLayout tv_history;
    private LinearLayout llWord;

    private ImageView clearHistory;
    private SearchPresenter searchPresenter;

    private String sKey;
    public String keyword;

    private TextView tHotSearchText;
    private static ArrayList<String> hots = new ArrayList<>();
    private HashMap<String, String> mCheckSources = null;
    private SearchCheckboxDialog mSearchCheckboxDialog = null;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_search;
    }

    private static Boolean hasKeyBoard;

    @Override
    protected void init() {
        disableKeyboard(SearchActivity.this);
        initView();
        initViewModel();
        initData();
    }

    /*
     * 禁止软键盘
     * @param activity Activity
     */
    public static void disableKeyboard(Activity activity) {
        hasKeyBoard = false;
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
    }

    /*
     * 启用软键盘
     * @param activity Activity
     */
    public static void enableKeyboard(Activity activity) {
        hasKeyBoard = true;
        activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
    }

    public void openSystemKeyBoard() {
        InputMethodManager imm = (InputMethodManager) this.getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.showSoftInput(this.getCurrentFocus(), InputMethodManager.SHOW_FORCED);
    }

    public void hideSystemKeyBoard() {
        InputMethodManager imm = (InputMethodManager) this.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm.isActive()) {
            imm.hideSoftInputFromWindow(etSearch.getApplicationWindowToken(), InputMethodManager.RESULT_UNCHANGED_SHOWN);
        }
    }

    private boolean isKeyboardHidden() {
        final View rootView = getWindow().getDecorView().findViewById(android.R.id.content);
        Rect r = new Rect();
        rootView.getWindowVisibleDisplayFrame(r);
        return rootView.getBottom() == r.bottom;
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
            // 会被 refresh() 的 serial 检查丢弃，不再多扣一次计数、提前收尾并 cancel() 掉刚恢复的请求。
            // 恢复的任务必须用新号重发：原 Runnable 闭包里是旧号，直接重跑会全被丢弃、计数永远到不了 0，
            // 所以按 searchTaskParams 的映射新建 Runnable 重发。
            final int serial = ++searchSerial;
            allRunCount.set(pauseRunnable.size());
            if (sourceViewModel != null) {
                sourceViewModel.initExecutor();
                for (Runnable runnable : pauseRunnable) {
                    String[] kv = searchTaskParams.get(runnable);
                    if (kv != null) {
                        final String k = kv[0];
                        final String query = kv[1];
                        sourceViewModel.execute(new Runnable() {
                            @Override
                            public void run() {
                                sourceViewModel.getSearch(k, query, serial);
                            }
                        });
                    } else {
                        // 理论上到不了：searchExecutorService 只接 searchResult 提交的任务
                        sourceViewModel.execute(runnable);
                    }
                }
            }
            pauseRunnable.clear();
            pauseRunnable = null;
        }
    }

    private void initView() {
        EventBus.getDefault().register(this);
        llLayout = findViewById(R.id.llLayout);
        llWord = findViewById(R.id.llWord);
        etSearch = findViewById(R.id.etSearch);
        tvSearch = findViewById(R.id.tvSearch);
        tvSearchCheckbox = findViewById(R.id.tvSearchCheckbox);
        filterBtn = findViewById(R.id.filterBtn);
        tHotSearchText = findViewById(R.id.mHotSearch_text);
        searchTips = findViewById(R.id.search_tips);
        tv_history = findViewById(R.id.tv_history);
        clearHistory = findViewById(R.id.clear_history);
        tvClear = findViewById(R.id.tvClear);
        searchResultBar = findViewById(R.id.searchResultBar);
        tvSearchResultTitle = findViewById(R.id.tvSearchResultTitle);
        btnPlayableFilter = findViewById(R.id.btnPlayableFilter);
        streamFilter = new PlayableStreamFilter(new PlayableStreamFilter.Callback() {
            @Override
            public void onVerifiedPlayable(Movie.Video video) {
                if (!streamFilter.isPlayableOnly() || isFinishing()) return;
                List<Movie.Video> single = new ArrayList<>(1);
                single.add(video);
                if (SearchResultMerger.merge(searchAdapter, mGridView, single, searchTitle, siteElapsed, streamFilter)) {
                    showSearchResultsPane();
                }
            }

            @Override
            public void onProgressChanged(int playableCount, int totalCount, boolean probing) {
                updateSearchFilterHeader(playableCount, totalCount, probing);
            }

            @Override
            public void onAllFinished(int playableCount, int totalCount) {
                if (isFinishing()) return;
                if (streamFilter.isPlayableOnly() && playableCount == 0 && totalCount > 0) {
                    streamFilter.setPlayableOnly(false);
                    updateSearchFilterButton();
                    rebuildSearchList();
                    Toast.makeText(SearchActivity.this, R.string.fs_no_playable_tip, Toast.LENGTH_SHORT).show();
                } else if (searchAdapter.getData().isEmpty()) {
                    showEmpty();
                }
            }
        });
        updateSearchFilterButton();
        btnPlayableFilter.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) Motion.focusButton(v);
            else Motion.unfocus(v);
        });
        btnPlayableFilter.setOnClickListener(v -> {
            FastClickCheckUtil.check(v);
            streamFilter.setPlayableOnly(!streamFilter.isPlayableOnly());
            updateSearchFilterButton();
            rebuildSearchList();
        });
        tvAddress = findViewById(R.id.tvAddress);
        ivQRCode = findViewById(R.id.ivQRCode);
        mGridView = findViewById(R.id.mGridView);
        keyboard = findViewById(R.id.keyBoardRoot);
        mGridViewWord = findViewById(R.id.mGridViewWord);
        mGridViewWord.setHasFixedSize(true);
        mGridViewWord.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));
        wordAdapter = new PinyinAdapter();
        mGridViewWord.setAdapter(wordAdapter);


        wordAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                keyword = wordAdapter.getItem(position);
                String[] split = keyword.split("\uFEFF");
                keyword = split[split.length - 1];
                etSearch.setText(keyword);
                if (Hawk.get(HawkConfig.FAST_SEARCH_MODE, false)) {
                    cancelSuggestionRequests();
                    Bundle bundle = new Bundle();
                    bundle.putString("title", keyword);
                    refreshSearchHistory(keyword);
                    jumpActivity(FastSearchActivity.class, bundle);
                } else {
                    search(keyword);
                }
            }
        });
		//添加放大效果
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
                openSearchResultAt(itemView, position);
            }
        });
        mGridView.setHasFixedSize(true);
        // lite
        if (Hawk.get(HawkConfig.SEARCH_VIEW, 0) == 0)
            mGridView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 1, false));
            // with preview
        else
            mGridView.setLayoutManager(new V7GridLayoutManager(this.mContext, 4));
        searchAdapter = new SearchAdapter();
        searchAdapter.setQualityLabelProvider(video -> streamFilter == null ? "" : streamFilter.getQualityLabel(video));
        mGridView.setAdapter(searchAdapter);
        searchAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                openSearchResultAt(view, position);
            }
        });
        tvSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                if (!TextUtils.isEmpty(keyword)) {
                    if (Hawk.get(HawkConfig.FAST_SEARCH_MODE, false)) {
                        cancelSuggestionRequests();
                        Bundle bundle = new Bundle();
                        bundle.putString("title", keyword);
                        refreshSearchHistory(keyword);
                        jumpActivity(FastSearchActivity.class, bundle);
                    } else {
                        search(keyword);
                    }
                } else {
                    Toast.makeText(mContext, getString(R.string.search_input), Toast.LENGTH_SHORT).show();
                }
            }
        });
        tvClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                etSearch.setText("");
                restoreHotWords();
                cancel();
            }
        });

        this.etSearch.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            public void afterTextChanged(Editable s) {
                keyword = s.toString().trim();
                // 输入变化即作废上一轮站点搜索结果，右栏切回历史，中栏出联想词；
                // 真正搜站点只在点「搜索」或点联想词/热词时触发（Summer-Tv 模式）。
                ++searchSerial;
                cancel();
                if (streamFilter != null) streamFilter.destroy();
                if (searchResultBar != null) searchResultBar.setVisibility(View.GONE);
                showSuccess();
                tv_history.setVisibility(View.VISIBLE);
                searchTips.setVisibility(View.VISIBLE);
                llWord.setVisibility(View.VISIBLE);
                mGridView.setVisibility(View.GONE);
                if (TextUtils.isEmpty(keyword)) {
                    restoreHotWords();
                } else {
                    scheduleSuggestions();
                }
            }
        });
        etSearch.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (keyCode == KeyEvent.KEYCODE_ENTER) {
                    hideSystemKeyBoard();
                }
                return false;
            }
        });
        etSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
//                Toast.makeText(mContext,"点击",Toast.LENGTH_SHORT).show();
                if (!hasKeyBoard) enableKeyboard(SearchActivity.this);
                openSystemKeyBoard();//再次尝试拉起键盘
                SearchActivity.this.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            }
        });
        etSearch.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View view, int keyCode, KeyEvent keyEvent) {
                if (isKeyboardHidden()) {
                    if (keyEvent.getAction() == KeyEvent.ACTION_DOWN) {
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                                    .showSoftInput(etSearch, 0);
                            return false;
                        }
                    } else if (keyEvent.getAction() == KeyEvent.ACTION_UP) {
                        int len = etSearch.getText().length();
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                            // Avoid show ime keyboard bug
                            return true;
                        } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                            etSearch.focusSearch(View.FOCUS_DOWN).requestFocus();
                            return true;
                        } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && (len == 0 || etSearch.getSelectionStart() == len)) {
                            etSearch.focusSearch(View.FOCUS_RIGHT).requestFocus();
                            return true;
                        }
                    }
                }
                return false;
            }
        });
        clearHistory.setOnClickListener(v -> {
            searchPresenter.clearSearchHistory();
            initSearchHistory();
        });

        keyboard.setOnSearchKeyListener(new SearchKeyboard.OnSearchKeyListener() {
            @Override
            public void onSearchKey(int pos, String key) {
                // setText 会触发 afterTextChanged 防抖联想，这里不再直接 loadRec，免得一次按键发两遍请求
                if (pos > 1) {
                    String text = etSearch.getText().toString().trim();
                    text += key;
                    etSearch.setText(text);
                } else if (pos == 1) {
                    String text = etSearch.getText().toString().trim();
                    if (text.length() > 0) {
                        text = text.substring(0, text.length() - 1);
                        etSearch.setText(text);
                    }
                    if (text.length() == 0) {
                        restoreHotWords();
                    }
                } else if (pos == 0) {
                    // 原"远程搜索"键（需要局域网服务）已移除，改为一键清空
                    etSearch.setText("");
                    restoreHotWords();
                }
            }
        });
        setLoadSir(llLayout);
        this.sKey = (String) SettingsUtil.hkGet(HawkConfig.SEARCH_FILTER_KEY, "");
        String string;
        if (TextUtils.isEmpty(this.sKey)) {
            string = "全局搜索";
        } else if (this.sKey.equals("filter__home")) {
            string = "默认源: " + ApiConfig.get().getHomeSourceBean().getName();
        } else {
            SourceBean sourceBean = ApiConfig.get().getSource(this.sKey);
            string = sourceBean != null ? sourceBean.getName() : "全局搜索";
        }
        filterBtn.setSelected(true);//能动起来的关键代码
        filterBtn.setText(string);
        filterBtn.setOnClickListener(new View.OnClickListener() {

            @Override
            public void onClick(View view) {
                int i;
                List<SourceBean> requestList = new ArrayList<>(ApiConfig.get().getSourceBeanList());
                if (requestList.size() > 0) {
                    ArrayList<SourceBean> siteKey = new ArrayList<>();
                    for (SourceBean bean : requestList) {
                        if (!bean.isSearchable()) {
                            continue;
                        }
                        if (mCheckSources != null && !mCheckSources.containsKey(bean.getKey())) {
                            continue;
                        }
                        siteKey.add(bean);
                    }
                    SourceBean homeSource = ApiConfig.get().getHomeSourceBean();
                    SourceBean gs0 = new SourceBean();
                    gs0.setKey("filter__home");
                    gs0.setName("默认源: " + homeSource.getName());
                    siteKey.remove(homeSource);
                    siteKey.add(0, gs0);
                    SourceBean gs1 = new SourceBean();
                    gs1.setKey("");
                    gs1.setName("全局搜索");
                    siteKey.add(0, gs1);

                    if (TextUtils.isEmpty(sKey)) {
                        i = 0;
                    } else if (sKey.equals("filter__home")) {
                        i = 1;
                    } else {
                        SourceBean sourceBean = ApiConfig.get().getSource(sKey);
                        if (sourceBean != null) {
                            i = siteKey.indexOf(sourceBean);
                        } else {
                            i = -1;
                        }
                    }

                    SelectDialog<SourceBean> dialog = new SelectDialog<>(SearchActivity.this);
                    TvRecyclerView tvRecyclerView = dialog.findViewById(R.id.list);
                    int spanCount;
                    spanCount = (int) Math.floor(siteKey.size() / 10.0);
                    spanCount = Math.min(spanCount, 3);
                    tvRecyclerView.setLayoutManager(new V7GridLayoutManager(dialog.getContext(), spanCount + 1));
                    ConstraintLayout cl_root = dialog.findViewById(R.id.cl_root);
                    ViewGroup.LayoutParams clp = cl_root.getLayoutParams();
                    clp.width = AutoSizeUtils.mm2px(dialog.getContext(), 340 + 250 * spanCount);
                    dialog.setTip("搜索数据源");
                    dialog.setAdapter(tvRecyclerView, new SelectDialogAdapter.SelectDialogInterface<SourceBean>() {
                        @Override
                        public void click(SourceBean value, int pos) {
                            filterBtn.setText(value.getName());
                            sKey = value.getKey();
                            SettingsUtil.hkPut(HawkConfig.SEARCH_FILTER_KEY, sKey);
                            dialog.dismiss();
                            //search(wd)
                        }

                        @Override
                        public String getDisplay(SourceBean val) {
                            return val.getName();
                        }
                    }, new DiffUtil.ItemCallback<SourceBean>() {
                        @Override
                        public boolean areItemsTheSame(@NonNull @NotNull SourceBean oldItem, @NonNull @NotNull SourceBean newItem) {
                            return oldItem == newItem;
                        }

                        @Override
                        public boolean areContentsTheSame(@NonNull @NotNull SourceBean oldItem, @NonNull @NotNull SourceBean newItem) {
                            return oldItem.getKey().equals(newItem.getKey());
                        }
                    }, siteKey, i);
                    dialog.show();
                } else {
                    Toast.makeText(mContext, "无搜索源", Toast.LENGTH_SHORT).show();
                }
            }
        });

        tvSearchCheckbox.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                if (mSearchCheckboxDialog == null) {
                    List<SourceBean> allSourceBean = ApiConfig.get().getSourceBeanList();
                    List<SourceBean> searchAbleSource = new ArrayList<>();
                    for (SourceBean sourceBean : allSourceBean) {
                        if (sourceBean.isSearchable()) {
                            searchAbleSource.add(sourceBean);
                        }
                    }
                    mSearchCheckboxDialog = new SearchCheckboxDialog(SearchActivity.this, searchAbleSource, mCheckSources);
                }
                mSearchCheckboxDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override
                    public void onDismiss(DialogInterface dialog) {
                        dialog.dismiss();
                    }
                });
                mSearchCheckboxDialog.show();
            }
        });
    }

    private void refreshSearchHistory(String keyword2) {
        if (!this.searchPresenter.keywordsExist(keyword2)) {
            this.searchPresenter.addKeyWordsTodb(keyword2);
            initSearchHistory();
        }
    }

    private void initSearchHistory() {
        ArrayList<SearchHistory> searchHistory = this.searchPresenter.getSearchHistory();
        List<String> historyList = new ArrayList<>();
        for (SearchHistory history : searchHistory) {
            historyList.add(history.searchKeyWords);
        }
        Collections.reverse(historyList);
        tv_history.setViews(historyList, new FlowLayout.OnItemClickListener() {
            public void onItemClick(String content) {
                etSearch.setText(content);
                if (Hawk.get(HawkConfig.FAST_SEARCH_MODE, false)) {
                    cancelSuggestionRequests();
                    Bundle bundle = new Bundle();
                    bundle.putString("title", content);
                    refreshSearchHistory(content);
                    jumpActivity(FastSearchActivity.class, bundle);
                } else {
                    search(content);
                    //etSearch.setSelection(etSearch.getText().length());
                }
            }
        });
    }

    private void initViewModel() {
        sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
        searchPresenter = new SearchPresenter();
    }

    /** 联想防抖：停手这么久没新输入才请求，连续按键只查最后一版 */
    private static final long SUGGEST_DEBOUNCE_MS = 250;
    private final Handler suggestHandler = new Handler(Looper.getMainLooper());
    /** 联想代际号：慢返回的旧请求据此丢弃，不覆盖新输入的结果 */
    private volatile int suggestSerial = 0;
    /** 最近一次已发出的联想关键词，相同词不重复请求 */
    private String lastSuggestKey = "";
    private final Runnable suggestRunnable = new Runnable() {
        @Override
        public void run() {
            if (isFinishing()) return;
            String kw = keyword == null ? "" : keyword.trim();
            if (TextUtils.isEmpty(kw)) {
                restoreHotWords();
                return;
            }
            if (kw.equals(lastSuggestKey)) return;
            loadRec(kw);
        }
    };

    private void scheduleSuggestions() {
        suggestHandler.removeCallbacks(suggestRunnable);
        suggestHandler.postDelayed(suggestRunnable, SUGGEST_DEBOUNCE_MS);
    }

    /** 取消待触发+在途的联想请求（点搜索/点联想词/清空/销毁时调用） */
    private void cancelSuggestionRequests() {
        suggestHandler.removeCallbacks(suggestRunnable);
        ++suggestSerial;
        lastSuggestKey = "";
        try {
            OkGo.getInstance().cancelTag("search_rec");
        } catch (Throwable ignored) {
        }
    }

    /** 清空输入时恢复热词列表与「热门搜索」标题 */
    private void restoreHotWords() {
        cancelSuggestionRequests();
        if (tHotSearchText != null) tHotSearchText.setText("热门搜索");
        if (wordAdapter != null) {
            wordAdapter.setNewData(hots.isEmpty() ? fallbackHotWords() : hots);
        }
        if (mGridViewWord != null) mGridViewWord.smoothScrollToPosition(0);
    }

    /**
     * 拼音联想（Summer-Tv 同款）：每输一个字母查腾讯联想接口，
     * 右侧列表换成「猜你想搜」的片名，点片名才真正搜站点。
     */
    private void loadRec(final String key) {
        lastSuggestKey = key;
        final int serial = ++suggestSerial;
        try {
            OkGo.getInstance().cancelTag("search_rec");
        } catch (Throwable ignored) {
        }
        OkGo.<String>get("https://tv.aiseet.atianqi.com/i-tvbin/qtv_video/search/get_search_smart_box")
                .tag("search_rec")
                .params("format", "json")
                .params("page_num", 0)
                .params("page_size", 50)
                .params("key", key)
                .execute(new AbsCallback<String>() {
                    @Override
                    public void onSuccess(Response<String> response) {
                        // 只接受最新一轮、且输入框仍是这个词的结果
                        if (serial != suggestSerial || isFinishing()) return;
                        if (keyword == null || !key.equals(keyword.trim())) return;
                        try {
                            ArrayList<String> recs = new ArrayList<>();
                            JsonElement json = new Gson().fromJson(response.body(), JsonElement.class);
                            JsonArray groupDataArr = json.getAsJsonObject()
                                    .getAsJsonObject("data")
                                    .getAsJsonObject("search_data")
                                    .getAsJsonArray("vecGroupData")
                                    .get(0).getAsJsonObject()
                                    .getAsJsonArray("group_data");
                            for (JsonElement groupDataElement : groupDataArr) {
                                String keywordTxt = groupDataElement.getAsJsonObject()
                                        .getAsJsonObject("dtReportInfo")
                                        .getAsJsonObject("reportData")
                                        .get("keyword_txt").getAsString().trim();
                                if (!keywordTxt.isEmpty() && !recs.contains(keywordTxt)) {
                                    recs.add(keywordTxt);
                                }
                            }
                            tHotSearchText.setText("猜你想搜");
                            wordAdapter.setNewData(recs);
                            mGridViewWord.smoothScrollToPosition(0);
                        } catch (Throwable th) {
                            th.printStackTrace();
                        }
                    }

                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        return response.body() == null ? "" : response.body().string();
                    }
                });
    }

    private void initData() {
        showSuccess();
        mGridView.setVisibility(View.GONE);
        initCheckedSourcesForSearch();
        initSearchHistory();
        Intent intent = getIntent();
        if (intent != null && intent.hasExtra("title")) {
            String title = intent.getStringExtra("title");
            showLoading();
            if (Hawk.get(HawkConfig.FAST_SEARCH_MODE, false)) {
                Bundle bundle = new Bundle();
                bundle.putString("title", title);
                refreshSearchHistory(title);
                jumpActivity(FastSearchActivity.class, bundle);
            } else {
                search(title);
            }
        }
        // 加载热词：腾讯旧热搜接口 node.video.qq.com/x/api/hot_search 已 404，
        // 改用豆瓣 Rexxar 热播（与首页 DoubanCatalog 同源），先垫兜底词保证不空白。
        if (!hots.isEmpty()) {
            if (TextUtils.isEmpty(keyword)) wordAdapter.setNewData(hots);
            return;
        }
        if (TextUtils.isEmpty(keyword)) wordAdapter.setNewData(fallbackHotWords());
        loadHotWords();
    }

    /** 内置兜底热词：热词接口全挂时也不让「热门搜索」空白 */
    private static ArrayList<String> fallbackHotWords() {
        return rankedHotWords(Arrays.asList(
                "庆余年", "狂飙", "繁花", "三体", "哪吒之魔童闹海",
                "流浪地球2", "唐朝诡事录", "长安的荔枝", "漂白", "无忧渡"));
    }

    /** 给热词加名次前缀（点击时按 \uFEFF 切回片名，与上游一致） */
    private static ArrayList<String> rankedHotWords(List<String> titles) {
        List<String> emoji;
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.N)
            emoji = Arrays.asList(" ❶ ", " ❷ ", " ❸ ", " ❹ ", " ❺ ", " ❻ ", " ❼ ", " ❽ ", " ❾ ", " ❿ ",
                    " ⑪ ", " ⑫ ", " ⑬ ", " ⑭ ", " ⑮ ", " ⑯ ", " ⑰ ", " ⑱ ", " ⑲ ", " ⑳ ");
        else
            emoji = Arrays.asList("\uD83E\uDD47", "\uD83E\uDD48", "\uD83E\uDD49", " ❹ ", " ❺ ", " ❻ ", " ❼ ", " ❽ ", " ❾ ", " ❿ ",
                    " ⑪ ", " ⑫ ", " ⑬ ", " ⑭ ", " ⑮ ", " ⑯ ", " ⑰ ", " ⑱ ", " ⑲ ", " ⑳ ");
        ArrayList<String> ranked = new ArrayList<>();
        for (String title : titles) {
            if (title == null) continue;
            String t = title.trim();
            if (t.isEmpty() || ranked.size() >= emoji.size()) continue;
            boolean dup = false;
            for (String r : ranked) {
                if (r.endsWith("\uFEFF" + t)) { dup = true; break; }
            }
            if (!dup) ranked.add(emoji.get(ranked.size()) + "\uFEFF" + t);
        }
        return ranked;
    }

    /** 豆瓣热播电视剧+电影各取 10 条交错成热词；两路都失败就保留兜底词 */
    private void loadHotWords() {
        final List<String> tvTitles = new ArrayList<>();
        final List<String> movieTitles = new ArrayList<>();
        final AtomicInteger pending = new AtomicInteger(2);
        fetchDoubanHot("tv", "电视剧", tvTitles, pending, movieTitles);
        fetchDoubanHot("movie", "", movieTitles, pending, tvTitles);
    }

    private void fetchDoubanHot(final String kind, String tags, final List<String> sink,
                                final AtomicInteger pending, final List<String> other) {
        String url = "https://m.douban.com/rexxar/api/v2/" + kind + "/recommend?start=0&count=20&sort=U"
                + (tags.isEmpty() ? "" : "&tags=" + android.net.Uri.encode(tags));
        OkGo.<String>get(url)
                .tag("hot_search")
                .headers("User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36")
                .headers("Referer", "https://m.douban.com/movie/")
                .execute(new AbsCallback<String>() {
                    @Override
                    public void onSuccess(Response<String> response) {
                        try {
                            JsonObject root = JsonParser.parseString(response.body()).getAsJsonObject();
                            JsonArray items = root.getAsJsonArray("items");
                            if (items != null) {
                                for (JsonElement ele : items) {
                                    if (!ele.isJsonObject()) continue;
                                    JsonElement title = ele.getAsJsonObject().get("title");
                                    if (title != null && !title.isJsonNull()) {
                                        String t = title.getAsString().trim();
                                        if (!t.isEmpty() && !sink.contains(t)) sink.add(t);
                                    }
                                    if (sink.size() >= 10) break;
                                }
                            }
                        } catch (Throwable th) {
                            th.printStackTrace();
                        }
                        finishHotWords(pending, sink, other, kind);
                    }

                    @Override
                    public void onError(Response<String> response) {
                        super.onError(response);
                        finishHotWords(pending, sink, other, kind);
                    }

                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        return response.body() == null ? "" : response.body().string();
                    }
                });
    }

    private void finishHotWords(AtomicInteger pending, List<String> sink, List<String> other, String kind) {
        if (pending.decrementAndGet() != 0 || isFinishing()) return;
        // 电视剧与电影交错，凑满 20 条
        List<String> tv = "tv".equals(kind) ? sink : other;
        List<String> movie = "tv".equals(kind) ? other : sink;
        List<String> merged = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            if (i < tv.size()) merged.add(tv.get(i));
            if (i < movie.size()) merged.add(movie.get(i));
        }
        if (merged.isEmpty()) return; // 接口全挂：保留已垫上的兜底词，下次进页面再试
        hots = rankedHotWords(merged);
        // 用户已经在输字看联想了就别覆盖，等他清空时 restoreHotWords 会用上
        if (TextUtils.isEmpty(keyword) && wordAdapter != null) {
            tHotSearchText.setText("热门搜索");
            wordAdapter.setNewData(hots);
            mGridViewWord.smoothScrollToPosition(0);
        }
    }

    private void refreshQRCode() {
        String address = ControlManager.get().getAddress(false);
        tvAddress.setText(String.format("远程搜索使用手机/电脑扫描下面二维码或者直接浏览器访问地址\n%s", address));
        ivQRCode.setImageBitmap(QRCodeGen.generateBitmap(address, 300, 300));
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void server(ServerEvent event) {
        if (event.type == ServerEvent.SERVER_SEARCH) {
            String title = (String) event.obj;
            showLoading();
            if (Hawk.get(HawkConfig.FAST_SEARCH_MODE, false)) {
                Bundle bundle = new Bundle();
                bundle.putString("title", title);
                refreshSearchHistory(title);
                jumpActivity(FastSearchActivity.class, bundle);
            } else {
                search(title);
            }
        }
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
        }
    }

    private void initCheckedSourcesForSearch() {
        mCheckSources = SearchHelper.getSourcesForSearch();
    }

    private void updateSearchFilterButton() {
        if (btnPlayableFilter == null || streamFilter == null) return;
        boolean playableOnly = streamFilter.isPlayableOnly();
        btnPlayableFilter.setActivated(playableOnly);
        btnPlayableFilter.setText(playableOnly ? R.string.fs_filter_playable : R.string.fs_filter_all);
    }

    private void updateSearchFilterHeader(int playableCount, int totalCount, boolean probing) {
        if (tvSearchResultTitle == null || streamFilter == null) return;
        if (streamFilter.isPlayableOnly()) {
            tvSearchResultTitle.setText(probing
                    ? getString(R.string.fs_results_probing, playableCount)
                    : getString(R.string.fs_results_playable, playableCount));
        } else {
            tvSearchResultTitle.setText(getString(R.string.fs_results_all, totalCount));
        }
    }

    private void showSearchResultsPane() {
        showSuccess();
        tv_history.setVisibility(View.GONE);
        searchTips.setVisibility(View.GONE);
        llWord.setVisibility(View.GONE);
        if (searchResultBar != null) searchResultBar.setVisibility(View.VISIBLE);
        mGridView.setVisibility(View.VISIBLE);
    }

    private long lastResultOpenAt = 0L;

    private void openSearchResultAt(View view, int position) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastResultOpenAt < 450L) return;
        if (position < 0 || position >= searchAdapter.getData().size()) return;
        Movie.Video video = searchAdapter.getData().get(position);
        if (video == null) return;
        lastResultOpenAt = now;
        if (view != null) FastClickCheckUtil.check(view);
        try {
            if (sourceViewModel != null) {
                pauseRunnable = sourceViewModel.shutdownNow();
                JsLoader.stopAll();
                sourceViewModel.destroyExecutor();
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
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
        SearchResultMerger.putCandidatesAsync(bundle, new ArrayList<>(searchAdapter.getData()), video);
        jumpActivity(DetailActivity.class, bundle);
    }

    private void rebuildSearchList() {
        if (streamFilter == null) return;
        List<Movie.Video> source = streamFilter.isPlayableOnly()
                ? streamFilter.getVerifiedItems()
                : streamFilter.getAllItems();
        List<Movie.Video> ranked = SearchResultMerger.rankWithQuality(source,
                searchTitle, SiteQualityStore.quality(), siteElapsed,
                streamFilter.isPlayableOnly() ? streamFilter : null);
        searchAdapter.setNewData(ranked);
        if (!ranked.isEmpty()) {
            showSearchResultsPane();
        } else if (!streamFilter.isProbing()) {
            showEmpty();
        }
        updateSearchFilterHeader(streamFilter.getPlayableCount(), streamFilter.getTotalCount(), streamFilter.isProbing());
    }

    /** 与 FastSearchActivity 一致的搜索截止：到时丢弃未开始的任务，不再无限等 */
    private static final long SEARCH_DEADLINE_MS = 20000;
    private final Handler deadlineHandler = new Handler(Looper.getMainLooper());
    private final Runnable deadlineRunnable = new Runnable() {
        @Override
        public void run() {
            LOG.i("搜索截止（" + SEARCH_DEADLINE_MS + "ms）：丢弃未开始的任务并取消在途请求");
            try {
                sourceViewModel.shutdownNow();
            } catch (Throwable ignored) {
            }
            try {
                OkGo.getInstance().cancelTag("search");
            } catch (Throwable ignored) {
            }
            SiteQualityStore.flush();
            if (streamFilter != null) {
                streamFilter.markSearchCompleted();
            }
        }
    };

    private void search(String title) {
        // 真正搜站点时联想请求作废，免得慢返回盖掉结果区
        cancelSuggestionRequests();
        // 代际号自增：此后旧一轮的所有结果事件都作废
        final int serial = ++searchSerial;
        // 新一次搜索：先把上一轮节流中的质量记录落盘，再丢弃上一轮标题缓存
        SiteQualityStore.flush();
        EpisodeMatcher.resetSearchCaches();
        cancel();
        showLoading();
        this.searchTitle = title;
        searchStartAt = SystemClock.elapsedRealtime();
        siteElapsed.clear();
        mGridView.setVisibility(View.GONE);
        if (searchResultBar != null) searchResultBar.setVisibility(View.VISIBLE);
        searchAdapter.setNewData(new ArrayList<>());
        if (streamFilter != null) {
            streamFilter.reset();
            updateSearchFilterHeader(0, 0, true);
        }
        refreshSearchHistory(title);
        boolean hasTasks = searchResult(serial);
        deadlineHandler.removeCallbacks(deadlineRunnable);
        if (hasTasks) {
            deadlineHandler.postDelayed(deadlineRunnable, SEARCH_DEADLINE_MS);
        }
    }

    private AtomicInteger allRunCount = new AtomicInteger(0);
    /** 搜索代际号：每次 search() 自增，旧一轮的迟到结果据此丢弃（见 FastSearchActivity 同名注释） */
    private volatile int searchSerial = 0;

    private boolean searchResult(final int serial) {
        try {
            sourceViewModel.initExecutor();
        } catch (Throwable th) {
            th.printStackTrace();
        } finally {
            searchAdapter.setNewData(new ArrayList<>());
            allRunCount.set(0);
            searchTaskParams.clear();
        }

        List<SourceBean> searchRequestList = new ArrayList<>();

        boolean equals = this.sKey.equals("filter__home");
        if (equals) {
            SourceBean home = ApiConfig.get().getHomeSourceBean();
            if (home.isSearchable()) {
                searchRequestList.add(home);
            } else {
                Toast.makeText(mContext, "当前源不支持搜索,自动切换到全局搜索", Toast.LENGTH_SHORT).show();
                searchRequestList.addAll(ApiConfig.get().getSourceBeanList());
            }
        } else if (TextUtils.isEmpty(sKey) || ApiConfig.get().getSource(sKey) == null) {
            searchRequestList.addAll(ApiConfig.get().getSourceBeanList());
            // 与 FastSearchActivity 一致：高分站点优先派发。搜索池只有 12 线程、
            // type-3 单站最长占 10 秒，按配置原序派发时排后面的好源根本轮不到就到截止了。
            Collections.sort(searchRequestList, (a, b) ->
                    Double.compare(SiteQualityStore.score(b.getKey()), SiteQualityStore.score(a.getKey())));
            SourceBean home = ApiConfig.get().getHomeSourceBean();
            searchRequestList.remove(home);
            searchRequestList.add(0, home);
        } else {
            searchRequestList.add(ApiConfig.get().getSource(sKey));
        }

        ArrayList<String> siteKey = new ArrayList<>();
        for (SourceBean bean : searchRequestList) {
            if (!bean.isSearchable()) {
                continue;
            }
            if (!equals && mCheckSources != null && !mCheckSources.containsKey(bean.getKey())) {
                continue;
            }
            siteKey.add(bean.getKey());
        }
        if (siteKey.size() <= 0) {
            Toast.makeText(mContext, getString(R.string.search_site), Toast.LENGTH_SHORT).show();
            // 无可搜站点：立即给空态，不白等满 12s 截止
            showEmpty();
            return false;
        }
        List<String> queries = EpisodeMatcher.buildSearchQueries(searchTitle);
        if (queries.isEmpty()) queries.add(searchTitle);
        allRunCount.set(siteKey.size() * queries.size());
        for (final String q : queries) {
            for (final String key : siteKey) {
                final Runnable task = new Runnable() {
                    @Override
                    public void run() {
                        try {
                            sourceViewModel.getSearch(key, q, serial);
                        } catch (Exception e) {
                            LOG.e("Search task failed for " + key + ": " + e.getMessage());
                            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, serial));
                        }
                    }
                };
                // V13：登记任务参数，供 onResume 恢复时用新代际号重发
                searchTaskParams.put(task, new String[]{key, q});
                try {
                    sourceViewModel.execute(task);
                } catch (RejectedExecutionException e) {
                    searchTaskParams.remove(task);
                    EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, serial));
                }
            }
        }
        return true;
    }

    private void searchData(AbsXml absXml) {
        if (absXml != null && absXml.movie != null && absXml.movie.videoList != null && absXml.movie.videoList.size() > 0) {
            List<Movie.Video> data = new ArrayList<>();
            long elapsed = SystemClock.elapsedRealtime() - searchStartAt;
            for (Movie.Video video : absXml.movie.videoList) {
                if (video == null) continue;
                if (ContentSafetyFilter.isBlockedRecord(video.sourceKey, video.type, video.name)) continue;
                if (!EpisodeMatcher.isRelevantSearchResult(searchTitle, video.name)) continue;
                data.add(video);
                if (video.sourceKey != null && !siteElapsed.containsKey(video.sourceKey)) {
                    siteElapsed.put(video.sourceKey, elapsed);
                }
            }
            if (!data.isEmpty()) {
                if (streamFilter != null) {
                    streamFilter.submit(data, searchTitle);
                }
                if (streamFilter == null || !streamFilter.isPlayableOnly()) {
                    if (SearchResultMerger.merge(searchAdapter, mGridView, data, searchTitle, siteElapsed)) {
                        showSearchResultsPane();
                    }
                }
            }
        }

        int count = allRunCount.decrementAndGet();
        if (count < 0) {
            allRunCount.set(0);
            return;
        }
        if (count == 0) {
            if (streamFilter != null) {
                streamFilter.markSearchCompleted();
            }
            if (searchAdapter.getData().size() <= 0 && (streamFilter == null || !streamFilter.isProbing())) {
                showEmpty();
            }
            cancel();
        }
    }

    private void cancel() {
        OkGo.getInstance().cancelTag("search");
        deadlineHandler.removeCallbacks(deadlineRunnable);
    }

    @Override
    protected void onDestroy() {
        cancelSuggestionRequests();
        try {
            OkGo.getInstance().cancelTag("hot_search");
        } catch (Throwable ignored) {
        }
        super.onDestroy();
        if (streamFilter != null) {
            streamFilter.destroy();
        }
        cancel();
        try {
            if (sourceViewModel != null) {
                sourceViewModel.shutdownNow();
                sourceViewModel.destroyExecutor();
                JsLoader.stopAll();
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        EventBus.getDefault().unregister(this);
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onInputMsgEvent(InputMsgEvent inputMsgEvent) {
        etSearch.setFocusableInTouchMode(true);
        etSearch.requestFocus();
        etSearch.setText(inputMsgEvent.getText());
        search(inputMsgEvent.getText());
    }
}
