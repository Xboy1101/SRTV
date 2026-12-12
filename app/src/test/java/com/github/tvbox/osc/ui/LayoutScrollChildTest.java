package com.github.tvbox.osc.ui;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/**
 * 布局静态检查：{@code ScrollView} 只能有一个直接子控件。
 *
 * <p>v2.3.13 的关于页把 9 个 TextView 直接塞进 ScrollView，AAPT 不报错、编译也能过，
 * 但运行时 {@code ScrollView.addView} 抛
 * {@code IllegalStateException: ScrollView can host only one direct child}，
 * 点 logo 进关于页直接闪退。用单元测试把这类错误拦在构建阶段。
 *
 * <p>同样检查 HorizontalScrollView、NestedScrollView（约束一致）。
 */
public class LayoutScrollChildTest {

    /** ScrollView 家族：直接子控件必须恰好 0 或 1 个 */
    private static final String[] ONE_CHILD_TAGS = {
            "ScrollView", "HorizontalScrollView", "androidx.core.widget.NestedScrollView",
            "androidx.core.widget.NestedScrollView".replace(".", "."),
    };

    @Test
    public void scrollViewsHaveAtMostOneDirectChild() throws Exception {
        File dir = new File("src/main/res");
        assertTrue("找不到 res 目录：" + dir.getAbsolutePath(), dir.isDirectory());

        List<String> problems = new ArrayList<>();
        for (File f : layouts(dir)) {
            Document doc;
            try {
                DocumentBuilder db = DocumentBuilderFactory.newInstance().newDocumentBuilder();
                doc = db.parse(f);
            } catch (Exception e) {
                problems.add(f.getName() + ": XML 解析失败 " + e.getMessage());
                continue;
            }
            for (String tag : ONE_CHILD_TAGS) {
                checkTag(doc, f.getName(), tag, problems);
            }
        }
        if (!problems.isEmpty()) {
            fail("ScrollView 直接子控件超过 1 个：\n  " + String.join("\n  ", problems));
        }
    }

    private static void checkTag(Document doc, String file, String tag, List<String> problems) {
        NodeList nodes = doc.getElementsByTagName(tag);
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            int children = 0;
            for (Node n = el.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (n.getNodeType() == Node.ELEMENT_NODE) children++;
            }
            if (children > 1) {
                problems.add(file + " 的 <" + tag + "> 有 " + children + " 个直接子控件（只允许 1 个）");
            }
        }
    }

    private static List<File> layouts(File res) {
        List<File> out = new ArrayList<>();
        File[] dirs = res.listFiles(File::isDirectory);
        if (dirs == null) return out;
        for (File d : dirs) {
            if (!d.getName().startsWith("layout")) continue;
            File[] files = d.listFiles((dir, name) -> name.endsWith(".xml"));
            if (files != null) java.util.Collections.addAll(out, files);
        }
        return out;
    }
}
