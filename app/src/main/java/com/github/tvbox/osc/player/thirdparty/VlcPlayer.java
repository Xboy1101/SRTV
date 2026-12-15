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
        // VLC Android's public ACTION_VIEW integration does not provide a stable contract for
        // arbitrary per-request HTTP headers. Keep header-dependent sources in the built-in core.
        if (headers != null && !headers.isEmpty()) {
            Log.i(TAG, "Skip VLC external playback: source requires custom HTTP headers");
            return false;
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
