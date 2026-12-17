package com.github.tvbox.osc.player;

import android.annotation.SuppressLint;
import android.content.Context;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.Tracks;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.MappingTrackSelector;
import xyz.doikki.videoplayer.exo.ExoMediaPlayer;

public class EXOmPlayer extends ExoMediaPlayer {

    public EXOmPlayer(Context context) {
        super(context);
    }


    @SuppressLint("UnsafeOptInUsageError")
    public TrackInfo getTrackInfo() {
        TrackInfo data = new TrackInfo();
        if (getTrackSelector() == null || mMediaPlayer == null) return data;
        if (trackNameProvider == null) {
            trackNameProvider = new xyz.doikki.videoplayer.exo.ExoTrackNameProvider(
                    mAppContext.getResources());
        }
        MappingTrackSelector.MappedTrackInfo trackInfo = getTrackSelector().getCurrentMappedTrackInfo();
        if (trackInfo == null) return data;
        // 当前轨道的支持/选中状态按 TrackGroup 身份映射回 mapped 组：
        // 不支持的轨不进列表（选了也播不了），选中不再靠可能为空/重复的 format.id。
        java.util.Map<TrackGroup, Tracks.Group> currentGroups =
                new java.util.IdentityHashMap<>();
        for (Tracks.Group group : mMediaPlayer.getCurrentTracks().getGroups()) {
            currentGroups.put(group.getMediaTrackGroup(), group);
        }
        int uniqueId = 0;
        for (int groupArrayIndex = 0; groupArrayIndex < trackInfo.getRendererCount(); groupArrayIndex++) {
            int rendererType = trackInfo.getRendererType(groupArrayIndex);
            if (rendererType != C.TRACK_TYPE_AUDIO && rendererType != C.TRACK_TYPE_TEXT) {
                continue;
            }
            TrackGroupArray groupArray = trackInfo.getTrackGroups(groupArrayIndex);
            for (int groupIndex = 0; groupIndex < groupArray.length; groupIndex++) {
                TrackGroup group = groupArray.get(groupIndex);
                Tracks.Group current = currentGroups.get(group);
                for (int formatIndex = 0; formatIndex < group.length; formatIndex++) {
                    Format format = group.getFormat(formatIndex);
                    boolean isAudio = MimeTypes.isAudio(format.sampleMimeType);
                    boolean isText = MimeTypes.isText(format.sampleMimeType);
                    if (!isAudio && !isText) continue;
                    if (current != null && formatIndex < current.length
                            && !current.isTrackSupported(formatIndex)) {
                        continue;
                    }
                    TrackInfoBean t = new TrackInfoBean();
                    t.language = format.language != null ? format.language : "";
                    // trackId 全表唯一（旧实现只用 formatIndex，多组时重复，
                    // DiffUtil/选中标记会串轨）；真实下标放 formatIndex。
                    t.trackId = uniqueId++;
                    t.formatIndex = formatIndex;
                    t.selected = current != null && formatIndex < current.length
                            && current.isTrackSelected(formatIndex);
                    t.trackGroupId = groupIndex;
                    t.renderId = groupArrayIndex;
                    if (isAudio) {
                        t.name = (data.getAudio().size() + 1) + "："
                                + trackNameProvider.getTrackName(format)
                                + "[" + format.codecs + "]";
                        data.addAudio(t);
                    } else {
                        t.name = (data.getSubtitle().size() + 1) + "："
                                + trackNameProvider.getTrackName(format);
                        data.addSubtitle(t);
                    }
                }
            }
        }
        return data;
    }

    @SuppressLint("UnsafeOptInUsageError")
    public void selectExoTrack(@Nullable TrackInfoBean videoTrackBean) {
        if (getTrackSelector() == null) return;
        MappingTrackSelector.MappedTrackInfo trackInfo = getTrackSelector().getCurrentMappedTrackInfo();
        if (trackInfo != null) {
            if (videoTrackBean == null) {
                for (int renderIndex = 0; renderIndex < trackInfo.getRendererCount(); renderIndex++) {
                    if (trackInfo.getRendererType(renderIndex) == C.TRACK_TYPE_TEXT) {
                        DefaultTrackSelector.Parameters.Builder parametersBuilder = getTrackSelector().getParameters().buildUpon();
                        parametersBuilder.setRendererDisabled(renderIndex, true);
                        getTrackSelector().setParameters(parametersBuilder);
                        break;
                    }
                }
            } else {
                // 边界校验：列表生成后轨道可能已变化（换集/重播），越界直接放弃，
                // 不能让 SelectionOverride/getTrackGroups 抛错或选错轨。
                if (videoTrackBean.renderId < 0
                        || videoTrackBean.renderId >= trackInfo.getRendererCount()) return;
                int rendererType = trackInfo.getRendererType(videoTrackBean.renderId);
                if (rendererType != C.TRACK_TYPE_AUDIO
                        && rendererType != C.TRACK_TYPE_TEXT) return;
                TrackGroupArray trackGroupArray = trackInfo.getTrackGroups(videoTrackBean.renderId);
                if (videoTrackBean.trackGroupId < 0
                        || videoTrackBean.trackGroupId >= trackGroupArray.length) return;
                int formatIndex = videoTrackBean.formatIndex >= 0
                        ? videoTrackBean.formatIndex : videoTrackBean.trackId;
                if (formatIndex < 0
                        || formatIndex >= trackGroupArray.get(videoTrackBean.trackGroupId).length) return;
                @SuppressLint("UnsafeOptInUsageError") DefaultTrackSelector.SelectionOverride override = new DefaultTrackSelector.SelectionOverride(videoTrackBean.trackGroupId, formatIndex);
                DefaultTrackSelector.Parameters.Builder parametersBuilder = getTrackSelector().buildUponParameters();
                parametersBuilder.setRendererDisabled(videoTrackBean.renderId, false);
                parametersBuilder.setSelectionOverride(videoTrackBean.renderId, trackGroupArray, override);
                getTrackSelector().setParameters(parametersBuilder);
            }
        }

    }

    /** 当前字幕监听：prepared() 每次回调都会设一个新的，旧的必须先摘掉，否则同实例重试/重播时回调叠加 */
    private Player.Listener timedTextListener;

    public void setOnTimedTextListener(Player.Listener listener) {
        if (mMediaPlayer != null && timedTextListener != null) {
            mMediaPlayer.removeListener(timedTextListener);
        }
        timedTextListener = listener;
        if (mMediaPlayer != null && listener != null) {
            mMediaPlayer.addListener(listener);
        }
    }

    @Override
    public void initPlayer() {
        super.initPlayer();
        // initPlayer 会新建 ExoPlayer：已登记的字幕监听要重挂到新实例
        if (mMediaPlayer != null && timedTextListener != null) {
            mMediaPlayer.addListener(timedTextListener);
        }
    }

    @Override
    public void release() {
        timedTextListener = null;
        super.release();
    }

}