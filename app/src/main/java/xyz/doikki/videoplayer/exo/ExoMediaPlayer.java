package xyz.doikki.videoplayer.exo;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.TrafficStats;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;

import androidx.annotation.NonNull;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.LoadControl;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.TrackGroupArray;
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector;
import androidx.media3.exoplayer.trackselection.MappingTrackSelector;
import androidx.media3.exoplayer.trackselection.TrackSelectionArray;
import androidx.media3.ui.PlayerView;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.HawkUtils;
import com.github.tvbox.osc.util.PlaybackCompatProfile;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.util.SocksProxyParser;
import com.orhanobut.hawk.Hawk;

import java.util.Locale;
import java.util.Map;

import xyz.doikki.videoplayer.player.AbstractPlayer;
import xyz.doikki.videoplayer.util.PlayerUtils;

public class ExoMediaPlayer extends AbstractPlayer implements Player.Listener {

    protected Context mAppContext;
    protected ExoPlayer mMediaPlayer;
    protected MediaSource mMediaSource;
    protected ExoMediaSourceHelper mMediaSourceHelper;
    protected ExoTrackNameProvider trackNameProvider;
    protected TrackSelectionArray mTrackSelections;
    private PlaybackParameters mSpeedPlaybackParameters;
    private boolean mIsPreparing;

    private LoadControl mLoadControl;
    private boolean liveMode = false;
    private DefaultRenderersFactory mRenderersFactory;
    private DefaultTrackSelector mTrackSelector;

    private volatile int errorCode = 0;
    private volatile String lastErrorMessage = "";
    private volatile boolean videoFrameRendered = false;
    private boolean renderingStartNotified = false;
    private volatile boolean hasVideoTrack = false;
    private String path;
    private Map<String, String> headers;
    /** SOCKS proxy is scoped to this player instance and its MediaSource only. */
    private String socksProxyHost;
    private int socksProxyPort;
    private long lastTotalRxBytes = 0;
    private long lastTimeStamp = 0;

    private int retriedTimes = 0;
    /** 错误 MIME/无扩展名 URL 的渐进式解析回退单独计数，避免与 SOCKS 代理重试互相消耗次数。 */
    private boolean progressiveRetryAttempted = false;
    /** 点播快速起播：缓冲 1 秒即开播（默认 2.5 秒）；直播保持默认，避免频繁卡顿 */
    private boolean fastStart = false;
    /** 兼容软解模式：优先使用内置 FFmpeg 扩展解码器，规避老芯片硬解花屏或黑屏 */
    private boolean preferSoftwareDecoder = false;
    /**
     * 扩展渲染器模式显式覆盖（兼容降级「纯硬解」档用 MODE_OFF）。
     * -1 表示按档位决定：HW 固定 MODE_ON（硬解优先、FFmpeg 兜底），
     * SW 固定 MODE_PREFER。不再读全局 EXO_RENDERER_MODE 设置，
     * 否则「首选扩展渲染器」会让硬解档也把 4K 视频交给 FFmpeg 软解。
     */
    private int extensionModeOverride = -1;
    /** 下一次 setDataSource 强制渐进式解析（无扩展名地址被误判 HLS 时的单次回退） */
    private boolean forceProgressiveNext = false;
    /** 本次 prepare 是否已尝试过兼容轨重选 / 已报过不支持轨错误，避免回调里反复触发 */
    private boolean trackOverrideAttempted = false;
    private boolean unsupportedTrackErrorFired = false;
    /** SOCKS 全部失败后是否已尝试过一次直连回退 */
    private boolean directFallbackAttempted = false;
    /** 纯音频错误保画面恢复是否已尝试（换音轨/禁用音频渲染器），防循环 */
    private boolean audioOnlyRecoveryAttempted = false;
    /** PlayerView 先于 initPlayer 挂载时暂存，init 后补挂，避免静默丢弃 */
    private PlayerView pendingPlayerView = null;

    /**
     * 直播专用缓冲：直播不需要攒几十秒，攒多了只会拖慢起播。
     * 最短缓冲 6 秒、最长 20 秒、攒够 0.8 秒即可开播。
     */
    public void setLiveMode(boolean live) {
        this.liveMode = live;
        this.mLoadControl = null;   // 下次创建播放器时按新配置重建
    }

    public void setFastStart(boolean fastStart) {
        this.fastStart = fastStart;
        this.mLoadControl = null;   // 缓冲配置变了，下次 init 重建
    }

    public void setPreferSoftwareDecoder(boolean preferSoftwareDecoder) {
        this.preferSoftwareDecoder = preferSoftwareDecoder;
    }

    /** 显式指定扩展渲染器模式（Media3 EXTENSION_RENDERER_MODE_*），-1 按档位决定 */
    public void setExtensionModeOverride(int extensionModeOverride) {
        this.extensionModeOverride = extensionModeOverride;
    }

    public int getLastErrorCode() {
        return errorCode;
    }

    public String getLastErrorMessage() {
        return lastErrorMessage;
    }

    public boolean isVideoFrameRendered() {
        return videoFrameRendered;
    }

    public boolean hasVideoTrack() {
        return hasVideoTrack;
    }

    public ExoMediaPlayer(Context context) {
        mAppContext = context.getApplicationContext();
        mMediaSourceHelper = ExoMediaSourceHelper.getInstance(context);
    }

    @SuppressLint("UnsafeOptInUsageError")
    @Override
    public void initPlayer() {
        socksProxyHost = null;
        socksProxyPort = 0;
        // 实例复用时先释放旧 player，factory/selector/loadControl 每次新建，
        // 避免上一条视频的轨道 override、禁用 renderer、旧配置残留到下一条
        if (mMediaPlayer != null) {
            mMediaPlayer.removeListener(this);
            mMediaPlayer.release();
            mMediaPlayer = null;
        }
        mRenderersFactory = HawkUtils.createExoRendererActualValue(mAppContext);
        // 硬解初始化失败时允许在 MediaCodec 解码器列表内回退低优先级解码器；
        // 注意这不保证切换到 FFmpeg 渲染器，格式不支持靠轨道选择与上层降级处理
        mRenderersFactory.setEnableDecoderFallback(true);
        int extMode = extensionModeOverride >= 0
                ? extensionModeOverride
                : preferSoftwareDecoder
                ? DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                : DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON;
        mRenderersFactory.setExtensionRendererMode(extMode);

        mTrackSelector = new DefaultTrackSelector(mAppContext);
        if (mLoadControl == null) {
            // 点播加时长+字节双上限：高码率 4K 在快网络上不再按默认 50 秒时长
            // 无上限缓存压弱盒子内存；快速起播仍保留 1 秒开播阈值。
            // 数值需用目标盒子实测后再调（见审计报告 P-09）。
            mLoadControl = liveMode
                    ? new DefaultLoadControl.Builder().setBufferDurationsMs(6000, 20000, 800, 1500).build()
                    : new DefaultLoadControl.Builder()
                            .setBufferDurationsMs(15_000, 30_000, fastStart ? 1000 : 2500, 5000)
                            .setTargetBufferBytes(48 * 1024 * 1024)
                            .build();
        }
        // 关闭 Tunneling：它与 TextureView 冲突，且大量老旧电视芯片谎报支持导致黑屏卡死
        mTrackSelector.setParameters(mTrackSelector.getParameters().buildUpon().setPreferredTextLanguage(Locale.getDefault().getISO3Language()).setTunnelingEnabled(false));
        /*mMediaPlayer = new ExoPlayer.Builder(
                mAppContext,
                mRenderersFactory,
                mTrackSelector,
                new DefaultMediaSourceFactory(mAppContext),
                mLoadControl,
                DefaultBandwidthMeter.getSingletonInstance(mAppContext),
                new AnalyticsCollector(Clock.DEFAULT))
                .build();*/
        mMediaPlayer = new ExoPlayer.Builder(mAppContext)
                .setLoadControl(mLoadControl)
                .setRenderersFactory(mRenderersFactory)
                .setTrackSelector(mTrackSelector).build();

        setOptions();

        mMediaPlayer.addListener(this);
        if (pendingPlayerView != null) {
            pendingPlayerView.setPlayer(mMediaPlayer);
        }
    }

    public DefaultTrackSelector getTrackSelector() {
        return mTrackSelector;
    }

    @Override
    public void setDataSource(String path, Map<String, String> headers) {
        this.path = path;
        this.headers = headers;
        boolean forceProgressive = forceProgressiveNext;
        forceProgressiveNext = false;
        mMediaSource = mMediaSourceHelper.getMediaSource(path, headers, false, -1, forceProgressive,
                socksProxyHost, socksProxyPort);
        errorCode = -1;
        // 不要在这里清 retriedTimes：错误重试正是靠 setDataSource 重新起播，
        // 清零会让非兼容错误无限重试、永远不上抛。计数只在 reset()（新起播/重播）时清。
    }

    @Override
    public void setDataSource(AssetFileDescriptor fd) {
        // 不支持 FD 数据源：清掉旧 source 并明确报错，不能静默沿用上一条的 mMediaSource
        mMediaSource = null;
        errorCode = -1;
        lastErrorMessage = "Exo 不支持 AssetFileDescriptor 数据源";
        if (mPlayerEventListener != null) {
            mPlayerEventListener.onError(-1, lastErrorMessage);
        }
    }

    @Override
    public void start() {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.setPlayWhenReady(true);
    }

    @Override
    public void pause() {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.setPlayWhenReady(false);
    }

    @Override
    public void stop() {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.stop();
    }

    @SuppressLint("UnsafeOptInUsageError")
    @Override
    public void prepareAsync() {
        if (mMediaPlayer == null)
            return;
        if (mMediaSource == null) return;
        if (mSpeedPlaybackParameters != null) {
            mMediaPlayer.setPlaybackParameters(mSpeedPlaybackParameters);
        }
        videoFrameRendered = false;
        renderingStartNotified = false;
        hasVideoTrack = false;
        trackOverrideAttempted = false;
        unsupportedTrackErrorFired = false;
        // audioOnlyRecoveryAttempted 不在此清：保画面恢复本身走 prepareAsync，
        // 清了会让音频错误无限恢复循环；只在出帧成功/reset/release 时清。
        errorCode = 0;
        lastErrorMessage = "";
        mIsPreparing = true;
        mMediaPlayer.setMediaSource(mMediaSource);
        mMediaPlayer.prepare();
    }

    @Override
    public void reset() {
        // 重播走同一实例 reset() + prepareAsync()：重试计数也要复位，否则重播后第一次出错就直接失败
        retriedTimes = 0;
        progressiveRetryAttempted = false;
        directFallbackAttempted = false;
        audioOnlyRecoveryAttempted = false;
        forceProgressiveNext = false;
        socksProxyHost = null;
        socksProxyPort = 0;
        if (mMediaPlayer != null) {
            mMediaPlayer.stop();
            mMediaPlayer.clearMediaItems();
            mMediaPlayer.setVideoSurface(null);
            mIsPreparing = false;
            videoFrameRendered = false;
            renderingStartNotified = false;
            hasVideoTrack = false;
        }
    }

    @Override
    public boolean isPlaying() {
        if (mMediaPlayer == null)
            return false;
        int state = mMediaPlayer.getPlaybackState();
        switch (state) {
            case Player.STATE_BUFFERING:
            case Player.STATE_READY:
                return mMediaPlayer.getPlayWhenReady();
            case Player.STATE_IDLE:
            case Player.STATE_ENDED:
            default:
                return false;
        }
    }

    @Override
    public void seekTo(long time) {
        if (mMediaPlayer == null)
            return;
        mMediaPlayer.seekTo(time);
    }

    @Override
    public void release() {
        if (mMediaPlayer != null) {
            mMediaPlayer.removeListener(this);
            mMediaPlayer.release();
            mMediaPlayer = null;
        }
        // 全部状态清干净，实例被复用时不把上一条的配置/轨道选择带到下一条
        mRenderersFactory = null;
        mTrackSelector = null;
        mLoadControl = null;
        mMediaSource = null;
        mTrackSelections = null;
        trackNameProvider = null;
        if (pendingPlayerView != null) {
            pendingPlayerView.setPlayer(null);
            pendingPlayerView = null;
        }
        path = null;
        headers = null;
        videoFrameRendered = false;
        renderingStartNotified = false;
        hasVideoTrack = false;
        trackOverrideAttempted = false;
        unsupportedTrackErrorFired = false;
        forceProgressiveNext = false;
        errorCode = 0;
        lastErrorMessage = "";
        progressiveRetryAttempted = false;
        directFallbackAttempted = false;
        audioOnlyRecoveryAttempted = false;
        retriedTimes = 0;
        socksProxyHost = null;
        socksProxyPort = 0;
        lastTotalRxBytes = 0;
        lastTimeStamp = 0;
        mIsPreparing = false;
        mSpeedPlaybackParameters = null;
    }

    @Override
    public long getCurrentPosition() {
        if (mMediaPlayer == null)
            return 0;
        long pos = mMediaPlayer.getCurrentPosition();
        return pos == C.TIME_UNSET || pos < 0 ? 0 : pos;
    }

    @Override
    public long getDuration() {
        if (mMediaPlayer == null)
            return 0;
        long duration = mMediaPlayer.getDuration();
        return duration == C.TIME_UNSET || duration < 0 ? 0 : duration;
    }

    @Override
    public int getBufferedPercentage() {
        return mMediaPlayer == null ? 0 : mMediaPlayer.getBufferedPercentage();
    }

    public void setPlayerView(PlayerView view) {
        if (pendingPlayerView != null && pendingPlayerView != view) {
            // 旧 PlayerView 解绑，避免它继续持有已释放/已换的 ExoPlayer
            pendingPlayerView.setPlayer(null);
        }
        pendingPlayerView = view;
        if (view != null) {
            view.setPlayer(mMediaPlayer);
        }
    }

    @Override
    public void setSurface(Surface surface) {
        if (surface == null) {
            // surface 已销毁，之前的首帧结论失效，黑屏检测需重新确认出帧
            videoFrameRendered = false;
        }
        if (mMediaPlayer != null) {
            mMediaPlayer.setVideoSurface(surface);
        }
    }

    @Override
    public void setDisplay(SurfaceHolder holder) {
        if (holder == null)
            setSurface(null);
        else
            setSurface(holder.getSurface());
    }

    @Override
    public void setVolume(float leftVolume, float rightVolume) {
        if (mMediaPlayer != null)
            mMediaPlayer.setVolume((leftVolume + rightVolume) / 2);
    }

    @Override
    public void setLooping(boolean isLooping) {
        if (mMediaPlayer != null)
            mMediaPlayer.setRepeatMode(isLooping ? Player.REPEAT_MODE_ALL : Player.REPEAT_MODE_OFF);
    }

    @Override
    public void setOptions() {
        //准备好就开始播放
        if (mMediaPlayer == null) return;
        mMediaPlayer.setPlayWhenReady(true);
    }

    @Override
    public float getSpeed() {
        if (mSpeedPlaybackParameters != null) {
            return mSpeedPlaybackParameters.speed;
        }
        return 1f;
    }

    @Override
    public void setSpeed(float speed) {
        PlaybackParameters playbackParameters = new PlaybackParameters(speed);
        mSpeedPlaybackParameters = playbackParameters;
        if (mMediaPlayer != null) {
            mMediaPlayer.setPlaybackParameters(playbackParameters);
        }
    }

    private boolean unsupported() {
        return TrafficStats.getUidRxBytes(App.getInstance().getApplicationInfo().uid) == TrafficStats.UNSUPPORTED;
    }

    @Override
    public long getTcpSpeed() {
        if (mAppContext == null || unsupported()) {
            return 0;
        }
        return PlayerUtils.getNetSpeed(mAppContext);
    }

    @Override
    public void onTracksChanged(Tracks tracks) {
        if (trackNameProvider == null)
            trackNameProvider = new ExoTrackNameProvider(mAppContext.getResources());
        if (tracks == null || !tracks.containsType(C.TRACK_TYPE_VIDEO)) {
            return;
        }
        hasVideoTrack = true;
        // 轨道诊断 + 兼容轨处理：选中轨不受支持（或选中 DV 轨且存在兼容基础层）时
        // 重选能播的轨；无任何受支持视频轨时明确报错触发上层降级，不有声黑下去。
        try {
            Tracks.Group selectedGroup = null;
            int selectedIndex = -1;
            Tracks.Group compatibleGroup = null;
            int compatibleIndex = -1;
            for (Tracks.Group group : tracks.getGroups()) {
                if (group.getType() != C.TRACK_TYPE_VIDEO) continue;
                for (int i = 0; i < group.length; i++) {
                    Format f = group.getTrackFormat(i);
                    boolean supported = group.isTrackSupported(i);
                    boolean selected = group.isTrackSelected(i);
                    Log.i("tag--", "video track selected=" + selected + " supported=" + supported
                            + " mime=" + f.sampleMimeType + " codecs=" + f.codecs
                            + " " + f.width + "x" + f.height + "@" + f.frameRate
                            + " bitrate=" + f.bitrate
                            + " color=" + (f.colorInfo == null ? "null"
                            : f.colorInfo.colorSpace + "/" + f.colorInfo.colorTransfer
                            + "/" + f.colorInfo.colorRange));
                    if (selected) {
                        selectedGroup = group;
                        selectedIndex = i;
                    }
                    if (supported && !isDolbyVision(f) && compatibleGroup == null) {
                        compatibleGroup = group;
                        compatibleIndex = i;
                    }
                }
            }
            if (selectedGroup == null || selectedIndex < 0) {
                // (兼容轨重选在 applyVideoTrackOverride 内带上同组全部兼容 rendition，保 ABR)
                // 全部视频轨不支持时 selector 可能不选轨: 有兼容轨先重选,
                // 没有则上抛, 不能静默黑屏等看门狗
                if (compatibleGroup != null && !trackOverrideAttempted
                        && applyVideoTrackOverride(compatibleGroup, compatibleIndex)) {
                    trackOverrideAttempted = true;
                    return;
                }
                if (compatibleGroup == null && !unsupportedTrackErrorFired) {
                    unsupportedTrackErrorFired = true;
                    errorCode = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED;
                    lastErrorMessage = "视频轨不受支持: 无可选中视频轨";
                    if (mPlayerEventListener != null) {
                        mPlayerEventListener.onError(errorCode, lastErrorMessage);
                    }
                }
                return;
            }
            Format selectedFormat = selectedGroup.getTrackFormat(selectedIndex);
            boolean selectedSupported = selectedGroup.isTrackSupported(selectedIndex);
            boolean selectedIsDv = isDolbyVision(selectedFormat);
            boolean needReselect = !selectedSupported
                    || (selectedIsDv && compatibleGroup != null
                    && (compatibleGroup.getMediaTrackGroup() != selectedGroup.getMediaTrackGroup()
                    || compatibleIndex != selectedIndex));
            if (needReselect && compatibleGroup != null && !trackOverrideAttempted) {
                if (applyVideoTrackOverride(compatibleGroup, compatibleIndex)) {
                    trackOverrideAttempted = true;
                    Log.i("tag--", "reselected compatible video track: "
                            + compatibleGroup.getTrackFormat(compatibleIndex).codecs);
                    return;
                }
            }
            if (!selectedSupported && !unsupportedTrackErrorFired) {
                unsupportedTrackErrorFired = true;
                errorCode = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED;
                lastErrorMessage = "视频轨不受支持: " + selectedFormat.sampleMimeType
                        + " " + selectedFormat.codecs + " "
                        + selectedFormat.width + "x" + selectedFormat.height;
                Log.e("tag--", lastErrorMessage);
                if (mPlayerEventListener != null) {
                    mPlayerEventListener.onError(errorCode, lastErrorMessage);
                }
            }
        } catch (Throwable th) {
            Log.e("tag--", "onTracksChanged handle failed: " + th.getMessage());
        }
    }

    private static boolean isDolbyVision(Format format) {
        if (format == null) return false;
        if (MimeTypes.VIDEO_DOLBY_VISION.equals(format.sampleMimeType)) return true;
        String codecs = format.codecs;
        return codecs != null && (codecs.contains("dvh1") || codecs.contains("dvhe")
                || codecs.contains("dvc1") || codecs.contains("dvav"));
    }

    /** 把视频渲染器强制切到指定兼容轨，成功返回 true */
    @SuppressLint("UnsafeOptInUsageError")
    private boolean applyVideoTrackOverride(Tracks.Group targetGroup, int targetIndex) {
        if (mTrackSelector == null) return false;
        MappingTrackSelector.MappedTrackInfo mapped = mTrackSelector.getCurrentMappedTrackInfo();
        if (mapped == null) return false;
        for (int rendererIndex = 0; rendererIndex < mapped.getRendererCount(); rendererIndex++) {
            if (mapped.getRendererType(rendererIndex) != C.TRACK_TYPE_VIDEO) continue;
            TrackGroupArray groups = mapped.getTrackGroups(rendererIndex);
            for (int groupIndex = 0; groupIndex < groups.length; groupIndex++) {
                if (groups.get(groupIndex) == targetGroup.getMediaTrackGroup()) {
                    // 同组全部受支持且非 DV 的 rendition 一起放进 override，
                    // 否则钉死单条 rendition 会杀掉 HLS/DASH 的 ABR 自适应。
                    java.util.List<Integer> compatible = new java.util.ArrayList<>();
                    for (int i = 0; i < targetGroup.length; i++) {
                        if (targetGroup.isTrackSupported(i)
                                && !isDolbyVision(targetGroup.getTrackFormat(i))) {
                            compatible.add(i);
                        }
                    }
                    if (compatible.isEmpty()) compatible.add(targetIndex);
                    int[] trackIndices = new int[compatible.size()];
                    for (int i = 0; i < compatible.size(); i++) trackIndices[i] = compatible.get(i);
                    DefaultTrackSelector.Parameters.Builder builder =
                            mTrackSelector.getParameters().buildUpon();
                    builder.setRendererDisabled(rendererIndex, false);
                    builder.setSelectionOverride(rendererIndex, groups,
                            new DefaultTrackSelector.SelectionOverride(groupIndex, trackIndices));
                    mTrackSelector.setParameters(builder);
                    return true;
                }
            }
        }
        return false;
    }

    private void notifyRenderingStarted() {
        if (renderingStartNotified || mPlayerEventListener == null) return;
        renderingStartNotified = true;
        mPlayerEventListener.onInfo(MEDIA_INFO_RENDERING_START, 0);
    }

    @Override
    public void onRenderedFirstFrame() {
        videoFrameRendered = true;
        // 已真实出帧证明本线路可用：回补内部重试预算，
        // 否则长播中几次瞬时错误耗尽预算后，后续错误直接上抛不再自愈。
        retriedTimes = 0;
        progressiveRetryAttempted = false;
        directFallbackAttempted = false;
        audioOnlyRecoveryAttempted = false;
        // READY 只代表播放器具备播放条件，不代表视频已经真正出首帧。
        // 保留首帧 watchdog，让上层在黑屏时有机会切换渲染方式/解码内核。
        if (!mIsPreparing) notifyRenderingStarted();
    }

    @Override
    public void onPlaybackStateChanged(int playbackState) {
        if (mPlayerEventListener == null) return;
        if (mIsPreparing) {
            if (playbackState == Player.STATE_ENDED) {
                // 极短片/空流 prepare 后直接结束: 不能吞掉, 否则停在 PREPARING 不切下一集
                mIsPreparing = false;
                mPlayerEventListener.onCompletion();
                return;
            }
            if (playbackState == Player.STATE_IDLE) {
                mIsPreparing = false;
                return;
            }
            if (playbackState == Player.STATE_READY) {
                mPlayerEventListener.onPrepared();
                mIsPreparing = false;
                // 音频-only 资源没有视频首帧事件，可以在 READY 时视为起播完成。
                if (!hasVideoTrack) {
                    retriedTimes = 0;
                    progressiveRetryAttempted = false;
                    directFallbackAttempted = false;
                }
                if (!hasVideoTrack || videoFrameRendered) notifyRenderingStarted();
            }
            return;
        }
        switch (playbackState) {
            case Player.STATE_BUFFERING:
                mPlayerEventListener.onInfo(MEDIA_INFO_BUFFERING_START, getBufferedPercentage());
                break;
            case Player.STATE_READY:
                mPlayerEventListener.onInfo(MEDIA_INFO_BUFFERING_END, getBufferedPercentage());
                break;
            case Player.STATE_ENDED:
                mPlayerEventListener.onCompletion();
                break;
            case Player.STATE_IDLE:
                break;
        }
    }

    /**
     * 内部重试同源：恢复出错前位置，并保留 playWhenReady
     * （手动暂停时内部重试不得擅自续播，故不用 start() 强开）。
     */
    private void retrySameSource() {
        long position = liveMode ? 0 : getCurrentPosition();
        boolean playWhenReady = mMediaPlayer != null && mMediaPlayer.getPlayWhenReady();
        setDataSource(path, headers);
        prepareAsync();
        if (mMediaPlayer != null) {
            if (position > 0) mMediaPlayer.seekTo(position);
            mMediaPlayer.setPlayWhenReady(playWhenReady);
        }
    }

    /**
     * 纯音频错误（AudioTrack 段）且画面已出：优先换一条受支持音轨，
     * 没有则禁用音频渲染器保画面无声续播，不为音频问题拆掉正常画面/降级内核。
     * 只尝试一次，出帧成功后才回补。
     */
    @SuppressLint("UnsafeOptInUsageError")
    private boolean tryRecoverAudioOnlyError() {
        if (audioOnlyRecoveryAttempted || !hasVideoTrack || !videoFrameRendered
                || mMediaPlayer == null || mTrackSelector == null) {
            return false;
        }
        MappingTrackSelector.MappedTrackInfo mapped = mTrackSelector.getCurrentMappedTrackInfo();
        if (mapped == null) return false;
        int audioRenderer = -1;
        for (int i = 0; i < mapped.getRendererCount(); i++) {
            if (mapped.getRendererType(i) == C.TRACK_TYPE_AUDIO) {
                audioRenderer = i;
                break;
            }
        }
        if (audioRenderer < 0) return false;
        audioOnlyRecoveryAttempted = true;
        try {
            TrackGroupArray groups = mapped.getTrackGroups(audioRenderer);
            // 找一条受支持且未选中的替代音轨
            int altGroup = -1;
            int altTrack = -1;
            for (Tracks.Group group : mMediaPlayer.getCurrentTracks().getGroups()) {
                if (group.getType() != C.TRACK_TYPE_AUDIO) continue;
                for (int gi = 0; gi < groups.length; gi++) {
                    if (groups.get(gi) != group.getMediaTrackGroup()) continue;
                    for (int ti = 0; ti < group.length; ti++) {
                        if (group.isTrackSupported(ti) && !group.isTrackSelected(ti)) {
                            altGroup = gi;
                            altTrack = ti;
                            break;
                        }
                    }
                    if (altGroup >= 0) break;
                }
                if (altGroup >= 0) break;
            }
            DefaultTrackSelector.Parameters.Builder builder =
                    mTrackSelector.getParameters().buildUpon();
            if (altGroup >= 0) {
                builder.setRendererDisabled(audioRenderer, false);
                builder.setSelectionOverride(audioRenderer, groups,
                        new DefaultTrackSelector.SelectionOverride(altGroup, altTrack));
                Log.w("tag--", "Audio-only error: switch to alternative audio track");
            } else {
                builder.setRendererDisabled(audioRenderer, true);
                Log.w("tag--", "Audio-only error: disable audio renderer, keep video");
            }
            mTrackSelector.setParameters(builder);
            retrySameSource();
            return true;
        } catch (RuntimeException e) {
            Log.w("tag--", "Audio-only recovery failed", e);
            return false;
        }
    }

    @Override
    public void onPlayerError(@NonNull PlaybackException error) {
        errorCode = error.errorCode;
        String rootMsg = PlayerHelper.getRootCauseMessage(error);
        lastErrorMessage = rootMsg != null ? rootMsg : String.valueOf(error.getMessage());
        Log.e("tag--", "Exo error=" + error.errorCode + " msg=" + lastErrorMessage);
        // 解码/渲染/音轨兼容错误不原地空转重试，立即上抛给 PlayFragment 触发内核降级
        if (PlaybackCompatProfile.isCompatibilityError(errorCode, lastErrorMessage)) {
            // 纯音频错误先保画面自愈，失败/已尝试过才上抛降级
            if (PlaybackCompatProfile.isAudioOnlyError(errorCode)
                    && tryRecoverAudioOnlyError()) {
                return;
            }
            if (mPlayerEventListener != null) {
                mPlayerEventListener.onError(error.errorCode, lastErrorMessage);
            }
            return;
        }
        String proxyServer = Hawk.get(HawkConfig.PROXY_SERVER, "");
        // 先处理错误容器推断：无扩展名直链常被默认识别为 HLS，但真实响应可能是 MP4/TS。
        // 清单解析失败（3001，如 "Input does not start with the #EXTM3U header"）同理：
        // 地址标着 .m3u8 或无扩展名被按 HLS 处理，实际回的却是 MP4/FLV 直链时，
        // HLS 解析器先报清单畸形，渐进式解析本可直接播。仅限从未出帧时回退——
        // 已出帧说明确是 HLS，中途清单刷新失败应走原重试/换线，不能拆成渐进式。
        // 源回 HTML/JSON 错误页时渐进式也会快速失败，随后正常上抛换线/换源，不会循环。
        // 此次回退不消耗代理列表的序号；渐进式仍失败时，才继续尝试 SOCKS 备用代理。
        if (!progressiveRetryAttempted
                && (errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                || errorCode == PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE
                || (errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
                    && !videoFrameRendered))) {
            progressiveRetryAttempted = true;
            forceProgressiveNext = true;
            try {
                retrySameSource();
                return;
            } catch (RuntimeException retryError) {
                Log.w("tag--", "Progressive source retry failed; continue with proxy fallback", retryError);
            }
        }
        if (proxyServer == null || proxyServer.trim().isEmpty()) {
            if (retriedTimes == 0 && !progressiveRetryAttempted) {
                retriedTimes = 1;
                socksProxyHost = null;
                socksProxyPort = 0;
                try {
                    retrySameSource();
                    return;
                } catch (RuntimeException retryError) {
                    Log.w("tag--", "Exo one-time retry failed", retryError);
                }
            }
            if (mPlayerEventListener != null) {
                mPlayerEventListener.onError(error.errorCode, lastErrorMessage);
            }
            return;
        }
        java.util.List<SocksProxyParser.Endpoint> proxyServers = SocksProxyParser.parseList(proxyServer);
        while (retriedTimes < proxyServers.size()) {
            SocksProxyParser.Endpoint endpoint = proxyServers.get(retriedTimes++);
            try {
                socksProxyHost = endpoint.host;
                socksProxyPort = endpoint.port;
                retrySameSource();
                return;
            } catch (RuntimeException retryError) {
                // 坏代理只跳过当前项，不应该阻断后续备用代理。
                Log.w("tag--", "Skip SOCKS proxy " + endpoint, retryError);
            }
        }
        // SOCKS 全部失败：最后回退直连试一次，不直接判死
        if (!directFallbackAttempted) {
            directFallbackAttempted = true;
            socksProxyHost = null;
            socksProxyPort = 0;
            try {
                retrySameSource();
                return;
            } catch (RuntimeException retryError) {
                Log.w("tag--", "Direct fallback after SOCKS failure failed", retryError);
            }
        }
        socksProxyHost = null;
        socksProxyPort = 0;
        if (mPlayerEventListener != null) {
            mPlayerEventListener.onError(error.errorCode, lastErrorMessage);
        }
        return;
    }

    @Override
    public void onVideoSizeChanged(@NonNull VideoSize videoSize) {
        if (mPlayerEventListener != null) {
            mPlayerEventListener.onVideoSizeChanged(videoSize.width, videoSize.height);
            if (videoSize.unappliedRotationDegrees > 0) {
                mPlayerEventListener.onInfo(MEDIA_INFO_VIDEO_ROTATION_CHANGED, videoSize.unappliedRotationDegrees);
            }
        }
    }
}
