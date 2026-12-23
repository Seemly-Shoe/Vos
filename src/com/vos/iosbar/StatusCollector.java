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
        readBluetoothAudio(btAudioOut);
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

    private static int btLevel(BluetoothDevice d) {
        try {
            java.lang.reflect.Method m = d.getClass().getMethod("getBatteryLevel");
            Object v = m.invoke(d);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) {
        }
        return -1;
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

    private static int firstBattery(List<BluetoothDevice> devs) {
        if (devs == null) return -1;
        for (BluetoothDevice d : devs) {
            if (d == null) continue;
            int l = validLevel(btLevel(d));
            if (l >= 0) return l;
        }
        return -1;
    }

    /**
     * GATT 列表里只想认音频设备：地址出现在音频 profile 的已连接设备里，或
     * BluetoothClass 的主设备类是 AUDIO_VIDEO（耳机/音箱/车载音频都归这一类）。
     * 手表/手环/手机等无关 GATT 设备一律不算，避免把它们的电量当耳机。
     */
    private static boolean isAudioDevice(BluetoothDevice d, Set<String> audioAddrs) {
        if (d == null) return false;
        try {
            String a = d.getAddress();
            if (a != null && !a.isEmpty() && audioAddrs.contains(a)) return true;
        } catch (Throwable ignored) {
        }
        try {
            BluetoothClass bc = d.getBluetoothClass();
            if (bc != null && bc.getMajorDeviceClass()
                    == BluetoothClass.Device.Major.AUDIO_VIDEO) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 重算 st.headsetBt / st.headsetBattery：
     * 1) 蓝牙音频设备 = 蓝牙音频输出（A2DP/SCO/LE Audio）或音频 profile（A2DP/HEADSET/LE_AUDIO/助听器）已连接；
     * 2) 电量优先取这些音频 profile 设备的 getBatteryLevel()（A2DP → SCO → LE_AUDIO → 助听器）；
     * 3) 都没有时，才从 GATT 已连接设备里挑「确属音频类」的设备取电量；
     * 4) 每次刷新重算，取不到/非法值就归 -1，不保留上一次的旧电量。
     */
    private void readBluetoothAudio(boolean btAudioOut) {
        boolean audio = btAudioOut;
        int level = -1;
        try {
            BluetoothManager bm = c.getSystemService(BluetoothManager.class);
            BluetoothAdapter ba = bm == null ? null : bm.getAdapter();
            if (bm != null && ba != null && ba.isEnabled()) {
                List<BluetoothDevice> a2dp = connected(bm, BluetoothProfile.A2DP);
                List<BluetoothDevice> sco = connected(bm, BluetoothProfile.HEADSET);
                List<BluetoothDevice> leAudio = connected(bm, BluetoothProfile.LE_AUDIO);
                // 助听器 profile 常量在部分 SDK 不是 public，用数值 21 兜底（不存在时 connected() 返回空）
                List<BluetoothDevice> hearing = connected(bm, 21);
                Set<String> audioAddrs = new HashSet<>();
                collectAddrs(audioAddrs, a2dp);
                collectAddrs(audioAddrs, sco);
                collectAddrs(audioAddrs, leAudio);
                collectAddrs(audioAddrs, hearing);
                if (!a2dp.isEmpty() || !sco.isEmpty()
                        || !leAudio.isEmpty() || !hearing.isEmpty()) {
                    audio = true;
                }
                level = firstBattery(a2dp);
                if (level < 0) level = firstBattery(sco);
                if (level < 0) level = firstBattery(leAudio);
                if (level < 0) level = firstBattery(hearing);
                if (level < 0) {
                    List<BluetoothDevice> gatt = connected(bm, BluetoothProfile.GATT);
                    for (BluetoothDevice d : gatt) {
                        if (!isAudioDevice(d, audioAddrs)) continue;
                        audio = true;
                        int l = validLevel(btLevel(d));
                        if (l >= 0) {
                            level = l;
                            break;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        st.headsetBt = audio;
        st.headsetBattery = validLevel(level);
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
