package com.github.tvbox.osc.ui.fragment;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.RenderProcessGoneDetail;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.Player;
import androidx.media3.common.text.Cue;
import androidx.recyclerview.widget.DiffUtil;

import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.base.BaseLazyFragment;
import com.github.tvbox.osc.bean.AbsXml;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.ParseBean;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.bean.SubtitleBean;
import com.github.tvbox.osc.bean.VodInfo;
import com.github.tvbox.osc.cache.CacheManager;
import com.github.tvbox.osc.cache.RoomDataManger;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.player.EXOmPlayer;
import com.github.tvbox.osc.player.IjkmPlayer;
import com.github.tvbox.osc.player.MyVideoView;
import xyz.doikki.videoplayer.player.AndroidMediaPlayer;
import com.github.tvbox.osc.player.TrackInfo;
import com.github.tvbox.osc.player.TrackInfoBean;
import com.github.tvbox.osc.player.controller.VodController;
import com.github.tvbox.osc.player.danmu.Parser;
import com.github.tvbox.osc.player.thirdparty.Kodi;
import com.github.tvbox.osc.player.thirdparty.MXPlayer;
import com.github.tvbox.osc.player.thirdparty.ReexPlayer;
import com.github.tvbox.osc.player.thirdparty.VlcPlayer;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.server.RemoteServer;
import com.github.tvbox.osc.subtitle.model.Subtitle;
import com.github.tvbox.osc.ui.activity.DetailActivity;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.dialog.DanmuSettingDialog;
import com.github.tvbox.osc.ui.dialog.SearchSubtitleDialog;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.ui.dialog.SubtitleDialog;
import com.github.tvbox.osc.util.AdBlocker;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.HawkUtils;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.M3U8;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.parser.SuperParse;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.github.tvbox.osc.util.PlaybackCompatProfile;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.util.LineOrder;
import com.github.tvbox.osc.util.PlaybackCandidates;
import com.github.tvbox.osc.util.SiteQualityStore;
import com.github.tvbox.osc.util.SourceRanker;
import com.github.tvbox.osc.util.StringUtils;
import com.github.tvbox.osc.util.SubtitleHelper;
import com.github.tvbox.osc.util.VideoParseRuler;
import com.github.tvbox.osc.util.XWalkUtils;
import com.github.tvbox.osc.util.thunder.Jianpian;
import com.github.tvbox.osc.util.thunder.Thunder;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.HttpHeaders;
import com.lzy.okgo.model.Response;
import com.obsez.android.lib.filechooser.ChooserDialog;
import com.orhanobut.hawk.Hawk;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.jetbrains.annotations.NotNull;
import org.json.JSONException;
import org.json.JSONObject;
import org.xwalk.core.XWalkJavascriptResult;
import org.xwalk.core.XWalkResourceClient;
import org.xwalk.core.XWalkSettings;
import org.xwalk.core.XWalkUIClient;
import org.xwalk.core.XWalkView;
import org.xwalk.core.XWalkWebResourceRequest;
import org.xwalk.core.XWalkWebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import master.flame.danmaku.danmaku.model.BaseDanmaku;
import master.flame.danmaku.danmaku.model.IDisplayer;
import master.flame.danmaku.danmaku.model.android.DanmakuContext;
import master.flame.danmaku.ui.widget.DanmakuView;
import me.jessyan.autosize.AutoSize;
import tv.danmaku.ijk.media.player.IMediaPlayer;
import tv.danmaku.ijk.media.player.IjkTimedText;
import xyz.doikki.videoplayer.player.AbstractPlayer;
import xyz.doikki.videoplayer.player.ProgressManager;

/**
 * 点播播放器（UI 重构阶段 D：PlayActivity 与 PlayFragment 合并为这一份实现）。
 * 两种宿主：
 * 1. DetailActivity 的小窗预览 / 页内全屏：宿主稍后调用 {@link #setData(Bundle)} 开始播放；
 * 2. 独立全屏播放页 PlayActivity：通过 {@link #newStandalone(Bundle)} 创建，数据放在 arguments 里，
 *    初始化完成后自动开始播放；播完最后一集、解析彻底失败时关闭宿主页面，退出时保留磁力缓存。
 */
public class PlayFragment extends BaseLazyFragment {

    private static final String ARG_STANDALONE = "playFragmentStandalone";

    /** 创建独立全屏播放页使用的实例；extras 与原 PlayActivity 的 Intent extras 相同（VodInfo、sourceKey 等） */
    public static PlayFragment newStandalone(Bundle extras) {
        Bundle args = extras == null ? new Bundle() : new Bundle(extras);
        args.putBoolean(ARG_STANDALONE, true);
        PlayFragment fragment = new PlayFragment();
        fragment.setArguments(args);
        return fragment;
    }

    /** 宿主是独立全屏播放页（而不是详情页小窗） */
    private boolean isStandalone() {
        Bundle args = getArguments();
        return args != null && args.getBoolean(ARG_STANDALONE, false);
    }

    /** 独立全屏播放页需要随播放结束一起关闭；详情页宿主不受影响 */
    private void finishStandaloneHost() {
        if (isStandalone() && mActivity != null && !mActivity.isFinishing()) {
            mActivity.finish();
        }
    }

    public MyVideoView mVideoView;
    private TextView mPlayLoadTip;
    private ImageView mPlayLoadErr;
    private ProgressBar mPlayLoading;
    private VodController mController;
    private SourceViewModel sourceViewModel;
    private Handler mHandler;

    ExecutorService executorService;
    private DanmakuView mDanmuView;
    private DanmakuContext mDanmakuContext;
    private String danmuText;

    private String videoURL;
    private long videoDuration = -1;
    private List<String> videoSegmentationURL = new ArrayList<>();

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_play;
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_SUBTITLE_SIZE_CHANGE) {
            mController.mSubtitleView.setTextSize((int) event.obj);
        }
        if (event.type == RefreshEvent.TYPE_SET_DANMU_SETTINGS) {
            setDanmuViewSettings((Boolean) event.obj);
        }
    }

    @Override
    protected void init() {
        initView();
        initViewModel();
        initData();
        initDanmuView();
    }
    private void initDanmuView() {
        mDanmuView  = findViewById(R.id.danmaku);
        mDanmakuContext = DanmakuContext.create();
        mVideoView.setDanmuView(mDanmuView);
    }

    private void setDanmuViewSettings(boolean reload) {
        float speed = HawkUtils.getDanmuSpeed();
        float alpha = HawkUtils.getDanmuAlpha();
        float sizeScale = HawkUtils.getDanmuSizeScale();
        int maxLine = HawkUtils.getDanmuMaxLine();
        HashMap<Integer, Integer> maxLines = new HashMap<>();
        maxLines.put(BaseDanmaku.TYPE_FIX_TOP, maxLine);
        maxLines.put(BaseDanmaku.TYPE_SCROLL_RL, maxLine);
        maxLines.put(BaseDanmaku.TYPE_SCROLL_LR, maxLine);
        maxLines.put(BaseDanmaku.TYPE_FIX_BOTTOM, maxLine);
        mDanmakuContext.setMaximumLines(maxLines).setScrollSpeedFactor(speed).setDanmakuTransparency(alpha).setScaleTextSize(sizeScale);
        mDanmakuContext.setDanmakuStyle(IDisplayer.DANMAKU_STYLE_STROKEN, 3).setDanmakuMargin(8);
        if (reload){
            if (executorService != null){
                executorService.shutdownNow();
                executorService = null;
            }
            executorService = Executors.newSingleThreadExecutor();
            executorService.execute(() -> {
                mDanmuView.release();
                mDanmuView.prepare(new Parser(danmuText), mDanmakuContext);
                App.post(()->{
                    if(mVideoView!=null && mVideoView.isPlaying()){
                        mDanmuView.seekTo(mVideoView.getCurrentPosition());
                    }
                });
            });
        }
    }

    public VodController getVodController() {
        return mController;
    }

    private void initView() {
        EventBus.getDefault().register(this);
        mHandler = new Handler(new Handler.Callback() {
            @Override
            public boolean handleMessage(@NonNull Message msg) {
                if (msg.what == MSG_START_WATCHDOG) {
                    onStartWatchdog();
                } else if (msg.what == MSG_BLACK_SCREEN_CHECK) {
                    onBlackScreenCheck();
                } else if (msg.what == MSG_STABLE_PLAY) {
                    triedFlags.clear();
                    autoRetryCount = 0;
                    onStablePlayReached();
                } else if (msg.what == MSG_SITE_TIMEOUT) {
                    // 超时消息携带请求代际号；旧候选的迟到 timeout 不能误杀新候选。
                    onFailoverSiteResult(null, true, msg.arg1);
                } else if (msg.what == 100) {
                    // 嗅探超时带会话号：旧集/旧解析的超时不得误杀新起播
                    if (msg.arg1 != 0 && isStaleSession(msg.arg1)) return false;
                    stopParse();
                    errorWithRetry("嗅探错误", false);
                } else if (msg.what == 200) {
                    if (msg.arg1 != 0 && isStaleSession(msg.arg1)) return false;
                    if (mHandler.hasMessages(100)) {
                        setTip("加载完成，嗅探视频中", true, false);
                    }
                } else if (msg.what == 300) {
                    // 300 携带播放器会话代际：旧会话迟到的错误提示不得盖回新播放
                    if (msg.arg1 != 0 && mVideoView != null
                            && msg.arg1 != mVideoView.getPlayerGeneration()) return false;
                    String tip = (String) msg.obj;
                    // 清单畸形（如源回 HTML/JSON 错误页）别把 Exo 英文原文糊脸上
                    if (tip != null && tip.contains("#EXTM3U")) {
                        tip = "播放源返回的不是有效视频清单，正在换线/换源";
                    }
                    setTip(tip, false, true);
                }
                return false;
            }
        });
        mVideoView = findViewById(R.id.mVideoView);
        mPlayLoadTip = findViewById(R.id.play_load_tip);
        mPlayLoading = findViewById(R.id.play_loading);
        mPlayLoadErr = findViewById(R.id.play_load_error);
        mController = new VodController(requireContext());
        mController.setCanChangePosition(true);
        mController.setEnableInNormal(true);
        mController.setGestureEnabled(true);
        ProgressManager progressManager = new ProgressManager() {
            @Override
            public void saveProgress(String url, long progress) {
                if (url == null) return;
                // videoDuration 此前从未赋值（恒 -1），片尾位置照存不误；
                // 保存时向播放器现取时长并单独落盘，续播时据此封顶。
                long duration = mVideoView != null ? mVideoView.getDuration() : 0;
                if (duration > 0) {
                    videoDuration = duration;
                    CacheManager.save(MD5.string2MD5(url + "#dur"), duration);
                }
                if (progress <= 0) {
                    CacheManager.save(MD5.string2MD5(url), 0L);
                    return;
                }
                // 距片尾不足 20 秒视为已看完：清进度，避免下次进来直接播完跳集
                if (duration > 0 && duration - progress < 20_000L) {
                    CacheManager.save(MD5.string2MD5(url), 0L);
                    return;
                }
                CacheManager.save(MD5.string2MD5(url), progress);
            }

            @Override
            public long getSavedProgress(String url) {
                int st = 0;
                try {
                    if (mVodPlayerCfg != null) st = mVodPlayerCfg.getInt("st");
                } catch (JSONException e) {
                    e.printStackTrace();
                }
                long skip = st * 1000L;
                if (url == null) return skip;
                Object cached = CacheManager.getCache(MD5.string2MD5(url));
                if (!(cached instanceof Number)) {
                    return skip;
                }
                long rec = ((Number) cached).longValue();
                if (rec < skip)
                    return skip;
                // 历史存量进度可能已贴片尾（旧版无上限）：用落盘时长封顶
                Object cachedDur = CacheManager.getCache(MD5.string2MD5(url + "#dur"));
                if (cachedDur instanceof Number) {
                    long dur = ((Number) cachedDur).longValue();
                    if (dur > 0 && rec >= dur - 20_000L) return skip;
                }
                return rec;
            }
        };
        mVideoView.setProgressManager(progressManager);
        mController.setListener(new VodController.VodControlListener() {

            @Override
            public void showDanmuSetting() {
                DanmuSettingDialog dialog = new DanmuSettingDialog(mActivity, mDanmuView);
                dialog.show();
            }

            @Override
            public void playStarted() {
                // STATE_PLAYING 由渲染开始（MEDIA_INFO_RENDERING_START）驱动，
                // 是 IJK/系统内核唯一的真出帧证据，尺寸只是流元数据不能冒充。
                renderingStartSeen = true;
                onFirstFrame();
            }

            @Override
            public void reportWrongSourceAndSwitch() {
                onReportWrongSourceAndSwitch();
            }

            @Override
            public void playNext(boolean rmProgress) {
                if (videoSegmentationURL.size() > 0) {
                    for (int i=0; i<videoSegmentationURL.size()-1; i++) {
                        if (videoSegmentationURL.get(i).equals(videoURL)) {
                            mVideoView.setPlayFromZeroPositionOnce(true);
                            startPlayUrl(videoSegmentationURL.get(i+1), new HashMap<>());//todo header
                            return;
                        }
                    }
                }
                String preProgressKey = progressKey;
                PlayFragment.this.playNext(rmProgress);
                if (rmProgress && preProgressKey != null)
                    CacheManager.delete(MD5.string2MD5(preProgressKey), 0);
            }

            @Override
            public void playPre() {
                if (videoSegmentationURL.size() > 0) {
                    for (int i=1; i<videoSegmentationURL.size(); i++) {
                        if (videoSegmentationURL.get(i).equals(videoURL)) {
                            mVideoView.setPlayFromZeroPositionOnce(true);
                            startPlayUrl(videoSegmentationURL.get(i-1), new HashMap<>());//todo header
                            return;
                        }
                    }
                }
                PlayFragment.this.playPrevious();
            }

            @Override
            public void changeParse(ParseBean pb) {
                autoRetryCount = 0;
                doParse(pb);
            }

            @Override
            public void updatePlayerCfg() {
                mVodInfo.playerCfg = mVodPlayerCfg.toString();
                if (playSwitched) {
                    // 换过线路 / 站点后详情页的 vodInfo 已过期，由本页直接写历史
                    savePlaySwitched();
                } else {
                    EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH, mVodPlayerCfg));
                }
            }

            @Override
            public void replay(boolean replay) {
                autoRetryCount = 0;
                compatDowngraded = false;
                triedCompatModes.clear();
                play(replay);
            }

            @Override
            public void errReplay() {
                if (handlePlaybackCompatError()) {
                    return;
                }
                errorWithRetry("视频播放出错", false);
            }

            @Override
            public void selectSubtitle() {
                try {
                    selectMySubtitle();
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }

            @Override
            public void selectAudioTrack() {
                selectMyAudioTrack();
            }

            @Override
            public void openVideo() {
                openMyVideo();
            }

            @Override
            public void prepared() {
                initSubtitleView();
            }

        });
        mVideoView.setVideoController(mController);
        mVideoView.setmHandler(mHandler);
    }

    //设置字幕
    void setSubtitle(String path) {
        if (path != null && path.length() > 0) {
            // 设置字幕
            mController.mSubtitleView.setVisibility(View.GONE);
            mController.mSubtitleView.setSubtitlePath(path);
            mController.mSubtitleView.setVisibility(View.VISIBLE);
        }
    }

    void selectMySubtitle() throws Exception {
        // 对话框打开后切集，用户再选字幕不能串到新一集并缓存到新集键下
        final int session = playbackSessionSerial;
        SubtitleDialog subtitleDialog = new SubtitleDialog(getActivity());

        subtitleDialog.setSubtitleViewListener(new SubtitleDialog.SubtitleViewListener() {
        	@Override
            public void setTextSize(int size) {
                mController.mSubtitleView.setTextSize(size);
            }@Override
            public void setSubtitleDelay(int milliseconds) {
                mController.mSubtitleView.setSubtitleDelay(milliseconds);
            }@Override
            public void selectInternalSubtitle() {
                selectMyInternalSubtitle();
            }@Override
            public void setTextStyle(int style) {
                setSubtitleViewTextStyle(style);
            }
        });
        subtitleDialog.setSearchSubtitleListener(new SubtitleDialog.SearchSubtitleListener() {
        	@Override
            public void openSearchSubtitleDialog() {
                SearchSubtitleDialog searchSubtitleDialog = new SearchSubtitleDialog(getActivity());
                searchSubtitleDialog.setSubtitleLoader(new SearchSubtitleDialog.SubtitleLoader() {
                	@Override
                    public void loadSubtitle(SubtitleBean subtitle) {
                    	if (!isAdded() || isStaleSession(session)) return;
                        requireActivity().runOnUiThread(new Runnable() {
                        	@Override
                            public void run() {
                                String zimuUrl = subtitle.getUrl();
                                LOG.i("Remote SubtitleBean Url: " + zimuUrl);
                                setSubtitle(zimuUrl); //设置字幕
                                if (searchSubtitleDialog != null) {
                                    searchSubtitleDialog.dismiss();
                                }
                            }
                        });
                    }
                });
              /*  EventBus.getDefault().register(searchSubtitleDialog);
                searchSubtitleDialog.setOnDismissListener(new DialogInterface.OnDismissListener() {
                	@Override
                    public void onDismiss(DialogInterface dialog) {
                        EventBus.getDefault().unregister(dialog);
                    }
                });*/
                if (mVodInfo.playFlag.contains("Ali") || mVodInfo.playFlag.contains("parse")) {
                    searchSubtitleDialog.setSearchWord(mVodInfo.playNote);
                } else {
                    searchSubtitleDialog.setSearchWord(mVodInfo.name);
                }
                searchSubtitleDialog.show();
            }
        });
        subtitleDialog.setLocalFileChooserListener(new SubtitleDialog.LocalFileChooserListener() {
        	@Override
            public void openLocalFileChooserDialog() {
                new ChooserDialog(getActivity())
                    .withFilter(false, false, "srt", "ass", "scc", "stl", "ttml")
                    .withStartFile("/storage/emulated/0/Download")
                    .withChosenListener(new ChooserDialog.Result() {
	                    @Override
	                    public void onChoosePath(String path, File pathFile) {
                            if (isStaleSession(session)) return;
	                        LOG.i("Local SubtitleBean Path: " + path);
	                        setSubtitle(path); //设置字幕
	                    }
	                })
                    .build()
                    .show();
            }
        });
        subtitleDialog.show();
    }

    void setSubtitleViewTextStyle(int style) {
        SubtitleHelper.upTextStyle(mController.mSubtitleView,style);
    }

    /** 切轨后延时恢复：走 mHandler 可取消、校验播放器身份、尊重手动暂停，
     *  不再用匿名 new Handler() 持有已销毁 Fragment/旧播放器。 */
    private Runnable trackSwitchResumeRunnable;

    private void postTrackSwitchResume(final AbstractPlayer mediaPlayer, final long progress) {
        if (mHandler == null) return;
        if (trackSwitchResumeRunnable != null) {
            mHandler.removeCallbacks(trackSwitchResumeRunnable);
        }
        trackSwitchResumeRunnable = () -> {
            if (!isAdded() || mVideoView == null
                    || mVideoView.getMediaPlayer() != mediaPlayer) return;
            mediaPlayer.seekTo(progress);
            if (!mVideoView.isUserPauseIntent()) {
                mediaPlayer.start();
            }
            if (mController != null) mController.startProgress();
        };
        mHandler.postDelayed(trackSwitchResumeRunnable, 800);
    }

    void selectMyInternalSubtitle() {
        AbstractPlayer mediaPlayer = mVideoView.getMediaPlayer();
        TrackInfo trackInfo = null;

        if (mediaPlayer instanceof EXOmPlayer) {
            trackInfo = ((EXOmPlayer) mediaPlayer).getTrackInfo();
        }
        if (mediaPlayer instanceof IjkmPlayer) {
            trackInfo = ((IjkmPlayer) mediaPlayer).getTrackInfo();
        }
        if (mediaPlayer instanceof AndroidMediaPlayer) {
            trackInfo = ((AndroidMediaPlayer) mediaPlayer).getTrackInfo();
        }

        if (trackInfo == null) {
            Toast.makeText(mContext, getString(R.string.vod_sub_na), Toast.LENGTH_SHORT).show();
            return;
        }

        List<TrackInfoBean> bean = trackInfo.getSubtitle();
        if (bean.size() < 1) {
            Toast.makeText(mContext, getString(R.string.vod_sub_na), Toast.LENGTH_SHORT).show();
            return;
        }
        SelectDialog<TrackInfoBean> dialog = new SelectDialog<>(getActivity());
        dialog.setTip(getString(R.string.vod_sub_sel));
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<TrackInfoBean>() {
            @Override
            public void click(TrackInfoBean value, int pos) {
                mController.mSubtitleView.setVisibility(View.VISIBLE);
                try {
                    for (TrackInfoBean subtitle : bean) {
                        subtitle.selected = subtitle.trackId == value.trackId;
                    }
                    mediaPlayer.pause();
                    long progress = mediaPlayer.getCurrentPosition();//保存当前进度，ijk 切换轨道 会有快进几秒
                    if (mediaPlayer instanceof IjkmPlayer) {
                        mController.mSubtitleView.destroy();
                        mController.mSubtitleView.clearSubtitleCache();
                        mController.mSubtitleView.isInternal = true;
                        ((IjkmPlayer) mediaPlayer).setTrack(value.trackId);
                        postTrackSwitchResume(mediaPlayer, progress);
                    }
                    if (mediaPlayer instanceof EXOmPlayer) {
                        mController.mSubtitleView.destroy();
                        mController.mSubtitleView.clearSubtitleCache();
                        mController.mSubtitleView.isInternal = true;
                        ((EXOmPlayer) mediaPlayer).selectExoTrack(value);
                        postTrackSwitchResume(mediaPlayer, progress);
                    }
                    if (mediaPlayer instanceof AndroidMediaPlayer) {
                        mController.mSubtitleView.destroy();
                        mController.mSubtitleView.clearSubtitleCache();
                        mController.mSubtitleView.isInternal = true;
                        ((AndroidMediaPlayer) mediaPlayer).setTrack(value.trackId);
                        postTrackSwitchResume(mediaPlayer, progress);
                    }
                    dialog.dismiss();
                } catch (Exception e) {
                    LOG.e("切换内置字幕出错");
                }
            }

            @Override
            public String getDisplay(TrackInfoBean val) {
                return val.name + (StringUtils.isEmpty(val.language) ? "" : " " + val.language);
            }
        }, new DiffUtil.ItemCallback<TrackInfoBean>() {
            @Override
            public boolean areItemsTheSame(@NonNull @NotNull TrackInfoBean oldItem, @NonNull @NotNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId;
            }

            @Override
            public boolean areContentsTheSame(@NonNull @NotNull TrackInfoBean oldItem, @NonNull @NotNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId;
            }
        }, bean, trackInfo.getSubtitleSelected(false));
        dialog.show();
    }

    void selectMyAudioTrack() {
        AbstractPlayer mediaPlayer = mVideoView.getMediaPlayer();

        TrackInfo trackInfo = null;
        if (mediaPlayer instanceof IjkmPlayer) {
            trackInfo = ((IjkmPlayer) mediaPlayer).getTrackInfo();
        }
        if (mediaPlayer instanceof EXOmPlayer) {
            trackInfo = ((EXOmPlayer) mediaPlayer).getTrackInfo();
        }
        if (mediaPlayer instanceof AndroidMediaPlayer) {
            trackInfo = ((AndroidMediaPlayer) mediaPlayer).getTrackInfo();
        }

        if (trackInfo == null) {
            Toast.makeText(mContext, getString(R.string.vod_no_audio), Toast.LENGTH_SHORT).show();
            return;
        }

        List<TrackInfoBean> bean = trackInfo.getAudio();
        if (bean.size() < 1) {
            Toast.makeText(mContext, getString(R.string.vod_no_audio), Toast.LENGTH_SHORT).show();
            return;
        }
        SelectDialog<TrackInfoBean> dialog = new SelectDialog<>(getActivity());
        dialog.setTip(getString(R.string.vod_audio));
        dialog.setAdapter(null, new SelectDialogAdapter.SelectDialogInterface<TrackInfoBean>() {
            @Override
            public void click(TrackInfoBean value, int pos) {
                try {
                    for (TrackInfoBean audio : bean) {
                        audio.selected = audio.trackId == value.trackId;
                    }
                    mediaPlayer.pause();
                    long progress = mediaPlayer.getCurrentPosition();//保存当前进度，ijk 切换轨道 会有快进几秒
                    if (mediaPlayer instanceof IjkmPlayer) {
                        ((IjkmPlayer) mediaPlayer).setTrack(value.trackId);
                    }
                    if (mediaPlayer instanceof EXOmPlayer) {
                        ((EXOmPlayer) mediaPlayer).selectExoTrack(value);
                    }
                    if (mediaPlayer instanceof AndroidMediaPlayer) {
                        ((AndroidMediaPlayer) mediaPlayer).setTrack(value.trackId);
                    }
                    postTrackSwitchResume(mediaPlayer, progress);
                    dialog.dismiss();
                } catch (Exception e) {
                    LOG.e("切换音轨出错");
                }
            }

            @Override
            public String getDisplay(TrackInfoBean val) {
                String name = val.name.replace("AUDIO,", "");
                name = name.replace("N/A,", "");
                name = name.replace(" ", "");
                return name + (StringUtils.isEmpty(val.language) ? "" : " " + val.language);
            }
        }, new DiffUtil.ItemCallback<TrackInfoBean>() {
            @Override
            public boolean areItemsTheSame(@NonNull @NotNull TrackInfoBean oldItem, @NonNull @NotNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId;
            }

            @Override
            public boolean areContentsTheSame(@NonNull @NotNull TrackInfoBean oldItem, @NonNull @NotNull TrackInfoBean newItem) {
                return oldItem.trackId == newItem.trackId;
            }
        }, bean, trackInfo.getAudioSelected(false));
        dialog.show();
    }

    void openMyVideo() {
        Intent i = new Intent();
        i.addCategory(Intent.CATEGORY_DEFAULT);
        i.setAction(Intent.ACTION_VIEW);
        if (videoURL == null) return;
        i.setDataAndType(Uri.parse(videoURL), "video/*");
        startActivity(Intent.createChooser(i, "Open Video with ..."));
    }

    void setTip(String msg, boolean loading, boolean err) {
        final Activity activity = getActivity();
        if (activity == null) return;
        final int session = playbackSessionSerial;
        final int tip = tipSerial;
        activity.runOnUiThread(() -> {
            // 旧播放会话/已被 hideTip 取代的提示不能覆盖新状态。
            if (session != playbackSessionSerial || tip != tipSerial) return;
            applyTipOnUiThread(msg, loading, err);
        });
    }

    /** 自动候选站提示必须同时属于当前播放会话和当前候选请求。 */
    private void setFailoverTip(int requestSerial, String msg, boolean loading, boolean err, boolean manual) {
        final Activity activity = getActivity();
        if (activity == null) return;
        final int session = playbackSessionSerial;
        final int tip = tipSerial;
        activity.runOnUiThread(() -> {
            if (session != playbackSessionSerial || tip != tipSerial
                    || requestSerial != activeFailoverSerial) return;
            // 自动失败链不能覆盖仍在播放的画面；用户手动换源则允许显示尝试状态。
            if (!manual && isCurrentPlaybackActive()) {
                stopAutomaticFailoverForActivePlayback();
                return;
            }
            applyTipOnUiThread(msg, loading, err);
        });
    }

    private void applyTipOnUiThread(String msg, boolean loading, boolean err) {
        if (!isAdded() || mPlayLoadTip == null || mPlayLoading == null || mPlayLoadErr == null) return;
        mPlayLoadTip.setText(msg);
        mPlayLoadTip.setVisibility(View.VISIBLE);
        mPlayLoading.setVisibility(loading ? View.VISIBLE : View.GONE);
        mPlayLoadErr.setVisibility(err ? View.VISIBLE : View.GONE);
    }

    void hideTip() {
        // 自增序号：让此前排队到主线程的 setTip/setFailoverTip 失效，避免「先 show 后 hide」顺序被反超。
        tipSerial++;
        final Activity activity = getActivity();
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            if (!isAdded() || mPlayLoadTip == null || mPlayLoading == null || mPlayLoadErr == null) return;
            mPlayLoadTip.setVisibility(View.GONE);
            mPlayLoading.setVisibility(View.GONE);
            mPlayLoadErr.setVisibility(View.GONE);
        });
    }

    void errorWithRetry(String err, boolean finish) {
        if (!autoRetry()) {
            if (!isAdded()) return;
            requireActivity().runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (finish) {
                        Toast.makeText(mContext, err, Toast.LENGTH_SHORT).show();
                        finishStandaloneHost();
                    } else {
                        setTip(err, false, true);
                    }
                }
            });
        }
    }

    private boolean yxdm(String url, Map<String, String> headers) {
        if (url.startsWith("https://www.ziyuantt.com/") && url.endsWith(".mp4")) {
            int st = url.indexOf("&url=");
            if (st > 1) {
                String [] urls = url.substring(st + 5).split("\\|");
                if (urls.length < 2) return false;
                stopLoadWebView(false);
                videoSegmentationURL.clear();
                videoSegmentationURL.addAll(Arrays.asList(urls));
                HashMap<String, String> hm = new HashMap<>();
                if (headers != null && headers.keySet().size() > 0) {
                    for (String k : headers.keySet()) {
                        hm.put(k, " " + headers.get(k));
                    }
                }
                loadFoundVideoUrls.add(urls[0]);
                loadFoundVideoUrlsHeader.put(videoSegmentationURL.get(0), hm);
                startPlayUrl(videoSegmentationURL.get(0), hm);
                return true;
            }
        }
        return false;
    }

    void playUrl(String url, HashMap<String, String> headers) {
        // 去广告拉取是异步的：捕获当前会话，迟到回调不得覆盖已切换的集/线路
        final int session = playbackSessionSerial;
        if (url == null) {
            startPlayUrl(null, headers);
            return;
        }
        int playerType = PlaybackCompatProfile.PLAYER_EXO_HW;
        if (mVodPlayerCfg != null) {
            playerType = PlayerHelper.availablePlayerType(
                    mVodPlayerCfg.optInt("pl", PlaybackCompatProfile.PLAYER_EXO_HW));
        }

        // 1. Exo 硬解 / Exo 软解：注册 sourceKey 上下文后直通 WarmMediaDataSource，
        //    零拷贝复用探源缓存的清单 / Key / 首片共享流，并由 WarmMediaDataSource 透明完成 PlaylistFilter 去广告。
        if (playerType == PlaybackCompatProfile.PLAYER_EXO_HW
                || playerType == PlaybackCompatProfile.PLAYER_EXO_SW) {
            com.github.tvbox.osc.util.stream.WarmMediaCache.get().registerContext(url, sourceKey, false);
            startPlayUrl(url, headers);
            return;
        }

        // 2. 外部播放器或未开启去广告或非 HLS：直传原始地址
        if (playerType >= 10
                || !Hawk.get(HawkConfig.VIDEO_PURIFY, true)
                || (!url.contains("://127.0.0.1/") && !url.contains(".m3u8"))) {
            startPlayUrl(url, headers);
            return;
        }

        // 3. 系统播放器（AndroidMediaPlayer）兜底去广告：优先复用 WarmMediaCache 写入 token 化 RemoteServer
        com.github.tvbox.osc.util.stream.WarmMediaCache.WarmEntry warmed =
                com.github.tvbox.osc.util.stream.WarmMediaCache.get().getWarmed(url, false);
        if (warmed != null && warmed.bytes != null && warmed.bytes.length > 0) {
            String content = new String(warmed.bytes, java.nio.charset.StandardCharsets.UTF_8);
            if (content.trim().startsWith("#EXTM3U") && !content.contains("#EXT-X-STREAM-INF:")) {
                String purified = M3U8.purify(warmed.finalUrl, content, sourceKey, false);
                if (purified != null) {
                    String token = RemoteServer.putM3u8Content(purified);
                    startPlayUrl("http://127.0.0.1:" + RemoteServer.serverPort + "/m3u8?id=" + token, headers);
                    return;
                }
                startPlayUrl(url, headers);
                return;
            }
        }

        OkGo.getInstance().cancelTag("m3u8-1");
        OkGo.getInstance().cancelTag("m3u8-2");
        HttpHeaders hheaders = new HttpHeaders();
        if (headers != null) {
            for (Map.Entry<String, String> s : headers.entrySet()) {
                hheaders.put(s.getKey(), s.getValue());
            }
        }

        OkGo.<String>get(url)
                .tag("m3u8-1")
                .headers(hheaders)
                .execute(new AbsCallback<String>() {
                    @Override
                    public void onSuccess(Response<String> response) {
                        if (isStaleSession(session)) return;
                        String content = response.body();
                        if (content == null || !content.trim().startsWith("#EXTM3U")) {
                            startPlayUrl(url, headers);
                            return;
                        }
                        if (content.contains("#EXT-X-STREAM-INF:")) {
                            boolean syncTracks = com.github.tvbox.osc.util.hls.PlaylistFilter.hasSynchronizedTracks(content);
                            String forwardUrl = com.github.tvbox.osc.util.StreamProbe.selectBestVariantUri(content, url);
                            if (forwardUrl == null || forwardUrl.isEmpty() || syncTracks) {
                                startPlayUrl(url, headers);
                                return;
                            }
                            final String finalForward = forwardUrl;
                            OkGo.<String>get(finalForward)
                                    .tag("m3u8-2")
                                    .headers(hheaders)
                                    .execute(new AbsCallback<String>() {
                                        @Override
                                        public void onSuccess(Response<String> resp2) {
                                            if (isStaleSession(session)) return;
                                            String subContent = resp2.body();
                                            String purified = M3U8.purify(finalForward, subContent, sourceKey, false);
                                            if (purified == null) {
                                                startPlayUrl(finalForward, headers);
                                            } else {
                                                String token = RemoteServer.putM3u8Content(purified);
                                                startPlayUrl("http://127.0.0.1:" + RemoteServer.serverPort + "/m3u8?id=" + token, headers);
                                            }
                                        }

                                        @Override
                                        public String convertResponse(okhttp3.Response response) throws Throwable {
                                            return response.body().string();
                                        }

                                        @Override
                                        public void onError(Response<String> response) {
                                            super.onError(response);
                                            if (isStaleSession(session)) return;
                                            startPlayUrl(url, headers);
                                        }
                                    });
                            return;
                        }

                        String purified = M3U8.purify(url, content, sourceKey, false);
                        if (purified == null) {
                            startPlayUrl(url, headers);
                        } else {
                            String token = RemoteServer.putM3u8Content(purified);
                            startPlayUrl("http://127.0.0.1:" + RemoteServer.serverPort + "/m3u8?id=" + token, headers);
                        }
                    }

                    @Override
                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        return response.body().string();
                    }

                    @Override
                    public void onError(Response<String> response) {
                        super.onError(response);
                        if (isStaleSession(session)) return;
                        startPlayUrl(url, headers);
                    }
                });
    }

    void startPlayUrl(String url, HashMap<String, String> headers) {
        if (!isAdded()) return;
        // post 到主线程执行前可能已切集/换解析：旧起播请求直接丢弃，不串集
        final int session = playbackSessionSerial;
        final String finalUrl = url;
        requireActivity().runOnUiThread(new Runnable() {
            @Override
            public void run() {
                // post 到执行之间 Fragment 可能已 detach：重新校验
                if (!isAdded() || isStaleSession(session)) return;
                stopParse();
                if (mVideoView != null) {
                    mVideoView.release();
                    if (finalUrl != null) {
                        String url = finalUrl;
                        videoURL = url;
                        // headers 每次起播都复制更新：同 URL 换了 headers（签名刷新等）
                        // 时降级重播不能再用旧 headers；复制也防调用方后续改 Map 污染
                        currentPlayHeaders = headers == null ? null : new HashMap<>(headers);
                        if (!url.equals(currentPlayUrl)) {
                            currentPlayUrl = url;
                            triedCompatModes.clear();
                            compatDowngraded = false;
                        }
                        watchdogRequeues = 0;
                        recordCurrentCompatMode();
                        try {
                            // mVodPlayerCfg 可能为 null（未经 setData 就触发解析）：null 按默认播放器走常规播放
                            int playerType = mVodPlayerCfg != null ? mVodPlayerCfg.getInt("pl") : -1;
                            // takagen99: Check for External Player
                            extPlay = false;
                            if (playerType >= 10) {
                                // 外部播放器分支：重新校验集数数据（post 到执行之间可能已被换集/换线改掉）
                                VodInfo.VodSeries vs = null;
                                if (mVodInfo != null && mVodInfo.seriesMap != null) {
                                    List<VodInfo.VodSeries> cur = mVodInfo.seriesMap.get(mVodInfo.playFlag);
                                    int curIdx = mVodInfo.playIndex;
                                    if (cur != null && curIdx >= 0 && curIdx < cur.size()) {
                                        vs = cur.get(curIdx);
                                    }
                                }
                                if (vs != null) {
                                    String playTitle = mVodInfo.name + " : " + vs.name;
                                    setTip("调用外部播放器" + PlayerHelper.getPlayerName(playerType) + "进行播放", true, false);
                                    boolean callResult = false;
                                    switch (playerType) {
                                        case 10: {
                                            extPlay = true;
                                            callResult = MXPlayer.run(requireActivity(), url, playTitle, playSubtitle, headers);
                                            break;
                                        }
                                        case 11: {
                                            extPlay = true;
                                            callResult = ReexPlayer.run(requireActivity(), url, playTitle, playSubtitle, headers);
                                            break;
                                        }
                                        case 12: {
                                            extPlay = true;
                                            callResult = Kodi.run(requireActivity(), url, playTitle, playSubtitle, headers);
                                            break;
                                        }
                                        case 13: {
                                            extPlay = true;
                                            callResult = VlcPlayer.run(requireActivity(), url, playTitle, playSubtitle, headers);
                                            break;
                                        }
                                    }
                                    if (callResult) {
                                        setTip("调用外部播放器" + PlayerHelper.getPlayerName(playerType) + "成功", true, false);
                                        return;
                                    }
                                    // 外部播放器未安装/无法处理当前请求时本次改内置内核
                                    // （PlayerHelper.updateCfg 把外部类型映射到最后选的内置内核，
                                    // 不落系统播放器）。不改 cfg：下次/下一集仍可尝试外部播放器，
                                    // 不能因一次 headers 拒绝就本会话永久放弃用户选择。
                                    extPlay = false;
                                    Toast.makeText(requireActivity(), "外部播放器无法打开此片源，改用内置播放器", Toast.LENGTH_SHORT).show();
                                }
                                // 集数数据无效：跳过外部播放器，走下面的常规播放
                            }
                        } catch (JSONException e) {
                            e.printStackTrace();
                        } catch (RuntimeException e) {
                            // post 到执行之间数据可能被换掉：NPE/越界不再逃逸
                            e.printStackTrace();
                        }
                        hideTip();
                        int curPl = mVodPlayerCfg != null ? mVodPlayerCfg.optInt("pl", PlaybackCompatProfile.PLAYER_EXO_HW) : PlaybackCompatProfile.PLAYER_EXO_HW;
                        int dashExoPl = (curPl == PlaybackCompatProfile.PLAYER_EXO_SW) ? PlaybackCompatProfile.PLAYER_EXO_SW : PlaybackCompatProfile.PLAYER_EXO_HW;
                        if (url.startsWith("data:application/dash+xml;base64,")) {
                            PlayerHelper.updateCfg(mVideoView, mVodPlayerCfg, dashExoPl, true);
                            App.getInstance().setDashData(url.split("base64,")[1]);
                            url = ControlManager.get().getAddress(true) + "dash/proxy.mpd";
                        } else if (url.contains(".mpd") || url.contains("type=mpd")) {
                            PlayerHelper.updateCfg(mVideoView, mVodPlayerCfg, dashExoPl, true);
                        } else {
                            PlayerHelper.updateCfg(mVideoView, mVodPlayerCfg, -1, true);
                        }
                        mVideoView.setProgressKey(progressKey);
                        if (headers != null) {
                            mVideoView.setUrl(url, headers);
                        } else {
                            mVideoView.setUrl(url);
                        }
                        mVideoView.start();
                        mController.resetSpeed();
                        // 起播看门狗：一直缓冲却不报错时（Exo 常见）按失败处理，进入换线 / 换源
                        startWatchdogTimeouts = 0;
                        mHandler.removeMessages(MSG_START_WATCHDOG);
                        mHandler.sendEmptyMessageDelayed(MSG_START_WATCHDOG, START_WATCHDOG_MS);
                        // 黑屏周期检测从起播就武装，不依赖 playStarted 回调是否到达
                        renderingStartSeen = false;
                        armBlackScreenCheck();
                    }
                }
            }
        });
    }

    /** 切集/重新 prepared 前清空外挂字幕残留，避免上一集字幕串到下一集 */
    private void clearSubtitleView() {
        if (mController == null || mController.mSubtitleView == null) return;
        mController.mSubtitleView.hasInternal = false;
        mController.mSubtitleView.isInternal = false;
        mController.mSubtitleView.reset();
        mController.mSubtitleView.setText("");
    }

    private void initSubtitleView() {
        if (mVideoView == null || mController == null || mController.mSubtitleView == null) return;
        clearSubtitleView();
        final int session = playbackSessionSerial;
    	final AbstractPlayer mediaPlayer = mVideoView.getMediaPlayer();
        TrackInfo trackInfo = null;
        if (mVideoView.getMediaPlayer() instanceof IjkmPlayer) {
            trackInfo = ((IjkmPlayer) (mVideoView.getMediaPlayer())).getTrackInfo();
            if (trackInfo != null && trackInfo.getSubtitle().size() > 0) {
                mController.mSubtitleView.hasInternal = true;
            }
            ((IjkmPlayer) (mVideoView.getMediaPlayer())).setOnTimedTextListener(new IMediaPlayer.OnTimedTextListener() {
                @Override
                public void onTimedText(IMediaPlayer mp, IjkTimedText text) {
                    // 旧播放器实例的迟到字幕回调不得写进新一集
                    if (isStaleSession(session) || mVideoView == null
                            || mVideoView.getMediaPlayer() != mediaPlayer) return;
                    if (mController.mSubtitleView.isInternal) {
                        Subtitle subtitle = new Subtitle();
                        subtitle.content = text.getText();
                        mController.mSubtitleView.onSubtitleChanged(subtitle);
                    }
                }
            });
        }

        if (mVideoView.getMediaPlayer() instanceof EXOmPlayer) {
            trackInfo = ((EXOmPlayer) (mVideoView.getMediaPlayer())).getTrackInfo();
            if (trackInfo != null && trackInfo.getSubtitle().size() > 0) {
                mController.mSubtitleView.hasInternal = true;
            }
            ((EXOmPlayer) (mVideoView.getMediaPlayer())).setOnTimedTextListener(new Player.Listener() {
                @Override
                public void onCues(@NonNull List<Cue> cues) {
                    if (isStaleSession(session) || mVideoView == null
                            || mVideoView.getMediaPlayer() != mediaPlayer) return;
                    if (cues.size() > 0) {
                        // 双语字幕是多条 cue：全部拼接，不能只取第一条截断第二行
                        StringBuilder sb = new StringBuilder();
                        for (Cue cue : cues) {
                            if (cue.text == null) continue;
                            String line = cue.text.toString().trim();
                            if (line.isEmpty()) continue;
                            if (sb.length() > 0) sb.append('\n');
                            sb.append(line);
                        }
                        if (sb.length() > 0 && mController.mSubtitleView.isInternal) {
                            Subtitle subtitle = new Subtitle();
                            subtitle.content = sb.toString();
                            mController.mSubtitleView.onSubtitleChanged(subtitle);
                        }
                    }else{
                        Subtitle subtitle = new Subtitle();
                        subtitle.content = "";
                        mController.mSubtitleView.onSubtitleChanged(subtitle);
                    }
                }
            });
        }

        if (mVideoView.getMediaPlayer() instanceof AndroidMediaPlayer) {
            trackInfo = ((AndroidMediaPlayer) (mVideoView.getMediaPlayer())).getTrackInfo();
            if (trackInfo != null && trackInfo.getSubtitle().size() > 0) {
                mController.mSubtitleView.hasInternal = true;
            }
            ((AndroidMediaPlayer) (mVideoView.getMediaPlayer())).setOnTimedTextListener(
                    (mp, text) -> {
                        if (isStaleSession(session) || mVideoView == null
                                || mVideoView.getMediaPlayer() != mediaPlayer) return;
                        if (mController.mSubtitleView.isInternal && text != null) {
                            Subtitle subtitle = new Subtitle();
                            subtitle.content = text.getText();
                            mController.mSubtitleView.onSubtitleChanged(subtitle);
                        }
                    });
        }

        mController.mSubtitleView.bindToMediaPlayer(mVideoView.getMediaPlayer());
        mController.mSubtitleView.setPlaySubtitleCacheKey(subtitleCacheKey);
        Object cachedSubtitle = subtitleCacheKey == null ? null
                : CacheManager.getCache(MD5.string2MD5(subtitleCacheKey));
        String subtitlePathCache = cachedSubtitle instanceof String ? (String) cachedSubtitle : null;
        if (subtitlePathCache != null && !subtitlePathCache.isEmpty()) {
            mController.mSubtitleView.setSubtitlePath(subtitlePathCache);
        } else {
            if (playSubtitle != null && playSubtitle.length() > 0) {
                mController.mSubtitleView.setSubtitlePath(playSubtitle);
            } else {
                if (mController.mSubtitleView.hasInternal) {
                    mController.mSubtitleView.isInternal = true;
                    if (mediaPlayer instanceof IjkmPlayer) {
                        if (trackInfo != null && trackInfo.getSubtitle()
                            .size() > 0) {
                            List < TrackInfoBean > subtitleTrackList = trackInfo.getSubtitle();
                            int selectedIndex = trackInfo.getSubtitleSelected(true);
                            boolean hasCh = false;
                            for (TrackInfoBean subtitleTrackInfoBean: subtitleTrackList) {
                                String lowerLang = subtitleTrackInfoBean.language.toLowerCase();
                                if (lowerLang.startsWith("zh") || lowerLang.startsWith("ch")) {
                                    hasCh = true;
                                    if (selectedIndex != subtitleTrackInfoBean.trackId) {
                                        ((IjkmPlayer)(mVideoView.getMediaPlayer()))
                                            .setTrack(subtitleTrackInfoBean.trackId);
                                        break;
                                    }
                                }
                            }
                            if (!hasCh)((IjkmPlayer)(mVideoView.getMediaPlayer()))
                                .setTrack(subtitleTrackList.get(0)
                                .trackId);
                        }
                    }
                }
            }
        }
    }

    private void initViewModel() {
        sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
        sourceViewModel.playResult.observeForever(mObserverPlayResult);
        sourceViewModel.detailResult.observeForever(mObserverFailoverDetail);
    }

    private final Observer<AbsXml> mObserverFailoverDetail = new Observer<AbsXml>() {
        @Override
        public void onChanged(AbsXml absXml) {
            // SourceViewModel 会把 getDetail 的 serial 写入成功/失败结果。
            // 不匹配当前请求的响应属于旧候选迟到结果，不能推进当前换源状态机。
            onFailoverSiteResult(absXml, false, absXml == null ? -1 : absXml.detailSerial);
        }
    };

    private final Observer<JSONObject> mObserverPlayResult= new Observer<JSONObject>() {
        @Override
        public void onChanged(JSONObject info) {
            if (info != null) {
                // 异步取播放信息无会话校验时，旧集结果迟到会覆盖新集起播/进度键/字幕
                int serial = info.optInt("playSerial", -1);
                if (serial != -1 && isStaleSession(serial)) return;
                if (info.optBoolean("playError", false)) {
                    errorWithRetry("获取播放信息错误", true);
                    return;
                }
                try {
                    String proKey = info.optString("proKey", null);
                    if (proKey != null) progressKey = proKey;
                    boolean parse = info.optString("parse", "1").equals("1");
                    boolean jx = info.optString("jx", "0").equals("1");
                    // 换线/换源后新线路常不带字幕：保留同集已有的外挂字幕，不被空值冲掉
                    String newSubtitle = info.optString("subt", "");
                    if (!newSubtitle.isEmpty()) {
                        playSubtitle = newSubtitle;
                    } else if (playSubtitle == null) {
                        playSubtitle = "";
                    }
                    if (playSubtitle.isEmpty() && info.has("subs")) {
                        try {
                            JSONObject obj = info.getJSONArray("subs").optJSONObject(0);
                            String url = obj.optString("url", "");
                            if (!TextUtils.isEmpty(url) && !FileUtils.hasExtension(url)) {
                                String format = obj.optString("format", "");
                                String name = obj.optString("name", "字幕");
                                String ext = ".srt";
                                switch (format) {
                                    case "text/x-ssa":
                                        ext = ".ass";
                                        break;
                                    case "text/vtt":
                                        ext = ".vtt";
                                        break;
                                    case "application/x-subrip":
                                        ext = ".srt";
                                        break;
                                    case "text/lrc":
                                        ext = ".lrc";
                                        break;
                                }
                                String filename = name + (name.toLowerCase().endsWith(ext) ? "" : ext);
                                url += "#" + URLEncoder.encode(filename);
                            }
                            playSubtitle = url;
                        } catch (Throwable th) {}
                    }
                    String subtKey = info.optString("subtKey", null);
                    if (subtKey != null) subtitleCacheKey = subtKey;
                    String playUrl = info.optString("playUrl", "");
                    String msg = info.optString("msg", "");
                    if (!msg.isEmpty()) {
                        Toast.makeText(mContext, msg, Toast.LENGTH_SHORT).show();
                    }
                    String flag = info.optString("flag");
                    String url = info.getString("url");
                    String danmaku = info.optString("danmaku");
                    HashMap<String, String> headers = null;
                    webUserAgent = null;
                    webHeaderMap = null;
                    if (info.has("header")) {
                        try {
                            JSONObject hds = new JSONObject(info.getString("header"));
                            Iterator<String> keys = hds.keys();
                            while (keys.hasNext()) {
                                String key = keys.next();
                                if (headers == null) {
                                    headers = new HashMap<>();
                                }
                                headers.put(key, hds.getString(key));
                                if (key.equalsIgnoreCase("user-agent")) {
                                    webUserAgent = hds.getString(key).trim();
                                } else if (key.equalsIgnoreCase("cookie")) {
                                    for (String split : hds.getString(key).split(";"))
                                        CookieManager.getInstance().setCookie(url, split.trim());
                                }
                            }
                            webHeaderMap = headers;
                        } catch (Throwable th) {

                        }
                    }
                    if (parse || jx) {
                        boolean userJxList = (playUrl.isEmpty() && ApiConfig.get().getVipParseFlags().contains(flag)) || jx;
                        initParse(flag, userJxList, playUrl, url);
                    } else {
                        mController.showParse(false);
                        playUrl(playUrl + url, headers);
                    }
                    checkDanmu(danmaku);
                } catch (Throwable th) {
                    errorWithRetry("获取播放信息错误", true);
                }
            } else {
                errorWithRetry("获取播放信息错误", true);
            }
        }        
    };

    private void checkDanmu(String danmu) {
        danmuText = danmu;
        mDanmuView.release();
        mDanmuView.setVisibility(TextUtils.isEmpty(danmuText) || !HawkUtils.getDanmuOpen() ? View.GONE : View.VISIBLE);
        if (TextUtils.isEmpty(danmuText)
                || !HawkUtils.getDanmuOpen()
                || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && mActivity.isInPictureInPictureMode())) return;
        if (!danmuText.isEmpty()) {
            mController.setHasDanmu(true);
            setDanmuViewSettings(true);
        }
    }

    public void setData(Bundle bundle) {
        cancelPendingFailoverRequest();
        mVodInfo = (VodInfo) bundle.getSerializable("VodInfo");
        sourceKey = bundle.getString("sourceKey");
        sourceBean = ApiConfig.get().getSource(sourceKey);
        siteCandidates.clear();
        siteCandidates.addAll(PlaybackCandidates.get(bundle.getString(PlaybackCandidates.EXTRA_TOKEN, null)));
        if (mController != null) {
            mController.setSwitchSourceVisible(!siteCandidates.isEmpty());
        }
        triedFlags.clear();
        playSwitched = false;
        failoverCandidate = null;
        // 用户重新选片/选源：即使作品+集与上一回相同，也按新会话全量重置
        lastPlayIdentity = null;
        initPlayerCfg();
        play(false);
    }

    private void initData() {
        Bundle args = getArguments();
        if (isStandalone() && args != null && args.containsKey("VodInfo")) {
            setData(args);
        }
    }

    void initPlayerCfg() {
        try {
            mVodPlayerCfg = new JSONObject(mVodInfo.playerCfg);
        } catch (Throwable th) {
            mVodPlayerCfg = new JSONObject();
        }
        try {
            if (!mVodPlayerCfg.has("pl")) {
                int playType = Hawk.get(HawkConfig.PLAY_TYPE, PlaybackCompatProfile.PLAYER_EXO_HW);
                boolean configurationFile = HawkUtils.getVodPlayerPreferredConfigurationFile();
                int playerType = sourceBean != null ? sourceBean.getPlayerType() : -1;
                if (configurationFile && playerType != -1) {
                    playType = playerType;
                }
                mVodPlayerCfg.put("pl", PlayerHelper.availablePlayerType(playType));
            } else {
                mVodPlayerCfg.put("pl", PlayerHelper.availablePlayerType(mVodPlayerCfg.optInt("pl", PlaybackCompatProfile.PLAYER_EXO_HW)));
            }
            if (!mVodPlayerCfg.has("pr")) {
                mVodPlayerCfg.put("pr", PlaybackCompatProfile.normalizeRenderType(Hawk.get(HawkConfig.PLAY_RENDER, PlaybackCompatProfile.RENDER_SURFACE)));
            }
            if (!mVodPlayerCfg.has("ijk")) {
                mVodPlayerCfg.put("ijk", Hawk.get(HawkConfig.IJK_CODEC, ""));
            }
            if (!mVodPlayerCfg.has("sc")) {
                mVodPlayerCfg.put("sc", Hawk.get(HawkConfig.PLAY_SCALE, 0));
            }
            if (!mVodPlayerCfg.has("sp")) {
                float savedSpeed = Hawk.get(HawkConfig.PLAY_SPEED, 1.0f);
                if (savedSpeed < 0.25f || savedSpeed > 5.0f) {
                    savedSpeed = 1.0f;
                }
                mVodPlayerCfg.put("sp", savedSpeed);
            }
            if (!mVodPlayerCfg.has("st")) {
                mVodPlayerCfg.put("st", 0);
            }
            if (!mVodPlayerCfg.has("et")) {
                mVodPlayerCfg.put("et", 0);
            }
        } catch (Throwable th) {

        }
        mController.setPlayerConfig(mVodPlayerCfg);
    }

    void initPlayerDrive() {
        try {
            if (!mVodPlayerCfg.has("pl")) {
                mVodPlayerCfg.put("pl", PlayerHelper.availablePlayerType(Hawk.get(HawkConfig.PLAY_TYPE, PlaybackCompatProfile.PLAYER_EXO_HW)));
            }
            if (!mVodPlayerCfg.has("pr")) {
                mVodPlayerCfg.put("pr", PlaybackCompatProfile.normalizeRenderType(Hawk.get(HawkConfig.PLAY_RENDER, PlaybackCompatProfile.RENDER_SURFACE)));
            }
            if (!mVodPlayerCfg.has("ijk")) {
                mVodPlayerCfg.put("ijk", Hawk.get(HawkConfig.IJK_CODEC, ""));
            }
            if (!mVodPlayerCfg.has("sc")) {
                mVodPlayerCfg.put("sc", Hawk.get(HawkConfig.PLAY_SCALE, 0));
            }
            if (!mVodPlayerCfg.has("sp")) {
                float savedSpeed = Hawk.get(HawkConfig.PLAY_SPEED, 1.0f);
                if (savedSpeed < 0.25f || savedSpeed > 5.0f) {
                    savedSpeed = 1.0f;
                }
                mVodPlayerCfg.put("sp", savedSpeed);
            }
            if (!mVodPlayerCfg.has("st")) {
                mVodPlayerCfg.put("st", 0);
            }
            if (!mVodPlayerCfg.has("et")) {
                mVodPlayerCfg.put("et", 0);
            }
        } catch (Throwable th) {

        }
        mController.setPlayerConfig(mVodPlayerCfg);
    }

    public boolean onBackPressed() {
        return mController.onBackPressed();
    }

    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event != null) {
            return mController.onKeyEvent(event);
        }
        return false;
    }

    // takagen99 : Picture-in-Picture support
    public boolean extPlay;
    
    @Override
    public void onPause() {
        super.onPause();
        if (mVideoView != null) {
            getVodController().mProgressTop.setAlpha(0);
            mVideoView.pauseForLifecycle();
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (mVideoView != null) {
            getVodController().mProgressTop.setAlpha(1);
            mVideoView.resume();
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        if (hidden) {
            if (mVideoView != null) {
                mVideoView.pauseForLifecycle();
            }
        } else {
            if (mVideoView != null) {
                mVideoView.resume();
            }
        }
        super.onHiddenChanged(hidden);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if(executorService!=null){
            executorService.shutdownNow();
            executorService = null;
        }
        //手动注销
        sourceViewModel.playResult.removeObserver(mObserverPlayResult);
        sourceViewModel.detailResult.removeObserver(mObserverFailoverDetail);
        if (mHandler != null) {
            mHandler.removeMessages(MSG_START_WATCHDOG);
            mHandler.removeMessages(MSG_BLACK_SCREEN_CHECK);
            mHandler.removeMessages(MSG_SITE_TIMEOUT);
            mHandler.removeMessages(MSG_STABLE_PLAY);
            // 嗅探消息也要清：否则销毁后 100（嗅探超时）仍会触发 errorWithRetry，
            // 在已销毁的 Fragment 上复活解析/换线/播放
            mHandler.removeMessages(100);
            mHandler.removeMessages(200);
            mHandler.removeMessages(300);
            if (trackSwitchResumeRunnable != null) {
                mHandler.removeCallbacks(trackSwitchResumeRunnable);
                trackSwitchResumeRunnable = null;
            }
        }
        EventBus.getDefault().unregister(this);
        if (mVideoView != null) {
            mVideoView.release();
            mVideoView = null;
        }
        stopLoadWebView(true);
        stopParse();
        Thunder.stop(!isStandalone()); // 停止磁力下载；独立播放页保留缓存，与合并前一致
        Jianpian.finish();//停止p2p下载
        App.getInstance().setDashData(null);
    }
    
    public MyVideoView getPlayer() {
        return mVideoView;
    }

    private VodInfo mVodInfo;
    private JSONObject mVodPlayerCfg;
    private String sourceKey;
    private SourceBean sourceBean;

    public void playNext(boolean inProgress) {
        boolean hasNext = true;
        if (mVodInfo == null || mVodInfo.seriesMap.get(mVodInfo.playFlag) == null) {
            hasNext = false;
        } else {
            hasNext = mVodInfo.getplayIndex() + 1 < mVodInfo.seriesMap.get(mVodInfo.playFlag).size();
        }
        if (!hasNext) {
            if(mVodInfo.reverseSort){
                Toast.makeText(requireContext(), "已经是第一集了", Toast.LENGTH_SHORT).show();
            }else {
                Toast.makeText(requireContext(), "已经是最后一集了", Toast.LENGTH_SHORT).show();
            }
            if (inProgress) {
                if (isStandalone()) {
                    finishStandaloneHost();
                } else if (mActivity instanceof DetailActivity && ((DetailActivity) mActivity).fullWindows) {
                    // takagen99: To auto go back to Detail Page after last episode
                    ((DetailActivity) mActivity).toggleFullPreview();
                }
            }
            return;
        }
        mVodInfo.playIndex++;
        mVodInfo.playGroup += mVodInfo.playIndex / mVodInfo.playGroupCount;
        mVodInfo.playIndex = mVodInfo.playIndex %  mVodInfo.playGroupCount;
        play(false);
    }

    public void playPrevious() {
        boolean hasPre = true;
        if (mVodInfo == null || mVodInfo.seriesMap.get(mVodInfo.playFlag) == null) {
            hasPre = false;
        } else {
            hasPre = mVodInfo.getplayIndex() - 1 >= 0;
        }
        if (!hasPre) {
            if(mVodInfo.reverseSort){
                Toast.makeText(requireContext(), "已经是最后一集了", Toast.LENGTH_SHORT).show();
            }else {
                Toast.makeText(requireContext(), "已经是第一集了", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if(mVodInfo.playIndex == 0){
            mVodInfo.playGroup--;
            mVodInfo.playIndex = mVodInfo.playGroupCount - 1;
        }else{
            mVodInfo.playIndex--;
        }
        play(false);
    }

    private int autoRetryCount = 0;

    /**
     * 失败处理链：嗅探到的备选地址 → 同一地址重试 1 次 → 同一集换下一条线路 → 换下一个同名站点。
     * 原来这里会在 IJK / 系统播放器之间切换并写进历史，但 IJK 没有打包，只会把配置写乱，已去掉。
     * 换线、换站只在独立播放页做；详情页小窗保持原行为。
     */
    boolean autoRetry() {
        // 用户手动换源请求在途时，当前实例的报错/迟到错误都不得取消该请求或改走换线；
        // 手动候选链有 12 秒超时兜底，结束后 showFailoverExhausted 会按画面是否还在区分提示。
        if (activeFailoverManual) return true;
        // 旧 MediaPlayer/解析回调可能在新实例已出画后才到达。
        // 当前底层播放器仍在播放时，不能再重试、换线或消耗候选站点。
        if (stopAutomaticFailoverForActivePlayback()) {
            LOG.i("Ignore stale playback failure: current player is still playing");
            return true;
        }
        if (loadFoundVideoUrls != null && loadFoundVideoUrls.size() > 0) {
            autoRetryFromLoadFoundVideoUrls();
            return true;
        }
        if (autoRetryCount < 1) {
            autoRetryCount++;
            play(false);
            return true;
        }
        autoRetryCount = 0;
        mHandler.removeMessages(MSG_START_WATCHDOG);
        if (mVodInfo == null) return false;
        recordFailure();
        if (!isStandalone()) return false;
        if (failoverEpisode != mVodInfo.getplayIndex()) {
            // 用户换了集，重新开始计数
            triedFlags.clear();
        }
        if (tryNextLine()) return true;
        return tryNextSite();
    }

    // ---------------------------------------------------------------- 失败换线 / 换源

    // 失败路径的三个超时。成功路径不看这些值；收紧它们只影响「坏源要拖多久才切换」。
    private static final long SNIFF_TIMEOUT_MS = 8 * 1000;
    private static final long START_WATCHDOG_MS = 8 * 1000;
    /**
     * 要严格大于详情请求自身的超时，避免迟到的失败结果被算到下一个候选头上。
     * 详情请求走 OkGoHelper.DEFAULT_MILLISECONDS = 10s（全源码没有 15s 的常量，原注释写 15 秒是旧的），
     * 所以这里取 12s：比 10s 留 2 秒余量，比原来的 20s 收紧了 40%。
     * 方案原本写 10s，但那样等于请求超时本身，会踩到上面这条约束，故按代码现状取 12s。
     */
    private static final long SITE_DETAIL_TIMEOUT_MS = 12 * 1000;
    /** 稳定播放这么久才算真正成功，之后才清空换线计数，避免“能起播随即报错”的源无限重试 */
    private static final long STABLE_PLAY_MS = 10 * 1000;
    private static final int MSG_STABLE_PLAY = 700;
    private static final int MSG_START_WATCHDOG = 500;
    private static final int MSG_BLACK_SCREEN_CHECK = 501;
    /** 黑屏判定宽限：累计「正在播放且位置推进但无画面」达到此时长才降级 */
    private static final long BLACK_SCREEN_CHECK_MS = 6000L;
    /** 黑屏周期检测间隔（确认出画前持续检测） */
    private static final long BLACK_SCREEN_PERIOD_MS = 2000L;
    /** 降级后写全局默认所需的最短稳定播放时长 */
    private static final long STABLE_PERSIST_MS = 30 * 1000;
    private static final int MSG_SITE_TIMEOUT = 600;
    private final Set<String> triedCompatModes = new HashSet<>();
    private boolean compatDowngraded = false;
    private String currentPlayUrl = null;
    private HashMap<String, String> currentPlayHeaders = null;
    private final List<PlaybackCandidates.Candidate> siteCandidates = new ArrayList<>();
    private final Set<String> triedFlags = new HashSet<>();
    private int failoverEpisode = -1;
    /** 已自动换过线路或站点：之后不再给详情页发集数下标，改发 TYPE_PLAY_SWITCHED，历史由本页写 */
    private boolean playSwitched = false;
    private volatile PlaybackCandidates.Candidate failoverCandidate = null;
    private long playRequestAt = 0;
    private boolean firstFrameRecorded = false;
    /** 本次起播是否收到渲染开始（STATE_PLAYING）；每次 startPlayUrl/降级时清零 */
    private boolean renderingStartSeen = false;
    /** 黑屏降级耗尽时强制走换线：绕过 autoRetry 的「仍在播放」吞错守卫（有声黑屏本就在播） */
    private boolean blackScreenFailoverForced = false;
    /** 候选站点详情请求代际号；迟到响应/超时不得影响后续候选或已成功的播放。 */
    private int failoverRequestSerial = 0;
    private volatile int activeFailoverSerial = -1;
    private volatile boolean activeFailoverManual = false;
    /** 每次用户/自动切集起播递增，用于丢弃排队到主线程的旧提示。 */
    private volatile int playbackSessionSerial = 0;
    /** 提示序号：hideTip 自增，使此前排队中的 setTip/setFailoverTip 失效，避免 show 反超 hide。 */
    private volatile int tipSerial = 0;
    /** 播放状态回调偶发丢失时，用播放位置推进作为第二重活动播放证据。 */
    private long lastObservedPlaybackPosition = -1;
    private long lastPlaybackProgressAtMs = 0;
    /** 黑屏检测累计的「播放中无画面」时长与上次采样位置 */
    private long blackCheckPlayingMs = 0;
    private long lastBlackCheckPosition = -1;
    private long lastBlackCheckAtMs = 0;
    /** 起播看门狗因暂停/隐藏重排的次数（防无限重排） */
    private int watchdogRequeues = 0;
    /** 最近一次兼容降级的时刻/位置与稳定持久化重试次数 */
    private long downgradeAtMs = 0;
    private long downgradePosition = 0;
    private int stablePersistTries = 0;
    /** 本次降级是否允许写全局默认：起播超时多半是网络慢而非内核不兼容，只在本会话生效 */
    private boolean downgradePersistEligible = true;
    /** 当前起播已超时的次数：第一次先同内核宽限一轮，第二次才降级 */
    private int startWatchdogTimeouts = 0;

    /**
     * 使用播放器当前实例的真实运行状态判断是否仍在播放。
     * 单看 STATE_READY/STATE_BUFFERING 容易把缓冲期间保留的画面误判成播放成功；
     * VideoView.isPlaying() 会进一步检查底层播放器的 playWhenReady/播放状态。
     */
    private synchronized boolean isCurrentPlaybackActive() {
        if (extPlay || mVideoView == null) return false;
        int state = mVideoView.getCurrentPlayState();
        // 当前实例已明确进入不可播放态（报错/空闲/准备中/播完/中止）：
        // 立即清掉历史位置证据并判为不活跃，不能用 2.5 秒兜底把真实故障当成仍在播放。
        // BaseVideoView 在非播放态下 getCurrentPosition() 返回 0，历史位置证据会误导兜底判断。
        if (state == xyz.doikki.videoplayer.player.VideoView.STATE_ERROR
                || state == xyz.doikki.videoplayer.player.VideoView.STATE_IDLE
                || state == xyz.doikki.videoplayer.player.VideoView.STATE_PREPARING
                || state == xyz.doikki.videoplayer.player.VideoView.STATE_PLAYBACK_COMPLETED
                || state == xyz.doikki.videoplayer.player.VideoView.STATE_START_ABORT) {
            lastObservedPlaybackPosition = -1;
            lastPlaybackProgressAtMs = 0;
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        long position = mVideoView.getCurrentPosition();
        // Exo 的 isPlaying() 在 STATE_BUFFERING + playWhenReady 时也可能返回 true，
        // 因此必须结合 VideoView 的 STATE_PLAYING，不能把持续缓冲误判成正常播放。
        if (state == xyz.doikki.videoplayer.player.VideoView.STATE_PLAYING && mVideoView.isPlaying()) {
            if (position >= 0) lastObservedPlaybackPosition = position;
            lastPlaybackProgressAtMs = now;
            return true;
        }
        // 某些设备/内核先实际推进播放位置，稍后才更新 STATE_PLAYING 回调。
        // 只在位置确实前进时才作短暂兜底；位置归零/回退立即清掉证据。
        if (position <= 0) {
            if (lastObservedPlaybackPosition > 0) lastPlaybackProgressAtMs = 0;
            lastObservedPlaybackPosition = position;
        } else if (lastObservedPlaybackPosition >= 0 && position > lastObservedPlaybackPosition + 250) {
            lastPlaybackProgressAtMs = now;
            lastObservedPlaybackPosition = position;
        } else {
            if (lastObservedPlaybackPosition >= 0 && position + 1000 < lastObservedPlaybackPosition) {
                lastPlaybackProgressAtMs = 0;
            }
            lastObservedPlaybackPosition = position;
        }
        return lastPlaybackProgressAtMs > 0 && now - lastPlaybackProgressAtMs <= 2500;
    }

    /** 旧错误/旧候选响应到达时，若当前实例已在播放，则终止自动失败链。 */
    private boolean stopAutomaticFailoverForActivePlayback() {
        // 黑屏耗尽强制换线时当前实例本就在播（有声无画），不能被这里吞掉
        if (blackScreenFailoverForced) return false;
        if (activeFailoverManual || !isCurrentPlaybackActive()) return false;
        if (isPictureConfirmed() && !firstFrameRecorded) {
            onFirstFrame();
        } else {
            cancelPendingFailoverRequest();
            hideTip();
        }
        return true;
    }

    private void onFirstFrame() {
        if (firstFrameRecorded || mVodInfo == null) return;
        firstFrameRecorded = true;
        mHandler.removeMessages(MSG_START_WATCHDOG);
        // 自动失败链必须在真实起播后结束；用户主动手动换源则保留这次明确请求。
        boolean keepManualFailover = activeFailoverManual;
        if (!keepManualFailover) {
            cancelPendingFailoverRequest();
            hideTip();
        }
        long cost = SystemClock.elapsedRealtime() - playRequestAt;
        SiteQualityStore.recordSuccess(sourceKey, cost);
        SiteQualityStore.recordSuccess(SiteQualityStore.lineKey(sourceKey, mVodInfo.playFlag), cost);
        armBlackScreenCheck();
        mHandler.removeMessages(MSG_STABLE_PLAY);
        mHandler.sendEmptyMessageDelayed(MSG_STABLE_PLAY, STABLE_PLAY_MS);
    }

    /** 武装黑屏周期检测：确认出画前每 2 秒查一次，暂停/隐藏时重排不消费 */
    private void armBlackScreenCheck() {
        blackCheckPlayingMs = 0;
        lastBlackCheckPosition = -1;
        lastBlackCheckAtMs = 0;
        mHandler.removeMessages(MSG_BLACK_SCREEN_CHECK);
        mHandler.sendEmptyMessageDelayed(MSG_BLACK_SCREEN_CHECK, BLACK_SCREEN_PERIOD_MS);
    }

    /**
     * 当前是否已确认出画：Exo 看真首帧渲染标记（无视频轨的纯音频视为已确认）；
     * IJK/系统看渲染开始证据（STATE_PLAYING，纯音频由内核合成该信号）。
     * 视频尺寸只是准备阶段的流元数据，有尺寸不等于出帧，绝不能冒充确认——
     * 否则有声黑屏会停检、记成功、取消看门狗，降级越往后越查不出来。
     * 无真首帧信号时判未确认，黑屏周期检测继续累计判定。
     */
    private boolean isPictureConfirmed() {
        if (mVideoView == null) return false;
        AbstractPlayer mp = mVideoView.getMediaPlayer();
        if (mp instanceof EXOmPlayer) {
            EXOmPlayer exo = (EXOmPlayer) mp;
            return !exo.hasVideoTrack() || exo.isVideoFrameRendered();
        }
        if (mp instanceof IjkmPlayer || mp instanceof AndroidMediaPlayer) {
            return renderingStartSeen;
        }
        // 其余内核（VLC 等）无渲染开始回调通道，保持原尺寸近似不变
        int[] size = mVideoView.getVideoSize();
        return size != null && size.length >= 2 && size[0] > 0 && size[1] > 0;
    }

    private PlaybackCompatProfile.Mode currentCompatMode() {
        int pl = mVodPlayerCfg != null
                ? mVodPlayerCfg.optInt("pl", PlaybackCompatProfile.PLAYER_EXO_HW)
                : PlaybackCompatProfile.PLAYER_EXO_HW;
        int pr = mVodPlayerCfg != null
                ? mVodPlayerCfg.optInt("pr", PlaybackCompatProfile.RENDER_SURFACE)
                : PlaybackCompatProfile.RENDER_SURFACE;
        int ext = mVodPlayerCfg != null
                ? mVodPlayerCfg.optInt("ext", PlaybackCompatProfile.EXT_MODE_DEFAULT)
                : PlaybackCompatProfile.EXT_MODE_DEFAULT;
        String ijk = mVodPlayerCfg != null ? mVodPlayerCfg.optString("ijk", null) : null;
        return new PlaybackCompatProfile.Mode(pl, pr, ext, ijk);
    }

    private void recordCurrentCompatMode() {
        if (mVodPlayerCfg == null) return;
        triedCompatModes.add(currentCompatMode().key());
    }

    private boolean isDashStream(String url) {
        if (url == null) return false;
        return url.startsWith("data:application/dash+xml;base64,") || url.contains(".mpd") || url.contains("type=mpd");
    }

    /** 解码/渲染/系统播放器异常时先尝试本地内核降级，不误判为片源损坏 */
    private boolean handlePlaybackCompatError() {
        if (mVideoView == null || mVodPlayerCfg == null || extPlay || currentPlayUrl == null) return false;
        AbstractPlayer mp = mVideoView.getMediaPlayer();
        if (mp instanceof EXOmPlayer) {
            EXOmPlayer exo = (EXOmPlayer) mp;
            if (!PlaybackCompatProfile.isCompatibilityError(exo.getLastErrorCode(), exo.getLastErrorMessage())) {
                return false;
            }
            // 纯音频错误且画面已出：降级视频模式解决不了音频问题，还会打断正常画面
            if (PlaybackCompatProfile.isAudioOnlyError(exo.getLastErrorCode())
                    && exo.isVideoFrameRendered()) {
                return false;
            }
            return tryCompatDowngrade("解码不兼容");
        }
        if (mp instanceof IjkmPlayer) {
            IjkmPlayer ijk = (IjkmPlayer) mp;
            // IO/超时是网络问题，交给换线/换源；其余（不支持/损坏/未知）先降级内核
            if (ijk.getLastErrorExtra() == -1004 || ijk.getLastErrorExtra() == -110) {
                return false;
            }
            return tryCompatDowngrade("IJK 播放失败");
        }
        if (mp instanceof AndroidMediaPlayer) {
            AndroidMediaPlayer sys = (AndroidMediaPlayer) mp;
            if (sys.getLastErrorExtra() == -1004 || sys.getLastErrorExtra() == -110) {
                return false;
            }
            return tryCompatDowngrade("系统播放器播放失败");
        }
        return false;
    }

    /**
     * 黑屏周期检测（覆盖 Exo/IJK/系统）：确认出画前每 2 秒查一次。
     * 只有「正在播放且播放位置在推进（音频在走）但画面未确认」才累计宽限，
     * 累计满 6 秒判定有声黑屏并降级；暂停/隐藏/缓冲时重排，不消费检测。
     */
    private void onBlackScreenCheck() {
        if (mVideoView == null || extPlay || currentPlayUrl == null || !isAdded()) return;
        int state = mVideoView.getCurrentPlayState();
        if (state == xyz.doikki.videoplayer.player.VideoView.STATE_ERROR
                || state == xyz.doikki.videoplayer.player.VideoView.STATE_IDLE
                || state == xyz.doikki.videoplayer.player.VideoView.STATE_PLAYBACK_COMPLETED) {
            return;
        }
        if (!isResumed() || isHidden()) {
            mHandler.sendEmptyMessageDelayed(MSG_BLACK_SCREEN_CHECK, 1000);
            return;
        }
        // 用户手动换源期间保留当前画面，不让旧流的黑屏检测抢占用户请求。
        if (activeFailoverManual) {
            mHandler.sendEmptyMessageDelayed(MSG_BLACK_SCREEN_CHECK, BLACK_SCREEN_PERIOD_MS);
            return;
        }
        if (isPictureConfirmed()) {
            // EXO 真首帧或 IJK/系统渲染开始已经确认出画时，应立即终止旧候选链。
            // 用户手动换源期间不取消其显式请求。
            if (isCurrentPlaybackActive() && !activeFailoverManual && !firstFrameRecorded) onFirstFrame();
            else if (isCurrentPlaybackActive() && !activeFailoverManual) {
                cancelPendingFailoverRequest();
                hideTip();
            }
            return; // 已出画，停止周期检测
        }
        long now = SystemClock.elapsedRealtime();
        long position = mVideoView.getCurrentPosition();
        if (mVideoView.isPlaying()) {
            if (lastBlackCheckPosition >= 0 && position > lastBlackCheckPosition
                    && lastBlackCheckAtMs > 0) {
                blackCheckPlayingMs += now - lastBlackCheckAtMs;
            }
            lastBlackCheckPosition = position;
            lastBlackCheckAtMs = now;
            if (blackCheckPlayingMs >= BLACK_SCREEN_CHECK_MS) {
                LOG.e("Black screen detected (playing, position advancing, no picture), downgrading player mode");
                mHandler.removeMessages(MSG_STABLE_PLAY);
                firstFrameRecorded = false;
                if (tryCompatDowngrade("画面黑屏")) {
                    return;
                }
                // 降级档位耗尽：不能停检死等有声黑屏，走换线/换源。
                // 跳过同地址重试（同看门狗耗尽）；强制标志绕过 autoRetry 的
                // 「仍在播放」吞错守卫——有声黑屏的位置本就在推进。
                LOG.e("Black screen downgrade exhausted, failing over to next line/source");
                autoRetryCount = 1;
                blackScreenFailoverForced = true;
                try {
                    errorWithRetry("画面黑屏", false);
                } finally {
                    blackScreenFailoverForced = false;
                }
                return;
            }
        } else {
            // 暂停/缓冲：不累计宽限，恢复后继续检测
            lastBlackCheckPosition = position;
            lastBlackCheckAtMs = now;
        }
        mHandler.sendEmptyMessageDelayed(MSG_BLACK_SCREEN_CHECK, BLACK_SCREEN_PERIOD_MS);
    }

    private boolean tryCompatDowngrade(String reason) {
        return tryCompatDowngrade(reason, true);
    }

    private boolean tryCompatDowngrade(String reason, boolean persistEligible) {
        if (mVodPlayerCfg == null || currentPlayUrl == null || extPlay || !isAdded()) return false;
        PlaybackCompatProfile.Mode cur = currentCompatMode();
        triedCompatModes.add(cur.key());
        boolean allowSystem = !isDashStream(currentPlayUrl);
        PlaybackCompatProfile.Mode next = PlaybackCompatProfile.nextFallback(cur, triedCompatModes, allowSystem);
        if (next == null) return false;
        try {
            mVodPlayerCfg.put("pl", next.playerType);
            mVodPlayerCfg.put("pr", next.renderType);
            mVodPlayerCfg.put("ext", next.extensionMode);
            if (next.ijkCodec != null) {
                mVodPlayerCfg.put("ijk", next.ijkCodec);
            } else {
                mVodPlayerCfg.remove("ijk");
            }
            triedCompatModes.add(next.key());
            compatDowngraded = true;
            downgradePersistEligible = persistEligible;
            downgradeAtMs = SystemClock.elapsedRealtime();
            downgradePosition = mVideoView != null ? mVideoView.getCurrentPosition() : 0;
            stablePersistTries = 0;
            mHandler.removeMessages(MSG_START_WATCHDOG);
            mHandler.removeMessages(MSG_BLACK_SCREEN_CHECK);
            mHandler.removeMessages(MSG_STABLE_PLAY);
            firstFrameRecorded = false;
            renderingStartSeen = false;
            if (mController != null) {
                mController.updatePlayerCfgView();
            }
            showSwitchToast(reason + "，自动切换为「" + next.displayLabel() + "」");
            if (next.playerType == PlaybackCompatProfile.PLAYER_SYSTEM
                    && !currentPlayUrl.contains("://127.0.0.1/")) {
                playUrl(currentPlayUrl, currentPlayHeaders);
            } else {
                startPlayUrl(currentPlayUrl, currentPlayHeaders);
            }
            return true;
        } catch (Throwable th) {
            LOG.e("tryCompatDowngrade failed: " + th.getMessage());
            return false;
        }
    }

    /**
     * 降级模式写全局默认的门槛：确认出画、播放位置持续推进、稳定播放满 30 秒。
     * 条件未满时每 10 秒复查（暂停期间不计数），最多复查 6 次；
     * 始终不满足则放弃持久化，只保留当前会话的降级，避免特殊片源污染整机默认。
     */
    private void onStablePlayReached() {
        if (!compatDowngraded || mVodPlayerCfg == null) return;
        if (!downgradePersistEligible) {
            // 起播超时触发的降级：稳定播放只证明网络恢复了，不能把这一档写成本机默认污染整机
            compatDowngraded = false;
            return;
        }
        boolean playing = mVideoView != null && mVideoView.isPlaying();
        long now = SystemClock.elapsedRealtime();
        long position = mVideoView != null ? mVideoView.getCurrentPosition() : 0;
        boolean stableEnough = isPictureConfirmed()
                && downgradeAtMs > 0 && now - downgradeAtMs >= STABLE_PERSIST_MS
                && position > downgradePosition + 10_000;
        if (!stableEnough) {
            if (playing) stablePersistTries++;
            if (stablePersistTries <= 6) {
                mHandler.removeMessages(MSG_STABLE_PLAY);
                mHandler.sendEmptyMessageDelayed(MSG_STABLE_PLAY, STABLE_PLAY_MS);
            } else {
                compatDowngraded = false;
            }
            return;
        }
        PlaybackCompatProfile.Mode mode = currentCompatMode();
        int pl = PlayerHelper.availablePlayerType(mode.playerType);
        int pr = PlaybackCompatProfile.normalizeRenderType(mode.renderType);
        if (PlaybackCompatProfile.isBuiltInPlayer(pl)) {
            Hawk.put(HawkConfig.PLAY_TYPE, pl);
            Hawk.put(HawkConfig.PLAY_RENDER, pr);
            compatDowngraded = false;
            if (mVodInfo != null) {
                mVodInfo.playerCfg = mVodPlayerCfg.toString();
            }
            showSwitchToast("已将「" + PlaybackCompatProfile.label(mode) + "」设为本机默认播放模式");
        }
    }

    private void recordFailure() {
        SiteQualityStore.recordFailure(sourceKey);
        if (mVodInfo != null) {
            if (mVodInfo.name != null) {
                SiteQualityStore.setBack(mVodInfo.name, sourceKey);
            }
            if (mVodInfo.playFlag != null) {
                SiteQualityStore.recordFailure(SiteQualityStore.lineKey(sourceKey, mVodInfo.playFlag));
            }
        }
    }

    private void onStartWatchdog() {
        // N1：tryNextLine() 第一行直接取 mVodInfo.seriesFlags，小窗 8 秒看门狗走到换线时会撞上 NPE
        if (mVodInfo == null) return;
        if (mVideoView == null || extPlay) return;
        // 用户手动换源请求在途时，看门狗不能换线/重播把该请求清掉；按原节奏重排，等候选链自己结束。
        // 候选链最长 12 秒（SITE_DETAIL_TIMEOUT_MS），因此这里重排次数天然有界，不占用暂停/隐藏的预算。
        if (activeFailoverManual) {
            mHandler.sendEmptyMessageDelayed(MSG_START_WATCHDOG, 1000);
            return;
        }
        if (firstFrameRecorded) return;
        if (isCurrentPlaybackActive()) {
            stopAutomaticFailoverForActivePlayback();
            return;
        }
        if (!isResumed() || isHidden()) {
            // 暂停/隐藏时不消费看门狗：恢复后继续盯起播（上限防无限重排）
            if (watchdogRequeues++ < 180) {
                mHandler.sendEmptyMessageDelayed(MSG_START_WATCHDOG, 1000);
            }
            return;
        }
        int state = mVideoView.getCurrentPlayState();
        if (state != xyz.doikki.videoplayer.player.VideoView.STATE_PREPARING
                && state != xyz.doikki.videoplayer.player.VideoView.STATE_PREPARED
                && state != xyz.doikki.videoplayer.player.VideoView.STATE_BUFFERING) {
            // 已进播放/暂停态但还没确认首帧：转入黑屏周期检测，不直接放行
            if (!isPictureConfirmed()) {
                armBlackScreenCheck();
            }
            return;
        }
        if (!isStandalone()) {
            // 详情页小窗：没有换站链（硬加会改结构），只做「当前站内换一条线路」。
            // 换不到线路（例如只有一条）就保持原样继续缓冲，行为与改动前一致。
            if (tryNextLine()) {
                LOG.i("小窗起播超时，已站内换线");
            } else {
                LOG.i("小窗起播超时，当前站已无可换线路");
            }
            return;
        }
        if (startWatchdogTimeouts == 0) {
            // 8 秒未就绪先按网络慢处理：同内核再宽限一轮，避免慢源被误判成内核不兼容逐档降级
            startWatchdogTimeouts = 1;
            LOG.i("起播超时，先同内核宽限一轮再判定");
            mHandler.sendEmptyMessageDelayed(MSG_START_WATCHDOG, START_WATCHDOG_MS);
            return;
        }
        if (tryCompatDowngrade("起播超时", false)) {
            return;
        }
        // 所有本地兼容档位均已试过：跳过同地址重试，直接进入换线/换源
        autoRetryCount = 1;
        errorWithRetry("起播超时", false);
    }

    private static List<String> episodeNames(List<VodInfo.VodSeries> list) {
        List<String> names = new ArrayList<>();
        if (list != null) {
            for (VodInfo.VodSeries s : list) names.add(s.name);
        }
        return names;
    }

    /** 与详情页 refreshList 的分组规则一致 */
    private static int groupCountFor(int size) {
        return size > 2500 ? 300 : size > 1500 ? 200 : size > 1000 ? 150 : size > 500 ? 100 : size > 300 ? 50 : size > 100 ? 30 : 20;
    }

    private static void setEpisode(VodInfo info, int index, int size) {
        info.playGroupCount = groupCountFor(size);
        info.playGroup = index / info.playGroupCount;
        info.playIndex = index % info.playGroupCount;
    }

    private boolean tryNextLine() {
        if (mVodInfo.seriesFlags == null || mVodInfo.seriesMap == null) return false;
        List<VodInfo.VodSeries> cur = mVodInfo.seriesMap.get(mVodInfo.playFlag);
        int curIdx = mVodInfo.getplayIndex();
        if (cur == null || curIdx < 0 || curIdx >= cur.size()) return false;
        String curName = cur.get(curIdx).name;
        triedFlags.add(mVodInfo.playFlag);
        for (VodInfo.VodSeriesFlag flag : mVodInfo.seriesFlags) {
            if (triedFlags.contains(flag.name)) continue;
            triedFlags.add(flag.name);
            List<VodInfo.VodSeries> list = mVodInfo.seriesMap.get(flag.name);
            int idx = SourceRanker.alignEpisode(episodeNames(list), curName, curIdx, cur.size());
            if (idx < 0) continue;
            mVodInfo.playFlag = flag.name;
            setEpisode(mVodInfo, idx, list.size());
            failoverEpisode = mVodInfo.getplayIndex();
            playSwitched = true;
            showSwitchToast("已切换到线路「" + flag.name + "」");
            play(false);
            return true;
        }
        return false;
    }

    /** 用户在播控栏点击「播错了」：将当前作品的错配记录写入本机排除库（不惩罚该站全局熔断）并立即切下一候选站 */
    private void onReportWrongSourceAndSwitch() {
        if (mVodInfo == null || !isAdded()) return;
        if (sourceKey != null && mVodInfo.id != null) {
            com.github.tvbox.osc.util.WorkExclusionStore.excludeForWork(mVodInfo.name, sourceKey, mVodInfo.id);
        }
        if (mController != null) {
            mController.setSwitchSourceVisible(!siteCandidates.isEmpty());
        }
        if (tryNextSite(true)) {
            showSwitchToast("已标记本片错配，正在切换其他源");
        } else {
            showSwitchToast("已标记本片错配，暂无更多候选源，请返回重新搜索");
        }
    }

    private boolean tryNextSite() {
        return tryNextSite(false);
    }

    private boolean tryNextSite(boolean manual) {
        if (!manual && stopAutomaticFailoverForActivePlayback()) return false;
        while (!siteCandidates.isEmpty()) {
            PlaybackCandidates.Candidate c = siteCandidates.remove(0);
            if (mController != null) {
                mController.setSwitchSourceVisible(!siteCandidates.isEmpty());
            }
            SourceBean bean = ApiConfig.get().getSource(c.sourceKey);
            if (bean == null || c.sourceKey.equals(sourceKey)) continue;
            if (mVodInfo != null && com.github.tvbox.osc.util.WorkExclusionStore.isExcluded(mVodInfo.name, c.sourceKey, c.id)) {
                continue;
            }
            failoverCandidate = c;
            int requestSerial = ++failoverRequestSerial;
            activeFailoverSerial = requestSerial;
            activeFailoverManual = manual;
            setFailoverTip(requestSerial, "正在尝试「" + bean.getName() + "」", true, false, manual);
            mHandler.removeMessages(MSG_SITE_TIMEOUT);
            Message timeout = mHandler.obtainMessage(MSG_SITE_TIMEOUT, requestSerial, 0);
            mHandler.sendMessageDelayed(timeout, SITE_DETAIL_TIMEOUT_MS);
            sourceViewModel.getDetail(c.sourceKey, c.id, requestSerial);
            return true;
        }
        if (mController != null) {
            mController.setSwitchSourceVisible(false);
        }
        return false;
    }

    /** 候选站点的详情返回（或超时）。不能播就继续下一个，全部用完时提示返回换源 */
    private void onFailoverSiteResult(AbsXml absXml, boolean timeout, int requestSerial) {
        // LiveData 会转发最后一次结果；必须同时匹配候选请求代际，不能只凭 sourceKey 判断。
        if (requestSerial <= 0 || requestSerial != activeFailoverSerial) return;
        boolean manual = activeFailoverManual;
        // 自动候选详情可能晚于当前播放器起播返回；真实播放中的实例优先。
        // 手动换源则保留用户明确发起的请求，即使旧画面仍在播放。
        if (!manual && stopAutomaticFailoverForActivePlayback()) return;
        PlaybackCandidates.Candidate c = failoverCandidate;
        if (c == null || !isAdded()) {
            // 不能留下悬挂的 activeFailoverSerial（超时消息已被消费且不再重排）。
            cancelPendingFailoverRequest();
            return;
        }
        Movie.Video video = absXml == null || absXml.movie == null || absXml.movie.videoList == null
                || absXml.movie.videoList.isEmpty() ? null : absXml.movie.videoList.get(0);
        if (video != null && video.sourceKey != null && !video.sourceKey.equals(c.sourceKey)) {
            // 站点回传的 sourceKey 与当前候选不一致：按失败处理并继续下一个候选，
            // 不能直接 return 让这次候选白等 12 秒超时。
            video = null;
        }
        mHandler.removeMessages(MSG_SITE_TIMEOUT);
        activeFailoverSerial = -1;
        activeFailoverManual = false;
        failoverCandidate = null;
        if (!timeout && video != null && switchToSite(c, video)) return;
        SiteQualityStore.recordFailure(c.sourceKey);
        if (!tryNextSite(manual)) showFailoverExhausted(manual);
    }

    /** 使当前在途候选详情及其 timeout 失效，但保留剩余候选供用户手动换源。 */
    private void cancelPendingFailoverRequest() {
        if (mHandler != null) mHandler.removeMessages(MSG_SITE_TIMEOUT);
        activeFailoverSerial = -1;
        activeFailoverManual = false;
        failoverCandidate = null;
    }

    private boolean switchToSite(PlaybackCandidates.Candidate c, Movie.Video video) {
        List<VodInfo.VodSeries> cur = mVodInfo.seriesMap == null ? null : mVodInfo.seriesMap.get(mVodInfo.playFlag);
        int curIdx = mVodInfo.getplayIndex();
        if (cur == null || curIdx < 0 || curIdx >= cur.size()) return false;
        String curName = cur.get(curIdx).name;
        video.id = c.id;
        VodInfo info = new VodInfo();
        info.setVideo(video);
        info.sourceKey = c.sourceKey;
        if (info.seriesMap == null || info.seriesMap.isEmpty()) return false;
        LineOrder.apply(info, c.sourceKey);
        List<String> curNames = episodeNames(cur);
        for (VodInfo.VodSeriesFlag flag : info.seriesFlags) {
            List<VodInfo.VodSeries> list = info.seriesMap.get(flag.name);
            int idx = com.github.tvbox.osc.util.EpisodeMatcher.alignEpisode(
                    mVodInfo.name, curNames, info.name, episodeNames(list), curName, curIdx, cur.size());
            if (idx < 0) continue;
            info.playFlag = flag.name;
            setEpisode(info, idx, list.size());
            info.playerCfg = "";
            // 旧站点的历史记录换成新站点的，避免历史里出现两条同名影片
            RoomDataManger.deleteVodRecord(mVodInfo.sourceKey, mVodInfo);
            mVodInfo = info;
            sourceKey = c.sourceKey;
            sourceBean = ApiConfig.get().getSource(sourceKey);
            initPlayerCfg();
            triedFlags.clear();
            failoverEpisode = mVodInfo.getplayIndex();
            playSwitched = true;
            showSwitchToast("已切换到「" + (sourceBean == null ? c.name : sourceBean.getName()) + "」");
            play(false);
            return true;
        }
        return false;
    }

    private void showFailoverExhausted(boolean manual) {
        // 暂停但画面仍在也属于「保留画面」：播放位置不再推进，不能只凭 isCurrentPlaybackActive() 判死。
        boolean pausedWithPicture = mVideoView != null
                && mVideoView.getCurrentPlayState() == xyz.doikki.videoplayer.player.VideoView.STATE_PAUSED
                && isPictureConfirmed();
        boolean alive = isCurrentPlaybackActive() || pausedWithPicture;
        // 手动换源全部失败时，保留原画面并给轻提示，不盖“所有线路失败”遮罩；
        // 但若当前画面其实已经不在播，不能再用“保留当前画面”误导用户。
        if (manual) {
            cancelPendingFailoverRequest();
            hideTip();
            if (alive) {
                showSwitchToast("其他候选源暂时无法播放，保留当前画面");
            } else {
                setTip("候选源暂时无法播放，请重试或返回换源", false, true);
            }
            return;
        }
        // 当前会话已确认出过画：保留画面，绝不显示失败遮罩（出画后不会再有其他摘除路径）。
        if (firstFrameRecorded || alive) {
            cancelPendingFailoverRequest();
            hideTip();
            return;
        }
        // 使用底层播放器是否仍在运行判断，不仅依赖 Controller 的 STATE_PLAYING 回调。
        if (stopAutomaticFailoverForActivePlayback()) return;
        if (!isAdded()) return;
        final int session = playbackSessionSerial;
        final int tip = tipSerial;
        final Activity activity = getActivity();
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            if (session != playbackSessionSerial || tip != tipSerial) return;
            // UI 队列等待期间可能已经起播，再检查一次，防止迟到的失败遮罩覆盖视频。
            if (firstFrameRecorded) {
                cancelPendingFailoverRequest();
                hideTip();
                return;
            }
            if (stopAutomaticFailoverForActivePlayback()) return;
            applyTipOnUiThread("线路和候选站点都无法播放，请返回详情页点「换源」", false, true);
        });
    }

    private void showSwitchToast(String text) {
        if (!isAdded()) return;
        requireActivity().runOnUiThread(() -> Toast.makeText(mContext, text, Toast.LENGTH_SHORT).show());
    }

    /** 换过线路或站点后，历史由播放页直接写，详情页回到前台时按新站点重新加载 */
    private void savePlaySwitched() {
        try {
            mVodInfo.playNote = mVodInfo.seriesMap.get(mVodInfo.playFlag).get(mVodInfo.getplayIndex()).name;
        } catch (Throwable th) {
            mVodInfo.playNote = "";
        }
        RoomDataManger.insertVodRecord(sourceKey, mVodInfo);
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_HISTORY_REFRESH));
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_PLAY_SWITCHED,
                new RefreshEvent.PlaySwitch(sourceKey, mVodInfo.id)));
    }

    void autoRetryFromLoadFoundVideoUrls() {
        String videoUrl = loadFoundVideoUrls.poll();
        if (videoUrl == null) return;
        HashMap<String, String> header = loadFoundVideoUrlsHeader.get(videoUrl);
        playUrl(videoUrl, header);
    }

    void initParseLoadFound() {
        loadFoundCount.set(0);
        // 并发集合只清空不重建，避免 IO 线程正往旧引用里写时引用被换掉
        loadFoundVideoUrls.clear();
        loadFoundVideoUrlsHeader.clear();
    }
    public void setPlayTitle(boolean show)
    {
        if(show){
            String playTitleInfo= "";
            if(mVodInfo!=null){
                // 集数数据无效时只显示片名，不崩溃
                String epName = "";
                if (mVodInfo.seriesMap != null) {
                    List<VodInfo.VodSeries> cur = mVodInfo.seriesMap.get(mVodInfo.playFlag);
                    int curIdx = mVodInfo.playIndex;
                    if (cur != null && curIdx >= 0 && curIdx < cur.size() && cur.get(curIdx) != null) {
                        epName = cur.get(curIdx).name;
                    }
                }
                playTitleInfo = mVodInfo.name + " " + epName;
            }
            mController.setTitle(playTitleInfo);
        }else {
            mController.setTitle("");
        }
    }
    public void play(boolean reset) {
    	if (mVodInfo == null) return;
        // 用户换集、重播或新起播开始后，旧候选的 timeout/详情响应不再有权更新当前 UI。
        cancelPendingFailoverRequest();
        // 与 tryNextLine 同款三重守卫：脏数据（换线/换站后分组不存在、详情刷新替换了 seriesMap）直接崩溃
        if (mVodInfo.seriesMap == null) {
            errorWithRetry("集数数据异常", false);
            return;
        }
        List<VodInfo.VodSeries> cur = mVodInfo.seriesMap.get(mVodInfo.playFlag);
        int curIdx = mVodInfo.getplayIndex();
        if (cur == null || curIdx < 0 || curIdx >= cur.size()) {
            errorWithRetry("集数数据异常", false);
            return;
        }
        VodInfo.VodSeries vs = cur.get(curIdx);
        playbackSessionSerial++;
        final int session = playbackSessionSerial;
        // 切集状态残留统一在入口重置；同集重试/换线/换源不重置重试与降级预算，
        // 否则 autoRetry 计数被清零会无限重试、兼容降级会循环试档。
        String identity = workEpisodeIdentity(vs, cur.size());
        boolean episodeChanged = !identity.equals(lastPlayIdentity);
        lastPlayIdentity = identity;
        resetPlayAttemptState(episodeChanged);
        lastObservedPlaybackPosition = -1;
        lastPlaybackProgressAtMs = 0;
        playRequestAt = SystemClock.elapsedRealtime();
        firstFrameRecorded = false;
        mHandler.removeMessages(MSG_START_WATCHDOG);
        mHandler.removeMessages(MSG_BLACK_SCREEN_CHECK);
        mHandler.removeMessages(MSG_STABLE_PLAY);
        if (playSwitched) {
            savePlaySwitched();
        } else {
            EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH, mVodInfo.getplayIndex()));
        }
        EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_REFRESH_NOTIFY, mVodInfo.name + "&&" + vs.name));
        String playTitleInfo = mVodInfo.name + " : " + vs.name;
        setTip("正在获取播放信息", true, false);
        mController.setTitle(playTitleInfo);
        RemoteServer.vodName = mVodInfo.name;
        RemoteServer.artist = vs.name;

        stopParse();
        initParseLoadFound();
        if (mVideoView != null) mVideoView.release();
        // 进度/字幕键改作品+集维度：换线/换源后仍能续播、保留外挂字幕；
        // 旧键（sourceKey+id+playFlag+index）首次命中时迁移过来，不丢存量进度。
        String oldSubtitleCacheKey = mVodInfo.sourceKey + "-" + mVodInfo.id + "-" + mVodInfo.playFlag + "-" + mVodInfo.getplayIndex() + "-" + vs.name + "-subt";
        String oldProgressKey = mVodInfo.sourceKey + mVodInfo.id + mVodInfo.playFlag + mVodInfo.getplayIndex();
        subtitleCacheKey = "work-subtitle|" + identity;
        progressKey = "work-progress|" + identity;
        //重新播放清除现有进度（新旧键一并清，防止迁移把旧进度又带回来）
        if (reset) {
            CacheManager.delete(MD5.string2MD5(progressKey), 0);
            CacheManager.delete(MD5.string2MD5(progressKey + "#dur"), 0);
            CacheManager.delete(MD5.string2MD5(oldProgressKey), 0);
            CacheManager.delete(MD5.string2MD5(subtitleCacheKey), "");
            CacheManager.delete(MD5.string2MD5(oldSubtitleCacheKey), "");
        } else {
            migrateCachedProgress(oldProgressKey, progressKey);
            migrateCachedSubtitle(oldSubtitleCacheKey, subtitleCacheKey);
        }
        if (vs.url.startsWith("tvbox-drive://")) {
            progressKey = vs.url.replace("tvbox-drive://", "");
            if (reset) {
                CacheManager.delete(MD5.string2MD5(progressKey), 0);
                CacheManager.delete(MD5.string2MD5(progressKey + "#dur"), 0);
            } else {
                migrateCachedProgress("work-progress|" + identity, progressKey);
            }
            // takagen99: Quick Fix for Media Options in Drive playback
            initPlayerDrive();
            mController.showParse(false);
            HashMap<String, String> headers = null;
            if (mVodInfo.playerCfg != null && mVodInfo.playerCfg.length() > 0) {
                JsonObject playerConfig = JsonParser.parseString(mVodInfo.playerCfg).getAsJsonObject();
                if (playerConfig.has("headers")) {
                    headers = new HashMap<>();
                    for (JsonElement headerEl : playerConfig.getAsJsonArray("headers")) {
                        JsonObject headerJson = headerEl.getAsJsonObject();
                        headers.put(headerJson.get("name").getAsString(), headerJson.get("value").getAsString());
                    }
                }
            }
            playUrl(vs.url.replace("tvbox-drive://", ""), headers);
            return;
        }
        if(Jianpian.isJpUrl(vs.url)){//荐片地址特殊判断
            String jp_url= vs.url;
            mController.showParse(false);
            if(vs.url.startsWith("tvbox-xg:")){
                playUrl(Jianpian.JPUrlDec(jp_url.substring(9)), null);
            }else {
                playUrl(Jianpian.JPUrlDec(jp_url), null);
            }
            return;
        }
        if (Thunder.play(vs.url, new Thunder.ThunderCallback() {
            @Override
            public void status(int code, String info) {
                if (isStaleSession(session)) return;
                if (code < 0) {
                    setTip(info, false, true);
                } else {
                    setTip(info, true, false);
                }
            }

            @Override
            public void list(Map<Integer, String> urlMap) {
            }

            @Override
            public void play(String url) {
                if (isStaleSession(session)) return;
                playUrl(url, null);
            }
        })) {
            mController.showParse(false);
            return;
        }
        sourceViewModel.getPlay(sourceKey, mVodInfo.playFlag, progressKey, vs.url, subtitleCacheKey, session);
    }

    private String playSubtitle;
    private String subtitleCacheKey;
    private String progressKey;
    /** 上一回起播的作品+集身份；变化才全量重置切集残留状态 */
    private String lastPlayIdentity;
    /** 当前嗅探 WebView 所属会话；旧页面迟到的拦截回调据此丢弃 */
    private volatile int activeSniffSerial = -1;

    private boolean isStaleSession(int session) {
        return session != playbackSessionSerial;
    }

    /** 每次起播尝试的统一重置清单（切集残留修复） */
    private void resetPlayAttemptState(boolean episodeChanged) {
        // extPlay 残留会让新尝试的看门狗/黑屏检测/错误处理全部被短路
        extPlay = false;
        videoDuration = -1;
        // 分段列表是上一条线路的产物，留着会劫持下一集/上一集导航
        videoSegmentationURL.clear();
        if (episodeChanged) {
            autoRetryCount = 0;
            triedCompatModes.clear();
            compatDowngraded = false;
            downgradeAtMs = 0;
            downgradePosition = 0;
            stablePersistTries = 0;
            playSubtitle = null;
            videoURL = null;
            currentPlayUrl = null;
            currentPlayHeaders = null;
            clearSubtitleView();
        }
    }

    private static String normalizeWorkName(String name) {
        if (name == null) return "";
        return name.toLowerCase().replaceAll("[\\s\\p{Punct}，。！？、；：·・…—「」『』【】《》〈〉]+", "");
    }

    /** 集维度键：优先集号（跨线路命名差异大），单集作品统一 single（HD/正片等别名不分键） */
    private static String episodeKey(String epName, int index, int total) {
        if (epName != null) {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("第\\s*(\\d+)\\s*[集话期]").matcher(epName);
            if (!m.find()) {
                m = java.util.regex.Pattern.compile("[Ee](\\d+)").matcher(epName);
            }
            // 裸数字只在多集时当集号：单集的 HD1080/2024 之类不是集号
            if (!m.find() && total > 1) {
                m = java.util.regex.Pattern.compile("(\\d+)").matcher(epName);
            }
            if (m.find()) {
                try {
                    return "ep" + Integer.parseInt(m.group(1));
                } catch (NumberFormatException ignore) {
                }
            }
            if (total <= 1) return "single";
            String normalized = normalizeWorkName(epName);
            if (!normalized.isEmpty()) return "epn-" + normalized;
        }
        return total <= 1 ? "single" : "epi-" + index;
    }

    /** 作品+集身份（不含 sourceKey/playFlag）：换线换源进度与字幕不丢 */
    private String workEpisodeIdentity(VodInfo.VodSeries vs, int total) {
        String name = normalizeWorkName(mVodInfo.name);
        if (name.isEmpty()) {
            // 无片名时退回源内身份，避免不同作品互相串进度
            name = String.valueOf(mVodInfo.sourceKey) + "-" + String.valueOf(mVodInfo.id);
        }
        // 不带年份：各源年份元数据常不一致（0 与实际年份），带上反而换源丢续播；
        // 代价是同名翻拍作品共用进度键，可接受。
        return name + "|"
                + episodeKey(vs == null ? null : vs.name, mVodInfo.getplayIndex(), total);
    }

    private static void migrateCachedProgress(String oldKey, String newKey) {
        if (oldKey == null || newKey == null || oldKey.equals(newKey)) return;
        Object current = CacheManager.getCache(MD5.string2MD5(newKey));
        if (current instanceof Number && ((Number) current).longValue() > 0) return;
        Object old = CacheManager.getCache(MD5.string2MD5(oldKey));
        if (old instanceof Number && ((Number) old).longValue() > 0) {
            CacheManager.save(MD5.string2MD5(newKey), ((Number) old).longValue());
            Object oldDur = CacheManager.getCache(MD5.string2MD5(oldKey + "#dur"));
            if (oldDur instanceof Number) {
                CacheManager.save(MD5.string2MD5(newKey + "#dur"), ((Number) oldDur).longValue());
            }
        }
    }

    private static void migrateCachedSubtitle(String oldKey, String newKey) {
        if (oldKey == null || newKey == null || oldKey.equals(newKey)) return;
        Object current = CacheManager.getCache(MD5.string2MD5(newKey));
        if (current instanceof String && !((String) current).isEmpty()) return;
        Object old = CacheManager.getCache(MD5.string2MD5(oldKey));
        if (old instanceof String && !((String) old).isEmpty()) {
            CacheManager.save(MD5.string2MD5(newKey), (String) old);
        }
    }
    private String parseFlag;
    private String webUrl;
    private String webUserAgent;
    private Map<String, String> webHeaderMap;

    private void initParse(String flag, boolean useParse, String playUrl, final String url) {
        parseFlag = flag;
        webUrl = url;
        ParseBean parseBean = null;
        mController.showParse(useParse);
        if (useParse) {
            parseBean = ApiConfig.get().getDefaultParse();
        } else {
            if (playUrl.startsWith("json:")) {
                parseBean = new ParseBean();
                parseBean.setType(1);
                parseBean.setUrl(playUrl.substring(5));
            } else if (playUrl.startsWith("parse:")) {
                String parseRedirect = playUrl.substring(6);
                for (ParseBean pb : ApiConfig.get().getParseBeanList()) {
                    if (pb.getName().equals(parseRedirect)) {
                        parseBean = pb;
                        break;
                    }
                }
            }
            if (parseBean == null) {
                parseBean = new ParseBean();
                parseBean.setType(0);
                parseBean.setUrl(playUrl);
            }
        }
        doParse(parseBean);
    }

    JSONObject jsonParse(String input, String json) throws JSONException {
        JSONObject jsonPlayData = new JSONObject(json);
        //小窗版解析方法改到这了  之前那个位置data解析无效
        String url;
        if (jsonPlayData.has("data")) {
            url = jsonPlayData.getJSONObject("data").getString("url");
        } else {
            url = jsonPlayData.getString("url");
        }
        if (url.startsWith("//")) {
            url = "http:" + url;
        }
        if (!url.startsWith("http")) {
            return null;
        }
        JSONObject headers = new JSONObject();
        String ua = jsonPlayData.optString("user-agent", "");
        if (ua.trim().length() > 0) {
            headers.put("User-Agent", " " + ua);
        }
        String referer = jsonPlayData.optString("referer", "");
        if (referer.trim().length() > 0) {
            headers.put("Referer", " " + referer);
        }
        JSONObject taskResult = new JSONObject();
        taskResult.put("header", headers);
        taskResult.put("url", url);
        return taskResult;
    }

    void stopParse() {
        mHandler.removeMessages(100);
        stopLoadWebView(false);
        OkGo.getInstance().cancelTag("json_jx");
        if (parseThreadPool != null) {
            try {
                // shutdown 不中断正在跑的解析任务：用 shutdownNow 发中断，
                // 迟到结果另有会话号校验兜底
                parseThreadPool.shutdownNow();
                parseThreadPool = null;
            } catch (Throwable th) {
                th.printStackTrace();
            }
        }
    }

    ExecutorService parseThreadPool;

    private void doParse(ParseBean pb) {
        // 每次解析都是新会话：旧解析（线程池 shutdown 不中断、OkGo 迟到回调）
        // 的结果一律作废，不能覆盖用户新选的解析或已切换的集。
        final int session = ++playbackSessionSerial;
        // 旧尝试的看门狗/黑屏检测不得在解析期间触发降级/换线抢占新解析
        mHandler.removeMessages(MSG_START_WATCHDOG);
        mHandler.removeMessages(MSG_BLACK_SCREEN_CHECK);
        mHandler.removeMessages(MSG_STABLE_PLAY);
        stopParse();
        initParseLoadFound();
        if (pb.getType() == 4) {
            parseMix(pb,true,session);
        }else if (pb.getType() == 0) {
            setTip("正在嗅探播放地址", true, false);
            mHandler.removeMessages(100);
            mHandler.sendMessageDelayed(mHandler.obtainMessage(100, session, 0), SNIFF_TIMEOUT_MS);
            if(pb.getExt()!=null){
                // 解析ext
                try {
                    HashMap<String, String> reqHeaders = new HashMap<>();
                    JSONObject jsonObject = new JSONObject(pb.getExt());
                    if (jsonObject.has("header")) {
                        JSONObject headerJson = jsonObject.optJSONObject("header");
                        Iterator<String> keys = headerJson.keys();
                        while (keys.hasNext()) {
                            String key = keys.next();
                            if (key.equalsIgnoreCase("user-agent")) {
                                webUserAgent = headerJson.getString(key).trim();
                            } else {
                                reqHeaders.put(key, headerJson.optString(key, ""));
                            }
                        }
                        if (reqHeaders.size() > 0) webHeaderMap = reqHeaders;
                    }
                } catch (Throwable e) {
                    e.printStackTrace();
                }
            }
            loadWebView(pb.getUrl() + webUrl, session);

        } else if (pb.getType() == 1) { // json 解析
            setTip("正在解析播放地址", true, false);
            // 解析ext
            HttpHeaders reqHeaders = new HttpHeaders();
            try {
                JSONObject jsonObject = new JSONObject(pb.getExt());
                if (jsonObject.has("header")) {
                    JSONObject headerJson = jsonObject.optJSONObject("header");
                    Iterator<String> keys = headerJson.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        reqHeaders.put(key, headerJson.optString(key, ""));
                    }
                }
            } catch (Throwable e) {
                e.printStackTrace();
            }
            OkGo.<String>get(pb.getUrl() + encodeUrl(webUrl))
                    .tag("json_jx")
                    .headers(reqHeaders)
                    .execute(new AbsCallback<String>() {
                        @Override
                        public String convertResponse(okhttp3.Response response) throws Throwable {
                            if (response.body() != null) {
                                return response.body().string();
                            } else {
                                throw new IllegalStateException("网络请求错误");
                            }
                        }

                        @Override
                        public void onSuccess(Response<String> response) {
                            if (isStaleSession(session)) return;
                            String json = response.body();
                            try {
                                JSONObject rs = jsonParse(webUrl, json);
                                HashMap<String, String> headers = null;
                                if (rs.has("header")) {
                                    try {
                                        JSONObject hds = rs.getJSONObject("header");
                                        Iterator<String> keys = hds.keys();
                                        while (keys.hasNext()) {
                                            String key = keys.next();
                                            if (headers == null) {
                                                headers = new HashMap<>();
                                            }
                                            headers.put(key, hds.getString(key));
                                        }
                                    } catch (Throwable th) {

                                    }
                                }
                                playUrl(rs.getString("url"), headers);
                            } catch (Throwable e) {
                                e.printStackTrace();
                                errorWithRetry("解析错误", false);
//                                setTip("解析错误", false, true);
                            }
                        }

                        @Override
                        public void onError(Response<String> response) {
                            super.onError(response);
                            if (isStaleSession(session)) return;
                            errorWithRetry("解析错误", false);
//                            setTip("解析错误", false, true);
                        }
                    });
        } else if (pb.getType() == 2) { // json 扩展
            setTip("正在解析播放地址", true, false);
            parseThreadPool = Executors.newSingleThreadExecutor();
            LinkedHashMap<String, String> jxs = new LinkedHashMap<>();
            for (ParseBean p : ApiConfig.get().getParseBeanList()) {
                if (p.getType() == 1) {
                    jxs.put(p.getName(), p.mixUrl());
                }
            }
            parseThreadPool.execute(new Runnable() {
                @Override
                public void run() {
                    JSONObject rs = ApiConfig.get().jsonExt(pb.getUrl(), jxs, webUrl);
                    if (isStaleSession(session)) return;
                    if (rs == null || !rs.has("url") || rs.optString("url").isEmpty()) {
//                        errorWithRetry("解析错误", false);
                        setTip("解析错误", false, true);
                    } else {
                        HashMap<String, String> headers = null;
                        if (rs.has("header")) {
                            try {
                                JSONObject hds = rs.getJSONObject("header");
                                Iterator<String> keys = hds.keys();
                                while (keys.hasNext()) {
                                    String key = keys.next();
                                    if (headers == null) {
                                        headers = new HashMap<>();
                                    }
                                    headers.put(key, hds.getString(key));
                                }
                            } catch (Throwable th) {

                            }
                        }
                        if (rs.has("jxFrom")) {
                            if (!isAdded()) return;
                            requireActivity().runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    Toast.makeText(mContext, "解析来自:" + rs.optString("jxFrom"), Toast.LENGTH_SHORT).show();
                                }
                            });
                        }
                        boolean parseWV = rs.optInt("parse", 0) == 1;
                        if (parseWV) {
                            String wvUrl = DefaultConfig.checkReplaceProxy(rs.optString("url", ""));
                            loadWebView(wvUrl, session);
                        } else {
                            playUrl(rs.optString("url", ""), headers);
                        }
                    }
                }
            });
        } else if (pb.getType() == 3) { // json 聚合
             parseMix(pb,false,session);
        }
    }
    private void parseMix(ParseBean pb,boolean isSuper,final int session){
        setTip("正在解析播放地址", true, false);
        parseThreadPool = Executors.newSingleThreadExecutor();
        LinkedHashMap<String, HashMap<String, String>> jxs = new LinkedHashMap<>();
        String extendName = "";
        for (ParseBean p : ApiConfig.get().getParseBeanList()) {
            HashMap<String, String> data = new HashMap<String, String>();
            data.put("url", p.getUrl());
            if (p.getUrl().equals(pb.getUrl())) {
                extendName = p.getName();
            }
            data.put("type", p.getType() + "");
            data.put("ext", p.getExt());
            jxs.put(p.getName(), data);
        }
        String finalExtendName = extendName;
        parseThreadPool.execute(new Runnable() {
            @Override
            public void run() {
                if(isSuper){
                    //并发执行 嗅探和json
                    JSONObject rs = SuperParse.parse(jxs, parseFlag+"123", webUrl);
                    if (isStaleSession(session)) return;
                    if (!rs.has("url") || rs.optString("url").isEmpty()) {
                        setTip("解析错误", false, true);
                    } else {
                        if (rs.has("parse") && rs.optInt("parse", 0) == 1) {
                            if (rs.has("ua")) {
                                webUserAgent = rs.optString("ua").trim();
                            }
                            setTip("超级解析中", true, false);

                            if(!isAdded())return;
                            requireActivity().runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (isStaleSession(session)) return;
                                    String mixParseUrl = DefaultConfig.checkReplaceProxy(rs.optString("url", ""));
                                    stopParse();
                                    mHandler.removeMessages(100);
                                    mHandler.sendMessageDelayed(mHandler.obtainMessage(100, session, 0), SNIFF_TIMEOUT_MS);
                                    loadWebView(mixParseUrl, session);
                                }
                            });
                            parseThreadPool.execute(new Runnable() {
                                @Override
                                public void run() {
                                    JSONObject res = SuperParse.doJsonJx(webUrl);
                                    rsJsonJX(res, true, session);
                                }
                            });
                        } else {
                            rsJsonJX(rs,false,session);
                        }
                    }
                }else {
                    JSONObject rs = ApiConfig.get().jsonExtMix(parseFlag + "111", pb.getUrl(), finalExtendName, jxs, webUrl);
                    if (isStaleSession(session)) return;
                    if (rs == null || !rs.has("url") || rs.optString("url").isEmpty()) {
//                        errorWithRetry("解析错误", false);
                        setTip("解析错误", false, true);
                    } else {
                        if (rs.has("parse") && rs.optInt("parse", 0) == 1) {
                            if (rs.has("ua")) {
                                webUserAgent = rs.optString("ua").trim();
                            }
                            if(!isAdded())return;
                            requireActivity().runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (isStaleSession(session)) return;
                                    String mixParseUrl = DefaultConfig.checkReplaceProxy(rs.optString("url", ""));
                                    stopParse();
                                    setTip("正在嗅探播放地址", true, false);
                                    mHandler.removeMessages(100);
                                    mHandler.sendMessageDelayed(mHandler.obtainMessage(100, session, 0), SNIFF_TIMEOUT_MS);
                                    loadWebView(mixParseUrl, session);
                                }
                            });
                        } else {
                            rsJsonJX(rs,false,session);
                        }
                    }
                }
            }
        });
    }

    private void rsJsonJX(JSONObject rs,boolean isSuper,final int session){
        if (isStaleSession(session)) return;
        if(isSuper){
            if(rs==null || !rs.has("url"))return;
            stopLoadWebView(false);
        }
        HashMap<String, String> headers = null;
        if (rs.has("header")) {
            try {
                JSONObject hds = rs.getJSONObject("header");
                Iterator<String> keys = hds.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    if (headers == null) {
                        headers = new HashMap<>();
                    }
                    headers.put(key, hds.getString(key));
                }
            } catch (Throwable th) {
                th.printStackTrace();
            }
        }
        if (rs.has("jxFrom")) {
            if(!isAdded())return;
            requireActivity().runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (isStaleSession(session)) return;
                    Toast.makeText(mContext, "解析来自:" + rs.optString("jxFrom"), Toast.LENGTH_SHORT).show();
                }
            });
        }
        playUrl(rs.optString("url", ""), headers);
    }


    private String encodeUrl(String url) {
        try {
            return URLEncoder.encode(url, "UTF-8");
        } catch (Exception e) {
            return url;
        }
    }

    // webview
    private XWalkView mXwalkWebView;
    private XWalkWebClient mX5WebClient;
    private WebView mSysWebView;
    private SysWebClient mSysWebClient;
    private final Map<String, Boolean> loadedUrls = new ConcurrentHashMap<>();
    // 嗅探去重缓存（url -> 是否广告）：只增不减会无界增长。
    // 超上限时整体清空，最坏情况只是个别广告 URL 被重新判定一次，无正确性影响。
    private static final int LOADED_URLS_MAX = 500;

    private void cacheLoadedUrl(String url, boolean ad) {
        if (loadedUrls.size() >= LOADED_URLS_MAX) loadedUrls.clear();
        loadedUrls.put(url, ad);
    }
    // 嗅探拦截回调跑在 WebView 多个 IO 线程上，同时 UI 线程也会 poll/重建：
    // 用并发集合，避免 HashMap/LinkedList 并发读写损坏结构、丢视频地址
    private final ConcurrentLinkedQueue<String> loadFoundVideoUrls = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String, HashMap<String, String>> loadFoundVideoUrlsHeader = new ConcurrentHashMap<>();
    private final AtomicInteger loadFoundCount = new AtomicInteger(0);

    void loadWebView(String url, final int session) {
        if (isStaleSession(session)) return;
        if (mSysWebView == null && mXwalkWebView == null) {
            boolean useSystemWebView = Hawk.get(HawkConfig.PARSE_WEBVIEW, true);
            if (!useSystemWebView) {
                XWalkUtils.tryUseXWalk(mContext, new XWalkUtils.XWalkState() {
                    @Override
                    public void success() {
                        if (isStaleSession(session)) return;
                        initWebView(sourceBean != null && !TextUtils.isEmpty(sourceBean.getClickSelector()));
                        loadUrl(url, session);
                    }

                    @Override
                    public void fail() {
                        if (isStaleSession(session)) return;
                        Toast.makeText(mContext, "XWalkView不兼容，已替换为系统自带WebView", Toast.LENGTH_SHORT).show();
                        initWebView(true);
                        loadUrl(url, session);
                    }

                    @Override
                    public void ignore() {
                        if (isStaleSession(session)) return;
                        Toast.makeText(mContext, "XWalkView运行组件未下载，已替换为系统自带WebView", Toast.LENGTH_SHORT).show();
                        initWebView(true);
                        loadUrl(url, session);
                    }
                });
            } else {
                initWebView(true);
                loadUrl(url, session);
            }
        } else {
            loadUrl(url, session);
        }
    }

    void initWebView(boolean useSystemWebView) {
        if (useSystemWebView) {
            mSysWebView = new MyWebView(mContext);
            configWebViewSys(mSysWebView);
        } else {
            mXwalkWebView = new MyXWalkView(mContext);
            configWebViewX5(mXwalkWebView);
        }
    }

    void loadUrl(String url, final int session) {
        if (!isAdded() || isStaleSession(session)) return;
        // 标记当前嗅探会话：旧页面迟到的 shouldInterceptRequest 据此丢弃
        activeSniffSerial = session;
        // 一次取 Activity：isAdded() 与 requireActivity() 之间 detach 会抛 IllegalStateException
        android.app.Activity activity = getActivity();
        if (activity == null || activity.isFinishing()) return;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (isStaleSession(session)) return;
                if (mXwalkWebView != null) {
                    mXwalkWebView.stopLoading();
                    if (webUserAgent != null) {
                        mXwalkWebView.getSettings().setUserAgentString(webUserAgent);
                    }
                    //mXwalkWebView.clearCache(true);
                    if (webHeaderMap != null) {
                        mXwalkWebView.loadUrl(url, webHeaderMap);
                    } else {
                        mXwalkWebView.loadUrl(url);
                    }
                }
                if (mSysWebView != null) {
                    mSysWebView.stopLoading();
                    if (webUserAgent != null) {
                        mSysWebView.getSettings().setUserAgentString(webUserAgent);
                    }
                    //mSysWebView.clearCache(true);
                    if (webHeaderMap != null) {
                        mSysWebView.loadUrl(url, webHeaderMap);
                    } else {
                        mSysWebView.loadUrl(url);
                    }
                }
            }
        });
    }

    void stopLoadWebView(boolean destroy) {
        if (mActivity == null) return;
        if (!isAdded()) return;
        // 一次取 Activity：isAdded() 与 requireActivity() 之间 detach 会抛 IllegalStateException
        android.app.Activity activity = getActivity();
        if (activity == null || activity.isFinishing()) return;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {

                if (mXwalkWebView != null) {
                    mXwalkWebView.stopLoading();
                    mXwalkWebView.loadUrl("about:blank");
                    if (destroy) {
//                        mXwalkWebView.clearCache(true);
                        mXwalkWebView.removeAllViews();
                        // destroy() 前必须先从父布局摘掉，否则残留视图随 Activity 累积
                        if (mXwalkWebView.getParent() instanceof ViewGroup) {
                            ((ViewGroup) mXwalkWebView.getParent()).removeView(mXwalkWebView);
                        }
                        mXwalkWebView.onDestroy();
                        mXwalkWebView = null;
                    }
                }
                if (mSysWebView != null) {
                    mSysWebView.stopLoading();
                    mSysWebView.loadUrl("about:blank");
                    if (destroy) {
//                        mSysWebView.clearCache(true);
                        mSysWebView.removeAllViews();
                        // destroy() 前必须先从父布局摘掉，否则残留视图随 Activity 累积
                        if (mSysWebView.getParent() instanceof ViewGroup) {
                            ((ViewGroup) mSysWebView.getParent()).removeView(mSysWebView);
                        }
                        mSysWebView.destroy();
                        mSysWebView = null;
                    }
                }
            }
        });
    }

    boolean checkVideoFormat(String url) {
        try {
            if (url.contains("url=http") || url.contains(".html")) {
                return false;
            }
            if (sourceBean.getType() == 3) {
                Spider sp = ApiConfig.get().getCSP(sourceBean);
                if (sp != null && sp.manualVideoCheck()) {
                    return sp.isVideoFormat(url);
                }
            }
            return VideoParseRuler.checkIsVideoForParse(webUrl, url);
        } catch (Exception e) {
            return false;
        }
    }

    class MyWebView extends WebView {
        public MyWebView(@NonNull Context context) {
            super(context);
        }

        @Override
        public void setOverScrollMode(int mode) {
            super.setOverScrollMode(mode);
            if (mContext instanceof Activity)
                AutoSize.autoConvertDensityOfCustomAdapt((Activity) mContext, PlayFragment.this);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return false;
        }
    }

    class MyXWalkView extends XWalkView {
        public MyXWalkView(Context context) {
            super(context);
        }

        @Override
        public void setOverScrollMode(int mode) {
            super.setOverScrollMode(mode);
            if (mContext instanceof Activity)
                AutoSize.autoConvertDensityOfCustomAdapt((Activity) mContext, PlayFragment.this);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return false;
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configWebViewSys(WebView webView) {
        if (webView == null) {
            return;
        }
        ViewGroup.LayoutParams layoutParams = Hawk.get(HawkConfig.DEBUG_OPEN, false)
                ? new ViewGroup.LayoutParams(800, 400) :
                new ViewGroup.LayoutParams(1, 1);
        webView.setFocusable(false);
        webView.setFocusableInTouchMode(false);
        webView.clearFocus();
        webView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        if (!isAdded()) return;
        requireActivity().addContentView(webView, layoutParams);
        /* 添加webView配置 */
        final WebSettings settings = webView.getSettings();
        settings.setNeedInitialFocus(false);
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccess(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setDatabaseEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            settings.setMediaPlaybackRequiresUserGesture(false);
        }
        settings.setBlockNetworkImage(!Hawk.get(HawkConfig.DEBUG_OPEN, false));
        settings.setUseWideViewPort(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setSupportZoom(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
//        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        /* 添加webView配置 */
        //设置编码
        settings.setDefaultTextEncodingName("utf-8");
        settings.setUserAgentString(webView.getSettings().getUserAgentString());
//         settings.setUserAgentString(ANDROID_UA);

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                return false;
            }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message, String defaultValue, JsPromptResult result) {
                return true;
            }
        });
        mSysWebClient = new SysWebClient();
        webView.setWebViewClient(mSysWebClient);
        webView.setBackgroundColor(Color.BLACK);
    }

    private class SysWebClient extends WebViewClient {

        @Override
        public void onReceivedSslError(WebView webView, SslErrorHandler sslErrorHandler, SslError sslError) {
            sslErrorHandler.proceed();
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            // 渲染器死亡（v2.3.1 无日志闪退的根因之一）：不等 8 秒嗅探超时，直接走失败重试；
            // 返回 true 表示已处理，系统不会再杀进程
            LOG.i("echo-onRenderProcessGone didCrash=" + detail.didCrash());
            if (!isAdded() || activeSniffSerial != playbackSessionSerial) return true;
            stopParse();
            errorWithRetry("页面渲染失败", false);
            return true;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return false;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return false;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            super.onPageStarted(view, url, favicon);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            LOG.i("echo-onPageFinished url:" + url);
            if (activeSniffSerial != playbackSessionSerial) return;
            if(!url.equals("about:blank")){
                mController.evaluateScript(sourceBean,url,view,null);
            }
            mHandler.sendMessage(mHandler.obtainMessage(200, activeSniffSerial, 0));
        }

        WebResourceResponse checkIsVideo(String url, HashMap<String, String> headers) {
            // 旧集/旧解析页面迟到的嗅探结果不得起播串集
            if (activeSniffSerial != playbackSessionSerial) return null;
            if (url.endsWith("/favicon.ico")) {
                if (url.startsWith("http://127.0.0.1")) {
                    return new WebResourceResponse("image/x-icon", "UTF-8", null);
                }
                return null;
            }

            boolean isFilter = VideoParseRuler.isFilter(webUrl, url);
            if (isFilter) {
                LOG.i("shouldInterceptLoadRequest filter:" + url);
                return null;
            }

            boolean ad;
            Boolean cachedAd = loadedUrls.get(url);
            if (cachedAd == null) {
                ad = AdBlocker.isAd(url);
                cacheLoadedUrl(url, ad);
            } else {
                ad = cachedAd;
            }

            if (!ad) {
                if (yxdm(url, headers)) return null;
                if (checkVideoFormat(url)) {
                    loadFoundVideoUrls.add(url);
                    loadFoundVideoUrlsHeader.put(url, headers);
                    LOG.i("loadFoundVideoUrl:" + url);
                    if (loadFoundCount.incrementAndGet() == 1) {
                        url = loadFoundVideoUrls.poll();
                        if (url == null) return null;
                        mHandler.removeMessages(100);
                        String cookie = CookieManager.getInstance().getCookie(url);
                        if (!TextUtils.isEmpty(cookie))
                            headers.put("Cookie", " " + cookie);//携带cookie
                        playUrl(url, headers);
                        stopLoadWebView(false);
                        SuperParse.stopJsonJx();
                    }
                }
            }
            return ad || loadFoundCount.get() > 0 ?
                    AdBlocker.createEmptyResource() :
                    null;
        }

        @Nullable
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, String url) {
//            WebResourceResponse response = checkIsVideo(url, new HashMap<>());
            return null;
        }

        @Nullable
        @Override
        @TargetApi(Build.VERSION_CODES.LOLLIPOP)
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            String url = request.getUrl().toString();
            LOG.i("shouldInterceptRequest url:" + url);
            HashMap<String, String> webHeaders = new HashMap<>();
            Map<String, String> hds = request.getRequestHeaders();
            if (hds != null && hds.keySet().size() > 0) {
                for (String k : hds.keySet()) {
                    if (k.equalsIgnoreCase("user-agent")
                            || k.equalsIgnoreCase("referer")
                            || k.equalsIgnoreCase("origin")) {
                        webHeaders.put(k," " + hds.get(k));
                    }
                }
            }
            return checkIsVideo(url, webHeaders);
        }

        @Override
        public void onLoadResource(WebView webView, String url) {
            super.onLoadResource(webView, url);
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configWebViewX5(XWalkView webView) {
        if (webView == null) {
            return;
        }
        ViewGroup.LayoutParams layoutParams = Hawk.get(HawkConfig.DEBUG_OPEN, false)
                ? new ViewGroup.LayoutParams(800, 400) :
                new ViewGroup.LayoutParams(1, 1);
        webView.setFocusable(false);
        webView.setFocusableInTouchMode(false);
        webView.clearFocus();
        webView.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        if (!isAdded()) return;
        requireActivity().addContentView(webView, layoutParams);
        /* 添加webView配置 */
        final XWalkSettings settings = webView.getSettings();
        settings.setAllowContentAccess(true);
        settings.setAllowFileAccess(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setDatabaseEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptEnabled(true);

        settings.setBlockNetworkImage(!Hawk.get(HawkConfig.DEBUG_OPEN, false));

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1) {
            settings.setMediaPlaybackRequiresUserGesture(false);
        }
        settings.setUseWideViewPort(true);
        settings.setDomStorageEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(true);
        settings.setSupportZoom(false);
//        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        // settings.setUserAgentString(ANDROID_UA);

        webView.setBackgroundColor(Color.BLACK);
        webView.setUIClient(new XWalkUIClient(webView) {
            @Override
            public boolean onConsoleMessage(XWalkView view, String message, int lineNumber, String sourceId, ConsoleMessageType messageType) {
                return false;
            }

            @Override
            public boolean onJsAlert(XWalkView view, String url, String message, XWalkJavascriptResult result) {
                return true;
            }

            @Override
            public boolean onJsConfirm(XWalkView view, String url, String message, XWalkJavascriptResult result) {
                return true;
            }

            @Override
            public boolean onJsPrompt(XWalkView view, String url, String message, String defaultValue, XWalkJavascriptResult result) {
                return true;
            }
        });
        mX5WebClient = new XWalkWebClient(webView);
        webView.setResourceClient(mX5WebClient);
    }

    private class XWalkWebClient extends XWalkResourceClient {
        public XWalkWebClient(XWalkView view) {
            super(view);
        }

        @Override
        public void onDocumentLoadedInFrame(XWalkView view, long frameId) {
            super.onDocumentLoadedInFrame(view, frameId);
        }

        @Override
        public void onLoadStarted(XWalkView view, String url) {
            super.onLoadStarted(view, url);
        }

        @Override
        public void onLoadFinished(XWalkView view, String url) {
            super.onLoadFinished(view, url);
            LOG.i("echo-onLoadFinished url:" + url);
            if (activeSniffSerial != playbackSessionSerial) return;
            if(!url.equals("about:blank")){
                mController.evaluateScript(sourceBean,url,null,view);
            }
        }

        @Override
        public void onProgressChanged(XWalkView view, int progressInPercent) {
            super.onProgressChanged(view, progressInPercent);
        }

        @Override
        public XWalkWebResourceResponse shouldInterceptLoadRequest(XWalkView view, XWalkWebResourceRequest request) {
            if (activeSniffSerial != playbackSessionSerial) return null;
            String url = request.getUrl().toString();
            LOG.i("shouldInterceptLoadRequest url:" + url);
            // suppress favicon requests as we don't display them anywhere
            if (url.endsWith("/favicon.ico")) {
                if (url.startsWith("http://127.0.0.1")) {
                    return createXWalkWebResourceResponse("image/x-icon", "UTF-8", null);
                }
                return null;
            }

            boolean isFilter = VideoParseRuler.isFilter(webUrl, url);
            if (isFilter) {
                LOG.i("shouldInterceptLoadRequest filter:" + url);
                return null;
            }

            boolean ad;
            Boolean cachedAd = loadedUrls.get(url);
            if (cachedAd == null) {
                ad = AdBlocker.isAd(url);
                cacheLoadedUrl(url, ad);
            } else {
                ad = cachedAd;
            }
            if (!ad) {

                if (checkVideoFormat(url)) {
                    HashMap<String, String> webHeaders = new HashMap<>();
                    Map<String, String> hds = request.getRequestHeaders();
                    if (hds != null && hds.keySet().size() > 0) {
                        for (String k : hds.keySet()) {
                            if (k.equalsIgnoreCase("user-agent")
                                    || k.equalsIgnoreCase("referer")
                                    || k.equalsIgnoreCase("origin")) {
                                webHeaders.put(k, " " + hds.get(k));
                            }
                        }
                    }
                    loadFoundVideoUrls.add(url);
                    loadFoundVideoUrlsHeader.put(url, webHeaders);
                    LOG.i("loadFoundVideoUrl:" + url);
                    if (loadFoundCount.incrementAndGet() == 1) {
                        mHandler.removeMessages(100);
                        url = loadFoundVideoUrls.poll();
                        if (url == null) return null;
                        String cookie = CookieManager.getInstance().getCookie(url);
                        if (!TextUtils.isEmpty(cookie))
                            webHeaders.put("Cookie", " " + cookie);//携带cookie
                        playUrl(url, webHeaders);
                        stopLoadWebView(false);
                        SuperParse.stopJsonJx();
                    }
                }
            }
            return ad || loadFoundCount.get() > 0 ?
                    createXWalkWebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream("".getBytes())) :
                    null;
        }

        @Override
        public boolean shouldOverrideUrlLoading(XWalkView view, String s) {
            return false;
        }

        @Override
        public void onReceivedSslError(XWalkView view, ValueCallback<Boolean> callback, SslError error) {
            callback.onReceiveValue(true);
        }
    }
}
