package com.github.tvbox.osc.ui.activity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.app.Dialog;
import android.content.Context;
import android.view.View;
import android.widget.TextView;

import com.github.tvbox.osc.BuildConfig;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.util.HawkConfig;
import com.orhanobut.hawk.Hawk;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;

import me.jessyan.autosize.AutoSize;
import me.jessyan.autosize.AutoSizeConfig;
import me.jessyan.autosize.unit.Subunits;

/**
 * 运行时冒烟测试：关于页真的能起来，配置入口真的能打开配置弹窗。
 *
 * <p>这是本分支最核心的用户路径 —— 上游移除了设置页、把配置地址写死成第三方服务，
 * 本分支不内置任何内容源，用户只能从「关于 → 配置地址」进入。
 * {@link AboutPageConfigEntryTest} 只校验 XML 与源码文本，这里在 JVM 里真正走一遍
 * Activity 生命周期、资源解析与点击事件，确认不崩、弹窗真的弹出来。
 *
 * <p>用 Robolectric 而非真机：本机没有设备，SDK 里也没有 emulator / system-image。
 * Application 换成纯 {@link Application}，绕开 {@code App.onCreate()} 里的本地服务器、
 * Room 数据库、崩溃上报等重初始化。
 *
 * <p>为什么整个类只有一个 {@code @Test}：{@code me.jessyan.autosize} 的 {@code InitProvider}
 * 会在每个 Robolectric 测试方法创建 Application 时再次调用 {@code AutoSizeConfig.init()}，
 * 而该单例在同一个 sandbox 里只允许初始化一次，第二个方法必然抛
 * {@code AutoSizeConfig#init() can only be called once}。合并成一个方法既避开了这个限制，
 * 也符合「冒烟测试」的定位。静态层面的细粒度断言在 {@link AboutPageConfigEntryTest} 里。
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class AboutActivityRuntimeTest {

    @Test
    public void aboutPageRunsAndConfigEntryOpensConfigDialog() {
        Context appContext = RuntimeEnvironment.getApplication();
        Hawk.init(appContext).build();
        // BaseActivity.getResources() 走 AutoSize 换算密度；真机上由 App.onCreate 配置
        if (!AutoSize.checkInit()) {
            AutoSize.initCompatMultiProcess(appContext);
        }
        AutoSizeConfig.getInstance().setCustomFragment(true).getUnitsManager()
                .setSupportDP(false)
                .setSupportSP(false)
                .setSupportSubunits(Subunits.MM);
        // ApiDialog 构造时要取本机推送地址画二维码，需要 mServer 非空
        ControlManager.init(appContext);
        ControlManager.get().startServer();

        // ---------- 1. 全新安装的默认值必须是空的 ----------
        assertEquals("默认配置地址必须为空（上游会回落到第三方服务）",
                "", Hawk.get(HawkConfig.API_URL, ""));
        assertEquals("app_source 必须为空", "", appContext.getString(R.string.app_source));
        assertEquals("update_check_url 必须为空", "", appContext.getString(R.string.update_check_url));
        assertEquals("commercial_config_url 必须为空", "",
                appContext.getString(R.string.commercial_config_url));

        // ---------- 2. 关于页能真的起来 ----------
        AboutActivity activity = Robolectric.buildActivity(AboutActivity.class).setup().get();

        TextView version = activity.findViewById(R.id.aboutVersion);
        assertNotNull("关于页缺少版本控件", version);
        assertEquals("版本号应取自 BuildConfig",
                activity.getString(R.string.about_version, BuildConfig.VERSION_NAME),
                version.getText().toString());

        TextView content = activity.findViewById(R.id.aboutContent);
        assertNotNull("关于页缺少正文控件", content);
        String text = content.getText().toString();
        assertTrue("正文应说明不内置内容源，实际开头: " + text.substring(0, Math.min(60, text.length())),
                text.contains("不内置") || text.contains("no content sources"));
        assertFalse("正文不应再声称统计默认开启",
                text.contains("统计默认开启") || text.contains("analytics is on by default"));

        // ---------- 3. 配置入口存在、可聚焦、文案正确 ----------
        View configBtn = activity.findViewById(R.id.aboutConfig);
        assertNotNull("关于页缺少配置入口 —— 用户将无路可走", configBtn);
        assertTrue("配置入口必须可聚焦（遥控器可达）", configBtn.isFocusable());
        assertEquals("配置入口文案", activity.getString(R.string.about_config),
                ((TextView) configBtn).getText().toString());

        // ---------- 4. 点一下真的弹出配置弹窗 ----------
        assertTrue("配置入口必须可点击", configBtn.performClick());
        Dialog latest = ShadowDialog.getLatestDialog();
        assertNotNull("点击配置入口应弹出配置弹窗", latest);
        assertTrue("配置弹窗应处于显示状态", latest.isShowing());
        assertTrue("配置弹窗应是 ApiDialog，实际: " + latest.getClass().getName(),
                latest instanceof com.github.tvbox.osc.ui.dialog.ApiDialog);
        assertNotNull("配置弹窗缺少配置地址输入框", latest.findViewById(R.id.input));
        latest.dismiss();
    }
}
