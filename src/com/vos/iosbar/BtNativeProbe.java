package com.vos.iosbar;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.DrawableContainer;
import android.graphics.drawable.DrawableWrapper;
import android.graphics.drawable.LayerDrawable;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v4.25：从 vivo 原生状态栏 / 控制中心状态栏行 / QS 面板的原生视图里挖掘蓝牙耳机电量。
 *
 * <p>背景：v4.24 日志显示 AudioManager 有蓝牙音频输出，但 BluetoothManager.getConnectedDevices
 * 全空（多半 systemui 进程缺 BLUETOOTH_CONNECT 被吞异常/无结果），BluetoothDevice 根本拿不到。
 * 这里走「原生图标」路线：原生状态栏/QS 状态行自己会画耳机电量（LevelListDrawable 的 level、
 * contentDescription/文本 "80%"、自定义 View 的 mBatteryLevel/getBatteryLevel() 字段或方法等）。</p>
 *
 * <p>只读：每 30s 或设备签名变化时（且仅主线程）遍历：IosStatusBar 原生子树（statusIcons/sysIcons/
 * notifIcons/notifArea/clock/battery）、QsRowDown.status、QShadeBar 当前目标行、以及
 * WindowManagerGlobal.mViews 各窗口根。逐 view 记 `btview ...` 明细、汇总 `btview-summary ...`，
 * 只接受「蓝牙/耳机关键字视图或其子树」里的电量（避免把手机电池 30% 当耳机电量）；其它视图的候选值
 * 只以 raw 形式记日志。</p>
 */
final class BtNativeProbe {
    private static final String TAG = "iOSBar";
    /** 解析/提取每 5s 一次（让电量变化较快反映到图标），明细 dump 每 30s 一次（避免刷爆日志）。 */
    private static final long EXTRACT_GAP_MS = 5000L;
    private static final long DUMP_GAP_MS = 30000L;
    private static final int MAX_VIEWS = 340;
    private static final int MAX_LINES = 72;

    private static final String[] HEAD_KW = {
            "headset", "bluetooth", "a2dp", "earphone", "earbud", "耳机", "蓝牙",
            "bt_", "_bt", "btbatt", "btbattery", "btlevel", "btpercent", "btstatus",
            "bticon", "bt_icon", "hbt", "vivo_bt", "vivobt", "vivoheadset"
    };
    private static final String[] BATT_KW = {
            "batt", "battery", "level", "percent", "charge", "power", "电量", "电池"
    };
    private static final Pattern PCT = Pattern.compile("(\\d{1,3})\\s*%");
    private static final Pattern PCT_CN = Pattern.compile(
            "(?:电量|电池|battery|level|percent|耳机|蓝牙)[^0-9]{0,10}(\\d{1,3})",
            Pattern.CASE_INSENSITIVE);
    private static final HashMap<Integer, String> ID_NAMES = new HashMap<>();

    private static volatile long lastRunAt;
    private static volatile String lastSig = "";
    private static volatile long lastDumpAt;
    private static volatile String lastDumpSig = "";
    private static volatile int lastLevel = -1;
    private static volatile String lastSource = "";

    private BtNativeProbe() {}

    static int lastLevel() { return lastLevel; }
    static String lastSource() { return lastSource; }

    /** 蓝牙断开/耳机切换时清空缓存，下次连接立刻重扫原生视图（不等 30s）。 */
    static void reset() {
        synchronized (BtNativeProbe.class) {
            lastRunAt = 0L;
            lastSig = "";
            lastDumpAt = 0L;
            lastDumpSig = "";
            lastLevel = -1;
            lastSource = "";
        }
    }

    /**
     * 跑一次（30s/签名节流）并返回上次/本次解析出的耳机电量；拿不到返回 -1。
     * extraRoots：IosStatusBar 的原生状态栏子树（可 null；null 时仍会扫窗口根/QsRowDown）。
     */
    static int probe(Context c, View[] extraRoots, String sig) {
        long now = SystemClock.uptimeMillis();
        String ns = sig == null ? "" : sig;
        boolean dump;
        synchronized (BtNativeProbe.class) {
            if (now - lastRunAt < EXTRACT_GAP_MS && ns.equals(lastSig)) return lastLevel;
            if (Looper.myLooper() != Looper.getMainLooper()) return lastLevel;
            lastRunAt = now;
            lastSig = ns;
            dump = now - lastDumpAt >= DUMP_GAP_MS || !ns.equals(lastDumpSig);
            if (dump) {
                lastDumpAt = now;
                lastDumpSig = ns;
            }
        }
        try {
            run(c, extraRoots, ns, dump);
        } catch (Throwable t) {
            if (dump) IslandGlass.always("btview error " + t);
        }
        return lastLevel;
    }

    private static final class State {
        int views;
        int lines;
        int cands;
        int rawCands;
        int bestPrio = -1;
        boolean dump;
    }

    private static void addRoot(List<View> roots, List<String> tags, View v, String tag) {
        if (v == null) return;
        try {
            if (!v.isAttachedToWindow()) return;
        } catch (Throwable ignored) {
        }
        for (int i = 0; i < roots.size(); i++) if (roots.get(i) == v) return;
        roots.add(v);
        tags.add(tag);
    }

    private static void run(Context c, View[] extraRoots, String sig, boolean dump) {
        lastLevel = -1;
        lastSource = "";
        List<View> roots = new ArrayList<>();
        List<String> tags = new ArrayList<>();
        if (extraRoots != null) {
            for (View v : extraRoots) addRoot(roots, tags, v, "sb");
        }
        try {
            View qr = reflectView("com.doubao.hidecelltype.QsRowDown", "status");
            if (qr != null && qr.isAttachedToWindow()) addRoot(roots, tags, qr, "qsrow");
        } catch (Throwable ignored) {
        }
        try {
            View[] q = QShadeBar.btProbeRoots();
            if (q != null) {
                for (View v : q) addRoot(roots, tags, v, "qshide");
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object inst = wmg.getMethod("getInstance").invoke(null);
            Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            Object obj = f.get(inst);
            if (obj instanceof List) {
                int i = 0;
                for (Object o : (List<?>) obj) {
                    if (o instanceof View) addRoot(roots, tags, (View) o, "win" + (i++));
                }
            }
        } catch (Throwable ignored) {
        }
        if (roots.isEmpty()) {
            if (dump) IslandGlass.always("btview none roots=0");
            return;
        }
        State st = new State();
        st.dump = dump;
        IdentityHashMap<View, Boolean> seen = new IdentityHashMap<>();
        for (int i = 0; i < roots.size(); i++) {
            dfs(roots.get(i), tags.get(i), 0, 16, seen, st, false);
            if (st.views >= MAX_VIEWS) break;
        }
        if (dump) {
            IslandGlass.always("btview-summary level=" + lastLevel + " src=" + lastSource
                    + " cands=" + st.cands + " raw=" + st.rawCands + " views=" + st.views
                    + " lines=" + st.lines + " roots=" + roots.size() + " sig=" + sigHash(sig));
        }
    }

    private static boolean isFocused(String tag) {
        return tag != null && (tag.startsWith("sb") || tag.startsWith("qsrow")
                || tag.startsWith("qshide"));
    }

    private static void dfs(View v, String tag, int depth, int maxDepth,
                            IdentityHashMap<View, Boolean> seen, State st, boolean inHeadset) {
        if (v == null || depth > maxDepth || st.views >= MAX_VIEWS) return;
        if (seen.put(v, Boolean.TRUE) != null) return;
        st.views++;
        boolean focused = isFocused(tag);
        String cls = v.getClass().getSimpleName();
        String cl = cls.toLowerCase(Locale.US);
        String idn = resName(v);
        String idl = idn == null ? "" : idn.toLowerCase(Locale.US);
        String desc = safeDesc(v);
        String dl = desc.toLowerCase(Locale.US);
        String txt = v instanceof TextView ? safeText((TextView) v) : "";
        String tl = txt.toLowerCase(Locale.US);
        boolean headSelf = containsAny(cl, HEAD_KW) || containsAny(idl, HEAD_KW)
                || containsAny(dl, HEAD_KW);
        boolean inHead = inHeadset || headSelf;
        boolean battKw = containsAny(cl, BATT_KW) || containsAny(idl, BATT_KW)
                || containsAny(dl, BATT_KW) || containsAny(tl, BATT_KW);

        List<String> notes = new ArrayList<>();
        int cand = -1;
        String candSrc = "";
        int candPrio = -1;
        boolean raw = false;

        // 1) contentDescription / text 里的百分比
        int pct = parsePct(desc);
        String pctWhere = "desc";
        if (pct < 0) {
            pct = parsePct(txt);
            pctWhere = "text";
        }
        if (pct >= 0) {
            notes.add("pct=" + pct + "(" + pctWhere + ")");
            if (inHead) {
                int prio = 8 + (headSelf ? 3 : 0);
                if (prio > candPrio) {
                    cand = pct;
                    candSrc = pctWhere + "=" + pct;
                    candPrio = prio;
                }
            } else {
                raw = true;
            }
        }

        // 2) drawable level（背景/ImageView drawable；LevelListDrawable 0..100 或 0..10000 按比例）
        int dlv = -1;
        String dsrc = "";
        try {
            Drawable bg = v.getBackground();
            if (bg != null) {
                int r = drawableLevel(bg, 0);
                if (r >= 0) {
                    dlv = r;
                    dsrc = "bg:" + drawableName(bg);
                }
            }
        } catch (Throwable ignored) {
        }
        if (v instanceof ImageView) {
            try {
                Drawable d = ((ImageView) v).getDrawable();
                if (d != null) {
                    int r = drawableLevel(d, 0);
                    if (r >= 0) {
                        dlv = r;
                        dsrc = "img:" + drawableName(d);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (dlv >= 0) {
            notes.add("drawLevel=" + dlv + "(" + dsrc + ")");
            if (inHead) {
                int prio = 7 + (headSelf ? 3 : 0);
                if (prio > candPrio) {
                    cand = dlv;
                    candSrc = dsrc;
                    candPrio = prio;
                }
            } else {
                raw = true;
            }
        }

        // 3) ProgressBar
        if (v instanceof ProgressBar) {
            try {
                ProgressBar pb = (ProgressBar) v;
                int max = pb.getMax();
                int prog = pb.getProgress();
                if (max > 0 && prog > 0) {
                    int val = Math.max(1, Math.min(100, Math.round(prog * 100f / max)));
                    notes.add("prog=" + prog + "/" + max + "(" + val + "%)");
                    if (inHead) {
                        int prio = 7 + (headSelf ? 3 : 0);
                        if (prio > candPrio) {
                            cand = val;
                            candSrc = "progress";
                            candPrio = prio;
                        }
                    } else {
                        raw = true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        // 4) 自定义 View 上名字含 batt/level/percent/charge/power/headset/bluetooth/bt 的字段/方法
        if (inHead || battKw || focused) {
            int[] cbuf = new int[]{-1};
            String[] sbuf = new String[]{""};
            int[] csc = new int[]{0};
            reflectInfo(v, notes, cbuf, sbuf, csc);
            if (cbuf[0] >= 0) {
                notes.add("cand=" + cbuf[0] + "(" + sbuf[0] + ",s" + csc[0] + ")");
                if (inHead) {
                    int prio = csc[0] + (headSelf ? 3 : 0);
                    if (prio > candPrio) {
                        cand = cbuf[0];
                        candSrc = sbuf[0];
                        candPrio = prio;
                    }
                } else {
                    raw = true;
                }
            }
        }

        // 5) 接受候选：只在耳机关键字视图或其子树里（避免把手机电池 30% 当耳机）
        if (cand >= 0) {
            st.cands++;
            String src = tag + ":" + cls + "#" + (idn == null ? "?" : idn) + "/" + candSrc;
            if (candPrio > st.bestPrio) {
                st.bestPrio = candPrio;
                lastLevel = cand;
                lastSource = src;
                if (st.dump) {
                    IslandGlass.always("btview-hit value=" + cand + " prio=" + candPrio
                            + " src=" + src + " headSelf=" + headSelf
                            + " inHead=" + inHead + " tag=" + tag);
                }
            }
        } else if (raw) {
            st.rawCands++;
        }

        // 6) 输出 dump 行
        boolean wantDump = inHead || battKw || !notes.isEmpty()
                || (focused && (idn != null || v instanceof TextView
                || v instanceof ImageView || v instanceof ProgressBar));
        if (st.dump && wantDump && st.lines < MAX_LINES) {
            st.lines++;
            IslandGlass.always(lineFor(tag, depth, v, idn, cls, desc, txt, notes,
                    cand >= 0 ? ("HIT=" + cand) : (raw ? "raw=1" : "")));
        }

        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            int n = g.getChildCount();
            for (int i = 0; i < n; i++) {
                dfs(g.getChildAt(i), tag, depth + 1, maxDepth, seen, st, inHead);
                if (st.views >= MAX_VIEWS) break;
            }
        }
    }

    private static String lineFor(String tag, int depth, View v, String idn, String cls,
                                  String desc, String txt, List<String> notes, String extra) {
        StringBuilder sb = new StringBuilder("btview ");
        sb.append(tag).append(" d").append(depth).append(' ').append(cls)
                .append(" id=").append(idn == null ? "?" : idn);
        try {
            sb.append(" xy=").append(v.getLeft()).append(',').append(v.getTop())
                    .append(' ').append(v.getWidth()).append('x').append(v.getHeight());
        } catch (Throwable ignored) {
        }
        sb.append(" vis=").append(v.getVisibility()).append(" a=").append(round2(v.getAlpha()));
        if (!desc.isEmpty()) sb.append(" desc=\"").append(trim(desc, 70)).append('"');
        if (!txt.isEmpty()) sb.append(" txt=\"").append(trim(txt, 60)).append('"');
        if (!notes.isEmpty()) sb.append(" [").append(join(notes, ";", 180)).append(']');
        if (extra != null && !extra.isEmpty()) sb.append(' ').append(extra);
        return sb.toString();
    }

    /** 字段/方法名优先级：headset/bt > batt/percent > level > charge > power。 */
    private static int keyScore(String lower) {
        if (lower == null) return 0;
        if (lower.contains("headset") || lower.contains("bluetooth")
                || lower.contains("earphone") || lower.contains("bt")
                || lower.contains("耳机") || lower.contains("蓝牙")) return 8;
        if (lower.contains("batt") || lower.contains("percent")) return 7;
        if (lower.contains("level")) return 6;
        if (lower.contains("charge")) return 5;
        if (lower.contains("power")) return 2;
        return 1;
    }

    private static void reflectInfo(View v, List<String> notes, int[] cand, String[] src,
                                    int[] score) {
        Class<?> c = v.getClass();
        int steps = 0;
        while (c != null && steps < 6) {
            String cn = c.getName();
            if (cn.equals("android.view.View") || cn.equals("java.lang.Object")) break;
            if (cn.startsWith("android.") || cn.startsWith("java.") || cn.startsWith("kotlin.")) {
                c = c.getSuperclass();
                steps++;
                continue;
            }
            try {
                for (Field f : c.getDeclaredFields()) {
                    String fn = f.getName();
                    String fl = fn.toLowerCase(Locale.US);
                    if (!matchKey(fl)) continue;
                    if (Modifier.isStatic(f.getModifiers())) continue;
                    Class<?> ft = f.getType();
                    if (ft != int.class && ft != Integer.class
                            && ft != String.class && ft != boolean.class && ft != Boolean.class) continue;
                    try {
                        f.setAccessible(true);
                        Object val = f.get(v);
                        if (val instanceof Integer) {
                            int iv = (Integer) val;
                            notes.add(fn + "=" + iv);
                            int sc = keyScore(fl);
                            if (iv > 0 && iv <= 100 && (cand[0] < 0 || sc > score[0])) {
                                cand[0] = iv;
                                src[0] = "f." + fn;
                                score[0] = sc;
                            }
                        } else if (val instanceof String) {
                            String sv = trim((String) val, 50);
                            notes.add(fn + "=\"" + sv + "\"");
                            int p = parsePct(sv);
                            if (p < 0) p = parsePlainNum(sv, fl);
                            int sc = keyScore(fl);
                            if (p >= 0 && (cand[0] < 0 || sc > score[0])) {
                                cand[0] = p;
                                src[0] = "f." + fn;
                                score[0] = sc;
                            }
                        } else if (val instanceof Boolean) {
                            notes.add(fn + "=" + val);
                        }
                    } catch (Throwable t) {
                        notes.add(fn + "!");
                    }
                }
                int mc = 0;
                for (Method m : c.getDeclaredMethods()) {
                    if (mc >= 8) break;
                    if (m.getParameterTypes().length != 0) continue;
                    String mn = m.getName();
                    String ml = mn.toLowerCase(Locale.US);
                    if (ml.startsWith("set") || !matchKey(ml)) continue;
                    if (Modifier.isStatic(m.getModifiers())) continue;
                    mc++;
                    try {
                        m.setAccessible(true);
                        Object val = m.invoke(v);
                        if (val instanceof Integer) {
                            int iv = (Integer) val;
                            notes.add(mn + "()=" + iv);
                            int sc = keyScore(ml);
                            if (iv > 0 && iv <= 100 && (cand[0] < 0 || sc > score[0])) {
                                cand[0] = iv;
                                src[0] = "m." + mn;
                                score[0] = sc;
                            }
                        } else if (val instanceof String) {
                            String sv = trim((String) val, 50);
                            notes.add(mn + "()=\"" + sv + "\"");
                            int p = parsePct(sv);
                            if (p < 0) p = parsePlainNum(sv, ml);
                            int sc = keyScore(ml);
                            if (p >= 0 && (cand[0] < 0 || sc > score[0])) {
                                cand[0] = p;
                                src[0] = "m." + mn;
                                score[0] = sc;
                            }
                        } else if (val instanceof Boolean) {
                            notes.add(mn + "()=" + val);
                        }
                    } catch (Throwable t) {
                        notes.add(mn + "()!");
                    }
                }
            } catch (Throwable ignored) {
            }
            c = c.getSuperclass();
            steps++;
        }
    }

    private static boolean matchKey(String lower) {
        if (lower == null || lower.isEmpty()) return false;
        if (lower.contains("batt") || lower.contains("level") || lower.contains("percent")
                || lower.contains("charge") || lower.contains("power")
                || lower.contains("headset") || lower.contains("bluetooth")) return true;
        return lower.equals("bt") || lower.startsWith("bt") || lower.endsWith("bt")
                || lower.contains("bt_") || lower.contains("_bt");
    }

    // ------------------------------------------------------------------ drawable

    private static String drawableName(Drawable d) {
        if (d == null) return "null";
        String n = d.getClass().getSimpleName();
        int lv = -999;
        try {
            lv = d.getLevel();
        } catch (Throwable ignored) {
        }
        return n + "(level=" + lv + ")";
    }

    private static int drawableLevel(Drawable d, int depth) {
        if (d == null || depth > 4) return -1;
        try {
            // 默认 level=0 的普通 drawable（Bitmap/Vector 等）不是电量：只有 level>0 才认
            int raw = d.getLevel();
            if (raw > 0) {
                int c = convLevel(raw);
                if (c >= 0) return c;
            }
        } catch (Throwable ignored) {
        }
        // 自定义 Drawable 把电量放在字段/方法里（mLevel/mBatteryLevel/getLevel 等，非 android.* 类）
        try {
            Class<?> dc = d.getClass();
            if (!dc.getName().startsWith("android.") && !dc.getName().startsWith("java.")) {
                Class<?> cur = dc;
                int steps = 0;
                while (cur != null && steps < 4) {
                    String cn = cur.getName();
                    if (cn.startsWith("android.") || cn.startsWith("java.")) break;
                    for (Field f : cur.getDeclaredFields()) {
                        String fl = f.getName().toLowerCase(Locale.US);
                        if (!matchKey(fl)) continue;
                        if (f.getType() != int.class && f.getType() != Integer.class) continue;
                        try {
                            f.setAccessible(true);
                            Object fv = f.get(d);
                            if (fv instanceof Integer) {
                                int iv = (Integer) fv;
                                if (iv > 0 && iv <= 100) return iv;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    int mc = 0;
                    for (Method m : cur.getDeclaredMethods()) {
                        if (mc >= 6) break;
                        if (m.getParameterTypes().length != 0) continue;
                        String ml = m.getName().toLowerCase(Locale.US);
                        if (ml.startsWith("set") || !matchKey(ml)) continue;
                        mc++;
                        try {
                            m.setAccessible(true);
                            Object mv = m.invoke(d);
                            if (mv instanceof Integer) {
                                int iv = (Integer) mv;
                                if (iv > 0 && iv <= 100) return iv;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                    cur = cur.getSuperclass();
                    steps++;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (d instanceof DrawableContainer) {
                Drawable cur = ((DrawableContainer) d).getCurrent();
                if (cur != null && cur != d) {
                    int r = drawableLevel(cur, depth + 1);
                    if (r >= 0) return r;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (d instanceof LayerDrawable) {
                LayerDrawable ld = (LayerDrawable) d;
                int n = ld.getNumberOfLayers();
                for (int i = 0; i < n && i < 8; i++) {
                    int r = drawableLevel(ld.getDrawable(i), depth + 1);
                    if (r >= 0) return r;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (d instanceof DrawableWrapper) {
                int r = drawableLevel(((DrawableWrapper) d).getDrawable(), depth + 1);
                if (r >= 0) return r;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /** drawable level 0..100 直接当百分比；101..10000 按 /100 换算；其它视为未知。 */
    private static int convLevel(int lvl) {
        if (lvl >= 0 && lvl <= 100) return lvl;
        if (lvl > 100 && lvl <= 10000) return Math.max(0, Math.min(100, Math.round(lvl / 100f)));
        return -1;
    }

    // ------------------------------------------------------------------ helpers

    private static int parsePct(String s) {
        if (s == null || s.isEmpty()) return -1;
        try {
            Matcher m = PCT.matcher(s);
            while (m.find()) {
                int v = Integer.parseInt(m.group(1));
                if (v >= 0 && v <= 100) return v;
            }
            Matcher m2 = PCT_CN.matcher(s);
            if (m2.find()) {
                int v = Integer.parseInt(m2.group(1));
                if (v >= 0 && v <= 100) return v;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /** 字段/方法名字本身是电量语义时，字符串 "80" 也当作 80%。 */
    private static int parsePlainNum(String s, String keyLower) {
        if (s == null || keyLower == null) return -1;
        String k = keyLower.toLowerCase(Locale.US);
        if (!(k.contains("batt") || k.contains("percent") || k.contains("level")
                || k.contains("charge") || k.contains("power"))) return -1;
        try {
            String t = s.trim();
            if (t.endsWith("%")) t = t.substring(0, t.length() - 1).trim();
            if (t.length() > 3 || t.isEmpty()) return -1;
            for (int i = 0; i < t.length(); i++) if (!Character.isDigit(t.charAt(i))) return -1;
            int v = Integer.parseInt(t);
            return (v > 0 && v <= 100) ? v : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static String safeDesc(View v) {
        try {
            CharSequence cs = v.getContentDescription();
            return cs == null ? "" : cs.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String safeText(TextView v) {
        try {
            CharSequence cs = v.getText();
            return cs == null ? "" : cs.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static View reflectView(String className, String fieldName) {
        try {
            ClassLoader cl = BtNativeProbe.class.getClassLoader();
            Class<?> c;
            try {
                c = Class.forName(className, false, cl);
            } catch (Throwable t) {
                c = Class.forName(className);
            }
            Field f = c.getDeclaredField(fieldName);
            f.setAccessible(true);
            Object v = f.get(null);
            return v instanceof View ? (View) v : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String resName(View v) {
        if (v == null) return null;
        int id;
        try {
            id = v.getId();
        } catch (Throwable t) {
            return null;
        }
        if (id == 0 || id == View.NO_ID) return null;
        String n = ID_NAMES.get(id);
        if (n != null) return n;
        try {
            n = v.getResources().getResourceEntryName(id);
        } catch (Throwable t) {
            n = "";
        }
        if (ID_NAMES.size() < 4096) ID_NAMES.put(id, n);
        return n.isEmpty() ? null : n;
    }

    private static boolean containsAny(String s, String[] kws) {
        if (s == null || s.isEmpty()) return false;
        for (String k : kws) if (s.contains(k)) return true;
        return false;
    }

    private static String trim(String s, int max) {
        if (s == null) return "";
        String r = s.replace('\n', ' ').replace('\r', ' ').trim();
        return r.length() > max ? r.substring(0, max) + "…" : r;
    }

    private static String join(List<String> items, String sep, int max) {
        StringBuilder sb = new StringBuilder();
        for (String it : items) {
            if (sb.length() > 0) sb.append(sep);
            if (sb.length() + it.length() > max) {
                sb.append("…");
                break;
            }
            sb.append(it);
        }
        return sb.toString();
    }

    private static float round2(float f) {
        return Math.round(f * 100f) / 100f;
    }

    private static String sigHash(String sig) {
        if (sig == null || sig.isEmpty()) return "-";
        return Integer.toHexString(sig.hashCode());
    }
}
