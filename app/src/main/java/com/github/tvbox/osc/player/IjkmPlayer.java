package com.github.tvbox.osc.player;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.text.TextUtils;
import android.util.Log;

import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.IJKCode;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.PlayerHelper;
import com.orhanobut.hawk.Hawk;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

import tv.danmaku.ijk.media.player.IjkMediaPlayer;
import tv.danmaku.ijk.media.player.misc.ITrackInfo;
import tv.danmaku.ijk.media.player.misc.IjkTrackInfo;
import xyz.doikki.videoplayer.ijk.IjkPlayer;
import xyz.doikki.videoplayer.ijk.RawDataSourceProvider;

public class IjkmPlayer extends IjkPlayer {

    private IJKCode codec = null;
    private boolean liveMode = false;

    public IjkmPlayer(Context context, IJKCode codec) {
        super(context);
        this.codec = codec;
    }

    /** 直播用小探测快速起播；点播用大探测保证高码率/DV/HDR 元数据探测完整 */
    public void setLiveMode(boolean liveMode) {
        this.liveMode = liveMode;
    }

    @Override
    public void setOptions() {
        if (mMediaPlayer == null) return;
        IJKCode codecTmp = this.codec == null ? ApiConfig.get().getCurrentIJKCode() : this.codec;
        LinkedHashMap<String, String> options = codecTmp == null ? null : codecTmp.getOption();
        // 配置缺失时使用下面的内置默认值；坏配置项单独跳过，不能让整个播放器初始化失败。
        for (IJKOptionParser.Option option : IJKOptionParser.parse(options)) {
            try {
                long numericValue = Long.parseLong(option.value);
                mMediaPlayer.setOption(option.category, option.name, numericValue);
            } catch (NumberFormatException notNumeric) {
                try {
                    mMediaPlayer.setOption(option.category, option.name, option.value);
                } catch (RuntimeException invalidOption) {
                    Log.w("IjkmPlayer", "Skip invalid IJK option " + option.name, invalidOption);
                }
            } catch (RuntimeException invalidOption) {
                Log.w("IjkmPlayer", "Skip invalid IJK option " + option.name, invalidOption);
            }
        }
        //开启内置字幕
        mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "subtitle", 1);
        mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "dns_cache_clear", 1);
        mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "dns_cache_timeout", -1);
        mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT,"safe",0);
        // 探测参数：直播压到 1 秒/1MB 快速起播；点播高码率 MKV/TS 与 DV/HDR
        // 元数据需要更大探测（5 秒/5MB），压太小会探测不足黑屏/偏色。
        // 用户配置里显式写了的项不覆盖。
        if (!hasOption(options, "analyzeduration")) {
            mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "analyzeduration",
                    liveMode ? 1000000L : 5000000L);
        }
        if (!hasOption(options, "probesize")) {
            mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "probesize",
                    liveMode ? 1048576L : 5242880L);
        }
        if (!hasOption(options, "framedrop")) {
            mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "framedrop", 1L);
        }
        super.setOptions();
    }

    private static boolean hasOption(LinkedHashMap<String, String> options, String name) {
        return IJKOptionParser.hasOption(options, name);
    }

    @Override
    public void setDataSource(String path, Map<String, String> headers) {
        if (mMediaPlayer == null) return;
        // 复制 headers：下面会移除 User-Agent，不能污染调用方的 Map（换内核重试会丢 UA）
        Map<String, String> copiedHeaders = headers == null ? null
                : new java.util.HashMap<>(headers);
        try {
            if (path != null && !TextUtils.isEmpty(path)) {
                if(path.regionMatches(true, 0, "rtsp://", 0, 7)){
                    mMediaPlayer.setOption(1, "infbuf", 1);
                    mMediaPlayer.setOption(1, "rtsp_transport", "tcp");
                    mMediaPlayer.setOption(1, "rtsp_flags", "prefer_tcp");
                } else if (!path.contains(".m3u8") && (path.contains(".mp4") || path.contains(".mkv") || path.contains(".avi"))) {
                    if (Hawk.get(HawkConfig.IJK_CACHE_PLAY, false)) {
                        String cachePath = FileUtils.getExternalCachePath() + "/ijkcaches/";
                        String cacheMapPath = cachePath;
                        File cacheFile = new File(cachePath);
                        if (!cacheFile.exists()) cacheFile.mkdirs();
                        // 缓存键含 headers：同 URL 不同 Referer/UA/Cookie 是不同资源，
                        // 只按 URL 缓存会串用旧 headers 拉到的内容。headers 只进哈希不落盘明文。
                        StringBuilder cacheKey = new StringBuilder(path);
                        if (headers != null && !headers.isEmpty()) {
                            java.util.List<String> names = new java.util.ArrayList<>(headers.keySet());
                            java.util.Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
                            for (String name : names) {
                                cacheKey.append('\n').append(name).append('=')
                                        .append(headers.get(name));
                            }
                        }
                        String tmpMd5 = MD5.string2MD5(cacheKey.toString());
                        cachePath += tmpMd5 + ".file";
                        cacheMapPath += tmpMd5 + ".map";
                        mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "cache_file_path", cachePath);
                        mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "cache_map_path", cacheMapPath);
                        mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "parse_cache_map", 1);
                        mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "auto_save_map", 1);
                        mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "cache_max_capacity", 60 * 1024 * 1024);
                        path = "ijkio:cache:ffio:" + path;
                    }
                }
            }
            setDataSourceHeader(copiedHeaders);
        } catch (Exception e) {
            // 出错后不要继续 super.setDataSource，避免二次错误/不一致状态
            if (mPlayerEventListener != null) {
                mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
            }
            return;
        }
        //mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "protocol_whitelist", "ijkio,ffio,async,cache,crypto,file,http,https,ijkhttphook,ijkinject,ijklivehook,ijklongurl,ijksegment,ijktcphook,pipe,rtp,tcp,tls,udp,ijkurlhook,data");
        mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "protocol_whitelist", "ijkio,ffio,async,cache,crypto,file,dash,http,https,ijkhttphook,ijkinject,ijklivehook,ijklongurl,ijksegment,ijktcphook,pipe,rtp,tcp,tls,udp,ijkurlhook,data,concat,subfile,ffconcat");
        //mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_PLAYER, "packet-buffering", 0L);
        super.setDataSource(path, copiedHeaders);
    }


    @Override
    public void setDataSource(AssetFileDescriptor fd) {
        if (mMediaPlayer == null) return;
        try {
            mMediaPlayer.setDataSource(new RawDataSourceProvider(fd));
        } catch (Exception e) {
            if (mPlayerEventListener != null) {
                mPlayerEventListener.onError(-1, PlayerHelper.getRootCauseMessage(e));
            }
        }
    }
    private void setDataSourceHeader(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) return;

        String userAgent = null;
        java.util.Iterator<Map.Entry<String, String>> iterator = headers.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, String> entry = iterator.next();
            String name = entry.getKey();
            if (name != null && "User-Agent".equalsIgnoreCase(name.trim())) {
                if (TextUtils.isEmpty(userAgent)) userAgent = entry.getValue();
                // 大小写不同的 User-Agent 也只通过 FFmpeg 专用选项设置一次。
                iterator.remove();
            }
        }
        if (!TextUtils.isEmpty(userAgent)) {
            String safeUserAgent = userAgent.replace('\r', ' ').replace('\n', ' ').trim();
            if (!safeUserAgent.isEmpty()) {
                mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "user_agent", safeUserAgent);
            }
        }

        if (!headers.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                String name = entry.getKey();
                String value = entry.getValue();
                if (TextUtils.isEmpty(name) || value == null) continue;
                String normalizedName = name.trim();
                // 避免配置中的换行/冒号破坏请求头边界。
                if (normalizedName.isEmpty() || normalizedName.indexOf(':') >= 0
                        || normalizedName.indexOf('\r') >= 0 || normalizedName.indexOf('\n') >= 0) {
                    continue;
                }
                String safeValue = value.replace('\r', ' ').replace('\n', ' ').trim();
                sb.append(normalizedName).append(": ").append(safeValue).append("\r\n");
            }
            if (sb.length() > 0) {
                // 一次性设置完整 headers，避免循环中反复覆盖同一个 IJK 选项。
                mMediaPlayer.setOption(IjkMediaPlayer.OPT_CATEGORY_FORMAT, "headers", sb.toString());
            }
        }
    }
    public TrackInfo getTrackInfo() {
        if (mMediaPlayer == null) return null;
        IjkTrackInfo[] trackInfo = mMediaPlayer.getTrackInfo();
        if (trackInfo == null) return null;
        TrackInfo data = new TrackInfo();
        int subtitleSelected = mMediaPlayer.getSelectedTrack(ITrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT);
        int audioSelected = mMediaPlayer.getSelectedTrack(ITrackInfo.MEDIA_TRACK_TYPE_AUDIO);
        int index = 0;
        for (IjkTrackInfo info : trackInfo) {
            if (info.getTrackType() == ITrackInfo.MEDIA_TRACK_TYPE_AUDIO) {//音轨信息
                String trackName = (data.getAudio().size() + 1) + "：" + info.getInfoInline();
                TrackInfoBean t = new TrackInfoBean();
                t.name = trackName;
                t.language = info.getLanguage();
                t.trackId = index;
                t.selected = index == audioSelected;
                data.addAudio(t);
            }
            if (info.getTrackType() == ITrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT) {//内置字幕
                String trackName = (data.getSubtitle().size() + 1) + "：" + info.getInfoInline();
                TrackInfoBean t = new TrackInfoBean();
                t.name = trackName;
                t.language = info.getLanguage();
                t.trackId = index;
                t.selected = index == subtitleSelected;
                data.addSubtitle(t);
            }
            index++;
        }
        return data;
    }

    public void setTrack(int trackIndex) {
        if (mMediaPlayer == null || trackIndex < 0) return;
        IjkTrackInfo[] info = mMediaPlayer.getTrackInfo();
        if (info != null && trackIndex >= info.length) return;
        mMediaPlayer.selectTrack(trackIndex);
    }
    // setOnTimedTextListener 在父类 IjkPlayer：登记后 reset/init 自动重挂

}
