package com.github.tvbox.osc.update;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.github.tvbox.osc.util.LOG;

import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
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

/** 应用内 APK 下载器：自有镜像优先、HTTP Range 断点续传、SHA-256 校验后再交系统安装器。 */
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
            postMain(() -> callback.onFailed("更新信息无效：下载地址必须为 HTTPS，且 SHA-256 必须为 64 位十六进制"));
            return;
        }

        File target = getTargetApkFile(context, info.versionCode);
        File partFile = new File(target.getParentFile(), target.getName() + ".part");
        String expectedSha = info.sha256.trim().toLowerCase(Locale.ROOT);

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

        List<String> urls = new ArrayList<>(UpdateMirrors.downloadCandidates(info.apkUrl, info.apkMirrors));
        if (urls.isEmpty()) {
            postMain(() -> callback.onFailed("没有可用的 HTTPS 下载地址"));
            return;
        }

        String lastError = "下载失败";
        // 若已有断点偏移被源站拒绝，只对该 URL 追加一次“从头下载”的重试；不反复循环坏源。
        Set<String> freshRetryUrls = new HashSet<>();
        for (int urlIndex = 0; urlIndex < urls.size(); urlIndex++) {
            String url = urls.get(urlIndex);
            if (handle.isCancelled()) {
                deleteQuietly(partFile);
                postMain(callback::onCancelled);
                return;
            }

            long requestedOffset = partFile.isFile() ? partFile.length() : 0L;
            boolean discardPartial = false;
            Call call = null;
            try {
                Request.Builder requestBuilder = new Request.Builder().url(url).get();
                if (requestedOffset > 0) requestBuilder.header("Range", "bytes=" + requestedOffset + "-");

                call = client().newCall(requestBuilder.build());
                handle.activeCall = call;
                try (Response response = call.execute()) {
                    ResponseBody body = response.body();
                    if (response.code() == 416) {
                        lastError = "服务器不接受当前断点位置";
                        if (requestedOffset > 0 && freshRetryUrls.add(url)) {
                            // 断点偏移超出服务器文件长度：同一源站再请求一次完整文件，随后才切下一个镜像。
                            deleteQuietly(partFile);
                            urls.add(urlIndex + 1, url);
                        }
                        continue;
                    }
                    if (!response.isSuccessful() || body == null) {
                        lastError = "HTTP " + response.code();
                        LOG.e("Update download HTTP " + response.code() + " from " + url);
                        continue;
                    }

                    final boolean append;
                    final long total;
                    if (response.code() == 206) {
                        DownloadRange range = DownloadRange.parse(response.header("Content-Range"));
                        if (range == null || !range.startsAt(requestedOffset)) {
                            if (requestedOffset > 0 && freshRetryUrls.add(url)) {
                                deleteQuietly(partFile);
                                urls.add(urlIndex + 1, url);
                                lastError = "服务器返回的断点范围不匹配，已改为完整下载";
                                continue;
                            }
                            discardPartial = true;
                            throw new IOException("服务器返回了无效的 Content-Range");
                        }
                        append = requestedOffset > 0;
                        long responseBytes = body.contentLength();
                        total = range.total > 0 ? range.total
                                : (responseBytes > 0 ? requestedOffset + responseBytes : -1L);
                    } else if (response.code() == 200) {
                        // 源站不支持 Range：服务端从头返回，必须覆盖旧临时文件，不能重复追加。
                        append = false;
                        total = body.contentLength();
                    } else {
                        lastError = "不支持的 HTTP 状态：" + response.code();
                        continue;
                    }

                    if (total > MAX_APK_BYTES) {
                        discardPartial = true;
                        throw new IOException("安装包超过大小限制");
                    }

                    long downloaded = append ? requestedOffset : 0L;
                    int lastPercent = -1;
                    long lastNotifyMs = 0L;
                    byte[] buffer = new byte[32 * 1024];
                    try (InputStream input = body.byteStream();
                         FileOutputStream output = new FileOutputStream(partFile, append)) {
                        int count;
                        while ((count = input.read(buffer)) != -1) {
                            if (handle.isCancelled()) break;
                            output.write(buffer, 0, count);
                            downloaded += count;
                            if (downloaded > MAX_APK_BYTES) {
                                discardPartial = true;
                                throw new IOException("安装包超过大小限制");
                            }
                            int percent = total > 0 ? (int) Math.min(99L, downloaded * 100L / total) : -1;
                            long now = System.currentTimeMillis();
                            if (percent != lastPercent || now - lastNotifyMs >= 250L) {
                                lastPercent = percent;
                                lastNotifyMs = now;
                                final int progress = percent;
                                final long current = downloaded;
                                final long expected = total;
                                postMain(() -> {
                                    if (!handle.isCancelled()) callback.onProgress(progress, current, expected);
                                });
                            }
                        }
                        output.flush();
                    }

                    if (handle.isCancelled()) {
                        deleteQuietly(partFile);
                        postMain(callback::onCancelled);
                        return;
                    }
                    if (total > 0 && downloaded != total) {
                        // 保留已下载字节，下个镜像通过 Range 继续；如果该镜像不支持 Range 会自动从头覆盖。
                        throw new EOFException("下载未完成，已接收 " + downloaded + "/" + total + " 字节");
                    }
                    if (!verifySha256(partFile, expectedSha)) {
                        discardPartial = true;
                        throw new IOException("SHA-256 校验失败");
                    }
                    if (target.exists() && !target.delete()) {
                        throw new IOException("无法替换旧安装包");
                    }
                    if (!partFile.renameTo(target)) {
                        throw new IOException("保存安装包失败");
                    }

                    UpdateMirrors.rememberCandidate(info.apkUrl, url);
                    final long finalSize = target.length();
                    postMain(() -> {
                        if (!handle.isCancelled()) {
                            callback.onProgress(100, finalSize, finalSize);
                            callback.onSuccess(target);
                        }
                    });
                    return;
                }
            } catch (Exception e) {
                lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                LOG.e("Update download failed from " + url + ": " + lastError);
                if (discardPartial) deleteQuietly(partFile);
                if (handle.isCancelled()) {
                    deleteQuietly(partFile);
                    postMain(callback::onCancelled);
                    return;
                }
                // 网络超时/断流时保留 .part，下一镜像继续 Range；内容校验或 Range 元数据异常则清理重来。
            } finally {
                handle.activeCall = null;
            }
        }

        final String error = lastError;
        postMain(() -> {
            if (!handle.isCancelled()) callback.onFailed(error);
            else callback.onCancelled();
        });
    }

    static boolean verifySha256(File file, String expectedHex) {
        if (file == null || !file.isFile() || expectedHex == null || expectedHex.length() != 64) return false;
        try (InputStream input = new FileInputStream(file)) {
            java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[32 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
            return expectedHex.equalsIgnoreCase(bytesToHex(digest.digest()));
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void cleanupOldApks(File dir, String keepName, String keepPartName) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName();
            if (name.equals(keepName) || name.equals(keepPartName)) continue;
            // 只清理本下载器生成的 APK 临时文件，避免误删 updates 目录里的其他数据。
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
