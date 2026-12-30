package com.moyu.musiclocklyric;

import android.app.Application;
import android.content.Context;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam;
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam;

/**
 * LSPosed 入口（SystemUI 进程）：
 * 1) 优先 Hook 框架 ContextWrapper / ContextImpl 的 createPackageContext：只要系统界面或插件为
 *    com.vivo.musicwidgetmix 创建包 Context，就立即拿到原子随身听 ClassLoader 并安装音乐视图 Hook。
 * 2) 同时 Hook 系统界面组件 KeyguardMusicWidgetManager.createWidgetContext / init 作为第二路径。
 * 3) MusicHooks 再 Hook AlbumBlurView（音乐锁屏全屏封面视图），挂载顶层歌词覆盖层并捕获封面。
 */
public class ModuleEntry extends XposedModule {
    private static final String TAG = "MusicLockLyric";
    private static final String PLUGIN_PKG = "com.vivo.systemuiplugin";
    private static final String SYS_UI_PKG = "com.android.systemui";
    private static final String MUSIC_PKG = MusicHooks.MUSIC_PKG;
    private static final String PLUGIN_MGR = "com.vivo.systemuiplugin.keyguard.legacy.keyguard.presenter.remotewidget.KeyguardMusicWidgetManager";

    private String processName = "";
    private volatile boolean pluginHooked = false;
    private volatile boolean musicHooked = false;
    private volatile boolean wrapperHooked = false;
    private volatile boolean implHooked = false;
    private volatile boolean inflaterHooked = false;
    private ClassLoader hookedCl;

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        try {
            processName = param.getProcessName();
            if (processName == null) processName = "";
            MllLog.i(TAG, "module loaded in " + processName);
            XConfig.init(this);
            if (isSystemUiProc(processName)) {
                installContextHooks();
                installInflaterHook();
            }
        } catch (Throwable t) {
            MllLog.w(TAG, "onModuleLoaded failed", t);
        }
    }

    @Override public void onPackageLoaded(PackageLoadedParam param) {
        try {
            String pkg = param.getPackageName();
            if (PLUGIN_PKG.equals(pkg)) {
                MllLog.i(TAG, "plugin loaded: pkg=" + pkg + " proc=" + procName());
                XConfig.init(this);
                installPluginHooks(param.getDefaultClassLoader());
            } else if (SYS_UI_PKG.equals(pkg)) {
                XConfig.init(this);
                installContextHooks();
            } else if (MUSIC_PKG.equals(pkg)) {
                MllLog.i(TAG, "music package loaded: proc=" + procName() + " cl=" + param.getDefaultClassLoader());
                XConfig.init(this);
                MusicHooks.install(this, param.getDefaultClassLoader());
                musicHooked = MusicHooks.isInstalled();
            }
        } catch (Throwable t) {
            MllLog.w(TAG, "onPackageLoaded failed", t);
        }
    }

    @Override public void onPackageReady(PackageReadyParam param) {
        try {
            String pkg = param.getPackageName();
            String proc = procName();
            MllLog.i(TAG, "package ready: pkg=" + pkg + " proc=" + proc);
            if (PLUGIN_PKG.equals(pkg)) {
                XConfig.init(this);
                installContextHooks();
                installPluginHooks(param.getClassLoader());
            } else if (SYS_UI_PKG.equals(pkg)) {
                XConfig.init(this);
                installContextHooks();
                // 兜底：有些版本插件类位于系统界面自身 ClassLoader，尝试一次（找不到会自动忽略）
                installPluginHooks(param.getClassLoader());
            } else if (MUSIC_PKG.equals(pkg)) {
                XConfig.init(this);
                MusicHooks.install(this, param.getClassLoader());
                musicHooked = MusicHooks.isInstalled();
            }
        } catch (Throwable t) {
            MllLog.w(TAG, "onPackageReady failed", t);
        }
    }

    // ------------------------------------------------------------------ 路径一：框架 createPackageContext

    private synchronized void installContextHooks() {
        if (!wrapperHooked) {
            try {
                Class<?> cw = Class.forName("android.content.ContextWrapper");
                Method m = cw.getDeclaredMethod("createPackageContext", String.class, int.class);
                m.setAccessible(true);
                hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object result = chain.proceed();
                    try {
                        probeWidgetContext(chain.getArg(0), result, "ContextWrapper");
                    } catch (Throwable t) {
                        MllLog.w(TAG, "ContextWrapper hook cb failed", t);
                    }
                    return result;
                });
                wrapperHooked = true;
                MllLog.i(TAG, "hooked ContextWrapper.createPackageContext");
            } catch (Throwable t) {
                MllLog.w(TAG, "hook ContextWrapper.createPackageContext failed", t);
            }
        }
        if (!implHooked) {
            tryBypassHiddenApi();
            try {
                Class<?> ci = Class.forName("android.app.ContextImpl");
                boolean ok = false;
                try {
                    Method m = ci.getDeclaredMethod("createPackageContext", String.class, int.class);
                    m.setAccessible(true);
                    hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            probeWidgetContext(chain.getArg(0), result, "ContextImpl");
                        } catch (Throwable t) {
                            MllLog.w(TAG, "ContextImpl.createPackageContext hook cb failed", t);
                        }
                        return result;
                    });
                    ok = true;
                    MllLog.i(TAG, "hooked ContextImpl.createPackageContext");
                } catch (Throwable t) {
                    MllLog.w(TAG, "hook ContextImpl.createPackageContext failed", t);
                }
                try {
                    Class<?> uh = Class.forName("android.os.UserHandle");
                    Method m2 = ci.getDeclaredMethod("createPackageContextAsUser", String.class, int.class, uh);
                    m2.setAccessible(true);
                    hook(m2).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        Object result = chain.proceed();
                        try {
                            probeWidgetContext(chain.getArg(0), result, "ContextImplAsUser");
                        } catch (Throwable t) {
                            MllLog.w(TAG, "ContextImpl.createPackageContextAsUser hook cb failed", t);
                        }
                        return result;
                    });
                    ok = true;
                    MllLog.i(TAG, "hooked ContextImpl.createPackageContextAsUser");
                } catch (Throwable t) {
                    MllLog.w(TAG, "hook ContextImpl.createPackageContextAsUser failed", t);
                }
                implHooked = ok;
            } catch (Throwable t) {
                MllLog.w(TAG, "hook ContextImpl failed", t);
            }
        }
    }

    /** 尝试放开当前进程隐藏 API 限制，保证能反射到 android.app.ContextImpl。 */
    private static void tryBypassHiddenApi() {
        try {
            Class<?> vm = Class.forName("dalvik.system.VMRuntime");
            Object rt = vm.getMethod("getRuntime").invoke(null);
            Method set = vm.getMethod("setHiddenApiExemptions", String[].class);
            set.invoke(rt, (Object) new String[]{"L"});
            MllLog.i(TAG, "hidden api exemptions set");
        } catch (Throwable t) {
            MllLog.w(TAG, "hidden api bypass failed: " + t);
        }
    }

    /** 路径三：Hook LayoutInflater.inflate，兜底捕获 AlbumBlurView 自身 inflate album_blur_layout 的瞬间。 */
    private synchronized void installInflaterHook() {
        if (inflaterHooked) return;
        try {
            Method m = LayoutInflater.class.getDeclaredMethod("inflate", int.class, ViewGroup.class, boolean.class);
            hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object res = chain.proceed();
                try {
                    Object parent = chain.getArg(1);
                    Object target = null;
                    if (parent != null && MusicHooks.ALBUM_CLS.equals(parent.getClass().getName())) {
                        target = parent;
                    } else if (res != null && MusicHooks.ALBUM_CLS.equals(res.getClass().getName())) {
                        target = res;
                    }
                    if (target instanceof View) {
                        MusicHooks.onAlbumInflated(this, (View) target);
                    }
                } catch (Throwable t) {
                    MllLog.w(TAG, "inflater hook cb failed", t);
                }
                return res;
            });
            inflaterHooked = true;
            MllLog.i(TAG, "hooked LayoutInflater.inflate fallback");
        } catch (Throwable t) {
            MllLog.w(TAG, "hook LayoutInflater.inflate failed", t);
        }
    }

    private void probeWidgetContext(Object pkgArg, Object result, String from) {
        if (!MUSIC_PKG.equals(pkgArg)) return;
        MllLog.i(TAG, "music package context created via " + from + ", result=" + result);
        if (result instanceof Context) {
            onWidgetContext((Context) result);
        }
    }

    // ------------------------------------------------------------------ 路径二：插件 KeyguardMusicWidgetManager

    private void installPluginHooks(ClassLoader cl) {
        if (cl == null) return;
        AodRefresh.install(cl);
        synchronized (this) {
            if (pluginHooked && hookedCl == cl) return;
            Class<?> mgr;
            try {
                mgr = Class.forName(PLUGIN_MGR, false, cl);
            } catch (Throwable t) {
                MllLog.w(TAG, "KeyguardMusicWidgetManager not found in cl=" + cl);
                return;
            }
            boolean ok = false;
            try {
                Method create = mgr.getDeclaredMethod("createWidgetContext", Context.class);
                create.setAccessible(true);
                hook(create).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object result = chain.proceed();
                    try {
                        AodRefresh.setManager(chain.getThisObject());
                        onWidgetContext(readWidgetContext(mgr, chain.getThisObject()));
                    } catch (Throwable t) {
                        MllLog.w(TAG, "createWidgetContext hook failed", t);
                    }
                    return result;
                });
                ok = true;
                MllLog.i(TAG, "hooked KeyguardMusicWidgetManager.createWidgetContext");
            } catch (Throwable t) {
                MllLog.w(TAG, "hook createWidgetContext failed", t);
            }
            try {
                Method init = mgr.getDeclaredMethod("init");
                init.setAccessible(true);
                hook(init).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object result = chain.proceed();
                    try {
                        AodRefresh.setManager(chain.getThisObject());
                        onWidgetContext(readWidgetContext(mgr, chain.getThisObject()));
                    } catch (Throwable t) {
                        MllLog.w(TAG, "init hook failed", t);
                    }
                    return result;
                });
                ok = true;
                MllLog.i(TAG, "hooked KeyguardMusicWidgetManager.init");
            } catch (Throwable t) {
                MllLog.w(TAG, "hook init failed", t);
            }
            if (ok) {
                pluginHooked = true;
                hookedCl = cl;
            }
        }
    }

    private static Context readWidgetContext(Class<?> mgrCls, Object mgr) {
        try {
            Field f = mgrCls.getDeclaredField("mWidgetContext");
            f.setAccessible(true);
            Object o = f.get(mgr);
            return o instanceof Context ? (Context) o : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private void onWidgetContext(Context ctx) {
        if (ctx == null) return;
        synchronized (this) {
            if (musicHooked) return;
            try {
                ClassLoader cl = ctx.getClassLoader();
                MllLog.i(TAG, "onWidgetContext cl=" + cl);
                Class.forName("com.vivo.musicwidgetmix.view.steep.lockview.albumblur.AlbumBlurView", false, cl);
                MusicHooks.install(this, ctx);
                musicHooked = MusicHooks.isInstalled();
                if (musicHooked) {
                    MllLog.i(TAG, "music hooks installed via widgetContext");
                }
            } catch (Throwable t) {
                MllLog.w(TAG, "onWidgetContext install failed", t);
            }
        }
    }

    private static boolean isSystemUiProc(String proc) {
        return proc != null && (SYS_UI_PKG.equals(proc) || proc.startsWith(SYS_UI_PKG + ":"));
    }

    private String procName() {
        if (processName != null && !processName.isEmpty()) return processName;
        try {
            return Application.getProcessName();
        } catch (Throwable t) {
            return "";
        }
    }
}