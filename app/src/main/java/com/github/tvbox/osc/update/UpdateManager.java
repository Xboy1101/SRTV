package com.github.tvbox.osc.update;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.ui.dialog.TipDialog;
import com.github.tvbox.osc.util.LOG;

import java.io.File;
import java.util.Locale;

/**
 * 更新流程：检查 → 提示 → 应用内下载（带进度、SHA-256 校验）→ 交系统安装器。
 *
 * <p>v2.3.10 起改为应用内下载安装：部分电视调不起浏览器，只能靠 App 自己把安装包下载下来。
 * 申请了 `REQUEST_INSTALL_PACKAGES`，但**仅在系统已授权时**才调系统安装器；
 * 未授权时引导用户去系统设置开启，仍不行则回退浏览器下载（见 {@link #installApk}）。
 *
 * <p>每次进程生命周期内只自动提示一次，避免用户每回到首页都被打断。
 */
public final class UpdateManager {

    private static boolean promptedThisSession;
    /** 本进程内是否已经发起过自动检查 */
    private static boolean autoCheckStarted;

    private UpdateManager() {
    }

    /** 进入首页时静默检查，只有发现新版本才提示 */
    public static void checkOnHome(final Activity activity) {
        if (activity == null || activity.isFinishing() || promptedThisSession || autoCheckStarted) return;
        // 注意：本应用没有"首次使用声明"流程，注释里旧的"声明同意后再触发"说法已不适用；
        // 自动检查直接在首页启动/回到首页时触发，失败时静默（onCheckFailed 里会把
        // autoCheckStarted 复位，下次回到首页再试）。
        String endpoint = activity.getString(R.string.update_check_url);
        if (endpoint == null || endpoint.trim().isEmpty()) return;
        autoCheckStarted = true;

        UpdateChecker.check(channelEndpoints(activity), new UpdateChecker.Callback() {
            @Override
            public void onUpdateAvailable(UpdateInfo info) {
                if (activity.isFinishing() || promptedThisSession) return;
                promptedThisSession = true;
                promptUpdate(activity, info);
            }

            @Override
            public void onNoUpdate() {
                // 静默：自动检查没有新版本或失败都不打扰用户
            }

            @Override
            public void onCheckFailed() {
                // 检查失败（如启动时断网）不算"已检查过"：复位标记，下次回到首页时再自动试一次。
                // 只复位失败分支；确认无更新时不复位，避免每次回首页都重复请求。
                autoCheckStarted = false;
            }
        });
    }

    /** 关于页"检查更新"：手动触发，无更新或失败时给出提示 */
    public static void checkManually(final Activity activity) {
        if (activity == null || activity.isFinishing()) return;
        String endpoint = activity.getString(R.string.update_check_url);
        // 本分支不发布到上游的 GitHub Releases，update_check_url 为空表示没有更新渠道。
        // 明确告知，而不是走 check("") 然后谎报"已是最新版本"。
        if (endpoint == null || endpoint.trim().isEmpty()) {
            Toast.makeText(activity, R.string.update_no_channel, Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(activity, R.string.update_checking, Toast.LENGTH_SHORT).show();
        UpdateChecker.check(channelEndpoints(activity), new UpdateChecker.Callback() {
            @Override
            public void onUpdateAvailable(UpdateInfo info) {
                if (activity.isFinishing()) return;
                promptedThisSession = true;
                promptUpdate(activity, info);
            }

            @Override
            public void onNoUpdate() {
                if (!activity.isFinishing()) {
                    Toast.makeText(activity, R.string.update_latest, Toast.LENGTH_SHORT).show();
                }
            }

            @Override
            public void onCheckFailed() {
                if (!activity.isFinishing()) {
                    Toast.makeText(activity, R.string.update_failed, Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    /**
     * 清单渠道（按顺序）：jsDelivr 主渠道 → GitHub Release 兜底 → Gitee raw 兜底。
     * Gitee 清单靠发版脚本同步、可能滞后，放最后只作 GitHub 两路全挂时兜底。
     * 未配置（空字符串）的渠道不加入。
     */
    private static java.util.List<String> channelEndpoints(final Activity activity) {
        java.util.List<String> list = new java.util.ArrayList<>(3);
        addEndpoint(list, activity, R.string.update_check_url);
        addEndpoint(list, activity, R.string.update_check_url_fallback);
        addEndpoint(list, activity, R.string.update_check_url_gitee);
        return list;
    }

    private static void addEndpoint(java.util.List<String> list, Activity activity, int resId) {
        try {
            String url = activity.getString(resId);
            if (url != null && !url.trim().isEmpty()) list.add(url.trim());
        } catch (Throwable ignored) {
        }
    }

    private static void promptUpdate(final Activity activity, final UpdateInfo info) {
        StringBuilder message = new StringBuilder();
        message.append(activity.getString(R.string.update_found, info.versionName));
        if (info.releaseNote != null && !info.releaseNote.trim().isEmpty()) {
            message.append("\n\n").append(info.releaseNote.trim());
        }
        message.append("\n\n").append(activity.getString(R.string.update_download_hint));
        String left = info.forceUpdate ? "退出" : "稍后";
        // TipDialog 的按钮不会自己关闭弹窗，需要在回调里 dismiss
        final TipDialog[] holder = new TipDialog[1];
        holder[0] = new TipDialog(activity, message.toString(), left,
                activity.getString(R.string.update_go_download),
                new TipDialog.OnListener() {
                    @Override
                    public void left() {
                        holder[0].dismiss();
                        if (info.forceUpdate) {
                            activity.finish();
                        }
                    }

                    @Override
                    public void right() {
                        holder[0].dismiss();
                        startUpdate(activity, info);
                    }

                    @Override
                    public void cancel() {
                        if (info.forceUpdate) {
                            activity.finish();
                        }
                    }
                });
        holder[0].show();
    }

    /** 应用内下载：带进度条，成功后交系统安装器；失败/无权限时退回浏览器 */
    private static void startUpdate(final Activity activity, final UpdateInfo info) {
        final ProgressDialog progress = new ProgressDialog(activity);
        progress.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        progress.setMax(100);
        progress.setProgress(0);
        progress.setMessage(activity.getString(R.string.update_downloading));
        progress.setCancelable(true);
        progress.setCanceledOnTouchOutside(false);
        try {
            progress.show();
        } catch (Throwable th) {
            LOG.e("Show download progress failed: " + th.getMessage());
            openInBrowser(activity, info);
            return;
        }

        final long[] lastSampleAt = {0L};
        final long[] lastSampleBytes = {0L};
        final double[] speedBytesPerSecond = {0.0d};
        final UpdateDownloader.DownloadHandle handle = UpdateDownloader.download(activity, info,
                new UpdateDownloader.Callback() {
                    @Override
                    public void onProgress(int percent, long downloadedBytes, long totalBytes) {
                        try {
                            if (!progress.isShowing()) return;
                            if (percent >= 0) progress.setProgress(percent);
                            long now = System.currentTimeMillis();
                            if (lastSampleAt[0] > 0L && now > lastSampleAt[0]) {
                                long elapsed = now - lastSampleAt[0];
                                long received = downloadedBytes - lastSampleBytes[0];
                                if (received >= 0L && elapsed >= 500L) {
                                    speedBytesPerSecond[0] = received * 1000.0d / elapsed;
                                    lastSampleAt[0] = now;
                                    lastSampleBytes[0] = downloadedBytes;
                                }
                            } else {
                                lastSampleAt[0] = now;
                                lastSampleBytes[0] = downloadedBytes;
                            }
                            String detail = activity.getString(R.string.update_downloading_progress,
                                    sizeText(downloadedBytes), sizeText(totalBytes));
                            String speed = speedBytesPerSecond[0] > 0.0d
                                    ? String.format(Locale.US, "\n速度：%.2f MB/s", speedBytesPerSecond[0] / 1048576.0d)
                                    : "\n正在测速…";
                            if (totalBytes > downloadedBytes && speedBytesPerSecond[0] > 0.0d) {
                                long seconds = (long) Math.ceil((totalBytes - downloadedBytes) / speedBytesPerSecond[0]);
                                speed += " · 剩余 " + durationText(seconds);
                            }
                            progress.setMessage(detail + speed);
                        } catch (Throwable ignored) {
                            // Activity 销毁中途的进度回调不抛错，下载线程的取消/完成路径会收尾
                        }
                    }

                    @Override
                    public void onSuccess(File apkFile) {
                        dismissQuietly(progress);
                        installApk(activity, apkFile, info);
                    }

                    @Override
                    public void onFailed(String reason) {
                        dismissQuietly(progress);
                        promptDownloadFailed(activity, info, reason);
                    }

                    @Override
                    public void onCancelled() {
                        dismissQuietly(progress);
                    }
                });

        progress.setOnCancelListener(dialog -> handle.cancel());
    }

    /** 交给系统安装器。未授予「安装未知应用」时先去设置页，仍不行则回退浏览器 */
    private static void installApk(final Activity activity, final File apkFile, final UpdateInfo info) {
        if (activity == null || activity.isFinishing()) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            boolean allowed;
            try {
                allowed = activity.getPackageManager().canRequestPackageInstalls();
            } catch (Throwable th) {
                allowed = false;
            }
            if (!allowed) {
                // 没有安装权限：打开本应用的「安装未知应用」设置页，让用户自己开；开完再点检查更新会用已校验的缓存直接安装
                Toast.makeText(activity, R.string.update_install_permission_hint, Toast.LENGTH_LONG).show();
                try {
                    Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + activity.getPackageName()));
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    activity.startActivity(intent);
                } catch (Throwable th) {
                    LOG.e("Open install permission settings failed: " + th.getMessage());
                    openInBrowser(activity, info);
                }
                return;
            }
        }
        try {
            Uri apkUri = FileProvider.getUriForFile(activity,
                    activity.getPackageName() + ".fileprovider", apkFile);
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(apkUri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Throwable th) {
            // 有些电视根本没有系统安装器可用（或 FileProvider 未生效）：退回浏览器下载
            LOG.e("Launch system installer failed: " + th.getMessage());
            promptInstallFailed(activity, info);
        }
    }

    private static void promptDownloadFailed(final Activity activity, final UpdateInfo info, String reason) {
        if (activity == null || activity.isFinishing()) return;
        final TipDialog[] holder = new TipDialog[1];
        holder[0] = new TipDialog(activity,
                activity.getString(R.string.update_download_failed, reason == null ? "" : reason),
                activity.getString(R.string.update_cancel),
                activity.getString(R.string.update_use_browser),
                new TipDialog.OnListener() {
                    @Override
                    public void left() {
                        holder[0].dismiss();
                    }

                    @Override
                    public void right() {
                        holder[0].dismiss();
                        openInBrowser(activity, info);
                    }

                    @Override
                    public void cancel() {
                    }
                });
        holder[0].show();
    }

    private static void promptInstallFailed(final Activity activity, final UpdateInfo info) {
        if (activity == null || activity.isFinishing()) return;
        final TipDialog[] holder = new TipDialog[1];
        holder[0] = new TipDialog(activity,
                activity.getString(R.string.update_installer_failed_fallback),
                activity.getString(R.string.update_cancel),
                activity.getString(R.string.update_use_browser),
                new TipDialog.OnListener() {
                    @Override
                    public void left() {
                        holder[0].dismiss();
                    }

                    @Override
                    public void right() {
                        holder[0].dismiss();
                        openInBrowser(activity, info);
                    }

                    @Override
                    public void cancel() {
                    }
                });
        holder[0].show();
    }

    private static void dismissQuietly(ProgressDialog dialog) {
        try {
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
        } catch (Throwable ignored) {
        }
    }

    /** 下载进度里的体积显示：1.2 MB / 42.1 MB */
    private static String sizeText(long bytes) {
        if (bytes < 0) return "未知大小";
        return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
    }

    private static String durationText(long seconds) {
        if (seconds < 0) return "未知";
        long minutes = seconds / 60L;
        long remainingSeconds = seconds % 60L;
        if (minutes >= 60L) {
            return String.format(Locale.US, "%d:%02d:%02d", minutes / 60L, minutes % 60L, remainingSeconds);
        }
        return String.format(Locale.US, "%d:%02d", minutes, remainingSeconds);
    }

    /** 兜底：用浏览器打开配置的首选 APK 地址，Gitee/OSS 等完整 URL 不拼接代理前缀。 */
    private static void openInBrowser(Activity activity, UpdateInfo info) {
        java.util.List<String> urls = UpdateMirrors.downloadCandidates(info.apkUrl, info.apkMirrors);
        if (urls.isEmpty()) {
            Toast.makeText(activity, R.string.update_failed, Toast.LENGTH_LONG).show();
            return;
        }
        String url = urls.get(0);
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(intent);
        } catch (Throwable th) {
            LOG.e("Open download url failed: " + th.getMessage());
            Toast.makeText(activity, activity.getString(R.string.update_no_browser, url), Toast.LENGTH_LONG).show();
        }
    }
}
