package com.github.tvbox.osc.util;

import android.content.res.AssetManager;

import com.github.tvbox.osc.base.App;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Type;
import java.util.HashMap;

public class EpgUtil {

    private static volatile JsonObject epgDoc = null;
    /** 整体替换发布：后台线程建好新表再赋值，读方不会看到建一半的表 */
    private static volatile HashMap<String, JsonObject> epgHashMap = new HashMap<>();
    private static volatile boolean loading = false;

    /** 冷启动时调用：136K JSON 解析只在直播页用，不堵 Application.onCreate 主线程，后台预加载 */
    public static void init() {
        if (epgDoc != null || loading)
            return;
        loading = true;
        Thread t = new Thread(EpgUtil::load, "epg-init");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private static void load() {

        //credit by 龍
        try {
            AssetManager assetManager = App.getInstance().getAssets(); //获得assets资源管理器（assets中的文件无法直接访问，可以使用AssetManager访问）
            InputStreamReader inputStreamReader = new InputStreamReader(assetManager.open("epg_data.json"),"UTF-8"); //使用IO流读取json文件内容
            BufferedReader br = new BufferedReader(inputStreamReader);//使用字符高效流
            String line;
            StringBuilder builder = new StringBuilder();
            while ((line = br.readLine()) != null) {
                builder.append(line);
            }
            br.close();
            inputStreamReader.close();
            if (!builder.toString().isEmpty()) {
                JsonObject doc = new Gson().fromJson(builder.toString(), (Type) JsonObject.class);// 从builder中读取了json中的数据。
                HashMap<String, JsonObject> map = new HashMap<>();
                for (JsonElement opt : doc.get("epgs").getAsJsonArray()) {
                    JsonObject obj = (JsonObject) opt;
                    String name = obj.get("name").getAsString().trim();
                    String[] names = name.split(",");
                    for (String string : names) {
                        map.put(string, obj);
                    }
                }
                epgHashMap = map;
                epgDoc = doc;
            }

        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public static String[] getEpgInfo(String channelName) {
        try {
            HashMap<String, JsonObject> map = epgHashMap;
            if (map.containsKey(channelName)) {
                JsonObject obj = map.get(channelName);
                return new String[]{
                        obj.get("logo").getAsString(),
                        obj.get("epgid").getAsString()
                };
            }
        } catch (Exception ex) {
            ex.printStackTrace();
        }
        return null;
    }
}