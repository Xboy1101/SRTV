package com.github.tvbox.osc.update;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small pure-Java parser for HTTP Content-Range used by the APK resume downloader. */
final class DownloadRange {
    private static final Pattern CONTENT_RANGE = Pattern.compile("(?i)^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$");

    final long start;
    final long end;
    final long total;

    private DownloadRange(long start, long end, long total) {
        this.start = start;
        this.end = end;
        this.total = total;
    }

    static DownloadRange parse(String header) {
        if (header == null) return null;
        Matcher matcher = CONTENT_RANGE.matcher(header.trim());
        if (!matcher.matches()) return null;
        try {
            long start = Long.parseLong(matcher.group(1));
            long end = Long.parseLong(matcher.group(2));
            long total = "*".equals(matcher.group(3)) ? -1L : Long.parseLong(matcher.group(3));
            if (start < 0 || end < start || (total >= 0 && (total <= end || total <= 0))) return null;
            return new DownloadRange(start, end, total);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    boolean startsAt(long offset) {
        return offset >= 0 && start == offset;
    }
}
