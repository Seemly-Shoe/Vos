package com.vos.iosbar;

/**
 * 播放时钟的换歌衔接（移植自 HyperBar PlaybackClock 的旧尾隔离部分）。
 *
 * 换歌后播放器有时还会短暂上报上一首的播放位置；在 1.2 秒交接窗口内，如果位置仍贴着
 * 上一首的旧尾，就把当前歌的位置钉在 0，避免新歌歌词停在上一首的位置上。
 * 暂停冻结 / 恢复重置 / seek 跳转等逻辑仍由 IslandLyrics 自己的锚点机制负责。
 */
final class PlaybackClock {
    private static final long OLD_TAIL_MS = 5_000L;
    private static final long STALE_ANCHOR_MS = 500L;
    private static final long HANDOVER_MS = 1_200L;

    private long trackAdoptedElapsedMs;
    private long previousPositionMs;
    private boolean adopted;

    void reset() {
        trackAdoptedElapsedMs = 0L;
        previousPositionMs = 0L;
        adopted = false;
    }

    /**
     * @param nowElapsedMs     当前 elapsedRealtime
     * @param previousPositionMs 换歌前最后一次显示的位置（未知传 -1）
     */
    void adoptTrack(long nowElapsedMs, long previousPositionMs) {
        this.trackAdoptedElapsedMs = nowElapsedMs;
        this.previousPositionMs = Math.max(0L, previousPositionMs);
        this.adopted = true;
    }

    /** 换歌后的交接窗口内（1.2s），位置跳变可能只是上一首的旧尾，不当作重播回退。 */
    boolean inHandover(long nowElapsedMs) {
        if (!adopted) return false;
        long age = nowElapsedMs - trackAdoptedElapsedMs;
        return age >= 0L && age < HANDOVER_MS;
    }

    /** 旧尾隔离：返回修正后的位置（命中旧尾时返回 0）。 */
    long isolate(long nowElapsedMs, long positionMs) {
        if (!adopted) return positionMs;
        long age = nowElapsedMs - trackAdoptedElapsedMs;
        if (previousPositionMs >= OLD_TAIL_MS && age >= 0L && age < HANDOVER_MS) {
            if (Math.abs(positionMs - previousPositionMs) <= STALE_ANCHOR_MS + age * 2L) {
                return 0L;
            }
            // 已经读到明显不同的新位置，认为交接完成，之后 seek 回旧数值也属于新歌。
            previousPositionMs = 0L;
        }
        return positionMs;
    }

    static long clamp(long positionMs, long durationMs) {
        // 仅在时长看起来合理（>5s）时才钳制，防止个别播放器把毫秒/秒写错把歌词截死
        if (durationMs >= 5_000L) return Math.max(0L, Math.min(positionMs, durationMs));
        return Math.max(0L, positionMs);
    }
}
