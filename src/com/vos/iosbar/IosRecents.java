package com.vos.iosbar;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/**
 * 仿苹果后台：OriginOS 多任务（系统桌面 com.bbk.launcher2 进程）iOS 风格。
 * 依据 com.eta.iosrecents v2.60 的行为重写为 libxposed 102 Hook；不改系统文件。
 */
final class IosRecents {
    private static final String TAG = "IosRecents";
    private static final String GROUP = "ios_recents";
    private static final String LAUNCHER = "com.bbk.launcher2";
    private static final Set<String> HOOKED = new HashSet<>();
    private static final WeakHashMap<View, Boolean> LABEL_HIDDEN = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> LOCK_HIDDEN = new WeakHashMap<>();
    private static final WeakHashMap<View, Integer> LOCK_ORIG_MARGIN = new WeakHashMap<>();
    private static final WeakHashMap<View, ViewOutlineProvider> THUMB_ORIG = new WeakHashMap<>();
    private static WeakReference<View> trackedBar;
    private static XposedModule module;
    private static Context appCtx;
    private static volatile boolean cfgHide = true, cfgCorner = true, cfgStack = true, cfgHideLabel = true;
    private static volatile boolean cfgHideTriangle = true, cfgHideLock = false, cfgDisableHeaderMenu = true;
    private static volatile boolean privacy;
    private static volatile boolean internal;
    private static volatile boolean configLogged;
    private static volatile ClassLoader recentsLoader;

    private IosRecents() {}

    static void install(XposedModule m, ClassLoader cl) {
        module = m;
        try {
            HookViewMethods(); // 全局 View 守卫（桌面进程内）
            hookActivity(cl);
            ensureRecentsHooks(cl);
            IslandGlass.always("recents install pkg=" + LAUNCHER);
        } catch (Throwable t) {
            IslandGlass.always("recents install fail " + t);
        }
    }

    private static void hookActivity(ClassLoader cl) {
        if (!mark("activity")) return;
        try {
            Method m = Activity.class.getDeclaredMethod("onResume");
            module.hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                try {
                    Activity a = (Activity) chain.getThisObject();
                    onResume(a);
                } catch (Throwable t) {
                    IslandGlass.always("recents resume err " + t);
                }
                return r;
            });
        } catch (Throwable t) {
            IslandGlass.always("recents hook activity fail " + t);
        }
    }

    private static void HookViewMethods() {
        try {
            if (mark("vis")) {
                Method m = View.class.getDeclaredMethod("setVisibility", int.class);
                module.hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    if (internal || privacy) return chain.proceed();
                    Object[] a = chain.getArgs().toArray();
                    int v = ((Number) a[0]).intValue();
                    View view = (View) chain.getThisObject();
                    if (cfgHideLock && isLockView(view)) {
                        try { internal = true; view.setAlpha(0f); } catch (Throwable ignored) { } finally { internal = false; }
                        a[0] = 8;
                        LOCK_HIDDEN.put(view, true);
                        return chain.proceed(a);
                    }
                    String n = view.getClass().getName();
                    if (cfgHideLabel && n.endsWith("TaskLabelView")) {
                        a[0] = 8;
                        LABEL_HIDDEN.put(view, true);
                    } else if (cfgHide && v == 0) {
                        View bar = trackedBar == null ? null : trackedBar.get();
                        if (bar != null && bar == view) a[0] = 8;
                    }
                    return chain.proceed(a);
                });
            }
        } catch (Throwable t) { IslandGlass.always("recents hook vis fail " + t); }
        try {
            if (mark("attach")) {
                Method m = View.class.getDeclaredMethod("onAttachedToWindow");
                module.hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    if (internal || privacy) return r;
                    View view = (View) chain.getThisObject();
                    try {
                        if (cfgHideLock && isLockView(view)) hideLock(view);
                        else if (cfgHideLabel && view.getClass().getName().endsWith("TaskLabelView") && view.getVisibility() != 8) {
                            view.setVisibility(8);
                            LABEL_HIDDEN.put(view, true);
                        }
                    } catch (Throwable ignored) { }
                    return r;
                });
            }
        } catch (Throwable t) { IslandGlass.always("recents hook attach fail " + t); }
        try {
            if (mark("alpha")) {
                Method m = View.class.getDeclaredMethod("setAlpha", float.class);
                module.hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    if (internal || privacy) return chain.proceed();
                    float a = ((Number) chain.getArg(0)).floatValue();
                    View view = (View) chain.getThisObject();
                    if (a > 0f && cfgHideLock && isLockView(view)) {
                        LOCK_HIDDEN.put(view, true);
                        return chain.proceed(new Object[]{0f});
                    }
                    return chain.proceed();
                });
            }
        } catch (Throwable t) { IslandGlass.always("recents hook alpha fail " + t); }
    }

    private static boolean mark(String key) {
        synchronized (HOOKED) { return HOOKED.add(key); }
    }

    private static void ensureRecentsHooks(ClassLoader cl) {
        if (cl == null) return;
        try {
            if (!HOOKED.contains("corner")) {
                Class<?> c = cl.loadClass("com.vivo.recents.util.TaskCornerRadius");
                Method m = c.getDeclaredMethod("get", Context.class, int.class);
                module.hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    if (privacy || !cfgCorner || r == null || !(r instanceof Number)) return r;
                    try {
                        int style = ((Number) chain.getArg(1)).intValue();
                        if (style == 0 || style == 1) {
                            Context ctx = (Context) chain.getArg(0);
                            float min = ctx.getResources().getDisplayMetrics().density * 40f + 0.5f;
                            return Math.max(((Number) r).floatValue(), min);
                        }
                    } catch (Throwable ignored) { }
                    return r;
                });
                synchronized (HOOKED) { HOOKED.add("corner"); }
            }
        } catch (Throwable t) { IslandGlass.always("recents corner hook skip " + t); }
        try {
            String[] stacks = {"com.vivo.recents.recents.layoutalg.TaskStackLayoutAlgorithm",
                    "com.vivo.recents.recents.layoutalg.StackingTaskStackLayoutAlgorithm",
                    "com.vivo.recents.recents.layoutalg.VirtualTaskStackLayoutAlgorithm"};
            for (String sn : stacks) {
                if (HOOKED.contains("stack:" + sn)) continue;
                try {
                    Class<?> c = cl.loadClass(sn);
                    boolean any = false;
                    for (Method m : c.getDeclaredMethods()) {
                        if (!m.getName().equals("getTaskTransform") || m.getParameterTypes().length != 4) continue;
                        module.hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                            Object r = chain.proceed();
                            if (privacy || !cfgStack || r == null) return r;
                            try { flatten(r); } catch (Throwable ignored) { }
                            return r;
                        });
                        any = true;
                    }
                    if (any) synchronized (HOOKED) { HOOKED.add("stack:" + sn); }
                } catch (Throwable ignored) { }
            }
        } catch (Throwable t) { IslandGlass.always("recents stack hook fail " + t); }
        try {
            String[] bottoms = {"com.vivo.recents.actions.SingleRecentsBottomActions",
                    "com.vivo.recents.actions.SingleLayoutModeBottomActions",
                    "com.vivo.recents.actions.SeparateRecentsBottomActions",
                    "com.vivo.recents.actions.CombinedRecentsBottomActions"};
            for (String bn : bottoms) {
                Class<?> c;
                try { c = cl.loadClass(bn); } catch (Throwable e) { continue; }
                for (Method m : c.getDeclaredMethods()) {
                    if (!m.getName().equals("setActionsVisibility")) continue;
                    String key = "bottom:" + bn + ":" + m.getParameterTypes().length;
                    if (!mark(key)) continue;
                    module.hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(chain -> {
                        if (privacy || !cfgHide) return chain.proceed();
                        Object[] a = chain.getArgs().toArray();
                        if (a.length > 0) a[0] = false;
                        return chain.proceed(a);
                    });
                }
            }
        } catch (Throwable t) { IslandGlass.always("recents bottom hook fail " + t); }
    }

    private static void flatten(Object transform) {
        if (!boolField(transform, "visible")) return;
        float scale = floatField(transform, "scale", 1f);
        if (scale < 1f) setFloat(transform, "scale", 1f);
        setFloat(transform, "dimAlpha", 0f);
        setFloat(transform, "translationZ", 0f);
        setFloat(transform, "elevation", 0f);
    }

    private static void onResume(Activity a) {
        if (a == null) return;
        try {
            String cn = a.getClass().getName();
            boolean priv = cn.endsWith(".quickstep.RecentsActivity");
            if (!priv) {
                try {
                    Object pkg = a.getClass().getMethod("getLaunchedFromPackage").invoke(a);
                    if ("com.vivo.privacylauncher".equals(pkg)) priv = true;
                } catch (Throwable ignored) { }
            }
            if (priv != privacy) {
                privacy = priv;
                IslandGlass.always("recents context=" + (priv ? "privacy" : "main"));
            }
            loadConfig();
            final View decor = a.getWindow().getDecorView();
            int[] delays = {300, 800, 1500, 2500};
            for (int d : delays) decor.postDelayed(() -> applyIosStyle(decor), d);
            decor.postDelayed(new Runnable() {
                int n;
                @Override public void run() {
                    if (n++ >= 12 || decor.getWindowToken() == null) return;
                    applyIosStyle(decor);
                    decor.postDelayed(this, 1000L);
                }
            }, 1000L);
        } catch (Throwable t) {
            IslandGlass.always("recents onResume err " + t);
        }
    }

    private static void loadConfig() {
        try {
            SharedPreferences p = module.getRemotePreferences(GROUP);
            if (p == null) return;
            cfgHide = p.getBoolean("hide_clear", true);
            cfgCorner = p.getBoolean("corner", true);
            cfgStack = p.getBoolean("stack", true);
            cfgHideLabel = p.getBoolean("hide_label", true);
            cfgHideTriangle = p.getBoolean("hide_triangle", true);
            cfgHideLock = p.getBoolean("hide_lock", false);
            cfgDisableHeaderMenu = p.getBoolean("disable_header_menu", true);
            if (!configLogged) {
                configLogged = true;
                IslandGlass.always("recents config hide=" + cfgHide + " corner=" + cfgCorner + " stack=" + cfgStack
                        + " label=" + cfgHideLabel + " tri=" + cfgHideTriangle + " lock=" + cfgHideLock + " menu=" + cfgDisableHeaderMenu);
            }
        } catch (Throwable t) {
            IslandGlass.always("recents config err " + t);
        }
    }

    private static void applyIosStyle(View root) {
        if (root == null) return;
        if (privacy) { walk(root, true); return; }
        if (!cfgHide && trackedBar != null) {
            View bar = trackedBar.get();
            if (bar != null && bar.getWindowToken() != null && bar.getVisibility() == 8) {
                try { bar.setVisibility(0); } catch (Throwable ignored) { }
            }
            trackedBar = null;
        }
        walk(root, false);
    }

    private static void walk(View view, boolean privacyOnly) {
        if (view == null) return;
        String name = view.getClass().getName();
        if (name.startsWith("com.vivo.recents.")) {
            ClassLoader cl = view.getClass().getClassLoader();
            if (cl != null && cl != recentsLoader) { recentsLoader = cl; ensureRecentsHooks(cl); }
        }
        if (name.endsWith("TaskLabelView")) {
            applyArrow(view);
            if (!privacyOnly && cfgHideLabel) {
                try {
                    if (view.getVisibility() != 8) {
                        internal = true;
                        view.setVisibility(8);
                        internal = false;
                        LABEL_HIDDEN.put(view, true);
                    }
                } catch (Throwable ignored) { internal = false; }
            } else if (!privacyOnly && LABEL_HIDDEN.remove(view) != null) {
                try { internal = true; view.setVisibility(0); } catch (Throwable ignored) { } finally { internal = false; }
            }
        }
        if (!privacyOnly) {
            try {
                if (name.endsWith("TaskView")) view.setClipToOutline(false);
                if (name.endsWith("TaskThumbnailView")) clipThumb(view);
                if (cfgDisableHeaderMenu) {
                    boolean header = name.endsWith("TaskHeaderView");
                    if (!header) {
                        ViewParent p = view.getParent();
                        header = p != null && p.getClass().getName().endsWith("TaskHeaderView");
                    }
                    if (header) {
                        view.setClickable(false);
                        view.setLongClickable(false);
                        view.setFocusable(false);
                    }
                }
                if (cfgHideLock && isLockView(view)) hideLock(view);
                else if (isLockView(view) && (LOCK_HIDDEN.remove(view) != null)) restoreLock(view);
                else if (isLockView(view) && view.getVisibility() == 0 && cfgHideLock == false) shiftLock(view);
                if (cfgHide && isClearView(view) && name.contains("RecentsHover")) hideClearView(view);
            } catch (Throwable ignored) { }
        }
        if (view instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) view;
            for (int i = 0; i < g.getChildCount(); i++) walk(g.getChildAt(i), privacyOnly);
        }
    }

    private static void applyArrow(View view) {
        try {
            boolean want = cfgHideTriangle;
            Field f = findField(view.getClass(), "mIsHideArrow");
            if (f != null) { f.setAccessible(true); if (f.getBoolean(view) == want) return; f.setBoolean(view, want); }
            Method m = findMethod(view.getClass(), "hideArrow", 1);
            if (m != null) {
                m.setAccessible(true);
                Class<?> pt = m.getParameterTypes()[0];
                if (pt == int.class) m.invoke(view, want ? 1 : 0);
                else m.invoke(view, want);
            }
            Field ad = findField(view.getClass(), "mArrowDrawable");
            if (ad != null) {
                ad.setAccessible(true);
                Object d = ad.get(view);
                if (d instanceof Drawable) ((Drawable) d).setAlpha(want ? 0 : 255);
            }
            view.requestLayout();
            view.invalidate();
        } catch (Throwable ignored) { }
    }

    private static void clipThumb(View view) {
        try {
            if (!cfgCorner) {
                ViewOutlineProvider old = THUMB_ORIG.remove(view);
                if (old != null) { view.setOutlineProvider(old); view.setClipToOutline(false); view.invalidateOutline(); }
                return;
            }
            if (!THUMB_ORIG.containsKey(view)) THUMB_ORIG.put(view, view.getOutlineProvider());
            if (view.getClipToOutline()) return;
            final float r = view.getResources().getDisplayMetrics().density * 40f + 0.5f;
            view.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline outline) {
                    outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r);
                }
            });
            view.setClipToOutline(true);
            view.invalidateOutline();
        } catch (Throwable ignored) { }
    }

    private static boolean isClearView(View view) {
        if (view == null) return false;
        CharSequence cd = view.getContentDescription();
        if (cd != null) {
            String s = cd.toString().toLowerCase();
            if (s.contains("清除") || s.contains("清理") || s.contains("clear")) return true;
        }
        if (view.getClass().getName().contains("ClearAll")) return true;
        try {
            int id = view.getId();
            if (id != -1) {
                String n = view.getResources().getResourceEntryName(id).toLowerCase();
                return n.contains("clear") || n.contains("clean");
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static void hideClearView(View view) {
        try {
            ViewParent p = view.getParent();
            if (p instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) p;
                String n = g.getClass().getName();
                if ((n.equals("android.widget.LinearLayout") || n.equals("android.widget.FrameLayout")
                        || n.equals("android.widget.RelativeLayout") || n.equals("androidx.constraintlayout.widget.ConstraintLayout"))
                        && g.getChildCount() <= 4 && g.getVisibility() != 8) {
                    for (int i = 0; i < g.getChildCount(); i++) {
                        View c = g.getChildAt(i);
                        if (c instanceof TextView) {
                            CharSequence t = ((TextView) c).getText();
                            if (t != null && (t.toString().contains("清除") || t.toString().contains("清理"))) {
                                internal = true;
                                g.setVisibility(8);
                                internal = false;
                                trackedBar = new WeakReference<>(g);
                                return;
                            }
                        }
                    }
                }
            }
            if (view.getVisibility() != 8) {
                internal = true;
                view.setVisibility(8);
                internal = false;
                trackedBar = new WeakReference<>(view);
            }
        } catch (Throwable ignored) { internal = false; }
    }

    private static boolean isLockView(View view) {
        if (!(view instanceof ImageView)) return false;
        try {
            int id = view.getId();
            if (id != -1 && "lock".equals(view.getResources().getResourceEntryName(id))) return true;
        } catch (Throwable ignored) { }
        try {
            ViewParent p = view.getParent();
            if (p instanceof View && ((View) p).getClass().getName().endsWith("TaskHeaderView")
                    && view.getLayoutParams() instanceof RelativeLayout.LayoutParams) {
                int[] rules = ((RelativeLayout.LayoutParams) view.getLayoutParams()).getRules();
                return (rules.length > 21 && rules[21] != 0) || (rules.length > 11 && rules[11] != 0);
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static void hideLock(View view) {
        try {
            internal = true;
            view.setAlpha(0f);
            if (view.getVisibility() != 8) view.setVisibility(8);
            internal = false;
            LOCK_HIDDEN.put(view, true);
        } catch (Throwable ignored) { internal = false; }
    }

    private static void restoreLock(View view) {
        try {
            internal = true;
            view.setAlpha(1f);
            if (view.getVisibility() == 8) view.setVisibility(0);
            internal = false;
        } catch (Throwable ignored) { internal = false; }
    }

    private static void shiftLock(View view) {
        try {
            if (!(view.getLayoutParams() instanceof ViewGroup.MarginLayoutParams)) return;
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) view.getLayoutParams();
            Integer orig = LOCK_ORIG_MARGIN.get(view);
            if (orig == null) { orig = lp.getMarginEnd(); LOCK_ORIG_MARGIN.put(view, orig); }
            int want = orig + Math.round(view.getResources().getDisplayMetrics().density * 20f);
            if (lp.getMarginEnd() != want && !cfgHideLock) {
                lp.setMarginEnd(want);
                view.setLayoutParams(lp);
            }
        } catch (Throwable ignored) { }
    }

    private static Field findField(Class<?> c, String name) {
        while (c != null) {
            try { return c.getDeclaredField(name); } catch (Throwable ignored) { c = c.getSuperclass(); }
        }
        return null;
    }

    private static Method findMethod(Class<?> c, String name, int argc) {
        while (c != null) {
            for (Method m : c.getDeclaredMethods()) if (m.getName().equals(name) && m.getParameterTypes().length == argc) return m;
            c = c.getSuperclass();
        }
        return null;
    }

    private static boolean boolField(Object o, String name) {
        try { Field f = findField(o.getClass(), name); f.setAccessible(true); return f.getBoolean(o); } catch (Throwable t) { return false; }
    }

    private static float floatField(Object o, String name, float def) {
        try { Field f = findField(o.getClass(), name); f.setAccessible(true); return f.getFloat(o); } catch (Throwable t) { return def; }
    }

    private static void setFloat(Object o, String name, float v) {
        try { Field f = findField(o.getClass(), name); f.setAccessible(true); f.setFloat(o, v); } catch (Throwable ignored) { }
    }
}
