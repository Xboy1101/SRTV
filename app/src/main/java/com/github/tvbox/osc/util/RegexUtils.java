package com.github.tvbox.osc.util;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public class RegexUtils {

    /** 配置驱动的规则正则会从多线程进来：并发安全的缓存，键含 flag（旧实现同正则不同 flag 会串） */
    private static final Map<String, Pattern> patternCache = new ConcurrentHashMap<>();
    private static final int MAX_CACHE = 512;

    public static Pattern getPattern(String regex) {
        return getPattern(regex, 0);
    }

    public static Pattern getPattern(String regex, int flag) {
        String key = flag + "\n" + regex;
        Pattern pattern = patternCache.get(key);
        if (pattern == null) {
            pattern = Pattern.compile(regex, flag);
            if (patternCache.size() >= MAX_CACHE) patternCache.clear();
            patternCache.put(key, pattern);
        }
        return pattern;
    }
}
