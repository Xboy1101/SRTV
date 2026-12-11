package com.github.tvbox.osc.ui.dialog;

import android.app.Activity;
import android.content.Context;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.ui.activity.HomeActivity;
import com.github.tvbox.osc.ui.adapter.ApiHistoryDialogAdapter;
import com.github.tvbox.osc.ui.tv.QRCodeGen;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.HawkConfig;
import com.hjq.permissions.OnPermissionCallback;
import com.hjq.permissions.XXPermissions;
import com.orhanobut.hawk.Hawk;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

import me.jessyan.autosize.utils.AutoSizeUtils;

/**
 * 描述
 *
 * @author pj567
 * @since 2020/12/27
 */
public class ApiDialog extends BaseDialog {
    private final ImageView ivQRCode;
    private final TextView tvAddress;
    private final EditText inputApi;
    private final EditText inputLive;
    private final EditText inputEPG;
    private final EditText inputProxy;

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        // 目前发送方只传 String，但不加判断一旦传了别的类型，主线程直接 ClassCastException 闪退
        if (!(event.obj instanceof String)) {
            return;
        }
        String url = (String) event.obj;
        if (event.type == RefreshEvent.TYPE_API_URL_CHANGE) {
            inputApi.setText(url);
        }
        if (event.type == RefreshEvent.TYPE_LIVE_URL_CHANGE) {
            inputLive.setText(url);
        }
        if (event.type == RefreshEvent.TYPE_EPG_URL_CHANGE) {
            inputEPG.setText(url);
        }
        if (event.type == RefreshEvent.TYPE_PROXYS_CHANGE) {
            inputProxy.setText(url);
        }
    }

    public ApiDialog(@NonNull @NotNull Context context) {
        super(context);
        setContentView(R.layout.dialog_api);
        setCanceledOnTouchOutside(true);
        ivQRCode = findViewById(R.id.ivQRCode);
        tvAddress = findViewById(R.id.tvAddress);
        inputApi = findViewById(R.id.input);
        inputApi.setText(com.github.tvbox.osc.util.Defaults.or(
                Hawk.get(HawkConfig.API_URL, ""), com.github.tvbox.osc.util.Defaults.CONFIG));

        // takagen99: Add Live & EPG Address
        inputLive = findViewById(R.id.input_live);
        inputLive.setText(com.github.tvbox.osc.util.Defaults.or(
                Hawk.get(HawkConfig.LIVE_URL, ""), com.github.tvbox.osc.util.Defaults.LIVE));
        inputEPG = findViewById(R.id.input_epg);
        inputEPG.setText(com.github.tvbox.osc.util.Defaults.or(
                Hawk.get(HawkConfig.EPG_URL, ""), com.github.tvbox.osc.util.Defaults.EPG));
        inputProxy = findViewById(R.id.input_proxy);
        inputProxy.setText(Hawk.get(HawkConfig.PROXY_SERVER, ""));

        findViewById(R.id.inputSubmit).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                saveAllAndNotify();
            }
        });
        findViewById(R.id.apiHistory).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ArrayList<String> history = Hawk.get(HawkConfig.API_HISTORY, new ArrayList<String>());
                if (history.isEmpty())
                    return;
                String current = Hawk.get(HawkConfig.API_URL, "");
                int idx = 0;
                if (history.contains(current))
                    idx = history.indexOf(current);
                ApiHistoryDialog dialog = new ApiHistoryDialog(getContext());
                dialog.setTip(HomeActivity.getRes().getString(R.string.dia_history_list));
                dialog.setAdapter(new ApiHistoryDialogAdapter.SelectDialogInterface() {
                    @Override
                    public void click(String value) {
                        inputApi.setText(value);
                        dialog.dismiss();
                        // 和提交按钮走同一条路：先落库（含 file:// 转换、历史记录、清缓存）
                        // 再回调重启；旧实现只回调不落库，选完重启还是旧配置
                        saveAllAndNotify();
                    }

                    @Override
                    public void del(String value, ArrayList<String> data) {
                        Hawk.put(HawkConfig.API_HISTORY, data);
                    }
                }, history, idx);
                dialog.show();
            }
        });
        findViewById(R.id.liveHistory).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ArrayList<String> liveHistory = Hawk.get(HawkConfig.LIVE_HISTORY, new ArrayList<String>());
                if (liveHistory.isEmpty())
                    return;
                String current = Hawk.get(HawkConfig.LIVE_URL, "");
                int idx = 0;
                if (liveHistory.contains(current))
                    idx = liveHistory.indexOf(current);
                ApiHistoryDialog dialog = new ApiHistoryDialog(getContext());
                dialog.setTip(HomeActivity.getRes().getString(R.string.dia_history_live));
                dialog.setAdapter(new ApiHistoryDialogAdapter.SelectDialogInterface() {
                    @Override
                    public void click(String liveURL) {
                        // 只填框，不落库：真正保存统一走提交按钮，
                        // 否则没点提交就退出也会悄悄改掉直播地址，下次重启才生效
                        inputLive.setText(liveURL);
                        dialog.dismiss();
                    }

                    @Override
                    public void del(String value, ArrayList<String> data) {
                        Hawk.put(HawkConfig.LIVE_HISTORY, data);
                    }
                }, liveHistory, idx);
                dialog.show();
            }
        });
        findViewById(R.id.EPGHistory).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ArrayList<String> EPGHistory = Hawk.get(HawkConfig.EPG_HISTORY, new ArrayList<String>());
                if (EPGHistory.isEmpty())
                    return;
                String current = Hawk.get(HawkConfig.EPG_URL, "");
                int idx = 0;
                if (EPGHistory.contains(current))
                    idx = EPGHistory.indexOf(current);
                ApiHistoryDialog dialog = new ApiHistoryDialog(getContext());
                dialog.setTip(HomeActivity.getRes().getString(R.string.dia_history_epg));
                dialog.setAdapter(new ApiHistoryDialogAdapter.SelectDialogInterface() {
                    @Override
                    public void click(String epgURL) {
                        // 只填框，不落库：真正保存统一走提交按钮（同直播地址）
                        inputEPG.setText(epgURL);
                        dialog.dismiss();
                    }

                    @Override
                    public void del(String value, ArrayList<String> data) {
                        Hawk.put(HawkConfig.EPG_HISTORY, data);
                    }
                }, EPGHistory, idx);
                dialog.show();
            }
        });
        findViewById(R.id.storagePermission).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String[] storagePermissions = DefaultConfig.StoragePermissionGroup();
                if (storagePermissions.length == 0 || XXPermissions.isGranted(getContext(), storagePermissions)) {
                    Toast.makeText(getContext(), "已获得存储权限", Toast.LENGTH_SHORT).show();
                } else {
                    XXPermissions.with(getContext())
                            .permission(storagePermissions)
                            .request(new OnPermissionCallback() {
                                @Override
                                public void onGranted(List<String> permissions, boolean all) {
                                    if (all) {
                                        Toast.makeText(getContext(), "已获得存储权限", Toast.LENGTH_SHORT).show();
                                    }
                                }

                                @Override
                                public void onDenied(List<String> permissions, boolean never) {
                                    if (never) {
                                        Toast.makeText(getContext(), "获取存储权限失败,请在系统设置中开启", Toast.LENGTH_SHORT).show();
                                        XXPermissions.startPermissionActivity((Activity) getContext(), permissions);
                                    } else {
                                        Toast.makeText(getContext(), "获取存储权限失败", Toast.LENGTH_SHORT).show();
                                    }
                                }
                            });
                }
            }
        });
        // 注册 EventBus：手机网页推送时实时回填到输入框（真正落库由 ApiPushReceiver 负责）
        EventBus.getDefault().register(this);
        setOnDismissListener(dialog -> EventBus.getDefault().unregister(this));
        refreshQRCode();
    }

    private void refreshQRCode() {
        String address = ControlManager.get().getAddress(false);
        if (address == null || address.isEmpty()
                || address.contains("127.0.0.1") || address.contains("0.0.0.0")) {
            // 取不到局域网地址时不要把错误地址画成二维码，否则扫了也打不开
            tvAddress.setText("未能获取局域网地址：请确认本机已连接 WiFi 或有线网络，然后重新打开本页");
            ivQRCode.setImageBitmap(null);
            return;
        }
        tvAddress.setText(String.format("手机/电脑扫描上方二维码或者直接浏览器访问地址\n%s", address));
        ivQRCode.setImageBitmap(QRCodeGen.generateBitmap(address, AutoSizeUtils.mm2px(getContext(), 300), AutoSizeUtils.mm2px(getContext(), 300)));
    }

    /**
     * 把四个输入框的内容全部落库，清缓存，最后再回调并关闭弹窗。
     *
     * <p>调用方（关于页 / 首页）在回调里会重启进程，所以必须先存完再回调，
     * 否则进程被 kill 之后改动就丢了。提交按钮和「历史记录选配置地址」
     * 都走这一条路：后者旧实现只回调不落库，选完重启还是旧配置。
     */
    private void saveAllAndNotify() {
        String newApi = inputApi.getText().toString().trim();
        String newLive = inputLive.getText().toString().trim();
        String newEPG = inputEPG.getText().toString().trim();
        String newProxyServer = inputProxy.getText().toString().trim();
        // takagen99: Convert all to clan://localhost format（只换前缀，
        // 旧的 replace 会把地址中间出现的 file:// 也换掉）
        if (newApi.startsWith("file://")) {
            newApi = "clan://localhost/" + newApi.substring("file://".length());
        } else if (newApi.startsWith("./")) {
            newApi = "clan://localhost/" + newApi.substring(2);
        }
        // 先把所有字段无条件落库，最后再回调。
        // 调用方（关于页 / 首页）在回调里会重启进程，若像旧实现那样先回调再存直播/EPG/代理，
        // 进程被 kill 之后这几项就丢了——表现为「只改直播源保存不成功」。
        Hawk.put(HawkConfig.LIVE_URL, newLive);
        if (!newLive.isEmpty()) {
            ArrayList<String> liveHistory = Hawk.get(HawkConfig.LIVE_HISTORY, new ArrayList<String>());
            if (!liveHistory.contains(newLive))
                liveHistory.add(0, newLive);
            if (liveHistory.size() > 20)
                liveHistory.remove(20);
            Hawk.put(HawkConfig.LIVE_HISTORY, liveHistory);
        }
        Hawk.put(HawkConfig.EPG_URL, newEPG);
        if (!newEPG.isEmpty()) {
            ArrayList<String> EPGHistory = Hawk.get(HawkConfig.EPG_HISTORY, new ArrayList<String>());
            if (!EPGHistory.contains(newEPG))
                EPGHistory.add(0, newEPG);
            if (EPGHistory.size() > 20)
                EPGHistory.remove(20);
            Hawk.put(HawkConfig.EPG_HISTORY, EPGHistory);
        }
        Hawk.put(HawkConfig.PROXY_SERVER, newProxyServer);

        // 点播配置地址：留空表示回退内置默认配置（删掉 key 而不是写入空串）
        if (newApi.isEmpty()) {
            Hawk.delete(HawkConfig.API_URL);
        } else {
            ArrayList<String> history = Hawk.get(HawkConfig.API_HISTORY, new ArrayList<String>());
            if (!history.contains(newApi))
                history.add(0, newApi);
            if (history.size() > 20)
                history.remove(20);
            Hawk.put(HawkConfig.API_HISTORY, history);
            Hawk.put(HawkConfig.API_URL, newApi);
        }

        // 保存后立刻清空配置/直播缓存：保证这次改完就是按新配置重新拉取，
        // 不用等缓存 TTL，也不会读到上一份列表
        com.github.tvbox.osc.util.ConfigCacheCleaner.clearAll();

        // 全部写完再通知调用方（可能重启进程）并关闭弹窗
        if (listener != null) {
            listener.onchange(newApi);
        }
        dismiss();
    }

    public void setOnListener(OnListener listener) {
        this.listener = listener;
    }

    OnListener listener = null;

    public interface OnListener {
        void onchange(String api);
    }
}
