package com.github.tvbox.osc.ui.activity;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.widget.Toast;

import com.github.tvbox.osc.R;

import dev.jdtech.mpv.MPVLib;

/**
 * MPV 兜底播放页：只做一件事——把 URL 丢给 libmpv 播出来。
 *
 * <p>定位是「ExoPlayer 播不了时的备用内核」，所以不做选集、不做线路、不做进度记忆，
 * 只保留遥控器最基本的几个键：确认=暂停/继续，左右=快退/快进 10 秒，返回=退出。
 *
 * <p>注意：libmpv 声明 minSdk 26，本页只在 {@code Build.VERSION.SDK_INT >= 26} 时被调用，
 * manifest 里用 tools:overrideLibrary 放行，低版本设备不会进到这里。
 */
public class MpvPlayActivity extends Activity implements SurfaceHolder.Callback {

    public static final String EXTRA_URL = "mpv_url";
    public static final String EXTRA_TITLE = "mpv_title";

    private SurfaceView surfaceView;
    private TextView tvTitle;
    private TextView tvHint;
    private boolean playerReady = false;
    private boolean paused = false;
    private boolean surfaceReady = false;
    private String pendingUrl;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_mpv_play);

        surfaceView = findViewById(R.id.mpvSurface);
        tvTitle = findViewById(R.id.mpvTitle);
        tvHint = findViewById(R.id.mpvHint);

        String url = getIntent().getStringExtra(EXTRA_URL);
        String title = getIntent().getStringExtra(EXTRA_TITLE);
        if (title != null && !title.isEmpty()) {
            tvTitle.setText(title);
        }
        tvHint.setText("MPV 内核 · 确认键 暂停/继续 · 左右键 快退/快进 10 秒 · 返回键 退出");

        if (url == null || url.trim().isEmpty()) {
            Toast.makeText(this, "没有可播放的地址", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        pendingUrl = url.trim();

        surfaceView.getHolder().addCallback(this);
        initPlayer();
    }

    private void initPlayer() {
        try {
            MPVLib.create(this);
            MPVLib.init();
            playerReady = true;
            // 尽量兼容各种奇怪片源：硬件解码优先但允许回退，开启缓存
            MPVLib.setOptionString("vo", "gpu");
            MPVLib.setOptionString("hwdec", "auto-safe");
            MPVLib.setOptionString("keep-open", "no");
            MPVLib.setOptionString("cache", "yes");
            MPVLib.setOptionString("user-agent", "Mozilla/5.0");
        } catch (Throwable th) {
            Toast.makeText(this, "MPV 内核初始化失败：" + th.getMessage(), Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void startPlaybackIfReady() {
        if (!playerReady || !surfaceReady || pendingUrl == null) {
            return;
        }
        try {
            MPVLib.command(new String[]{"loadfile", pendingUrl});
            pendingUrl = null;
        } catch (Throwable th) {
            Toast.makeText(this, "MPV 加载失败：" + th.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        surfaceReady = true;
        if (playerReady) {
            try {
                MPVLib.attachSurface(holder.getSurface());
            } catch (Throwable ignored) {
            }
        }
        startPlaybackIfReady();
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceReady = false;
        if (playerReady) {
            try {
                MPVLib.detachSurface();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN || !playerReady) {
            return super.dispatchKeyEvent(event);
        }
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                paused = !paused;
                MPVLib.setPropertyBoolean("pause", paused);
                Toast.makeText(this, paused ? "已暂停" : "继续播放", Toast.LENGTH_SHORT).show();
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                MPVLib.command(new String[]{"seek", "10"});
                Toast.makeText(this, "快进 10 秒", Toast.LENGTH_SHORT).show();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                MPVLib.command(new String[]{"seek", "-10"});
                Toast.makeText(this, "快退 10 秒", Toast.LENGTH_SHORT).show();
                return true;
            default:
                return super.dispatchKeyEvent(event);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (playerReady) {
            try {
                MPVLib.setPropertyBoolean("pause", true);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onDestroy() {
        if (playerReady) {
            try {
                MPVLib.command(new String[]{"quit"});
            } catch (Throwable ignored) {
            }
            try {
                MPVLib.destroy();
            } catch (Throwable ignored) {
            }
            playerReady = false;
        }
        super.onDestroy();
    }
}
