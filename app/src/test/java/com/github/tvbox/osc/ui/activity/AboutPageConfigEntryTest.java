package com.github.tvbox.osc.ui.activity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * 守护测试：配置入口必须存在。
 *
 * <p>本分支最核心的一条不变量 —— 上游移除了设置页、把配置地址硬编码成第三方服务，
 * 本分支不内置任何内容源，所以「关于 → 配置地址」是用户唯一的配置入口。
 * 一旦有人把这个按钮、它的字符串或它的接线删掉，App 装上就是彻底的空壳且无路可走。
 *
 * <p>纯 JUnit + JDK 自带 DOM 解析，不引入 Robolectric：工程里没有 Robolectric 依赖，
 * 而布局的资源引用（drawable / dimen / color）是否有效由 aapt2 在构建期保证，
 * 这里只钉住「这个按钮和它的字符串还在」。
 */
public class AboutPageConfigEntryTest {

    private static File res(String rel) {
        File f = new File("src/main/res/" + rel);
        if (!f.isFile()) f = new File("app/src/main/res/" + rel);
        assertTrue("找不到资源文件: " + rel + "（工作目录 " + new File(".").getAbsolutePath() + "）", f.isFile());
        return f;
    }

    private static String read(File f) throws Exception {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void aboutPageHasConfigurationEntry() throws Exception {
        Document doc = DocumentBuilderFactory.newInstance()
                .newDocumentBuilder()
                .parse(res("layout/activity_about.xml"));

        NodeList all = doc.getElementsByTagName("*");
        Element configBtn = null;
        for (int i = 0; i < all.getLength(); i++) {
            Element e = (Element) all.item(i);
            if ("@+id/aboutConfig".equals(e.getAttribute("android:id"))) {
                configBtn = e;
                break;
            }
        }
        assertNotNull("关于页缺少 @+id/aboutConfig —— 用户将没有任何配置入口", configBtn);

        assertEquals("配置入口必须可聚焦（遥控器可达）",
                "true", configBtn.getAttribute("android:focusable"));
        assertEquals("配置入口文案应指向 about_config",
                "@string/about_config", configBtn.getAttribute("android:text"));
    }

    @Test
    public void aboutConfigStringExistsInBothLocales() throws Exception {
        for (String f : new String[]{"values/strings_summer.xml", "values-zh/strings_summer.xml"}) {
            String xml = read(res(f));
            assertTrue(f + " 缺少 about_config 字符串", xml.contains("name=\"about_config\""));
        }
    }

    @Test
    public void aboutActivityWiresConfigEntryToConfigDialog() throws Exception {
        File src = new File("src/main/java/com/github/tvbox/osc/ui/activity/AboutActivity.java");
        if (!src.isFile()) src = new File("app/src/main/java/com/github/tvbox/osc/ui/activity/AboutActivity.java");
        assertTrue("找不到 AboutActivity.java", src.isFile());
        String java = read(src);

        assertTrue("AboutActivity 未引用 R.id.aboutConfig", java.contains("R.id.aboutConfig"));
        assertTrue("配置入口必须打开 ApiDialog", java.contains("ApiDialog"));
        assertTrue("确认配置后必须重启进程让配置生效", java.contains("restartApp"));
    }

    @Test
    public void builtInContentSourcesStayEmpty() throws Exception {
        String json = read(res("raw/default_config_fast.json"));

        com.google.gson.JsonObject obj =
                com.google.gson.JsonParser.parseString(json).getAsJsonObject();
        // 内置配置必须是空壳：站点、直播、解析都为空，且没有远程爬虫 jar
        assertEquals("内置配置不应包含点播站点", 0, obj.getAsJsonArray("sites").size());
        assertEquals("内置配置不应包含直播源", 0, obj.getAsJsonArray("lives").size());
        assertEquals("内置配置不应包含解析接口", 0, obj.getAsJsonArray("parses").size());
        assertEquals("内置配置不应包含远程爬虫 jar", "", obj.get("spider").getAsString());
        assertTrue("内置配置不应残留任何 http 地址",
                !json.contains("http://") && !json.contains("https://"));
    }
}
