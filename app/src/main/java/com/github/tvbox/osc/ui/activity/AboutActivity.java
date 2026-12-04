package com.github.tvbox.osc.ui.activity;

import android.view.View;
import android.widget.TextView;

import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.ui.dialog.ApiDialog;
import com.github.tvbox.osc.ui.dialog.TipDialog;
import com.github.tvbox.osc.ui.tv.Motion;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.FastClickCheckUtil;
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
                "Media3 " + androidx.media3.common.MediaLibraryInfo.VERSION + " · nextlib " + NEXTLIB_VERSION));
        findViewById(R.id.aboutScroll).requestFocus();

        View configBtn = findViewById(R.id.aboutConfig);
        View disclaimerBtn = findViewById(R.id.aboutDisclaimer);
        View updateBtn = findViewById(R.id.aboutUpdate);
        View.OnFocusChangeListener buttonFocus = (v, hasFocus) -> {
            if (hasFocus) Motion.focusButton(v);
            else Motion.unfocus(v);
        };
        configBtn.setOnFocusChangeListener(buttonFocus);
        disclaimerBtn.setOnFocusChangeListener(buttonFocus);
        updateBtn.setOnFocusChangeListener(buttonFocus);

        configBtn.setOnClickListener(v -> {
            FastClickCheckUtil.check(v);
            showConfigDialog();
        });

        disclaimerBtn.setOnClickListener(v -> {
            FastClickCheckUtil.check(v);
            com.github.tvbox.osc.ui.dialog.DisclaimerDialog.showReadOnly(this);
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

    /** 与 app/build.gradle 里的 nextlib-media3ext 版本保持一致 */
    private static final String NEXTLIB_VERSION = "0.8.2";
}
