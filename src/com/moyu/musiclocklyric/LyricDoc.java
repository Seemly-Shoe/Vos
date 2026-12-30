package com.moyu.musiclocklyric;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** 统一歌词文档模型：行 + 逐字/逐词 token。纯 Java，可用于 JVM 测试。 */
public final class LyricDoc {
    public static final String SRC_AMLL = "AMLL";
    public static final String SRC_LRCLIB = "LRCLIB";
    public static final String SRC_NETEASE = "网易云";
    public static final String SRC_BUILTIN = "内置";
    public static final String SRC_NONE = "none";

    public String source;
    /** 行内存在多个不同起始时间的 token（包含按行级时间估算出的逐字时间）。 */
    public boolean wordLevel;
    /** 真实的字/词级时间戳（TTML span / YRC / LRCLIB words，非估算）。 */
    public boolean realWord;
    public final ArrayList<Line> lines = new ArrayList<>();

    public LyricDoc(String source) {
        this.source = source == null ? "" : source;
    }

    public boolean isEmpty() {
        return lines.isEmpty();
    }

    public boolean isOnline() {
        return SRC_AMLL.equals(source) || SRC_LRCLIB.equals(source) || SRC_NETEASE.equals(source);
    }

    public int activeIndex(long posMs) {
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            if (posMs >= l.startMs && posMs < l.endMs) return i;
        }
        return -1;
    }

    /** 当前时间之后的第一行（正在播放行为 -1 时用于展示“快到”的歌词）。 */
    public int nextIndex(long posMs) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startMs > posMs) return i;
        }
        return -1;
    }

    public static final class Line {
        public long startMs;
        public long endMs;
        public String text = "";
        public final ArrayList<Token> tokens = new ArrayList<>();
    }

    public static final class Token {
        public long startMs;
        public long endMs;
        public String text;

        public Token(long startMs, long endMs, String text) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.text = text == null ? "" : text;
        }
    }

    static void sortLines(List<Line> list) {
        Collections.sort(list, new Comparator<Line>() {
            @Override public int compare(Line a, Line b) {
                return Long.compare(a.startMs, b.startMs);
            }
        });
    }
}