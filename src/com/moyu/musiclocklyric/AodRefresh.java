package com.moyu.musiclocklyric;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 全屏 AOD 刷新触发器。
 *
 * 全屏息屏显示进入 DOZE_SUSPEND 后，普通 View.invalidate() 只会标记脏区，
 * 系统不会为普通视图持续合成新帧，因此歌词/动画会停在进入 AOD 时的第一帧。
 * 原生音乐锁屏在 AOD 下通过 KeyguardMusicWidgetManager.onWidgetUpdateNeedRefresh(true)
 * → KeyguardViewContainerController.updateMusicWidgetStateInAod(true)
 * → FullAodGlobalRefreshHelper.onOriginMusicWidgetUpdate(true)
 * 让系统短暂回到 DOZE 状态完成一次合成刷新（约 35ms 后回到 DOZE_SUSPEND）。
 *
 * 本类复用这条原生刷新链路：歌词覆盖层在 AOD 下每 250ms 先 invalidate，再调用 request()，
 * 让系统在低功耗前提下按 4fps 刷新模块背景与歌词，不再冻结在进入 AOD 的第一帧。
 */
final class AodRefresh {
    private static final String TAG = "MusicLockLyric";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile ClassLoader pluginCl;
    private static volatile ClassLoader musicCl;
    private static volatile Object musicCallback;
    private static volatile Method musicCallbackMethod;
    private static volatile Method lockAlbumGetMethod;
    private static volatile Field lockAlbumRemoteField;
    private static volatile Object manager;
    private static volatile Field controllerField;
    private static volatile Method updateInAodMethod;
    private static volatile Field callbackField;
    private static volatile Method callbackMethod;
    private static volatile long lastRequestMs = 0L;
    private static volatile boolean loggedOnce = false;
    private static volatile boolean warned = false;

    private AodRefresh() {}

    /** ModuleEntry 在插件包加载时传入插件 ClassLoader。 */
    static void install(ClassLoader cl) {
        if (cl != null) pluginCl = cl;
    }

    /** 歌词覆盖层构造时传入音乐包 ClassLoader，用于从 s4.l 单例拿到原生 IKeyguardMusicCallback。 */
    static void setMusicClassLoader(ClassLoader cl) {
        if (cl != null) musicCl = cl;
    }

    /** ModuleEntry Hook KeyguardMusicWidgetManager 时传入实例，作为控制器路径失败时的兜底。 */
    static void setManager(Object mgr) {
        if (mgr != null) manager = mgr;
    }

    /** 请求系统对全屏 AOD 做一次合成刷新；必须在主线程调用（非主线程会自动 post 到主线程）。 */
    static void request() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(AodRefresh::requestNow);
            return;
        }
        requestNow();
    }

    private static void requestNow() {
        // 防止同一帧/同一位置被重复触发；4Hz 已足够驱动 AOD 下的位置推进
        long now = SystemClock.uptimeMillis();
        if (now - lastRequestMs < 120L) return;
        lastRequestMs = now;
        // 主路径：直接调用插件 KeyguardViewContainerController.get().updateMusicWidgetStateInAod(true)；
        // 兜底 1：音乐包 s4.l.c.mCallback.onWidgetUpdateNeedRefresh(true)（与原生 AOD 刷新同一条回调链）；
        // 兜底 2：KeyguardMusicWidgetManager.mMusicCallback.onWidgetUpdateNeedRefresh(true)。
        boolean ok = requestByController();
        if (!ok) ok = requestByMusicCallback();
        if (!ok) ok = requestByCallback();
        if (ok && !loggedOnce) {
            loggedOnce = true;
            MllLog.i(TAG, "AOD refresh request path ready");
        }
    }

    /**
     * 音乐包原生回调路径：s4.l.m().c 是 KeyguardMusicRemoteManager，其 mCallback 是插件注入的
     * IKeyguardMusicCallback 代理；调用 onWidgetUpdateNeedRefresh(true) 会直接进入插件
     * KeyguardViewContainerController.updateMusicWidgetStateInAod(true)，与原生 AOD 刷新一致。
     */
    private static boolean requestByMusicCallback() {
        try {
            Object cb = resolveMusicCallback();
            if (cb == null) return false;
            Method m = musicCallbackMethod;
            if (m == null) {
                try {
                    m = cb.getClass().getMethod("onWidgetUpdateNeedRefresh", boolean.class);
                } catch (Throwable t) {
                    ClassLoader cl = cb.getClass().getClassLoader();
                    Class<?> iface = Class.forName("com.vivo.musicwidgetmix.remote.IKeyguardMusicCallback", false, cl);
                    m = iface.getMethod("onWidgetUpdateNeedRefresh", boolean.class);
                }
                m.setAccessible(true);
                musicCallbackMethod = m;
            }
            m.invoke(cb, true);
            return true;
        } catch (Throwable t) {
            musicCallback = null;
            musicCallbackMethod = null;
            lockAlbumGetMethod = null;
            lockAlbumRemoteField = null;
            return false;
        }
    }

    private static Object resolveMusicCallback() {
        // 每次从 s4.l 单例读取当前远端管理器的 mCallback，避免插件重建后持有已失效的旧代理。
        Object cb;
        ClassLoader cl = musicCl;
        if (cl == null) return null;
        try {
            Method get = lockAlbumGetMethod;
            Field remoteField = lockAlbumRemoteField;
            if (get == null || remoteField == null) {
                Class<?> lm = Class.forName("s4.l", false, cl);
                get = lm.getMethod("m");
                get.setAccessible(true);
                remoteField = findField(lm, "c", "f17511c");
                if (remoteField == null) return null;
                remoteField.setAccessible(true);
                lockAlbumGetMethod = get;
                lockAlbumRemoteField = remoteField;
            }
            Object lockAlbum = get.invoke(null);
            if (lockAlbum == null) return null;
            Object remote = remoteField.get(lockAlbum);
            if (remote == null) return null;
            Field cbField = findField(remote.getClass(), "mCallback", "f13516m");
            if (cbField == null) return null;
            cbField.setAccessible(true);
            cb = cbField.get(remote);
            if (cb != null) musicCallback = cb;
            return cb;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Field findField(Class<?> cls, String... names) {
        for (String name : names) {
            try {
                return cls.getDeclaredField(name);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 插件路径兜底：KeyguardViewContainerController.get().updateMusicWidgetStateInAod(true)。 */
    private static boolean requestByController() {
        ClassLoader cl = pluginCl;
        if (cl == null) {
            Object mgr = manager;
            if (mgr != null) cl = mgr.getClass().getClassLoader();
        }
        if (cl == null) return false;
        try {
            Field f = controllerField;
            Method m = updateInAodMethod;
            if (f == null || m == null) {
                Class<?> cls = Class.forName(
                        "com.vivo.systemuiplugin.keyguard.container.KeyguardViewContainerController",
                        false, cl);
                f = cls.getDeclaredField("sController");
                f.setAccessible(true);
                m = cls.getMethod("updateMusicWidgetStateInAod", boolean.class);
                m.setAccessible(true);
                controllerField = f;
                updateInAodMethod = m;
            }
            Object controller = f.get(null);
            if (controller == null) return false;
            m.invoke(controller, true);
            return true;
        } catch (Throwable t) {
            controllerField = null;
            updateInAodMethod = null;
            if (!warned) {
                warned = true;
                MllLog.w(TAG, "AOD refresh controller path unavailable", t);
            }
            return false;
        }
    }

    /**
     * 兜底路径：直接调用 KeyguardMusicWidgetManager.mMusicCallback.onWidgetUpdateNeedRefresh(true)，
     * 与原生音乐锁屏刷新 AOD 时走的是同一个回调。
     */
    private static boolean requestByCallback() {
        Object mgr = manager;
        if (mgr == null) return false;
        try {
            Field f = callbackField;
            if (f == null) {
                f = mgr.getClass().getDeclaredField("mMusicCallback");
                f.setAccessible(true);
                callbackField = f;
            }
            Object cb = f.get(mgr);
            if (cb == null) return false;
            Method m = callbackMethod;
            if (m == null) {
                m = cb.getClass().getMethod("onWidgetUpdateNeedRefresh", Object[].class);
                m.setAccessible(true);
                callbackMethod = m;
            }
            Object[] payload = new Object[]{Boolean.TRUE};
            m.invoke(cb, new Object[]{payload});
            return true;
        } catch (Throwable t) {
            callbackField = null;
            callbackMethod = null;
            return false;
        }
    }
}