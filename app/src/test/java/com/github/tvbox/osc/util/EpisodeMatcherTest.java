package com.github.tvbox.osc.util;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class EpisodeMatcherTest {

    @Test
    public void filtersIrrelevantAndWrongSeasonSearchResults() {
        assertTrue(EpisodeMatcher.isRelevantSearchResult("怪奇物语第二季", "怪奇物语第二季"));
        assertTrue(EpisodeMatcher.isRelevantSearchResult("怪奇物语第二季", "怪奇物语 第二季"));
        assertTrue(EpisodeMatcher.isRelevantSearchResult("怪奇物语第二季", "怪奇物语2"));
        assertTrue(EpisodeMatcher.isRelevantSearchResult("怪奇物语第二季", "怪奇物语 第2季"));

        assertFalse(EpisodeMatcher.isRelevantSearchResult("怪奇物语第二季", "怪奇物语第五季"));
        assertFalse(EpisodeMatcher.isRelevantSearchResult("怪奇物语第二季", "怪奇物语第一季"));
        assertFalse(EpisodeMatcher.isRelevantSearchResult("怪奇物语第二季", "怪奇物语"));
        assertFalse(EpisodeMatcher.isRelevantSearchResult("怪奇物语第二季", "学生会也有洞！"));
        assertFalse(EpisodeMatcher.isRelevantSearchResult("怪奇物语第二季", "小狸猫与小狐狸"));

        assertTrue(EpisodeMatcher.isRelevantSearchResult("怪奇物语", "怪奇物语第二季"));
        assertTrue(EpisodeMatcher.isRelevantSearchResult("怪奇物语", "怪奇物语第五季"));
    }

    @Test
    public void pinyinInitialsQueryKeepsChineseResults() {
        // 电视端拼音首字母搜索：站点按拼音匹配返回中文片名，不能被相关性过滤杀掉
        assertTrue(EpisodeMatcher.isRelevantSearchResult("XZJCF", "西游记之大圣归来"));
        assertTrue(EpisodeMatcher.isRelevantSearchResult("CMD", "沉默的真相"));
        assertTrue(EpisodeMatcher.isRelevantSearchResult("chen mo", "沉默的真相"));
        // 中文查询仍按包含关系过滤无关结果
        assertFalse(EpisodeMatcher.isRelevantSearchResult("沉默的真相", "学生会也有洞！"));
    }

    @Test
    public void buildsDualQueriesForSeasonedSearch() {
        List<String> seasoned = EpisodeMatcher.buildSearchQueries("怪奇物语第二季");
        assertEquals(2, seasoned.size());
        assertEquals("怪奇物语第二季", seasoned.get(0));
        assertEquals("怪奇物语", seasoned.get(1));

        List<String> plain = EpisodeMatcher.buildSearchQueries("怪奇物语");
        assertEquals(1, plain.size());
        assertEquals("怪奇物语", plain.get(0));
    }
}
