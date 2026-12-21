package com.vos.iosbar;

import java.net.HttpURLConnection;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 歌词请求纪元：每次新歌 / 清空 / 手动重取都 begin() 递增序号，旧歌线程返回时 isCurrent()
 * 为 false，结果直接丢弃，不会覆盖新歌歌词。
 *
 * 同时登记正在进行的 HTTP 连接，纪元失效时 disconnect()，让旧请求尽快退出。
 */
final class LyricEpoch {
    private static final AtomicLong CURRENT = new AtomicLong(0L);
    private static final Set<HttpURLConnection> ACTIVE =
            Collections.newSetFromMap(new ConcurrentHashMap<HttpURLConnection, Boolean>());

    private LyricEpoch() {}

    /** 开始一次新的取词；旧纪元和旧连接全部作废。 */
    static long begin() {
        long e = CURRENT.incrementAndGet();
        cancelActive();
        return e;
    }

    /** 切歌 / 清空 / 停用时作废旧请求。 */
    static void invalidate() {
        CURRENT.incrementAndGet();
        cancelActive();
    }

    static long current() {
        return CURRENT.get();
    }

    static boolean isCurrent(long epoch) {
        return epoch == CURRENT.get();
    }

    static void track(HttpURLConnection c) {
        if (c != null) ACTIVE.add(c);
    }

    static void untrack(HttpURLConnection c) {
        if (c != null) ACTIVE.remove(c);
    }

    private static void cancelActive() {
        for (HttpURLConnection c : new java.util.ArrayList<>(ACTIVE)) {
            ACTIVE.remove(c);
            try {
                c.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }
}
