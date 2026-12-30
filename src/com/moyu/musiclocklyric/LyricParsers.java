package com.moyu.musiclocklyric;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 歌词解析器（纯 Java，无 Android 依赖）：
 * - LRC（含增强型行内 &lt;mm:ss.xx&gt; 逐字标记）
 * - YRC（[lineStart,lineDur](sylStart,sylDur,0)字…）
 * - TTML（AMLL / Apple Music 风格，<p><span begin end>字</span>…）
 * - LRCLIB lyricsfile（YAML，lines + words）
 * 普通 LRC 会按中文单字 / 英文单词权重合成逐字时间，用于回退显示。
 */
public final class LyricParsers {
    private static final Pattern OFFSET_RE = Pattern.compile("^\\[offset\\s*:\\s*([+-]?\\d+)\\s*\\]$", Pattern.CASE_INSENSITIVE);
    private static final Pattern LEAD_TS = Pattern.compile("^\\[(\\d{1,4}):(\\d{1,2}(?:[.:]\\d{1,3})?)\\]");
    private static final Pattern META_TAG = Pattern.compile("^\\[([a-zA-Z]{1,12})\\s*:([^\\]]*)\\]$");
    private static final Pattern ANGLE_TS = Pattern.compile("<(\\d{1,4}):(\\d{1,2}(?:[.:]\\d{1,3})?)>");
    private static final Pattern YRC_LINE = Pattern.compile("^\\[(\\d+),(\\d+)\\](.*)$");
    private static final Pattern YRC_WORD = Pattern.compile("\\((\\d+),(\\d+),(\\d+)\\)");
    private static final Pattern YAML_LINE_TEXT = Pattern.compile("^-\\s+text:\\s?(.*)$");
    private static final Pattern YAML_WORD_TEXT = Pattern.compile("^\\s{2,}-\\s+text:\\s?(.*)$");
    private static final Pattern YAML_START = Pattern.compile("^\\s{2}start_ms:\\s*(\\d+)");
    private static final Pattern YAML_END = Pattern.compile("^\\s{2}end_ms:\\s*(\\d+)");
    private static final Pattern YAML_WORD_START = Pattern.compile("^\\s{4,}start_ms:\\s*(\\d+)");
    private static final Pattern NUM_ENTITY = Pattern.compile("&#(x?)([0-9a-fA-F]+);");
    private static final Pattern CREDIT = Pattern.compile(
            "^\\s*(?:作词|作曲|编曲|词|曲|演唱|原唱|制作人?|监制|总监|出品人?|出品方|出品公司|发行|版权|混音|母带|母帶|录音|配唱|和声|和聲|吉他|贝斯|貝斯|鼓|键盘|鍵盤|弦乐|弦樂|"
                    + "OP|SP|ISRC|企划|企劃|统筹|統籌|营销|營銷|封面|文案|特别鸣谢|特別鳴謝|词曲|詞曲|制作|製作|编曲制作|编曲人|制作助理|录音师|录音室|录音棚|录音工程|录音助理|"
                    + "混音师|混音工程师|混音助理|母带工程师|和声编写|人声编辑|音乐总监|音乐统筹|项目统筹|宣发|宣传|视觉|插画|设计|摄影|器乐|人声|发行公司|音乐制作|录音制作|"
                    + "Produced|Written|Composed|Arranged|Lyrics|Music|Mixed|Mastered|Recorded|Vocals?|Guitar|Bass|Drums|Keyboard|Strings|Publisher|Label|Producers?|Composer|Lyricist|"
                    + "Background\\s+Vocals?|Engineer|Mixing|Mastering|Recording|Studio|Digital\\s+Editing|Artwork|Design|Photography|A&R)[\\u4e00-\\u9fffA-Za-z0-9\\s]{0,12}[:：]",
            Pattern.CASE_INSENSITIVE);

    private LyricParsers() {}

    // ------------------------------------------------------------------ 公共入口

    /** 自动识别内置/在线 LRC 文本：YRC 或普通 LRC。 */
    public static LyricDoc parseAuto(String raw, String source) {
        if (raw == null || raw.trim().isEmpty()) return new LyricDoc(source);
        String[] arr = raw.split("\\r?\\n");
        for (String s : arr) {
            String t = s.trim();
            if (t.isEmpty() || META_TAG.matcher(t).matches() || OFFSET_RE.matcher(t).matches()) continue;
            if (YRC_LINE.matcher(t).matches()) return parseYrc(raw, source);
            break;
        }
        return parseLrc(raw, source);
    }

    // ------------------------------------------------------------------ LRC

    public static LyricDoc parseLrc(String raw, String source) {
        LyricDoc doc = new LyricDoc(source);
        if (raw == null || raw.isEmpty()) return doc;
        ArrayList<LyricDoc.Line> out = new ArrayList<>();
        long offset = 0;
        for (String s : raw.split("\\r?\\n")) {
            String t = s.trim();
            if (t.isEmpty()) continue;
            Matcher om = OFFSET_RE.matcher(t);
            if (om.matches()) {
                try { offset = Long.parseLong(om.group(1)); } catch (Throwable ignored) {}
                continue;
            }
            if (META_TAG.matcher(t).matches()) continue;
            Matcher m = LEAD_TS.matcher(t);
            ArrayList<Long> stamps = new ArrayList<>();
            int end = 0;
            while (m.find(end)) {
                if (m.start() != end) break;
                try {
                    double sec = Double.parseDouble(m.group(2).replace(':', '.'));
                    stamps.add(Math.round((Long.parseLong(m.group(1)) * 60.0 + sec) * 1000.0));
                } catch (Throwable ignored) {}
                end = m.end();
            }
            if (stamps.isEmpty()) continue;
            String content = t.substring(end).trim();
            if (content.isEmpty()) continue;
            // 增强型 LRC：<mm:ss.xx> 逐字标记
            List<LyricDoc.Token> inline = null;
            String plain = content;
            Matcher am = ANGLE_TS.matcher(content);
            if (am.find()) {
                inline = new ArrayList<>();
                StringBuilder plainSb = new StringBuilder();
                String prefix = content.substring(0, am.start());
                long firstTag = parseLrcStamp(am.group(1), am.group(2));
                if (!prefix.isEmpty()) inline.add(new LyricDoc.Token(0, firstTag, prefix));
                plainSb.append(prefix);
                int pos = am.start();
                while (true) {
                    long tStart = parseLrcStamp(am.group(1), am.group(2));
                    int textStart = am.end();
                    boolean hasNext = am.find();
                    int textEnd = hasNext ? am.start() : content.length();
                    String seg = content.substring(textStart, textEnd);
                    if (!seg.isEmpty()) {
                        plainSb.append(seg);
                        inline.add(new LyricDoc.Token(tStart, hasNext ? parseLrcStamp(am.group(1), am.group(2)) : tStart + 300, seg));
                    }
                    if (!hasNext) break;
                    pos = am.start();
                }
                plain = plainSb.toString().trim();
                if (inline.isEmpty()) inline = null;
            }
            if (isNoise(plain)) continue;
            for (long st : stamps) {
                LyricDoc.Line l = new LyricDoc.Line();
                l.startMs = st + offset;
                l.text = plain;
                if (inline != null) {
                    long base = stamps.get(0);
                    for (LyricDoc.Token tk : inline) {
                        l.tokens.add(new LyricDoc.Token(tk.startMs - base + l.startMs, tk.endMs - base + l.startMs, tk.text));
                    }
                }
                out.add(l);
            }
        }
        finalizeDoc(doc, out, true, true);
        return doc;
    }

    private static long parseLrcStamp(String mm, String ss) {
        try {
            double sec = Double.parseDouble(ss.replace(':', '.'));
            return Math.round((Long.parseLong(mm) * 60.0 + sec) * 1000.0);
        } catch (Throwable t) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ YRC

    public static LyricDoc parseYrc(String raw, String source) {
        LyricDoc doc = new LyricDoc(source);
        if (raw == null || raw.isEmpty()) return doc;
        ArrayList<LyricDoc.Line> out = new ArrayList<>();
        for (String s : raw.split("\\r?\\n")) {
            String t = s.trim();
            if (t.isEmpty() || META_TAG.matcher(t).matches()) continue;
            Matcher lm = YRC_LINE.matcher(t);
            if (!lm.matches()) continue;
            long start, dur;
            try {
                start = Long.parseLong(lm.group(1));
                dur = Long.parseLong(lm.group(2));
            } catch (Throwable e) { continue; }
            String body = lm.group(3);
            ArrayList<Long> starts = new ArrayList<>();
            ArrayList<Long> durs = new ArrayList<>();
            ArrayList<Integer> tagStarts = new ArrayList<>();
            ArrayList<Integer> tagEnds = new ArrayList<>();
            Matcher wm = YRC_WORD.matcher(body);
            while (wm.find()) {
                starts.add(parseLong(wm.group(1), 0));
                durs.add(parseLong(wm.group(2), 0));
                tagStarts.add(wm.start());
                tagEnds.add(wm.end());
            }
            if (starts.isEmpty()) continue;
            ArrayList<LyricDoc.Token> tokens = new ArrayList<>();
            for (int k = 0; k < starts.size(); k++) {
                int segEnd = k + 1 < tagStarts.size() ? tagStarts.get(k + 1) : body.length();
                String seg = body.substring(tagEnds.get(k), segEnd);
                long st = starts.get(k);
                long en = st + Math.max(1, durs.get(k));
                tokens.add(new LyricDoc.Token(st, en, seg));
            }
            StringBuilder sb = new StringBuilder();
            for (LyricDoc.Token tk : tokens) sb.append(tk.text);
            String lineText = sb.toString().trim();
            trimTokens(tokens);
            if (isNoise(lineText)) continue;
            LyricDoc.Line l = new LyricDoc.Line();
            l.startMs = start;
            l.endMs = dur > 0 ? start + dur : -1;
            l.text = lineText;
            l.tokens.addAll(tokens);
            out.add(l);
        }
        finalizeDoc(doc, out, true, true);
        return doc;
    }

    // ------------------------------------------------------------------ TTML (AMLL)

    public static LyricDoc parseTtml(String xml, String source) {
        LyricDoc doc = new LyricDoc(source);
        if (xml == null || xml.isEmpty()) return doc;
        ArrayList<LyricDoc.Line> out = new ArrayList<>();
        PState p = null;
        Deque<Boolean> spanSkip = new ArrayDeque<>();
        int skipActive = 0;
        int tokenDepth = 0;
        LyricDoc.Token openTok = null;
        int i = 0, n = xml.length();
        while (i < n) {
            int lt = xml.indexOf('<', i);
            if (lt < 0) {
                if (p != null && skipActive == 0) addSegmentText(p, decodeXml(xml.substring(i)), openTok);
                break;
            }
            if (lt > i && p != null && skipActive == 0) {
                addSegmentText(p, decodeXml(xml.substring(i, lt)), openTok);
            }
            if (xml.startsWith("<!--", lt)) {
                int ce = xml.indexOf("-->", lt + 4);
                i = ce < 0 ? n : ce + 3;
                continue;
            }
            if (xml.startsWith("<![CDATA[", lt)) {
                int ce = xml.indexOf("]]>", lt + 9);
                String text = ce < 0 ? xml.substring(lt + 9) : xml.substring(lt + 9, ce);
                if (p != null && skipActive == 0) addSegmentText(p, text, openTok);
                i = ce < 0 ? n : ce + 3;
                continue;
            }
            int gt = findTagEnd(xml, lt);
            if (gt < 0) break;
            String tag = xml.substring(lt + 1, gt).trim();
            i = gt + 1;
            if (tag.isEmpty() || tag.startsWith("!") || tag.startsWith("?")) continue;
            boolean closing = tag.startsWith("/");
            boolean selfClosing = tag.endsWith("/");
            String body = tag;
            if (closing) body = body.substring(1).trim();
            if (selfClosing && body.endsWith("/")) body = body.substring(0, body.length() - 1).trim();
            int sp = firstWs(body);
            String name = sp < 0 ? body : body.substring(0, sp);
            String attrs = sp < 0 ? "" : body.substring(sp + 1);
            int colon = name.indexOf(':');
            String local = colon >= 0 ? name.substring(colon + 1) : name;

            if (local.equals("p")) {
                if (!closing) {
                    PState np = new PState();
                    String role = attrRole(attrs);
                    np.skip = role.startsWith("x-");
                    np.begin = parseTtmlTime(attr(attrs, "begin"));
                    np.end = parseTtmlTime(attr(attrs, "end"));
                    if (np.end <= np.begin) {
                        long dur = parseTtmlTime(attr(attrs, "dur"));
                        if (dur > 0) np.end = np.begin + dur;
                    }
                    p = np;
                    skipActive = 0;
                    spanSkip.clear();
                    tokenDepth = 0;
                    openTok = null;
                    if (selfClosing) {
                        finishParagraph(p, out);
                        p = null;
                    }
                } else {
                    if (p != null) finishParagraph(p, out);
                    p = null;
                    skipActive = 0;
                    spanSkip.clear();
                    tokenDepth = 0;
                    openTok = null;
                }
            } else if (p != null && local.equals("span")) {
                if (!closing) {
                    boolean skipped = p.skip || skipActive > 0 || attrRole(attrs).startsWith("x-");
                    spanSkip.push(skipped);
                    if (skipped) {
                        skipActive++;
                    } else {
                        long b = parseTtmlTime(attr(attrs, "begin"));
                        long e = parseTtmlTime(attr(attrs, "end"));
                        if (b >= 0 && e > b) {
                            if (tokenDepth == 0) {
                                openTok = new LyricDoc.Token(b, e, "");
                                p.segments.add(openTok);
                                tokenDepth = 1;
                            } else {
                                tokenDepth++;
                            }
                        }
                        if (selfClosing) {
                            Boolean sk = spanSkip.pop();
                            if (Boolean.TRUE.equals(sk)) skipActive--;
                            else if (tokenDepth > 0) { tokenDepth--; if (tokenDepth == 0) openTok = null; }
                        }
                    }
                } else {
                    Boolean sk = spanSkip.isEmpty() ? Boolean.FALSE : spanSkip.pop();
                    if (Boolean.TRUE.equals(sk)) {
                        if (skipActive > 0) skipActive--;
                    } else if (tokenDepth > 0) {
                        tokenDepth--;
                        if (tokenDepth == 0) openTok = null;
                    }
                }
            } else if (local.equals("br") && p != null && skipActive == 0) {
                p.segments.add(" ");
            }
        }
        if (p != null) finishParagraph(p, out);
        finalizeDoc(doc, out, false, false);
        return doc;
    }

    private static void addSegmentText(PState p, String text, LyricDoc.Token openTok) {
        if (text == null || text.isEmpty()) return;
        if (openTok != null) {
            openTok.text += text;
        } else {
            int sz = p.segments.size();
            if (sz > 0 && p.segments.get(sz - 1) instanceof String) {
                p.segments.set(sz - 1, (String) p.segments.get(sz - 1) + text);
            } else {
                p.segments.add(text);
            }
        }
    }

    private static void finishParagraph(PState p, List<LyricDoc.Line> out) {
        if (p.skip) return;
        ArrayList<LyricDoc.Token> toks = new ArrayList<>();
        StringBuilder pending = new StringBuilder();
        for (Object seg : p.segments) {
            if (seg instanceof LyricDoc.Token) {
                LyricDoc.Token tk = (LyricDoc.Token) seg;
                if (pending.length() > 0) {
                    String pt = pending.toString();
                    if (!toks.isEmpty() && pt.trim().isEmpty()) {
                        toks.get(toks.size() - 1).text += pt;
                    } else if (!pt.trim().isEmpty()) {
                        toks.add(new LyricDoc.Token(-1, -1, pt));
                    }
                    pending.setLength(0);
                }
                tk.text = tk.text == null ? "" : tk.text;
                toks.add(tk);
            } else if (seg != null) {
                pending.append(seg);
            }
        }
        if (pending.length() > 0) {
            String pt = pending.toString();
            if (!toks.isEmpty() && pt.trim().isEmpty()) toks.get(toks.size() - 1).text += pt;
            else if (!pt.trim().isEmpty()) toks.add(new LyricDoc.Token(-1, -1, pt));
        }
        // 解决无时间片段的起止
        long pStart = p.begin >= 0 ? p.begin : -1;
        long pEnd = p.end > pStart ? p.end : -1;
        for (int k = 0; k < toks.size(); k++) {
            LyricDoc.Token tk = toks.get(k);
            if (tk.startMs < 0) {
                long s = k > 0 ? toks.get(k - 1).endMs : (pStart >= 0 ? pStart : 0);
                tk.startMs = Math.max(0, s);
            }
            if (tk.endMs <= tk.startMs) {
                long e = -1;
                for (int j = k + 1; j < toks.size(); j++) {
                    if (toks.get(j).startMs > tk.startMs) { e = toks.get(j).startMs; break; }
                }
                if (e < 0 && pEnd > tk.startMs) e = pEnd;
                if (e < 0) e = tk.startMs + Math.max(300, tk.text.length() * 180L);
                tk.endMs = e;
            }
        }
        StringBuilder all = new StringBuilder();
        for (LyricDoc.Token tk : toks) all.append(tk.text);
        String lineText = all.toString().trim();
        trimTokens(toks);
        if (isNoise(lineText) || toks.isEmpty()) return;
        if (pStart < 0) pStart = toks.get(0).startMs;
        LyricDoc.Line l = new LyricDoc.Line();
        l.startMs = pStart;
        l.endMs = pEnd > pStart ? pEnd : -1;
        l.text = lineText;
        l.tokens.addAll(toks);
        out.add(l);
    }

    private static final class PState {
        boolean skip;
        long begin = -1;
        long end = -1;
        final ArrayList<Object> segments = new ArrayList<>();
    }

    private static String attr(String attrs, String name) {
        if (attrs == null || attrs.isEmpty()) return null;
        Pattern p = Pattern.compile("(?:^|\\s)" + Pattern.quote(name) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");
        Matcher m = p.matcher(attrs);
        if (m.find()) return m.group(1) != null ? m.group(1) : m.group(2);
        return null;
    }

    private static String attrRole(String attrs) {
        if (attrs == null || attrs.isEmpty()) return "";
        Pattern p = Pattern.compile("(?:^|\\s)(?:[A-Za-z0-9_]+:)?role\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");
        Matcher m = p.matcher(attrs);
        if (m.find()) {
            String v = m.group(1) != null ? m.group(1) : m.group(2);
            return v == null ? "" : v;
        }
        return "";
    }

    private static int findTagEnd(String s, int start) {
        boolean q = false;
        char qc = 0;
        for (int i = start + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (q) {
                if (c == qc) q = false;
            } else if (c == '"' || c == '\'') {
                q = true;
                qc = c;
            } else if (c == '>') {
                return i;
            }
        }
        return -1;
    }

    private static int firstWs(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) return i;
        }
        return -1;
    }

    public static long parseTtmlTime(String s) {
        if (s == null) return -1;
        s = s.trim();
        if (s.isEmpty()) return -1;
        try {
            if (s.endsWith("ms")) return Math.round(Double.parseDouble(s.substring(0, s.length() - 2)));
            if (s.endsWith("s") && !s.contains(":")) {
                return Math.round(Double.parseDouble(s.substring(0, s.length() - 1)) * 1000.0);
            }
            if (s.contains(":")) {
                String[] parts = s.split(":");
                double hr = 0, min = 0, sec = 0;
                if (parts.length == 3) {
                    hr = Double.parseDouble(parts[0]);
                    min = Double.parseDouble(parts[1]);
                    sec = Double.parseDouble(parts[2]);
                } else if (parts.length == 2) {
                    min = Double.parseDouble(parts[0]);
                    sec = Double.parseDouble(parts[1]);
                }
                return Math.round(((hr * 60 + min) * 60 + sec) * 1000.0);
            }
            return Math.round(Double.parseDouble(s));
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String decodeXml(String s) {
        if (s == null || s.indexOf('&') < 0) return s == null ? "" : s;
        String r = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&apos;", "'").replace("&nbsp;", " ");
        Matcher m = NUM_ENTITY.matcher(r);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            try {
                int cp = Integer.parseInt(m.group(2), m.group(1).isEmpty() ? 10 : 16);
                m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
            } catch (Throwable t) {
                m.appendReplacement(sb, "");
            }
        }
        m.appendTail(sb);
        return sb.toString().replace("&amp;", "&");
    }

    // ------------------------------------------------------------------ LRCLIB lyricsfile YAML

    public static LyricDoc parseLrclibYaml(String yaml, String source) {
        LyricDoc doc = new LyricDoc(source);
        if (yaml == null || yaml.isEmpty()) return doc;
        ArrayList<LyricDoc.Line> out = new ArrayList<>();
        LyricDoc.Line cur = null;
        LyricDoc.Token curWord = null;
        boolean inWords = false;
        long lastWordStart = -1;
        for (String s : yaml.split("\\r?\\n")) {
            if (s.trim().isEmpty()) continue;
            Matcher lm = YAML_LINE_TEXT.matcher(s);
            if (lm.matches()) {
                if (cur != null) { closeYamlLine(cur, out); }
                cur = new LyricDoc.Line();
                cur.text = unquoteYaml(lm.group(1));
                cur.startMs = -1;
                cur.endMs = -1;
                curWord = null;
                inWords = false;
                lastWordStart = -1;
                continue;
            }
            if (cur == null) continue;
            if (s.trim().equals("words:")) { inWords = true; continue; }
            if (inWords) {
                Matcher wm = YAML_WORD_TEXT.matcher(s);
                if (wm.matches()) {
                    curWord = new LyricDoc.Token(-1, -1, unquoteYaml(wm.group(1)));
                    cur.tokens.add(curWord);
                    lastWordStart = -1;
                    continue;
                }
                Matcher wsm = YAML_WORD_START.matcher(s);
                if (wsm.matches()) {
                    long st = parseLong(wsm.group(1), -1);
                    if (curWord != null && lastWordStart < 0) {
                        curWord.startMs = st;
                        lastWordStart = st;
                        if (cur.tokens.size() >= 2) {
                            LyricDoc.Token prev = cur.tokens.get(cur.tokens.size() - 2);
                            if (prev.endMs <= prev.startMs) prev.endMs = st;
                        }
                    }
                    continue;
                }
            }
            Matcher sm = YAML_START.matcher(s);
            if (sm.find()) { cur.startMs = parseLong(sm.group(1), -1); continue; }
            Matcher em = YAML_END.matcher(s);
            if (em.find()) { cur.endMs = parseLong(em.group(1), -1); }
        }
        if (cur != null) closeYamlLine(cur, out);
        finalizeDoc(doc, out, false, false);
        return doc;
    }

    private static void closeYamlLine(LyricDoc.Line l, List<LyricDoc.Line> out) {
        if (l.text == null || l.text.trim().isEmpty()) return;
        if (isNoise(l.text)) return;
        // 修正词结束时间
        for (int i = 0; i < l.tokens.size(); i++) {
            LyricDoc.Token tk = l.tokens.get(i);
            if (tk.startMs < 0 && l.startMs >= 0) tk.startMs = l.startMs;
            if (tk.endMs <= tk.startMs) {
                if (i + 1 < l.tokens.size() && l.tokens.get(i + 1).startMs > tk.startMs) {
                    tk.endMs = l.tokens.get(i + 1).startMs;
                } else if (l.endMs > tk.startMs) {
                    tk.endMs = l.endMs;
                } else {
                    tk.endMs = tk.startMs + Math.max(120, tk.text.length() * 160L);
                }
            }
        }
        if (l.startMs < 0 && !l.tokens.isEmpty()) l.startMs = l.tokens.get(0).startMs;
        out.add(l);
    }

    private static String unquoteYaml(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() >= 2 && s.startsWith("'") && s.endsWith("'")) {
            s = s.substring(1, s.length() - 1).replace("''", "'");
        } else if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        return s;
    }

    // ------------------------------------------------------------------ 收尾与工具

    private static void finalizeDoc(LyricDoc doc, List<LyricDoc.Line> in, boolean capGap, boolean synthIfNeeded) {
        LyricDoc.sortLines(in);
        ArrayList<LyricDoc.Line> list = new ArrayList<>();
        long lastStart = Long.MIN_VALUE;
        String lastText = "";
        for (LyricDoc.Line l : in) {
            if (l == null) continue;
            if (l.text == null) l.text = "";
            l.text = l.text.trim();
            if (l.text.isEmpty() || isNoise(l.text)) continue;
            if (l.startMs == lastStart && l.text.equals(lastText)) continue;
            // 同一时间戳的重复（如翻译行）跳过，避免重叠
            if (l.startMs == lastStart) continue;
            list.add(l);
            lastStart = l.startMs;
            lastText = l.text;
        }
        int n = list.size();
        boolean anyReal = false;
        boolean anyMulti = false;
        for (int i = 0; i < n; i++) {
            LyricDoc.Line l = list.get(i);
            if (l.tokens.size() >= 2 && hasDistinctStarts(l)) anyReal = true;
            long nextStart = i + 1 < n ? list.get(i + 1).startMs : -1;
            if (l.startMs < 0) l.startMs = 0;
            if (l.endMs <= l.startMs) {
                long est = estimateDuration(l);
                if (nextStart > l.startMs) {
                    l.endMs = capGap ? Math.min(nextStart, l.startMs + est) : nextStart;
                    if (l.endMs <= l.startMs) l.endMs = l.startMs + 800;
                } else {
                    l.endMs = l.startMs + est;
                }
            } else if (nextStart > l.startMs && l.endMs > nextStart) {
                l.endMs = nextStart;
            }
            if (l.endMs <= l.startMs) l.endMs = l.startMs + 800;
            // 只有整行一个 token 且文本等于整行 → 视作行级时间，改按字符权重估算逐字时间
            if (l.tokens.size() == 1) {
                LyricDoc.Token only = l.tokens.get(0);
                String a = only.text == null ? "" : only.text.trim();
                if (a.equals(l.text) && only.startMs <= l.startMs + 120 && l.endMs - l.startMs > 600) {
                    l.tokens.clear();
                }
            }
            if (l.tokens.isEmpty()) synthesizeTokens(l);
            else normalizeTokens(l);
        }
        doc.lines.clear();
        doc.lines.addAll(list);
        // 判定是否真·逐字：真实时间戳来自 TTML/YRC/LRCLIB words；LRC 估算只算 wordLevel
        boolean word = false;
        for (LyricDoc.Line l : list) {
            if (l.tokens.size() >= 2 && hasDistinctStarts(l)) { word = true; break; }
        }
        doc.wordLevel = word;
        doc.realWord = anyReal;
    }

    private static boolean hasDistinctStarts(LyricDoc.Line l) {
        if (l.tokens.size() < 2) return false;
        long first = l.tokens.get(0).startMs;
        for (int k = 1; k < l.tokens.size(); k++) {
            if (l.tokens.get(k).startMs != first) return true;
        }
        return false;
    }

    private static void normalizeTokens(LyricDoc.Line l) {
        // 排序（稳定）
        for (int i = 1; i < l.tokens.size(); i++) {
            LyricDoc.Token k = l.tokens.get(i);
            int j = i - 1;
            while (j >= 0 && l.tokens.get(j).startMs > k.startMs) {
                l.tokens.set(j + 1, l.tokens.get(j));
                j--;
            }
            l.tokens.set(j + 1, k);
        }
        int n = l.tokens.size();
        trimTokens(l.tokens);
        n = l.tokens.size();
        for (int i = 0; i < n; i++) {
            LyricDoc.Token tk = l.tokens.get(i);
            if (tk.text == null) tk.text = "";
            if (tk.startMs < l.startMs) tk.startMs = l.startMs;
            if (tk.startMs >= l.endMs) tk.startMs = Math.max(l.startMs, l.endMs - 1);
            long nextS = i + 1 < n ? l.tokens.get(i + 1).startMs : l.endMs;
            if (nextS < tk.startMs) nextS = tk.startMs;
            if (tk.endMs <= tk.startMs || tk.endMs > nextS) tk.endMs = nextS;
            if (tk.endMs <= tk.startMs) tk.endMs = Math.min(l.endMs, tk.startMs + 60);
            if (tk.endMs <= tk.startMs) tk.endMs = tk.startMs + 1;
            if (i + 1 < n && l.tokens.get(i + 1).startMs < tk.endMs) {
                l.tokens.get(i + 1).startMs = tk.endMs;
            }
        }
    }

    /** 把一行普通文本拆成中文单字 / 英文单词 token，并按权重分配逐字时间。 */
    static void synthesizeTokens(LyricDoc.Line l) {
        ArrayList<LyricDoc.Token> toks = new ArrayList<>();
        String text = l.text == null ? "" : l.text;
        int i = 0, len = text.length();
        while (i < len) {
            int cp = text.codePointAt(i);
            int cc = Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) {
                if (isCjk(cp)) {
                    toks.add(new LyricDoc.Token(0, 0, new String(Character.toChars(cp))));
                    i += cc;
                } else {
                    int j = i;
                    while (j < len) {
                        int c2 = text.codePointAt(j);
                        int cc2 = Character.charCount(c2);
                        if (Character.isLetterOrDigit(c2) && !isCjk(c2)) {
                            j += cc2;
                        } else if ((c2 == '\'' || c2 == '’' || c2 == '-') && j + cc2 < len) {
                            int c3 = text.codePointAt(j + cc2);
                            if (Character.isLetterOrDigit(c3) && !isCjk(c3)) j += cc2;
                            else break;
                        } else {
                            break;
                        }
                    }
                    toks.add(new LyricDoc.Token(0, 0, text.substring(i, j)));
                    i = j;
                }
            } else if (Character.isWhitespace(cp)) {
                int j = i;
                while (j < len) {
                    int c2 = text.codePointAt(j);
                    if (!Character.isWhitespace(c2)) break;
                    j += Character.charCount(c2);
                }
                String ws = text.substring(i, j);
                if (!toks.isEmpty()) toks.get(toks.size() - 1).text += ws;
                else toks.add(new LyricDoc.Token(0, 0, ws));
                i = j;
            } else {
                String sym = new String(Character.toChars(cp));
                if (!toks.isEmpty()) toks.get(toks.size() - 1).text += sym;
                else toks.add(new LyricDoc.Token(0, 0, sym));
                i += cc;
            }
        }
        trimTokens(toks);
        if (toks.isEmpty()) return;
        long dur = Math.max(1, l.endMs - l.startMs);
        double total = 0;
        double[] ws = new double[toks.size()];
        for (int k = 0; k < toks.size(); k++) {
            double w = weightOf(toks.get(k).text);
            if (w <= 0) w = 0.35;
            ws[k] = w;
            total += w;
        }
        if (total <= 0) total = toks.size();
        long acc = l.startMs;
        for (int k = 0; k < toks.size(); k++) {
            toks.get(k).startMs = acc;
            long step = k == toks.size() - 1 ? (l.endMs - acc) : Math.round(dur * ws[k] / total);
            if (step < 1) step = 1;
            acc += step;
            if (acc > l.endMs) acc = l.endMs;
            toks.get(k).endMs = k == toks.size() - 1 ? l.endMs : acc;
        }
        // 修复被截断导致的零时长
        for (int k = 0; k < toks.size(); k++) {
            LyricDoc.Token tk = toks.get(k);
            if (tk.endMs <= tk.startMs) tk.endMs = Math.min(l.endMs, tk.startMs + 1);
        }
        l.tokens.clear();
        l.tokens.addAll(toks);
    }

    private static double weightOf(String s) {
        if (s == null) return 0;
        double w = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isWhitespace(cp)) continue;
            if (Character.isLetterOrDigit(cp)) {
                w += isCjk(cp) ? 1.0 : 0.52;
            } else {
                w += 0.10;
            }
        }
        return w;
    }

    private static void trimTokens(List<LyricDoc.Token> toks) {
        if (toks == null || toks.isEmpty()) return;
        LyricDoc.Token first = toks.get(0);
        if (first.text != null) first.text = ltrim(first.text);
        LyricDoc.Token last = toks.get(toks.size() - 1);
        if (last.text != null) last.text = rtrim(last.text);
        for (int i = toks.size() - 1; i >= 0; i--) {
            if (toks.get(i).text == null || toks.get(i).text.isEmpty()) toks.remove(i);
        }
    }

    private static String ltrim(String s) {
        int i = 0;
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return s.substring(i);
    }

    private static String rtrim(String s) {
        int j = s.length();
        while (j > 0 && Character.isWhitespace(s.charAt(j - 1))) j--;
        return s.substring(0, j);
    }

    private static boolean isCjk(int cp) {
        return (cp >= 0x2E80 && cp <= 0x9FFF)
                || (cp >= 0xF900 && cp <= 0xFAFF)
                || (cp >= 0xAC00 && cp <= 0xD7AF)
                || (cp >= 0x20000 && cp <= 0x2FA1F);
    }

    static boolean isNoise(String text) {
        if (text == null) return true;
        String t = text.trim();
        if (t.isEmpty()) return true;
        if (t.contains("未经许可不得翻唱") || t.contains("未经授权不得使用") || t.contains("未经允许不得翻唱")) return true;
        if (CREDIT.matcher(t).find()) return true;
        boolean hasVisible = false;
        boolean hasNote = t.indexOf('♪') >= 0 || t.indexOf('♫') >= 0;
        for (int i = 0; i < t.length(); ) {
            int cp = t.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetterOrDigit(cp)) { hasVisible = true; break; }
            if (cp == '♪' || cp == '♫') { hasVisible = true; break; }
            if (cp > 0x2E80 && Character.getType(cp) == Character.OTHER_LETTER) { hasVisible = true; break; }
        }
        if (hasVisible) return false;
        return !hasNote;
    }

    private static long estimateDuration(LyricDoc.Line l) {
        int c = l.text == null ? 0 : l.text.length();
        long est = 1400L + c * 170L;
        return Math.max(1800L, Math.min(6500L, est));
    }

    private static long parseLong(String s, long def) {
        try { return Long.parseLong(s.trim()); } catch (Throwable t) { return def; }
    }
}