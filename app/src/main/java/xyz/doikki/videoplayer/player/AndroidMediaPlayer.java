package xyz.doikki.videoplayer.player;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.view.Surface;
import android.view.SurfaceHolder;

import com.github.tvbox.osc.player.TrackInfo;
import com.github.tvbox.osc.player.TrackInfoBean;
import com.github.tvbox.osc.util.PlayerHelper;

import java.util.Map;
import xyz.doikki.videoplayer.util.PlayerUtils;
/**
 * 封装系统的MediaPlayer，不推荐，系统的MediaPlayer兼容性较差，建议使用IjkPlayer或者ExoPlayer
 */
public class AndroidMediaPlayer extends AbstractPlayer implements MediaPlayer.OnErrorListener,
        MediaPlayer.OnCompletionListener, MediaPlayer.OnInfoListener,
        MediaPlayer.OnBufferingUpdateListener, MediaPlayer.OnPreparedListener,
        MediaPlayer.OnVideoSizeChangedListener {

    protected MediaPlayer mMediaPlayer;
    private MediaPlayer.OnTimedTextListener mTimedTextListener;
    private int mBufferedPercent;

    public void setOnTimedTextListener(MediaPlayer.OnTimedTextListener listener) {
        mTimedTextListener = listener;
        if (mMediaPlayer != null) mMediaPlayer.setOnTimedTextListener(listener);
    }
    protected Context mAppContext;
    private boolean mIsPreparing;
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

    public AndroidMediaPlayer(Context context) {
        mAppContext = context.getApplicationContext();
    }

    @Override
    public void initPlayer() {
        if (mMediaPlayer != null) {
            MediaPlayer old = mMediaPlayer;
            mMediaPlayer = null;
            try {
                old.release();
            } catch (Exception ignored) {
            }
        }
        mMediaPlayer = new MediaPlayer();
        setOptions();
        mMediaPlayer.setAudioStreamType(AudioManager.STREAM_MUSIC);
        mMediaPlayer.setOnErrorListener(this);
        mMediaPlayer.setOnCompletionListener(this);
        mMediaPlayer.setOnInfoListener(this);
        mMediaPlayer.setOnBufferingUpdateListener(this);
        mMediaPlayer.setOnPreparedListener(this);
        mMediaPlayer.setOnVideoSizeChangedListener(this);
        mMediaPlayer.setOnTimedTextListener(mTimedTextListener);
    }

    @Override
    public void setDataSource(String path, Map<String, String> headers) {
        if (mMediaPlayer == null) return;
        try {
            mMediaPlayer.setDataSource(mAppContext, Uri.parse(path), headers);
        } catch (Exception e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void setDataSource(AssetFileDescriptor fd) {
        if (mMediaPlayer == null) return;
        try {
            mMediaPlayer.setDataSource(fd.getFileDescriptor(), fd.getStartOffset(), fd.getLength());
        } catch (Exception e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void start() {
        try {
            if (mMediaPlayer != null) mMediaPlayer.start();
        } catch (IllegalStateException e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void pause() {
        try {
            if (mMediaPlayer != null) mMediaPlayer.pause();
        } catch (IllegalStateException e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void stop() {
        try {
            if (mMediaPlayer != null) mMediaPlayer.stop();
        } catch (IllegalStateException e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void prepareAsync() {
        if (mMediaPlayer == null) return;
        try {
            mIsPreparing = true;
            mMediaPlayer.prepareAsync();
        } catch (IllegalStateException e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    /** release/reset 是主动拆解，不是播放失败：stop 在 Preparing/Idle 等状态抛的异常不能伪造 onError，
     *  否则加载中切集/换台/退出会误触发上层降级或换线。 */
    private void stopQuietly() {
        try {
            if (mMediaPlayer != null) mMediaPlayer.stop();
        } catch (Exception ignored) {
        }
    }

    @Override
    public void reset() {
        if (mMediaPlayer == null) return;
        stopQuietly();
        mMediaPlayer.reset();
        // reset 后重挂字幕监听，避免重播丢内置字幕回调
        mMediaPlayer.setOnTimedTextListener(mTimedTextListener);
        mMediaPlayer.setSurface(null);
        mMediaPlayer.setDisplay(null);
        mMediaPlayer.setVolume(1, 1);
    }

    @Override
    public boolean isPlaying() {
        return mMediaPlayer != null && mMediaPlayer.isPlaying();
    }

    @Override
    public void seekTo(long time) {
        if (mMediaPlayer == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                //使用这个api seekTo定位更加准确 支持android 8.0以上的设备 https://developer.android.com/reference/android/media/MediaPlayer#SEEK_CLOSEST
                mMediaPlayer.seekTo(time, MediaPlayer.SEEK_CLOSEST);
            } else {
                mMediaPlayer.seekTo((int) time);
            }
        } catch (IllegalStateException e) {
            notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void release() {
        if (mMediaPlayer == null) return;
        mMediaPlayer.setOnErrorListener(null);
        mMediaPlayer.setOnCompletionListener(null);
        mMediaPlayer.setOnInfoListener(null);
        mMediaPlayer.setOnBufferingUpdateListener(null);
        mMediaPlayer.setOnPreparedListener(null);
        mMediaPlayer.setOnVideoSizeChangedListener(null);
        mMediaPlayer.setOnTimedTextListener(null);
        mTimedTextListener = null;
        stopQuietly();
        final MediaPlayer mediaPlayer = mMediaPlayer;
        mMediaPlayer = null;
        new Thread() {
            @Override
            public void run() {
                try {
                    mediaPlayer.release();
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
        // release 后渲染层解绑会回调到这里, 内层已释放时静默忽略,
        // 不能伪造 onError 触发上层 autoRetry 复活旧播放
        if (mMediaPlayer == null) return;
        try {
            mMediaPlayer.setSurface(surface);
        } catch (Exception e) {
            if (surface != null) notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
    }

    @Override
    public void setDisplay(SurfaceHolder holder) {
        if (mMediaPlayer == null) return;
        try {
            mMediaPlayer.setDisplay(holder);
        } catch (Exception e) {
            if (holder != null) notifyError(-1, PlayerHelper.getRootCauseMessage(e));
        }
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
    public void setOptions() {
    }

    @Override
    public void setSpeed(float speed) {
        if (mMediaPlayer == null) return;
        // only support above Android M
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                mMediaPlayer.setPlaybackParams(mMediaPlayer.getPlaybackParams().setSpeed(speed));
            } catch (Exception e) {
                // 倍速设置失败只降级为原速, 不上报致命错误触发降级链
            }
        }
    }

    @Override
    public float getSpeed() {
        if (mMediaPlayer == null) return 1f;
        // only support above Android M
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                float speed = mMediaPlayer.getPlaybackParams().getSpeed();
                if (speed == 0f) speed = 1f;
                return speed;
            } catch (Exception e) {
                return 1f;
            }
        }
        return 1f;
    }

    @Override
    public long getTcpSpeed() {
        return PlayerUtils.getNetSpeed(mAppContext);
    }

    @Override
    public boolean onError(MediaPlayer mp, int what, int extra) {
        // 保留原始 what/extra，上层靠它区分网络错误与解码/格式错误
        lastErrorCode = what;
        lastErrorExtra = extra;
        notifyError(what, "系统播放器错误 what=" + what + " extra=" + extra);
        return true;
    }

    @Override
    public void onCompletion(MediaPlayer mp) {
        if (mPlayerEventListener != null) mPlayerEventListener.onCompletion();
    }

    @Override
    public boolean onInfo(MediaPlayer mp, int what, int extra) {
        if (mPlayerEventListener == null) return true;
        //解决MEDIA_INFO_VIDEO_RENDERING_START多次回调问题
        if (what == AbstractPlayer.MEDIA_INFO_RENDERING_START) {
            if (mIsPreparing) {
                mPlayerEventListener.onInfo(what, extra);
                mIsPreparing = false;
            }
        } else {
            mPlayerEventListener.onInfo(what, extra);
        }
        return true;
    }

    @Override
    public void onBufferingUpdate(MediaPlayer mp, int percent) {
        mBufferedPercent = percent;
    }

    @Override
    public void onPrepared(MediaPlayer mp) {
        if (mPlayerEventListener == null) return;
        mPlayerEventListener.onPrepared();
        start();
        // 修复播放纯音频时状态出错问题
        if (!isVideo()) {
            mPlayerEventListener.onInfo(AbstractPlayer.MEDIA_INFO_RENDERING_START, 0);
        }
    }

    private boolean isVideo() {
        if (mMediaPlayer == null) return false;
        try {
            MediaPlayer.TrackInfo[] trackInfo = mMediaPlayer.getTrackInfo();
            for (MediaPlayer.TrackInfo info :
                    trackInfo) {
                if (info.getTrackType() == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO) {
                    return true;
                }
            }
        } catch (Exception e) {
            return false;
        }
        return false;
    }

    @Override
    public void onVideoSizeChanged(MediaPlayer mp, int width, int height) {
        int videoWidth = mp.getVideoWidth();
        int videoHeight = mp.getVideoHeight();
        if (videoWidth != 0 && videoHeight != 0 && mPlayerEventListener != null) {
            mPlayerEventListener.onVideoSizeChanged(videoWidth, videoHeight);
        }
    }

    public TrackInfo getTrackInfo() {
        try {
            if (mMediaPlayer == null) return null;
            MediaPlayer.TrackInfo[] trackInfoArray = mMediaPlayer.getTrackInfo();
            if (trackInfoArray == null || trackInfoArray.length == 0) return null;
            TrackInfo data = new TrackInfo();
            int audioSelected = -1;
            int subtitleSelected = -1;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                try {
                    audioSelected = mMediaPlayer.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO);
                } catch (Exception ignored) {}
                try {
                    subtitleSelected = mMediaPlayer.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE);
                } catch (Exception ignored) {}
            }
            int index = 0;
            for (MediaPlayer.TrackInfo info : trackInfoArray) {
                int trackType = info.getTrackType();
                if (trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                    String language = info.getLanguage();
                    String trackName = (data.getAudio().size() + 1) + "：" + (language != null && !language.isEmpty() && !language.equals("und") ? language : "音轨" + (data.getAudio().size() + 1));
                    TrackInfoBean t = new TrackInfoBean();
                    t.name = trackName;
                    t.language = language != null ? language : "";
                    t.trackId = index;
                    t.selected = index == audioSelected;
                    data.addAudio(t);
                } else if (trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE
                        || trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT) {
                    String language = info.getLanguage();
                    TrackInfoBean t = new TrackInfoBean();
                    t.name = (data.getSubtitle().size() + 1) + "："
                            + (language != null && !language.isEmpty() && !language.equals("und")
                            ? language : "字幕" + (data.getSubtitle().size() + 1));
                    t.language = language != null ? language : "";
                    t.trackId = index;
                    t.selected = index == subtitleSelected;
                    data.addSubtitle(t);
                }
                index++;
            }
            return data;
        } catch (Exception e) {
            e.printStackTrace();
            return null;
        }
    }

    public void setTrack(int trackIndex) {
        if (mMediaPlayer == null || trackIndex < 0) return;
        try {
            MediaPlayer.TrackInfo[] info = mMediaPlayer.getTrackInfo();
            if (info != null && trackIndex >= info.length) return;
            mMediaPlayer.selectTrack(trackIndex);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}