package com.vos.iosbar;

import android.app.AlarmManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.app.AppOpsManager;
import android.app.NotificationManager;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.telephony.ServiceState;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;
import android.util.Log;
import android.view.View;

import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Collects clock, dual-SIM signal, real Wi-Fi level, battery and power-save state. */
public final class StatusCollector {
    private static final String TAG = "iOSBar";
    private static final String ACTION_DDS = "android.telephony.action.DEFAULT_DATA_SUBSCRIPTION_CHANGED";

    private final Context c;
    private final StatusState st;
    private final Runnable onChange;
    private final java.util.List<Runnable> listeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();
    private BroadcastReceiver receiver;
    private ConnectivityManager.NetworkCallback netCb;
    private SubscriptionManager sm;
    private SubscriptionManager.OnSubscriptionsChangedListener subL;
    private AppOpsManager appOps;
    private AppOpsManager.OnOpActiveChangedListener opListener;
    private final java.util.HashMap<String, Long> activeLocation = new java.util.HashMap<>();
    private final List<Sim> sims = new ArrayList<>();
    private int dds = SubscriptionManager.INVALID_SUBSCRIPTION_ID;
    private boolean started;
    /** v4.25：本次蓝牙耳机连接期间最后一次合法电量 / 设备签名（断开或换设备清零）。 */
    private String lastBtSig = "";
    private int lastBtLevel = -1;

    // v4.35 热点探测（每次 readSystemIcons/refresh 更新，约 1s 一次；失败只记一次日志）
    private static final java.util.HashMap<String, java.lang.reflect.Method> HS_METHODS =
            new java.util.HashMap<>();
    private static final String[] HS_PROPS = {
            "persist.sys.hotspot.enabled", "sys.vivo.hotspot.state",
            "wifi.ap.enabled", "persist.vendor.softap.enabled",
            "vendor.softap.enabled", "softap.enabled",
            "persist.vendor.hotspot.enabled", "persist.sys.softap.enabled"
    };
    private boolean hsErrLogged;

    // v4.46 两行时间：功耗读取节流（refresh 1s 一次；电池广播高频到达时不重复 binder）+ 最近一次电压（mV）
    private static final long POWER_READ_GAP_MS = 900L;
    private long lastPowerReadAt;
    private boolean vpnSeenLogged;
    private int lastVoltageMv;

    public StatusCollector(Context c, StatusState st, Runnable onChange) {
        this.c = c.getApplicationContext();
        this.st = st;
        this.onChange = onChange;
    }

    /** 额外监听者（例如控制中心顶部 overlay 复用主状态栏的 collector/state 时用来 invalidate）。 */
    void addListener(Runnable r) {
        if (r != null && !listeners.contains(r)) listeners.add(r);
    }

    void removeListener(Runnable r) {
        if (r != null) listeners.remove(r);
    }

    public void start() {
        if (started) return;
        started = true;

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        f.addAction(Intent.ACTION_BATTERY_CHANGED);
        f.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        f.addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED);
        f.addAction(WifiManager.RSSI_CHANGED_ACTION);
        f.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        f.addAction(ACTION_DDS);
        f.addAction("android.intent.action.SUBSCRIPTION_INFO_CHANGED");
        f.addAction("android.telephony.action.SUBSCRIPTION_INFO_CHANGED");
        // 蓝牙连接/断开/电量变化：立刻重算 headsetBt / headsetBattery（不用等 1s 轮询）
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED");
        f.addAction("android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED");
        f.addAction("android.bluetooth.device.action.ACL_CONNECTED");
        f.addAction("android.bluetooth.device.action.ACL_DISCONNECTED");
        f.addAction("android.bluetooth.device.action.BATTERY_LEVEL_CHANGED");
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                try {
                    handle(intent);
                } catch (Throwable t) {
                    Log.w(TAG, "status receiver failed", t);
                }
            }
        };
        try {
            c.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
        } catch (Throwable t) {
            try { c.registerReceiver(receiver, f); } catch (Throwable ignored) {}
        }

        try {
            sm = c.getSystemService(SubscriptionManager.class);
            subL = new SubscriptionManager.OnSubscriptionsChangedListener() {
                @Override public void onSubscriptionsChanged() {
                    rebuildSims();
                }
            };
            if (sm != null) sm.addOnSubscriptionsChangedListener(c.getMainExecutor(), subL);
        } catch (Throwable t) {
            Log.w(TAG, "subscription listener failed", t);
        }
        dds = SubscriptionManager.getDefaultDataSubscriptionId();
        rebuildSims();

        try {
            appOps = c.getSystemService(AppOpsManager.class);
            if (appOps != null) {
                opListener = (op, uid, packageName, active) -> {
                    String key = op + ":" + uid + ":" + packageName;
                    synchronized (activeLocation) {
                        if (active) {
                            if (relevantLocation(packageName)) {
                                activeLocation.put(key, System.currentTimeMillis());
                                IslandGlass.always("loc on " + packageName + " " + op
                                        + " uid=" + uid);
                            }
                        } else {
                            if (activeLocation.remove(key) != null) {
                                IslandGlass.always("loc off " + packageName + " " + op);
                            }
                        }
                        st.locationActive = !activeLocation.isEmpty();
                    }
                    publish();
                };
                appOps.startWatchingActive(new String[]{
                        AppOpsManager.OPSTR_FINE_LOCATION,
                        AppOpsManager.OPSTR_COARSE_LOCATION
                }, c.getMainExecutor(), opListener);
            }
        } catch (Throwable t) {
            Log.w(TAG, "location watcher failed", t);
        }

        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            netCb = new ConnectivityManager.NetworkCallback() {
                @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities nc) {
                    applyCaps(nc);
                    publish();
                }
                @Override public void onLost(Network n) {
                    st.wifi = false;
                    publish();
                }
            };
            if (cm != null) {
                cm.registerDefaultNetworkCallback(netCb, new Handler(Looper.getMainLooper()));
            }
        } catch (Throwable t) {
            Log.w(TAG, "network callback failed", t);
        }

        refresh();
    }

    public void stop() {
        if (!started) return;
        started = false;
        st.hotspot = false;
        if (receiver != null) {
            try { c.unregisterReceiver(receiver); } catch (Throwable ignored) {}
            receiver = null;
        }
        if (sm != null && subL != null) {
            try { sm.removeOnSubscriptionsChangedListener(subL); } catch (Throwable ignored) {}
        }
        subL = null;
        if (appOps != null && opListener != null) {
            try { appOps.stopWatchingActive(opListener); } catch (Throwable ignored) {}
            opListener = null;
        }
        synchronized (activeLocation) {
            activeLocation.clear();
            st.locationActive = false;
        }
        for (Sim s : sims) unregister(s);
        sims.clear();
        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            if (cm != null && netCb != null) cm.unregisterNetworkCallback(netCb);
        } catch (Throwable ignored) {}
        netCb = null;
    }

    /** Re-read everything that can change without a broadcast (SIM off, RSSI, clock). */
    /** 只更新时间（显示秒时每 250ms 调一次，别把电池/网络全量重读）。 */
    public void tickTime() {
        updateTime();
        onChange.run();
    }

    public void refresh() {
        pruneLocation();
        updateTime();
        readBattery(null);
        readPowerSave();
        readAirplane();
        readNetwork();
        readSystemIcons();
        rebuildSims();
    }

    private void handle(Intent i) {
        if (i == null || i.getAction() == null) return;
        switch (i.getAction()) {
            case Intent.ACTION_BATTERY_CHANGED:
                readBattery(i);
                break;
            case Intent.ACTION_TIME_TICK:
            case Intent.ACTION_TIME_CHANGED:
            case Intent.ACTION_TIMEZONE_CHANGED:
                updateTime();
                break;
            case WifiManager.RSSI_CHANGED_ACTION:
                int rssi = i.getIntExtra(WifiManager.EXTRA_NEW_RSSI, Integer.MIN_VALUE);
                if (rssi > -127 && rssi < 0) {
                    st.wifiRssi = rssi;
                    st.wifiLevel = arcsFor(rssi);
                }
                break;
            case PowerManager.ACTION_POWER_SAVE_MODE_CHANGED:
                readPowerSave();
                break;
            case Intent.ACTION_AIRPLANE_MODE_CHANGED:
                readAirplane();
                break;
        case ACTION_DDS:
            dds = SubscriptionManager.getDefaultDataSubscriptionId();
            syncSims();
            break;
        case "android.intent.action.SUBSCRIPTION_INFO_CHANGED":
        case "android.telephony.action.SUBSCRIPTION_INFO_CHANGED":
            rebuildSims();
            onChange.run();
            break;
            case ConnectivityManager.CONNECTIVITY_ACTION:
                readNetwork();
                break;
            case BluetoothAdapter.ACTION_STATE_CHANGED:
            case BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED:
            case "android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED":
            case "android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED":
            case "android.bluetooth.device.action.ACL_CONNECTED":
            case "android.bluetooth.device.action.ACL_DISCONNECTED":
            case "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED":
                readSystemIcons();
                break;
            default:
                break;
        }
        publish();
    }

    private void publish() {
        onChange.run();
        for (Runnable r : listeners) {
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
    }

    private void updateTime() {
        Calendar cal = Calendar.getInstance();
        boolean h24 = android.text.format.DateFormat.is24HourFormat(c);
        int h = cal.get(Calendar.HOUR_OF_DAY);
        int m = cal.get(Calendar.MINUTE);
        if (!h24) {
            h = h % 12;
            if (h == 0) h = 12;
        }
        boolean sec = Conf.flag("clock_seconds", false);
        int s2 = cal.get(Calendar.SECOND);
        st.time = sec
                ? String.format(Locale.US, h24 ? "%02d:%02d:%02d" : "%d:%02d:%02d", h, m, s2)
                : String.format(Locale.US, h24 ? "%02d:%02d" : "%d:%02d", h, m);
        st.date = String.format(Locale.CHINA, "%d月%d日", cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH));
    }

    private void readSystemIcons() {
        boolean wired = false;
        boolean btAudioOut = false;
        List<String> btOuts = new ArrayList<>();
        Set<String> btOutAddrs = new HashSet<>();
        Set<String> btOutNames = new HashSet<>();
        try {
            AudioManager am = c.getSystemService(AudioManager.class);
            if (am != null) {
                st.ringer = am.getRingerMode();
                for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                    int t = d.getType();
                    if (isWiredHeadsetType(t)) {
                        wired = true;
                    } else if (isBtAudioOutputType(t)) {
                        btAudioOut = true;
                        String addr = "";
                        String pname = "";
                        try {
                            addr = d.getAddress();
                        } catch (Throwable ignored) {
                        }
                        try {
                            CharSequence pn = d.getProductName();
                            pname = pn == null ? "" : pn.toString();
                        } catch (Throwable ignored) {
                        }
                        if (addr == null) addr = "";
                        if (pname == null) pname = "";
                        btOuts.add("t=" + t + ",addr=" + addr + ",name=" + pname);
                        if (!addr.isEmpty()) btOutAddrs.add(addr);
                        if (!pname.isEmpty()) btOutNames.add(pname.toLowerCase(Locale.US).trim());
                    }
                }
            }
        } catch (Throwable t) {
            btOuts.add("err=" + shortEx(t));
        }
        // 蓝牙音频单独算：st.headsetBt 只认蓝牙音频设备；电量走多来源（profiles/GATT/AudioManager
        // 地址→getRemoteDevice→bonded→原生图标视图→本次连接最后合法值），每次刷新重算。
        readBluetoothAudio(wired, btAudioOut, btOuts, btOutAddrs, btOutNames);
        st.headphones = wired || st.headsetBt;
        try {
            AlarmManager am = c.getSystemService(AlarmManager.class);
            st.alarm = am != null && am.getNextAlarmClock() != null;
        } catch (Throwable ignored) {
        }
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            st.dnd = nm != null && nm.getCurrentInterruptionFilter()
                    != NotificationManager.INTERRUPTION_FILTER_ALL;
        } catch (Throwable ignored) {
        }
        try {
            st.rotationLocked = Settings.System.getInt(c.getContentResolver(),
                    Settings.System.ACCELEROMETER_ROTATION, 1) == 0;
        } catch (Throwable ignored) {
        }
        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            boolean vpn = false;
            if (cm != null) {
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                    if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                        vpn = true;
                        break;
                    }
                }
            }
            // v4.48：部分 VPN/Android 17 场景 getAllNetworks 看不到 TRANSPORT_VPN；补 activeNetwork + 网卡兜底
            if (!vpn && cm != null) {
                try {
                    android.net.Network an = cm.getActiveNetwork();
                    NetworkCapabilities anc = an == null ? null : cm.getNetworkCapabilities(an);
                    if (anc != null && anc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) vpn = true;
                } catch (Throwable ignored) {
                }
            }
            if (!vpn) {
                try {
                    java.util.Enumeration<java.net.NetworkInterface> en = java.net.NetworkInterface.getNetworkInterfaces();
                    while (en != null && en.hasMoreElements()) {
                        java.net.NetworkInterface ni = en.nextElement();
                        if (ni == null || !ni.isUp()) continue;
                        String n = ni.getName() == null ? "" : ni.getName().toLowerCase(Locale.US);
                        if (n.startsWith("tun") || n.startsWith("ppp") || n.startsWith("wg")
                                || n.startsWith("ipsec") || n.contains("vpn")) {
                            vpn = true;
                            break;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (vpn && !vpnSeenLogged) {
                vpnSeenLogged = true;
                try { if (Conf.flag("island_glass_debug", false)) IslandGlass.always("sbicons vpn detected"); } catch (Throwable ignored) {}
            }
            st.vpn = vpn;
        } catch (Throwable ignored) {
        }
        try {
            st.hotspot = readHotspot();
        } catch (Throwable t) {
            st.hotspot = false;
            noteHotspotErr("read", t);
        }
    }

    // ------------------------------------------------------------------ v4.35 hotspot probe

    private void noteHotspotErr(String src, Throwable t) {
        if (hsErrLogged) return;
        hsErrLogged = true;
        try {
            String msg = "hotspot probe err " + src + " " + shortEx(t);
            Log.i(TAG, msg);
            IslandGlass.always(msg);
        } catch (Throwable ignored) {
        }
    }

    private java.lang.reflect.Method hsMethod(Class<?> cls, String name, Class<?>... args) {
        StringBuilder kb = new StringBuilder(cls.getName()).append('#').append(name).append('(');
        if (args != null) for (Class<?> a : args) kb.append(a == null ? "?" : a.getName()).append(',');
        kb.append(')');
        String key = kb.toString();
        synchronized (HS_METHODS) {
            if (HS_METHODS.containsKey(key)) return HS_METHODS.get(key);
            java.lang.reflect.Method m = null;
            try {
                m = cls.getDeclaredMethod(name, args);
                m.setAccessible(true);
            } catch (Throwable t) {
                m = null;
                noteHotspotErr("method " + key, t);
            }
            HS_METHODS.put(key, m);
            return m;
        }
    }

    private static boolean propTrue(String v) {
        if (v == null) return false;
        String s = v.trim().toLowerCase(Locale.US);
        return "1".equals(s) || "true".equals(s) || "on".equals(s)
                || "enabled".equals(s) || "yes".equals(s);
    }

    /** 多级 fallback：SystemProperties → WifiManager 隐藏 API → ConnectivityManager tether → Settings.Global → AP 网卡。 */
    private boolean readHotspot() {
        try {
            if (hotspotPropOn()) return true;
        } catch (Throwable t) {
            noteHotspotErr("prop", t);
        }
        try {
            if (hotspotWifiApOn()) return true;
        } catch (Throwable t) {
            noteHotspotErr("wifiAp", t);
        }
        try {
            if (hotspotTethered()) return true;
        } catch (Throwable t) {
            noteHotspotErr("tether", t);
        }
        try {
            if (hotspotSettingsOn()) return true;
        } catch (Throwable t) {
            noteHotspotErr("settings", t);
        }
        try {
            if (hotspotSoftApIface()) return true;
        } catch (Throwable t) {
            noteHotspotErr("iface", t);
        }
        return false;
    }

    private boolean hotspotPropOn() {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            java.lang.reflect.Method m = hsMethod(sp, "get", String.class);
            boolean oneArg = m != null;
            if (m == null) m = hsMethod(sp, "get", String.class, String.class);
            if (m == null) return false;
            for (String k : HS_PROPS) {
                try {
                    Object v = oneArg ? m.invoke(null, k) : m.invoke(null, k, "");
                    if (v instanceof String && propTrue((String) v)) return true;
                } catch (Throwable t) {
                    noteHotspotErr("prop " + k, t);
                }
            }
        } catch (Throwable t) {
            noteHotspotErr("SystemProperties", t);
        }
        return false;
    }

    private boolean hotspotWifiApOn() {
        WifiManager wm = null;
        try {
            wm = c.getSystemService(WifiManager.class);
        } catch (Throwable t) {
            noteHotspotErr("WifiManager", t);
        }
        if (wm == null) return false;
        java.lang.reflect.Method m = hsMethod(WifiManager.class, "isWifiApEnabled");
        if (m != null) {
            try {
                Object v = m.invoke(wm);
                if (Boolean.TRUE.equals(v)) return true;
            } catch (Throwable t) {
                noteHotspotErr("isWifiApEnabled", t);
            }
        }
        m = hsMethod(WifiManager.class, "getWifiApState");
        if (m != null) {
            try {
                Object v = m.invoke(wm);
                // WIFI_AP_STATE_ENABLED = 13
                if (v instanceof Integer && ((Integer) v) == 13) return true;
            } catch (Throwable t) {
                noteHotspotErr("getWifiApState", t);
            }
        }
        return false;
    }

    private boolean hotspotTethered() {
        ConnectivityManager cm = null;
        try {
            cm = c.getSystemService(ConnectivityManager.class);
        } catch (Throwable t) {
            noteHotspotErr("ConnectivityManager", t);
        }
        if (cm == null) return false;
        java.lang.reflect.Method m = hsMethod(ConnectivityManager.class, "getTetheredIfaces");
        if (m != null) {
            try {
                if (hsTetherResult(m.invoke(cm))) return true;
            } catch (Throwable t) {
                noteHotspotErr("getTetheredIfaces", t);
            }
        }
        m = hsMethod(ConnectivityManager.class, "getTetheredIfacePairs");
        if (m != null) {
            try {
                if (hsTetherResult(m.invoke(cm))) return true;
            } catch (Throwable t) {
                noteHotspotErr("getTetheredIfacePairs", t);
            }
        }
        return false;
    }

    /** 只认 WiFi 热点形态的 tether 接口（ap/softap/swlan/wlan）；USB、蓝牙 tether 不算热点。 */
    private static boolean hsTetherResult(Object r) {
        if (r == null) return false;
        if (r instanceof String) return wifiLikeIface((String) r);
        if (r instanceof String[]) {
            for (String s : (String[]) r) {
                if (wifiLikeIface(s)) return true;
            }
            return false;
        }
        if (r instanceof Iterable<?>) {
            for (Object o : (Iterable<?>) r) {
                if (hsTetherItem(o)) return true;
            }
            return false;
        }
        if (r instanceof Object[]) {
            for (Object o : (Object[]) r) {
                if (hsTetherItem(o)) return true;
            }
            return false;
        }
        return hsTetherItem(r);
    }

    private static boolean hsTetherItem(Object o) {
        if (o == null) return false;
        if (o instanceof String) return wifiLikeIface((String) o);
        // android.util.Pair：先取 first/second，失败再退回 toString
        try {
            java.lang.reflect.Field f1 = null, f2 = null;
            try {
                f1 = o.getClass().getField("first");
            } catch (Throwable ignored) {
                try { f1 = o.getClass().getDeclaredField("first"); f1.setAccessible(true); } catch (Throwable ignored2) {}
            }
            try {
                f2 = o.getClass().getField("second");
            } catch (Throwable ignored) {
                try { f2 = o.getClass().getDeclaredField("second"); f2.setAccessible(true); } catch (Throwable ignored2) {}
            }
            if (f1 != null) {
                try {
                    Object a = f1.get(o);
                    if (a != null && wifiLikeIface(String.valueOf(a))) return true;
                } catch (Throwable ignored) {}
            }
            if (f2 != null) {
                try {
                    Object b = f2.get(o);
                    if (b != null && wifiLikeIface(String.valueOf(b))) return true;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {
        }
        return wifiLikeIface(String.valueOf(o));
    }

    private static boolean wifiLikeIface(String s) {
        if (s == null) return false;
        String t = s.trim().toLowerCase(Locale.US);
        if (t.isEmpty()) return false;
        // Pair.toString() 形如 "(wlan0, ...)"：按非字母数字拆分逐段判断
        for (String part : t.split("[^a-z0-9]+")) {
            if (part.isEmpty()) continue;
            if (part.startsWith("ap") || part.contains("softap")
                    || part.contains("swlan") || part.contains("wlan")) return true;
        }
        return false;
    }

    private boolean hotspotSettingsOn() {
        try {
            if (Settings.Global.getInt(c.getContentResolver(), "wifi_ap_state", -1) == 13) return true;
        } catch (Throwable t) {
            noteHotspotErr("global wifi_ap_state", t);
        }
        try {
            if (Settings.Global.getInt(c.getContentResolver(), "hotspot_on", -1) == 1) return true;
        } catch (Throwable t) {
            noteHotspotErr("global hotspot_on", t);
        }
        return false;
    }

    private boolean hotspotSoftApIface() {
        Enumeration<NetworkInterface> en;
        try {
            en = NetworkInterface.getNetworkInterfaces();
        } catch (Throwable t) {
            noteHotspotErr("iface", t);
            return false;
        }
        while (en != null && en.hasMoreElements()) {
            NetworkInterface ni = en.nextElement();
            if (ni == null) continue;
            try {
                if (ni.isLoopback() || !ni.isUp()) continue;
            } catch (Throwable ignored) {
                continue;
            }
            String n = ni.getName();
            if (n == null) continue;
            String l = n.toLowerCase(Locale.US);
            // 仅 ap*/softap*（热点专用接口）；不把普通 wlan0/swlan0 客户端/双 Wi-Fi 当热点（避免默认误显）。
            if (l.startsWith("ap") || l.startsWith("softap") || l.contains("softap")) return true;
        }
        return false;
    }

    private void readBattery(Intent i) {
        try {
            if (i == null) {
                i = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            }
            if (i != null) {
                int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
                boolean plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
                if (level >= 0 && scale > 0) {
                    st.battery = clamp(Math.round(level * 100f / scale), 0, 100);
                }
                st.charging = plugged && (status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL);
                boolean fast;
                try { fast = com.joelau.notifyisland.charging.FastChargeState.fast; } catch (Throwable t) { fast = false; }
                st.fastCharge = st.charging && fast;
                // v4.46 电池温度：EXTRA_TEMPERATURE 单位 0.1°C；缺失/离谱 → -999f 哨兵
                int tempTenths = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                if (tempTenths != Integer.MIN_VALUE && tempTenths > -300 && tempTenths < 1500) {
                    st.batteryTemp = tempTenths / 10f;
                } else {
                    st.batteryTemp = -999f;
                }
                // 电池电压（mV），供功耗计算；缺失时留待 BatteryManager 属性兜底
                int volt = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
                if (volt > 0) lastVoltageMv = volt;
            } else {
                st.batteryTemp = -999f;
            }
            readBatteryPower();
        } catch (Throwable t) {
            Log.w(TAG, "battery read failed", t);
            st.batteryTemp = -999f;
            st.batteryPower = -1f;
        }
    }

    /**
     * v4.46 实时功耗（W）：BatteryManager.CURRENT_NOW（µA，失败/为 0 时试 CURRENT_AVERAGE）
     * × 电池电压（mV，优先最近 battery intent 的 EXTRA_VOLTAGE，其次反射取
     * BatteryManager.BATTERY_PROPERTY_VOLTAGE（公开 SDK 无此常量，只有厂商/隐藏字段存在时才生效））；
     * W = abs(currentµA)/1e6 * voltageMv/1000，clamp 0..200；拿不到 → -1f。约 1s 一次，避免高频 binder。
     */
    private void readBatteryPower() {
        long now = SystemClock.uptimeMillis();
        if (lastPowerReadAt > 0L && now - lastPowerReadAt < POWER_READ_GAP_MS) return;
        lastPowerReadAt = now;
        try {
            BatteryManager bm = c.getSystemService(BatteryManager.class);
            if (bm == null) {
                st.batteryPower = -1f;
                return;
            }
            int cur = Integer.MIN_VALUE;
            try {
                cur = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            } catch (Throwable ignored) {
            }
            int avg = Integer.MIN_VALUE;
            if (cur == Integer.MIN_VALUE || cur == 0) {
                try {
                    avg = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE);
                } catch (Throwable ignored) {
                }
                if (avg != Integer.MIN_VALUE) cur = avg;
            }
            if (cur == Integer.MIN_VALUE || (cur == 0 && avg == Integer.MIN_VALUE)) {
                st.batteryPower = -1f;
                return;
            }
            int volt = lastVoltageMv;
            if (volt <= 0) volt = batteryVoltageProperty(bm);
            if (volt <= 0) {
                st.batteryPower = -1f;
                return;
            }
            double watts = (Math.abs((double) cur) / 1000000.0) * ((double) volt / 1000.0);
            if (Double.isNaN(watts) || Double.isInfinite(watts)) {
                st.batteryPower = -1f;
                return;
            }
            float w = (float) watts;
            if (w < 0f) w = 0f;
            if (w > 200f) w = 200f;
            st.batteryPower = w;
        } catch (Throwable t) {
            st.batteryPower = -1f;
        }
    }

    /** 反射读取 BATTERY_PROPERTY_VOLTAGE（公开 SDK 无此常量；无该字段/取不到返回 -1）。 */
    private static int batteryVoltageProperty(BatteryManager bm) {
        try {
            java.lang.reflect.Field f = BatteryManager.class.getField("BATTERY_PROPERTY_VOLTAGE");
            int prop = f.getInt(null);
            int v = bm.getIntProperty(prop);
            return v > 0 ? v : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private void readPowerSave() {
        try {
            PowerManager pm = c.getSystemService(PowerManager.class);
            st.powerSave = pm != null && pm.isPowerSaveMode();
        } catch (Throwable ignored) {
        }
    }

    private void readAirplane() {
        try {
            st.airplane = Settings.Global.getInt(c.getContentResolver(),
                    Settings.Global.AIRPLANE_MODE_ON, 0) == 1;
        } catch (Throwable ignored) {
        }
    }

    private void readNetwork() {
        try {
            ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
            Network n = cm == null ? null : cm.getActiveNetwork();
            applyCaps(n == null ? null : cm.getNetworkCapabilities(n));
        } catch (Throwable t) {
            st.wifi = false;
        }
    }

    private void applyCaps(NetworkCapabilities nc) {
        if (nc == null) {
            st.wifi = false;
            return;
        }
        boolean wifi = nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        st.wifi = wifi;
        if (!wifi) return;
        try {
            if (nc.getTransportInfo() instanceof WifiInfo) {
                int rssi = ((WifiInfo) nc.getTransportInfo()).getRssi();
                if (rssi > -127 && rssi < 0) {
                    st.wifiRssi = rssi;
                    st.wifiLevel = arcsFor(rssi);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static final long BT_DIAG_GAP_MS = 30000L;
    private static long lastBtDiagAt;
    private static String lastBtDiagKey = "";
    private static final String[] BT_LEVEL_FIELDS = {
            "mBatteryLevel", "mBatteryLevelCache", "mBatteryLevels", "batteryLevel",
            "mBatteryPercent", "mHeadsetBattery", "mBattery"
    };
    private static final String[] BT_AUDIO_KEYWORDS = {
            "headphone", "headset", "earphone", "earbud", "tws", "buds", "airpod",
            "beats", "speaker", "soundbar", "audio", "music", "耳机", "音箱", "音响"
    };

    private static String shortEx(Throwable t) {
        if (t == null) return "null";
        String m = t.getMessage();
        if (m == null) m = "";
        if (m.length() > 140) m = m.substring(0, 140);
        return t.getClass().getSimpleName() + (m.isEmpty() ? "" : "(" + m + ")");
    }

    /**
     * 读蓝牙设备电量原始值：先 getBatteryLevel()（public / declared 两种反射），再试隐藏字段
     * mBatteryLevel / mBatteryLevelCache / mBatteryPercent 等；任何一步拿到 0..100 就返回，否则 -1。
     * log 非空时把每次尝试的原始值/异常记下来（诊断用）。
     */
    private static int btLevelRaw(BluetoothDevice d, StringBuilder log) {
        if (d == null) return -1;
        try {
            java.lang.reflect.Method m = d.getClass().getMethod("getBatteryLevel");
            Object v = m.invoke(d);
            if (log != null) log.append("m=").append(v);
            if (v instanceof Integer && validLevel((Integer) v) >= 0) return (Integer) v;
        } catch (Throwable t) {
            if (log != null) log.append("m!=").append(t.getClass().getSimpleName());
        }
        try {
            Class<?> c = d.getClass();
            java.lang.reflect.Method m = null;
            while (c != null && m == null) {
                try {
                    m = c.getDeclaredMethod("getBatteryLevel");
                } catch (Throwable ignored) {
                    c = c.getSuperclass();
                }
            }
            if (m != null) {
                m.setAccessible(true);
                Object v = m.invoke(d);
                if (log != null) log.append("dm=").append(v);
                if (v instanceof Integer && validLevel((Integer) v) >= 0) return (Integer) v;
            }
        } catch (Throwable t) {
            if (log != null) log.append("dm!=").append(t.getClass().getSimpleName());
        }
        for (String fn : BT_LEVEL_FIELDS) {
            try {
                java.lang.reflect.Field f = fieldOf(d, fn);
                if (f == null) continue;
                f.setAccessible(true);
                Object v = f.get(d);
                if (log != null) log.append(fn).append("=").append(v);
                if (v instanceof Integer && validLevel((Integer) v) >= 0) return (Integer) v;
            } catch (Throwable t) {
                if (log != null) log.append(fn).append("!=").append(t.getClass().getSimpleName());
            }
        }
        return -1;
    }

    private static int btLevel(BluetoothDevice d) {
        return validLevel(btLevelRaw(d, null));
    }

    private static java.lang.reflect.Field fieldOf(Object target, String name) {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                return c.getDeclaredField(name);
            } catch (Throwable ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static String safeName(BluetoothDevice d) {
        try {
            String n = d.getName();
            return n == null ? "?" : n;
        } catch (Throwable t) {
            return "!";
        }
    }

    private static String safeAddr(BluetoothDevice d) {
        try {
            String a = d.getAddress();
            return a == null ? "?" : a;
        } catch (Throwable t) {
            return "!";
        }
    }

    private static int safeDevClass(BluetoothDevice d) {
        try {
            BluetoothClass bc = d.getBluetoothClass();
            return bc == null ? -1 : bc.getDeviceClass();
        } catch (Throwable t) {
            return -2;
        }
    }

    private static int safeMajor(BluetoothDevice d) {
        try {
            BluetoothClass bc = d.getBluetoothClass();
            return bc == null ? -1 : bc.getMajorDeviceClass();
        } catch (Throwable t) {
            return -2;
        }
    }

    private static int safeType(BluetoothDevice d) {
        try {
            return d.getType();
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String devShort(BluetoothDevice d) {
        if (d == null) return "null";
        return safeName(d) + "@" + safeAddr(d);
    }

    /** 单设备诊断串：name@addr class/major type level[反射尝试明细]。 */
    private static String devDiag(BluetoothDevice d) {
        if (d == null) return "null";
        StringBuilder sb = new StringBuilder();
        sb.append(devShort(d));
        int dc = safeDevClass(d), maj = safeMajor(d);
        sb.append(" cls=").append(dc < 0 ? (dc == -1 ? "null" : "err") : Integer.toHexString(dc))
                .append("/maj=").append(maj < 0 ? (maj == -1 ? "null" : "err") : Integer.toHexString(maj));
        sb.append(" type=").append(safeType(d));
        StringBuilder t = new StringBuilder();
        int raw = btLevelRaw(d, t);
        sb.append(" lvl=").append(raw).append("[").append(t).append("]");
        return sb.toString();
    }

    private static boolean containsAudioKeyword(String lowerName) {
        if (lowerName == null || lowerName.isEmpty()) return false;
        for (String k : BT_AUDIO_KEYWORDS) {
            if (lowerName.contains(k)) return true;
        }
        return false;
    }

    /**
     * GATT/bonded 设备归类：2=确属音频（地址/名字与音频 profile/音频输出一致或模糊匹配，
     * 或 major=AUDIO_VIDEO、名字含音频关键词）；1=未知（class null/0/UNCATEGORIZED，可作
     * 「唯一带电量 GATT 设备」兜底）；0=明确非音频（WEARABLE/PHONE/COMPUTER/IMAGING 等）。
     */
    private static int audioScore(BluetoothDevice d, Set<String> audioAddrs, Set<String> audioNames) {
        if (d == null) return 0;
        String addr = safeAddr(d);
        if (!addr.isEmpty() && !"?".equals(addr) && !"!".equals(addr)
                && audioAddrs.contains(addr)) return 2;
        String name = safeName(d);
        String lname = name == null ? "" : name.toLowerCase(Locale.US).trim();
        if (!lname.isEmpty() && audioNames.contains(lname)) return 2;
        // 名字模糊匹配：GATT/bonded 名可能是 "MINISO-K66 Pro" 而音频输出名带后缀/前缀（或反之）
        if (lname.length() >= 3 && audioNames != null) {
            for (String an : audioNames) {
                if (an == null || an.length() < 3) continue;
                if (an.contains(lname) || lname.contains(an)) return 2;
            }
        }
        int maj = safeMajor(d);
        if (maj == BluetoothClass.Device.Major.AUDIO_VIDEO) return 2;
        if (containsAudioKeyword(lname)) return 2;
        if (maj == BluetoothClass.Device.Major.COMPUTER
                || maj == BluetoothClass.Device.Major.PHONE
                || maj == BluetoothClass.Device.Major.NETWORKING
                || maj == BluetoothClass.Device.Major.PERIPHERAL
                || maj == BluetoothClass.Device.Major.IMAGING
                || maj == BluetoothClass.Device.Major.WEARABLE
                || maj == BluetoothClass.Device.Major.TOY
                || maj == BluetoothClass.Device.Major.HEALTH) return 0;
        return 1;
    }

    private static boolean isWiredHeadsetType(int t) {
        return t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                || t == AudioDeviceInfo.TYPE_USB_HEADSET;
    }

    /** 当前输出里的蓝牙音频设备（A2DP/SCO/LE Audio；BLE 音箱也算蓝牙音频）。 */
    private static boolean isBtAudioOutputType(int t) {
        return t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                || t == AudioDeviceInfo.TYPE_BLE_HEADSET
                || t == AudioDeviceInfo.TYPE_BLE_SPEAKER;
    }

    /** 非法电量（<0 或 >100）一律按未知 -1。 */
    private static int validLevel(int l) {
        return (l >= 0 && l <= 100) ? l : -1;
    }

    /** 读已连接 profile；异常类/消息写进 err（v4.25 诊断：不再吞掉）。 */
    private static List<BluetoothDevice> connected2(BluetoothManager bm, int profile, String tag,
                                                    StringBuilder err) {
        try {
            List<BluetoothDevice> l = bm.getConnectedDevices(profile);
            return l == null ? new ArrayList<>() : l;
        } catch (Throwable t) {
            if (err != null) err.append(tag).append("Err=").append(shortEx(t)).append(";");
            return new ArrayList<>();
        }
    }

    private static void collectAddrs(Set<String> out, List<BluetoothDevice> devs) {
        if (devs == null || out == null) return;
        for (BluetoothDevice d : devs) {
            if (d == null) continue;
            try {
                String a = d.getAddress();
                if (a != null && !a.isEmpty()) out.add(a);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void collectAddrs(Set<String> out, Set<String> in) {
        if (out == null || in == null) return;
        for (String a : in) if (a != null && !a.isEmpty()) out.add(a);
    }

    private static void collectNames(Set<String> out, List<BluetoothDevice> devs) {
        if (devs == null || out == null) return;
        for (BluetoothDevice d : devs) {
            if (d == null) continue;
            try {
                String n = d.getName();
                if (n != null && !n.trim().isEmpty()) out.add(n.toLowerCase(Locale.US).trim());
            } catch (Throwable ignored) {
            }
        }
    }

    /** 在候选设备里找第一个有合法电量的（按列表顺序），并回填 level[0]。 */
    private static BluetoothDevice bestLevelDevice(List<BluetoothDevice> devs, int[] outLevel) {
        if (devs == null) return null;
        for (BluetoothDevice d : devs) {
            if (d == null) continue;
            int l = btLevel(d);
            if (l >= 0) {
                if (outLevel != null) outLevel[0] = l;
                return d;
            }
        }
        return null;
    }

    private static void appendDevs(StringBuilder sb, String tag, List<BluetoothDevice> devs) {
        sb.append(" | ").append(tag).append("(").append(devs == null ? 0 : devs.size()).append(")=");
        if (devs == null || devs.isEmpty()) {
            sb.append("[]");
            return;
        }
        sb.append("[");
        for (int i = 0; i < devs.size(); i++) {
            if (i > 0) sb.append("; ");
            sb.append(devDiag(devs.get(i)));
        }
        sb.append("]");
    }

    private static String namesKey(List<BluetoothDevice> devs) {
        if (devs == null || devs.isEmpty()) return "-";
        StringBuilder sb = new StringBuilder();
        for (BluetoothDevice d : devs) {
            if (d == null) continue;
            sb.append(safeName(d)).append('@').append(safeAddr(d)).append(',');
        }
        return sb.toString();
    }

    /** 本次连接/设备身份的稳定签名（地址+名字+音频输出列表排序），用于缓存与换设备清空。 */
    private static String btSignature(Set<String> addrs, Set<String> names, List<String> outs) {
        java.util.TreeSet<String> t = new java.util.TreeSet<>();
        if (addrs != null) for (String a : addrs) if (a != null && !a.isEmpty()) t.add("A:" + a);
        if (names != null) for (String n : names) if (n != null && !n.isEmpty()) t.add("N:" + n);
        if (outs != null) for (String o : outs) if (o != null) t.add("O:" + o);
        return t.toString();
    }

    /** v4.25 蓝牙诊断数据（每次 refresh 填好；只有该打日志时才组装 diag2/settings）。 */
    private static final class BtDiag {
        boolean wired, btAudioOut, headsetBt, adapterNull, btOn;
        int level, cachedLevel, nativeLevel = -1;
        String picked = "-", note = "", err = "", xtra = "", bondedErr = "";
        StringBuilder perr = new StringBuilder();
        String nativeSrc = "", sig = "";
        List<BluetoothDevice> a2dp, sco, leAudio, hearing, gatt, bonded;
        List<String> btOuts, remoteDiags;
        Set<String> btOutAddrs;
    }

    private String permStr(String p) {
        try {
            return c.checkSelfPermission(p)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED ? "granted" : "denied";
        } catch (Throwable t) {
            return "err:" + shortEx(t);
        }
    }

    /**
     * 扫 Settings Global/Secure/System 里 key 含 bluetooth/headset/battery/bt/charge/a2dp 的项（只读诊断）。
     */
    private List<String> scanSettingsDiag() {
        List<String> out = new ArrayList<>();
        try {
            android.net.Uri[] uris = {
                    Settings.Global.CONTENT_URI, Settings.Secure.CONTENT_URI,
                    Settings.System.CONTENT_URI
            };
            String[] names = {"global", "secure", "system"};
            for (int i = 0; i < uris.length; i++) {
                StringBuilder sb = new StringBuilder("bt diag2 settings[").append(names[i]).append("] ");
                int n = 0;
                try (android.database.Cursor cu = c.getContentResolver()
                        .query(uris[i], null, null, null, null)) {
                    if (cu != null) {
                        int ki = cu.getColumnIndex("name");
                        int vi = cu.getColumnIndex("value");
                        while (cu.moveToNext() && n < 24) {
                            String k = ki >= 0 ? cu.getString(ki) : null;
                            if (k == null) continue;
                            String kl = k.toLowerCase(Locale.US);
                            if (!(kl.contains("bluetooth") || kl.contains("headset")
                                    || kl.contains("earphone") || kl.contains("battery")
                                    || kl.contains("charge") || kl.contains("bt_")
                                    || kl.contains("a2dp") || kl.startsWith("bt"))) continue;
                            String v = vi >= 0 ? cu.getString(vi) : "";
                            if (v == null) v = "";
                            if (v.length() > 60) v = v.substring(0, 60) + "…";
                            if (sb.length() > 820) {
                                out.add(sb.toString());
                                sb = new StringBuilder("bt diag2 settings[").append(names[i]).append("] + ");
                            }
                            sb.append(k).append('=').append(v.replace('\n', ' ')).append("; ");
                            n++;
                        }
                    }
                } catch (Throwable t) {
                    sb.append("err=").append(shortEx(t));
                }
                if (sb.length() > 0 && (n > 0 || sb.toString().contains("err="))) out.add(sb.toString());
            }
        } catch (Throwable t) {
            out.add("bt diag2 settings err=" + shortEx(t));
        }
        return out;
    }

    /**
     * v4.25 诊断日志：一行摘要 `bt diag ...` + 多行 `bt diag2 ...`（权限/异常/音频输出/remote/bonded/
     * native/cache/settings）；状态变化或 30s 节流。原生视图 dump 由 BtNativeProbe 输出 `btview ...`。
     */
    private void btDiag(BtDiag g) {
        if (!Conf.flag("island_glass_debug", false)) return;
        long now = SystemClock.uptimeMillis();
        String icon;
        if (g.headsetBt) {
            if (g.level >= 0 && g.level <= 100) {
                int lv = Math.max(5, Math.min(100, g.level));
                int q = Math.max(5, Math.min(100, Math.round(lv / 5f) * 5));
                icon = String.format(Locale.US, "bt_%02d", q);
            } else {
                icon = "bt.png";
            }
        } else if (g.wired) {
            icon = "headphones.png";
        } else {
            icon = "none";
        }
        String key = g.headsetBt + "|" + g.level + "|" + g.picked + "|" + icon + "|" + g.note
                + "|" + g.wired + "|" + g.btAudioOut + "|" + g.btOn + "|" + g.err
                + "|" + g.perr.toString() + "|" + g.xtra + "|" + g.bondedErr + "|" + g.nativeLevel
                + "|" + g.cachedLevel + "|" + g.sig + "|" + g.btOuts
                + "|" + namesKey(g.a2dp) + namesKey(g.sco) + namesKey(g.leAudio)
                + namesKey(g.hearing) + namesKey(g.gatt) + namesKey(g.bonded);
        if (now - lastBtDiagAt < BT_DIAG_GAP_MS && key.equals(lastBtDiagKey)) return;
        lastBtDiagAt = now;
        lastBtDiagKey = key;

        // 摘要（保留 v4.24 的 bt diag 格式，便于对照）
        StringBuilder sb = new StringBuilder("bt diag ");
        sb.append("btOn=").append(g.btOn).append(" adapter=").append(g.adapterNull ? "null" : "ok");
        if (g.err != null && !g.err.isEmpty()) sb.append(" err=").append(g.err);
        sb.append(" wired=").append(g.wired).append(" audioOut=").append(g.btAudioOut)
                .append(" headsetBt=").append(g.headsetBt).append(" level=").append(g.level)
                .append(" icon=").append(icon).append(" picked=").append(g.picked);
        if (g.note != null && !g.note.isEmpty()) sb.append(" note=").append(g.note);
        appendDevs(sb, "a2dp", g.a2dp);
        appendDevs(sb, "sco", g.sco);
        appendDevs(sb, "le", g.leAudio);
        appendDevs(sb, "hear", g.hearing);
        appendDevs(sb, "gatt", g.gatt);
        IslandGlass.always(sb.toString());

        // diag2 1: 权限 & uid
        IslandGlass.always("bt diag2 perms uid=" + android.os.Process.myUid()
                + " btConnect=" + permStr("android.permission.BLUETOOTH_CONNECT")
                + " bt=" + permStr("android.permission.BLUETOOTH")
                + " btAdmin=" + permStr("android.permission.BLUETOOTH_ADMIN")
                + " btScan=" + permStr("android.permission.BLUETOOTH_SCAN"));
        // diag2 2: 异常
        IslandGlass.always("bt diag2 errs btOn=" + g.btOn + " adapter=" + (g.adapterNull ? "null" : "ok")
                + " err=" + trunc(g.err, 200) + " profileErr=" + trunc(g.perr.toString(), 700)
                + " xtra=" + trunc(g.xtra, 400) + " bondedErr=" + trunc(g.bondedErr, 200));
        // diag2 3: AudioManager 蓝牙音频输出
        IslandGlass.always("bt diag2 audioOuts(n)=" + g.btOuts
                + " addrs=" + g.btOutAddrs);
        // diag2 4: getRemoteDevice + bonded + native/cache
        StringBuilder rb = new StringBuilder("bt diag2 remote=");
        if (g.remoteDiags == null || g.remoteDiags.isEmpty()) rb.append("[]");
        else rb.append(g.remoteDiags);
        rb.append(" nativeLevel=").append(g.nativeLevel).append(" nativeSrc=").append(g.nativeSrc)
                .append(" cached=").append(g.cachedLevel)
                .append(" sig=").append(Integer.toHexString(g.sig == null ? 0 : g.sig.hashCode()));
        IslandGlass.always(rb.toString());
        StringBuilder bb = new StringBuilder("bt diag2 bonded(")
                .append(g.bonded == null ? 0 : g.bonded.size()).append(")=");
        if (g.bonded == null || g.bonded.isEmpty()) bb.append("[]");
        else {
            bb.append("[");
            for (int i = 0; i < g.bonded.size(); i++) {
                if (i > 0) bb.append("; ");
                bb.append(devDiag(g.bonded.get(i)));
            }
            bb.append("]");
        }
        IslandGlass.always(bb.toString());
        // diag2 5: settings 扫描
        try {
            for (String line : scanSettingsDiag()) IslandGlass.always(line);
        } catch (Throwable t) {
            IslandGlass.always("bt diag2 settings err=" + shortEx(t));
        }
    }

    private static String trunc(String s, int max) {
        if (s == null) return "";
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    /**
     * 重算 st.headsetBt / st.headsetBattery（v4.25 多来源，优先级从高到低）：
     * (a) A2DP→SCO→LE_AUDIO→助听器 profile 设备，再 GATT 音频类/唯一未知类；
     * (b) AudioManager 蓝牙音频输出地址 → ba.getRemoteDevice(addr) → btLevelRaw()；
     * (c) bonded 设备里像音频的（名字/class/模糊名字/地址；或唯一 bonded）→ btLevelRaw()；
     * (d) 原生状态栏/QS 状态行视图（BtNativeProbe：drawable level / 文本% / 字段&方法）；
     * (e) 本次连接期间最后一次合法电量（设备签名变化或断开即清空）；
     * 都拿不到才 -1（BarRenderer 画 bt.png，不伪造 100%）。音量为 0..100，每次 refresh 重算。
     */
    private void readBluetoothAudio(boolean wired, boolean btAudioOut,
                                    List<String> btOuts, Set<String> btOutAddrs,
                                    Set<String> btOutNames) {
        BtDiag g = new BtDiag();
        g.wired = wired;
        g.btAudioOut = btAudioOut;
        g.btOuts = btOuts != null ? btOuts : new ArrayList<>();
        g.btOutAddrs = btOutAddrs != null ? btOutAddrs : new HashSet<>();
        g.a2dp = new ArrayList<>();
        g.sco = new ArrayList<>();
        g.leAudio = new ArrayList<>();
        g.hearing = new ArrayList<>();
        g.gatt = new ArrayList<>();
        g.bonded = new ArrayList<>();
        g.remoteDiags = new ArrayList<>();
        boolean audio = btAudioOut;
        int level = -1;
        String picked = btAudioOut ? "audio-output(no-level)" : "-";
        String note = "";
        BluetoothManager bm = null;
        BluetoothAdapter ba = null;
        try {
            bm = c.getSystemService(BluetoothManager.class);
            ba = bm == null ? null : bm.getAdapter();
            g.adapterNull = ba == null;
            if (bm != null && ba != null) {
                try {
                    g.btOn = ba.isEnabled();
                } catch (Throwable t) {
                    g.xtra += "isEnabled!=" + shortEx(t) + ";";
                    try {
                        g.btOn = ba.getState() == BluetoothAdapter.STATE_ON;
                    } catch (Throwable t2) {
                        g.xtra += "getState!=" + shortEx(t2) + ";";
                    }
                }
                g.a2dp = connected2(bm, BluetoothProfile.A2DP, "a2dp", g.perr);
                g.sco = connected2(bm, BluetoothProfile.HEADSET, "sco", g.perr);
                g.leAudio = connected2(bm, BluetoothProfile.LE_AUDIO, "le", g.perr);
                g.hearing = connected2(bm, 21, "hear", g.perr);
                g.gatt = connected2(bm, BluetoothProfile.GATT, "gatt", g.perr);
                try {
                    java.util.Set<BluetoothDevice> bs = ba.getBondedDevices();
                    if (bs != null) g.bonded.addAll(bs);
                } catch (Throwable t) {
                    g.bondedErr = shortEx(t);
                }
                if (!g.btOn) g.xtra += "isEnabled=false;";
            } else {
                g.xtra += "nobt;";
            }
        } catch (Throwable t) {
            g.xtra += "btInit!=" + shortEx(t) + ";";
        }
        if (!g.a2dp.isEmpty() || !g.sco.isEmpty() || !g.leAudio.isEmpty() || !g.hearing.isEmpty()) {
            audio = true;
        }
        Set<String> audioAddrs = new HashSet<>();
        Set<String> audioNames = new HashSet<>();
        collectAddrs(audioAddrs, g.a2dp);
        collectAddrs(audioAddrs, g.sco);
        collectAddrs(audioAddrs, g.leAudio);
        collectAddrs(audioAddrs, g.hearing);
        collectAddrs(audioAddrs, g.btOutAddrs);
        collectNames(audioNames, g.a2dp);
        collectNames(audioNames, g.sco);
        collectNames(audioNames, g.leAudio);
        collectNames(audioNames, g.hearing);
        if (btOutNames != null) audioNames.addAll(btOutNames);
        g.sig = btSignature(audioAddrs, audioNames, g.btOuts);

        // (a1) 音频 profile 设备自己的电量（A2DP → SCO → LE_AUDIO → 助听器）
        int[] lv = new int[]{-1};
        BluetoothDevice bd;
        if (level < 0 && (bd = bestLevelDevice(g.a2dp, lv)) != null) {
            level = lv[0];
            picked = "a2dp:" + devShort(bd);
        }
        if (level < 0 && (bd = bestLevelDevice(g.sco, lv)) != null) {
            level = lv[0];
            picked = "sco:" + devShort(bd);
        }
        if (level < 0 && (bd = bestLevelDevice(g.leAudio, lv)) != null) {
            level = lv[0];
            picked = "le_audio:" + devShort(bd);
        }
        if (level < 0 && (bd = bestLevelDevice(g.hearing, lv)) != null) {
            level = lv[0];
            picked = "hearing:" + devShort(bd);
        }

        // (a2) GATT fallback（保留 v4.24 规则）
        if (level < 0 && !g.gatt.isEmpty()) {
            List<BluetoothDevice> unknownWithLevel = new ArrayList<>();
            int gattAudioCount = 0;
            for (BluetoothDevice d : g.gatt) {
                if (d == null) continue;
                int score = audioScore(d, audioAddrs, audioNames);
                if (score == 2) {
                    audio = true;
                    gattAudioCount++;
                    int l = btLevel(d);
                    if (l >= 0 && level < 0) {
                        level = l;
                        picked = "gatt-audio:" + devShort(d);
                    }
                } else if (score == 1) {
                    int l = btLevel(d);
                    if (l >= 0) unknownWithLevel.add(d);
                }
            }
            if (level < 0 && unknownWithLevel.size() == 1) {
                BluetoothDevice d = unknownWithLevel.get(0);
                int l = btLevel(d);
                if (l >= 0) {
                    level = l;
                    audio = true;
                    picked = "gatt-unknown-single:" + devShort(d);
                }
            } else if (level < 0 && unknownWithLevel.size() > 1) {
                BluetoothDevice classic = null;
                int classicCount = 0;
                for (BluetoothDevice d : unknownWithLevel) {
                    int ty = safeType(d);
                    if (ty == BluetoothDevice.DEVICE_TYPE_CLASSIC
                            || ty == BluetoothDevice.DEVICE_TYPE_DUAL) {
                        classic = d;
                        classicCount++;
                    }
                }
                if (classicCount == 1 && classic != null) {
                    int l = btLevel(classic);
                    if (l >= 0) {
                        level = l;
                        audio = true;
                        picked = "gatt-unknown-classic-single:" + devShort(classic);
                    }
                } else {
                    note = "gatt-unknown-ambiguous(" + unknownWithLevel.size() + ")";
                }
            }
            if (!audio && gattAudioCount > 0) audio = true;
        }

        // (b) AudioManager 蓝牙音频输出地址 → ba.getRemoteDevice(addr) → btLevelRaw()
        if (ba != null && !g.btOutAddrs.isEmpty()) {
            for (String addr : g.btOutAddrs) {
                if (addr == null || addr.isEmpty()) continue;
                BluetoothDevice rd = null;
                String re = "";
                try {
                    rd = ba.getRemoteDevice(addr);
                } catch (Throwable t) {
                    re = shortEx(t);
                }
                if (rd == null) {
                    g.remoteDiags.add(addr + "->" + (re.isEmpty() ? "null" : re));
                    continue;
                }
                StringBuilder t = new StringBuilder();
                int l = validLevel(btLevelRaw(rd, t));
                g.remoteDiags.add(addr + "->" + devShort(rd) + " lvl=" + l + "[" + t + "]");
                if (l >= 0 && level < 0) {
                    level = l;
                    picked = "audioout-remote:" + devShort(rd);
                }
            }
        }

        // (c) bonded 设备里像音频的（或唯一 bonded）→ btLevelRaw()
        // 只在已经确认蓝牙耳机连接（audio=true）时取电量；bonded 只表示配对过，不能据此把
        // headsetBt 置 true（否则耳机断开后可能用缓存的 bonded 电量把图标又点亮）。
        if (level < 0 && audio && !g.bonded.isEmpty()) {
            List<BluetoothDevice> candBond = new ArrayList<>();
            for (BluetoothDevice d : g.bonded) {
                if (d != null && audioScore(d, audioAddrs, audioNames) >= 2) candBond.add(d);
            }
            if (candBond.isEmpty()) {
                List<BluetoothDevice> maybe = new ArrayList<>();
                for (BluetoothDevice d : g.bonded) {
                    if (d != null && audioScore(d, audioAddrs, audioNames) == 1) maybe.add(d);
                }
                if (maybe.size() == 1) candBond.add(maybe.get(0));
                else if (g.bonded.size() == 1) candBond.add(g.bonded.get(0));
            }
            if (!candBond.isEmpty()) {
                BluetoothDevice bd2 = bestLevelDevice(candBond, lv);
                if (bd2 != null) {
                    level = lv[0];
                    picked = "bonded:" + devShort(bd2);
                }
            }
        }

        // (d) 原生状态栏/QS 状态行视图挖掘（BtNativeProbe；内部 30s/签名节流 + 输出 btview 日志）
        if (audio) {
            try {
                IosStatusBar sb = IosStatusBar.current();
                View[] roots = sb != null ? sb.btProbeRoots() : null;
                // QShadeBar 目标行已找到后把 "q" 加进探测签名：QS 打开后立刻重扫原生行，不等 30s
                boolean qsRoots = false;
                try {
                    qsRoots = QShadeBar.btProbeRoots() != null;
                } catch (Throwable ignored) {
                }
                g.nativeLevel = BtNativeProbe.probe(c, roots, g.sig + "|" + (qsRoots ? "q" : "-"));
                g.nativeSrc = BtNativeProbe.lastSource();
            } catch (Throwable t) {
                g.xtra += "nativeProbe!=" + shortEx(t) + ";";
            }
            if (level < 0 && g.nativeLevel >= 0) {
                level = g.nativeLevel;
                picked = "native:" + g.nativeSrc;
            }
        }

        // (e) 本次连接缓存：断开/设备切换清空；没新值但有旧值则沿用
        if (!audio) {
            lastBtLevel = -1;
            lastBtSig = "";
            try {
                BtNativeProbe.reset();
            } catch (Throwable ignored) {
            }
        } else {
            if (!g.sig.equals(lastBtSig)) {
                lastBtLevel = -1;
                lastBtSig = g.sig;
            }
            g.cachedLevel = lastBtLevel;
            if (level < 0 && lastBtLevel >= 0) {
                level = lastBtLevel;
                picked = "cache(prev=" + lastBtLevel + ")";
                note += (note.isEmpty() ? "" : ",") + "cache-hit";
            }
            if (level >= 0) lastBtLevel = level;
        }

        g.headsetBt = audio;
        g.level = audio ? validLevel(level) : -1;
        g.picked = picked;
        g.note = note;
        st.headsetBt = g.headsetBt;
        st.headsetBattery = g.level;
        try {
            btDiag(g);
        } catch (Throwable ignored) {
        }
    }

    /** 超过 90 秒没收到 on/off 的条目先向 AppOps 复核，确认不活跃才丢掉。 */
    private void pruneLocation() {
        synchronized (activeLocation) {
            if (activeLocation.isEmpty()) return;
            long now = System.currentTimeMillis();
            java.util.Iterator<java.util.Map.Entry<String, Long>> it =
                    activeLocation.entrySet().iterator();
            while (it.hasNext()) {
                java.util.Map.Entry<String, Long> e = it.next();
                Long at = e.getValue();
                if (at == null || now - at > 90L * 1000L) {
                    // vivo 的 AppOps 经常漏发 off（抖音等 App 每分钟左右发一次 on 却从不发 off），
                    // 以前 30 分钟 TTL 会让箭头一直挂着；这里缩短到 90 秒，并先问一下当前是否真的活跃。
                    if (stillUsingLocation(e.getKey())) {
                        e.setValue(now);
                    } else {
                        it.remove();
                        IslandGlass.always("loc prune " + e.getKey());
                    }
                }
            }
            st.locationActive = !activeLocation.isEmpty();
        }
    }

    /** key = op:uid:pkg（op 自带冒号，所以从右往左拆）；isOpActive 不可用/抛错时按不活跃处理。 */
    private boolean stillUsingLocation(String key) {
        try {
            int i = key.lastIndexOf(':');
            if (i <= 0) return false;
            String pkg = key.substring(i + 1);
            int j = key.lastIndexOf(':', i - 1);
            if (j <= 0) return false;
            int uid = Integer.parseInt(key.substring(j + 1, i));
            String op = key.substring(0, j);
            AppOpsManager ao = appOps;
            if (ao == null) return false;
            try {
                if (ao.isOpActive(op, uid, pkg)) return true;
            } catch (Throwable ignored) {
            }
            try {
                if (ao.isOpActive(AppOpsManager.OPSTR_FINE_LOCATION, uid, pkg)) return true;
            } catch (Throwable ignored) {
            }
            try {
                if (ao.isOpActive(AppOpsManager.OPSTR_COARSE_LOCATION, uid, pkg)) return true;
            } catch (Throwable ignored) {
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean relevantLocation(String pkg) {
        // 包名为空多半是系统内部/服务端调用，不代表有应用在使用定位
        if (pkg == null || pkg.isEmpty()) return false;
        String p = pkg.toLowerCase();
        return !(p.startsWith("android") || p.startsWith("com.android")
                || p.startsWith("com.google.android.gms") || p.startsWith("com.vivo"));
    }

    /** 真实 RSSI -> iOS 三格 WiFi 图标（1..3）。 */
    private int arcsFor(int rssi) {
        // Match the system's three-bar Wi-Fi state: normal home/office
        // strength fills the third arc.
        if (rssi >= -70) return 3;
        if (rssi >= -80) return 2;
        return 1;
    }

    private void rebuildSims() {
        List<Integer> ids = new ArrayList<>();
        List<String> carriers = new ArrayList<>();
        try {
            if (sm == null) sm = c.getSystemService(SubscriptionManager.class);
            List<SubscriptionInfo> list = sm == null ? null : sm.getActiveSubscriptionInfoList();
            if (list != null) {
                List<SubscriptionInfo> sorted = new ArrayList<>(list);
                sorted.sort((a, b) -> Integer.compare(a.getSimSlotIndex(), b.getSimSlotIndex()));
                for (SubscriptionInfo si : sorted) {
                if (ids.size() >= 2) break;
                ids.add(si.getSubscriptionId());
                String cn = "";
                try {
                    // Prefer the user-editable SIM display name from Settings. Fall back to
                    // the carrier name and then to TelephonyManager operator names.
                    CharSequence cs = si.getDisplayName();
                    if (cs != null) cn = cs.toString().trim();
                    if (cn.isEmpty()) {
                        cs = si.getCarrierName();
                        if (cs != null) cn = cs.toString().trim();
                    }
                } catch (Throwable ignored) {}
                carriers.add(cn);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "read subscriptions failed", t);
        }

        dds = SubscriptionManager.getDefaultDataSubscriptionId();
        boolean same = ids.size() == sims.size();
        for (int i = 0; same && i < ids.size(); i++) same = ids.get(i) == sims.get(i).subId;
        if (same) {
            // subId list is unchanged when the user renames a SIM in Settings.
            // Refresh each existing Sim's cached name; otherwise the original
            // display name stays latched until the subscription set changes.
            for (int i = 0; i < sims.size() && i < carriers.size(); i++) {
                String cn = carriers.get(i);
                if (cn != null && !cn.isEmpty()) sims.get(i).carrier = cn;
            }
            syncSims();
            publish();
            return;
        }

        for (Sim s : sims) unregister(s);
        sims.clear();
        TelephonyManager base = c.getSystemService(TelephonyManager.class);
        if (base != null) {
            for (int idx = 0; idx < ids.size(); idx++) {
                int id = ids.get(idx);
                try {
                    TelephonyManager tm = base.createForSubscriptionId(id);
                    String cn = idx < carriers.size() ? carriers.get(idx) : "";
                    Sim sim = new Sim(id, tm, cn);
                    tm.registerTelephonyCallback(c.getMainExecutor(), sim);
                    sims.add(sim);
                } catch (Throwable t) {
                    Log.w(TAG, "telephony callback failed for " + id, t);
                }
            }
        }
        syncSims();
        publish();
    }

    private void unregister(Sim s) {
        try { s.tm.unregisterTelephonyCallback(s); } catch (Throwable ignored) {}
    }

    private void syncSims() {
        st.simCount = Math.min(2, sims.size());
        st.hasSim = st.simCount > 0;
        st.dataSim = 0;
        st.netType = "";
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < 2; i++) {
            if (i < st.simCount) {
                Sim s = sims.get(i);
                st.signal[i] = clamp(s.level, 0, 4);
                st.simInService[i] = s.inService;
                st.simType[i] = s.type == null ? "" : s.type;
                st.simCarrier[i] = s.carrier == null ? "" : s.carrier;
                if (!st.simCarrier[i].isEmpty()) {
                    if (joined.length() > 0) joined.append('|');
                    joined.append(st.simCarrier[i]);
                }
            } else {
                st.signal[i] = 0;
                st.simInService[i] = false;
                st.simType[i] = "";
                st.simCarrier[i] = "";
            }
        }
        st.carrier = joined.toString();
        int dataIdx = -1;
        for (int i = 0; i < st.simCount; i++) {
            if (sims.get(i).subId == dds) dataIdx = i;
        }
        if (dataIdx < 0) dataIdx = 0;
        st.dataSim = dataIdx;
        for (int i = 0; i < st.simCount; i++) {
            String t = st.simType[i];
            if (i == dataIdx && !t.isEmpty()) {
                st.netType = t;
                break;
            }
            if (st.netType.isEmpty() && !t.isEmpty()) st.netType = t;
        }
        // mobileData = the data switch, not the current transport. The
        // cellular icon must stay visible on Wi-Fi if mobile data is enabled.
        boolean perSub = true;
        boolean global = true;
        if (st.simCount > 0 && dataIdx >= 0 && dataIdx < sims.size()) {
            try {
                perSub = sims.get(dataIdx).tm.isDataEnabled();
            } catch (Throwable ignored) {
            }
        }
        try {
            global = Settings.Global.getInt(c.getContentResolver(),
                    "mobile_data", 1) == 1;
        } catch (Throwable ignored) {
        }
        st.mobileData = st.simCount > 0 && perSub && global;
    }

    /** One subscription. Callbacks run on the main executor. */
    private final class Sim extends TelephonyCallback implements
            TelephonyCallback.SignalStrengthsListener,
            TelephonyCallback.ServiceStateListener,
            TelephonyCallback.DisplayInfoListener {
        final int subId;
        final TelephonyManager tm;
        int level = 0;
        boolean inService = true;
        String type = "";
        String carrier = "";

        Sim(int subId, TelephonyManager tm, String carrierName) {
            this.subId = subId;
            this.tm = tm;
            String cn = carrierName == null ? "" : carrierName.trim();
            if (cn.isEmpty()) {
                try { cn = tm.getNetworkOperatorName(); } catch (Throwable ignored) {}
            }
            if (cn == null || cn.trim().isEmpty()) {
                try { cn = tm.getSimOperatorName(); } catch (Throwable ignored) {}
            }
            this.carrier = cn == null ? "" : cn.trim();
            try {
                this.type = mapType(tm.getDataNetworkType());
            } catch (Throwable ignored) {
            }
        }

        @Override public void onSignalStrengthsChanged(SignalStrength ss) {
            if (ss != null) level = clamp(ss.getLevel(), 0, 4);
            syncSims();
            publish();
        }

        @Override public void onServiceStateChanged(ServiceState ss) {
            inService = ss != null && ss.getState() == ServiceState.STATE_IN_SERVICE;
            syncSims();
            publish();
        }

        @Override public void onDisplayInfoChanged(TelephonyDisplayInfo info) {
            type = typeName(info);
            syncSims();
            publish();
        }
    }

    private static String typeName(TelephonyDisplayInfo d) {
        if (d == null) return "";
        int o = d.getOverrideNetworkType();
        if (o == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED
                || o == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE) {
            // 只有确认驻在 NR 上才标 5GA；NSA 场景 networkType 可能仍是 LTE，保守退回 5G，
            // 不把 4G 误标成 5GA（真机是否上报 NR_ADVANCED 等字段见 reports 未确认项）。
            return d.getNetworkType() == TelephonyManager.NETWORK_TYPE_NR ? "5GA" : "5G";
        }
        // LTE-CA / LTE-Advanced Pro 在系统上视作 4G+（NetLabel 已有 4G+ 映射键）。
        if (o == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA
                || o == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO) {
            return "4G+";
        }
        if (o == TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA) return "5G";
        return mapType(d.getNetworkType());
    }

    private static String mapType(int type) {
        switch (type) {
            case TelephonyManager.NETWORK_TYPE_NR:
                return "5G";
            case TelephonyManager.NETWORK_TYPE_LTE:
            case TelephonyManager.NETWORK_TYPE_IWLAN:
                return "4G";
            case TelephonyManager.NETWORK_TYPE_HSPAP:
            case TelephonyManager.NETWORK_TYPE_HSDPA:
            case TelephonyManager.NETWORK_TYPE_HSUPA:
            case TelephonyManager.NETWORK_TYPE_HSPA:
            case TelephonyManager.NETWORK_TYPE_UMTS:
            case TelephonyManager.NETWORK_TYPE_TD_SCDMA:
            case TelephonyManager.NETWORK_TYPE_EVDO_0:
            case TelephonyManager.NETWORK_TYPE_EVDO_A:
            case TelephonyManager.NETWORK_TYPE_EVDO_B:
            case TelephonyManager.NETWORK_TYPE_EHRPD:
                return "3G";
            case TelephonyManager.NETWORK_TYPE_EDGE:
            case TelephonyManager.NETWORK_TYPE_GPRS:
            case TelephonyManager.NETWORK_TYPE_CDMA:
            case TelephonyManager.NETWORK_TYPE_1xRTT:
            case TelephonyManager.NETWORK_TYPE_GSM:
                return "2G";
            default:
                return "";
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
