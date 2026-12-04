package com.github.tvbox.osc.ui.activity;

import android.os.Build;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.ui.dialog.ApiDialog;
import com.github.tvbox.osc.ui.dialog.TipDialog;
import com.github.tvbox.osc.ui.tv.Motion;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.HawkConfig;
import com.orhanobut.hawk.Hawk;

/**
 * 关于页：应用名、版本、about_content（简介、内容声明、隐私、开源说明）。
 *
 * <p>相对上游的改动：
 * <ul>
 *   <li>新增「配置地址」入口 —— 上游移除了设置页并把配置地址硬编码成第三方服务，
 *       本分支不内置任何内容源，必须让用户能自己填配置；</li>
 *   <li>移除「匿名统计」开关 —— 统计通道已整体删除，留着开关只会误导；</li>
 *   <li>「检查更新」在未配置更新渠道时给出明确提示，不再静默联网。</li>
 * </ul>
 */
public class AboutActivity extends BaseActivity {

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_about;
    }

    @Override
    protected void init() {
        // 版本号从 BuildConfig 取，避免每次发版手改 strings.xml 造成版本漂移
        TextView version = findViewById(R.id.aboutVersion);
        version.setText(getString(R.string.about_version, BuildConfig.VERSION_NAME));
        // 播放内核版本：Media3 的版本号运行时读取，nextlib 没有公开常量，随依赖版本手动同步
        TextView player = findViewById(R.id.aboutPlayer);
        player.setText(getString(R.string.about_player,
                "Media3 " + androidx.media3.common.MediaLibraryInfo.VERSION + " · MPV " + LIBMPV_VERSION));
        findViewById(R.id.aboutScroll).requestFocus();

        View configBtn = findViewById(R.id.aboutConfig);
        View coreBtn = findViewById(R.id.aboutCore);
        View updateBtn = findViewById(R.id.aboutUpdate);
        View.OnFocusChangeListener buttonFocus = (v, hasFocus) -> {
            if (hasFocus) Motion.focusButton(v);
            else Motion.unfocus(v);
        };
        configBtn.setOnFocusChangeListener(buttonFocus);
        coreBtn.setOnFocusChangeListener(buttonFocus);
        updateBtn.setOnFocusChangeListener(buttonFocus);
        updateCoreLabel((TextView) coreBtn);

        configBtn.setOnClickListener(v -> {
            FastClickCheckUtil.check(v);
            showConfigDialog();
        });

        coreBtn.setOnClickListener(v -> {
            FastClickCheckUtil.check(v);
            showCoreDialog((TextView) coreBtn);
        });


        updateBtn.setOnClickListener(v -> {
            FastClickCheckUtil.check(v);
            com.github.tvbox.osc.update.UpdateManager.checkManually(this);
        });
    }

    /**
     * 配置地址弹窗：复用上游设置页里的 ApiDialog（配置地址 / 直播地址 / EPG / 代理 + 局域网推送二维码）。
     *
     * <p>改完地址后整进程重启，让 ApiConfig、LiveRepository、首页缓存全部按新配置重建 ——
     * 这是上游设置页原本的行为，比局部刷新可靠。
     */
    private void showConfigDialog() {
        ApiDialog dialog = new ApiDialog(this);
        // ApiDialog 已在回调前把所有字段落库，这里只需重启生效
        dialog.setOnListener(api -> DefaultConfig.restartApp());
        dialog.show();
    }

    /** 与 app/build.gradle 里的 libmpv 版本保持一致 */
    private static final String LIBMPV_VERSION = "0.5.1";

    private static final String CORE_EXO = "exo";
    private static final String CORE_MPV = "mpv";

    /** 当前选择的播放内核（默认 ExoPlayer） */
    private static String currentCore() {
        String core = Hawk.get(HawkConfig.PLAYER_CORE, CORE_EXO);
        return CORE_MPV.equals(core) ? CORE_MPV : CORE_EXO;
    }

    private void updateCoreLabel(TextView view) {
        view.setText(getString(R.string.about_core,
                CORE_MPV.equals(currentCore()) ? "MPV" : "ExoPlayer"));
    }

    /** 播放内核选择：ExoPlayer（默认，功能完整）/ MPV（兜底，兼容性优先） */
    private void showCoreDialog(TextView label) {
        final String[] items = {
                "ExoPlayer（默认，支持优选/去广告/首片共享）",
                "MPV（兜底，特殊编码与异常流兼容性更好）"
        };
        int checked = CORE_MPV.equals(currentCore()) ? 1 : 0;
        final int[] picked = {checked};
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("播放内核")
                .setSingleChoiceItems(items, checked, (d, which) -> picked[0] = which)
                .setPositiveButton("保存", (d, w) -> {
                    Hawk.put(HawkConfig.PLAYER_CORE, picked[0] == 1 ? CORE_MPV : CORE_EXO);
                    updateCoreLabel(label);
                    if (picked[0] == 1 && Build.VERSION.SDK_INT < 26) {
                        Toast.makeText(this, "MPV 需要 Android 8.0 及以上，当前设备会自动回退 ExoPlayer",
                                Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
