package com.moyu.musiclocklyric;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/** 在 SystemUI 进程中 Hook 原子随身听（com.vivo.musicwidgetmix）的音乐锁屏视图。 */
public final class MusicHooks {
    private static final String TAG = "MusicLockLyric";
    public static final String MUSIC_PKG = "com.vivo.musicwidgetmix";
    public static final String ALBUM_CLS = "com.vivo.musicwidgetmix.view.steep.lockview.albumblur.AlbumBlurView";
    private static boolean installed = false;
    private static volatile Field immersiveField;

    private MusicHooks() {}

    public static synchronized boolean isInstalled() {
        return installed;
    }

    public static synchronized void install(XposedModule module, Context widgetContext) {
        if (widgetContext == null) return;
        install(module, widgetContext.getClassLoader());
    }

    public static synchronized void install(XposedModule module, ClassLoader cl) {
        if (cl == null) return;
        if (installed) {
            // 兜底：如果首次安装时音乐包类加载尚未就绪导致状态读取初始化失败，后续再次进入时补初始化
            if (!LockState.ready()) {
                try { LockState.init(cl); } catch (Throwable ignored) {}
            }
            return;
        }
        try {
            Class<?> albumCls = Class.forName(ALBUM_CLS, false, cl);
            boolean stateOk = LockState.init(cl);
            MllLog.i(TAG, "music classes loaded, LockState=" + stateOk + ", cl=" + cl);

            try {
                Field f = findField(albumCls, "immersiveLayout");
                if (f != null) {
                    f.setAccessible(true);
                    immersiveField = f;
                } else {
                    MllLog.w(TAG, "immersiveLayout field missing");
                }
            } catch (Throwable t) {
                MllLog.w(TAG, "immersiveLayout field missing", t);
            }

            // 1) AlbumBlurView 构造后：给 immersive_layout 加歌词层
            int ctorCount = 0;
            for (Constructor<?> ctor : albumCls.getDeclaredConstructors()) {
                try {
                    module.hook(ctor).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            ensureOverlay(chain.getThisObject());
                        } catch (Throwable t) {
                            MllLog.w(TAG, "attachOverlay failed", t);
                        }
                        return result;
                    });
                    ctorCount++;
                } catch (Throwable t) {
                    MllLog.w(TAG, "hook AlbumBlurView ctor failed", t);
                }
            }
            MllLog.i(TAG, "AlbumBlurView ctor hooked: " + ctorCount);

            // 2) updateBitmap(Context, Bitmap, int)：style == 1 即沉浸式全屏音乐锁屏，捕获封面（内部会复制自有位图）
            // 同时兜底再次检查覆盖层：即使某个 AlbumBlurView 实例在 Hook 安装前就已创建，也会在此补挂。
            Method updateBitmap = findMethod(albumCls, "updateBitmap", Context.class, Bitmap.class, int.class);
            if (updateBitmap != null) {
                module.hook(updateBitmap).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        ensureOverlay(chain.getThisObject());
                    } catch (Throwable ignored) {
                    }
                    try {
                        int style = (Integer) chain.getArg(2);
                        if (style == 1) {
                            Bitmap bmp = (Bitmap) chain.getArg(1);
                            if (bmp != null) CoverBackground.onCover(bmp);
                        }
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                MllLog.i(TAG, "hooked AlbumBlurView.updateBitmap");
            } else {
                MllLog.w(TAG, "updateBitmap method missing");
            }

            // 3) AOD 状态：AOD 下保留原生绘制，避免影响息屏显示
            Method onAod = findMethod(albumCls, "onAodStateChange", boolean.class);
            if (onAod != null) {
                module.hook(onAod).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    try {
                        CoverBackground.setAod((Boolean) chain.getArg(0));
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                MllLog.i(TAG, "hooked AlbumBlurView.onAodStateChange");
            }

            // 背景不改写原生 AlbumImageView.onDraw：歌词覆盖层位于 immersive_layout 最上层，
            // 开启全屏模糊时由它先整屏绘制模糊封面（盖住原生大封面和渐变色层），关闭时直接透出原生界面。
            installed = true;
            MllLog.i(TAG, "music lockscreen hooks installed");
        } catch (Throwable t) {
            MllLog.w(TAG, "MusicHooks install failed", t);
        }
    }

    /** LayoutInflater 兜底路径捕获到 AlbumBlurView 已 inflate 完成时调用：立即安装 Hook 并补挂歌词层。 */
    public static synchronized void onAlbumInflated(XposedModule module, View album) {
        if (album == null) return;
        try {
            MllLog.i(TAG, "album inflated via LayoutInflater, cl=" + album.getClass().getClassLoader());
            if (!installed) install(module, album.getClass().getClassLoader());
            // 此时 AlbumBlurView 构造函数还没执行完 initView()，等本次构造/布局消息结束再补挂覆盖层
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                try { ensureOverlay(album); } catch (Throwable ignored) {}
            });
        } catch (Throwable t) {
            MllLog.w(TAG, "onAlbumInflated failed", t);
        }
    }

    /** 为任意 AlbumBlurView 实例（构造器/updateBitmap 的 this）补挂歌词覆盖层，已挂则跳过。 */
    private static void ensureOverlay(Object album) {
        if (!(album instanceof View)) return;
        View albumView = (View) album;
        FrameLayout immersive = null;
        Field f = immersiveField;
        if (f == null) {
            try {
                f = findField(albumView.getClass(), "immersiveLayout");
                if (f != null) {
                    f.setAccessible(true);
                    immersiveField = f;
                }
            } catch (Throwable ignored) {
            }
        }
        if (f != null) {
            try {
                Object o = f.get(albumView);
                if (o instanceof FrameLayout) immersive = (FrameLayout) o;
            } catch (Throwable ignored) {
            }
        }
        if (immersive == null) {
            try {
                int id = albumView.getResources().getIdentifier("immersive_layout", "id", albumView.getContext().getPackageName());
                if (id != 0) {
                    View v = albumView.findViewById(id);
                    if (v instanceof FrameLayout) immersive = (FrameLayout) v;
                }
            } catch (Throwable ignored) {
            }
        }
        if (immersive == null && albumView instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) albumView;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View ch = vg.getChildAt(i);
                if (ch instanceof FrameLayout) {
                    immersive = (FrameLayout) ch;
                    break;
                }
            }
        }
        if (immersive == null) return;
        for (int i = 0; i < immersive.getChildCount(); i++) {
            if (immersive.getChildAt(i) instanceof LyricOverlayView) return;
        }
        LyricOverlayView overlay = new LyricOverlayView(albumView.getContext());
        overlay.setAlpha(1f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        // 作为 immersive_layout 最后一个子视图，绘制层级在原生大封面、原生渐变色层、imer_img 之上
        immersive.addView(overlay, lp);
        CoverBackground.setHost(overlay);
        MllLog.i(TAG, "lyric overlay attached to immersive_layout, children=" + immersive.getChildCount()
                + ", w=" + immersive.getWidth() + ", h=" + immersive.getHeight());
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (Throwable ignored) {
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Field findField(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                return c.getDeclaredField(name);
            } catch (Throwable ignored) {
            }
            c = c.getSuperclass();
        }
        return null;
    }
}