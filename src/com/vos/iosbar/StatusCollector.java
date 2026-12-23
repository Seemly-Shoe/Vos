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

import java.util.ArrayList;
import java.util.Calendar;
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
        try {
            AudioManager am = c.getSystemService(AudioManager.class);
            if (am != null) {
                st.ringer = am.getRingerMode();
                for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                    int t = d.getType();
                    if (isWiredHeadsetType(t)) wired = true;
                    else if (isBtAudioOutputType(t)) btAudioOut = true;
                }
            }
        } catch (Throwable ignored) {
        }
        // 蓝牙音频单独算：st.headsetBt 只认蓝牙音频设备；电量只从蓝牙音频设备取，
        // 且每次刷新都重算（没有耳机/没电量时归 -1，不残留旧值）。
        readBluetoothAudio(wired, btAudioOut);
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
            st.vpn = vpn;
        } catch (Throwable ignored) {
        }
    }

    private void readBattery(Intent i) {
        try {
            if (i == null) {
                i = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            }
            if (i == null) return;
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
        } catch (Throwable t) {
            Log.w(TAG, "battery read failed", t);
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
            "mBatteryLevel", "mBatteryLevelCache", "mBatteryLevels", "batteryLevel"
    };
    private static final String[] BT_AUDIO_KEYWORDS = {
            "headphone", "headset", "earphone", "earbud", "tws", "buds", "airpod",
            "beats", "speaker", "soundbar", "audio", "music", "耳机", "音箱", "音响"
    };

    /**
     * 读蓝牙设备电量原始值：先 getBatteryLevel()（public / declared 两种反射），再试隐藏字段
     * mBatteryLevel / mBatteryLevelCache 等；任何一步拿到 0..100 就返回，否则 -1。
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
     * GATT 设备归类：2=确属音频（地址/名字与音频 profile 一致，或 major=AUDIO_VIDEO / 名字像音频），
     * 1=未知（class null/0/UNCATEGORIZED，可作「唯一带电量 GATT 设备」兜底），
     * 0=明确非音频（WEARABLE/PHONE/COMPUTER/IMAGING/NETWORKING/PERIPHERAL/TOY/HEALTH）。
     */
    private static int audioScore(BluetoothDevice d, Set<String> audioAddrs, Set<String> audioNames) {
        if (d == null) return 0;
        String addr = safeAddr(d);
        if (!addr.isEmpty() && !"?".equals(addr) && !"!".equals(addr)
                && audioAddrs.contains(addr)) return 2;
        String name = safeName(d);
        String lname = name == null ? "" : name.toLowerCase(Locale.US).trim();
        if (!lname.isEmpty() && audioNames.contains(lname)) return 2;
        // 名字模糊匹配：GATT 设备名可能是 "MINISO-K66 Pro" 而经典设备名带后缀/前缀（或反之）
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

    private static List<BluetoothDevice> connected(BluetoothManager bm, int profile) {
        try {
            List<BluetoothDevice> l = bm.getConnectedDevices(profile);
            return l == null ? new ArrayList<>() : l;
        } catch (Throwable t) {
            return new ArrayList<>();
        }
    }

    private static void collectAddrs(Set<String> out, List<BluetoothDevice> devs) {
        if (devs == null) return;
        for (BluetoothDevice d : devs) {
            if (d == null) continue;
            try {
                String a = d.getAddress();
                if (a != null && !a.isEmpty()) out.add(a);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void collectNames(Set<String> out, List<BluetoothDevice> devs) {
        if (devs == null) return;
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

    /** 蓝牙诊断日志：设备/电量/选中项/最终图标；状态变化或每 30s 记一次。 */
    private void btDiag(boolean wired, boolean btAudioOut, boolean headsetBt, int battery,
                        String picked, String note, String err,
                        boolean adapterNull, boolean btOn,
                        List<BluetoothDevice> a2dp, List<BluetoothDevice> sco,
                        List<BluetoothDevice> leAudio, List<BluetoothDevice> hearing,
                        List<BluetoothDevice> gatt) {
        long now = SystemClock.uptimeMillis();
        String icon;
        if (headsetBt) {
            if (battery >= 0 && battery <= 100) {
                int lv = Math.max(5, Math.min(100, battery));
                int q = Math.max(5, Math.min(100, Math.round(lv / 5f) * 5));
                icon = String.format(Locale.US, "bt_%02d", q);
            } else {
                icon = "bt.png";
            }
        } else if (wired) {
            icon = "headphones.png";
        } else {
            icon = "none";
        }
        String key = headsetBt + "|" + battery + "|" + picked + "|" + icon + "|" + note
                + "|" + a2dp.size() + sco.size() + leAudio.size() + hearing.size() + gatt.size()
                + "|" + namesKey(a2dp) + namesKey(sco) + namesKey(leAudio)
                + namesKey(hearing) + namesKey(gatt) + "|" + wired + "|" + btAudioOut;
        if (now - lastBtDiagAt < BT_DIAG_GAP_MS && key.equals(lastBtDiagKey)) return;
        lastBtDiagAt = now;
        lastBtDiagKey = key;
        StringBuilder sb = new StringBuilder("bt diag ");
        sb.append("btOn=").append(btOn).append(" adapter=").append(adapterNull ? "null" : "ok");
        if (err != null && !err.isEmpty()) sb.append(" err=").append(err);
        sb.append(" wired=").append(wired).append(" audioOut=").append(btAudioOut)
                .append(" headsetBt=").append(headsetBt).append(" level=").append(battery)
                .append(" icon=").append(icon).append(" picked=").append(picked);
        if (note != null && !note.isEmpty()) sb.append(" note=").append(note);
        appendDevs(sb, "a2dp", a2dp);
        appendDevs(sb, "sco", sco);
        appendDevs(sb, "le", leAudio);
        appendDevs(sb, "hear", hearing);
        appendDevs(sb, "gatt", gatt);
        IslandGlass.always(sb.toString());
    }

    /**
     * 重算 st.headsetBt / st.headsetBattery：
     * 1) 蓝牙音频设备 = 蓝牙音频输出（A2DP/SCO/LE Audio）或音频 profile（A2DP/HEADSET/LE_AUDIO/助听器）已连接；
     * 2) 电量优先取音频 profile 设备的 getBatteryLevel()（A2DP → SCO → LE_AUDIO → 助听器）；
     * 3) 都没有时，从 GATT 已连接设备里挑：先明确音频类（地址/名字与音频 profile 一致、class 主类
     *    AUDIO_VIDEO、名字像耳机），再「唯一一个带合法电量的未知类 GATT 设备」兜底；
     *    明确非音频类（WEARABLE/PHONE/COMPUTER/IMAGING 等）一律排除，避免把手表/手环电量当耳机；
     * 4) 每次刷新重算，取不到/非法值就归 -1，不保留旧值；并写 `bt diag` 日志便于真机定位。
     */
    private void readBluetoothAudio(boolean wired, boolean btAudioOut) {
        boolean audio = btAudioOut;
        int level = -1;
        String picked = btAudioOut ? "audio-output(no-level)" : "-";
        String note = "";
        List<BluetoothDevice> a2dp = new ArrayList<>();
        List<BluetoothDevice> sco = new ArrayList<>();
        List<BluetoothDevice> leAudio = new ArrayList<>();
        List<BluetoothDevice> hearing = new ArrayList<>();
        List<BluetoothDevice> gatt = new ArrayList<>();
        boolean adapterNull = true;
        boolean btOn = false;
        String err = "";
        try {
            BluetoothManager bm = c.getSystemService(BluetoothManager.class);
            BluetoothAdapter ba = bm == null ? null : bm.getAdapter();
            adapterNull = ba == null;
            if (bm != null && ba != null) {
                try {
                    btOn = ba.isEnabled();
                } catch (Throwable t) {
                    // 个别 ROM 上 isEnabled() 受权限限制：退回 getState()
                    try {
                        btOn = ba.getState() == BluetoothAdapter.STATE_ON;
                    } catch (Throwable t2) {
                        err += "state!";
                    }
                }
                // 不管 isEnabled() 结果如何都尝试读已连接列表：个别 ROM 上 isEnabled() 会因权限返回
                // false/抛异常，但音频输出仍在；列表本身失败时 connected() 返回空，不影响后面。
                a2dp = connected(bm, BluetoothProfile.A2DP);
                sco = connected(bm, BluetoothProfile.HEADSET);
                leAudio = connected(bm, BluetoothProfile.LE_AUDIO);
                hearing = connected(bm, 21); // HEARING_AID，常量非 public 时用数值兜底
                gatt = connected(bm, BluetoothProfile.GATT);
                if (!btOn) err += "off?";
            } else {
                err += "nobt";
            }
        } catch (Throwable t) {
            err += t.getClass().getSimpleName();
        }
        if (!a2dp.isEmpty() || !sco.isEmpty() || !leAudio.isEmpty() || !hearing.isEmpty()) {
            audio = true;
        }
        Set<String> audioAddrs = new HashSet<>();
        Set<String> audioNames = new HashSet<>();
        collectAddrs(audioAddrs, a2dp);
        collectAddrs(audioAddrs, sco);
        collectAddrs(audioAddrs, leAudio);
        collectAddrs(audioAddrs, hearing);
        collectNames(audioNames, a2dp);
        collectNames(audioNames, sco);
        collectNames(audioNames, leAudio);
        collectNames(audioNames, hearing);

        // 1) 音频 profile 设备自己的电量（A2DP → SCO → LE_AUDIO → 助听器）
        int[] lv = new int[]{-1};
        BluetoothDevice bd;
        if (level < 0 && (bd = bestLevelDevice(a2dp, lv)) != null) {
            level = lv[0];
            picked = "a2dp:" + devShort(bd);
        }
        if (level < 0 && (bd = bestLevelDevice(sco, lv)) != null) {
            level = lv[0];
            picked = "sco:" + devShort(bd);
        }
        if (level < 0 && (bd = bestLevelDevice(leAudio, lv)) != null) {
            level = lv[0];
            picked = "le_audio:" + devShort(bd);
        }
        if (level < 0 && (bd = bestLevelDevice(hearing, lv)) != null) {
            level = lv[0];
            picked = "hearing:" + devShort(bd);
        }

        // 2) GATT fallback
        if (level < 0 && !gatt.isEmpty()) {
            List<BluetoothDevice> unknownWithLevel = new ArrayList<>();
            int gattAudioCount = 0;
            for (BluetoothDevice d : gatt) {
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
                // score == 0：明确非音频（手表/手环/手机/电脑等），不取电量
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
                // 多个未知类 GATT 设备都带电量：若恰好只有一个是经典/双模（耳机多为 classic/dual，
                // 手表/手环多为纯 LE），选它；否则保持未知不瞎猜。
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
        st.headsetBt = audio;
        st.headsetBattery = validLevel(level);
        try {
            btDiag(wired, btAudioOut, st.headsetBt, st.headsetBattery, picked, note, err,
                    adapterNull, btOn, a2dp, sco, leAudio, hearing, gatt);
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
