package com.github.tvbox.osc.update;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.github.tvbox.osc.util.LOG;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 应用内 APK 下载器（v2.3.10 起：原来只把地址交给浏览器，部分电视没有可用浏览器）：
 * <ul>
 *   <li>优先复用已通过 SHA-256 校验的本地缓存，以及上次已下完只差改名的 .part；</li>
 *   <li>多源自动容错：清单配置的国内镜像（Gitee 等完整 URL）优先，GitHub 直连与
 *       加速代理兜底（见 {@link UpdateMirrors#downloadCandidates}）；</li>
 *   <li>下载太慢主动切源（宽限/测速窗口见下方常量），切源用 HTTP Range 断点续传拼字节，
 *       拼源校验失败则逐源纯净重下，坏镜像拖不死整个下载；</li>
 *   <li>流式写盘，完成后 SHA-256 校验，校验通过后才改名交给系统安装器；</li>
 *   <li>支持随时取消并清理临时文件。</li>
 * </ul>
 */
public final class UpdateDownloader {

    public interface Callback {
        void onProgress(int percent, long downloadedBytes, long totalBytes);
        void onSuccess(File apkFile);
        void onFailed(String reason);
        void onCancelled();
    }

    public static final class DownloadHandle {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile Call activeCall;

        public void cancel() {
            cancelled.set(true);
            Call call = activeCall;
            if (call != null) {
                try {
                    call.cancel();
                } catch (Throwable ignored) {
                }
            }
        }

        public boolean isCancelled() {
            return cancelled.get();
        }
    }

    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static volatile Handler mainHandler;
    private static volatile OkHttpClient client;
    private static final long MAX_APK_BYTES = 256L * 1024 * 1024;

    /** 慢速切换：首字节后先宽限这么久（连接爬坡），再开始测速，避免误杀起步慢的源 */
    private static final long SLOW_GRACE_MS = 4_000;
    /** 慢速切换测速窗口：每窗口算一次近期平均速度 */
    private static final long SLOW_WINDOW_MS = 6_000;
    /** 低于此速度（100KB/s，下 40MB 包要 7 分钟）视为爬行；下载成功且达到此速度的源才记为首选 */
    private static final long SLOW_MIN_BYTES_PER_SEC = 100L * 1024;
    /** 连续几个窗口都慢才切换：单个窗口慢可能只是网络抖动 */
    private static final int SLOW_WINDOWS_TO_SWITCH = 2;
    /** 剩余不足这么多就不再切换，下完比换源重连划算 */
    private static final long SLOW_MIN_REMAINING_BYTES = 2L * 1024 * 1024;
    /** 停顿看门狗：有源可切时，连续这么久没收到字节就放弃本源（测速窗口只在读到数据时
     *  运行，卡死/慢 TTFB 测不到，原来要等 60 秒 readTimeout 才切） */
    private static final long STALL_TIMEOUT_MS = 10_000;

    private UpdateDownloader() {
    }

    private static void postMain(Runnable runnable) {
        if (mainHandler == null) {
            synchronized (UpdateDownloader.class) {
                if (mainHandler == null) mainHandler = new Handler(Looper.getMainLooper());
            }
        }
        mainHandler.post(runnable);
    }

    private static OkHttpClient client() {
        if (client == null) {
            synchronized (UpdateDownloader.class) {
                if (client == null) {
                    client = new OkHttpClient.Builder()
                            .connectTimeout(10, TimeUnit.SECONDS)
                            // 移动网络切换/弱信号时允许较长空闲窗口；超时后保留 .part 并切换镜像续传。
                            .readTimeout(60, TimeUnit.SECONDS)
                            .followRedirects(true)
                            .followSslRedirects(true)
                            .build();
                }
            }
        }
        return client;
    }

    public static File getTargetApkFile(Context context, int versionCode) {
        File dir = new File(context.getCacheDir(), "updates");
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return new File(dir, "StarRiverTV-update-" + versionCode + ".apk");
    }

    public static DownloadHandle download(final Context context, final UpdateInfo info, final Callback callback) {
        final DownloadHandle handle = new DownloadHandle();
        final Context appContext = context.getApplicationContext();
        IO.execute(() -> runDownload(appContext, info, callback, handle));
        return handle;
    }

    private static void runDownload(Context context, UpdateInfo info, Callback callback, DownloadHandle handle) {
        if (info == null || !info.isValid()) {
            // 清单校验（isValid）本应挡住；真走到这里说明清单异常，
            // 宁可失败也不能跳过校验把未验的包交给安装器
            LOG.e("Update download aborted: invalid update info");
            postMain(() -> {
                if (!handle.isCancelled()) {
                    callback.onFailed("更新信息无效：下载地址必须为 HTTPS，且 SHA-256 必须为 64 位十六进制");
                }
            });
            return;
        }

        File target = getTargetApkFile(context, info.versionCode);
        File partFile = new File(target.getParentFile(), target.getName() + ".part");
        String expectedSha = info.sha256.trim().toLowerCase(Locale.ROOT);

        // 1. 复用已校验完整的本地缓存
        if (target.isFile() && target.length() > 0 && verifySha256(target, expectedSha)) {
            postMain(() -> {
                if (!handle.isCancelled()) {
                    callback.onProgress(100, target.length(), target.length());
                    callback.onSuccess(target);
                }
            });
            return;
        }

        cleanupOldApks(target.getParentFile(), target.getName(), partFile.getName());
        if (partFile.exists() && partFile.length() > MAX_APK_BYTES) deleteQuietly(partFile);
        // 进程若在文件全部落盘后、rename 前被系统回收，先校验并恢复完整临时包，避免重复下载。
        if (partFile.isFile() && partFile.length() > 0 && verifySha256(partFile, expectedSha)) {
            if (target.exists()) deleteQuietly(target);
            if (partFile.renameTo(target)) {
                final long recoveredSize = target.length();
                postMain(() -> {
                    if (!handle.isCancelled()) {
                        callback.onProgress(100, recoveredSize, recoveredSize);
                        callback.onSuccess(target);
                    }
                });
                return;
            }
        }
        if (target.exists()) {
            // 同版本缓存校验不过（损坏或清单已换包）：删掉腾空间，不留死文件
            deleteQuietly(target);
        }

        // 候选源为完整 URL：清单配置的国内镜像优先，GitHub 直连/加速代理兜底。
        List<String> urls = new ArrayList<>(UpdateMirrors.downloadCandidates(info.apkUrl, info.apkMirrors));
        if (urls.isEmpty()) {
            postMain(() -> {
                if (!handle.isCancelled()) callback.onFailed("没有可用的 HTTPS 下载地址");
            });
            return;
        }

        AttemptResult result = runCandidates(handle, urls, partFile, target,
                expectedSha, callback, true);
        if (result.kind == AttemptKind.FAILED && result.shaMismatch) {
            // 拼源字节里混进了坏数据：逐源纯净重下（不拼源），坏镜像拖不死整个下载
            result = runCandidates(handle, urls, partFile, target,
                    expectedSha, callback, false);
        }
        if (result.kind == AttemptKind.SUCCESS) {
            if (result.speedBps >= SLOW_MIN_BYTES_PER_SEC) {
                // 只记住真正下载快的源：清单小文件直连能通，不代表 APK 大文件直连不爬
                UpdateMirrors.rememberCandidate(info.apkUrl, result.url);
            }
            final long finalSize = target.length();
            postMain(() -> {
                if (!handle.isCancelled()) {
                    callback.onProgress(100, finalSize, finalSize);
                    callback.onSuccess(target);
                }
            });
        } else if (result.kind == AttemptKind.CANCELLED) {
            deleteQuietly(partFile);
            postMain(callback::onCancelled);
        } else {
            final String err = result.error == null ? "下载失败" : result.error;
            postMain(() -> {
                if (!handle.isCancelled()) {
                    callback.onFailed(err);
                }
            });
        }
    }

    /**
     * 依次尝试候选源：第一遍每个源试一次，太慢就主动切走并记下实测速度；
     * 全部源都慢时，按实测速度从快到慢再试一遍且不再因慢切换，用最快的源下完，不无限循环。
     * allowResume 时切源断点续传拼字节；不允许时每个源都从零纯净下载。
     */
    private static AttemptResult runCandidates(DownloadHandle handle, List<String> urls,
                                               File partFile, File target,
                                               String expectedSha, Callback callback,
                                               boolean allowResume) {
        Map<String, Long> slowSpeeds = new LinkedHashMap<>();
        // 若已有断点偏移被源站拒绝，只对该 URL 追加一次“从头下载”的重试；不反复循环坏源。
        Set<String> freshRetriedUrls = new HashSet<>();
        AttemptResult last = AttemptResult.failed("下载失败");
        // 只有一个源时无处可切，不做慢速切换，免得白重连一次
        boolean slowSwitch = urls.size() > 1;
        for (String url : urls) {
            if (handle.isCancelled()) return AttemptResult.cancelled();
            AttemptResult r = attemptWithFreshRetry(handle, url, partFile, target,
                    expectedSha, callback, slowSwitch, allowResume, freshRetriedUrls);
            if (r.kind == AttemptKind.SUCCESS || r.kind == AttemptKind.CANCELLED) return r;
            if (r.kind == AttemptKind.SLOW) {
                slowSpeeds.put(url, r.speedBps);
            } else {
                last = r;
                // 拼源模式下字节已混坏，继续拼没有意义，交给上层纯净重下
                if (r.shaMismatch && allowResume) return r;
            }
        }
        List<String> retry = new ArrayList<>(slowSpeeds.keySet());
        retry.sort((a, b) -> Long.compare(slowSpeeds.get(b), slowSpeeds.get(a)));
        for (String url : retry) {
            if (handle.isCancelled()) return AttemptResult.cancelled();
            AttemptResult r = attemptWithFreshRetry(handle, url, partFile, target,
                    expectedSha, callback, false, allowResume, freshRetriedUrls);
            if (r.kind == AttemptKind.SUCCESS || r.kind == AttemptKind.CANCELLED) return r;
            last = r;
            if (r.shaMismatch && allowResume) return r;
        }
        return last;
    }

    /**
     * 单源尝试；断点被拒（416）或 Content-Range 不匹配时 attempt 已清掉 .part 并标记
     * freshRetry，这里对同一 URL 从头重试一次（每个 URL 全程至多一次），再不行才切下一个源。
     */
    private static AttemptResult attemptWithFreshRetry(DownloadHandle handle, String url,
                                                       File partFile, File target, String expectedSha,
                                                       Callback callback, boolean slowSwitchEnabled,
                                                       boolean allowResume, Set<String> freshRetriedUrls) {
        AttemptResult r = attempt(handle, url, partFile, target,
                expectedSha, callback, slowSwitchEnabled, allowResume);
        if (r.freshRetry && !handle.isCancelled() && freshRetriedUrls.add(url)) {
            r = attempt(handle, url, partFile, target,
                    expectedSha, callback, slowSwitchEnabled, allowResume);
        }
        return r;
    }

    /**
     * 单个源的一次下载尝试。allowResume 时从 .part 已有字节断点续传（Range），
     * 服务器不支持 Range（回 200）就用当前连接从头下；slowSwitchEnabled 时监测吞吐，
     * 持续低于阈值就主动放弃本源（已下字节保留，供下一个源续传）。
     * 移动网络直连 GitHub 常不失败、只是爬（有数据 trickle，readTimeout 不触发），
     * 只靠失败切换永远轮不到镜像，必须按速度主动切。
     */
    private static AttemptResult attempt(DownloadHandle handle, String url,
                                         File partFile, File target, String expectedSha,
                                         Callback callback, boolean slowSwitchEnabled,
                                         boolean allowResume) {
        String label = label(url);
        if (url == null || url.isEmpty()) {
            return AttemptResult.failed("下载源不适用");
        }
        long offset = 0;
        if (allowResume && partFile.isFile()) {
            offset = partFile.length();
        } else if (partFile.exists()) {
            deleteQuietly(partFile);
        }
        if (offset > MAX_APK_BYTES) {
            deleteQuietly(partFile);
            offset = 0;
        }
        Request.Builder requestBuilder = new Request.Builder().url(url).get();
        if (offset > 0) {
            requestBuilder.header("Range", "bytes=" + offset + "-");
        }
        Call call = client().newCall(requestBuilder.build());
        handle.activeCall = call;
        // 停顿看门狗：响应头/数据长时间不来就取消本源，按慢速切走（已下字节保留续传）
        final AtomicBoolean stalled = new AtomicBoolean(false);
        final java.util.concurrent.atomic.AtomicLong lastByteMs =
                new java.util.concurrent.atomic.AtomicLong(System.currentTimeMillis());
        Thread watchdog = null;
        if (slowSwitchEnabled) {
            watchdog = new Thread(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    if (System.currentTimeMillis() - lastByteMs.get() > STALL_TIMEOUT_MS) {
                        stalled.set(true);
                        call.cancel();
                        return;
                    }
                }
            }, "update-stall-watchdog");
            watchdog.setDaemon(true);
            watchdog.start();
        }
        File backupFile = new File(partFile.getParentFile(), partFile.getName() + ".bak");
        boolean succeeded = false;
        try (Response response = call.execute()) {
            int code = response.code();
            if (code == 416 && offset > 0) {
                // 已有字节不少于文件总长：可能上次已下完只差校验
                if (verifySha256(partFile, expectedSha)) {
                    return finishSuccess(partFile, target, url, 0);
                }
                // 断点偏移超出服务器文件长度：清掉 .part，同一源从头重试一次
                deleteQuietly(partFile);
                return AttemptResult.freshRetry("服务器不接受当前断点位置");
            }
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) {
                LOG.e("Update download HTTP " + code + " via " + label);
                return AttemptResult.failed("HTTP " + code);
            }
            final boolean append;
            final long total;
            if (code == 206) {
                DownloadRange range = DownloadRange.parse(response.header("Content-Range"));
                if (range == null || !range.startsAt(offset)) {
                    LOG.e("Update download bad Content-Range via " + label
                            + ": " + response.header("Content-Range"));
                    deleteQuietly(partFile);
                    return offset > 0
                            ? AttemptResult.freshRetry("服务器返回的断点范围不匹配，已改为完整下载")
                            : AttemptResult.failed("服务器返回了无效的 Content-Range");
                }
                append = offset > 0;
                long contentLength = body.contentLength();
                total = range.total > 0 ? range.total
                        : (contentLength >= 0 ? offset + contentLength : -1L);
            } else if (code == 200) {
                // 源站不支持 Range：服务端从头返回，必须覆盖旧临时文件，不能重复追加。
                // 已有进度先备份：本源若中途失败/太慢，恢复备份供下一个源续传，
                // 不让一个不支持 Range 的源把已下进度清零。
                if (offset > 0 && partFile.isFile()) {
                    deleteQuietly(backupFile);
                    //noinspection ResultOfMethodCallIgnored
                    partFile.renameTo(backupFile);
                }
                append = false;
                offset = 0;
                total = body.contentLength();
            } else {
                return AttemptResult.failed("不支持的 HTTP 状态：" + code);
            }
            if (total > MAX_APK_BYTES) {
                LOG.e("Update download too large via " + label + ": " + total);
                deleteQuietly(partFile);
                return AttemptResult.failed("安装包超过大小限制");
            }
            long downloaded = offset;
            long firstByteMs = -1;
            long graceEndMs = -1;
            long windowStartMs = -1;
            long windowStartBytes = 0;
            long lastCheckMs = 0;
            int slowWindows = 0;
            int lastPercent = -1;
            long lastNotifyMs = 0;
            byte[] buf = new byte[64 * 1024];
            try (InputStream in = body.byteStream();
                 FileOutputStream fos = new FileOutputStream(partFile, append)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (handle.isCancelled()) {
                        return AttemptResult.cancelled();
                    }
                    fos.write(buf, 0, n);
                    downloaded += n;
                    lastByteMs.set(System.currentTimeMillis());
                    if (downloaded > MAX_APK_BYTES) {
                        call.cancel();
                        deleteQuietly(partFile);
                        LOG.e("Update download exceeded size limit via " + label);
                        return AttemptResult.failed("安装包超过大小限制");
                    }
                    long now = System.currentTimeMillis();
                    if (firstByteMs < 0) {
                        firstByteMs = now;
                        graceEndMs = now + SLOW_GRACE_MS;
                    }
                    if (slowSwitchEnabled && now - lastCheckMs >= 250) {
                        lastCheckMs = now;
                        if (windowStartMs < 0) {
                            if (now >= graceEndMs) {
                                windowStartMs = now;
                                windowStartBytes = downloaded;
                            }
                        } else if (now - windowStartMs >= SLOW_WINDOW_MS) {
                            long speed = (downloaded - windowStartBytes) * 1000 / (now - windowStartMs);
                            long remaining = total > 0 ? total - downloaded : Long.MAX_VALUE;
                            if (speed < SLOW_MIN_BYTES_PER_SEC && remaining > SLOW_MIN_REMAINING_BYTES) {
                                slowWindows++;
                                if (slowWindows >= SLOW_WINDOWS_TO_SWITCH) {
                                    LOG.e("Update download slow via " + label + ": "
                                            + (speed / 1024) + "KB/s, switching source");
                                    call.cancel();
                                    return AttemptResult.slow(speed);
                                }
                            } else {
                                slowWindows = 0;
                            }
                            windowStartMs = now;
                            windowStartBytes = downloaded;
                        }
                    }
                    int percent = total > 0 ? (int) Math.min(99, (downloaded * 100L) / total) : -1;
                    if (percent != lastPercent || now - lastNotifyMs >= 250) {
                        lastPercent = percent;
                        lastNotifyMs = now;
                        final int p = percent;
                        final long d = downloaded;
                        final long t = total;
                        postMain(() -> {
                            if (!handle.isCancelled()) {
                                callback.onProgress(p, d, t);
                            }
                        });
                    }
                }
                fos.flush();
            }
            if (handle.isCancelled()) {
                return AttemptResult.cancelled();
            }
            if (total > 0 && downloaded != total) {
                // 保留已下载字节，下个镜像通过 Range 继续；如果该镜像不支持 Range 会自动从头覆盖。
                LOG.e("Update download incomplete via " + label + ": " + downloaded + "/" + total);
                return AttemptResult.failed("下载未完成，已接收 " + downloaded + "/" + total + " 字节");
            }
            if (!verifySha256(partFile, expectedSha)) {
                LOG.e("Update sha256 mismatch via " + label);
                // 全长字节已证明是坏的，留着续传只会污染下一个源；清掉后逐源纯净重下
                deleteQuietly(partFile);
                return AttemptResult.shaMismatch();
            }
            long elapsedMs = firstByteMs > 0
                    ? Math.max(1, System.currentTimeMillis() - firstByteMs) : 1;
            long speed = (downloaded - offset) * 1000 / elapsedMs;
            AttemptResult ok = finishSuccess(partFile, target, url, speed);
            succeeded = ok.kind == AttemptKind.SUCCESS;
            return ok;
        } catch (Throwable th) {
            if (handle.isCancelled()) {
                return AttemptResult.cancelled();
            }
            if (stalled.get()) {
                LOG.e("Update download stalled via " + label + ", switching source");
                return AttemptResult.slow(0);
            }
            String error = th.getMessage() == null ? th.getClass().getSimpleName() : th.getMessage();
            LOG.e("Update download failed via " + label + ": " + error);
            return AttemptResult.failed(error);
        } finally {
            if (watchdog != null) watchdog.interrupt();
            // 200 覆盖备份的去留：成功删备份；失败/太慢且备份更长则恢复进度
            if (backupFile.isFile()) {
                if (succeeded || (partFile.isFile() && partFile.length() >= backupFile.length())) {
                    deleteQuietly(backupFile);
                } else {
                    deleteQuietly(partFile);
                    //noinspection ResultOfMethodCallIgnored
                    backupFile.renameTo(partFile);
                }
            }
            handle.activeCall = null;
        }
    }

    private static AttemptResult finishSuccess(File partFile, File target, String url, long speedBps) {
        if (target.exists()) {
            deleteQuietly(target);
        }
        if (!partFile.renameTo(target)) {
            return AttemptResult.failed("保存安装包失败");
        }
        return AttemptResult.success(url, speedBps);
    }

    /** 日志用源名称：只取 host，不把完整下载地址写进日志 */
    private static String label(String url) {
        if (url == null) return "unknown";
        int start = url.indexOf("://");
        if (start < 0) return url;
        int end = url.indexOf('/', start + 3);
        return end < 0 ? url.substring(start + 3) : url.substring(start + 3, end);
    }

    private enum AttemptKind {SUCCESS, FAILED, SLOW, CANCELLED}

    private static final class AttemptResult {
        final AttemptKind kind;
        final String url;
        final String error;
        final long speedBps;
        final boolean shaMismatch;
        /** 断点被拒/范围不匹配且 .part 已清：同一 URL 应从头重试一次 */
        final boolean freshRetry;

        private AttemptResult(AttemptKind kind, String url, String error,
                              long speedBps, boolean shaMismatch, boolean freshRetry) {
            this.kind = kind;
            this.url = url;
            this.error = error;
            this.speedBps = speedBps;
            this.shaMismatch = shaMismatch;
            this.freshRetry = freshRetry;
        }

        static AttemptResult success(String url, long speedBps) {
            return new AttemptResult(AttemptKind.SUCCESS, url, null, speedBps, false, false);
        }

        static AttemptResult failed(String error) {
            return new AttemptResult(AttemptKind.FAILED, null, error, 0, false, false);
        }

        static AttemptResult freshRetry(String error) {
            return new AttemptResult(AttemptKind.FAILED, null, error, 0, false, true);
        }

        static AttemptResult shaMismatch() {
            return new AttemptResult(AttemptKind.FAILED, null, "安装包校验失败", 0, true, false);
        }

        static AttemptResult slow(long speedBps) {
            return new AttemptResult(AttemptKind.SLOW, null, null, speedBps, false, false);
        }

        static AttemptResult cancelled() {
            return new AttemptResult(AttemptKind.CANCELLED, null, null, 0, false, false);
        }
    }

    static boolean verifySha256(File file, String expectedHex) {
        if (file == null || !file.isFile() || expectedHex == null || expectedHex.length() != 64) {
            return false;
        }
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                md.update(buf, 0, n);
            }
            return expectedHex.equalsIgnoreCase(bytesToHex(md.digest()));
        } catch (Throwable th) {
            return false;
        }
    }

    /**
     * 清理旧版本残留，但保留当前版本的 .part：进程被杀/重启后重新下载时
     * 还能断点续传，不必从零下几十 MB。.part 内容对不对由最终 SHA-256 校验兜底，
     * 拼坏了会走逐源纯净重下，不会把坏包交给安装器。
     * 只清理本下载器生成的 APK 临时文件，避免误删 updates 目录里的其他数据。
     */
    private static void cleanupOldApks(File dir, String keepName, String keepPartName) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName();
            if (name.equals(keepName) || name.equals(keepPartName)) continue;
            if (name.startsWith("StarRiverTV-update-") && (name.endsWith(".apk") || name.endsWith(".apk.part"))) {
                deleteQuietly(file);
            }
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    static String bytesToHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(Character.forDigit((value >> 4) & 0xF, 16));
            builder.append(Character.forDigit(value & 0xF, 16));
        }
        return builder.toString();
    }
}
