package com.vos.iosbar;

import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Shader;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface.ExceptionMode;
import io.github.libxposed.api.XposedModule;

/**
 * Atom-island glass, ported from FucSuperX: replace ContainerAnimatorCommon.mPaint
 * with a paint that goes fully transparent while the island uses the blur
 * material, so the system glass shows through instead of vivo's black fill.
 */
final class IslandGlass {
    private static final String TAG = "iOSBar";
    private static final String ANIMATOR = "com.vivo.island.animation.ContainerAnimatorCommon";

    static volatile boolean on;
    private static java.lang.ref.WeakReference<android.content.Context> CTX =
            new java.lang.ref.WeakReference<>(null);

    /** 插件进程里可用的 Context（容器挂上来时记下）。 */
    static android.content.Context pluginContext() {
        return CTX.get();
    }

    private static boolean installed;

    private IslandGlass() {}

    private static final StringBuilder LOG = new StringBuilder();
    private static int seq;

    /** 诊断日志：总是写文件（界面上不显示），诊断日志开关只控制写入远程偏好。 */
    static synchronized void note(String s) {
        seq++;
        Log.i(TAG, "glass: " + s);
        if (!Conf.flag("island_glass_debug", false)) return;
        LOG.insert(0, seq + " " + s + "\n");
        if (LOG.length() > 900) LOG.setLength(900);
        Conf.put("island_diag", LOG.toString());
        Conf.put("island_diag_seq", String.valueOf(seq));
        writeLog(seq + " " + s + "\n");
    }

    /** 不管诊断开关，直接写一行（只用在一次性的结构 dump 上）。 */
    static final String BUILD = "v4.87";

    /** 两个落盘点：外部目录不行就写插件自己的外部私有目录。 */
    private static void writeLog(String line) {
        String[] paths = {
                "/sdcard/Download/DSH-Go/iOSBar/island-diag.log",
                "/sdcard/Android/data/com.vivo.systemuiplugin/files/island-diag.log",
                "/storage/emulated/0/Android/data/com.vivo.systemuiplugin/files/island-diag.log"
        };
        for (String p : paths) {
            try {
                java.io.File f = new java.io.File(p);
                java.io.File dir = f.getParentFile();
                if (dir != null && !dir.exists()) dir.mkdirs();
                // 日志轮转：单文件超过 8MB 就滚到 .old，避免无限增长
                if (f.exists() && f.length() > 8L * 1024L * 1024L) {
                    java.io.File old = new java.io.File(p + ".old");
                    if (old.exists()) old.delete();
                    f.renameTo(old);
                }
                java.io.FileWriter w = new java.io.FileWriter(f, true);
                w.write(line);
                w.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static final java.text.SimpleDateFormat HMS =
            new java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US);

    static synchronized void always(String s) {
        seq++;
        writeLog(seq + " " + HMS.format(new java.util.Date()) + " " + s + "\n");
    }

    /** Paint proxy: transparent while the island is in its glass state. */
    private static final class GlassPaint extends Paint {
        private final Object animator;
        private final Field blurVisible;
        /** 摄像头 / 麦克风小圆点状态下不铺玻璃（否则截图里会露出玻璃球）。 */
        static volatile boolean dot;

        GlassPaint(Paint src, Object animator, Field blurVisible) {
            super(src);
            this.animator = animator;
            this.blurVisible = blurVisible;
        }

        private boolean active() {
            if (animator == null || blurVisible == null) return false;
            if (!on || dot) return false;
            try {
                return blurVisible.getBoolean(animator);
            } catch (Throwable t) {
                return false;
            }
        }

        @Override public void setColor(int color) {
            super.setColor(active() ? Color.TRANSPARENT : color);
        }

        @Override public Shader setShader(Shader shader) {
            if (active()) {
                super.setColor(Color.TRANSPARENT);
                return super.setShader(null);
            }
            return super.setShader(shader);
        }
    }

    private static XposedModule sModule;

    static void install(XposedModule module, ClassLoader cl) {
        if (installed) return;
        installed = true;
        sModule = module;
        boot();
        on = Conf.flag("island_glass_on", true);
        final String proc = android.app.Application.getProcessName();
        // 总开关变化后由岛进程自己退出、系统重新拉起，得到干净的模块 / 原版状态（无需 root）。
        Conf.subscribe(key -> {
            if ("island_glass_on".equals(key) && proc != null && proc.endsWith(":island")) {
                android.os.Process.killProcess(android.os.Process.myPid());
            }
        });
        note("install on=" + on + " proc=" + android.app.Application.getProcessName());
        Conf.put("island_hook", "1");
        Conf.put("island_hook_ts", String.valueOf(System.currentTimeMillis()));
        hookMaterial(module);
        hookAttach(module);
        hookRenderEffect(module);
        hookPluginLoader(module);
        try {
            Method lc = ClassLoader.class.getDeclaredMethod("loadClass", String.class, boolean.class);
            module.hook(lc).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                if (r instanceof Class && ANIMATOR.equals(((Class<?>) r).getName())) {
                    hookAnimator(module, (Class<?>) r);
                }
                return r;
            });
        } catch (Throwable t) {
            Log.w(TAG, "island glass classloader hook failed", t);
        }
    }

    /** vivo 13-param custom blur -> real system glass (409~412). */
    private static void hookMaterial(XposedModule module) {
        try {
            Class<?> view = Class.forName("android.view.View");
            Method customized = null;
            for (Method m : view.getMethods()) {
                if (m.getName().equals("setMaterialCustomized") && m.getParameterCount() == 10) {
                    customized = m;
                    break;
                }
            }
            final Method setMaterial = view.getMethod("setMaterial", int.class, int.class);
            if (customized == null) {
                note("setMaterialCustomized(10) NOT FOUND");
                return;
            }
            note("hook setMaterialCustomized(10) ok");
            final Method cm = customized;
            module.hook(cm).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object self = chain.getThisObject();
                if (!(self instanceof android.view.View)) return chain.proceed();
                if (!isContainer(self.getClass())) {
                    return chain.proceed();
                }
                if (!on || IN_RECIPE.get()) {
                    return chain.proceed();
                }
                try {
                    android.view.View v = (android.view.View) self;
                    int style = styleFor(v);
                    Object ok = setMaterial.invoke(v, style, contentType());
                    note("setMaterial " + style + " -> " + ok);
                    // The system glass is on now, but vivo still paints its black
                    // capsule on top: reach this container's animator and swap its
                    // paint (the plugin ClassLoader is not reachable otherwise).
                    Object anim = readField(self, "mContainerAnimator");
                    if (anim == null) {
                        note("animator null on " + self.getClass().getSimpleName());
                    } else {
                        note("animator " + anim.getClass().getSimpleName());
                        attachAnimator(module, anim);
                    }
                    if (Boolean.TRUE.equals(ok)) {
                        applyFps(v);
                        if (style == STYLE_FOLDER) applyFolderRecipe(v);
                        else tuneBlurRefraction(v);
                        return cm.getReturnType() == boolean.class ? Boolean.TRUE : null;
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "setMaterial failed", t);
                }
                return chain.proceed();
            });
            Log.i(TAG, "island material hook installed");
        } catch (Throwable t) {
            Log.w(TAG, "island material hook failed", t);
        }
    }

    /** 卡片自带的白底 / 黑底会盖在玻璃上，看起来像两张卡片叠在一起；玻璃可见时清掉。 */
    private static void fixContent(Object anim) {
        try {
            Object container = readField(anim, "mContainer");
            boolean glass = Boolean.TRUE.equals(readField(anim, "mBlurVisible"));
            if (container instanceof android.view.View) {
                if (!glass) {
                    restoreBg();
                } else {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lastBgScan > 250) {
                        lastBgScan = now;
                        scanBg((android.view.View) container, 0);
                    }
                }
            }
            for (String f : new String[]{"smallEffectLightView", "bigEffectLightView"}) {
                Object v = readField(anim, f);
                if (v instanceof android.view.View) {
                    android.view.View lv = (android.view.View) v;
                    if (lv.getAlpha() != 0f) lv.setAlpha(0f);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void scanBg(android.view.View v, int depth) {
        if (depth > 14) return;
        try {
            if (!HIDDEN_BG.containsKey(v)) {
                android.graphics.drawable.Drawable bg = v.getBackground();
                if (bg instanceof android.graphics.drawable.ColorDrawable
                        && android.graphics.Color.alpha(
                                ((android.graphics.drawable.ColorDrawable) bg).getColor()) > 0x10) {
                    HIDDEN_BG.put(v, bg);
                    v.setBackground(null);
                    note("cleared bg " + idName(v) + " #" + Integer.toHexString(
                            ((android.graphics.drawable.ColorDrawable) bg).getColor()));
                }
            }
            if (v instanceof android.view.ViewGroup && v.getVisibility() != android.view.View.GONE) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) scanBg(g.getChildAt(i), depth + 1);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 玻璃关掉后把清掉的背景还回去。 */
    private static void restoreBg() {
        if (HIDDEN_BG.isEmpty()) return;
        for (java.util.Map.Entry<android.view.View, android.graphics.drawable.Drawable> e
                : HIDDEN_BG.entrySet()) {
            if (e.getKey() != null) e.getKey().setBackground(e.getValue());
        }
        HIDDEN_BG.clear();
        note("restored backgrounds");
    }

    /**
     * 胶囊描边：原版给黑底配了一圈 #26FFFFFF 白边，铺在玻璃上会多出一圈硬边，所以默认清掉。
     * 但「窗口模糊 + 轻量补底」(ct=1) 时材质几乎全透明，岛没有轮廓，这里补一圈淡淡的玻璃边框。
     */
    private static void updateStroke(Object anim) {
        try {
            Object p = readField(anim, "mStrokePaint");
            if (!(p instanceof Paint)) return;
            Object c = readField(anim, "mContainer");
            boolean glass = Boolean.TRUE.equals(readField(anim, "mBlurVisible")) && !GlassPaint.dot;
            int want = 0;
            if (glass && c instanceof android.view.View && contentType() != 2) {
                boolean night = night((android.view.View) c);
                want = night ? 0x33FFFFFF : 0x1F000000;
            }
            Paint paint = (Paint) p;
            if (paint.getColor() != want) {
                paint.setColor(want);
                note("stroke -> #" + Integer.toHexString(want));
            }
        } catch (Throwable ignored) {
        }
    }

    /** 描边 / 阴影的 paint 是创建时设好颜色的，只靠 setColor 拦截会残留一圈边，逐帧再压一次。 */
    private static void neutralizePaints(Object anim) {
        for (String f : new String[]{"mPaint", "mShadowPaint"}) {
            Object p = readField(anim, f);
            if (!(p instanceof Paint)) continue;
            Paint paint = (Paint) p;
            if (paint.getAlpha() != 0 || p instanceof GlassPaint) {
                try {
                    if (p instanceof GlassPaint) paint.setColor(android.graphics.Color.TRANSPARENT);
                    else paint.setAlpha(0);
                    paint.setShadowLayer(0f, 0f, 0f, 0);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static Object readField(Object o, String name) {
        Field f = field(o.getClass(), name);
        if (f == null) return null;
        try {
            return f.get(o);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean animatorHooked;
    private static boolean ctorHooked;
    private static boolean drawHooked;
    private static final java.util.WeakHashMap<android.view.View, android.graphics.drawable.Drawable> HIDDEN_BG
            = new java.util.WeakHashMap<>();
    private static long lastBgScan;

    /** Wrap the capsule animator's paint so vivo's black fill turns transparent. */
    private static void attachAnimator(XposedModule module, Object anim) {
        try {
            Field fBlur = field(anim.getClass(), "mBlurVisible");
            Field fPaint = field(anim.getClass(), "mPaint");
            if (fBlur == null || fPaint == null) {
                note("animator fields missing: " + anim.getClass().getSimpleName());
                return;
            }
            Object cur = fPaint.get(anim);
            if (cur instanceof Paint && !(cur instanceof GlassPaint)) {
                fPaint.set(anim, new GlassPaint((Paint) cur, anim, fBlur));
                note("paint wrapped on " + anim.getClass().getSimpleName());
            }
            // Expanded state also paints through the shadow paint (描边单独处理，见 updateStroke).
            for (String extra : new String[]{"mShadowPaint"}) {
                Field fp = field(anim.getClass(), extra);
                if (fp == null) continue;
                Object pv = fp.get(anim);
                if (pv instanceof Paint && !(pv instanceof GlassPaint)) {
                    fp.set(anim, new GlassPaint((Paint) pv, anim, fBlur));
                    note(extra + " wrapped");
                }
            }
            if (!ctorHooked) {
                ctorHooked = true;
                // Each island state may build its own animator: wrap every new one.
                for (java.lang.reflect.Constructor<?> k : anim.getClass().getDeclaredConstructors()) {
                    try {
                        module.hook(k).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                            Object r = chain.proceed();
                            try {
                                Object self = chain.getThisObject();
                                Field fv = field(self.getClass(), "mBlurVisible");
                                Field fp = field(self.getClass(), "mPaint");
                                if (fv != null && fp != null) {
                                    Object painted = fp.get(self);
                                    if (painted instanceof Paint && !(painted instanceof GlassPaint)) {
                                        fp.set(self, new GlassPaint((Paint) painted, self, fv));
                                        note("new animator paint wrapped");
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                            return r;
                        });
                    } catch (Throwable ignored) {
                    }
                }
                note("animator ctors hooked");
            }
            if (!drawHooked) {
                drawHooked = true;
                // Force the glass state for every frame, whatever vivo decided:
                // GlassPaint only clears the black when mBlurVisible is true.
                for (Method m : anim.getClass().getDeclaredMethods()) {
                    if (!m.getName().startsWith("draw")) continue;
                    try {
                        module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                            try {
                                Object self = chain.getThisObject();
                                if (on && shouldForce(self)) {
                                    syncDot(self);
                                    syncRegion(self);
                                    Field fv = field(self.getClass(), "mBlurVisible");
                                    if (fv != null && !fv.getBoolean(self)) fv.setBoolean(self, true);
                                    neutralizePaints(self);
                                    updateStroke(self);
                                    reapplyIfChanged(self);
                                }
                            } catch (Throwable ignored) {
                            }
                            Object r = chain.proceed();
                            try {
                                Object self = chain.getThisObject();
                                Conf.refresh();
                                if (on) {
                                    neutralizePaints(self);
                                    fixContent(self);
                                    fixCharging(self);
                                    updateTextInvert(self); // 小胶囊文字随背景亮度反色
                                }
                                // 歌词不依赖玻璃开关：玻璃关掉时也在系统原生岛上显示歌词
                                IslandLyrics.tick(self);
                            } catch (Throwable ignored) {
                            }
                            return r;
                        });
                        note("draw forced glass: " + m.getName());
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (!animatorHooked) {
                animatorHooked = true;
                Method blur = anim.getClass().getDeclaredMethod(
                        "updateBlurAppearance", boolean.class);
                blur.setAccessible(true);
                module.hook(blur).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object want = chain.getArg(0);
                    if (on && Boolean.FALSE.equals(want) && shouldForce(chain.getThisObject())) {
                        return chain.proceed(new Object[]{Boolean.TRUE});
                    }
                    return chain.proceed();
                });
                note("updateBlurAppearance hooked");
            }
            // First frame: make sure the glass state is actually on.
            try {
                if (on && !fBlur.getBoolean(anim)) {
                    anim.getClass().getMethod("updateBlurAppearance", boolean.class)
                            .invoke(anim, true);
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            note("attachAnimator failed: " + t);
        }
    }

    /**
     * Direct playback never calls setMaterialCustomized, so the island would
     * stay vivo-black until tapped. Apply the glass as soon as the container
     * is attached instead.
     */
    private static void hookAttach(XposedModule module) {
        try {
            Method attach = android.view.View.class.getDeclaredMethod("onAttachedToWindow");
            module.hook(attach).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object r = chain.proceed();
                Object self = chain.getThisObject();
                if (!(self instanceof android.view.View)) return r;
                if (!isContainer(self.getClass())) return r;
                final android.view.View v = (android.view.View) self;
                // 歌词容器与玻璃解耦：玻璃关闭也挂歌词层，显示在系统原生原岛上
                IslandLyrics.onContainer(v);
                if (on) {
                    CTX = new java.lang.ref.WeakReference<>(v.getContext());
                    note("container attached: " + v.getClass().getSimpleName());
                    for (long delay : new long[]{0L, 260L, 700L}) {
                        v.postDelayed(() -> applyGlass(module, v), delay);
                    }
                }
                return r;
            });
            note("attach hook ok");
        } catch (Throwable t) {
            note("attach hook failed: " + t);
        }
    }

    private static void applyGlass(XposedModule module, android.view.View v) {
        try {
            if (applyStyle(v)) {
                Object anim = readField(v, "mContainerAnimator");
                if (anim != null) attachAnimator(module, anim);
            }
        } catch (Throwable t) {
            note("applyGlass failed: " + t);
        }
    }

    // ---- 材质参数（照 FucSuperX：强度 / 刷新率 / 模糊 / 折射 / 边缘高光） ----

    static final int STYLE_FOLDER = 0;
    /** 防重入：13 参 setMaterialCustomized 内部若转调 10 参版本，不能再被改写。 */
    private static final ThreadLocal<Boolean> IN_RECIPE = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final java.util.WeakHashMap<android.view.View, String> APPLIED_CFG
            = new java.util.WeakHashMap<>();
    private static long lastCfgCheck;

    private static boolean night(android.view.View v) {
        return (v.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    private static int styleFor(android.view.View v) {
        String mode = Conf.get("island_glass", "strong").trim();
        if ("folder".equalsIgnoreCase(mode)) return STYLE_FOLDER;
        boolean strong = !"medium".equalsIgnoreCase(mode);
        boolean n = night(v);
        return n ? (strong ? 411 : 412) : (strong ? 409 : 410);
    }

    private static float floatVal(String key, float def) {
        try {
            return Float.parseFloat(Conf.get(key, String.valueOf(def)).trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static int intVal(String key, int def) {
        try {
            return Integer.parseInt(Conf.get(key, String.valueOf(def)).trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static boolean applyStyle(android.view.View v) {
        int style = styleFor(v);
        try {
            Boolean ok = null;
            try {
                ok = (Boolean) android.view.View.class
                        .getMethod("setMaterialForce", int.class, int.class)
                        .invoke(v, style, contentType());
                note("setMaterialForce " + style + " -> " + ok);
            } catch (Throwable noForce) {
                ok = (Boolean) android.view.View.class
                        .getMethod("setMaterial", int.class, int.class)
                        .invoke(v, style, contentType());
                note("setMaterial " + style + " -> " + ok);
            }
            if (!Boolean.TRUE.equals(ok)) return false;
            applyFps(v);
            if (style == STYLE_FOLDER) applyFolderRecipe(v);
            else tuneBlurRefraction(v);
            APPLIED_CFG.put(v, cfgKey(v));
            return true;
        } catch (Throwable t) {
            note("applyStyle failed: " + t);
            return false;
        }
    }

    private static String cfgKey(android.view.View v) {
        return Conf.get("island_glass", "strong") + "|" + Conf.get("island_glass_ct", "2")
                + "|" + Conf.get("island_glass_fps", "0") + "|" + Conf.get("island_glass_blur", "0")
                + "|" + Conf.get("island_glass_refr", "-1") + "|" + Conf.get("island_glass_refr_r", "-1")
                + "|" + night(v);
    }

    /** 设置页改了参数后，不用重启岛进程也能在下一帧套用。 */
    private static void reapplyIfChanged(Object anim) {
        try {
            long now = android.os.SystemClock.uptimeMillis();
            if (now - lastCfgCheck < 500) return;
            lastCfgCheck = now;
            Object c = readField(anim, "mContainer");
            if (!(c instanceof android.view.View)) return;
            android.view.View v = (android.view.View) c;
            if (cfgKey(v).equals(APPLIED_CFG.get(v))) return;
            note("config changed, reapply");
            applyStyle(v);
        } catch (Throwable ignored) {
        }
    }

    /** 材质采样帧率：0 = 跟随当前屏幕刷新率。 */
    private static void applyFps(android.view.View v) {
        int fps = intVal("island_glass_fps", 0);
        if (fps <= 0) {
            try {
                android.view.Display d = v.getDisplay();
                fps = d == null ? 120 : Math.round(d.getMode().getRefreshRate());
            } catch (Throwable t) {
                fps = 120;
            }
        }
        fps = Math.max(30, Math.min(144, fps));
        try {
            android.view.View.class.getMethod("setMaterialFPS", int.class).invoke(v, fps);
        } catch (Throwable t) {
            note("setMaterialFPS failed: " + t);
        }
    }

    /** 模糊半径与折射：-1 表示保持系统默认。 */
    private static void tuneBlurRefraction(android.view.View v) {
        float blur = Math.max(0f, floatVal("island_glass_blur", 0f));
        float ri = floatVal("island_glass_refr", -1f);
        float rr = floatVal("island_glass_refr_r", -1f);
        try {
            android.view.View.class.getMethod("setMaterialBlurRadius", float.class).invoke(v, blur);
        } catch (Throwable t) {
            note("setMaterialBlurRadius failed: " + t);
        }
        if (ri >= 0 || rr >= 0) {
            if (ri < 0) ri = 120f;
            if (rr < 0) rr = 32f;
            try {
                android.view.View.class
                        .getMethod("setGlassEffectCustomized", float.class, float.class)
                        .invoke(v, ri, rr);
            } catch (Throwable t) {
                note("setGlassEffectCustomized failed: " + t);
            }
        }
        note("blur=" + blur + " refr=" + ri + "/" + rr);
    }

    /** 桌面大文件夹同款材质（T0）：13 参自定义 + 时间轴光。 */
    private static void applyFolderRecipe(android.view.View v) {
        IN_RECIPE.set(Boolean.TRUE);
        try {
            float ri = floatVal("island_glass_refr", -1f);
            float rr = floatVal("island_glass_refr_r", -1f);
            float blur = Math.max(0f, floatVal("island_glass_blur", 0f));
            try {
                android.view.View.class
                        .getMethod("setGlassEffectCustomized", float.class, float.class)
                        .invoke(v, ri >= 0 ? ri : 140f, rr >= 0 ? rr : 60f);
                android.view.View.class
                        .getMethod("setGlassEffectInnerStrokeLight",
                                int.class, float.class, float.class, float.class,
                                float.class, int.class, float.class)
                        .invoke(v, -1, 0.45f, 0f, 1f, 1f, 4, 0.4f);
            } catch (Throwable ignored) {
            }
            Method custom13 = null;
            for (Method m : android.view.View.class.getMethods()) {
                if (m.getName().equals("setMaterialCustomized") && m.getParameterCount() == 13) {
                    custom13 = m;
                    break;
                }
            }
            if (custom13 == null) {
                note("setMaterialCustomized(13) missing");
                return;
            }
            if (night(v)) {
                custom13.invoke(v, blur, 40f, 0x000000, 0.35f, 2, 0xBFBFBF, 0.08f, 0, 0xFFFFFF, 0f, 0, 1f, 0);
            } else {
                custom13.invoke(v, blur, 20f, 0xE6E6E6, 0.1f, 0, 0x262626, 0.1f, 7, 0xFFFFFF, 0f, 0, 1f, 0);
            }
            android.view.View.class.getMethod("setGlassEffectTimelineEnable", boolean.class).invoke(v, true);
            android.view.View.class
                    .getMethod("setGlassEffectTimelineLight", int.class, float.class, float.class, float.class)
                    .invoke(v, 0x19b3c6ff, 0f, -5.955f, 11.91f);
            note("folder recipe blur=" + blur + " refr=" + ri + "/" + rr);
        } catch (Throwable t) {
            note("folder recipe failed: " + t);
        } finally {
            IN_RECIPE.set(Boolean.FALSE);
        }
    }

    /** 材质 contentType：0 纯窗口模糊 / 1 轻量补底 / 2 窗口模糊 + 应用内兜底（默认）。 */
    private static int contentType() {
        return Conf.number("island_glass_ct", 2, 0, 2);
    }

    // ---- unpremultiply-from-black, ported from FucSuperX ----
    private static final String UNBLACK_AGSL =
            "uniform shader content;\n"
            + "half4 main(float2 p) {\n"
            + "  half4 c = content.eval(p);\n"
            + "  half m = max(max(c.r, c.g), c.b);\n"
            + "  if (m < 0.004) return half4(0.0);\n"
            + "  return half4(c.rgb, m);\n"
            + "}\n";

    private static android.graphics.RenderEffect unblackFx;
    private static final java.util.WeakHashMap<android.view.View, android.graphics.RenderEffect> THEIR_FX
            = new java.util.WeakHashMap<>();
    private static final java.util.WeakHashMap<android.view.View, Boolean> PAG_VIEWS
            = new java.util.WeakHashMap<>();
    private static final java.util.WeakHashMap<android.view.View, Boolean> KEYED
            = new java.util.WeakHashMap<>();
    private static boolean selfFx;
    private static long lastPagScan;

    private static android.graphics.RenderEffect composed(android.view.View v) {
        android.graphics.RenderEffect t = THEIR_FX.get(v);
        if (unblackFx == null) {
            unblackFx = android.graphics.RenderEffect.createRuntimeShaderEffect(
                    new android.graphics.RuntimeShader(UNBLACK_AGSL), "content");
        }
        return t == null ? unblackFx
                : android.graphics.RenderEffect.createChainEffect(unblackFx, t);
    }

    private static void hookRenderEffect(XposedModule module) {
        try {
            Method m = android.view.View.class.getMethod(
                    "setRenderEffect", android.graphics.RenderEffect.class);
            module.hook(m).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                if (selfFx || !on) return chain.proceed();
                Object v = chain.getThisObject();
                Object e = chain.getArg(0);
                if (v instanceof android.view.View) {
                    if (e == null) THEIR_FX.remove(v);
                    else THEIR_FX.put((android.view.View) v, (android.graphics.RenderEffect) e);
                    if (KEYED.containsKey(v)) return chain.proceed(new Object[]{composed((android.view.View) v)});
                }
                return chain.proceed();
            });
            note("setRenderEffect hooked");
        } catch (Throwable t) {
            note("setRenderEffect hook failed: " + t);
        }
    }

    /** 圆点（摄像头 / 麦克风）时收起玻璃；离开圆点立刻恢复透明底色。 */
    private static void syncDot(Object anim) {
        try {
            boolean d = isDot(capsuleRect(anim));
            if (d == GlassPaint.dot) return;
            GlassPaint.dot = d;
            Object blur = readField(anim, "mBlurVisible");
            Object p = readField(anim, "mPaint");
            if (p instanceof Paint && !d && blur instanceof Boolean && (Boolean) blur) {
                ((Paint) p).setColor(0);
            }
            note("dot=" + (d ? "on" : "off"));
        } catch (Throwable ignored) {
        }
    }

    /** 应用打开 / 收回原子岛的过渡动画期间是否也保持玻璃（island_glass_trans，默认开）。 */
    private static boolean shouldForce(Object anim) {
        if (Conf.flag("island_glass_trans", true)) return true;
        try {
            Object cap = readField(anim, "mMainCapsule");
            if (cap == null) return true;
            return !Boolean.TRUE.equals(cap.getClass().getMethod("isAppTransitionRunning").invoke(cap));
        } catch (Throwable t) {
            return true;
        }
    }

    /**
     * 材质区域跟随胶囊：直接用胶囊自己的显示矩形和圆角半径（FucSuperX 的做法）。
     * 之前用 getMainBounds 推算、圆角取 min(w,h)/2，展开成大卡片后圆角远大于真实值，
     * 玻璃会画成一颗胶囊、底下卡片是圆角矩形，看起来就是两层。
     */
    private static final android.graphics.RectF LAST_REGION = new android.graphics.RectF();
    private static float lastRegionRadius = -1f;
    private static long lastRegionLogAt;

    private static void syncRegion(Object anim) {
        try {
            if (!Conf.flag("island_glass_sync", true)) return;
            Object c = readField(anim, "mContainer");
            if (!(c instanceof android.view.View)) return;
            android.view.View v = (android.view.View) c;
            if (GlassPaint.dot) {
                android.view.View.class
                        .getMethod("setMaterialRegion", android.graphics.RectF.class, float.class)
                        .invoke(v, new android.graphics.RectF(), 0f);
                lastRegionRadius = -1f;
                return;
            }
            Object cap = readField(anim, "mMainCapsule");
            if (cap == null) return;
            java.lang.reflect.Method getRect = cap.getClass().getMethod("getDisplayRect");
            java.lang.reflect.Method getRadius = cap.getClass().getMethod("getDisplayRadius");
            Object ro = getRect.invoke(cap);
            if (!(ro instanceof android.graphics.RectF)) return;
            android.graphics.RectF r = (android.graphics.RectF) ro;
            if (r.width() < 2f || r.height() < 2f) return;
            float rad = ((Number) getRadius.invoke(cap)).floatValue();
            android.graphics.RectF rr = new android.graphics.RectF(r);
            int head = capsuleHeadroom(v, r);
            if (head > 0) {
                int max = v.getResources().getDisplayMetrics().widthPixels - dp(v, 8);
                rr.right = Math.min(rr.right + head, max);
                // 胶囊变宽后左右对称更自然：只往右会让整块偏右
            }
            if (rr.equals(LAST_REGION) && rad == lastRegionRadius) return;
            LAST_REGION.set(rr);
            lastRegionRadius = rad;
            android.view.View.class
                    .getMethod("setMaterialRegion", android.graphics.RectF.class, float.class)
                    .invoke(v, new android.graphics.RectF(rr), rad);
            long nowR = android.os.SystemClock.uptimeMillis();
            if (nowR - lastRegionLogAt > 600) {
                lastRegionLogAt = nowR;
                note("region " + rr.toShortString() + " r=" + rad);
            }
        } catch (Throwable t) {
            note("syncRegion failed: " + t);
        }
    }

    private static void fixCharging(Object anim) {
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        try {
            long now = android.os.SystemClock.uptimeMillis();
            Object container = readField(anim, "mContainer");
            if (container instanceof android.view.View && now - lastPagScan > 250) {
                lastPagScan = now;
                findPag((android.view.View) container, 0);
            }
            for (android.view.View v : new java.util.ArrayList<>(PAG_VIEWS.keySet())) {
                if (v != null) setKey(v, true);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void findPag(android.view.View v, int depth) {
        if (depth > 14) return;
        if (v instanceof android.view.TextureView
                && v.getClass().getName().endsWith("PAGView")) {
            PAG_VIEWS.put(v, Boolean.TRUE);
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) findPag(g.getChildAt(i), depth + 1);
        }
    }

    private static void setKey(android.view.View v, boolean enabled) {
        boolean has = KEYED.containsKey(v);
        if (enabled == has) return;
        selfFx = true;
        try {
            if (enabled) {
                KEYED.put(v, Boolean.TRUE);
                v.setRenderEffect(composed(v));
                note("pag unblack on");
            } else {
                KEYED.remove(v);
                v.setRenderEffect(THEIR_FX.get(v));
            }
        } catch (Throwable t) {
            KEYED.remove(v);
        } finally {
            selfFx = false;
        }
        v.invalidate();
    }

    // ---- 小胶囊文字随背景亮度反色 (FucSuperX updateTextInvert) ----
    // 用 CompositionSamplingListener 采样胶囊背后（本窗口以下图层）的中位亮度：
    // 背景偏亮时给胶囊内的文字/进度条挂反色 ColorMatrix 硬件层，偏暗时还原。
    private static android.view.CompositionSamplingListener sampler;
    private static android.view.View samplerHost;
    private static final android.graphics.Rect sampleRect = new android.graphics.Rect();
    private static long lastSampleReg, lastTextScan;
    private static volatile boolean lightBg;

    /** 采样到的胶囊背后亮度（给岛内歌词文字做反色用）。 */
    static boolean lightBackground() {
        return lightBg;
    }
    private static boolean invertBroken;
    private static float invHi = 0.6f, invLo = 0.5f;
    private static android.graphics.Paint invertPaint;
    private static final java.util.WeakHashMap<android.view.View, Integer> INVERTED
            = new java.util.WeakHashMap<>();

    /** 清除某个 View 上的反色硬件层（自定义歌词颜色时用）。 */
    static void clearTextInvert(android.view.View v) {
        try {
            Integer old = INVERTED.remove(v);
            if (old != null) v.setLayerType(old, null);
        } catch (Throwable ignored) {
        }
    }

    private static boolean isDot(android.graphics.RectF r) {
        return r != null && !r.isEmpty() && r.height() < 104f && r.width() <= r.height() * 1.2f;
    }

    private static android.graphics.RectF capsuleRect(Object anim) {
        try {
            Object cap = readField(anim, "mMainCapsule");
            if (cap == null) return null;
            return (android.graphics.RectF) cap.getClass().getMethod("getDisplayRect").invoke(cap);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void updateTextInvert(Object anim) {
        if (invertBroken) return;
        try {
            Object container = readField(anim, "mContainer");
            if (!(container instanceof android.view.View)) return;
            android.view.View c = (android.view.View) container;
            Object blur = readField(anim, "mBlurVisible");
            boolean glassState = blur instanceof Boolean && (Boolean) blur;
            android.graphics.RectF r = null;
            if (Conf.flag("island_glass_invert", true) && glassState) {
                r = capsuleRect(anim);
                if (isDot(r)) r = null;
            }
            if (r == null || r.isEmpty()) {
                stopSampler();
                applyInvert(c, false);
                return;
            }
            ensureSampler(c, r);
            applyInvert(c, lightBg);
        } catch (Throwable t) {
            invertBroken = true;
            note("text invert disabled: " + t);
        }
    }

    private static void ensureSampler(android.view.View c, android.graphics.RectF r) {
        try {
            int[] loc = new int[2];
            c.getLocationOnScreen(loc);
            android.graphics.Rect want = new android.graphics.Rect(
                    loc[0] + Math.round(r.left), loc[1] + Math.round(r.top),
                    loc[0] + Math.round(r.right), loc[1] + Math.round(r.bottom));
            if (sampler != null && samplerHost == c
                    && Math.abs(want.left - sampleRect.left) <= 8
                    && Math.abs(want.right - sampleRect.right) <= 8
                    && Math.abs(want.top - sampleRect.top) <= 8
                    && Math.abs(want.bottom - sampleRect.bottom) <= 8) {
                return;
            }
            long now = android.os.SystemClock.uptimeMillis();
            if (samplerHost != null && now - lastSampleReg < 200) return;
            Object root = c.getRootSurfaceControl();
            if (root == null) return;
            android.view.SurfaceControl sc = (android.view.SurfaceControl)
                    root.getClass().getMethod("getSurfaceControl").invoke(root);
            if (sc == null || !sc.isValid()) return;
            if (sampler == null) {
                sampler = new android.view.CompositionSamplingListener(c.getContext().getMainExecutor()) {
                    @Override public void onSampleCollected(float luma) {
                        onLuma(luma);
                    }
                };
            } else if (samplerHost != null) {
                android.view.CompositionSamplingListener.unregister(sampler);
            }
            android.view.CompositionSamplingListener.register(
                    sampler, c.getDisplay().getDisplayId(), sc, want);
            sampleRect.set(want);
            samplerHost = c;
            lastSampleReg = now;
            note("sampler -> " + want.toShortString());
        } catch (Throwable t) {
            invertBroken = true;
            note("sampler failed: " + t);
        }
    }

    private static void onLuma(float l) {
        boolean nl = lightBg ? l > invLo : l > invHi;
        if (nl == lightBg) return;
        lightBg = nl;
        android.view.View h = samplerHost;
        if (h != null) h.postInvalidateOnAnimation();
        note("luma=" + l + " light=" + nl);
    }

    private static void stopSampler() {
        if (sampler != null && samplerHost != null) {
            try {
                android.view.CompositionSamplingListener.unregister(sampler);
            } catch (Throwable ignored) {
            }
        }
        samplerHost = null;
        sampleRect.setEmpty();
        lightBg = false;
    }

    private static void applyInvert(android.view.View c, boolean on) {
        if (!on) {
            if (INVERTED.isEmpty()) return;
            for (java.util.Map.Entry<android.view.View, Integer> e : INVERTED.entrySet()) {
                if (e.getKey() != null) e.getKey().setLayerType(e.getValue(), null);
            }
            INVERTED.clear();
            note("text invert off");
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastTextScan < 250 && !INVERTED.isEmpty()) return;
        lastTextScan = now;
        if (invertPaint == null) {
            invertPaint = new android.graphics.Paint();
            invertPaint.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[]{
                    -1, 0, 0, 0, 255,
                    0, -1, 0, 0, 255,
                    0, 0, -1, 0, 255,
                    0, 0, 0, 1, 0}));
        }
        int before = INVERTED.size();
        scanText(c, 0);
        if (INVERTED.size() != before) note("text invert on, views=" + INVERTED.size());
    }

    /** 进度条可能是 RemoteViews 自定义类，只看无障碍类名。 */
    private static boolean isProgress(android.view.View v) {
        if (v instanceof android.widget.ProgressBar) return true;
        CharSequence cn = v.getAccessibilityClassName();
        return cn != null && (cn.toString().endsWith("SeekBar")
                || cn.toString().endsWith("ProgressBar"));
    }

    private static String idName(android.view.View v) {
        int id = v.getId();
        if (id == android.view.View.NO_ID) return "";
        try {
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 通知岛（com.joelau.notifyisland.*）的卡片不参与我们的文字反色：
     * 它们的白/深色文字是卡片自己按材质算的，被我们反色后会变成反色白，和卡片底冲突。
     */
    private static boolean belongsToNotify(android.view.View v) {
        android.view.View cur = v;
        for (int i = 0; i < 12 && cur != null; i++) {
            if (cur.getClass().getName().startsWith("com.joelau.notifyisland")) return true;
            android.view.ViewParent p = cur.getParent();
            cur = p instanceof android.view.View ? (android.view.View) p : null;
        }
        return false;
    }

    private static void scanText(android.view.View v, int d) {
        if (d > 16 || v.getVisibility() != android.view.View.VISIBLE) return;
        if (v.getTag() == PortHooks.CUSTOM_COLOR_TAG) {
            // 用户自定义颜色的歌词文字：不要反色，否则屏幕上颜色和选的对不上
            clearTextInvert(v);
            return;
        }
        String name = idName(v);
        if ("menu_media".equals(name) || "album_view".equals(name)) return; // 图标、专辑封面保持原色
        if (belongsToNotify(v) && skipNotifyInvert(v)) {
            // 通知岛自带底的卡片 / 带底文字：不反色；之前加过反色层的要还原
            clearInvertTree(v);
            return;
        }
        if (v instanceof android.widget.TextView || isProgress(v)
                || (v instanceof android.widget.ImageView && "iv_menu_item".equals(name))) {
            if (!INVERTED.containsKey(v)) {
                INVERTED.put(v, v.getLayerType());
                v.setLayerType(android.view.View.LAYER_TYPE_HARDWARE, invertPaint);
            }
            return;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) scanText(g.getChildAt(i), d + 1);
        }
    }

    /** 递归清理子树里的反色层。 */
    private static void clearInvertTree(android.view.View v) {
        if (v == null) return;
        clearTextInvert(v);
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) clearInvertTree(g.getChildAt(i));
        }
    }

    /**
     * 通知岛（com.joelau.notifyisland）是否不参与反色：
     * - 「自定义原子岛背景」开 → 卡片自带深色底 + 白字，整棵跳过（读不到开关时也按跳过处理，保持旧行为）
     * - 关 → 只有没有自带底的文字才跟着玻璃亮度反色（白底翻深字、深底保持白字）；
     *   带底色的 TextView（未读角标、按钮）跳过；容器继续往下扫。
     */
    private static boolean skipNotifyInvert(android.view.View v) {
        int cb = notifyCustomBg();
        if (cb != 0) return true; // 1 = 开；-1 = 读不到，保守跳过
        if (v instanceof android.widget.TextView) {
            return v.getBackground() != null;
        }
        return false;
    }

    private static android.content.SharedPreferences notifyPrefs;
    private static long notifyPrefsAt;

    /** 1 = 自定义原子岛背景开，0 = 关，-1 = 读不到。 */
    private static int notifyCustomBg() {
        try {
            long now = android.os.SystemClock.uptimeMillis();
            if (notifyPrefs == null || now - notifyPrefsAt > 2000L) {
                XposedModule m = sModule;
                if (m == null) return -1;
                notifyPrefs = m.getRemotePreferences("notify_island");
                notifyPrefsAt = now;
            }
            if (notifyPrefs == null) return -1;
            return notifyPrefs.getBoolean("custom_bg", false) ? 1 : 0;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 当前小胶囊的显示矩形（相对容器）。 */
    static android.graphics.RectF capsuleRectOf(android.view.View container) {
        try {
            Object anim = readField(container, "mContainerAnimator");
            if (anim == null) return null;
            Object cap = readField(anim, "mMainCapsule");
            if (cap == null) return null;
            return (android.graphics.RectF) cap.getClass().getMethod("getDisplayRect").invoke(cap);
        } catch (Throwable t) {
            return null;
        }
    }

    private static java.lang.reflect.Method capSetter;
    private static boolean capProbed;

    static int dp(android.view.View v, int dp) {
        return Math.round(dp * v.getResources().getDisplayMetrics().density);
    }

    /** 收起态小胶囊右侧放不下一句词：按设置把玻璃胶囊往右加宽。 */
    static int capsuleHeadroom(android.view.View v, android.graphics.RectF r) {
        try {
            if (r.height() >= 140f) return 0;
            // 横屏保持系统原样式，一律不加宽
            if (v.getResources().getConfiguration().orientation
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE) return 0;
            if (!Conf.flag("island_lyric_on", true)) return 0;
            // 暂不加宽：加宽会把电池图标一起罩进去，先把歌词放回胶囊内部
            return 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 胶囊宽度是系统按内容算的，收起态右侧放不下一行词。
     * 浮屿同样是「给歌词腾位置」：这里把胶囊的显示矩形整体往右加宽。
     */
    static boolean widenCapsule(android.view.View container, int extra, android.graphics.RectF cur) {
        if (extra <= 0 || cur == null) return false;
        try {
            Object anim = readField(container, "mContainerAnimator");
            Object cap = anim == null ? null : readField(anim, "mMainCapsule");
            if (cap == null) return false;
            if (!capProbed) {
                capProbed = true;
                StringBuilder sb = new StringBuilder("capsule setters:");
                for (java.lang.reflect.Method m : cap.getClass().getMethods()) {
                    if (!m.getName().startsWith("set")) continue;
                    Class<?>[] pt = m.getParameterTypes();
                    sb.append(' ').append(m.getName()).append('/').append(pt.length);
                    if (pt.length == 1 && (pt[0] == android.graphics.RectF.class
                            || pt[0] == android.graphics.Rect.class)) capSetter = m;
                }
                note(sb.toString());
            }
            if (capSetter == null) return false;
            android.graphics.RectF nr = new android.graphics.RectF(cur);
            nr.right += extra;
            Object arg = capSetter.getParameterTypes()[0] == android.graphics.RectF.class ? nr
                    : new android.graphics.Rect(Math.round(nr.left), Math.round(nr.top),
                    Math.round(nr.right), Math.round(nr.bottom));
            capSetter.invoke(cap, arg);
            return true;
        } catch (Throwable t) {
            note("widen capsule failed: " + t);
            return false;
        }
    }

    private static boolean dumped;

    /** 一次性把岛的结构写进日志，用来判断胶囊底色到底是谁画的。 */
    static void boot() {
        always("=== module boot " + BUILD + " ===");
    }

    static void dumpTree(android.view.View v) {
        if (dumped) return;
        if (v.getWidth() == 0 || v.getHeight() == 0) return;
        dumped = true;
        try {
            StringBuilder sb = new StringBuilder("island tree root=");
            sb.append(v.getClass().getName()).append(' ').append(v.getWidth()).append('x').append(v.getHeight());
            always(sb.toString());
            dumpChild(v, 0);
        } catch (Throwable t) {
            note("dump failed: " + t);
        }
    }

    private static void dumpChild(android.view.View v, int depth) {
        if (depth > 8) return;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                android.view.View c = g.getChildAt(i);
                if (c == null) continue;
                always("  " + depth + " " + c.getClass().getSimpleName()
                        + " " + c.getLeft() + "," + c.getTop() + " "
                        + c.getWidth() + "x" + c.getHeight()
                        + " bg=" + (c.getBackground() == null ? "-" : c.getBackground().getClass().getSimpleName())
                        + " vis=" + c.getVisibility());
                dumpChild(c, depth + 1);
            }
        }
    }

    private static boolean isContainer(Class<?> c) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            if (k.getName().endsWith("DynamicCapsuleContainer")) return true;
        }
        return false;
    }

    /** The plugin lives in its own dex: install when that loader appears. */
    private static void hookPluginLoader(XposedModule module) {
        try {
            for (java.lang.reflect.Constructor<?> k
                    : dalvik.system.BaseDexClassLoader.class.getDeclaredConstructors()) {
                Class<?>[] ps = k.getParameterTypes();
                if (ps.length == 0 || ps[0] != String.class) continue;
                module.hook(k).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    Object dex = chain.getArg(0);
                    if (dex instanceof String && ((String) dex).contains("systemuiplugin")) {
                        note("plugin loader: " + ((String) dex).replaceAll(".*/", ""));
                        ClassLoader loader = (ClassLoader) chain.getThisObject();
                        try {
                            hookAnimator(module, Class.forName(ANIMATOR, false, loader));
                        } catch (Throwable ignored) {
                        }
                    }
                    return r;
                });
            }
        } catch (Throwable t) {
            Log.w(TAG, "plugin loader hook failed", t);
        }
    }

    private static void hookAnimator(XposedModule module, Class<?> c) {
        try {
            Field fBlur = field(c, "mBlurVisible");
            Field fPaint = field(c, "mPaint");
            if (fBlur == null || fPaint == null) {
                Log.w(TAG, "island animator fields missing");
                return;
            }
            for (java.lang.reflect.Constructor<?> k : c.getDeclaredConstructors()) {
                module.hook(k).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                    Object r = chain.proceed();
                    try {
                        Object self = chain.getThisObject();
                        Object cur = fPaint.get(self);
                        if (cur instanceof Paint && !(cur instanceof GlassPaint)) {
                            fPaint.set(self, new GlassPaint((Paint) cur, self, fBlur));
                        }
                    } catch (Throwable ignored) {
                    }
                    return r;
                });
            }
            Method blur = c.getDeclaredMethod("updateBlurAppearance", boolean.class);
            blur.setAccessible(true);
            module.hook(blur).setExceptionMode(ExceptionMode.PROTECTIVE).intercept(chain -> {
                Object want = chain.getArg(0);
                if (on && Boolean.FALSE.equals(want) && shouldForce(chain.getThisObject())) {
                    return chain.proceed(new Object[]{Boolean.TRUE});
                }
                return chain.proceed();
            });
            note("animator hooked, paint wrapped=" + (fPaint != null));
        } catch (Throwable t) {
            Log.w(TAG, "island glass hook failed", t);
        }
    }

    private static Field field(Class<?> c, String name) {
        Class<?> k = c;
        while (k != null) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (Throwable ignored) {
                k = k.getSuperclass();
            }
        }
        return null;
    }
}
