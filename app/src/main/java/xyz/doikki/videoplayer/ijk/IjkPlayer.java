package xyz.doikki.videoplayer.ijk;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.net.Uri;
import android.os.Bundle;
import android.view.Surface;
import android.view.SurfaceHolder;

import com.github.tvbox.osc.util.PlayerHelper;

import java.io.IOException;
import java.util.Map;

import tv.danmaku.ijk.media.player.IMediaPlayer;
import tv.danmaku.ijk.media.player.IjkMediaPlayer;
import tv.danmaku.ijk.media.player.misc.ITrackInfo;
import tv.danmaku.ijk.media.player.misc.IjkTrackInfo;
import xyz.doikki.videoplayer.player.AbstractPlayer;
import xyz.doikki.videoplayer.player.VideoViewManager;

public class IjkPlayer extends AbstractPlayer implements IMediaPlayer.OnErrorListener,
        IMediaPlayer.OnCompletionListener, IMediaPlayer.OnInfoListener,
        IMediaPlayer.OnBufferingUpdateListener, IMediaPlayer.OnPreparedListener,
        IMediaPlayer.OnVideoSizeChangedListener, IjkMediaPlayer.OnNativeInvokeListener {

    protected IjkMediaPlayer mMediaPlayer;
    /** 内置字幕监听：reset/init 换实例后重挂，否则重播后字幕回调丢失 */
    private IMediaPlayer.OnTimedTextListener mTimedTextListener;
    private int mBufferedPercent;

    public void setOnTimedTextListener(IMediaPlayer.OnTimedTextListener listener) {
        mTimedTextListener = listener;
        if (mMediaPlayer != null) mMediaPlayer.setOnTimedTextListener(listener);
    }

    private void attachAllListeners() {
        if (mMediaPlayer == null) return;
        mMediaPlayer.setOnErrorListener(this);
        mMediaPlayer.setOnCompletionListener(this);
        mMediaPlayer.setOnInfoListener(this);
        mMediaPlayer.setOnBufferingUpdateListener(this);
        mMediaPlayer.setOnPreparedListener(this);
        mMediaPlayer.setOnVideoSizeChangedListener(this);
        mMediaPlayer.setOnNativeInvokeListener(this);
        mMediaPlayer.setOnTimedTextListener(mTimedTextListener);
    }
    private volatile int lastErrorCode = 0;
    private volatile int lastErrorExtra = 0;

    public int getLastErrorCode() {
        return lastErrorCode;
    }

    public int getLastErrorExtra() {
        return lastErrorExtra;
    }

    private void notifyError(int code, String msg) {
        if (mPlayerEventListener != null) {
            mPlayerEventListener.onError(code, msg);
        }
    }
    protected final Context mAppContext;

    public IjkPlayer(Context context) {
        mAppContext = context;
    }

    @Override
    public void initPlayer() {
        if (mMediaPlayer != null) {
            IjkMediaPlayer old = mMediaPlayer;
            mMediaPlayer = null;
            try {
                old.release();
            } catch (Exception ignored) {
            }
        }
        mMediaPlayer = new IjkMediaPlayer();
        //native日志
        IjkMediaPlayer.native_setLogLevel(VideoViewManager.getConfig().mIsEnableLog ? IjkMediaPlayer.IJK_LOG_INFO : IjkMediaPlayer.IJK_LOG_SILENT);
        setOptions();
        attachAllListeners();
    }

    @Override
    public void setOptions() {
    }

    @Override
    public void setDataSource(String path, Map<String, String> headers) {
        if (mMediaPlayer == null) return;
        try {
            Uri uri = Uri.parse(path);
            if (ContentResolver.SCHEME_ANDROID_RESOURCE.equals(uri.getScheme())) {
                RawDataSourceProvider rawDataSourceProvider = RawDataSourceProvider.create(mAppContext, uri);
                mMediaPlayer.setDataSource(rawDataSourceProvider);
            } else {
                mMediaPlayer.setDataSource(mAppContext, uri);
            }
        } catch (Exception e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void setDataSource(AssetFileDescriptor fd) {
        if (mMediaPlayer == null) return;
        try {
            mMediaPlayer.setDataSource(new RawDataSourceProvider(fd));
        } catch (Exception e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void pause() {
        if (mMediaPlayer == null) return;
        try {
            mMediaPlayer.pause();
        } catch (IllegalStateException e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void start() {
        if (mMediaPlayer == null) return;
        try {
            mMediaPlayer.start();
        } catch (IllegalStateException e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void stop() {
        if (mMediaPlayer == null) return;
        try {
            mMediaPlayer.stop();
        } catch (IllegalStateException e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void prepareAsync() {
        if (mMediaPlayer == null) return;
        try {
            mMediaPlayer.prepareAsync();
        } catch (IllegalStateException e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void reset() {
        if (mMediaPlayer == null) return;
        mMediaPlayer.reset();
        // native reset 会清掉监听：全部重挂（含字幕），不能只挂 videoSize
        attachAllListeners();
        setOptions();
    }

    @Override
    public boolean isPlaying() {
        return mMediaPlayer != null && mMediaPlayer.isPlaying();
    }

    @Override
    public void seekTo(long time) {
        if (mMediaPlayer == null) return;
        try {
            mMediaPlayer.seekTo((int) time);
        } catch (IllegalStateException e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void release() {
        // 先保存局部变量并置空字段，旧释放线程不会误放紧接着新建的 player
        final IjkMediaPlayer player = mMediaPlayer;
        mMediaPlayer = null;
        mTimedTextListener = null;
        if (player == null) return;
        player.setOnErrorListener(null);
        player.setOnCompletionListener(null);
        player.setOnInfoListener(null);
        player.setOnBufferingUpdateListener(null);
        player.setOnPreparedListener(null);
        player.setOnVideoSizeChangedListener(null);
        player.setOnTimedTextListener(null);
        player.setOnNativeInvokeListener(null);
        new Thread("IjkPlayer-release") {
            @Override
            public void run() {
                try {
                    player.release();
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
        }.start();
    }

    @Override
    public long getCurrentPosition() {
        return mMediaPlayer == null ? 0 : mMediaPlayer.getCurrentPosition();
    }

    @Override
    public long getDuration() {
        return mMediaPlayer == null ? 0 : mMediaPlayer.getDuration();
    }

    @Override
    public int getBufferedPercentage() {
        return mBufferedPercent;
    }

    @Override
    public void setSurface(Surface surface) {
        if (mMediaPlayer != null) mMediaPlayer.setSurface(surface);
    }

    @Override
    public void setDisplay(SurfaceHolder holder) {
        if (mMediaPlayer != null) mMediaPlayer.setDisplay(holder);
    }

    @Override
    public void setVolume(float v1, float v2) {
        if (mMediaPlayer != null) mMediaPlayer.setVolume(v1, v2);
    }

    @Override
    public void setLooping(boolean isLooping) {
        if (mMediaPlayer != null) mMediaPlayer.setLooping(isLooping);
    }

    @Override
    public void setSpeed(float speed) {
        if (mMediaPlayer != null) mMediaPlayer.setSpeed(speed);
    }

    @Override
    public float getSpeed() {
        return mMediaPlayer == null ? 1f : mMediaPlayer.getSpeed();
    }

    @Override
    public long getTcpSpeed() {
        return mMediaPlayer == null ? 0 : mMediaPlayer.getTcpSpeed();
    }

    @Override
    public boolean onError(IMediaPlayer mp, int what, int extra) {
        // 保留原始 what/extra，上层靠它区分网络错误与解码/格式错误
        lastErrorCode = what;
        lastErrorExtra = extra;
        notifyError(what, "IJK 播放错误 what=" + what + " extra=" + extra);
        return true;
    }

    @Override
    public void onCompletion(IMediaPlayer mp) {
        if (mPlayerEventListener != null) mPlayerEventListener.onCompletion();
    }

    @Override
    public boolean onInfo(IMediaPlayer mp, int what, int extra) {
        if (mPlayerEventListener != null) mPlayerEventListener.onInfo(what, extra);
        return true;
    }

    @Override
    public void onBufferingUpdate(IMediaPlayer mp, int percent) {
        mBufferedPercent = percent;
    }

    @Override
    public void onPrepared(IMediaPlayer mp) {
        if (mPlayerEventListener == null) return;
        mPlayerEventListener.onPrepared();
        // 修复播放纯音频时状态出错问题
        if (!isVideo()) {
            mPlayerEventListener.onInfo(AbstractPlayer.MEDIA_INFO_RENDERING_START, 0);
        }
    }

    private boolean isVideo() {
        if (mMediaPlayer == null) return false;
        IjkTrackInfo[] trackInfo = mMediaPlayer.getTrackInfo();
        if (trackInfo == null) return false;
        for (IjkTrackInfo info : trackInfo) {
            if (info.getTrackType() == ITrackInfo.MEDIA_TRACK_TYPE_VIDEO) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void onVideoSizeChanged(IMediaPlayer mp, int width, int height, int sar_num, int sar_den) {
        int videoWidth = mp.getVideoWidth();
        int videoHeight = mp.getVideoHeight();
        if (videoWidth != 0 && videoHeight != 0 && mPlayerEventListener != null) {
            mPlayerEventListener.onVideoSizeChanged(videoWidth, videoHeight);
        }
    }

    @Override
    public boolean onNativeInvoke(int what, Bundle args) {
        return true;
    }
}
