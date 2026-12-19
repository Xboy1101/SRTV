package com.github.tvbox.osc.viewmodel;

import android.text.TextUtils;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;

import com.github.catvod.crawler.JsLoader;
import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.AbsJson;
import com.github.tvbox.osc.bean.AbsSortJson;
import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.CategoryRequestUrl;
import com.github.tvbox.osc.util.CategoryOrganizer;
import com.github.tvbox.osc.util.MovieRecommendationMerger;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.thunder.Thunder;
import com.github.tvbox.osc.util.urlhttp.OkHttpUtil;
import com.github.tvbox.osc.util.FileUtils;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import com.orhanobut.hawk.Hawk;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;

import org.apache.commons.lang3.BooleanUtils;
import org.greenrobot.eventbus.EventBus;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;


/**
 * @author pj567
 * @date :2020/12/18
 * @description:
 */
public class SourceViewModel extends ViewModel {
    public MutableLiveData<AbsSortXml> sortResult;
    public MutableLiveData<AbsXml> listResult;
    /** 分类列表加载失败：1=普通网络/解析失败，2=超时。空列表仍通过 listResult 表达。 */
    public MutableLiveData<Integer> listError;
    public MutableLiveData<AbsXml> searchResult;
    public MutableLiveData<AbsXml> quickSearchResult;
    public MutableLiveData<AbsXml> detailResult;
    public MutableLiveData<JSONObject> playResult;
    private ExecutorService searchExecutorService;
    public Gson gson;

    /** 与 FastSearchActivity.SEARCH_POOL_SIZE 保持一致（SearchActivity 走这个池） */
    private static final int SEARCH_POOL_SIZE = 12;

    public void initExecutor() {
        if (searchExecutorService != null) {
            searchExecutorService.shutdownNow();
            searchExecutorService = null;
            JsLoader.stopAll();
        }
        searchExecutorService = Executors.newFixedThreadPool(SEARCH_POOL_SIZE);
    }

    public void execute(Runnable runnable) {
        if (searchExecutorService != null) {
            searchExecutorService.execute(runnable);
        }
    }

    public List<Runnable> shutdownNow() {
        return searchExecutorService == null ? new ArrayList<>() : searchExecutorService.shutdownNow();
    }

    public void destroyExecutor() {
        if (searchExecutorService != null) {
            searchExecutorService = null;
        }
    }

    public SourceViewModel() {
        sortResult = new MutableLiveData<>();
        listResult = new MutableLiveData<>();
        listError = new MutableLiveData<>();
        searchResult = new MutableLiveData<>();
        quickSearchResult = new MutableLiveData<>();
        detailResult = new MutableLiveData<>();
        playResult = new MutableLiveData<>();
        gson=new Gson();
    }

    public static final ExecutorService spThreadPool = Executors.newSingleThreadExecutor();

    //homeContent缓存，最多存储5个sourceKey的AbsSortXml对象
    private static final Map<String, AbsSortXml> sortCache = Collections.synchronizedMap(new LinkedHashMap<String, AbsSortXml>(5, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Entry<String, AbsSortXml> eldest) {
            return size() > 5;
        }
    });
    private final AtomicLong listRequestSerial = new AtomicLong();
    private final Object listRequestTag = new Object();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ExecutorService activeCategoryExecutor;
    private final ScheduledExecutorService categoryTimer = Executors.newSingleThreadScheduledExecutor();
    private Future<?> activeCategoryFuture;
    private ScheduledFuture<?> activeCategoryTimeout;
    // homeContent
    public void getSort(final String sourceKey) {
        LOG.i("echo--getSort-start");
        if (sourceKey == null) {
            sortResult.postValue(null);
            return;
        }

        // 优先检查缓存
        int homeRec = Hawk.get(HawkConfig.HOME_REC, 0);
        String configIdentity = ApiConfig.get().getConfigRevision() + "#"
                + Hawk.get(HawkConfig.API_URL, "") + "#"
                + String.valueOf(ApiConfig.get().getSource(sourceKey) == null ? "" : ApiConfig.get().getSource(sourceKey).getApi()) + "#"
                + String.valueOf(ApiConfig.get().getSource(sourceKey) == null ? "" : ApiConfig.get().getSource(sourceKey).getExt());
        String sortCacheKey = MD5.encode(configIdentity) + "#" + sourceKey + "#" + homeRec;
        AbsSortXml cached = sortCache.get(sortCacheKey);
        if (cached != null) {
            LOG.i("echo--getSort-cached--"+sourceKey);
            boolean shouldUseCache = (homeRec != 1) || (cached.videoList != null && !cached.videoList.isEmpty());
            if (shouldUseCache) {
                sortResult.postValue(cached);
                return;
            }
        }

        SourceBean sourceBean = ApiConfig.get().getSource(sourceKey);
        if (sourceBean == null) {
            LOG.e("getSort source not found: " + sourceKey);
            sortResult.postValue(null);
            return;
        }
        // 磁盘缓存（stale-while-revalidate）：冷启动先用上次的首页数据秒开，
        // 6 小时内直接用缓存不再抓站；过期则先展示旧数据、后台刷新写回磁盘。
        // 此前只有内存缓存，进程被杀后每次冷启动都要重跑 homeContent（爬虫源可达数秒~20 秒）。
        final SourceBean diskSource = sourceBean;
        final String diskKey = sortCacheKey;
        spThreadPool.execute(() -> {
            boolean stalePosted = false;
            try {
                File cacheFile = homeCacheFile(diskKey);
                String body = readHomeCache(cacheFile);
                if (body != null) {
                    AbsSortXml diskCached = parseHomeBody(diskSource, body);
                    if (diskCached != null && diskCached.classes != null
                            && diskCached.classes.sortList != null && !diskCached.classes.sortList.isEmpty()) {
                        sortCache.put(diskKey, diskCached);
                        sortResult.postValue(diskCached);
                        stalePosted = true;
                        long age = System.currentTimeMillis() - cacheFile.lastModified();
                        if (age >= 0 && age < HOME_CACHE_TTL_MS) {
                            LOG.i("echo--getSort-disk-cached--" + sourceKey);
                            return;
                        }
                    }
                }
            } catch (Throwable th) {
                th.printStackTrace();
            }
            fetchSort(diskSource, diskKey, stalePosted);
        });
    }

    /** 首页磁盘缓存有效期：期内冷启动不再抓站，过期后台刷新 */
    private static final long HOME_CACHE_TTL_MS = 6L * 60 * 60 * 1000;

    private File homeCacheFile(String sortCacheKey) {
        File dir = new File(App.getInstance().getCacheDir(), "home-sort");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, MD5.encode(sortCacheKey) + ".txt");
    }

    private String readHomeCache(File file) {
        if (file == null || !file.exists() || file.length() == 0 || file.length() > 8L * 1024 * 1024) return null;
        try (FileInputStream in = new FileInputStream(file);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable th) {
            th.printStackTrace();
            return null;
        }
    }

    private void writeHomeCache(String sortCacheKey, String body) {
        if (body == null || body.isEmpty()) return;
        // 写盘放后台线程，不阻塞首页数据回调
        spThreadPool.execute(() -> {
            try {
                File file = homeCacheFile(sortCacheKey);
                File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(body.getBytes(StandardCharsets.UTF_8));
                }
                if (!tmp.renameTo(file)) {
                    try (FileOutputStream out = new FileOutputStream(file)) {
                        out.write(body.getBytes(StandardCharsets.UTF_8));
                    }
                    tmp.delete();
                }
            } catch (Throwable th) {
                th.printStackTrace();
            }
        });
    }

    /** 解析缓存的首页原始响应；HOME_REC 时尽量从原文里带出推荐列表 */
    private AbsSortXml parseHomeBody(SourceBean sourceBean, String body) {
        AbsSortXml sortXml = sourceBean.getType() == 0 ? sortXml(null, body) : sortJson(null, body);
        if (sortXml != null && Hawk.get(HawkConfig.HOME_REC, 0) == 1
                && (sortXml.videoList == null || sortXml.videoList.isEmpty())
                && sourceBean.getType() != 0) {
            AbsXml absXml = json(null, body, sourceBean.getKey());
            if (absXml != null && absXml.movie != null && absXml.movie.videoList != null
                    && !absXml.movie.videoList.isEmpty()) {
                sortXml.videoList = absXml.movie.videoList;
            }
        }
        return sortXml;
    }

    private void fetchSort(final SourceBean sourceBean, final String sortCacheKey, final boolean stalePosted) {
        final int type = sourceBean.getType();
        if (type == 3) {
            Runnable waitResponse = new Runnable() {
                @Override
                public void run() {
                    ExecutorService executor = Executors.newSingleThreadExecutor();
                    Future<String> future = executor.submit(new Callable<String>() {
                        @Override
                        public String call() throws Exception {
                            Spider sp = ApiConfig.get().getCSP(sourceBean);
                            return sp.homeContent(true);
                        }
                    });
                    String sortJson = null;
                    try {
                        sortJson = future.get(20, TimeUnit.SECONDS);
                    } catch (TimeoutException e) {
                        e.printStackTrace();
                        future.cancel(true);
                    } catch (InterruptedException | ExecutionException e) {
                        e.printStackTrace();
                    } finally {
                        if (sortJson != null) {
                            writeHomeCache(sortCacheKey, sortJson);
                            final AbsSortXml sortXml = sortJson(sortResult, sortJson);
                            if (sortXml != null && Hawk.get(HawkConfig.HOME_REC, 0) == 1) {
                                AbsXml absXml = json(null, sortJson, sourceBean.getKey());
                                if (absXml != null && absXml.movie != null && absXml.movie.videoList != null && absXml.movie.videoList.size() > 0) {
                                    sortXml.videoList = absXml.movie.videoList;
                                    sortResult.postValue(sortXml);
                                    sortCache.put(sortCacheKey, sortXml);
                                } else {
                                    getHomeRecList(sourceBean, null, new HomeRecCallback() {
                                        @Override
                                        public void done(List<Movie.Video> videos) {
                                            sortXml.videoList = videos;
                                            sortResult.postValue(sortXml);
                                            sortCache.put(sortCacheKey, sortXml);
                                        }
                                    });
                                }
                            } else {
                                sortResult.postValue(sortXml);
                                sortCache.put(sortCacheKey, sortXml);
                            }
                        } else if (!stalePosted) {
                            sortResult.postValue(null);
                        }
                        try {
                            executor.shutdown();
                        } catch (Throwable th) {
                            th.printStackTrace();
                        }
                    }
                }
            };
            spThreadPool.execute(waitResponse);
        } else if (type == 0 || type == 1) {
            OkGo.<String>get(sourceBean.getApi())
                    .tag(sourceBean.getKey() + "_sort")
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            writeHomeCache(sortCacheKey, response.body());
                            AbsSortXml sortXml = null;
                            if (type == 0) {
                                String xml = response.body();
                                sortXml = sortXml(sortResult, xml);
                            } else if (type == 1) {
                                String json = response.body();
                                sortXml = sortJson(sortResult, json);
                            }
                            if (sortXml != null && Hawk.get(HawkConfig.HOME_REC, 0) == 1 && sortXml.list != null && sortXml.list.videoList != null && sortXml.list.videoList.size() > 0) {
                                ArrayList<String> ids = new ArrayList<>();
                                for (Movie.Video vod : sortXml.list.videoList) {
                                    ids.add(vod.id);
                                }
                                final AbsSortXml finalSortXml = sortXml;
                                getHomeRecList(sourceBean, ids, new HomeRecCallback() {
                                    @Override
                                    public void done(List<Movie.Video> videos) {
                                        finalSortXml.videoList = videos;
                                        sortResult.postValue(finalSortXml);
                                        sortCache.put(sortCacheKey, finalSortXml);
                                    }
                                });
                            } else {
                                sortResult.postValue(sortXml);
                                sortCache.put(sortCacheKey, sortXml);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            if (!stalePosted) sortResult.postValue(null);
                        }
                    });
        } else if (type == 4) {
            final SourceBean sortSite = sourceBean;
            final String sortKey = sortCacheKey;
            withFixedExtend(sourceBean.getExt(), new ExtendReady() {
                @Override
                public void onReady(String extend) {
                    sendSortRequest(sortSite, sortKey, extend, stalePosted);
                }
            });
        } else if (!stalePosted) {
            sortResult.postValue(null);
        }
    }

    /** type 4 的分类请求（从 getSort 抽出：extend 就绪后再发，主线程不再等 5 秒） */
    private void sendSortRequest(final SourceBean sourceBean, final String sortCacheKey, String extend, final boolean stalePosted) {
            OkGo.<String>get(sourceBean.getApi())
                    .tag(sourceBean.getKey() + "_sort")
                    .params("filter", "true")
                    .params("extend", extend)
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            String sortJson = response.body();
                            if (sortJson != null) {
                                writeHomeCache(sortCacheKey, sortJson);
                                final AbsSortXml sortXml = sortJson(sortResult, sortJson);
                                if (sortXml != null && Hawk.get(HawkConfig.HOME_REC, 0) == 1) {
                                    AbsXml absXml = json(null, sortJson, sourceBean.getKey());
                                    if (absXml != null && absXml.movie != null && absXml.movie.videoList != null && absXml.movie.videoList.size() > 0) {
                                        sortXml.videoList = absXml.movie.videoList;
                                        sortResult.postValue(sortXml);
                                        sortCache.put(sortCacheKey, sortXml);
                                    } else {
                                        getHomeRecList(sourceBean, null, new HomeRecCallback() {
                                            @Override
                                            public void done(List<Movie.Video> videos) {
                                                sortXml.videoList = videos;
                                                sortResult.postValue(sortXml);
                                                sortCache.put(sortCacheKey, sortXml);
                                            }
                                        });
                                    }
                                } else {
                                    sortResult.postValue(sortXml);
                                    sortCache.put(sortCacheKey, sortXml);
                                }
                            } else if (!stalePosted) {
                                sortResult.postValue(null);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            if (!stalePosted) sortResult.postValue(null);
                        }
                    });
    }
    // categoryContent
    public void cancelActiveListRequest() {
        listRequestSerial.incrementAndGet();
        if (activeCategoryFuture != null) activeCategoryFuture.cancel(true);
        if (activeCategoryExecutor != null) activeCategoryExecutor.shutdownNow();
        if (activeCategoryTimeout != null) activeCategoryTimeout.cancel(false);
        OkGo.getInstance().cancelTag(listRequestTag);
    }

    public void getList(MovieSort.SortData sortData, int page) {
        final long requestSerial = listRequestSerial.incrementAndGet();
        mainHandler.post(() -> {
            if (listRequestSerial.get() == requestSerial) listError.setValue(null);
        });
        if (activeCategoryFuture != null) activeCategoryFuture.cancel(true);
        if (activeCategoryExecutor != null) activeCategoryExecutor.shutdownNow();
        if (activeCategoryTimeout != null) activeCategoryTimeout.cancel(false);
        OkGo.getInstance().cancelTag(listRequestTag);
        if (com.github.tvbox.osc.util.DoubanCatalog.isDoubanSort(sortData)) {
            com.github.tvbox.osc.util.DoubanCatalog.fetchPage(listRequestTag, sortData, page,
                    new com.github.tvbox.osc.util.DoubanCatalog.PageCallback() {
                        @Override
                        public void onSuccess(AbsXml data) {
                            postListResult(requestSerial, data);
                        }

                        @Override
                        public void onError(boolean timeout) {
                            postListError(requestSerial, timeout);
                        }
                    });
            return;
        }
        SourceBean homeSourceBean = ApiConfig.get().getHomeSourceBean();
        if (homeSourceBean == null || sortData == null || TextUtils.isEmpty(sortData.id)) {
            postListError(requestSerial, false);
            return;
        }
        int type = homeSourceBean.getType();
        if (type == 1 && CategoryOrganizer.MOVIE_RECOMMENDATION.equals(sortData.id)) {
            if (sortData.recommendationCategoryIds == null || sortData.recommendationCategoryIds.isEmpty()) {
                postListError(requestSerial, false);
            } else {
                getMovieRecommendations(homeSourceBean, sortData.recommendationCategoryIds, page, requestSerial);
            }
        } else if (type == 3) {
            final ExecutorService requestExecutor = Executors.newSingleThreadExecutor();
            activeCategoryExecutor = requestExecutor;
            activeCategoryFuture = requestExecutor.submit(new Runnable() {
                @Override
                public void run() {
                    try {
                        Spider sp = ApiConfig.get().getCSP(homeSourceBean);
                        AbsXml data = json(null, sp.categoryContent(sortData.id, page + "", true, sortData.filterSelect), homeSourceBean.getKey());
                        postListResult(requestSerial, data);
                    } catch (Throwable th) {
                        th.printStackTrace();
                        postListError(requestSerial, th instanceof TimeoutException || th instanceof SocketTimeoutException);
                    } finally {
                        requestExecutor.shutdown();
                    }
                }
            });
            final Future<?> future = activeCategoryFuture;
            activeCategoryTimeout = categoryTimer.schedule(() -> {
                if (!future.isDone() && listRequestSerial.get() == requestSerial) {
                    future.cancel(true);
                    requestExecutor.shutdownNow();
                    postListError(requestSerial, true);
                }
            }, 20, TimeUnit.SECONDS);
        } else if (type == 0 || type == 1) {
            OkGo.<String>get(type == 1 ? CategoryRequestUrl.normalize(homeSourceBean.getApi()) : homeSourceBean.getApi())
                    .tag(listRequestTag)
                    .params("ac", type == 0 ? "videolist" : "detail")
                    .params("t", sortData.id)
                    .params("pg", page)
                    .params(sortData.filterSelect)
                    .params("f", (sortData.filterSelect == null || sortData.filterSelect.size() <= 0) ? "" : new JSONObject(sortData.filterSelect).toString())
                    .execute(new AbsCallback<String>() {

                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            AbsXml data;
                            if (type == 0) {
                                String xml = response.body();
                                data = xml(null, xml, homeSourceBean.getKey());
                            } else {
                                String json = response.body();
                                data = json(null, json, homeSourceBean.getKey());
                            }
                            postListResult(requestSerial, data);
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            Throwable error = response.getException();
                            postListError(requestSerial, error instanceof SocketTimeoutException);
                        }
                    });
        } else if (type == 4) {
            String ext = "";
            if (sortData.filterSelect != null && sortData.filterSelect.size() > 0) {
                try {
                    LOG.i(new JSONObject(sortData.filterSelect).toString());
                    ext = Base64.encodeToString(new JSONObject(sortData.filterSelect).toString().getBytes("UTF-8"), Base64.DEFAULT | Base64.NO_WRAP);
                    LOG.i(ext);
                } catch (UnsupportedEncodingException e) {
                    e.printStackTrace();
                }
            }
            OkGo.<String>get(homeSourceBean.getApi())
                    .tag(listRequestTag)
                    .params("ac", "detail")
                    .params("filter", "true")
                    .params("t", sortData.id)
                    .params("pg", page)
                    .params("ext", ext)
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            String json = response.body();
                            LOG.i(json);
                            postListResult(requestSerial, json(null, json, homeSourceBean.getKey()));
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            Throwable error = response.getException();
                            postListError(requestSerial, error instanceof SocketTimeoutException);
                        }
                    });
        } else {
            postListError(requestSerial, false);
        }
    }

    private static final int MAX_CONCURRENT_RECOMMENDATIONS = 3;
    private static final int MAX_RECOMMENDATION_SOURCE_CATEGORIES = 8;

    private void getMovieRecommendations(SourceBean source, List<String> categoryIds, int page, long requestSerial) {
        if (page < 1) {
            postListResult(requestSerial, MovieRecommendationMerger.merge(Collections.emptyMap()));
            return;
        }
        if (categoryIds == null || categoryIds.isEmpty()) {
            postListError(requestSerial, false);
            return;
        }
        final List<String> validIds = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        for (String id : categoryIds) {
            if (id != null && !id.trim().isEmpty() && seen.add(id)) {
                validIds.add(id);
                if (validIds.size() >= MAX_RECOMMENDATION_SOURCE_CATEGORIES) {
                    break;
                }
            }
        }
        if (validIds.isEmpty()) {
            postListError(requestSerial, false);
            return;
        }

        final Map<Integer, List<Movie.Video>> results = new ConcurrentHashMap<>();
        final int totalCategories = validIds.size();
        final AtomicInteger remaining = new AtomicInteger(totalCategories);
        final AtomicInteger successes = new AtomicInteger();
        final AtomicInteger httpSuccesses = new AtomicInteger();
        final AtomicBoolean delivered = new AtomicBoolean();
        final Queue<Integer> queue = new ConcurrentLinkedQueue<>();
        for (int i = 0; i < totalCategories; i++) {
            queue.add(i);
        }

        final Runnable finish = () -> {
            if (!delivered.compareAndSet(false, true)) return;
            if (activeCategoryTimeout != null) {
                activeCategoryTimeout.cancel(false);
            }
            if (successes.get() == 0 && httpSuccesses.get() == 0) {
                postListError(requestSerial, remaining.get() > 0);
            } else {
                AbsXml merged = MovieRecommendationMerger.merge(results);
                if (merged != null && merged.movie != null && merged.movie.videoList != null && !merged.movie.videoList.isEmpty()) {
                    merged.movie.page = page;
                    merged.movie.pagecount = Math.max(page + 1, 99);
                }
                postListResult(requestSerial, merged);
            }
        };

        activeCategoryTimeout = categoryTimer.schedule(() -> {
            if (listRequestSerial.get() != requestSerial || delivered.get()) return;
            finish.run();
            OkGo.getInstance().cancelTag(listRequestTag);
        }, 20, TimeUnit.SECONDS);

        final String requestUrl = CategoryRequestUrl.normalize(source.getApi());

        final Runnable[] dispatchRef = new Runnable[1];
        dispatchRef[0] = () -> {
            if (listRequestSerial.get() != requestSerial || delivered.get()) return;
            final Integer position = queue.poll();
            if (position == null) return;
            final String categoryId = validIds.get(position);

            try {
                OkGo.<AbsXml>get(requestUrl)
                        .tag(listRequestTag)
                        .params("ac", "detail")
                        .params("t", categoryId)
                        .params("pg", page)
                        .execute(new AbsCallback<AbsXml>() {
                            @Override
                            public AbsXml convertResponse(okhttp3.Response response) throws Throwable {
                                if (response.body() == null) throw new IllegalStateException("网络请求错误");
                                String body = response.body().string();
                                return json(null, body, source.getKey());
                            }

                            @Override
                            public void onSuccess(Response<AbsXml> response) {
                                if (listRequestSerial.get() != requestSerial) return;
                                httpSuccesses.incrementAndGet();
                                try {
                                    AbsXml data = response.body();
                                    if (data != null && data.movie != null && data.movie.videoList != null
                                            && !data.movie.videoList.isEmpty()) {
                                        results.put(position, data.movie.videoList);
                                        successes.incrementAndGet();
                                    }
                                } catch (Exception e) {
                                    e.printStackTrace();
                                } finally {
                                    if (remaining.decrementAndGet() == 0) {
                                        finish.run();
                                    } else {
                                        dispatchRef[0].run();
                                    }
                                }
                            }

                            @Override
                            public void onError(Response<AbsXml> response) {
                                super.onError(response);
                                if (listRequestSerial.get() != requestSerial) return;
                                if (remaining.decrementAndGet() == 0) {
                                    finish.run();
                                } else {
                                    dispatchRef[0].run();
                                }
                            }
                        });
            } catch (Throwable t) {
                t.printStackTrace();
                if (remaining.decrementAndGet() == 0) {
                    finish.run();
                } else {
                    dispatchRef[0].run();
                }
            }
        };

        int initialWorkers = Math.min(MAX_CONCURRENT_RECOMMENDATIONS, totalCategories);
        for (int w = 0; w < initialWorkers; w++) {
            dispatchRef[0].run();
        }
    }

    private void postListResult(long requestSerial, AbsXml data) {
        mainHandler.post(() -> {
            if (listRequestSerial.get() != requestSerial) return;
            if (data == null) {
                listError.setValue(1);
            } else {
                listError.setValue(null);
                listResult.setValue(data);
            }
        });
    }

    private void postListError(long requestSerial, boolean timeout) {
        mainHandler.post(() -> {
            if (listRequestSerial.get() == requestSerial) {
                listError.setValue(timeout ? 2 : 1);
            }
        });
    }

    interface HomeRecCallback {
        void done(List<Movie.Video> videos);
    }

    //    homeVideoContent
    void getHomeRecList(SourceBean sourceBean, ArrayList<String> ids, HomeRecCallback callback) {
        int type = sourceBean.getType();
        if (type == 3) {
            Runnable waitResponse = new Runnable() {
                @Override
                public void run() {
                    ExecutorService executor = Executors.newSingleThreadExecutor();
                    Future<String> future = executor.submit(new Callable<String>() {
                        @Override
                        public String call() throws Exception {
                            Spider sp = ApiConfig.get().getCSP(sourceBean);
                            return sp.homeVideoContent();
                        }
                    });
                    String sortJson = null;
                    try {
                        sortJson = future.get(15, TimeUnit.SECONDS);
                    } catch (TimeoutException e) {
                        e.printStackTrace();
                        future.cancel(true);
                    } catch (InterruptedException | ExecutionException e) {
                        e.printStackTrace();
                    } finally {
                        if (sortJson != null) {
                            AbsXml absXml = json(null, sortJson, sourceBean.getKey());
                            if (absXml != null && absXml.movie != null && absXml.movie.videoList != null) {
                                callback.done(absXml.movie.videoList);
                            } else {
                                callback.done(null);
                            }
                        } else {
                            callback.done(null);
                        }
                        try {
                            executor.shutdown();
                        } catch (Throwable th) {
                            th.printStackTrace();
                        }
                    }
                }
            };
            spThreadPool.execute(waitResponse);
        } else if (type == 0 || type == 1) {
            OkGo.<String>get(sourceBean.getApi())
                    .tag("detail")
                    .params("ac", sourceBean.getType() == 0 ? "videolist" : "detail")
                    .params("ids", TextUtils.join(",", ids))
                    .execute(new AbsCallback<String>() {

                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            AbsXml absXml;
                            if (sourceBean.getType() == 0) {
                                String xml = response.body();
                                absXml = xml(null, xml, sourceBean.getKey());
                            } else {
                                String json = response.body();
                                absXml = json(null, json, sourceBean.getKey());
                            }
                            if (absXml != null && absXml.movie != null && absXml.movie.videoList != null) {
                                callback.done(absXml.movie.videoList);
                            } else {
                                callback.done(null);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            callback.done(null);
                        }
                    });
        } else {
            callback.done(null);
        }
    }

    // detailContent
    public void getDetail(String sourceKey, String urlid) {
        getDetail(sourceKey, urlid, 0);
    }

    /** 详情失败结果：用带代际号的空 AbsXml 代替 null，让 Observer 能丢弃旧轮次的失败 */
    private void postDetailFailure(int serial) {
        AbsXml empty = new AbsXml();
        empty.detailSerial = serial;
        detailResult.postValue(empty);
    }

    public void getDetail(String sourceKey, String urlid, final int serial) {

        if (urlid.startsWith("push://") && ApiConfig.get().getSource("push_agent") != null) {
            String pushUrl = urlid.substring(7);
            if (pushUrl.startsWith("b64:")) {
                try {
                    pushUrl = new String(Base64.decode(pushUrl.substring(4), Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
                } catch (UnsupportedEncodingException e) {
                    e.printStackTrace();
                }
            } else {
                pushUrl = URLDecoder.decode(pushUrl);
            }
            sourceKey = "push_agent";
            urlid = pushUrl;
        }
        String id = urlid;
    
        SourceBean sourceBean = ApiConfig.get().getSource(sourceKey);
        if (sourceBean == null) {
            postDetailFailure(serial);
            Log.e("sourceBean", "get sourceBean got null, this should not be happended, maybe apiconfig get from http failed and use cache, sourceKey is " + sourceKey);
            return;
        }
        int type = sourceBean.getType();
        if (type == 3) {
            spThreadPool.execute(new Runnable() {
                @Override
                public void run() {
                    ExecutorService executor = Executors.newSingleThreadExecutor();
                    Future<String> future = executor.submit(new Callable<String>() {
                        @Override
                        public String call() {
                            Spider sp = ApiConfig.get().getCSP(sourceBean);
                            List<String> ids = new ArrayList<>();
                            ids.add(id);
                            try {
                                return sp.detailContent(ids);
                            } catch (Exception e) {
                                LOG.i("echo--getDetail--error: " + e.getMessage());
                                return "";
                            }
                        }
                    });

                    String json = null;
                    try {
                        json = future.get(15, TimeUnit.SECONDS);
                        LOG.i("echo--getDetail--result:" + json);
                    } catch (TimeoutException e) {
                        LOG.i("echo--getDetail--timeout");
                        future.cancel(true);
                    } catch (Exception e) {
                        LOG.i("echo--getDetail--error: " + e.getMessage());
                    } finally {
                        json(detailResult, json, sourceBean.getKey(), serial);
                        executor.shutdown();
                    }
                }
            });
        } else if (type == 0 || type == 1|| type == 4) {
            final SourceBean detailSite = sourceBean;
            final String detailId = id;
            final int detailType = type;
            withFixedExtend(sourceBean.getExt(), new ExtendReady() {
                @Override
                public void onReady(String extend) {
                    sendDetailRequest(detailSite, detailId, detailType, extend, serial);
                }
            });
        } else {
            postDetailFailure(serial);
        }
    }

    /** 站点详情请求（从 getDetail 抽出：extend 就绪后再发，主线程不再等 5 秒） */
    private void sendDetailRequest(final SourceBean sourceBean, final String id, final int type, String extend, final int serial) {
            com.lzy.okgo.request.GetRequest<String> request = OkGo.<String>get(sourceBean.getApi())
                    .tag("detail")
                    .params("ac", type == 0 ? "videolist" : "detail")
                    .params("ids", id);
            if (type == 4) {
                request.params("extend", extend);
            }
            request.execute(new AbsCallback<String>() {

                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            if (type == 0) {
                                String xml = response.body();
                                xml(detailResult, xml, sourceBean.getKey(), serial);
                            } else {
                                String json = response.body();
                                LOG.i(json);
                                json(detailResult, json, sourceBean.getKey(), serial);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            json(detailResult, "", sourceBean.getKey(), serial);
                        }
                    });
    }
    // searchContent
    /**
     * type-3 搜索共用池。使用有界线程数和队列，避免异常爬虫不响应中断时
     * cachedThreadPool 无限制创建线程，最终拖垮电视盒子。队列满时快速失败并发完成事件。
     */
    private static final int TYPE3_SEARCH_THREADS = 12;
    private static final int TYPE3_SEARCH_QUEUE_SIZE = 48;
    private static final ThreadPoolExecutor type3SearchPool = new ThreadPoolExecutor(
            TYPE3_SEARCH_THREADS,
            TYPE3_SEARCH_THREADS,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(TYPE3_SEARCH_QUEUE_SIZE),
            new ThreadFactory() {
                private final AtomicInteger sequence = new AtomicInteger();

                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "type3-search-" + sequence.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                }
            },
            new ThreadPoolExecutor.AbortPolicy()
    );

    private static void cancelType3Search(Future<String> future) {
        if (future == null) return;
        future.cancel(true);
        // submit() 返回的 FutureTask 同时也是队列中的 Runnable；及时移除，避免取消任务占满队列。
        if (future instanceof Runnable) {
            type3SearchPool.remove((Runnable) future);
        }
    }

    public void getSearch(String sourceKey, String wd) {
        getSearch(sourceKey, wd, 0);
    }

    /**
     * @param serial 搜索代际号：搜索页发起时分配，结果事件原样带回；
     *               页面据此丢弃上一轮迟到结果（0 表示未标记，兼容旧调用与快捷搜索）
     */
    public void getSearch(String sourceKey, String wd, final int serial) {
        SourceBean sourceBean = ApiConfig.get().getSource(sourceKey);
        if (sourceBean == null) {
            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, serial));
            return;
        }
        int type = sourceBean.getType();
        if (type == 3) {
            // type-3 爬虫放入有界共享池并设置超时；中断/超时会取消 Future，避免旧搜索继续消耗资源。
            // 个别 jar 不响应中断时最多占用固定数量工作线程，不会像 cachedThreadPool 一样无限扩容。
            final Future<String> future;
            try {
                future = type3SearchPool.submit(new Callable<String>() {
                    @Override
                    public String call() throws Exception {
                        Spider sp = ApiConfig.get().getCSP(sourceBean);
                        if (sp == null) return "";
                        return sp.searchContent(wd, false);
                    }
                });
            } catch (RejectedExecutionException e) {
                LOG.e("type-3 search pool is busy, skip source: " + sourceBean.getKey());
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, serial));
                return;
            }
            String search = null;
            try {
                // UI 搜索轮次的总等待窗口约 12 秒，type-3 提前 10 秒超时，给页面留出收尾时间。
                search = future.get(10, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                LOG.i("type-3 search timeout, cancel spider: " + sourceBean.getKey());
                cancelType3Search(future);
            } catch (InterruptedException e) {
                cancelType3Search(future);
                Thread.currentThread().interrupt();
                // 当前搜索线程被新一轮搜索或页面退出取消，发一个完成事件以便当前轮计数能正确收尾。
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, serial));
                return;
            } catch (ExecutionException e) {
                LOG.e("type-3 search failed: " + sourceBean.getKey() + ": " + e.getMessage());
            }
            if (!TextUtils.isEmpty(search)) {
                json(searchResult, search, sourceBean.getKey(), serial);
            } else {
                json(searchResult, "", sourceBean.getKey(), serial);
            }
        } else if (type == 0 || type == 1) {
            OkGo.<String>get(sourceBean.getApi())
                    .params("wd", wd)
                    .params(type == 1 ? "ac" : null, type == 1 ? "detail" : null)
                    .tag("search")
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            if (type == 0) {
                                String xml = response.body();
                                xml(searchResult, xml, sourceBean.getKey(), serial);
                            } else {
                                String json = response.body();
                                json(searchResult, json, sourceBean.getKey(), serial);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            // searchResult.postValue(null);
                            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, serial));
                        }
                    });
        } else if (type == 4) {
            OkGo.<String>get(sourceBean.getApi())
                    .params("wd", wd)
                    .params("ac", "detail")
                    .params("quick", "false")
                    .tag("search")
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            String json = response.body();
                            LOG.i(json);
                            json(searchResult, json, sourceBean.getKey(), serial);
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            // searchResult.postValue(null);
                            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, serial));
                        }
                    });
        } else {
            searchResult.postValue(null);
            // 与其他失败分支一致：必须发完成事件，否则 searchData() 收不到，allRunCount 永久少扣 1
            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, serial));
        }
    }

    // searchContent
    public void getQuickSearch(String sourceKey, String wd) {
        SourceBean sourceBean = ApiConfig.get().getSource(sourceKey);
        if (sourceBean == null) {
            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, null));
            return;
        }
        int type = sourceBean.getType();
        if (type == 3) {
            try {
                Spider sp = ApiConfig.get().getCSP(sourceBean);
                json(quickSearchResult, sp.searchContent(wd, true), sourceBean.getKey());
            } catch (Throwable th) {
                th.printStackTrace();
            }
        } else if (type == 0 || type == 1) {
            OkGo.<String>get(sourceBean.getApi())
                    .params("wd", wd)
                    .params(type == 1 ? "ac" : null, type == 1 ? "detail" : null)
                    .tag("quick_search")
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            if (type == 0) {
                                String xml = response.body();
                                xml(quickSearchResult, xml, sourceBean.getKey());
                            } else {
                                String json = response.body();
                                json(quickSearchResult, json, sourceBean.getKey());
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            // quickSearchResult.postValue(null);
                            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, null));
                        }
                    });
        } else if (type == 4) {
            OkGo.<String>get(sourceBean.getApi())
                    .params("wd", wd)
                    .params("ac", "detail")
                    .params("quick", "true")
                    .tag("quick_search")
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            String json = response.body();
                            LOG.i(json);
                            json(quickSearchResult, json, sourceBean.getKey());
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            // searchResult.postValue(null);
                            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, null));
                        }
                    });
        } else {
            quickSearchResult.postValue(null);
        }
    }

    // playerContent
    //开销会不会太大了 参考 FongMi 写法优化 获取播放地址代码
    public ExecutorService threadPoolGetPlay = null;

    public void getPlay(String sourceKey, String playFlag, String progressKey, String url, String subtitleKey, int playSerial) {
        if (threadPoolGetPlay != null) threadPoolGetPlay.shutdownNow();
        threadPoolGetPlay = Executors.newFixedThreadPool(2);
        Callable<JSONObject> callable = () -> {
            if (Thread.currentThread().isInterrupted()) return null;
            SourceBean sourceBean = ApiConfig.get().getSource(sourceKey);
            if (sourceBean == null) {
                return null;
            }
            int type = sourceBean.getType();
            JSONObject result = null;
            if (type == 3) {
                Spider sp = ApiConfig.get().getCSP(sourceBean);
                String json = sp.playerContent(playFlag, url, ApiConfig.get().getVipParseFlags());
                result = new JSONObject(json);
            } else if (type == 0 || type == 1) {
                result = new JSONObject();
                String playUrl = sourceBean.getPlayerUrl().trim();
                boolean parse = DefaultConfig.isVideoFormat(url) && playUrl.isEmpty();
                result.put("parse", BooleanUtils.toInteger(!parse));
                result.put("url", url);
                result.put("playUrl", playUrl);
                //直接就有
            } else if (type == 4) {
                String extend=sourceBean.getExt();
                extend=getFixUrl(extend);
                okhttp3.Response response = OkGo.<String>get(sourceBean.getApi()).params("play", url).params("flag", playFlag).params("extend", extend).tag("play").execute();
                String json = response.body().string();
                result = new JSONObject(json);
            }
            if (result != null) {
                result.put("key", url);
                result.put("proKey", progressKey);
                result.put("subtKey", subtitleKey);
                // 会话号随结果回传：旧集迟到结果由 PlayFragment 丢弃，不串集
                result.put("playSerial", playSerial);
                if (!result.has("flag"))
                    result.put("flag", playFlag);
            }
            return result;
        };
        threadPoolGetPlay.execute(() -> {
            Future<JSONObject> future = threadPoolGetPlay.submit(callable);
            try {
                JSONObject jsonObject = future.get(15, TimeUnit.SECONDS);
                if (jsonObject == null) {
                    jsonObject = new JSONObject();
                    jsonObject.put("playSerial", playSerial);
                    jsonObject.put("playError", true);
                }
                playResult.postValue(jsonObject);
            } catch (Throwable e) {
                e.printStackTrace();
                // 失败也带会话号（旧实现 post null，旧集失败会误杀新集）
                try {
                    JSONObject err = new JSONObject();
                    err.put("playSerial", playSerial);
                    err.put("playError", true);
                    playResult.postValue(err);
                } catch (Throwable ignore) {
                    playResult.postValue(null);
                }
            }
        });
    }
    private static final ConcurrentHashMap<String, String> extendCache = new ConcurrentHashMap<>();
    /**
     * 在途的 extend 取回请求：同 key 的并发调用只发一次 HTTP，取回后批量分发给所有登记的回调（V9）。
     * value 是登记的回调列表；取回后从 map 移除并快照分发，移除后新到的同 key 调用会重新成为“首个”去取
     * （此时缓存一般已命中，getFixUrl 直接返回缓存值，不会重复发请求）。
     */
    private static final ConcurrentHashMap<String, List<ExtendReady>> extendInflight = new ConcurrentHashMap<>();

    /** extend 取回后的回调（不用 java.util.function，避免 minSdk 23 的可利用性差异） */
    private interface ExtendReady {
        void onReady(String extend);
    }

    /**
     * 取站点 extend 的异步入口。
     *
     * <p>原来 getDetail / getSort 直接同步调 getFixUrl()，而 getFixUrl 里的
     * future.get(5, TimeUnit.SECONDS) 等的是**调用线程**——ext 是 http 地址且缓存未命中时，
     * 主线程最多卡 5 秒。
     *
     * <p>现在：非 http 或缓存命中时同步返回（无等待）；需要联网时丢到独立线程池取，
     * 取回后回主线程继续原来的请求链。用独立线程池而不是 spThreadPool，
     * 因为 getFixUrl 内部本身会 submit 到 spThreadPool 再等，单线程池上会自锁。
     */
    private void withFixedExtend(final String rawExtend, final ExtendReady next) {
        final String extend = rawExtend == null ? "" : rawExtend;
        final String key = MD5.string2MD5(extend);
        final boolean cached = !extend.startsWith("http")
                || extendCache.containsKey(key);
        if (cached) {
            next.onReady(getFixUrl(extend));
            return;
        }
        // V9 在途去重：同 key 已有请求在飞时只登记回调，不再重复发 HTTP
        final List<ExtendReady> mine = new ArrayList<>();
        mine.add(next);
        List<ExtendReady> existing = extendInflight.putIfAbsent(key, mine);
        if (existing != null) {
            synchronized (existing) {
                existing.add(next);
            }
            return;
        }
        fixUrlPool.execute(() -> {
            String fixed;
            try {
                fixed = getFixUrl(extend);
            } catch (Throwable th) {
                fixed = extend;
            }
            final String out = fixed;
            List<ExtendReady> all = extendInflight.remove(key);
            final List<ExtendReady> snapshot;
            if (all == null) {
                snapshot = mine;
            } else {
                synchronized (all) {
                    snapshot = new ArrayList<>(all);
                }
            }
            mainHandler.post(() -> {
                for (ExtendReady cb : snapshot) {
                    try {
                        cb.onReady(out);
                    } catch (Throwable ignored) {
                    }
                }
            });
        });
    }

    private static final ExecutorService fixUrlPool = Executors.newFixedThreadPool(2);
    private String getFixUrl(final String extend) {
        if(!extend.startsWith("http"))return extend;
        final String key = MD5.string2MD5(extend);
        if (extendCache.containsKey(key)) {
            LOG.i("echo-getFixUrl Cache");
            return extendCache.get(key);
        }
        LOG.i("echo-getFixUrl load");
        Future<String> future = spThreadPool.submit(new Callable<String>() {
            @Override
            public String call() {
                String result = extend;
                if (extend.startsWith("http://127.0.0.1")) {
                    String path = extend.replaceAll("^http.+/file/", FileUtils.getRootPath() + "/");
                    path = path.replaceAll("localhost/", "/");
                    result = FileUtils.readFileToString(path, "UTF-8");
                    result = tryMinifyJson(result);
                    extendCache.putIfAbsent(key, result);
                } else if (extend.startsWith("http")) {
                    result = OkHttpUtil.string(extend, null);
                    if (!result.isEmpty()) {
                        result = tryMinifyJson(result);
                        extendCache.putIfAbsent(key, result);
                    }
                }
                return result;
            }
        });

        try {
            return future.get(5, TimeUnit.SECONDS);
        } catch (TimeoutException te) {
            te.printStackTrace();
            future.cancel(true);
            return extend;
        } catch (Exception e) {
            e.printStackTrace();
            return extend;
        }
    }

    private String tryMinifyJson(String raw) {
        try {
            raw = raw.trim();
            JsonElement jsonElement = JsonParser.parseString(raw);
            return gson.toJson(jsonElement);
        } catch (Exception e) {
            return raw;
        }

    }

    private MovieSort.SortFilter getSortFilter(JsonObject obj) {
        String key = obj.get("key").getAsString();
        String name = obj.get("name").getAsString();
        JsonArray kv = obj.getAsJsonArray("value");
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        for (JsonElement ele : kv) {
            JsonObject ele_obj = ele.getAsJsonObject();
            String values_key=ele_obj.has("n")?ele_obj.get("n").getAsString():"";
            String values_value=ele_obj.has("v")?ele_obj.get("v").getAsString():"";
            values.put(values_key, values_value);
        }
        MovieSort.SortFilter filter = new MovieSort.SortFilter();
        filter.key = key;
        filter.name = name;
        filter.values = values;
        return filter;
    }

    private AbsSortXml sortJson(MutableLiveData<AbsSortXml> result, String json) {
        try {
            JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            AbsSortJson sortJson = gson.fromJson(obj, AbsSortJson.class);
            AbsSortXml data = sortJson.toAbsSortXml();
            try {
                if (obj.has("filters")) {
                    LinkedHashMap<String, ArrayList<MovieSort.SortFilter>> sortFilters = new LinkedHashMap<>();
                    JsonObject filters = obj.getAsJsonObject("filters");
                    for (String key : filters.keySet()) {
                        ArrayList<MovieSort.SortFilter> sortFilter = new ArrayList<>();
                        JsonElement one = filters.get(key);
                        if (one.isJsonObject()) {
                            sortFilter.add(getSortFilter(one.getAsJsonObject()));
                        } else {
                            for (JsonElement ele : one.getAsJsonArray()) {
                                sortFilter.add(getSortFilter(ele.getAsJsonObject()));
                            }
                        }
                        sortFilters.put(key, sortFilter);
                    }
                    for (MovieSort.SortData sort : data.classes.sortList) {
                        if (sortFilters.containsKey(sort.id) && sortFilters.get(sort.id) != null) {
                            sort.filters = sortFilters.get(sort.id);
                        }
                    }
                }
            } catch (Throwable th) {

            }
            if (data != null && data.classes != null && data.classes.sortList != null) {
                java.util.Iterator<MovieSort.SortData> it = data.classes.sortList.iterator();
                while (it.hasNext()) {
                    MovieSort.SortData s = it.next();
                    if (s != null && com.github.tvbox.osc.util.ContentSafetyFilter.isBlockedAdultCategory(s.name)) {
                        it.remove();
                    }
                }
            }
            return data;
        } catch (Exception e) {
            LOG.e("sortJson parse failed: " + e);
            return null;
        }
    }

    private AbsSortXml sortXml(MutableLiveData<AbsSortXml> result, String xml) {
        try {
            XStream xstream = new XStream(new DomDriver());//创建Xstram对象
            xstream.autodetectAnnotations(true);
            xstream.processAnnotations(AbsSortXml.class);
            xstream.ignoreUnknownElements();
            xstream.allowTypes(new Class[]{AbsSortXml.class});
            AbsSortXml data = (AbsSortXml) xstream.fromXML(xml);
            if (data != null && data.classes != null && data.classes.sortList != null) {
                java.util.Iterator<MovieSort.SortData> it = data.classes.sortList.iterator();
                while (it.hasNext()) {
                    MovieSort.SortData sort = it.next();
                    if (sort != null && com.github.tvbox.osc.util.ContentSafetyFilter.isBlockedAdultCategory(sort.name)) {
                        it.remove();
                        continue;
                    }
                    if (sort != null && sort.filters == null) {
                        sort.filters = new ArrayList<>();
                    }
                }
            }
            return data;
        } catch (Exception e) {
            return null;
        }
    }

    private void absXml(AbsXml data, String sourceKey) {
        if (data != null && data.movie != null && data.movie.videoList != null) {
            java.util.Iterator<Movie.Video> it = data.movie.videoList.iterator();
            while (it.hasNext()) {
                Movie.Video video = it.next();
                if (video == null) {
                    it.remove();
                    continue;
                }
                String effectiveSource = video.sourceKey != null ? video.sourceKey : sourceKey;
                if (com.github.tvbox.osc.util.ContentSafetyFilter.isBlockedRecord(effectiveSource, video.type, video.name)) {
                    it.remove();
                    continue;
                }
                if (video.urlBean != null && video.urlBean.infoList != null) {
                    for (Movie.Video.UrlBean.UrlInfo urlInfo : video.urlBean.infoList) {
                        String[] str = null;
                        if (urlInfo.urls.contains("#")) {
                            str = urlInfo.urls.split("#");
                        } else {
                            str = new String[]{urlInfo.urls};
                        }
                        List<Movie.Video.UrlBean.UrlInfo.InfoBean> infoBeanList = new ArrayList<>();
//                        for (String s : str) {
//                            if (s.contains("$")) {
//                                String[] ss = s.split("\\$");
//                                if (ss.length >= 2) {
//                                    infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean(ss[0], ss[1]));
//                                }
//                                //infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean(s.substring(0, s.indexOf("$")), s.substring(s.indexOf("$") + 1)));
//                            }
//                        }
                        for (String s : str) {
                            String[] ss = s.split("\\$");
                            if (ss.length > 0) {
                                if (ss.length >= 2) {
                                    infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean(ss[0], ss[1]));
                                } else {
                                    infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean((infoBeanList.size() + 1) + "", ss[0]));
                                }
                            }
                        }
                        urlInfo.beanList = infoBeanList;
                    }
                }
                if (video.sourceKey == null)
                    video.sourceKey = sourceKey;
            }
        }
    }

    private AbsXml checkPush(AbsXml data) {
        if (data.movie != null && data.movie.videoList != null && data.movie.videoList.size() > 0) {
            Movie.Video video = data.movie.videoList.get(0);
            if (video != null && video.urlBean != null && video.urlBean.infoList != null && video.urlBean.infoList.size() > 0) {
                for (int i = 0; i < video.urlBean.infoList.size(); i++) {
                    Movie.Video.UrlBean.UrlInfo urlinfo = video.urlBean.infoList.get(i);
                    if (urlinfo != null && urlinfo.beanList != null && !urlinfo.beanList.isEmpty()) {
                        for (Movie.Video.UrlBean.UrlInfo.InfoBean infoBean : urlinfo.beanList) {
                            if (infoBean.url.startsWith("push://")) {
                                String pushUrl = infoBean.url.substring(7);
                                if (pushUrl.startsWith("b64:")) {
                                    try {
                                        pushUrl = new String(Base64.decode(pushUrl.substring(4), Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
                                    } catch (UnsupportedEncodingException e) {
                                        e.printStackTrace();
                                    }
                                } else {
                                    pushUrl = URLDecoder.decode(pushUrl);
                                }

                                final AbsXml[] resData = {null};

                                final CountDownLatch countDownLatch = new CountDownLatch(1);
                                ExecutorService threadPool = Executors.newSingleThreadExecutor();
                                String finalPushUrl = pushUrl;
                                threadPool.execute(new Runnable() {
                                    @Override
                                    public void run() {
                                        SourceBean sb = ApiConfig.get().getSource("push_agent");
                                        if (sb == null) {
                                            countDownLatch.countDown();
                                            return;
                                        }
                                        if (sb.getType() == 4) {
                                            OkGo.<String>get(sb.getApi())
                                                    .tag("detail")
                                                    .params("ac", "detail")
                                                    .params("ids", finalPushUrl)
                                                    .execute(new AbsCallback<String>() {
                                                        @Override
                                                        public String convertResponse(okhttp3.Response response) throws Throwable {
                                                            if (response.body() != null) {
                                                                return response.body().string();
                                                            } else {
                                                                return "";
                                                            }
                                                        }

                                                        @Override
                                                        public void onSuccess(Response<String> response) {
                                                            String res = response.body();
                                                            if (!TextUtils.isEmpty(res)) {
                                                                try {
                                                                    AbsJson absJson = gson.fromJson(res, AbsJson.class);
                                                                    resData[0] = absJson.toAbsXml();
                                                                    absXml(resData[0], sb.getKey());
                                                                } catch (Exception e) {
                                                                    e.printStackTrace();
                                                                }
                                                            }
                                                            countDownLatch.countDown();
                                                        }

                                                        @Override
                                                        public void onError(Response<String> response) {
                                                            super.onError(response);
                                                            countDownLatch.countDown();
                                                        }
                                                    });
                                        } else {
                                            try {
                                                Spider sp = ApiConfig.get().getCSP(sb);
                                                //   ApiConfig.get().setPlayJarKey(sb.getJar());
                                                List<String> ids = new ArrayList<>();
                                                ids.add(finalPushUrl);
                                                String res = sp.detailContent(ids);
                                                if (!TextUtils.isEmpty(res)) {
                                                    try {
                                                        AbsJson absJson = gson.fromJson(res, AbsJson.class);
                                                        resData[0] = absJson.toAbsXml();
                                                        absXml(resData[0], sb.getKey());
                                                    } catch (Exception e) {
                                                        e.printStackTrace();
                                                    }
                                                }
                                            } catch (Throwable th) {
                                                th.printStackTrace();
                                            }
                                            countDownLatch.countDown();
                                        }
                                    }
                                });
                                try {
                                    countDownLatch.await(15, TimeUnit.SECONDS);
                                    threadPool.shutdown();
                                } catch (InterruptedException e) {
                                    e.printStackTrace();
                                }
                                if (resData[0] != null) {
                                    AbsXml res = resData[0];
                                    if (res.movie != null && res.movie.videoList != null && res.movie.videoList.size() > 0) {
                                        Movie.Video resVideo = res.movie.videoList.get(0);
                                        if (resVideo != null && resVideo.urlBean != null && resVideo.urlBean.infoList != null && resVideo.urlBean.infoList.size() > 0) {
                                            if (urlinfo.beanList.size() == 1) {
                                                video.urlBean.infoList.remove(i);
                                            } else {
                                                urlinfo.beanList.remove(infoBean);
                                            }
                                            for (Movie.Video.UrlBean.UrlInfo resUrlinfo : resVideo.urlBean.infoList) {
                                                if (resUrlinfo != null && resUrlinfo.beanList != null && !resUrlinfo.beanList.isEmpty()) {
                                                    video.urlBean.infoList.add(resUrlinfo);
                                                }
                                            }
                                            video.sourceKey = "push_agent";
                                            return data;
                                        }
                                    }
                                }
                                infoBean.name = "解析失败 >>> " + infoBean.name;
                            }
                        }
                    }
                }
            }
        }
        return data;
    }

    public void checkThunder(AbsXml data, int index) {
        boolean thunderParse = false;
        if (data.movie != null && data.movie.videoList != null && data.movie.videoList.size() == 1) {
            Movie.Video video = data.movie.videoList.get(0);
            if (video != null && video.urlBean != null && video.urlBean.infoList != null) {
            	boolean hasThunder=false;
                thunderLoop:
                for (int idx=0;idx<video.urlBean.infoList.size();idx++) {
                    Movie.Video.UrlBean.UrlInfo urlInfo = video.urlBean.infoList.get(idx);
                    if (urlInfo == null || urlInfo.beanList == null) continue;
                    for (Movie.Video.UrlBean.UrlInfo.InfoBean infoBean : urlInfo.beanList) {
                        if(Thunder.isSupportUrl(infoBean.url)){
                            hasThunder=true;
                            break thunderLoop;
                        }
                    }
                }
                if (hasThunder) {
                    thunderParse = true;
                    Thunder.parse(App.getInstance(), video.urlBean, new Thunder.ThunderCallback() {
                        @Override
                        public void status(int code, String info) {
                            if (code >= 0) {
                                LOG.i(info);
                            } else {
                                // 磁力详情可能返回空列表：取下标前先判空，避免越界崩溃。
                                // 走既有失败分支的处理方式：拿不到首条就不写错误文案，直接返回。
                                if (video.urlBean.infoList == null || video.urlBean.infoList.isEmpty()) {
                                    LOG.i("checkThunder: infoList 为空，跳过错误文案");
                                    return;
                                }
                                Movie.Video.UrlBean.UrlInfo head = video.urlBean.infoList.get(0);
                                if (head == null || head.beanList == null || head.beanList.isEmpty()) {
                                    LOG.i("checkThunder: beanList 为空，跳过错误文案");
                                    return;
                                }
                                head.beanList.get(0).name = info;
                                detailResult.postValue(data);
                            }
                        }

                        @Override
                        public void list(Map<Integer, String> urlMap) {
                            if (urlMap == null || video.urlBean == null || video.urlBean.infoList == null) return;
                            for (int key : urlMap.keySet()) {
                                String playList=urlMap.get(key);
                                if (playList == null) continue;
                                if (key < 0 || key >= video.urlBean.infoList.size()) continue;
                                video.urlBean.infoList.get(key).urls = playList;
                                String[] str = playList.split("#");
                                List<Movie.Video.UrlBean.UrlInfo.InfoBean> infoBeanList = new ArrayList<>();
                                for (String s : str) {
                                    if (s.contains("$")) {
                                        String[] ss = s.split("\\$");

                                        if (ss.length > 0) {
                                            if (ss.length >= 2) {
                                                infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean(ss[0], ss[1]));
                                            } else {
                                                infoBeanList.add(new Movie.Video.UrlBean.UrlInfo.InfoBean((infoBeanList.size() + 1) + "", ss[0]));
                                            }
                                        }
                                    }
                                }
                                video.urlBean.infoList.get(key).beanList = infoBeanList;
                            }
                            detailResult.postValue(data);
                        }

                        @Override
                        public void play(String url) {

                        }
                    });
                }
            }
        }
        if (!thunderParse && index==0) {
            detailResult.postValue(data);
        }
    }

    private AbsXml xml(MutableLiveData<AbsXml> result, String xml, String sourceKey) {
        return xml(result, xml, sourceKey, 0);
    }

    private AbsXml xml(MutableLiveData<AbsXml> result, String xml, String sourceKey, int serial) {
        try {
            XStream xstream = new XStream(new DomDriver());//创建Xstram对象
            xstream.autodetectAnnotations(true);
            xstream.processAnnotations(AbsXml.class);
            xstream.ignoreUnknownElements();
            xstream.allowTypes(new Class[]{AbsXml.class});
            if (xml.contains("<year></year>")) {
                xml = xml.replace("<year></year>", "<year>0</year>");
            }
            if (xml.contains("<state></state>")) {
                xml = xml.replace("<state></state>", "<state>0</state>");
            }
            AbsXml data = (AbsXml) xstream.fromXML(xml);
            absXml(data, sourceKey);
            if (searchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, data, serial));
            } else if (quickSearchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, data));
            } else if (result != null) {
                if (result == detailResult) {
                    data.detailSerial = serial;
                    data = checkPush(data);
                    checkThunder(data, 0);
                } else {
                    result.postValue(data);
                }
            }
            return data;
        } catch (Exception e) {
            if (searchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, serial));
            } else if (quickSearchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, null));
            } else if (result != null) {
                if (result == detailResult) {
                    // 失败也带代际号发空结果，让 Observer 能丢弃旧轮次的失败
                    AbsXml empty = new AbsXml();
                    empty.detailSerial = serial;
                    result.postValue(empty);
                } else {
                    result.postValue(null);
                }
            }
            return null;
        }
    }

    private AbsXml json(MutableLiveData<AbsXml> result, String json, String sourceKey) {
        return json(result, json, sourceKey, 0);
    }

    private AbsXml json(MutableLiveData<AbsXml> result, String json, String sourceKey, int serial) {
        try {
            // 测试数据
            /*json = "{\n" +
                    "\t\"list\": [{\n" +
                    "\t\t\"vod_id\": \"137133\",\n" +
                    "\t\t\"vod_name\": \"磁力测试\",\n" +
                    "\t\t\"vod_pic\": \"https:/img9.doubanio.com/view/photo/s_ratio_poster/public/p2656327176.webp\",\n" +
                    "\t\t\"type_name\": \"剧情 / 爱情 / 古装\",\n" +
                    "\t\t\"vod_year\": \"2022\",\n" +
                    "\t\t\"vod_area\": \"中国大陆\",\n" +
                    "\t\t\"vod_remarks\": \"40集全\",\n" +
                    "\t\t\"vod_actor\": \"刘亦菲\",\n" +
                    "\t\t\"vod_director\": \"杨阳\",\n" +
                    "\t\t\"vod_content\": \"　　在钱塘开茶铺的赵盼儿（刘亦菲 饰）惊闻未婚夫、新科探花欧阳旭（徐海乔 饰）要另娶当朝高官之女，不甘命运的她誓要上京讨个公道。在途中她遇到了出自权门但生性正直的皇城司指挥顾千帆（陈晓 饰），并卷入江南一场大案，两人不打不相识从而结缘。赵盼儿凭借智慧解救了被骗婚而惨遭虐待的“江南第一琵琶高手”宋引章（林允 饰）与被苛刻家人逼得离家出走的豪爽厨娘孙三娘（柳岩 饰），三位姐妹从此结伴同行，终抵汴京，见识世间繁华。为了不被另攀高枝的欧阳旭从东京赶走，赵盼儿与宋引章、孙三娘一起历经艰辛，将小小茶坊一步步发展为汴京最大的酒楼，揭露了负心人的真面目，收获了各自的真挚感情和人生感悟，也为无数平凡女子推开了一扇平等救赎之门。\",\n" +
                    "\t\t\"vod_play_from\": \"磁力测试\",\n" +
                    "\t\t\"vod_play_url\": \"0$magnet:?xt=urn:btih:9e9358b946c427962533472efdd2efd9e9e38c67&dn=%e9%98%b3%e5%85%89%e7%94%b5%e5%bd%b1www.ygdy8.com.%e7%83%ad%e8%a1%80.2022.BD.1080P.%e9%9f%a9%e8%af%ad%e4%b8%ad%e8%8b%b1%e5%8f%8c%e5%ad%97.mkv&tr=udp%3a%2f%2ftracker.opentrackr.org%3a1337%2fannounce&tr=udp%3a%2f%2fexodus.desync.com%3a6969%2fannounce\"\n" +
                    "\t}]\n" +
                    "}";*/
            AbsJson absJson = gson.fromJson(json, AbsJson.class);
            AbsXml data = absJson.toAbsXml();
            absXml(data, sourceKey);
            if (searchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, data, serial));
            } else if (quickSearchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, data));
            } else if (result != null) {
                if (result == detailResult) {
                    data.detailSerial = serial;
                    data = checkPush(data);
                    checkThunder(data, 0);
                } else {
                    result.postValue(data);
                }
            }
            return data;
        } catch (Exception e) {
            if (searchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SEARCH_RESULT, null, serial));
            } else if (quickSearchResult == result) {
                EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_QUICK_SEARCH_RESULT, null));
            } else if (result != null) {
                if (result == detailResult) {
                    // 失败也带代际号发空结果，让 Observer 能丢弃旧轮次的失败
                    AbsXml empty = new AbsXml();
                    empty.detailSerial = serial;
                    result.postValue(empty);
                } else {
                    result.postValue(null);
                }
            }
            return null;
        }
    }

    @Override
    protected void onCleared() {
        super.onCleared();
        listRequestSerial.incrementAndGet();
        OkGo.getInstance().cancelTag(listRequestTag);
        if (activeCategoryFuture != null) activeCategoryFuture.cancel(true);
        if (activeCategoryTimeout != null) activeCategoryTimeout.cancel(false);
        if (activeCategoryExecutor != null) activeCategoryExecutor.shutdownNow();
        categoryTimer.shutdownNow();
        closeExecutor(threadPoolGetPlay);

    }

    private void closeExecutor(ExecutorService executorService) {
        if (executorService != null) {
            try {
                executorService.shutdownNow();
            } catch (Throwable ignored) {
            }
        }
    }
}
