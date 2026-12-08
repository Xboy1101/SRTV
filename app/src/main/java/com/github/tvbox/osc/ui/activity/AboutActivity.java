package com.github.tvbox.osc.ui.activity;

import android.os.Build;

import java.io.File;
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
        // 长按版本号：把最近一次崩溃堆栈显示出来，方便在电视上直接截图反馈
        version.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showLastCrash();
                return true;
            }
        });
        version.setText(getString(R.string.about_version, BuildConfig.VERSION_NAME));
        // 播放内核版本：Media3 的版本号运行时读取，避免写死后与实际依赖不一致
        TextView player = findViewById(R.id.aboutPlayer);
        player.setText(getString(R.string.about_player,
                "Media3 " + androidx.media3.common.MediaLibraryInfo.VERSION));
        findViewById(R.id.aboutScroll).requestFocus();

        View configBtn = findViewById(R.id.aboutConfig);
        View updateBtn = findViewById(R.id.aboutUpdate);
        View.OnFocusChangeListener buttonFocus = (v, hasFocus) -> {
            if (hasFocus) Motion.focusButton(v);
            else Motion.unfocus(v);
        };
        configBtn.setOnFocusChangeListener(buttonFocus);
        updateBtn.setOnFocusChangeListener(buttonFocus);

        configBtn.setOnClickListener(v -> {
            FastClickCheckUtil.check(v);
            showConfigDialog();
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

    /** 弹出最近一次崩溃日志（没有崩溃过就提示一下）。 */
    private void showLastCrash() {
        String text;
        try {
            File dir = com.github.tvbox.osc.util.CrashHandler.getCrashDir(this);
            File[] files = dir.listFiles((d, name) -> name.startsWith("crash_") && name.endsWith(".log"));
            if (files == null || files.length == 0) {
                text = "没有崩溃记录。";
            } else {
                java.util.Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                java.io.BufferedReader reader = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new java.io.FileInputStream(files[0]), "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append('\n');
                    if (sb.length() > 4000) break;
                }
                reader.close();
                text = sb.toString();
            }
        } catch (Throwable th) {
            text = "读取崩溃日志失败：" + th.getMessage();
        }

        TextView content = new TextView(this);
        content.setText(text);
        content.setTextSize(11);
        content.setTextIsSelectable(true);
        content.setPadding(24, 16, 24, 16);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(content);
        new android.app.AlertDialog.Builder(this)
                .setTitle("最近一次崩溃日志（长按版本号可再看）")
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .show();
    }
}
