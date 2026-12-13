package com.github.tvbox.osc.update;

import android.os.Handler;
import android.os.Looper;

import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.util.LOG;
import com.google.gson.Gson;

import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 应用内更新检查：读取仓库根目录的 update.json（经 jsDelivr 分发，全程 HTTPS），判断是否有新版本。
 *
 * <p>只做检查，不下载、不安装 APK（v1.0.20 起由用户用浏览器下载后自行安装）。
 * 使用独立的 OkHttpClient 走系统信任链，不复用信任所有证书的全局 OkGo 客户端。
 */
public final class UpdateChecker {

    public interface Callback {
        /** 有可用更新。已在主线程回调。 */
        void onUpdateAvailable(UpdateInfo info);

        /** 无更新或检查失败，静默处理即可。已在主线程回调。 */
        void onNoUpdate();

        /** 网络失败或版本文件无法解析（区别于"确认没有新版本"）。默认按无更新处理。已在主线程回调。 */
        default void onCheckFailed() {
            onNoUpdate();
        }
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Gson GSON = new Gson();
    /** 清单只有几百字节；超过此大小必是异常源，截断放弃，不往内存里灌 */
    private static final int MAX_MANIFEST_BYTES = 1024 * 1024;
    private static volatile OkHttpClient client;

    private UpdateChecker() {
    }

    /**
     * 独立客户端：默认 SSLSocketFactory 即系统信任链，不复用被削弱的全局实例。
     */
    private static OkHttpClient client() {
        if (client == null) {
            synchronized (UpdateChecker.class) {
                if (client == null) {
                    client = new OkHttpClient.Builder()
                            .connectTimeout(6, TimeUnit.SECONDS)
                            // 清单几百字节：读超时不用给 60 秒，爬行源早点失败切下一个渠道
                            .readTimeout(20, TimeUnit.SECONDS)
                            .followSslRedirects(false)
                            .build();
                }
            }
        }
        return client;
    }

    /** 单渠道检查（兼容旧调用） */
    public static void check(final String endpoint, final Callback callback) {
        check(endpoint, null, callback);
    }

    /**
     * 双渠道检查：先主渠道（jsDelivr，HTTPS），全失败再试兜底渠道（GitHub Release 的 latest/download，
     * 由 {@link UpdateMirrors} 自动套加速镜像）。两者都是 HTTPS，避免清单被明文劫持后伪造 sha256。
     */
    public static void check(final String primary, final String fallback, final Callback callback) {
        java.util.List<String> list = new java.util.ArrayList<>(2);
        list.add(primary);
        list.add(fallback);
        check(list, callback);
    }

    /**
     * 多渠道检查：按顺序试每个清单地址，拿到合法清单就停。
     * 渠道顺序由调用方决定（当前 jsDelivr → GitHub Release → Gitee raw）：
     * Gitee 清单靠发版脚本同步、可能滞后，放最后只作 GitHub 两路全挂时的兜底，
     * 避免滞后清单先答"无新版本"把新版挡住。全部 HTTPS，避免清单被明文劫持后伪造 sha256。
     */
    public static void check(final java.util.List<String> channelUrls, final Callback callback) {
        final java.util.List<String> endpoints = new java.util.ArrayList<>();
        if (channelUrls != null) {
            for (String url : channelUrls) {
                if (url != null && !url.trim().isEmpty()
                        && (url.startsWith("https://") || url.startsWith("http://"))
                        && !endpoints.contains(url)) {
                    endpoints.add(url);
                }
            }
        }
        if (endpoints.isEmpty()) {
            MAIN.post(callback::onNoUpdate);
            return;
        }
        IO.execute(() -> {
            UpdateInfo info = null;
            // 任一渠道明确回答过（回了合法清单，或明确 404），就不算"检查失败"；
            // 但 404 只是"本渠道没有清单"，不能直接下"没有新版本"的结论——
            // 主渠道 jsDelivr 在新版刚推送时可能因 CDN 缓存滞后而 404，此时必须继续试兜底渠道，
            // 否则兜底渠道永远没机会生效。
            boolean anyDefinitive = false;
            for (String endpoint : endpoints) {
                for (String source : UpdateMirrors.candidates(endpoint)) {
                    String url = UpdateMirrors.resolve(source, endpoint);
                    if (url == null) continue;
                    try {
                        Request request = new Request.Builder().url(url).get().build();
                        try (Response response = client().newCall(request).execute()) {
                            ResponseBody body = response.body();
                            if (response.isSuccessful() && body != null) {
                                String manifest = readManifest(body);
                                UpdateInfo parsed = manifest == null ? null
                                        : GSON.fromJson(manifest, UpdateInfo.class);
                                if (parsed != null && parsed.versionCode > 0) {
                                    parsed.selectVariant(BuildConfig.FLAVOR);
                                    if (parsed.isValid()) {
                                        info = parsed;
                                        anyDefinitive = true;
                                        // 不在这里记 preferred：清单小文件连通不代表 APK 大文件下载快，
                                        // 首选源只由 UpdateDownloader 按实测下载速度决定。
                                        break;
                                    }
                                    // 不合法的 update.json：记一笔，继续试下一个源
                                    LOG.e("Update check: invalid update.json via " + UpdateMirrors.label(source));
                                }
                            } else if (response.code() == 404 && source.isEmpty()) {
                                // 该渠道明确 404：本渠道没有清单，记一笔后换下一个渠道继续试
                                anyDefinitive = true;
                                break;
                            }
                        }
                    } catch (Throwable th) {
                        LOG.e("Update check failed via " + UpdateMirrors.label(source) + ": " + th.getMessage());
                    }
                }
                // 拿到合法清单就停；只 404 不停，继续试下一个渠道
                if (info != null) break;
            }
            final UpdateInfo result = info;
            final boolean checkFailed = info == null && !anyDefinitive;
            MAIN.post(() -> {
                if (result != null && result.isValid() && result.versionCode > BuildConfig.VERSION_CODE) {
                    callback.onUpdateAvailable(result);
                } else if (checkFailed) {
                    callback.onCheckFailed();
                } else {
                    callback.onNoUpdate();
                }
            });
        });
    }

    /** 限量读清单正文：超过上限返回 null（异常源），不把无界响应读进内存 */
    private static String readManifest(ResponseBody body) throws java.io.IOException {
        try (java.io.InputStream in = body.byteStream()) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(1024);
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_MANIFEST_BYTES) return null;
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        }
    }
}
