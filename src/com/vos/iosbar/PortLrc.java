package com.vos.iosbar;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LRC 解析：支持 [offset:]、显式句尾（空时间戳行）、增强 LRC `<mm:ss.xx>` 标记去除、
 * 同时间戳双语行合并、独立翻译轨按 ±350ms 配对、制作信息 / 纯音乐占位行过滤。
 *
 * 解析结果 Line 保留原有 time/text/trans 字段，新增 endMs（显示结束）与 singEndMs（演唱结束估算）。
 */
public final class PortLrc {
    private static final Pattern TIME_TAG = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,6}))?]");
    private static final Pattern ENHANCED_TIME_TAG = Pattern.compile("<(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,6}))?>");
    private static final Pattern OFFSET_TAG = Pattern.compile("\\[offset:\\s*([+-]?\\d+)\\s*]", Pattern.CASE_INSENSITIVE);

    /** 翻译轨与主轨时间戳允许的最大偏差。 */
    private static final long TRANS_TOLERANCE_MS = 350L;
    /** 同时间戳双语行的最大时间差。 */
    private static final long SAME_TIME_MS = 40L;

    public static final class Line {
        public final long time;
        public final String text;
        public final String trans;
        /** 这一句的显示结束时间（下一句开始 / 显式句尾），没有就用 time+5000。 */
        public final long endMs;
        /** 这一句实际唱完的时间估算（长间奏不拉长唱时）；有显式句尾时等于句尾。 */
        public final long singEndMs;

        Line(long time, String text, String trans) {
            this(time, text, trans, time + 5000L, time + 5000L);
        }

        Line(long time, String text, String trans, long endMs, long singEndMs) {
            this.time = time;
            this.text = text;
            this.trans = trans;
            this.endMs = endMs;
            this.singEndMs = singEndMs;
        }
    }

    public final String rawLrc;
    public final String rawTrans;
    public final Line[] lines;

    private PortLrc(String rawLrc, String rawTrans, Line[] lines) {
        this.rawLrc = rawLrc;
        this.rawTrans = rawTrans;
        this.lines = lines;
    }

    private static final class Raw {
        long time;
        String text;
        String trans;
        boolean marker; // 显式句尾（空行 / // / 纯音乐）
        long singEnd = -1L;
        long end = -1L;
        boolean hasEnd;
    }

    public static PortLrc parse(String lrc, String trans) {
        if (lrc == null || lrc.isEmpty()) {
            return null;
        }
        List<Raw> mainEntries = parseEntries(lrc, false);
        if (mainEntries.isEmpty()) {
            return null;
        }
        List<Raw> transEntries = trans == null || trans.isEmpty()
                ? new ArrayList<>() : parseEntries(trans, true);

        // 只保留歌词正文；制作信息 / 纯音乐占位行已在前一步剔除或标成 marker。
        List<Raw> content = new ArrayList<>();
        for (Raw r : mainEntries) {
            if (!r.marker && r.text != null && !r.text.isEmpty()) content.add(r);
        }
        if (content.isEmpty()) {
            return null;
        }

        // 同时间戳两行（内嵌双语 LRC）合并成主句 + 翻译。
        List<Raw> grouped = new ArrayList<>();
        for (int i = 0; i < content.size(); i++) {
            Raw cur = content.get(i);
            Raw merged = copy(cur);
            if (transEntries.isEmpty() && i + 1 < content.size()) {
                Raw nxt = content.get(i + 1);
                if (Math.abs(nxt.time - cur.time) <= SAME_TIME_MS && !nxt.text.equals(cur.text)) {
                    merged.text = cur.text;
                    merged.trans = nxt.text;
                    i++;
                }
            }
            grouped.add(merged);
        }

        // 显式句尾标到它前面最近的一句。
        for (Raw marker : mainEntries) {
            if (!marker.marker) continue;
            Raw target = null;
            for (Raw g : grouped) {
                if (g.time < marker.time) target = g;
                else break;
            }
            if (target != null && !target.hasEnd) {
                target.end = marker.time;
                target.singEnd = marker.time;
                target.hasEnd = true;
            }
        }

        // 独立翻译轨：±350ms 找最近的一句。
        if (!transEntries.isEmpty()) {
            for (Raw g : grouped) {
                if (g.trans != null && !g.trans.isEmpty()) continue;
                String t = findClosestTranslation(g.time, transEntries);
                if (t != null && !t.isEmpty()) g.trans = t;
            }
        }

        // 最终 endMs / singEndMs 与句尾过滤。
        List<Line> out = new ArrayList<>();
        for (int i = 0; i < grouped.size(); i++) {
            Raw g = grouped.get(i);
            if (g.text == null || g.text.trim().isEmpty()) continue;
            Long nextStart = null;
            for (int j = i + 1; j < grouped.size(); j++) {
                if (grouped.get(j).time > g.time) {
                    nextStart = grouped.get(j).time;
                    break;
                }
            }
            long naturalEnd;
            if (g.hasEnd && g.end > g.time) {
                naturalEnd = nextStart != null && nextStart > g.time ? Math.min(g.end, nextStart) : g.end;
            } else if (nextStart != null && nextStart > g.time) {
                naturalEnd = nextStart;
            } else {
                naturalEnd = g.time + 5000L;
            }
            naturalEnd = Math.max(naturalEnd, g.time + 400L);

            long computedSing;
            if (g.hasEnd && g.singEnd > g.time) {
                computedSing = Math.max(g.time + 300L, Math.min(g.singEnd, naturalEnd));
            } else {
                long gap = naturalEnd - g.time;
                long est = LyricMatch.estimateVocalDurationMs(g.text);
                long naturalSing = Math.max(400L, (long) (gap * 0.90f));
                long interludeThreshold = Math.max((long) (est * 1.6f), est + 2800L);
                long effective = gap > interludeThreshold
                        ? Math.min(naturalSing, Math.min((long) (est * 1.35f), 8500L))
                        : naturalSing;
                computedSing = Math.max(g.time + 300L, Math.min(g.time + effective, naturalEnd));
            }
            out.add(new Line(g.time, g.text, g.trans, naturalEnd, computedSing));
        }
        if (out.isEmpty()) return null;
        return new PortLrc(lrc, trans, out.toArray(new Line[0]));
    }

    public static PortLrc fromLines(long[] times, String[] texts, String[] trans) {
        if (times == null || texts == null || times.length == 0) {
            return null;
        }
        int n = Math.min(times.length, texts.length);
        Line[] lines = new Line[n];
        for (int i = 0; i < n; i++) {
            String t = trans != null && i < trans.length ? trans[i] : null;
            long time = times[i];
            long next = i + 1 < n && times[i + 1] > time ? times[i + 1] : time + 5000L;
            long sing = Math.min(next, time + LyricMatch.estimateVocalDurationMs(texts[i]));
            lines[i] = new Line(time, texts[i] == null ? "" : texts[i], t, Math.max(next, time + 400L),
                    Math.max(time + 300L, sing));
        }
        return new PortLrc("", null, lines);
    }

    private static Raw copy(Raw r) {
        Raw c = new Raw();
        c.time = r.time;
        c.text = r.text;
        c.trans = null;
        c.marker = r.marker;
        return c;
    }

    private static long parseClock(String minStr, String secStr, String fracStr, long offsetMs) {
        long min = Long.parseLong(minStr);
        long sec = Long.parseLong(secStr);
        long ms = 0;
        if (fracStr != null) {
            if (fracStr.length() == 1) ms = Long.parseLong(fracStr) * 100L;
            else if (fracStr.length() == 2) ms = Long.parseLong(fracStr) * 10L;
            else ms = Long.parseLong(fracStr.substring(0, 3));
        }
        return Math.max(0L, min * 60000L + sec * 1000L + ms - offsetMs);
    }

    /**
     * @param translation true 时解析翻译轨（跳过大模型声明 / 制作信息 / 占位行）。
     */
    private static List<Raw> parseEntries(String raw, boolean translation) {
        long offsetMs = 0L;
        Matcher off = OFFSET_TAG.matcher(raw);
        if (off.find()) {
            try {
                offsetMs = Long.parseLong(off.group(1));
            } catch (Throwable ignored) {
            }
        }
        List<Raw> entries = new ArrayList<>();
        for (String rawLine : raw.split("\\r?\\n")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("{")) continue;
            Matcher m = TIME_TAG.matcher(line);
            List<Long> times = new ArrayList<>();
            while (m.find()) {
                try {
                    times.add(parseClock(m.group(1), m.group(2), m.group(3), offsetMs));
                } catch (Throwable ignored) {
                }
            }
            if (times.isEmpty()) continue;
            String rawBody = TIME_TAG.matcher(line).replaceAll("").trim();
            String plain = ENHANCED_TIME_TAG.matcher(rawBody).replaceAll("").trim();

            boolean marker = LyricMatch.isMarkerText(plain);
            if (!marker && !translation && LyricMatch.isCreditLine(plain)) continue;
            if (!marker && translation && LyricMatch.isTranslationCreditBoilerplate(plain)) continue;
            if (translation && marker) continue;

            for (Long ts : times) {
                Raw r = new Raw();
                r.time = ts;
                r.marker = marker;
                r.text = marker ? "" : plain;
                entries.add(r);
            }
        }
        Collections.sort(entries, Comparator.comparingLong(e -> e.time));
        return entries;
    }

    private static String findClosestTranslation(long targetMs, List<Raw> trans) {
        int lo = 0;
        int hi = trans.size() - 1;
        int bestIdx = -1;
        long bestDiff = Long.MAX_VALUE;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            long diff = trans.get(mid).time - targetMs;
            long abs = Math.abs(diff);
            if (abs < bestDiff) {
                bestDiff = abs;
                bestIdx = mid;
            }
            if (diff < 0) lo = mid + 1;
            else hi = mid - 1;
        }
        if (bestIdx >= 0 && bestDiff <= TRANS_TOLERANCE_MS) {
            String t = trans.get(bestIdx).text;
            return t == null || t.isEmpty() ? null : t;
        }
        return null;
    }

    public int indexAt(long positionMs) {
        if (lines.length == 0) {
            return -1;
        }
        int lo = 0;
        int hi = lines.length - 1;
        int found = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lines[mid].time <= positionMs) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found;
    }

    public Line at(long positionMs) {
        if (lines.length == 0) {
            return null;
        }
        int lo = 0;
        int hi = lines.length - 1;
        int found = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lines[mid].time <= positionMs) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return lines[found];
    }
}
