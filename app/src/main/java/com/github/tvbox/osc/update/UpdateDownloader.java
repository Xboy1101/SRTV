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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
 *   <li>优先复用已通过 SHA-256 校验的本地缓存，避免重复下载；</li>
 *   <li>多源（Gitee 镜像 + GitHub 直连 + 加速镜像）自动容错切换，下载太慢主动切源并断点续传；</li>
 *   <li>流式写盘，完成后 SHA-256 校验，校验通过后原子重命名；</li>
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
            Call c = activeCall;
            if (c != null) {
                try {
                    c.cancel();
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

    /** 安装包体积上限：正常 APK 约 40MB；超过即判定镜像异常，不再继续灌包 */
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

    private UpdateDownloader() {
    }

    private static void postMain(Runnable r) {
        if (mainHandler == null) {
            synchronized (UpdateDownloader.class) {
                if (mainHandler == null) {
                    mainHandler = new Handler(Looper.getMainLooper());
                }
            }
        }
        mainHandler.post(r);
    }

    private static OkHttpClient client() {
        if (client == null) {
            synchronized (UpdateDownloader.class) {
                if (client == null) {
                    client = new OkHttpClient.Builder()
                            .connectTimeout(10, TimeUnit.SECONDS)
                            .readTimeout(30, TimeUnit.SECONDS)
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
        final Context appCtx = context.getApplicationContext();
        IO.execute(() -> {
            File target = getTargetApkFile(appCtx, info.versionCode);
            String expectedSha = info.sha256 == null ? "" : info.sha256.trim().toLowerCase(Locale.ROOT);
            if (expectedSha.length() != 64) {
                // 清单校验（isValid）本应挡住；真走到这里说明清单异常，
                // 宁可失败也不能跳过校验把未验的包交给安装器
                LOG.e("Update download aborted: invalid sha256 in manifest");
                postMain(() -> {
                    if (!handle.isCancelled()) {
                        callback.onFailed("更新信息无效");
                    }
                });
                return;
            }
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
            if (target.exists()) {
                // 同版本缓存校验不过（损坏或清单已换包）：删掉腾空间，不留死文件
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
            cleanupOldApks(target.getParentFile(), target.getName());
            File partFile = new File(target.getParentFile(), target.getName() + ".part");

            List<String> prefixes = UpdateMirrors.candidates(info.apkUrl);
            AttemptResult result = runCandidates(handle, prefixes, info, partFile, target,
                    expectedSha, callback, true);
            if (result.kind == AttemptKind.FAILED && result.shaMismatch) {
                // 拼源字节里混进了坏数据：逐源纯净重下（不拼源），坏镜像拖不死整个下载
                result = runCandidates(handle, prefixes, info, partFile, target,
                        expectedSha, callback, false);
            }
            if (result.kind == AttemptKind.SUCCESS) {
                if (result.speedBps >= SLOW_MIN_BYTES_PER_SEC) {
                    // 只记住真正下载快的源：清单小文件直连能通，不代表 APK 大文件直连不爬
                    UpdateMirrors.remember(result.prefix);
                }
                final long finalSize = target.length();
                postMain(() -> {
                    if (!handle.isCancelled()) {
                        callback.onProgress(100, finalSize, finalSize);
                        callback.onSuccess(target);
                    }
                });
            } else if (result.kind == AttemptKind.CANCELLED) {
                //noinspection ResultOfMethodCallIgnored
                partFile.delete();
                postMain(callback::onCancelled);
            } else {
                final String err = result.error == null ? "下载失败" : result.error;
                postMain(() -> {
                    if (!handle.isCancelled()) {
                        callback.onFailed(err);
                    }
                });
            }
        });
        return handle;
    }

    /**
     * 依次尝试候选源：第一遍每个源试一次，太慢就主动切走并记下实测速度；
     * 全部源都慢时，按实测速度从快到慢再试一遍且不再因慢切换，用最快的源下完，不无限循环。
     * allowResume 时切源断点续传拼字节；不允许时每个源都从零纯净下载。
     */
    private static AttemptResult runCandidates(DownloadHandle handle, List<String> prefixes,
                                               UpdateInfo info, File partFile, File target,
                                               String expectedSha, Callback callback,
                                               boolean allowResume) {
        Map<String, Long> slowSpeeds = new LinkedHashMap<>();
        AttemptResult last = AttemptResult.failed("下载失败");
        // 只有一个源时无处可切，不做慢速切换，免得白重连一次
        boolean slowSwitch = prefixes.size() > 1;
        for (String prefix : prefixes) {
            if (handle.isCancelled()) return AttemptResult.cancelled();
            AttemptResult r = attempt(handle, prefix, info.apkUrl, partFile, target,
                    expectedSha, callback, slowSwitch, allowResume);
            if (r.kind == AttemptKind.SUCCESS || r.kind == AttemptKind.CANCELLED) return r;
            if (r.kind == AttemptKind.SLOW) {
                slowSpeeds.put(prefix, r.speedBps);
            } else {
                last = r;
                // 拼源模式下字节已混坏，继续拼没有意义，交给上层纯净重下
                if (r.shaMismatch && allowResume) return r;
            }
        }
        List<String> retry = new ArrayList<>(slowSpeeds.keySet());
        retry.sort((a, b) -> Long.compare(slowSpeeds.get(b), slowSpeeds.get(a)));
        for (String prefix : retry) {
            if (handle.isCancelled()) return AttemptResult.cancelled();
            AttemptResult r = attempt(handle, prefix, info.apkUrl, partFile, target,
                    expectedSha, callback, false, allowResume);
            if (r.kind == AttemptKind.SUCCESS || r.kind == AttemptKind.CANCELLED) return r;
            last = r;
            if (r.shaMismatch && allowResume) return r;
        }
        return last;
    }

    /**
     * 单个源的一次下载尝试。allowResume 时从 .part 已有字节断点续传（Range），
     * 服务器不支持 Range（回 200）就用当前连接从头下；slowSwitchEnabled 时监测吞吐，
     * 持续低于阈值就主动放弃本源（已下字节保留，供下一个源续传）。
     * 移动网络直连 GitHub 常不失败、只是爬（有数据 trickle，readTimeout 不触发），
     * 只靠失败切换永远轮不到镜像，必须按速度主动切。
     */
    private static AttemptResult attempt(DownloadHandle handle, String prefix, String apkUrl,
                                         File partFile, File target, String expectedSha,
                                         Callback callback, boolean slowSwitchEnabled,
                                         boolean allowResume) {
        String label = UpdateMirrors.label(prefix);
        String url = UpdateMirrors.resolve(prefix, apkUrl);
        if (url == null) {
            return AttemptResult.failed("下载源不适用");
        }
        long offset = 0;
        if (allowResume && partFile.isFile()) {
            offset = partFile.length();
        } else if (partFile.exists()) {
            //noinspection ResultOfMethodCallIgnored
            partFile.delete();
        }
        if (offset > MAX_APK_BYTES) {
            //noinspection ResultOfMethodCallIgnored
            partFile.delete();
            offset = 0;
        }
        Request.Builder requestBuilder = new Request.Builder().url(url).get();
        if (offset > 0) {
            requestBuilder.header("Range", "bytes=" + offset + "-");
        }
        Call call = client().newCall(requestBuilder.build());
        handle.activeCall = call;
        try (Response response = call.execute()) {
            int code = response.code();
            if (code == 416 && offset > 0) {
                // 已有字节不少于文件总长：可能上次已下完只差校验
                if (verifySha256(partFile, expectedSha)) {
                    return finishSuccess(partFile, target, prefix, 0);
                }
                //noinspection ResultOfMethodCallIgnored
                partFile.delete();
                return AttemptResult.failed("HTTP 416");
            }
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) {
                LOG.e("Update download HTTP " + code + " via " + label);
                return AttemptResult.failed("HTTP " + code);
            }
            boolean partial = code == 206;
            long[] contentRange = parseContentRange(response.header("Content-Range"));
            if (partial && offset > 0 && contentRange[0] >= 0 && contentRange[0] != offset) {
                LOG.e("Update download bad Content-Range via " + label
                        + ": " + response.header("Content-Range"));
                return AttemptResult.failed("镜像响应异常");
            }
            if (!partial) {
                offset = 0; // 服务器忽略 Range：用当前连接从头下
            }
            long contentLength = body.contentLength();
            long total = contentLength >= 0 ? offset + contentLength : contentRange[1];
            if (total > MAX_APK_BYTES) {
                LOG.e("Update download too large via " + label + ": " + total);
                return AttemptResult.failed("安装包过大");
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
                 FileOutputStream fos = new FileOutputStream(partFile, partial && offset > 0)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (handle.isCancelled()) {
                        return AttemptResult.cancelled();
                    }
                    fos.write(buf, 0, n);
                    downloaded += n;
                    if (downloaded > MAX_APK_BYTES) {
                        call.cancel();
                        //noinspection ResultOfMethodCallIgnored
                        partFile.delete();
                        LOG.e("Update download exceeded size limit via " + label);
                        return AttemptResult.failed("安装包过大");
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
            if (total > 0 && downloaded < total) {
                // 连接提前结束：保留已下字节，下一个源续传
                LOG.e("Update download incomplete via " + label + ": " + downloaded + "/" + total);
                return AttemptResult.failed("下载不完整");
            }
            if (!verifySha256(partFile, expectedSha)) {
                LOG.e("Update sha256 mismatch via " + label);
                return AttemptResult.shaMismatch();
            }
            long elapsedMs = firstByteMs > 0
                    ? Math.max(1, System.currentTimeMillis() - firstByteMs) : 1;
            long speed = (downloaded - offset) * 1000 / elapsedMs;
            return finishSuccess(partFile, target, prefix, speed);
        } catch (Throwable th) {
            if (handle.isCancelled()) {
                return AttemptResult.cancelled();
            }
            String error = th.getMessage() == null ? th.getClass().getSimpleName() : th.getMessage();
            LOG.e("Update download failed via " + label + ": " + error);
            return AttemptResult.failed(error);
        } finally {
            handle.activeCall = null;
        }
    }

    private static AttemptResult finishSuccess(File partFile, File target, String prefix, long speedBps) {
        if (target.exists()) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
        }
        if (!partFile.renameTo(target)) {
            return AttemptResult.failed("保存安装包失败");
        }
        return AttemptResult.success(prefix, speedBps);
    }

    /** 解析 Content-Range（"bytes start-end/total"），解析不了的项为 -1 */
    private static long[] parseContentRange(String header) {
        long[] result = {-1, -1};
        if (header == null) return result;
        try {
            String value = header.trim();
            if (value.startsWith("bytes")) value = value.substring(5).trim();
            int dash = value.indexOf('-');
            int slash = value.indexOf('/');
            if (dash > 0) result[0] = Long.parseLong(value.substring(0, dash).trim());
            if (slash >= 0) {
                String totalPart = value.substring(slash + 1).trim();
                if (!totalPart.equals("*")) result[1] = Long.parseLong(totalPart);
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    private enum AttemptKind {SUCCESS, FAILED, SLOW, CANCELLED}

    private static final class AttemptResult {
        final AttemptKind kind;
        final String prefix;
        final String error;
        final long speedBps;
        final boolean shaMismatch;

        private AttemptResult(AttemptKind kind, String prefix, String error,
                              long speedBps, boolean shaMismatch) {
            this.kind = kind;
            this.prefix = prefix;
            this.error = error;
            this.speedBps = speedBps;
            this.shaMismatch = shaMismatch;
        }

        static AttemptResult success(String prefix, long speedBps) {
            return new AttemptResult(AttemptKind.SUCCESS, prefix, null, speedBps, false);
        }

        static AttemptResult failed(String error) {
            return new AttemptResult(AttemptKind.FAILED, null, error, 0, false);
        }

        static AttemptResult shaMismatch() {
            return new AttemptResult(AttemptKind.FAILED, null, "安装包校验失败", 0, true);
        }

        static AttemptResult slow(long speedBps) {
            return new AttemptResult(AttemptKind.SLOW, null, null, speedBps, false);
        }

        static AttemptResult cancelled() {
            return new AttemptResult(AttemptKind.CANCELLED, null, null, 0, false);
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
     */
    private static void cleanupOldApks(File dir, String keepName) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        String keepPart = keepName + ".part";
        for (File f : files) {
            String name = f.getName();
            if (!name.equals(keepName) && !name.equals(keepPart)) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
    }

    static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
