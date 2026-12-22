package com.vos.iosbar;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.hardware.camera2.CameraManager;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.nfc.NfcAdapter;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.telephony.TelephonyManager;

import java.lang.reflect.Method;

/**
 * 控制中心「七合一」12 项直接开关（对应参考 App toggle/state/openSecondary 的 spec 0..11）。
 * 全部 try/catch；切换失败时回退打开对应设置页（手电筒无设置页，仅记录日志）。
 * 状态读取每次实时查询（调用方负责轮询/刷新）。
 */
final class ControlCenterActions {

    static final int SPEC_WIFI = 0;
    static final int SPEC_HOTSPOT = 1;
    static final int SPEC_CELL = 2;
    static final int SPEC_LOCATION = 3;
    static final int SPEC_AIRPLANE = 4;
    static final int SPEC_DND = 5;
    static final int SPEC_POWER = 6;
    static final int SPEC_BLUETOOTH = 7;
    static final int SPEC_FLASHLIGHT = 8;
    static final int SPEC_DARK = 9;
    static final int SPEC_ROTATE = 10;
    static final int SPEC_NFC = 11;

    private static volatile boolean torchOn;
    private static volatile long lastFailLogAt;
    private static volatile String lastFailKey = "";

    private ControlCenterActions() {}

    private static synchronized void logFail(String key, String msg) {
        long now = SystemClock.uptimeMillis();
        if (key.equals(lastFailKey) && now - lastFailLogAt < 4000) return;
        lastFailKey = key;
        lastFailLogAt = now;
        ControlCenter.log("act " + msg);
    }

    // ------------------------------------------------------------------ state

    static boolean isOn(Context ctx, int spec) {
        if (ctx == null) return false;
        try {
            switch (spec) {
                case SPEC_WIFI: {
                    WifiManager wm = wifi(ctx);
                    return wm != null && wm.isWifiEnabled();
                }
                case SPEC_HOTSPOT: {
                    try {
                        ConnectivityManager cm = conn(ctx);
                        Object r = callNoArg(cm, "isWifiApEnabled");
                        if (r instanceof Boolean) return (Boolean) r;
                    } catch (Throwable ignored) {
                    }
                    return Settings.Global.getInt(ctx.getContentResolver(), "wifi_ap_state", 11) == 13;
                }
                case SPEC_CELL:
                    return Settings.Global.getInt(ctx.getContentResolver(), "mobile_data", 1) != 0;
                case SPEC_LOCATION:
                    return Settings.Secure.getInt(ctx.getContentResolver(), "location_mode", 0) != 0;
                case SPEC_AIRPLANE:
                    return Settings.Global.getInt(ctx.getContentResolver(), "airplane_mode_on", 0) != 0;
                case SPEC_DND:
                    return Settings.Global.getInt(ctx.getContentResolver(), "zen_mode", 0) != 0;
                case SPEC_POWER: {
                    try {
                        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
                        if (pm != null) return pm.isPowerSaveMode();
                    } catch (Throwable ignored) {
                    }
                    return Settings.Global.getInt(ctx.getContentResolver(), "low_power", 0) != 0;
                }
                case SPEC_BLUETOOTH: {
                    BluetoothAdapter a = bt(ctx);
                    return a != null && a.isEnabled();
                }
                case SPEC_FLASHLIGHT:
                    return torchOn;
                case SPEC_DARK: {
                    Object um = ctx.getSystemService(Context.UI_MODE_SERVICE);
                    Object v = callNoArg(um, "getNightMode");
                    return v instanceof Integer && (Integer) v == 2;
                }
                case SPEC_ROTATE:
                    return Settings.System.getInt(ctx.getContentResolver(), "accelerometer_rotation", 0) != 0;
                case SPEC_NFC: {
                    NfcAdapter nfc = NfcAdapter.getDefaultAdapter(ctx);
                    if (nfc == null) return false;
                    // getAdapterState() 是隐藏 API；公开的 isEnabled() 语义等价（STATE_ON）
                    Object st = callNoArg(nfc, "getAdapterState");
                    if (st instanceof Integer) return (Integer) st == 3;
                    return nfc.isEnabled();
                }
                default:
                    return false;
            }
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ toggle

    /** 切换一项；失败时打开对应设置页兜底。 */
    static void toggle(Context ctx, int spec) {
        if (ctx == null) return;
        boolean target = !isOn(ctx, spec);
        boolean ok = false;
        try {
            switch (spec) {
                case SPEC_WIFI: {
                    WifiManager wm = wifi(ctx);
                    ok = wm != null && wm.setWifiEnabled(target);
                    break;
                }
                case SPEC_HOTSPOT:
                    ok = hotspot(ctx, target);
                    break;
                case SPEC_CELL:
                    ok = mobileData(ctx, target);
                    break;
                case SPEC_LOCATION:
                    ok = Settings.Secure.putInt(ctx.getContentResolver(), "location_mode", target ? 3 : 0);
                    break;
                case SPEC_AIRPLANE:
                    ok = Settings.Global.putInt(ctx.getContentResolver(), "airplane_mode_on", target ? 1 : 0);
                    break;
                case SPEC_DND:
                    ok = dnd(ctx, target);
                    break;
                case SPEC_POWER:
                    ok = Settings.Global.putInt(ctx.getContentResolver(), "low_power", target ? 1 : 0);
                    break;
                case SPEC_BLUETOOTH: {
                    BluetoothAdapter a = bt(ctx);
                    ok = a != null && (target ? a.enable() : a.disable());
                    break;
                }
                case SPEC_FLASHLIGHT:
                    ok = flashlight(ctx, target);
                    break;
                case SPEC_DARK:
                    ok = dark(ctx, target);
                    break;
                case SPEC_ROTATE:
                    ok = Settings.System.putInt(ctx.getContentResolver(), "accelerometer_rotation", target ? 1 : 0);
                    break;
                case SPEC_NFC: {
                    NfcAdapter nfc = NfcAdapter.getDefaultAdapter(ctx);
                    ok = nfc != null && (target ? nfc.enable() : nfc.disable());
                    break;
                }
                default:
                    ok = false;
            }
        } catch (Throwable t) {
            ok = false;
            logFail("toggle" + spec, "toggle spec=" + spec + " fail " + t);
        }
        if (!ok) {
            logFail("togglefail" + spec, "toggle spec=" + spec + " target=" + target + " -> settings");
            openSettings(ctx, spec);
        }
    }

    private static boolean hotspot(Context ctx, boolean target) {
        // 1) ConnectivityManager.startTethering / stopTethering（隐藏 API，参考实现同款）
        try {
            ConnectivityManager cm = conn(ctx);
            if (cm != null) {
                if (target) {
                    Class<?> cbCls = Class.forName("android.net.ConnectivityManager$OnStartTetheringCallback");
                    final Object cb = java.lang.reflect.Proxy.newProxyInstance(
                            cbCls.getClassLoader(), new Class<?>[]{cbCls}, (p, m, a) -> null);
                    // 旧签名: startTethering(int, boolean, OnStartTetheringCallback, Handler)
                    try {
                        Method m = cm.getClass().getMethod("startTethering",
                                int.class, boolean.class, cbCls, Handler.class);
                        m.setAccessible(true);
                        m.invoke(cm, 0, true, cb, new Handler(Looper.getMainLooper()));
                        return true;
                    } catch (Throwable ignored) {
                    }
                    // 新签名: startTethering(int, Executor, OnStartTetheringCallback)
                    try {
                        Method m = cm.getClass().getMethod("startTethering",
                                int.class, java.util.concurrent.Executor.class, cbCls);
                        m.setAccessible(true);
                        m.invoke(cm, 0, (java.util.concurrent.Executor) Runnable::run, cb);
                        return true;
                    } catch (Throwable ignored) {
                    }
                } else {
                    try {
                        Method m = cm.getClass().getMethod("stopTethering", int.class);
                        m.setAccessible(true);
                        m.invoke(cm, 0);
                        return true;
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // 2) WifiManager.setWifiApEnabled(boolean) / (WifiConfiguration, boolean)（隐藏 API 兜底）
        try {
            WifiManager wm = wifi(ctx);
            if (wm != null) {
                try {
                    Method m = wm.getClass().getMethod("setWifiApEnabled", boolean.class);
                    m.setAccessible(true);
                    Object r = m.invoke(wm, target);
                    if (r instanceof Boolean && !(Boolean) r) return false;
                    return true;
                } catch (Throwable ignored) {
                }
                try {
                    Method m = wm.getClass().getMethod("setWifiApEnabled",
                            Class.forName("android.net.wifi.WifiConfiguration"), boolean.class);
                    m.setAccessible(true);
                    Object r = m.invoke(wm, null, target);
                    if (r instanceof Boolean && !(Boolean) r) return false;
                    return true;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean mobileData(Context ctx, boolean target) {
        boolean ok = Settings.Global.putInt(ctx.getContentResolver(), "mobile_data", target ? 1 : 0);
        try {
            TelephonyManager tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null) {
                Method m = tm.getClass().getMethod("setDataEnabled", boolean.class);
                m.setAccessible(true);
                m.invoke(tm, target);
            }
        } catch (Throwable ignored) {
        }
        return ok;
    }

    private static boolean dnd(Context ctx, boolean target) {
        try {
            Object nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            Method m = nm.getClass().getDeclaredMethod("setZenMode", int.class, Uri.class, String.class);
            m.setAccessible(true);
            m.invoke(nm, target ? 1 : 0, null, "");
            return true;
        } catch (Throwable ignored) {
            try {
                return Settings.Global.putInt(ctx.getContentResolver(), "zen_mode", target ? 1 : 0);
            } catch (Throwable t) {
                return false;
            }
        }
    }

    private static boolean flashlight(Context ctx, boolean target) {
        try {
            CameraManager cm = (CameraManager) ctx.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) return false;
            String[] ids = cm.getCameraIdList();
            if (ids == null || ids.length == 0) return false;
            cm.setTorchMode(ids[0], target);
            torchOn = target;
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean dark(Context ctx, boolean target) {
        try {
            Object um = ctx.getSystemService(Context.UI_MODE_SERVICE);
            if (um == null) return false;
            Method m = um.getClass().getMethod("setNightModeActivated", boolean.class);
            m.setAccessible(true);
            m.invoke(um, target);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ settings fallback

    /** 长按磁贴 / 切换失败兜底：打开对应设置页。 */
    static void openSettings(Context ctx, int spec) {
        if (ctx == null) return;
        // 参考实现先收起控制中心再起 Activity（避免残留面板盖住设置页）
        collapsePanels(ctx);
        String primary = null;
        String fallback = null;
        ComponentName comp = null;
        Intent extra = null;
        switch (spec) {
            case SPEC_WIFI:
                primary = "android.settings.WIFI_SETTINGS";
                break;
            case SPEC_HOTSPOT:
                primary = "android.settings.TETHER_SETTINGS";
                fallback = "android.settings.WIRELESS_SETTINGS";
                break;
            case SPEC_CELL:
                primary = "android.settings.NETWORK_OPERATOR_SETTINGS";
                fallback = "android.settings.WIRELESS_SETTINGS";
                break;
            case SPEC_LOCATION:
                primary = "android.settings.LOCATION_SOURCE_SETTINGS";
                break;
            case SPEC_AIRPLANE:
                primary = "android.settings.AIRPLANE_MODE_SETTINGS";
                break;
            case SPEC_DND:
                primary = "android.settings.ZEN_MODE_SETTINGS";
                fallback = "android.settings.SOUND_SETTINGS";
                break;
            case SPEC_POWER:
                comp = new ComponentName("com.iqoo.powersaving",
                        "com.iqoo.powersaving.PowerSavingManagerActivity");
                extra = new Intent();
                extra.putExtra("entry_tab_index", 1);
                fallback = "android.settings.BATTERY_SAVER_SETTINGS";
                break;
            case SPEC_BLUETOOTH:
                primary = "android.settings.BLUETOOTH_SETTINGS";
                break;
            case SPEC_FLASHLIGHT:
                // 参考实现打开 vivo 原生详情页，无对应 Settings Action；Phase 1 不做兜底
                logFail("openflash", "long-press flashlight: no settings page (native detail in ref)");
                return;
            case SPEC_DARK:
                primary = "vivo.intent.action.InvertedMode";
                fallback = "android.settings.DISPLAY_SETTINGS";
                break;
            case SPEC_ROTATE:
                primary = "android.settings.DISPLAY_SETTINGS";
                break;
            case SPEC_NFC:
                primary = "android.settings.NFC_SETTINGS";
                break;
            default:
                return;
        }

        boolean started = false;
        if (comp != null) {
            try {
                Intent in = extra != null ? extra : new Intent();
                in.setComponent(comp);
                in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                ctx.startActivity(in);
                started = true;
            } catch (Throwable ignored) {
            }
        } else if (primary != null) {
            started = tryStart(ctx, primary, spec == SPEC_DARK);
        }
        if (!started && fallback != null) started = tryStart(ctx, fallback, false);
        if (!started) {
            try {
                ctx.startActivity(new Intent("android.settings.SETTINGS")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            } catch (Throwable t) {
                logFail("opensettings" + spec, "open settings fail spec=" + spec + " " + t);
            }
        }
    }

    private static boolean tryStart(Context ctx, String action, boolean settingsPkg) {
        try {
            Intent in = new Intent(action);
            if (settingsPkg) in.setPackage("com.android.settings");
            in.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            ctx.startActivity(in);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ helpers

    /** 收起原生 QS（参考 QsToolbar.collapseToDesktop：statusbar 服务 collapsePanels）。 */
    private static void collapsePanels(Context ctx) {
        try {
            Object sb = ctx.getSystemService("statusbar");
            if (sb == null) return;
            Method m = sb.getClass().getMethod("collapsePanels");
            m.setAccessible(true);
            m.invoke(sb);
        } catch (Throwable ignored) {
        }
    }

    private static WifiManager wifi(Context ctx) {
        try {
            return (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        } catch (Throwable t) {
            return null;
        }
    }

    private static ConnectivityManager conn(Context ctx) {
        try {
            return (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        } catch (Throwable t) {
            return null;
        }
    }

    private static BluetoothAdapter bt(Context ctx) {
        try {
            BluetoothManager bm = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            if (bm != null) return bm.getAdapter();
        } catch (Throwable ignored) {
        }
        try {
            return BluetoothAdapter.getDefaultAdapter();
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object callNoArg(Object target, String name) {
        if (target == null) return null;
        try {
            Method m = target.getClass().getMethod(name);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

}
