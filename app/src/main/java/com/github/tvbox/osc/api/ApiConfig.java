package com.github.tvbox.osc.api;

import static com.github.tvbox.osc.util.RegexUtils.getPattern;
import android.app.Activity;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Base64;

import com.github.catvod.crawler.JarLoader;
import com.github.catvod.crawler.JsLoader;
import com.github.catvod.crawler.pyLoader;
import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.python.IPyLoader;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.IJKCode;
import com.github.tvbox.osc.bean.LiveChannelGroup;
import com.github.tvbox.osc.bean.ParseBean;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.ui.activity.HomeActivity;
import com.github.tvbox.osc.util.AES;
import com.github.tvbox.osc.util.AdBlocker;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.M3U8;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.VideoParseRuler;
import com.github.tvbox.osc.live.LiveRepository;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.lzy.okgo.OkGo;
import com.lzy.okgo.callback.AbsCallback;
import com.lzy.okgo.model.Response;
import com.orhanobut.hawk.Hawk;

import org.apache.commons.lang3.StringUtils;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.github.tvbox.osc.util.LOG;
/**
 * @author pj567
 * @date :2020/12/18
 * @description:
 */
public class ApiConfig {
    // 上游在此硬编码了三个远程直播源地址（iptv-api 仓库的 user_result.m3u）并在冷启动时
    // 静默下载覆盖本机缓存。本分支已整体移除：直播源只来自用户自己的配置。
    private static ApiConfig instance;
    private final LinkedHashMap<String, SourceBean> sourceBeanList;
    private volatile String configRevision = "";
    private SourceBean mHomeSource;
    private ParseBean mDefaultParse;
    private final List<ParseBean> parseBeanList;
    private List<String> vipParseFlags;
    private List<IJKCode> ijkCodes;
    private String spider = null;
    public String wallpaper = "";
    public JsonArray livePlayHeaders;
    private final SourceBean emptyHome = new SourceBean();

    private final JarLoader jarLoader = new JarLoader();
    private final JsLoader jsLoader = new JsLoader();
    private final IPyLoader pyLoader =  new pyLoader();
    private final String userAgent = App.DEFAULT_HTTP_UA;

    private final String requestAccept = "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8,application/signed-exchange;v=b3;q=0.9";

    private ApiConfig() {
        clearLoader();
        sourceBeanList = new LinkedHashMap<>();
        parseBeanList = new ArrayList<>();
    }

    public static ApiConfig get() {
        if (instance == null) {
            synchronized (ApiConfig.class) {
                if (instance == null) {
                    instance = new ApiConfig();
                }
            }
        }
        return instance;
    }

    public static String FindResult(String json, String configKey) {
        String content = json;
        try {
            if (AES.isJson(content)) return content;
            Pattern pattern = getPattern("[A-Za-z0]{8}\\*\\*");
            Matcher matcher = pattern.matcher(content);
            if (matcher.find()) {
                content = content.substring(content.indexOf(matcher.group()) + 10);
                content = new String(Base64.decode(content, Base64.DEFAULT));
            }
            if (content.startsWith("2423")) {
                String data = content.substring(content.indexOf("2324") + 4, content.length() - 26);
                content = new String(AES.toBytes(content)).toLowerCase();
                String key = AES.rightPadding(content.substring(content.indexOf("$#") + 2, content.indexOf("#$")), "0", 16);
                String iv = AES.rightPadding(content.substring(content.length() - 13), "0", 16);
                json = AES.CBC(data, key, iv);
            } else if (configKey != null && !AES.isJson(content)) {
                json = AES.ECB(content, configKey);
            } else {
                json = content;
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return json;
    }

    private static byte[] getImgJar(String body) {
        Pattern pattern = getPattern("[A-Za-z0]{8}\\*\\*");
        Matcher matcher = pattern.matcher(body);
        if (matcher.find()) {
            body = body.substring(body.indexOf(matcher.group()) + 10);
            return Base64.decode(body, Base64.DEFAULT);
        }
        return "".getBytes();
    }

    public void loadConfig(boolean useCache, LoadConfigCallback callback, Activity activity) {
        // Embedded Source : Update in Strings.xml if required
        // 出厂默认数据源：用户没填/清空时生效（app_source 保持空串，避免命中内置空配置）
        String apiUrl = com.github.tvbox.osc.util.Defaults.or(
                Hawk.get(HawkConfig.API_URL, ""), com.github.tvbox.osc.util.Defaults.CONFIG);
        if (apiUrl.isEmpty()) {
            callback.error("-1");
            return;
        }
        File cache = new File(App.getInstance().getFilesDir().getAbsolutePath() + "/" + MD5.encode(apiUrl));
        if (tryLoadEmbeddedDefaultConfig(apiUrl, cache, callback)) {
            return;
        }
        if (useCache && cache.exists()) {
            try {
                parseJson(apiUrl, cache);
                callback.success();
                return;
            } catch (Throwable th) {
                th.printStackTrace();
            }
        }
        String TempKey = null, configUrl = "", pk = ";pk;";
        if (apiUrl.contains(pk)) {
            String[] a = apiUrl.split(pk);
            // split 会丢弃尾部空串：地址以 ";pk;" 结尾时 a.length == 1，无 key
            TempKey = a.length > 1 ? a[1] : null;
            if (apiUrl.startsWith("clan")) {
                configUrl = clanToAddress(a[0]);
            } else if (apiUrl.startsWith("http")) {
                configUrl = a[0];
            } else {
                configUrl = "http://" + a[0];
            }
        } else if (apiUrl.startsWith("clan")) {
            configUrl = clanToAddress(apiUrl);
        } else if (!apiUrl.startsWith("http")) {
            configUrl = "http://" + apiUrl;
        } else {
            configUrl = apiUrl;
        }
        LOG.i("API URL : " + configUrl);
        String configKey = TempKey;
        OkGo.<String>get(configUrl)
                .headers("User-Agent", userAgent)
                .headers("Accept", requestAccept)
                .execute(new AbsCallback<String>() {
                    @Override
                    public void onSuccess(Response<String> response) {
                        try {
                            String json = response.body();
                            parseJson(apiUrl, json);
                            try {
                                File cacheDir = cache.getParentFile();
                                if (!cacheDir.exists())
                                    cacheDir.mkdirs();
                                if (cache.exists())
                                    cache.delete();
                                FileOutputStream fos = new FileOutputStream(cache);
                                fos.write(json.getBytes("UTF-8"));
                                fos.flush();
                                fos.close();
                            } catch (Throwable th) {
                                th.printStackTrace();
                            }
                            callback.success();
                        } catch (Throwable th) {
                            th.printStackTrace();
                            callback.error("解析配置失败");
                        }
                    }

                    @Override
                    public void onError(Response<String> response) {
                        super.onError(response);
                        if (cache.exists()) {
                            try {
                                parseJson(apiUrl, cache);
                                callback.success();
                                return;
                            } catch (Throwable th) {
                                th.printStackTrace();
                            }
                        }
                        callback.error("拉取配置失败\n" + (response.getException() != null ? response.getException().getMessage() : ""));
                    }

                    public String convertResponse(okhttp3.Response response) throws Throwable {
                        String result = "";
                        if (response.body() == null) {
                            result = "";
                        } else {
                            result = FindResult(response.body().string(), configKey);
                        }
                        if (apiUrl.startsWith("clan")) {
                            result = clanContentFix(clanToAddress(apiUrl), result);
                        }
                        result = fixContentPath(apiUrl, result);
                        return result;
                    }
                });
    }

    private boolean tryLoadEmbeddedDefaultConfig(String apiUrl, File cache, LoadConfigCallback callback) {
        if (!isEmbeddedDefaultApi(apiUrl)) {
            return false;
        }
        try {
            String json = readRawText(R.raw.default_config_fast);
            if (TextUtils.isEmpty(json)) {
                return false;
            }
            json = fixContentPath(apiUrl, json);
            parseJson(apiUrl, json);
            writeConfigCache(cache, json);
            callback.success();
            return true;
        } catch (Throwable th) {
            LOG.e("Embedded default config load failed: " + th.getMessage());
            return false;
        }
    }

    private boolean isEmbeddedDefaultApi(String apiUrl) {
        String defaultApiUrl = HomeActivity.getRes().getString(R.string.app_source);
        return !TextUtils.isEmpty(apiUrl) && apiUrl.trim().equals(defaultApiUrl.trim());
    }

    private String readRawText(int rawResId) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (InputStream inputStream = App.getInstance().getResources().openRawResource(rawResId);
             BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, "UTF-8"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    private void writeConfigCache(File cache, String json) {
        try {
            File cacheDir = cache.getParentFile();
            if (cacheDir != null && !cacheDir.exists()) {
                cacheDir.mkdirs();
            }
            if (cache.exists()) {
                cache.delete();
            }
            try (FileOutputStream fos = new FileOutputStream(cache)) {
                fos.write(json.getBytes("UTF-8"));
                fos.flush();
            }
        } catch (Throwable th) {
            LOG.e("Embedded default config cache write failed: " + th.getMessage());
        }
    }

    public void loadJar(boolean useCache, String spider, LoadConfigCallback callback) {
        String[] urls = spider.split(";md5;");
        String jarUrl = urls[0];
        String md5 = urls.length > 1 ? urls[1].trim() : "";
        File cache = new File(App.getInstance().getFilesDir().getAbsolutePath() + "/csp/"+MD5.string2MD5(jarUrl)+".jar");
        if (!md5.isEmpty() || useCache) {
            if (cache.exists() && (useCache || MD5.getFileMd5(cache).equalsIgnoreCase(md5))) {
                if (jarLoader.load(cache.getAbsolutePath())) {
                    callback.success();
                    return;
                } else {
                    LOG.e("Jar cache load failed, fallback to network: " + cache.getAbsolutePath());
                }
            }
        }else {
            if (Boolean.parseBoolean(jarCache) && cache.exists() && !FileUtils.isWeekAgo(cache)) {
                if (jarLoader.load(cache.getAbsolutePath())) {
                    callback.success();
                    return;
                }
            }
        }

        boolean isJarInImg = jarUrl.startsWith("img+");
        jarUrl = jarUrl.replace("img+", "");
        OkGo.<File>get(jarUrl)
                .headers("User-Agent", userAgent)
                .headers("Accept", requestAccept)
                .execute(new AbsCallback<File>() {

                    @Override
                    public File convertResponse(okhttp3.Response response){
                        File cacheDir = cache.getParentFile();
                        assert cacheDir != null;
                        if (!cacheDir.exists()) cacheDir.mkdirs();
                        if (cache.exists()) {
                            cache.setWritable(true, false);
                            cache.delete();
                        }
                        // 3. 使用 try-with-resources 确保流关闭
                        assert response.body() != null;
                        try (FileOutputStream fos = new FileOutputStream(cache)) {
                            if (isJarInImg) {
                                String respData = response.body().string();
                                LOG.i("echo---jar Response: " + respData);
                                byte[] imgJar = getImgJar(respData);
                                if (imgJar == null || imgJar.length == 0) {
                                    LOG.e("echo---Generated JAR data is empty");
                                    callback.error("JAR data is empty");
                                }
                                fos.write(imgJar);
                            } else {
                                // 使用流式传输避免内存溢出
                                InputStream inputStream = response.body().byteStream();
                                byte[] buffer = new byte[4096];
                                int bytesRead;
                                while ((bytesRead = inputStream.read(buffer)) != -1) {
                                    fos.write(buffer, 0, bytesRead);
                                }
                            }
                            fos.flush();
                        } catch (IOException e) {
                            return null;
                        }
                        cache.setReadable(true, false);
                        cache.setWritable(false, false);
                        cache.setExecutable(false, false);
                        return cache;
                    }

                    @Override
                    public void onSuccess(Response<File> response) {
                        File file = response.body();
                        if (file != null && file.exists()) {
                            // 配置里声明的 md5 此前只用于判断本地缓存能否复用，
                            // 新下载的 jar 一律无条件加载——等于把"谁能控制这条响应"
                            // 直接等同于"谁能在用户电视上执行任意代码"。
                            // 声明了 md5 就必须匹配，否则删除并放弃加载。
                            if (!md5.isEmpty()) {
                                String actual = MD5.getFileMd5(file);
                                if (!md5.equalsIgnoreCase(actual)) {
                                    LOG.e("Jar md5 mismatch, refuse to load. expected="
                                            + md5 + " actual=" + actual);
                                    //noinspection ResultOfMethodCallIgnored
                                    file.delete();
                                    callback.error("jar 校验失败，已拒绝加载");
                                    return;
                                }
                            }
                            try {
                                if (jarLoader.load(file.getAbsolutePath())) {
                                    callback.success();
                                } else {
                                    LOG.e("echo---jar Loader returned false");
                                    callback.error("从网络上加载jar写入缓存后加载失败");
                                }
                            } catch (Exception e) {
                                LOG.e("echo---jar Loader threw exception: " + e.getMessage());
                                callback.error("JAR加载异常: " + e.getMessage());
                            }
                        } else {
                            LOG.e("echo---jar File not found");
                            callback.error("从网络上加载jar地址字节数据为空");
                        }
                    }

                    @Override
                    public void onError(Response<File> response) {
                        Throwable ex = response.getException();
                        if (ex != null) {
                            LOG.i("echo---jar Request failed: " + ex.getMessage());
                        }
                        if(cache.exists())jarLoader.load(cache.getAbsolutePath());
                        callback.error(ex != null ? "从网络上加载jar失败：" + ex.getMessage() : "未知网络错误");
                    }
                });
    }

    private void parseJson(String apiUrl, File f) throws Throwable {
        LOG.i("从本地缓存加载 " + f.getAbsolutePath());
        BufferedReader bReader = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String s = "";
        while ((s = bReader.readLine()) != null) {
            sb.append(s + "\n");
        }
        bReader.close();
        parseJson(apiUrl, sb.toString());
    }

    private static  String jarCache ="true";
    private void parseJson(String apiUrl, String jsonStr) {
//        pyLoader.setConfig(jsonStr);
        JsonObject infoJson = new Gson().fromJson(jsonStr, JsonObject.class);
        // 配置顶层为 null/空时按空配置处理，不让整份解析在这里空指针中断
        if (infoJson == null) infoJson = new JsonObject();
        configRevision = MD5.encode(jsonStr);
        sourceBeanList.clear();
        mHomeSource = null;
        mDefaultParse = null;
        jarCache = DefaultConfig.safeJsonString(infoJson, "jarCache", "true");
        // spider
        spider = DefaultConfig.safeJsonString(infoJson, "spider", "");
        // wallpaper
        wallpaper = DefaultConfig.safeJsonString(infoJson, "wallpaper", "");
        // 直播播放请求头
        // 类型不是数组时按无直播请求头处理，不能拖垮整份配置（与 sites/parses 的防护一致）
        livePlayHeaders = infoJson.has("livePlayHeaders") && infoJson.get("livePlayHeaders").isJsonArray()
                ? infoJson.getAsJsonArray("livePlayHeaders") : new JsonArray();
        // 远端站点源
        SourceBean firstSite = null;
        SourceBean defaultMovieSite = null;
        // 配置缺 sites 字段时按空数组处理，不让整份配置解析失败
        JsonArray sites = null;
        if (infoJson.has("video") && infoJson.get("video").isJsonObject()) {
            JsonObject video = infoJson.getAsJsonObject("video");
            if (video.has("sites") && video.get("sites").isJsonArray()) sites = video.getAsJsonArray("sites");
        }
        if (sites == null && infoJson.has("sites") && infoJson.get("sites").isJsonArray()) {
            sites = infoJson.get("sites").getAsJsonArray();
        }
        if (sites == null) sites = new JsonArray();
        int siteSkipped = 0;
        java.util.List<String> siteSkippedKeys = new java.util.ArrayList<>();
        for (JsonElement opt : sites) {
            // 逐条隔离：一条坏站（缺 key/type、字段类型不对）不能让整份配置解析失败
            SourceBean sb = new SourceBean();
            try {
            JsonObject obj = (JsonObject) opt;
            String siteKey = obj.get("key").getAsString().trim();
            sb.setKey(siteKey);
            sb.setName(obj.has("name")?obj.get("name").getAsString().trim():siteKey);
            sb.setType(obj.get("type").getAsInt());
            sb.setApi(obj.get("api").getAsString().trim());
            sb.setSearchable(DefaultConfig.safeJsonInt(obj, "searchable", 1));
            sb.setQuickSearch(DefaultConfig.safeJsonInt(obj, "quickSearch", 1));
            if(siteKey.startsWith("py_")){
                sb.setFilterable(1);
            }else {
                sb.setFilterable(DefaultConfig.safeJsonInt(obj, "filterable", 1));
            }
            sb.setHide(DefaultConfig.safeJsonInt(obj, "hide", 0));
            sb.setPlayerUrl(DefaultConfig.safeJsonString(obj, "playUrl", ""));
            sb.setExt(DefaultConfig.safeJsonString(obj, "ext", ""));
            sb.setJar(DefaultConfig.safeJsonString(obj, "jar", ""));
            sb.setPlayerType(DefaultConfig.safeJsonInt(obj, "playerType", -1));
            sb.setCategories(DefaultConfig.safeJsonStringList(obj, "categories"));
            sb.setClickSelector(DefaultConfig.safeJsonString(obj, "click", ""));
            sb.setStyle(DefaultConfig.safeJsonString(obj, "style", ""));
            // 内容安全：已知投毒/不可信站点直接跳过（随上游 v1.0.24 引入）
            if (com.github.tvbox.osc.util.ContentSafetyFilter.isBlockedSourceKey(siteKey)) {
                continue;
            }
            if (firstSite == null && sb.getHide() == 0)
                firstSite = sb;
            if (defaultMovieSite == null && sb.getHide() == 0 && "电影天堂".equals(sb.getName()))
                defaultMovieSite = sb;
            sourceBeanList.put(siteKey, sb);
            } catch (Throwable badSite) {
                // 只跳过这一个站，继续解析剩下的；日志留 key 和原因便于排查
                siteSkipped++;
                String badKey = "";
                try {
                    if (opt != null && opt.isJsonObject() && opt.getAsJsonObject().has("key")) {
                        badKey = opt.getAsJsonObject().get("key").getAsString();
                    }
                } catch (Throwable ignored) {
                }
                siteSkippedKeys.add(badKey == null || badKey.isEmpty() ? "<无 key>" : badKey);
                LOG.e("parseJson: 跳过坏站点 key=" + badKey + " 原因=" + badSite);
            }
        }
        if (siteSkipped > 0) {
            LOG.e("parseJson: 共 " + sites.size() + " 个站点，跳过 " + siteSkipped
                    + " 个坏站点：" + siteSkippedKeys);
        }
        if (sourceBeanList != null && sourceBeanList.size() > 0) {
            String home = Hawk.get(HawkConfig.HOME_API, "");
            SourceBean sh = getSource(home);
            if (sh == null || sh.getHide() == 1) {
                setSourceBean(defaultMovieSite != null ? defaultMovieSite : firstSite);
            } else {
                setSourceBean(sh);
            }
        }
        // 需要使用vip解析的flag
        vipParseFlags = DefaultConfig.safeJsonStringList(infoJson, "flags");
        // 解析地址
        parseBeanList.clear();
        if (infoJson.has("parses") && infoJson.get("parses").isJsonArray()) {
            JsonArray parses = infoJson.get("parses").getAsJsonArray();
            int parseSkipped = 0;
            for (JsonElement opt : parses) {
                try {
                    JsonObject obj = (JsonObject) opt;
                    ParseBean pb = new ParseBean();
                    pb.setName(obj.get("name").getAsString().trim());
                    pb.setUrl(obj.get("url").getAsString().trim());
                    String ext = obj.has("ext") ? obj.get("ext").getAsJsonObject().toString() : "";
                    pb.setExt(ext);
                    pb.setType(DefaultConfig.safeJsonInt(obj, "type", 0));
                    parseBeanList.add(pb);
                } catch (Throwable badParse) {
                    // 一条坏解析（缺 name/url、字段类型不对）只跳过这一条，不拖垮整份配置
                    parseSkipped++;
                    LOG.e("parseJson: 跳过坏解析 原因=" + badParse);
                }
            }
            if (parseSkipped > 0) {
                LOG.e("parseJson: 共 " + parses.size() + " 个解析，跳过 " + parseSkipped + " 个坏解析");
            }
            if(!parseBeanList.isEmpty()){
                addSuperParse();
            }
        }
        // 获取默认解析
        if (parseBeanList != null && parseBeanList.size() > 0) {
            String defaultParse = Hawk.get(HawkConfig.DEFAULT_PARSE, "");
            if (!TextUtils.isEmpty(defaultParse))
                for (ParseBean pb : parseBeanList) {
                    if (pb.getName().equals(defaultParse))
                        setDefaultParse(pb);
                }
            if (mDefaultParse == null)
                setDefaultParse(parseBeanList.get(0));
        }

        // 直播：内置源固化（见 LiveRepository），不再读写用户自定义的 LIVE_URL / LIVE_HISTORY；
        // 配置 JSON 自带的 lives 作为额外来源合并，下载失败时回退到内置源。
        String epgURL  = com.github.tvbox.osc.util.Defaults.or(
                Hawk.get(HawkConfig.EPG_URL, ""), com.github.tvbox.osc.util.Defaults.EPG);
        JsonArray configInlineLives = null;
        String configLiveUrl = null;
        try {
            if (infoJson.has("lives") && infoJson.get("lives").isJsonArray() && infoJson.get("lives").getAsJsonArray().size() > 0) {
                JsonArray livesArray = infoJson.get("lives").getAsJsonArray();
                JsonObject livesOBJ = livesArray.get(0).getAsJsonObject();
                String lives = livesOBJ.toString();
                int index = lives.indexOf("proxy://");
                if (index != -1) {
                    int endIndex = lives.lastIndexOf("\"");
                    String url = lives.substring(index, endIndex);
                    url = DefaultConfig.checkReplaceProxy(url);

                    //clan
                    String extUrl = Uri.parse(url).getQueryParameter("ext");
                    if (extUrl != null && !extUrl.isEmpty()) {
                        String extUrlFix;
                        if (extUrl.startsWith("http") || extUrl.startsWith("clan://")) {
                            extUrlFix = extUrl;
                        } else {
                            extUrlFix = new String(Base64.decode(extUrl, Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP), "UTF-8");
                        }
                        if (extUrlFix.startsWith("clan://")) {
                            extUrlFix = clanContentFix(clanToAddress(apiUrl), extUrlFix);
                        }
                        LOG.i("Config live URL detected");
                        configLiveUrl = extUrlFix;
                    }

                    // takagen99 : Getting EPG URL from File Config & put into Settings
                    if (livesOBJ.has("epg")) {
                        String epg = livesOBJ.get("epg").getAsString();
                        LOG.i("EPG URL : " + epg);
                        putEPGHistory(epg);
                        // Overwrite with EPG URL from Settings
                        if (StringUtils.isBlank(epgURL)) {
                            Hawk.put(HawkConfig.EPG_URL, epg);
                        } else {
                            Hawk.put(HawkConfig.EPG_URL, epgURL);
                        }
                    }
                } else if (!lives.contains("type")) {
                    // 原生 lives 格式（group / channels / urls）
                    configInlineLives = livesArray;
                } else {
                    JsonObject fengMiLives = livesOBJ;
                    // Keep the app-level live player default. Some subscriptions carry
                    // playerType values that would otherwise override the system player.
                    String type = fengMiLives.get("type").getAsString();
                    if (type.equals("0")) {
                        String url = fengMiLives.get("url").getAsString();

                        // takagen99 : Getting EPG URL from File Config & put into Settings
                        if (fengMiLives.has("epg")) {
                            String epg = fengMiLives.get("epg").getAsString();
                            LOG.i("EPG URL : " + epg);
                            putEPGHistory(epg);
                            // Overwrite with EPG URL from Settings
                            if (StringUtils.isBlank(epgURL)) {
                                Hawk.put(HawkConfig.EPG_URL, epg);
                            } else {
                                Hawk.put(HawkConfig.EPG_URL, epgURL);
                            }
                        }

                        if (url.startsWith("http")) {
                            LOG.i("Config live URL detected");
                            configLiveUrl = url;
                        }
                    }
                }
            }
        } catch (Throwable th) {
            th.printStackTrace();
        }
        LiveRepository.get().setConfigLives(configInlineLives, configLiveUrl);

        // Video parse rule for host
        if (infoJson.has("rules")) try {
            VideoParseRuler.clearRule();
            for(JsonElement oneHostRule : infoJson.getAsJsonArray("rules")) {
                JsonObject obj = (JsonObject) oneHostRule;
                //嗅探过滤规则
                if (obj.has("host")) {
                    String host = obj.get("host").getAsString();
                    if (obj.has("rule")) {
                        JsonArray ruleJsonArr = obj.getAsJsonArray("rule");
                        ArrayList<String> rule = new ArrayList<>();
                        for (JsonElement one : ruleJsonArr) {
                            String oneRule = one.getAsString();
                            rule.add(oneRule);
                        }
                        if (rule.size() > 0) {
                            VideoParseRuler.addHostRule(host, rule);
                        }
                    }
                    if (obj.has("filter")) {
                        JsonArray filterJsonArr = obj.getAsJsonArray("filter");
                        ArrayList<String> filter = new ArrayList<>();
                        for (JsonElement one : filterJsonArr) {
                            String oneFilter = one.getAsString();
                            filter.add(oneFilter);
                        }
                        if (filter.size() > 0) {
                            VideoParseRuler.addHostFilter(host, filter);
                        }
                    }
                }
                //广告过滤规则
                if (obj.has("hosts") && obj.has("regex")) {
                    ArrayList<String> rule = new ArrayList<>();
                    ArrayList<String> ads = new ArrayList<>();
                    JsonArray regexArray = obj.getAsJsonArray("regex");
                    for (JsonElement one : regexArray) {
                        String regex = one.getAsString();
                        if (M3U8.isAd(regex)) ads.add(regex);
                        else rule.add(regex);
                    }
                    JsonArray array = obj.getAsJsonArray("hosts");
                    for (JsonElement one : array) {
                        String host = one.getAsString();
                        VideoParseRuler.addHostRule(host, rule);
                        VideoParseRuler.addHostRegex(host, ads);
                    }
                }
                //嗅探脚本规则 如 click
                if (obj.has("hosts") && obj.has("script")) {
                    ArrayList<String> scripts = new ArrayList<>();
                    JsonArray scriptArray = obj.getAsJsonArray("script");
                    for (JsonElement one : scriptArray) {
                        String script = one.getAsString();
                        scripts.add(script);
                    }
                    JsonArray array = obj.getAsJsonArray("hosts");
                    for (JsonElement one : array) {
                        String host = one.getAsString();
                        VideoParseRuler.addHostScript(host, scripts);
                    }
                }
            }
        } catch (Throwable th) {
            // 规则只是锦上添花，解析失败不能影响整份配置加载
            LOG.e("parse rules failed: " + th.getMessage());
        }

        String defaultIJKADS = "{\"ijk\":[{\"options\":[{\"name\":\"opensles\",\"category\":4,\"value\":\"0\"},{\"name\":\"overlay-format\",\"category\":4,\"value\":\"842225234\"},{\"name\":\"framedrop\",\"category\":4,\"value\":\"0\"},{\"name\":\"soundtouch\",\"category\":4,\"value\":\"1\"},{\"name\":\"start-on-prepared\",\"category\":4,\"value\":\"1\"},{\"name\":\"http-detect-rangeupport\",\"category\":1,\"value\":\"0\"},{\"name\":\"fflags\",\"category\":1,\"value\":\"fastseek\"},{\"name\":\"skip_loop_filter\",\"category\":2,\"value\":\"48\"},{\"name\":\"reconnect\",\"category\":4,\"value\":\"1\"},{\"name\":\"enable-accurate-seek\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec-auto-rotate\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec-handle-resolution-change\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec-hevc\",\"category\":4,\"value\":\"0\"},{\"name\":\"dns_cache_timeout\",\"category\":1,\"value\":\"600000000\"}],\"group\":\"软解码\"},{\"options\":[{\"name\":\"opensles\",\"category\":4,\"value\":\"0\"},{\"name\":\"overlay-format\",\"category\":4,\"value\":\"842225234\"},{\"name\":\"framedrop\",\"category\":4,\"value\":\"0\"},{\"name\":\"soundtouch\",\"category\":4,\"value\":\"1\"},{\"name\":\"start-on-prepared\",\"category\":4,\"value\":\"1\"},{\"name\":\"http-detect-rangeupport\",\"category\":1,\"value\":\"0\"},{\"name\":\"fflags\",\"category\":1,\"value\":\"fastseek\"},{\"name\":\"skip_loop_filter\",\"category\":2,\"value\":\"48\"},{\"name\":\"reconnect\",\"category\":4,\"value\":\"1\"},{\"name\":\"enable-accurate-seek\",\"category\":4,\"value\":\"0\"},{\"name\":\"mediacodec\",\"category\":4,\"value\":\"1\"},{\"name\":\"mediacodec-auto-rotate\",\"category\":4,\"value\":\"1\"},{\"name\":\"mediacodec-handle-resolution-change\",\"category\":4,\"value\":\"1\"},{\"name\":\"mediacodec-hevc\",\"category\":4,\"value\":\"1\"},{\"name\":\"dns_cache_timeout\",\"category\":1,\"value\":\"600000000\"}],\"group\":\"硬解码\"}],\"ads\":[\"mimg.0c1q0l.cn\",\"www.googletagmanager.com\",\"www.google-analytics.com\",\"mc.usihnbcq.cn\",\"mg.g1mm3d.cn\",\"mscs.svaeuzh.cn\",\"cnzz.hhttm.top\",\"tp.vinuxhome.com\",\"cnzz.mmstat.com\",\"www.baihuillq.com\",\"s23.cnzz.com\",\"z3.cnzz.com\",\"c.cnzz.com\",\"stj.v1vo.top\",\"z12.cnzz.com\",\"img.mosflower.cn\",\"tips.gamevvip.com\",\"ehwe.yhdtns.com\",\"xdn.cqqc3.com\",\"www.jixunkyy.cn\",\"sp.chemacid.cn\",\"hm.baidu.com\",\"s9.cnzz.com\",\"z6.cnzz.com\",\"um.cavuc.com\",\"mav.mavuz.com\",\"wofwk.aoidf3.com\",\"z5.cnzz.com\",\"xc.hubeijieshikj.cn\",\"tj.tianwenhu.com\",\"xg.gars57.cn\",\"k.jinxiuzhilv.com\",\"cdn.bootcss.com\",\"ppl.xunzhuo123.com\",\"xomk.jiangjunmh.top\",\"img.xunzhuo123.com\",\"z1.cnzz.com\",\"s13.cnzz.com\",\"xg.huataisangao.cn\",\"z7.cnzz.com\",\"xg.huataisangao.cn\",\"z2.cnzz.com\",\"s96.cnzz.com\",\"q11.cnzz.com\",\"thy.dacedsfa.cn\",\"xg.whsbpw.cn\",\"s19.cnzz.com\",\"z8.cnzz.com\",\"s4.cnzz.com\",\"f5w.as12df.top\",\"ae01.alicdn.com\",\"www.92424.cn\",\"k.wudejia.com\",\"vivovip.mmszxc.top\",\"qiu.xixiqiu.com\",\"cdnjs.hnfenxun.com\",\"cms.qdwght.com\"]}";
        JsonObject defaultJson = new Gson().fromJson(defaultIJKADS, JsonObject.class);
        // 广告地址
        if(AdBlocker.isEmpty()){
            //默认广告拦截
            for (JsonElement host : defaultJson.getAsJsonArray("ads")) {
                AdBlocker.addAdHost(host.getAsString());
            }
            //追加的广告拦截
            if(infoJson.has("ads") && infoJson.get("ads").isJsonArray()){
                for (JsonElement host : infoJson.getAsJsonArray("ads")) {
                    try {
                        if(!AdBlocker.hasHost(host.getAsString())){
                            AdBlocker.addAdHost(host.getAsString());
                        }
                    } catch (Throwable badAd) {
                        // 非字符串的 ads 条目直接跳过
                        LOG.e("parseJson: 跳过坏广告条目 原因=" + badAd);
                    }
                }
            }
        }
        // IJK解码配置
        if (ijkCodes == null) {
            ijkCodes = new ArrayList<>();
            boolean foundOldSelect = false;
            String ijkCodec = Hawk.get(HawkConfig.IJK_CODEC, "");
            JsonArray ijkJsonArray = (infoJson.has("ijk") && infoJson.get("ijk").isJsonArray()) ? infoJson.get("ijk").getAsJsonArray() : defaultJson.get("ijk").getAsJsonArray();
            for (JsonElement opt : ijkJsonArray) {
                try {
                    JsonObject obj = (JsonObject) opt;
                    String name = obj.get("group").getAsString();
                    LinkedHashMap<String, String> baseOpt = new LinkedHashMap<>();
                    for (JsonElement cfg : obj.get("options").getAsJsonArray()) {
                        JsonObject cObj = (JsonObject) cfg;
                        String key = cObj.get("category").getAsString() + "|" + cObj.get("name").getAsString();
                        String val = cObj.get("value").getAsString();
                        baseOpt.put(key, val);
                    }
                    IJKCode codec = new IJKCode();
                    codec.setName(name);
                    codec.setOption(baseOpt);
                    if (name.equals(ijkCodec) || TextUtils.isEmpty(ijkCodec)) {
                        codec.selected(true);
                        ijkCodec = name;
                        foundOldSelect = true;
                    } else {
                        codec.selected(false);
                    }
                    ijkCodes.add(codec);
                } catch (Throwable badIjk) {
                    // 一条坏 ijk 组（缺 group/options、字段类型不对）只跳过这一组
                    LOG.e("parseJson: 跳过坏 ijk 组 原因=" + badIjk);
                }
            }
            if (!foundOldSelect && ijkCodes.size() > 0) {
                ijkCodes.get(0).selected(true);
            }
        }
    }

    public static void putEPGHistory(String url) {
        if (!url.isEmpty()) {
            ArrayList<String> epgHistory = Hawk.get(HawkConfig.EPG_HISTORY, new ArrayList<String>());
            if (!epgHistory.contains(url))
                epgHistory.add(0, url);
            if (epgHistory.size() > 20)
                epgHistory.remove(20);
            Hawk.put(HawkConfig.EPG_HISTORY, epgHistory);
        }
    }

    public String getSpider() {
        return spider;
    }

    public Spider getCSP(SourceBean sourceBean) {
        if (sourceBean.getApi().endsWith(".js") || sourceBean.getApi().contains(".js?")){
            return jsLoader.getSpider(sourceBean.getKey(), sourceBean.getApi(), sourceBean.getExt(), sourceBean.getJar());
        }else if (sourceBean.getApi().contains(".py")) {
            return pyLoader.getSpider(sourceBean.getKey(), sourceBean.getApi(), sourceBean.getExt());
        } else {
            return jarLoader.getSpider(sourceBean.getKey(), sourceBean.getApi(), sourceBean.getExt(), sourceBean.getJar());
        }
    }

    public Spider getPyCSP(String url) {
        return pyLoader.getSpider(MD5.string2MD5(url), url, "");
    }
	
    public Object[] proxyLocal(Map<String,String> param) {
        if ("js".equals(param.get("do"))) {
            return jsLoader.proxyInvoke(param);
        }
        SourceBean sourceBean = ApiConfig.get().getHomeSourceBean(); 
        String apiString = sourceBean.getApi();
        return apiString.contains(".py") ? pyLoader.proxyInvoke(param) : jarLoader.proxyInvoke(param);
    }

    public JSONObject jsonExt(String key, LinkedHashMap<String, String> jxs, String url) {
        return jarLoader.jsonExt(key, jxs, url);
    }

    public JSONObject jsonExtMix(String flag, String key, String name, LinkedHashMap<String, HashMap<String, String>> jxs, String url) {
        return jarLoader.jsonExtMix(flag, key, name, jxs, url);
    }

    public interface LoadConfigCallback {
        void success();

        void retry();

        void error(String msg);
    }

    public interface FastParseCallback {
        void success(boolean parse, String url, Map<String, String> header);

        void fail(int code, String msg);
    }

    public SourceBean getSource(String key) {
        if (!sourceBeanList.containsKey(key))
            return null;
        return sourceBeanList.get(key);
    }

    public void setSourceBean(SourceBean sourceBean) {
        // 全隐藏/可见站全被过滤时 firstSite 为 null：保留空 home（getHomeSourceBean 有 emptyHome 兜底），
        // 不能在这里 getKey() 空指针中断整份配置解析
        if (sourceBean == null) return;
        this.mHomeSource = sourceBean;
        Hawk.put(HawkConfig.HOME_API, sourceBean.getKey());
    }

    public void setDefaultParse(ParseBean parseBean) {
        if (this.mDefaultParse != null)
            this.mDefaultParse.setDefault(false);
        this.mDefaultParse = parseBean;
        Hawk.put(HawkConfig.DEFAULT_PARSE, parseBean.getName());
        parseBean.setDefault(true);
    }

    public ParseBean getDefaultParse() {
        return mDefaultParse;
    }

    public List<SourceBean> getSourceBeanList() {
        return new ArrayList<>(sourceBeanList.values());
    }

    /** 当前已加载配置的内容标识；同地址更新配置时用于隔离首页分类缓存。 */
    public String getConfigRevision() {
        return configRevision;
    }

    public List<ParseBean> getParseBeanList() {
        return parseBeanList;
    }

    public List<String> getVipParseFlags() {
        return vipParseFlags;
    }

    public SourceBean getHomeSourceBean() {
        return mHomeSource == null ? emptyHome : mHomeSource;
    }

    /** 直播频道列表，由 LiveRepository 在后台加载；进入直播前请用 LiveRepository.load 等待加载完成 */
    public List<LiveChannelGroup> getChannelGroupList() {
        return LiveRepository.get().getGroups();
    }

    public List<IJKCode> getIjkCodes() {
        return ijkCodes;
    }

    public IJKCode getCurrentIJKCode() {
        String codeName = Hawk.get(HawkConfig.IJK_CODEC, "");
        return getIJKCodec(codeName);
    }

    public IJKCode getIJKCodec(String name) {
        // 配置里没带 ijk、或解析失败时列表可能是空的：
        // 此时返回一个空 IJKCode，IjkmPlayer 那边 option 为 null 会跳过、只用内置默认参数
        if (ijkCodes == null || ijkCodes.isEmpty()) {
            return new IJKCode();
        }
        for (IJKCode code : ijkCodes) {
            if (name != null && name.equals(code.getName()))
                return code;
        }
        return ijkCodes.get(0);
    }

    public JsonArray getLivePlayHeaders() {
        return livePlayHeaders;
    }

    String clanToAddress(String lanLink) {
        if (lanLink.startsWith("clan://localhost/")) {
            return lanLink.replace("clan://localhost/", ControlManager.get().getAddress(true) + "file/");
        } else {
            String link = lanLink.substring(7);
            int end = link.indexOf('/');
            if (end < 0) {
                // 畸形 clan 地址（无路径分隔符）：直接返回原串，避免 substring 越界崩溃
                return lanLink;
            }
            return "http://" + link.substring(0, end) + "/file/" + link.substring(end + 1);
        }
    }

    String clanContentFix(String lanLink, String content) {
        String fix = lanLink.substring(0, lanLink.indexOf("/file/") + 6);
        return content.replace("clan://", fix);
    }

    String fixContentPath(String url, String content) {
        if (content.contains("\"./")) {
            url=url.replace("file://","clan://localhost/");
            if (!url.startsWith("http") && !url.startsWith("clan://")) {
                url = "http://" + url;
            }
            if (url.startsWith("clan://")) url = clanToAddress(url);
            content = content.replace("./", url.substring(0, url.lastIndexOf("/") + 1));
        }
        return content;
    }

    public void clearJarLoader()
    {
        jarLoader.clear();
    }
    private void addSuperParse(){
        ParseBean superPb = new ParseBean();
        superPb.setName("超级解析");
        superPb.setUrl("SuperParse");
        superPb.setExt("");
        superPb.setType(4);
        parseBeanList.add(0, superPb);
    }
    public void clearLoader(){
        jarLoader.clear();
        pyLoader.clear();
        jsLoader.clear();
    }
    String miTV(String url) {
        if (url.startsWith("p") || url.startsWith("mitv")) {

        }
        return url;
    }

}
