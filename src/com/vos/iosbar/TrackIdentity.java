package com.vos.iosbar;

/**
 * 曲目身份判定（移植自 HyperBar TrackIdentity 的字段补齐合并思路）。
 *
 * 播放器常常分几次才把歌手 / 专辑 / 时长补齐；同一个 mediaId 下这些字段补齐不应被当成
 * 换歌，否则会清空歌词并反复重新取词。
 */
final class TrackIdentity {
    private TrackIdentity() {}

    static boolean continues(String pkgA, String titleA, String artistA, String albumA, long durA,
                             String pkgB, String titleB, String artistB, String albumB, long durB) {
        if (titleA == null || titleA.isEmpty()) return false;
        if (titleB == null || !titleA.equalsIgnoreCase(titleB)) return false;
        if (!blankOrEqual(pkgA, pkgB, true)) return false;
        if (!compatible(artistA, artistB)) return false;
        if (!compatible(albumA, albumB)) return false;
        if (durA > 0L && durB > 0L && durA != durB) return false;
        return true;
    }

    private static boolean compatible(String old, String next) {
        if (old == null || old.trim().isEmpty()) return true;
        if (next == null || next.trim().isEmpty()) return true;
        return old.trim().equalsIgnoreCase(next.trim());
    }

    private static boolean blankOrEqual(String a, String b, boolean ignoreCase) {
        if (a == null || a.isEmpty() || b == null || b.isEmpty()) return true;
        return ignoreCase ? a.equalsIgnoreCase(b) : a.equals(b);
    }
}
