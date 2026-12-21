package com.vos.iosbar;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 歌词候选匹配与标题规范化（移植自 HyperBar 的 LyricMatcher / OnlineLyricFetcher 思路）。
 *
 * 只用于在线取词的候选评分、搜索词变体、版本过滤和制作信息过滤，不修改显示文本。
 */
final class LyricMatch {
    private static final Pattern STRIP_REGEX = Pattern.compile("[\\s\\p{P}\\p{S}·•♪♫]+");
    private static final Pattern CREDIT_PREFIX_REGEX = Pattern.compile(
            "^(?:作词|作曲|编曲|词曲|制作人|原唱|演唱|主唱|词|曲|和声|吉他|贝斯|鼓|混音|母带|录音|监制|出品|发行"
                    + "|lyric|lyrics|composed|arranged|produced|vocal)\\s*[:：]",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern BRACKET_SUFFIX = Pattern.compile(
            "\\s*[\\[(（【][^\\]）)】]*(?:live|remaster|ver\\.|version|feat\\.|ft\\.|伴奏|dj|remix|現場|现场"
                    + "|純音樂|纯音乐|主題曲|主题曲|插曲|片尾曲|片頭曲|片头曲)[^\\]）)】]*[\\])）】]",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FEAT_SUFFIX = Pattern.compile(
            "\\s*[-–—]\\s*(?:feat\\.|ft\\.|live).*$", Pattern.CASE_INSENSITIVE);
    private static final Pattern CAPTION_SUFFIX = Pattern.compile(
            "[(（\\[【]([^()（）\\[\\]【】]+)[)）\\]】]$");
    private static final Pattern EDITION_MARKER = Pattern.compile(
            "\\d|版|加速|降速|减速|变速|慢速|升调|降调|重制|重录|混音|改编|串烧|翻唱|伴奏|现场|演唱会|纯音乐|合唱|独唱"
                    + "|清唱|片段|铃声|live|remix|cover|feat\\.|ft\\.|dj|remaster|ver\\.|version",
            Pattern.CASE_INSENSITIVE);

    /** 时长差超过这个值就认为不是同一录音版本。 */
    static final long MAX_DURATION_DIFF_MS = 2500L;

    /** 目标曲目的元数据（来自媒体会话 / 桥广播）。 */
    static final class Meta {
        final String title;
        final String artist;
        final String album;
        final long durationMs;
        final String pkg;

        Meta(String title, String artist, String album, long durationMs, String pkg) {
            this.title = title == null ? "" : title.trim();
            this.artist = artist == null ? "" : artist.trim();
            this.album = album == null ? "" : album.trim();
            this.durationMs = Math.max(0L, durationMs);
            this.pkg = pkg == null ? "" : pkg;
        }
    }

    private LyricMatch() {}

    /** 去掉空白/标点/符号 → 转简体 → 小写。 */
    static String normalize(String text) {
        if (text == null) return "";
        String s = ChineseScript.toSimplified(text).toLowerCase(Locale.ROOT).trim();
        return STRIP_REGEX.matcher(s).replaceAll("");
    }

    /** 作词 / 作曲 / 编曲 … 这类制作信息行。空行也算（HyperBar 同款语义）。 */
    static boolean isCreditLine(String text) {
        if (text == null) return true;
        String t = ChineseScript.toSimplified(text.trim());
        if (t.isEmpty()) return true;
        return CREDIT_PREFIX_REGEX.matcher(t).find();
    }

    /** 纯音乐 / 占位行：解析时当作句尾标记而不是歌词。 */
    static boolean isMarkerText(String text) {
        if (text == null) return true;
        String plain = text.trim();
        if (plain.isEmpty() || plain.equals("//")) return true;
        String simp = ChineseScript.toSimplified(plain);
        simp = simp.replace(" ", "");
        return simp.equals("纯音乐，请欣赏") || simp.equals("纯音乐,请欣赏")
                || simp.equals("纯音乐请欣赏") || simp.equals("纯音乐");
    }

    /** 翻译轨里的大模型/平台声明，不算翻译正文。 */
    static boolean isTranslationCreditBoilerplate(String s) {
        if (s == null || s.isEmpty()) return false;
        String simp = ChineseScript.toSimplified(s);
        return simp.contains("翻译由") || simp.contains("大模型提供")
                || simp.startsWith("翻译：") || simp.startsWith("翻译:");
    }

    /** bigram Dice 相似度（0..1）。 */
    static double similarityScore(String a, String b) {
        if (a == null || b == null) return 0.0;
        if (a.equals(b)) return 1.0;
        if (a.contains(b) || b.contains(a)) {
            int shorter = Math.min(a.length(), b.length());
            int longer = Math.max(a.length(), b.length());
            if (longer == 0) return 0.0;
            return Math.max(0.75, (double) shorter / longer);
        }
        List<String> ba = bigrams(a);
        List<String> bb = bigrams(b);
        if (ba.isEmpty() || bb.isEmpty()) return 0.0;
        HashMap<String, Integer> counts = new HashMap<>(bb.size() * 2);
        for (String bg : bb) {
            Integer c = counts.get(bg);
            counts.put(bg, c == null ? 1 : c + 1);
        }
        int overlap = 0;
        for (String bg : ba) {
            Integer c = counts.get(bg);
            if (c != null && c > 0) {
                overlap++;
                counts.put(bg, c - 1);
            }
        }
        return (2.0 * overlap) / (ba.size() + bb.size());
    }

    private static List<String> bigrams(String s) {
        List<String> out = new ArrayList<>();
        if (s.length() < 2) {
            out.add(s);
            return out;
        }
        for (int i = 0; i < s.length() - 1; i++) {
            out.add(s.substring(i, i + 2));
        }
        return out;
    }

    /** 候选歌手是否与目标歌手匹配（包含 / 逐 token）。目标歌手为空时视为通过。 */
    static boolean isArtistMatched(String targetArtist, String candArtist) {
        String normTarget = normalize(targetArtist);
        if (normTarget.isEmpty()) return true;
        String normCand = normalize(candArtist);
        if (normCand.isEmpty()) return false;
        return normCand.contains(normTarget) || normTarget.contains(normCand)
                || anyArtistTokenMatches(targetArtist, candArtist);
    }

    private static boolean anyArtistTokenMatches(String a, String b) {
        List<String> tokensA = artistTokens(a);
        List<String> tokensB = artistTokens(b);
        for (String ta : tokensA) {
            for (String tb : tokensB) {
                if (ta.equals(tb) || ta.contains(tb) || tb.contains(ta)) return true;
            }
        }
        return false;
    }

    private static List<String> artistTokens(String s) {
        List<String> out = new ArrayList<>();
        if (s == null) return out;
        for (String part : s.split("[/,，、&;；]")) {
            String t = normalize(part);
            if (t.length() >= 2) out.add(t);
        }
        return out;
    }

    static boolean containsCjk(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) return true;
        }
        return false;
    }

    /** 歌名里是否带 Live / Remix / 伴奏 / 现场 等版本关键词。 */
    static boolean hasVariantKeyword(String title) {
        if (title == null) return false;
        String lower = ChineseScript.toSimplified(title).toLowerCase(Locale.ROOT);
        return lower.contains("remaster") || lower.contains("version") || lower.contains("ver.")
                || lower.contains("live") || lower.contains("dj") || lower.contains("remix")
                || lower.contains("beat") || lower.contains("instrumental") || lower.contains("karaoke")
                || lower.contains("sped up") || lower.contains("伴奏") || lower.contains("纯音乐")
                || lower.contains("翻唱") || lower.contains("cover") || lower.contains("合唱版")
                || lower.contains("钢琴版") || lower.contains("吉他版") || lower.contains("慢摇")
                || lower.contains("串烧") || lower.contains("演唱会") || lower.contains("现场");
    }

    /**
     * 候选是否可接受：歌手必须匹配；已知双方时长时差不能超过 2.5s；带 Live/伴奏 等版本
     * 关键词的候选，目标不是同版本时拒绝；无时长时只允许歌名归一化后完全相等或歌手匹配。
     */
    static boolean acceptsVersion(Meta meta, String title, String artist, long durationMs) {
        if (meta == null || title == null || title.trim().isEmpty()) return false;
        if (!isArtistMatched(meta.artist, artist)) return false;
        boolean knownDuration = meta.durationMs > 0L && durationMs > 0L;
        if (knownDuration && Math.abs(meta.durationMs - durationMs) > MAX_DURATION_DIFF_MS) return false;
        // 歌手和时长都未知时，至少要求歌名归一化后完全一致，避免完全没有信息还乱配；
        // 其余情况比 HyperBar 稍微保守放宽，保住旧版“只靠歌名”也能出词的场景。
        if (!knownDuration && meta.artist.trim().isEmpty()) {
            return normalize(meta.title).equals(normalize(title));
        }
        if (normalize(meta.title).equals(normalize(title))) return true;
        if (hasVariantKeyword(meta.title) || hasVariantKeyword(title)) return false;
        // 丢弃歌名末尾未标注的括号 caption 是很弱的信息；只在歌手匹配且双方时长都已知时放宽。
        boolean allowCaption = knownDuration && !normalize(meta.artist).isEmpty();
        String base = normalize(cleanSongTitle(meta.title, allowCaption));
        return !base.isEmpty() && base.equals(normalize(cleanSongTitle(title, allowCaption)));
    }

    /**
     * 候选打分：歌名精确 +70 / 包含 +35 / 不匹配 -40；歌手匹配 +60 / 中文不重叠 -90 /
     * 跨语种或合辑 -50；专辑相同 +20；版本关键词 -50；时长按接近程度分档 +85…-110。
     */
    static int scoreCandidate(String targetTitle, String targetArtist, long targetDurMs,
                              String candTitle, String candArtist, long candDurMs,
                              int rankBonus, String targetAlbum, String candAlbum) {
        String normTargetTitle = normalize(targetTitle);
        String normTargetArtist = normalize(targetArtist);
        String normCandTitle = normalize(candTitle);
        String normCandArtist = normalize(candArtist);

        int score = rankBonus;
        if (targetAlbum != null && candAlbum != null && !targetAlbum.trim().isEmpty()
                && !candAlbum.trim().isEmpty()
                && normalize(targetAlbum).equals(normalize(candAlbum))) {
            score += 20;
        }
        if (normCandTitle.equals(normTargetTitle)) {
            score += 70;
        } else if (normCandTitle.contains(normTargetTitle) || normTargetTitle.contains(normCandTitle)) {
            score += 35;
        } else {
            score -= 40;
        }

        if (!normTargetArtist.isEmpty()) {
            if (isArtistMatched(targetArtist, candArtist)) {
                score += 60;
            } else if (containsCjk(normTargetArtist) && containsCjk(normCandArtist)) {
                // 双方都是中文歌手名却完全没有重叠 → 几乎可以肯定是翻唱
                score -= 90;
            } else {
                // 跨语种（Jay Chou vs 周杰伦）或合辑
                score -= 50;
            }
        }

        boolean targetVariant = hasVariantKeyword(targetTitle);
        boolean candVariant = hasVariantKeyword(candTitle);
        if (candVariant && !targetVariant) {
            score -= 50;
        }

        if (targetDurMs > 0L && candDurMs > 0L) {
            long diff = Math.abs(candDurMs - targetDurMs);
            if (diff <= 300L) score += 85;
            else if (diff <= 800L) score += 60;
            else if (diff <= 1500L) score += 30;
            else if (diff <= 2500L) score += 5;
            else if (diff <= 5000L) score -= 10;
            else if (diff <= 12000L) score -= 25;
            else score -= 110;
        }
        return score;
    }

    static String cleanSongTitle(String raw) {
        return cleanSongTitle(raw, true);
    }

    static String cleanSongTitle(String raw, boolean allowCaption) {
        if (raw == null) return "";
        String title = FEAT_SUFFIX.matcher(BRACKET_SUFFIX.matcher(raw).replaceAll("")).replaceAll("").trim();
        if (allowCaption) {
            String base = lyricCaptionBase(title);
            if (base != null) return base;
        }
        return title;
    }

    /** 一些词库会把一句歌词或说明接在歌名后的括号里，仅当它是纯中文且不含版本标记时才去掉。 */
    static String lyricCaptionBase(String title) {
        if (title == null) return null;
        Matcher m = CAPTION_SUFFIX.matcher(title);
        if (!m.find()) return null;
        String caption = ChineseScript.toSimplified(m.group(1));
        int cjk = 0;
        for (int i = 0; i < caption.length(); i++) {
            char c = caption.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) cjk++;
        }
        if (cjk < 4 || EDITION_MARKER.matcher(caption).find()) return null;
        String base = title.substring(0, m.start()).trim();
        return base.isEmpty() ? null : base;
    }

    /**
     * 生成去重后的搜索变体：原名、去版本括号后的歌名、转简体后的原名、转简体后的歌名。
     * 每项是 {title, artist}。
     */
    static List<String[]> buildQueryVariants(String rawTitle, String cleanedTitle, String artist) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        List<String[]> out = new ArrayList<>();
        String a = artist == null ? "" : artist;
        String raw = rawTitle == null ? "" : rawTitle;
        String clean = cleanedTitle == null ? "" : cleanedTitle;
        addVariant(seen, out, raw, a);
        addVariant(seen, out, clean, a);
        String simpRaw = ChineseScript.toSimplified(raw);
        String simpClean = ChineseScript.toSimplified(clean);
        String simpArtist = ChineseScript.toSimplified(a);
        addVariant(seen, out, simpRaw, simpArtist);
        addVariant(seen, out, simpClean, simpArtist);
        return out;
    }

    private static void addVariant(LinkedHashSet<String> seen, List<String[]> out,
                                   String title, String artist) {
        if (title == null || title.trim().isEmpty()) return;
        String key = title.trim() + "\u0001" + (artist == null ? "" : artist.trim());
        if (seen.add(key)) {
            out.add(new String[]{title.trim(), artist == null ? "" : artist.trim()});
        }
    }

    /** QQ 歌词接口里常见的 HTML 实体还原。 */
    static String unescapeHtml(String raw) {
        if (raw == null || raw.indexOf('&') < 0) return raw;
        return raw.replace("&apos;", "'").replace("&#39;", "'").replace("&#x27;", "'")
                .replace("&quot;", "\"").replace("&amp;", "&").replace("&nbsp;", " ");
    }

    /** 按字数估算一句歌词的实际演唱时长（长间奏不拉长唱时）。 */
    static long estimateVocalDurationMs(String text) {
        if (text == null || text.trim().isEmpty()) return 2000L;
        int cjk = 0;
        int latinWords = 0;
        boolean inLatin = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean isCjk = (c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3040 && c <= 0x30FF)
                    || (c >= 0xAC00 && c <= 0xD7AF);
            if (isCjk) {
                cjk++;
                inLatin = false;
            } else if (Character.isLetterOrDigit(c)) {
                if (!inLatin) latinWords++;
                inLatin = true;
            } else {
                inLatin = false;
            }
        }
        long estimated = cjk * 245L + latinWords * 300L + 450L;
        return Math.max(1200L, Math.min(6800L, estimated));
    }
}
