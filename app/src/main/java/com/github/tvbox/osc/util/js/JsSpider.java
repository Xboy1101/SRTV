package com.github.tvbox.osc.util.js;

import android.content.Context;
import android.text.TextUtils;
import android.util.Base64;
import com.github.catvod.crawler.Spider;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.MD5;

import com.whl.quickjs.wrapper.Function;
import com.whl.quickjs.wrapper.JSArray;

import com.whl.quickjs.wrapper.JSCallFunction;
import com.whl.quickjs.wrapper.JSObject;
import com.whl.quickjs.wrapper.JSUtils;
import com.whl.quickjs.wrapper.QuickJSContext;
import com.whl.quickjs.wrapper.UriUtil;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;


public class JsSpider extends Spider {

    private final ExecutorService executor;
    private final Class<?> dex;
    private QuickJSContext ctx;
    private JSObject jsObject;
    private final String key;
    private final String api;
    private boolean cat;
    private volatile Global global;
    /** destroy() 已调用：之后 call() 不再提交，重复 destroy() 直接返回。 */
    private volatile boolean destroyed = false;
    /** 连续排队超时次数；归零条件见 call() 成功起跑处。 */
    private final AtomicInteger consecutiveQueueTimeouts = new AtomicInteger(0);
    /** 连续排队超时达到阈值即判定实例已死（J9），JsLoader 下次 getSpider 时丢弃重建。 */
    private volatile boolean dead = false;
    /** 连续排队超时多少次判定实例已死。cancel(true) 中断不了正在执行的 QuickJS，计数是唯一的熔断。 */
    private static final int QUEUE_TIMEOUT_DEAD_THRESHOLD = 3;

    /**
     * 标记「当前线程就是本 spider 的 JS 线程」。
     * QuickJSContext 非线程安全，所有 JS 执行都必须在这个单线程上；
     * 判断它是为了在 JS 回调里重入 call() 时不去等自己（否则必然自死锁）。
     * 必须是实例级：static ThreadLocal 会把 A 源 JS 线程的标记误认到 B 源 spider 上，
     * 导致在 A 的线程上执行 B 的 QuickJSContext。
     */
    private volatile Thread jsThread;

    public JsSpider(String key, String api, Class<?> cls) throws Exception {
        this.key = "J" + MD5.encode(key);
        // 单线程 + 线程工厂：线程对象本身就是 JS 线程的身份标识，
        // 之后由 Global 提交回来的 JS 回调也在同一线程上执行。
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "js-spider-" + Math.floorMod(key.hashCode(), 1000));
            t.setDaemon(true);
            jsThread = t;
            return t;
        });
        this.api = api;
        this.dex = cls;
        initializeJS();
    }
    public void cancelByTag() {
        Connect.cancelByTag("js_okhttp_tag");
    }

    private void submit(Runnable runnable) {
        executor.submit(runnable);
    }

    private <T> Future<T> submit(Callable<T> callable) {
        return executor.submit(callable);
    }

    /**
     * 单次 JS 调用的等待上限。取值沿用 SourceFetcher 的网络超时量级
     * （连接 2800ms + 读 3800ms = 6600ms），不另造一个数。
     * 原来两处 .get() 都没有超时：挂死的 JS 站会永久占住线程池里的一个线程。
     * 排队等待与 Promise 等待共用这一个 deadline，不再两段各 6.6s。
     */
    private static final long JS_CALL_TIMEOUT_MS = 2800 + 3800;

    /**
     * 初始化（模块加载/编译）的等待上限，与单次调用超时分开：
     * 低端盒子编译 cheerio/crypto-js 大模块可能超过 6.6s。
     */
    private static final long JS_INIT_TIMEOUT_MS = 15000;

    /** 实例是否已死：连续排队超时达到阈值后由 call() 置位，JsLoader 负责丢弃重建。 */
    public boolean isDead() {
        return dead;
    }

    private void noteQueueTimeout(String func) {
        int count = consecutiveQueueTimeouts.incrementAndGet();
        if (count >= QUEUE_TIMEOUT_DEAD_THRESHOLD) {
            dead = true;
            LOG.i("JS spider 连续排队超时 " + count + " 次，判定实例已死：" + func);
        }
    }

    /** 超时取消要取消到网络层：先停掉本次调用发出的在途请求，再取消 Future。 */
    private void cancelPendingNetwork(Future<Object> pending) {
        try {
            if (global != null) global.cancelCallsFor(pending);
        } catch (Throwable ignored) {
        }
    }

    private Object call(String func, Object... args) {
        if (destroyed || dead || jsObject == null) return null;

        // 已在 JS 线程（JS 回调里同步调用 spider 方法）：不能等自己，只有已经完成的才取结果。
        // 注意：JS 回调内调用 spider 异步方法是不支持的——异步 JS 在这里等不到结果，只能返回 null。
        if (Thread.currentThread() == jsThread) {
            try {
                Future<Object> inline = Async.run(jsObject, func, args);
                if (inline.isDone()) return inline.get();
                LOG.i("JS 重入调用异步未完成，返回 null：" + func + "（JS 回调内调用 spider 异步方法是不支持的）");
                return null;
            } catch (Throwable t) {
                LOG.i("JS 重入调用失败：" + t);
                return null;
            }
        }

        // 单一 deadline：排队 + Promise 等待共用 JS_CALL_TIMEOUT_MS。
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(JS_CALL_TIMEOUT_MS);
        final Future<Future<Object>> submitted;
        try {
            // JS 必须在 executor 上执行（QuickJSContext 非线程安全）；
            // 但**等待必须留在调用线程**——原来把等待提交到同一个 executor，
            // 而 _http 的 complete 回调（Global.getCallback）也要排进这个 executor，
            // 结果回调永远轮不上，Promise 永远不会完成：用 _http complete 的站每次必等满超时。
            // 用 submit(Callable) 拿 Future，排队超时即可取消，避免孤儿 JS 照常执行。
            submitted = executor.submit(() -> {
                try {
                    return Async.run(jsObject, func, args);
                } finally {
                    // cancel(true) 发出的中断 QuickJS 不响应，中断标志会残留在 executor 线程上；
                    // 任务结束时清掉，避免污染下一个任务的 Future.get()。
                    Thread.interrupted();
                }
            });
        } catch (RejectedExecutionException e) {
            LOG.i("JS 调用提交失败（executor 已关闭）：" + func);
            return null;
        }
        final Future<Object> pending;
        try {
            long remain = deadlineNanos - System.nanoTime();
            if (remain <= 0) {
                submitted.cancel(true);
                noteQueueTimeout(func);
                LOG.i("JS 调用排队超时（" + JS_CALL_TIMEOUT_MS + "ms）：" + func);
                return null;
            }
            pending = submitted.get(remain, TimeUnit.NANOSECONDS);
        } catch (TimeoutException te) {
            // 排队超时：任务尚未开始时 cancel(true) 可阻止其执行；
            // 已开始执行的任务 cancel(true) 中断不了 QuickJS（见 J9），但至少能撤掉排队中的任务。
            submitted.cancel(true);
            noteQueueTimeout(func);
            LOG.i("JS 调用排队超时（" + JS_CALL_TIMEOUT_MS + "ms）：" + func);
            return null;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            submitted.cancel(true);
            LOG.i("JS 调用被中断：" + func);
            return null;
        } catch (ExecutionException | RuntimeException e) {
            LOG.i("JS 调用异常：" + e);
            return null;
        }
        // 任务已起跑：executor 线程还活着，连续排队超时计数清零。
        consecutiveQueueTimeouts.set(0);
        if (pending == null) return null;
        try {
            long remain = deadlineNanos - System.nanoTime();
            if (remain <= 0) {
                cancelPendingNetwork(pending);
                pending.cancel(true);
                LOG.i("JS 调用超时（" + JS_CALL_TIMEOUT_MS + "ms），跳过本次调用：" + func);
                return null;
            }
            return pending.get(remain, TimeUnit.NANOSECONDS);
        } catch (TimeoutException te) {
            cancelPendingNetwork(pending);
            pending.cancel(true);
            LOG.i("JS 调用超时（" + JS_CALL_TIMEOUT_MS + "ms），跳过本次调用：" + func);
            return null;
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            LOG.i("JS 调用被中断：" + func);
            return null;
        } catch (ExecutionException | RuntimeException e) {
            LOG.i("JS 调用异常：" + e);
            return null;
        } finally {
            if (global != null) global.forgetPending(pending);
        }
    }

    private JSObject cfg(String ext) {
        JSObject cfg = ctx.createJSObject();
        cfg.set("stype", 3);
        cfg.set("skey", key);
        if (Json.invalid(ext)) cfg.set("ext", ext);
        else cfg.set("ext", (JSObject) ctx.parse(ext));
        return cfg;
    }

    @Override
    public void init(Context context, String extend) {
        try {
            if (cat) call("init", submit(() -> cfg(extend)).get(JS_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS));
            else call("init", submit(() -> Json.valid(extend) ? ctx.parse(extend) : extend).get(JS_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS));
        }catch (Exception e){

        }
    }

    @Override
    public String homeContent(boolean filter) {
        try {
            return (String) call("home", filter);
        }catch (Exception e){
           return null;
        }
    }

    @Override
    public String homeVideoContent() {
        try {
            return (String) call("homeVod");
        }catch (Exception e){
            return null;
        }
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend)  {
        try {
            JSObject obj = submit(() -> new JSUtils<String>().toObj(ctx, extend)).get(JS_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return (String) call("category", tid, pg, filter, obj);
        }catch (Exception e){
            return null;
        }
    }

    @Override
    public String detailContent(List<String> ids)  {
        try {
            return (String) call("detail", ids.get(0));
        }catch (Exception e){
            return null;
        }
    }

    @Override
    public String searchContent(String key, boolean quick)  {
        try {
            return (String) call("search", key, quick);
        }catch (Exception e){
            return null;
        }
    }
    @Override
    public String searchContent(String key, boolean quick, String pg)  {
        try {
            return (String) call("search", key, quick, pg);
        }catch (Exception e){
            return null;
        }
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        try {
            JSArray array = submit(() -> new JSUtils<String>().toArray(ctx, vipFlags)).get(JS_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            return (String) call("play", flag, id, array);
        }catch (Exception e){
            return null;
        }
    }

    @Override
    public boolean manualVideoCheck()  {
        try {
            return (Boolean) call("sniffer");
        }catch (Exception e){
            return false;
        }
    }

    @Override
    public boolean isVideoFormat(String url) {
        try {
            return (Boolean) call("isVideo", url);
        }catch (Exception e){
            return false;
        }
    }

    @Override
    public Object[] proxyLocal(Map<String, String> params)  {
        try {
            if ("catvod".equals(params.get("from"))) return proxy2(params);
            else return submit(() -> proxy1(params)).get(JS_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);

        }catch (Exception E){
            return new Object[0];
        }
    }

    @Override
    public void destroy() {
        if (destroyed) return;
        destroyed = true;
        try {
            executor.submit(() -> {
                try {
                    // 先拒绝新任务；单线程队列 FIFO：此前已提交的回调都在本任务之前执行完毕。
                    executor.shutdown();
                    // 注意：本任务就跑在该 executor 上，awaitTermination 等不到自身结束，
                    // 这里只作短暂等待；真正的排空保证来自 shutdown() + FIFO 顺序。
                    // 不要在这里对自己调 shutdownNow()。
                    executor.awaitTermination(1000, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                } catch (RuntimeException ignored) {
                }
                try {
                    if (global != null) global.close();
                } catch (Throwable ignored) {
                }
                try {
                    if (ctx != null) ctx.destroy();
                } catch (Throwable ignored) {
                }
                jsObject = null;
            });
        } catch (RejectedExecutionException e) {
            LOG.i("JS destroy 提交失败（executor 已关闭）");
        } catch (RuntimeException e) {
            LOG.i("JS destroy 提交异常：" + e);
        }
    }

    private static final String SPIDER_STRING_CODE = "import * as spider from '%s'\n\n" +
            "if (!globalThis.__JS_SPIDER__) {\n" +
            "    if (spider.__jsEvalReturn) {\n" +
            "        globalThis.req = http\n" +
            "        globalThis.__JS_SPIDER__ = spider.__jsEvalReturn()\n" +
            "        globalThis.__JS_SPIDER__.is_cat = true\n" +
            "    } else if (spider.default) {\n" +
            "        globalThis.__JS_SPIDER__ = typeof spider.default === 'function' ? spider.default() : spider.default\n" +
            "    }\n" +
            "}";
    private void initializeJS() throws Exception {
        try {
            submit(() -> {
            if (ctx == null) createCtx();
            if (dex != null) createDex();

            String content = FileUtils.loadModule(api);            
            if (TextUtils.isEmpty(content)) {return null;}
            
            if(content.startsWith("//bb")){
                cat = true;
                byte[] b = Base64.decode(content.replace("//bb",""), 0);
                ctx.execute(byteFF(b), key + ".js");
                ctx.evaluateModule(String.format(SPIDER_STRING_CODE, key + ".js") + "globalThis." + key + " = __JS_SPIDER__;", "tv_box_root.js");
                //ctx.execute(byteFF(b), key + ".js","__jsEvalReturn");
                //ctx.evaluate("globalThis." + key + " = __JS_SPIDER__;");
            } else {
                if (content.contains("__JS_SPIDER__")) {
                    content = content.replaceAll("__JS_SPIDER__\\s*=", "export default ");
                }
                String moduleExtName = "default";
                if (content.contains("__jsEvalReturn") && !content.contains("export default")) {
                    moduleExtName = "__jsEvalReturn";
                    cat = true;
                }
                ctx.evaluateModule(content, api);
                ctx.evaluateModule(String.format(SPIDER_STRING_CODE, api) + "globalThis." + key + " = __JS_SPIDER__;", "tv_box_root.js");
                //ctx.evaluateModule(content, api, moduleExtName);
                //ctx.evaluate("globalThis." + key + " = __JS_SPIDER__;");                
            }
            jsObject = (JSObject) ctx.get(ctx.getGlobalObject(), key);
            return null;
        }).get(JS_INIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            submitCleanupAfterFailedInit();
            throw ie;
        } catch (ExecutionException | TimeoutException e) {
            submitCleanupAfterFailedInit();
            throw e;
        }
    }

    /**
     * 初始化失败后的清理：构造器即将抛错、实例被丢弃，
     * 后台初始化任务跑完后销毁 ctx、停掉 Timer、关闭 executor，避免 executor 线程 + ctx + Timer 泄漏。
     * 清理任务排在初始化任务之后（单线程 FIFO），初始化若已卡住则清理同样等它跑完才执行。
     */
    private void submitCleanupAfterFailedInit() {
        try {
            executor.execute(() -> {
                try {
                    if (global != null) global.close();
                    if (ctx != null) ctx.destroy();
                } catch (Throwable ignored) {
                } finally {
                    executor.shutdownNow();
                }
            });
        } catch (RuntimeException ignored) {
            // executor 已关闭：无任务可清理
        }
    }

    public static byte[] byteFF(byte[] bytes) {
        byte[] newBt = new byte[bytes.length - 4];
        newBt[0] = 1;
        System.arraycopy(bytes, 5, newBt, 1, bytes.length - 5);
        return newBt;
    }

    private void createCtx() {
        // 懒加载 QuickJS：只有真正使用 .js 爬虫源时才初始化，
        // 不在 Application.onCreate 里为所有用户付这份启动成本
        QuickJsRuntime.ensureInitialized();
        ctx = QuickJSContext.create();
        ctx.setModuleLoader(new QuickJSContext.BytecodeModuleLoader() {
            @Override
            public byte[] getModuleBytecode(String moduleName) {
                String ss = FileUtils.loadModule(moduleName);
                if (TextUtils.isEmpty(ss)) {
                    LOG.i("echo-getModuleBytecode empty :"+ moduleName);
                    return ctx.compileModule("", moduleName);
                }
                if(ss.startsWith("//DRPY")){
                    return Base64.decode(ss.replace("//DRPY",""), Base64.URL_SAFE);
                } else if(ss.startsWith("//bb")){
                    byte[] b = Base64.decode(ss.replace("//bb",""), 0);
                    return byteFF(b);
                } else {
                    if (moduleName.contains("cheerio.min.js")) {
                        FileUtils.setCacheByte("cheerio.min", ctx.compileModule(ss, "cheerio.min.js"));
                    } else if (moduleName.contains("crypto-js.js")) {
                        FileUtils.setCacheByte("crypto-js", ctx.compileModule(ss, "crypto-js.js"));
                    }
                    return ctx.compileModule(ss, moduleName);
                }
            }

            @Override
            public String moduleNormalizeName(String moduleBaseName, String moduleName) {
                return UriUtil.resolve(moduleBaseName, moduleName);
            }
        });
        ctx.setConsole(new QuickJSContext.Console() {
            @Override
            public void log(String s) {
                LOG.i("QuJs"+s);
            }
        });

        global = new Global(executor);
        ctx.getGlobalObject().bind(global);

        JSObject local = ctx.createJSObject();
        ctx.getGlobalObject().set("local", local);
        local.bind(new local());

        ctx.getGlobalObject().getContext().evaluate(FileUtils.loadModule("net.js"));
    }

    private void createDex() {
        try {
            JSObject obj = ctx.createJSObject();
            Class<?> clz = dex;
            Class<?>[] classes = clz.getDeclaredClasses();
            ctx.getGlobalObject().set("jsapi", obj);
            if (classes.length == 0) invokeSingle(clz, obj);
            if (classes.length >= 1) invokeMultiple(clz, obj);
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }

    private void invokeSingle(Class<?> clz, JSObject jsObj) throws Throwable {
        invoke(clz, jsObj, clz.getDeclaredConstructor(QuickJSContext.class).newInstance(ctx));
    }

    private void invokeMultiple(Class<?> clz, JSObject jsObj) throws Throwable {
        for (Class<?> subClz : clz.getDeclaredClasses()) {
            Object javaObj = subClz.getDeclaredConstructor(clz).newInstance(clz.getDeclaredConstructor(QuickJSContext.class).newInstance(ctx));
            JSObject subObj = ctx.createJSObject();
            invoke(subClz, subObj, javaObj);
            jsObj.set(subClz.getSimpleName(), subObj);
        }
    }

    private void invoke(Class<?> clz, JSObject jsObj, Object javaObj) {
        for (Method method : clz.getMethods()) {
            if (!method.isAnnotationPresent(Function.class)) continue;
            invoke(jsObj, method, javaObj);
        }
    }

    private void invoke(JSObject jsObj, Method method, Object javaObj) {
        jsObj.set(method.getName(), new JSCallFunction() {
            @Override
            public Object call(Object... objects) {
                try {
                    return method.invoke(javaObj, objects);
                } catch (Throwable e) {
                    return null;
                }
            }
        });
    }

    private Object[] proxy1(Map<String, String> params) {
        JSObject object = new JSUtils<String>().toObj(ctx, params);
        JSONArray array = ((JSArray) jsObject.getJSFunction("proxy").call(object)).toJsonArray();
        boolean headerAvailable = array.length() > 3 && array.opt(3) != null;
        Object[] result = new Object[4];
        result[0] = array.opt(0);
        result[1] = array.opt(1);
        result[2] = getStream(array.opt(2));
        result[3] = headerAvailable ? getHeader(array.opt(3)) : null;
        if (array.length() > 4) {
            try {
                if ( array.optInt(4) == 1) {
                    String content = array.optString(2);
                    if (content.contains("base64,")) content = content.substring(content.indexOf("base64,") + 7);
                    result[2] = new ByteArrayInputStream(Base64.decode(content, Base64.DEFAULT));
                }
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
        return result;
    }

    private Map<String, String> getHeader(Object headerRaw) {
        Map<String, String> headers = new HashMap<>();
        if (headerRaw instanceof JSONObject) {
            JSONObject json = (JSONObject) headerRaw;
            Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String key = keys.next();
                headers.put(key, json.optString(key));
            }
        } else if (headerRaw instanceof String) {
            try {
                JSONObject json = new JSONObject((String) headerRaw);
                Iterator<String> keys = json.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    headers.put(key, json.optString(key));
                }
            } catch (JSONException e) {
                LOG.i("getHeader: 无法解析 String 为 JSON"+ e);
            }
        } else if (headerRaw instanceof Map) {
            //noinspection unchecked
            for (Map.Entry<Object, Object> entry : ((Map<Object, Object>) headerRaw).entrySet()) {
                headers.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
            }
        }
        return headers;
    }
    
    private Object[] proxy2(Map<String, String> params) throws Exception {
        String url = params.get("url");
        String header = params.get("header");
        JSArray array = submit(() -> new JSUtils<String>().toArray(ctx, Arrays.asList(url.split("/")))).get(JS_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        Object object = submit(() -> ctx.parse(header)).get(JS_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        String json = (String) call("proxy", array, object);
        Res res = Res.objectFrom(json);
        String contentType = res.getContentType();
        if (TextUtils.isEmpty(contentType)) contentType = "application/octet-stream";
        Object[] result = new Object[3];
        result[0] = 200;
        result[1] = contentType;
        if (res.getBuffer() == 2) {
            result[2] = new ByteArrayInputStream(Base64.decode(res.getContent(), Base64.DEFAULT));
        } else {
            result[2] = new ByteArrayInputStream(res.getContent().getBytes());
        }
        return result;
    }

   /* private Object[] proxy2(Map<String, String> params) throws Exception {
        String url = params.get("url");
        String header = params.get("header");
        JSArray array = submit(() -> new JSUtils<String>().toArray(ctx, Arrays.asList(url.split("/")))).get();
        Object object = submit(() -> ctx.parse(header)).get();
        String json = (String) call("proxy", array, object);
        Res res = Res.objectFrom(json);
        Object[] result = new Object[3];
        result[0] = 200;
        result[1] = "application/octet-stream";
        result[2] = new ByteArrayInputStream(Base64.decode(res.getContent(), Base64.DEFAULT));
        return result;
    }*/

    private ByteArrayInputStream getStream(Object o) {
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            byte[] bytes = new byte[a.length()];
            for (int i = 0; i < a.length(); i++) bytes[i] = (byte) a.optInt(i);
            return new ByteArrayInputStream(bytes);
        } else {
            return new ByteArrayInputStream(o.toString().getBytes());
        }
    }
}
