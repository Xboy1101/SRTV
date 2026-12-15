package xyz.doikki.videoplayer.exo;

import android.annotation.SuppressLint;
import android.content.Context;
import android.net.Uri;
import android.text.TextUtils;

import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.util.Util;
import androidx.media3.database.StandaloneDatabaseProvider;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.cache.Cache;
import androidx.media3.datasource.cache.CacheDataSource;
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor;
import androidx.media3.datasource.cache.SimpleCache;
import androidx.media3.datasource.rtmp.RtmpDataSource;
import androidx.media3.exoplayer.dash.DashMediaSource;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.rtsp.RtspMediaSource;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.extractor.DefaultExtractorsFactory;
import androidx.media3.extractor.ExtractorsFactory;
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory;
import androidx.media3.extractor.ts.TsExtractor;

import com.github.tvbox.osc.util.FileUtils;

import java.io.File;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.util.HashMap;
import java.util.Map;

import okhttp3.OkHttpClient;

public final class ExoMediaSourceHelper {

    private static volatile ExoMediaSourceHelper sInstance;

    private final String mUserAgent;
    private final Context mAppContext;
    private volatile OkHttpClient mOkClient = null;
    private volatile Cache mCache;

    @SuppressLint("UnsafeOptInUsageError")
    private ExoMediaSourceHelper(Context context) {
        mAppContext = context.getApplicationContext();
        mUserAgent = Util.getUserAgent(mAppContext, mAppContext.getApplicationInfo().name);
    }

    public static ExoMediaSourceHelper getInstance(Context context) {
        if (sInstance == null) {
            synchronized (ExoMediaSourceHelper.class) {
                if (sInstance == null) {
                    sInstance = new ExoMediaSourceHelper(context);
                }
            }
        }
        return sInstance;
    }

    private static MediaItem getMediaItem(String uri, int errorCode) {
        MediaItem.Builder builder = new MediaItem.Builder().setUri(Uri.parse(uri.trim().replace("\\", "")));
        if (errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
            builder.setMimeType(MimeTypes.APPLICATION_M3U8);
        return builder.build();
    }

    @SuppressLint("UnsafeOptInUsageError")
    private static synchronized ExtractorsFactory getExtractorsFactory() {
        return new DefaultExtractorsFactory()
                .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS)
                .setTsExtractorTimestampSearchBytes(TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES * 3);
    }

    public void setOkClient(OkHttpClient client) {
        mOkClient = client;
    }

    public MediaSource getMediaSource(String uri) {
        return getMediaSource(uri, null, false);
    }

    public MediaSource getMediaSource(String uri, Map<String, String> headers) {
        return getMediaSource(uri, headers, false);
    }

    public MediaSource getMediaSource(String uri, boolean isCache) {
        return getMediaSource(uri, null, isCache);
    }

    public MediaSource getMediaSource(String uri, Map<String, String> headers, boolean isCache) {
        return getMediaSource(uri, headers, isCache, -1, false);
    }

    @SuppressLint("UnsafeOptInUsageError")
    public MediaSource getMediaSource(String uri, Map<String, String> headers, boolean isCache, int errorCode) {
        return getMediaSource(uri, headers, isCache, errorCode, false);
    }

    /**
     * @param forceProgressive 本次请求强制按渐进式解析（无扩展名地址被误判 HLS
     *                         后的单次回退）。按请求传参，不放单例全局标志，
     *                         避免换片/并发时被下一条无关地址消费。
     */
    @SuppressLint("UnsafeOptInUsageError")
    public MediaSource getMediaSource(String uri, Map<String, String> headers, boolean isCache,
                                      int errorCode, boolean forceProgressive) {
        return getMediaSource(uri, headers, isCache, errorCode, forceProgressive, null, 0);
    }

    /**
     * Creates a source with an optional per-source SOCKS proxy. Proxy settings are deliberately
     * not stored on this singleton: detail preview and full-screen players may coexist.
     */
    @SuppressLint("UnsafeOptInUsageError")
    public MediaSource getMediaSource(String uri, Map<String, String> headers, boolean isCache,
                                      int errorCode, boolean forceProgressive,
                                      String proxyHost, int proxyPort) {
        Uri contentUri = Uri.parse(uri);
        String contentScheme = contentUri.getScheme();
        if ("rtmp".equalsIgnoreCase(contentScheme)) {
            return new ProgressiveMediaSource.Factory(new RtmpDataSource.Factory())
                    .createMediaSource(MediaItem.fromUri(contentUri));
        } else if ("rtsp".equalsIgnoreCase(contentScheme)) {
            return new RtspMediaSource.Factory().createMediaSource(MediaItem.fromUri(contentUri));
        }
        int contentType = inferContentType(uri);
        if (forceProgressive) {
            contentType = C.TYPE_OTHER;
        }
        HttpDataSource.Factory httpFactory = createHttpDataSourceFactory(headers, proxyHost, proxyPort);
        DataSource.Factory factory = isCache
                ? getCacheDataSourceFactory(httpFactory)
                : getDataSourceFactory(httpFactory);

        if (errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED) {
            return new DefaultMediaSourceFactory(getDataSourceFactory(httpFactory), getExtractorsFactory())
                    .createMediaSource(getMediaItem(uri, errorCode));
        }
        switch (contentType) {
            case C.TYPE_DASH:
                return new DashMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(contentUri));
            case C.TYPE_HLS:
                return new HlsMediaSource.Factory(httpFactory)
                        .setAllowChunklessPreparation(true)
                        .setExtractorFactory(new MyHlsExtractorFactory())
                        .createMediaSource(MediaItem.fromUri(contentUri));
            default:
            case C.TYPE_OTHER:
                // 与解析失败回退路径统一 extractors 配置（含 HDMV DTS flag），
                // TS/DTS 场景不再两套解析行为
                return new ProgressiveMediaSource.Factory(factory, getExtractorsFactory())
                        .createMediaSource(MediaItem.fromUri(contentUri));
        }
    }

    /**
     * 按 Uri path 的扩展名判断类型，query/fragment 里出现 .mpd/m3u8 字样不再误判；
     * 仅保留 type=mpd 这个显式 query 参数作为 DASH 提示。
     */
    @SuppressLint("UnsafeOptInUsageError")
    private int inferContentType(String fileName) {
        Uri uri = Uri.parse(fileName);
        String path = uri.getPath();
        String lowerPath = path == null ? "" : path.toLowerCase(java.util.Locale.ROOT);
        if (lowerPath.endsWith(".mpd") || "mpd".equalsIgnoreCase(uri.getQueryParameter("type"))) {
            return C.TYPE_DASH;
        }
        if (lowerPath.endsWith(".m3u8") || lowerPath.endsWith(".m3u")) {
            return C.TYPE_HLS;
        }
        // 明确的渐进式文件扩展名
        if (lowerPath.matches(".*\\.(mp4|flv|mkv|mov|avi|webm|ts|mp3|aac|m4a|wma)$")) {
            return C.TYPE_OTHER;
        }
        // 没有扩展名的 http(s) 直链：直播接口常返回 http://host/123456 这种地址，
        // 内容其实是 HLS 清单（302 跳转到 m3u8）。按渐进式解析会直接失败，这里按 HLS 处理，
        // 若真的不是 HLS，onPlayerError 会以 forceProgressive 参数回退一次。
        String scheme = uri.getScheme();
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            return C.TYPE_HLS;
        }
        return C.TYPE_OTHER;
    }

    @SuppressLint("UnsafeOptInUsageError")
    private DataSource.Factory getCacheDataSourceFactory(HttpDataSource.Factory httpFactory) {
        Cache cache = mCache;
        if (cache == null) {
            synchronized (this) {
                cache = mCache;
                if (cache == null) {
                    cache = newCache();
                    mCache = cache;
                }
            }
        }
        return new CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(getDataSourceFactory(httpFactory))
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR);
    }

    @SuppressLint("UnsafeOptInUsageError")
    private Cache newCache() {
        return new SimpleCache(
                new File(FileUtils.getExternalCachePath(), "exo-video-cache"),
                new LeastRecentlyUsedCacheEvictor(512 * 1024 * 1024),
                new StandaloneDatabaseProvider(mAppContext));
    }

    private DataSource.Factory getDataSourceFactory(HttpDataSource.Factory httpFactory) {
        return new DefaultDataSource.Factory(mAppContext, httpFactory);
    }

    /** 按本次播放请求独立构造 WarmMediaDataSource.Factory，消除跨视频 User-Agent / Header 污染。 */
    @SuppressLint("UnsafeOptInUsageError")
    private HttpDataSource.Factory createHttpDataSourceFactory(Map<String, String> headers,
                                                                 String proxyHost, int proxyPort) {
        OkHttpClient client = mOkClient;
        if (client == null) {
            client = new OkHttpClient();
        }
        if (!TextUtils.isEmpty(proxyHost) && proxyPort > 0 && proxyPort <= 65535) {
            // SOCKS 代理的 DNS 在网络连接时解析，避免 Exo 播放回调线程因域名解析阻塞。
            Proxy proxy = new Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(proxyHost, proxyPort));
            client = client.newBuilder().proxy(proxy).build();
        }
        String ua = mUserAgent;
        Map<String, String> cleaned = null;
        if (headers != null && !headers.isEmpty()) {
            cleaned = new HashMap<>(headers.size());
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                String k = entry.getKey();
                String v = entry.getValue();
                if (k == null || v == null) continue;
                String trimmed = v.trim();
                if ("User-Agent".equalsIgnoreCase(k)) {
                    if (!TextUtils.isEmpty(trimmed)) {
                        ua = trimmed;
                    }
                } else {
                    cleaned.put(k, trimmed);
                }
            }
        }
        WarmMediaDataSource.Factory factory = new WarmMediaDataSource.Factory(client)
                .setUserAgent(ua);
        if (cleaned != null && !cleaned.isEmpty()) {
            factory.setDefaultRequestProperties(cleaned);
        }
        return factory;
    }

    public void setCache(Cache cache) {
        this.mCache = cache;
    }

}
