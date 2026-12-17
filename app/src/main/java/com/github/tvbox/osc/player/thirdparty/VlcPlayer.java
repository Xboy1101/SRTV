package com.github.tvbox.osc.player.thirdparty;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.util.Log;

import com.github.tvbox.osc.base.App;

import java.util.HashMap;

/** Optional VLC external-player integration. VLC is not bundled into this APK. */
public final class VlcPlayer {
    private static final String TAG = "ThirdParty.VLC";
    public static final String PACKAGE_NAME = "org.videolan.vlc";

    private VlcPlayer() { }

    public static boolean isInstalled() {
        try {
            ApplicationInfo info = App.getInstance().getPackageManager().getApplicationInfo(PACKAGE_NAME, 0);
            return info.enabled;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }


    private static boolean isSupportedScheme(String scheme) {
        if (scheme == null) return false;
        switch (scheme.toLowerCase(java.util.Locale.ROOT)) {
            case "http":
            case "https":
            case "rtsp":
            case "rtmp":
            case "rtmps":
            case "rtp":
            case "udp":
            case "ftp":
            case "sftp":
            case "smb":
            case "file":
            case "content":
                return true;
            default:
                return false;
        }
    }

    public static boolean run(Activity activity, String url, String title, String subtitle,
                              HashMap<String, String> headers) {
        if (activity == null || url == null || url.trim().isEmpty() || !isInstalled()) return false;
        // VLC 的 ACTION_VIEW 没有稳定的任意 headers 契约：Cookie/Authorization/Origin
        // 等强依赖头仍留内置内核；但仅 User-Agent/Referer（最常见）不再一律拒绝，
        // 以 http-headers extra 交给 VLC（其不识别时也只是忽略，不影响启动）。
        java.util.ArrayList<String> passHeaders = new java.util.ArrayList<>();
        if (headers != null) {
            for (java.util.Map.Entry<String, String> e : headers.entrySet()) {
                String name = e.getKey() == null ? "" : e.getKey().trim();
                String value = e.getValue() == null ? "" : e.getValue().trim();
                if (name.isEmpty() || value.isEmpty()) continue;
                if (name.equalsIgnoreCase("User-Agent")
                        || name.equalsIgnoreCase("Referer")
                        || name.equalsIgnoreCase("Referrer")) {
                    passHeaders.add(name);
                    passHeaders.add(value.replace('\r', ' ').replace('\n', ' '));
                } else {
                    Log.i(TAG, "Skip VLC external playback: unsupported header " + name);
                    return false;
                }
            }
        }
        try {
            Uri mediaUri = Uri.parse(url);
            String scheme = mediaUri.getScheme();
            if (!isSupportedScheme(scheme)) {
                Log.i(TAG, "Skip VLC external playback for unsupported URI scheme: " + scheme);
                return false;
            }
            String mediaPath = mediaUri.getPath();
            String mimeType = mediaPath != null
                    && mediaPath.toLowerCase(java.util.Locale.ROOT).endsWith(".m3u8")
                    ? "application/vnd.apple.mpegurl" : "video/*";
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setPackage(PACKAGE_NAME);
            intent.setDataAndType(mediaUri, mimeType);
            if (!passHeaders.isEmpty()) {
                intent.putExtra("http-headers",
                        passHeaders.toArray(new String[0]));
            }
            if ("content".equalsIgnoreCase(scheme)) {
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            }
            if (title != null && !title.trim().isEmpty()) {
                intent.putExtra("title", title);
                intent.putExtra("item_title", title);
            }
            if (subtitle != null && !subtitle.trim().isEmpty()) {
                Uri subtitleUri = Uri.parse(subtitle.trim());
                intent.putExtra("subtitles_location", subtitleUri.toString());
                if ("content".equalsIgnoreCase(subtitleUri.getScheme())) {
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                }
            }
            activity.startActivity(intent);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Unable to launch VLC, continue with built-in player", e);
            return false;
        }
    }
}
