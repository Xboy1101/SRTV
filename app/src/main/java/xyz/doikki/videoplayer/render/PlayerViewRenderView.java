package xyz.doikki.videoplayer.render;

import static androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL;
import static androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT;
import static androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Bitmap;
import android.util.AttributeSet;
import android.util.Log;
import android.view.View;
import android.view.ViewParent;

import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.SubtitleView;

import com.github.tvbox.osc.player.EXOmPlayer;
import com.lzy.okgo.utils.OkLogger;

import xyz.doikki.videoplayer.player.AbstractPlayer;


@SuppressLint("ViewConstructor")
public class PlayerViewRenderView extends PlayerView implements IRenderView {

    // private final MeasureHelper mMeasureHelper;
    /** 视频原始宽高比，切回默认缩放时恢复，避免 16:9/4:3/裁剪的比例残留变形 */
    private float videoAspectRatio = 0f;

    public PlayerViewRenderView(Context context) {
        this(context, null);
    }

    public PlayerViewRenderView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public @androidx.annotation.OptIn(markerClass = UnstableApi.class)
    PlayerViewRenderView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        // mMeasureHelper = new MeasureHelper();
        setUseController(false);
        SubtitleView subtitleView = getSubtitleView();
        if (subtitleView != null) {//隐藏PlayerView自带的字幕
            subtitleView.setAlpha(0);
        }

    }

    @UnstableApi
    @Override
    public void attachToPlayer(AbstractPlayer player) {
        if (player instanceof EXOmPlayer) {
            ((EXOmPlayer) player).setPlayerView(this);
        } else {
            // 非 Exo 内核不用 PlayerView：解绑旧 ExoPlayer，避免残留画面/持有引用
            setPlayer(null);
        }
    }

    @Override
    public void setVideoSize(int videoWidth, int videoHeight) {
        if (videoWidth > 0 && videoHeight > 0) {
            videoAspectRatio = (float) videoWidth / videoHeight;
        }
    }

    @Override
    public void setVideoRotation(int degree) {
    }

    @UnstableApi
    @Override
    public void setScaleType(int scaleType) {
        try {
            switch (scaleType) {
                case 0:
                default: {
                    // 恢复视频原始比例，清掉 16:9/4:3/裁剪模式改过的 content aspect ratio
                    View surfaceView = getVideoSurfaceView();
                    if (surfaceView != null && videoAspectRatio > 0) {
                        ViewParent parent = surfaceView.getParent();
                        if (parent instanceof AspectRatioFrameLayout) {
                            onContentAspectRatioChanged((AspectRatioFrameLayout) parent, videoAspectRatio);
                        }
                    }
                    setResizeMode(RESIZE_MODE_FIT);
                    break;
                }
                case 3:
                    setResizeMode(RESIZE_MODE_ZOOM);
                    break;
                case 4:
                    setResizeMode(RESIZE_MODE_FILL);
                    break;
                case 1: {
                    View surfaceView = getVideoSurfaceView();
                    if (surfaceView != null) {
                        ViewParent parent = surfaceView.getParent();
                        if (parent instanceof AspectRatioFrameLayout) {
                            onContentAspectRatioChanged((AspectRatioFrameLayout) parent, (float) (16.0 / 9.0));
                            setResizeMode(RESIZE_MODE_FIT);
                        }
                    }
                    break;
                }

                case 2: {
                    View surfaceView = getVideoSurfaceView();
                    if (surfaceView != null) {
                        ViewParent parent = surfaceView.getParent();
                        if (parent instanceof AspectRatioFrameLayout) {
                            onContentAspectRatioChanged((AspectRatioFrameLayout) parent, (float) (4.0 / 3.0));
                            setResizeMode(RESIZE_MODE_FIT);
                        }
                    }
                    break;
                }
                case 5:
                    View surfaceView = getVideoSurfaceView();
                    if (surfaceView != null && getWidth() > 0 && getHeight() > 0) {
                        ViewParent parent = surfaceView.getParent();
                        if (parent instanceof AspectRatioFrameLayout) {
                            onContentAspectRatioChanged((AspectRatioFrameLayout) parent, (float) getWidth() / getHeight());
                            setResizeMode(RESIZE_MODE_ZOOM);
                        }
                    }
                    break;
            }
        } catch (Throwable t) {
            OkLogger.d("Throwable >>> " + Log.getStackTraceString(t));
        }
    }

    @Override
    public View getView() {
        return this;
    }

    @Override
    public Bitmap doScreenShot() {
        return null;
    }

    @Override
    public void release() {
        setPlayer(null);
    }
}