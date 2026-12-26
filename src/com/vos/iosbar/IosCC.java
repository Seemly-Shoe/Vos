package com.vos.iosbar;

import android.app.NotificationManager;
import android.app.StatusBarManager;
import android.app.WallpaperManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.OutcomeReceiver;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.AlarmClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.telephony.SignalStrength;
import android.telephony.SubscriptionInfo;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.util.DisplayMetrics;
import android.view.Display;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 仿 iOS 控制中心的数据/动作桥（真实实现）。
 *
 * <p>只在 SystemUI 进程主线程调用；所有系统 API 调用都带兜底与节流日志，绝不向调用方抛异常。
 * 内部缓存状态，{@link #start()} 时轮询 + 广播刷新，变化时在主线程回调 listener。</p>
 */
final class IosCC {
    interface Listener {
        void onIosCCChanged();
    }

    private static volatile IosCC sInst;
    private static final String TAG = "ioscc ";
    private static final long POLL_MS = 700L;
    private static final long BACKDROP_CACHE_MS = 1500L;
    private static final long BACKDROP_WAIT_MS = 85L;
    private static final int BACKDROP_BASE_W = 720;
    // v4.38：真实屏幕截屏背景（Alone 的模糊底）
    private static final long SCREEN_CACHE_MS = 1500L;
    private static final long SCREEN_WAIT_MS = 55L;
    private static final long SCREEN_OPEN_RESET_MS = 8000L;
    private static final int SCREEN_BASE_W = 160;
    private static final String[] WEEKDAYS = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
    private static final String[] LUNAR_MONTHS = {"正", "二", "三", "四", "五", "六", "七", "八", "九", "十", "冬", "腊"};

    private final Context c;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MediaSessionPick mediaPick = new MediaSessionPick();
    private final Map<String, Long> logAt = new HashMap<>();
    private final ExecutorService backdropExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "IosCC-backdrop");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService screenExec = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "IosCC-screen");
        t.setDaemon(true);
        return t;
    });

    private Listener listener;
    private boolean started;
    private BroadcastReceiver receiver;
    private CameraManager.TorchCallback torchCb;
    private String torchId;
    private boolean torchRegistered;

    // cached state (main thread)
    private boolean wifiOn, wifiConnected;
    private String wifiName = "";
    private boolean airplaneOn;
    private boolean btOn, btConnected;
    private boolean mobileDataOn;
    private boolean hotspotOn;
    private boolean dndOn;
    private int ringer = 2;
    private boolean rotationLocked;
    private boolean lowPowerOn;
    private boolean flashOn;
    private boolean mediaAvailable, mediaPlaying;
    private String mediaTitle = "", mediaArtist = "";
    private Bitmap mediaArt;
    private String lastTrackKey = "";
    private MediaController mediaCtl;
    private int brightness = 50;
    private boolean autoBrightness;
    private int volume = 50;
    // v4.34 cached status
    private String dateHeaderText = "";
    private String carrier = "";
    private int batteryPct = 100;
    private boolean batteryCharging;
    private int signalBars = 4;
    private int wifiBars = 3;
    private String btName = "";
    private String lastCarrierLogged = "\u0000";
    private boolean btNameErrLogged;
    private boolean signalErrLogged;
    // v4.34 backdrop
    private volatile Future<Bitmap> backdropJob;
    private volatile Bitmap backdropBase;
    private volatile long backdropBaseAt;
    private volatile Bitmap backdropOut;
    private volatile int backdropOutW;
    private volatile long backdropOutAt;
    private volatile long backdropFailAt;
    private volatile boolean backdropOkLogged;
    // v4.38 screen backdrop (early shade capture)
    private volatile Bitmap screenBackdrop;
    private volatile long screenBackdropAt;
    private volatile boolean screenAttempted;
    private volatile long screenAttemptAt;
    private volatile Future<Bitmap> screenJob;
    private volatile int screenJobGen = -1;
    private volatile int screenGen;
    private volatile long screenFailAt;
    private static volatile Object sWindowManager;

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!started) return;
            try {
                refreshNow(false);
            } catch (Throwable t) {
                logRate("poll", "poll err " + t);
            }
            if (started) main.postDelayed(this, POLL_MS);
        }
    };

    private final BroadcastReceiver recv = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            try {
                refreshNow(true);
            } catch (Throwable ignored) {
            }
        }
    };

    static IosCC get(Context c) {
        IosCC i = sInst;
        if (i == null) {
            synchronized (IosCC.class) {
                i = sInst;
                if (i == null) {
                    i = new IosCC(c);
                    sInst = i;
                }
            }
        }
        return i;
    }

    private IosCC(Context c) {
        this.c = c;
    }

    private void logRate(String tag, String msg) {
        try {
            long now = android.os.SystemClock.uptimeMillis();
            Long last = logAt.get(tag);
            if (last != null && now - last < 8000L) return;
            logAt.put(tag, now);
            IslandGlass.always(TAG + msg);
        } catch (Throwable ignored) {
        }
    }

    private void toast(String msg) {
        try {
            android.widget.Toast.makeText(c, msg, android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    void setListener(Listener l) {
        listener = l;
    }

    void start() {
        if (started) {
            refreshNow(false);
            return;
        }
        started = true;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED);
            f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
            f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
            f.addAction(Intent.ACTION_BATTERY_CHANGED);
            f.addAction(AudioManager.RINGER_MODE_CHANGED_ACTION);
            f.addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED);
            f.addAction(Intent.ACTION_CONFIGURATION_CHANGED);
            f.addAction(Intent.ACTION_DATE_CHANGED);
            f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
            f.addAction(WifiManager.RSSI_CHANGED_ACTION);
            f.addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED);
            f.addAction("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED");
            f.addAction("android.bluetooth.headset.profile.action.CONNECTION_STATE_CHANGED");
            f.addAction("android.telephony.action.SUBSCRIPTION_INFO_CHANGED");
            c.registerReceiver(recv, f, Context.RECEIVER_NOT_EXPORTED);
            receiver = recv;
        } catch (Throwable t) {
            logRate("recv", "register recv err " + t);
        }
        registerTorch();
        prewarmBackdrop();
        main.removeCallbacks(poll);
        main.post(poll);
        refreshNow(true);
    }

    void stop() {
        if (!started) return;
        started = false;
        main.removeCallbacks(poll);
        try {
            if (receiver != null) c.unregisterReceiver(receiver);
        } catch (Throwable ignored) {
        }
        receiver = null;
        try {
            if (torchRegistered && torchCb != null) {
                CameraManager cm = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
                if (cm != null) cm.unregisterTorchCallback(torchCb);
            }
        } catch (Throwable ignored) {
        }
        torchRegistered = false;
    }

    void refresh() {
        if (!started) return;
        try {
            refreshNow(true);
        } catch (Throwable ignored) {
        }
    }

    private void registerTorch() {
        try {
            if (torchRegistered) return;
            CameraManager cm = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) return;
            if (torchCb == null) {
                torchCb = new CameraManager.TorchCallback() {
                    @Override public void onTorchModeChanged(String cameraId, boolean enabled) {
                        try {
                            if (cameraId != null && cameraId.equals(torchId)) {
                                boolean changed = flashOn != enabled;
                                flashOn = enabled;
                                if (changed) notifyChanged();
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                };
            }
            cm.registerTorchCallback(r -> main.post(r), torchCb);
            torchRegistered = true;
        } catch (Throwable t) {
            logRate("torch-reg", "torch cb err " + t);
        }
    }

    private void notifyChanged() {
        final Listener l = listener;
        if (l == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try { l.onIosCCChanged(); } catch (Throwable ignored) {}
        } else {
            main.post(() -> {
                try { l.onIosCCChanged(); } catch (Throwable ignored) {}
            });
        }
    }

    /** 读全部状态；force=true 时即使没变化也通知。 */
    private void refreshNow(boolean force) {
        boolean changed = false;
        // wifi
        try {
            WifiManager wm = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
            boolean on = wm != null && wm.isWifiEnabled();
            if (wifiOn != on) { wifiOn = on; changed = true; }
            boolean conn = false;
            String name = "";
            try {
                ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
                Network n = cm == null ? null : cm.getActiveNetwork();
                NetworkCapabilities nc = (n == null || cm == null) ? null : cm.getNetworkCapabilities(n);
                conn = nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                if (wm != null) {
                    WifiInfo wi = wm.getConnectionInfo();
                    if (wi != null) {
                        String ssid = wi.getSSID();
                        if (ssid != null && !ssid.isEmpty() && !"<unknown ssid>".equals(ssid)) {
                            name = ssid;
                            if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
                                name = name.substring(1, name.length() - 1);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (wifiConnected != conn) { wifiConnected = conn; changed = true; }
            if (!name.equals(wifiName)) { wifiName = name; changed = true; }
        } catch (Throwable t) {
            logRate("wifi-r", "wifi read err " + t);
        }
        // airplane
        try {
            int ap = Settings.Global.getInt(c.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0);
            if (airplaneOn != (ap != 0)) { airplaneOn = ap != 0; changed = true; }
        } catch (Throwable t) {
            logRate("air-r", "air read err " + t);
        }
        // bluetooth
        try {
            BluetoothManager bm = (BluetoothManager) c.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ba = bm == null ? null : bm.getAdapter();
            boolean on = ba != null && ba.isEnabled();
            if (btOn != on) { btOn = on; changed = true; }
            boolean conn = false;
            if (on && bm != null) {
                conn = hasDevices(bm, BluetoothProfile.A2DP) || hasDevices(bm, BluetoothProfile.HEADSET)
                        || hasDevices(bm, BluetoothProfile.GATT);
            }
            if (btConnected != conn) { btConnected = conn; changed = true; }
        } catch (Throwable t) {
            logRate("bt-r", "bt read err " + t);
        }
        // mobile data
        try {
            boolean on = readMobileData();
            if (mobileDataOn != on) { mobileDataOn = on; changed = true; }
        } catch (Throwable t) {
            logRate("md-r", "mobile read err " + t);
        }
        // hotspot
        try {
            boolean on = readHotspot();
            if (hotspotOn != on) { hotspotOn = on; changed = true; }
        } catch (Throwable ignored) {
        }
        // dnd
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            boolean on = nm != null && nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL;
            if (dndOn != on) { dndOn = on; changed = true; }
        } catch (Throwable t) {
            logRate("dnd-r", "dnd read err " + t);
        }
        // ringer
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            int r = am == null ? 2 : am.getRingerMode();
            if (ringer != r) { ringer = r; changed = true; }
        } catch (Throwable t) {
            logRate("ring-r", "ringer read err " + t);
        }
        // rotation lock
        try {
            int r = Settings.System.getInt(c.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 1);
            boolean locked = r == 0;
            if (rotationLocked != locked) { rotationLocked = locked; changed = true; }
        } catch (Throwable t) {
            logRate("rot-r", "rot read err " + t);
        }
        // low power
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            boolean on = pm != null && pm.isPowerSaveMode();
            if (lowPowerOn != on) { lowPowerOn = on; changed = true; }
        } catch (Throwable t) {
            logRate("lp-r", "lowpower read err " + t);
        }
        // brightness
        try {
            int pct = readBrightnessPct();
            if (pct >= 0 && brightness != pct) { brightness = pct; changed = true; }
            int mode = Settings.System.getInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
            boolean auto = mode == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC;
            if (autoBrightness != auto) { autoBrightness = auto; changed = true; }
        } catch (Throwable t) {
            logRate("br-r", "brightness read err " + t);
        }
        // volume
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            int max = am == null ? 15 : am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = am == null ? 0 : am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int pct = max <= 0 ? 0 : Math.round(cur * 100f / max);
            if (volume != pct) { volume = pct; changed = true; }
        } catch (Throwable t) {
            logRate("vol-r", "volume read err " + t);
        }
        // media
        try {
            if (readMedia()) changed = true;
        } catch (Throwable t) {
            logRate("media-r", "media read err " + t);
        }
        // v4.34: date header (cross-day update), battery, carrier, signal, WiFi bars, Bluetooth audio name
        try {
            String dh = computeDateHeader();
            if (dh != null && !dh.equals(dateHeaderText)) {
                dateHeaderText = dh;
                changed = true;
            }
        } catch (Throwable t) {
            logRate("date-r", "date header err " + t);
        }
        try {
            int pct = batteryPct;
            boolean charging = batteryCharging;
            Intent bi = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (level >= 0 && scale > 0) {
                    pct = Math.max(0, Math.min(100, Math.round(level * 100f / scale)));
                }
                int status = bi.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
                int plugged = bi.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                charging = plugged != 0 && (status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL);
            } else {
                BatteryManager bm = (BatteryManager) c.getSystemService(Context.BATTERY_SERVICE);
                if (bm != null) {
                    int cap = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                    if (cap >= 0 && cap <= 100) pct = cap;
                    try {
                        charging = bm.isCharging();
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (batteryPct != pct) { batteryPct = pct; changed = true; }
            if (batteryCharging != charging) { batteryCharging = charging; changed = true; }
        } catch (Throwable t) {
            logRate("bat-r", "battery read err " + t);
        }
        try {
            String cl = computeCarrierLabel();
            if (cl == null) cl = "";
            if (!cl.equals(carrier)) {
                carrier = cl;
                changed = true;
            }
            if (!cl.equals(lastCarrierLogged)) {
                lastCarrierLogged = cl;
                logRate("carrier", "carrier=" + (cl.isEmpty() ? "(none)" : cl));
            }
        } catch (Throwable t) {
            logRate("carrier-r", "carrier read err " + t);
        }
        try {
            int sl = readSignalLevel();
            if (signalBars != sl) { signalBars = sl; changed = true; }
        } catch (Throwable t) {
            logRate("signal-r", "signal read err " + t);
        }
        try {
            int wl = readWifiBars();
            if (wifiBars != wl) { wifiBars = wl; changed = true; }
        } catch (Throwable t) {
            logRate("wifi-lvl", "wifi level err " + t);
        }
        try {
            String bn = readBluetoothName();
            if (bn == null) bn = "";
            if (!bn.equals(btName)) {
                btName = bn;
                changed = true;
                logRate("bt-name", "bluetoothName=" + (bn.isEmpty() ? "(none)" : bn));
            }
        } catch (Throwable t) {
            logRate("bt-name", "bluetoothName err " + t);
        }
        if (changed || force) notifyChanged();
    }

    private boolean hasDevices(BluetoothManager bm, int profile) {
        try {
            List<?> l = bm.getConnectedDevices(profile);
            return l != null && !l.isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ---------------- v4.34 status helpers ----------------
    private String computeDateHeader() {
        long now = System.currentTimeMillis();
        java.util.Calendar cal = java.util.Calendar.getInstance(Locale.CHINA);
        cal.setTimeInMillis(now);
        int month = cal.get(java.util.Calendar.MONTH) + 1;
        int day = cal.get(java.util.Calendar.DAY_OF_MONTH);
        int dow = cal.get(java.util.Calendar.DAY_OF_WEEK);
        String week = WEEKDAYS[Math.max(0, Math.min(6, dow - 1))];
        String base = String.format(Locale.US, "%02d/%02d %s", month, day, week);
        try {
            android.icu.util.ChineseCalendar lunar = new android.icu.util.ChineseCalendar();
            lunar.setTimeInMillis(now);
            int lm = lunar.get(android.icu.util.Calendar.MONTH);
            int ld = lunar.get(android.icu.util.Calendar.DAY_OF_MONTH);
            boolean leap = lunar.get(android.icu.util.Calendar.IS_LEAP_MONTH) == 1;
            if (lm >= 0 && lm < LUNAR_MONTHS.length && ld >= 1 && ld <= 30) {
                return base + " " + (leap ? "闰" : "") + LUNAR_MONTHS[lm] + "月" + lunarDayName(ld);
            }
        } catch (Throwable t) {
            logRate("date-lunar", "lunar err " + t);
        }
        return base;
    }

    private static String lunarDayName(int d) {
        if (d == 10) return "初十";
        if (d == 20) return "二十";
        if (d == 30) return "三十";
        String prefix = d < 10 ? "初" : (d < 20 ? "十" : (d < 30 ? "廿" : "三"));
        int n = d % 10;
        if (n <= 0 || n > 9) return prefix + "十";
        return prefix + "一二三四五六七八九".charAt(n - 1);
    }

    private String computeCarrierLabel() {
        String raw = "";
        try {
            TelephonyManagerHolder h = telephony();
            if (h.tm instanceof TelephonyManager) {
                TelephonyManager tm = (TelephonyManager) h.tm;
                raw = cleanCarrier(tm.getNetworkOperatorName());
                if (raw.isEmpty()) raw = cleanCarrier(tm.getSimOperatorName());
            }
        } catch (Throwable ignored) {
        }
        if (raw.isEmpty()) {
            try {
                TelephonyManager tm = (TelephonyManager) c.getSystemService(Context.TELEPHONY_SERVICE);
                if (tm != null) {
                    raw = cleanCarrier(tm.getNetworkOperatorName());
                    if (raw.isEmpty()) raw = cleanCarrier(tm.getSimOperatorName());
                }
            } catch (Throwable ignored) {
            }
        }
        if (raw.isEmpty()) {
            try {
                SubscriptionManager sm = (SubscriptionManager) c.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE);
                if (sm != null) {
                    SubscriptionInfo si = null;
                    int sub = defaultDataSub();
                    if (sub >= 0) {
                        try {
                            si = sm.getActiveSubscriptionInfo(sub);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (si == null) {
                        try {
                            List<SubscriptionInfo> list = sm.getActiveSubscriptionInfoList();
                            if (list != null && !list.isEmpty()) si = list.get(0);
                        } catch (Throwable ignored) {
                        }
                    }
                    if (si != null) {
                        try {
                            raw = cleanCarrier(si.getCarrierName());
                        } catch (Throwable ignored) {
                        }
                        if (raw.isEmpty()) {
                            try {
                                raw = cleanCarrier(si.getDisplayName());
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        raw = raw.trim();
        if (raw.isEmpty()) return "";
        String name = normalizeCarrier(raw);
        if (name.isEmpty()) return "";
        if (name.toUpperCase(Locale.US).endsWith("HD")) return name;
        return name + "HD";
    }

    private static String cleanCarrier(CharSequence cs) {
        if (cs == null) return "";
        String s = cs.toString().trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1).trim();
        }
        return s;
    }

    private static String normalizeCarrier(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty() || "无服务".equals(s) || "no service".equalsIgnoreCase(s) || "--".equals(s)) return "";
        String up = s.toUpperCase(Locale.US);
        if (s.contains("联通") || up.contains("UNICOM")) return "中国联通";
        if (s.contains("移动") || up.contains("CHINA MOBILE") || up.contains("CMCC")) return "中国移动";
        if (s.contains("电信") || up.contains("CHINA TELECOM") || up.contains("CTCC") || up.contains("TELECOM")) return "中国电信";
        if (s.contains("广电") || up.contains("BROADCAST") || up.contains("CBN")) return "中国广电";
        return s;
    }

    private int readSignalLevel() {
        try {
            TelephonyManagerHolder h = telephony();
            if (h.tm instanceof TelephonyManager) {
                SignalStrength ss = ((TelephonyManager) h.tm).getSignalStrength();
                if (ss != null) {
                    int l = ss.getLevel();
                    if (l >= 0 && l <= 4) return l;
                }
            }
        } catch (Throwable t) {
            if (!signalErrLogged) {
                signalErrLogged = true;
                logRate("signal-r", "signal err " + t);
            }
        }
        return 4;
    }

    private int readWifiBars() {
        try {
            if (!wifiConnected) return 0;
            int rssi = Integer.MIN_VALUE;
            try {
                ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
                Network n = cm == null ? null : cm.getActiveNetwork();
                NetworkCapabilities nc = (n == null || cm == null) ? null : cm.getNetworkCapabilities(n);
                if (nc != null && nc.getTransportInfo() instanceof WifiInfo) {
                    rssi = ((WifiInfo) nc.getTransportInfo()).getRssi();
                }
            } catch (Throwable ignored) {
            }
            if (rssi <= -127 || rssi >= 0) {
                try {
                    WifiManager wm = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
                    WifiInfo wi = wm == null ? null : wm.getConnectionInfo();
                    if (wi != null) rssi = wi.getRssi();
                } catch (Throwable ignored) {
                }
            }
            if (rssi > -127 && rssi < 0) {
                // 与 StatusCollector.arcsFor 一致：>=-70 满格 3，>=-80 两格，否则一格。
                return rssi >= -70 ? 3 : (rssi >= -80 ? 2 : 1);
            }
            return 3;
        } catch (Throwable t) {
            logRate("wifi-lvl", "wifi bars err " + t);
            return 3;
        }
    }

    private String readBluetoothName() {
        try {
            BluetoothManager bm = (BluetoothManager) c.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ba = bm == null ? null : bm.getAdapter();
            if (bm == null || ba == null || !ba.isEnabled()) return "";
            Throwable err = null;
            int[] profiles = new int[]{BluetoothProfile.A2DP, BluetoothProfile.HEADSET, 22 /* LE_AUDIO */};
            for (int profile : profiles) {
                try {
                    List<BluetoothDevice> list = bm.getConnectedDevices(profile);
                    if (list == null) continue;
                    for (BluetoothDevice d : list) {
                        if (d == null) continue;
                        String n = null;
                        try {
                            n = d.getAlias();
                        } catch (Throwable ignored) {
                        }
                        if (n == null || n.trim().isEmpty()) {
                            try {
                                n = d.getName();
                            } catch (Throwable ignored) {
                            }
                        }
                        if (n != null && !n.trim().isEmpty()) return n.trim();
                    }
                } catch (Throwable t) {
                    err = t;
                }
            }
            if (err != null && !btNameErrLogged) {
                btNameErrLogged = true;
                logRate("bt-name", "bluetoothName err " + err);
            }
            return "";
        } catch (Throwable t) {
            if (!btNameErrLogged) {
                btNameErrLogged = true;
                logRate("bt-name", "bluetoothName err " + t);
            }
            return "";
        }
    }

    // ---------------- v4.34 backdrop ----------------
    /**
     * v4.38：QShadeBar tick 在下拉早期（0.015..0.35）调用，触发一次真实屏幕截屏。
     * 不启动轮询、不阻塞主线程；结果由 {@link #captureBackdrop(int)} 优先返回，失败回退壁纸。
     */
    static void noteShade(Context ctx, float mf) {
        try {
            if (ctx == null) return;
            IosCC i = get(ctx);
            if (Looper.myLooper() == Looper.getMainLooper()) {
                i.noteShade(mf);
            } else {
                i.main.post(() -> {
                    try {
                        i.noteShade(mf);
                    } catch (Throwable ignored) {
                    }
                });
            }
        } catch (Throwable ignored) {
        }
    }

    /** 包内可直接调用；主线程执行（非主线程会 post 到主线程）。 */
    void noteShade(float mf) {
        try {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                final float f = mf;
                main.post(() -> {
                    try {
                        noteShade(f);
                    } catch (Throwable ignored) {
                    }
                });
                return;
            }
            long now = SystemClock.uptimeMillis();
            if (mf <= 0.004f) {
                // 控制中心已收起：下次打开重新抓一次真实屏幕（旧图不跨次复用）。
                if (screenAttempted || screenBackdrop != null || screenJob != null) {
                    screenAttempted = false;
                    screenGen++;
                    screenBackdrop = null;
                    screenBackdropAt = 0;
                    screenJob = null;
                    screenJobGen = -1;
                }
                return;
            }
            if (!(mf >= 0.015f && mf <= 0.35f)) return;
            if (screenAttempted) {
                if (now - screenAttemptAt > SCREEN_OPEN_RESET_MS) {
                    // 兜底：QShadeBar 未在收起时调用 noteShade 的情况，避免后续打开永远不抓屏。
                    screenAttempted = false;
                    screenGen++;
                    screenBackdrop = null;
                    screenBackdropAt = 0;
                    screenJob = null;
                    screenJobGen = -1;
                } else {
                    return;
                }
            }
            if (now - screenFailAt < 1200L) return;
            screenAttempted = true;
            screenAttemptAt = now;
            screenFailAt = 0;
            final int gen = screenGen;
            screenJobGen = gen;
            try {
                screenJob = screenExec.submit(() -> {
                    try {
                        return captureScreenSmall();
                    } catch (Throwable t) {
                        if (t instanceof Exception) throw (Exception) t;
                        throw new RuntimeException(t);
                    }
                });
                logRate("note-shade", "noteShade mf=" + (Math.round(mf * 100f) / 100f)
                        + " -> screen capture");
            } catch (Throwable t) {
                screenJob = null;
                screenJobGen = -1;
                screenFailAt = now;
                logRate("backdrop-screen-err", "backdrop screen err submit " + brief(t));
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 消费/等待早期截屏任务（主线程最多等 {@link #SCREEN_WAIT_MS} ms）。
     * 成功存到 screenBackdrop；失败/超时/过期返回 null，由 captureBackdrop 回退壁纸。
     */
    private Bitmap awaitScreenBackdrop(long now) {
        Future<Bitmap> f = screenJob;
        if (f == null) return null;
        int gen = screenJobGen;
        try {
            Bitmap b;
            if (f.isDone()) {
                b = f.get();
            } else {
                b = f.get(SCREEN_WAIT_MS, TimeUnit.MILLISECONDS);
            }
            if (b != null) {
                screenJob = null;
                screenJobGen = -1;
                if (gen == screenGen && screenAttempted) {
                    storeScreenBackdrop(b, now);
                    return b;
                }
                return null;
            }
            if (f.isDone()) {
                screenJob = null;
                screenJobGen = -1;
                screenFailAt = now;
                logRate("backdrop-screen-err", "backdrop screen err null");
            }
        } catch (TimeoutException te) {
            // 截屏还在进行，保持 screenJob 供下次（或下次打开）消费；本次先回退壁纸。
            return null;
        } catch (Throwable t) {
            screenJob = null;
            screenJobGen = -1;
            screenFailAt = now;
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            logRate("backdrop-screen-err", "backdrop screen err " + brief(cause));
        }
        return null;
    }

    private void storeScreenBackdrop(Bitmap b, long now) {
        screenBackdrop = b;
        screenBackdropAt = now;
        screenFailAt = 0;
        logRate("backdrop-src-screen", "backdrop src=screen " + b.getWidth() + "x" + b.getHeight());
    }

    /** 工作线程：把全屏截屏降到 160 宽（保持屏幕比例）后返回；异常由主线程记日志。 */
    private Bitmap captureScreenSmall() throws Throwable {
        Bitmap raw = captureScreenRaw();
        if (raw == null) return null;
        try {
            int sw = raw.getWidth();
            int sh = raw.getHeight();
            if (sw <= 0 || sh <= 0) {
                try { raw.recycle(); } catch (Throwable ignored) {
                }
                return null;
            }
            int bw = Math.min(SCREEN_BASE_W, sw);
            int bh = Math.max(1, Math.round(bw * (float) sh / (float) sw));
            Bitmap out = Bitmap.createScaledBitmap(raw, bw, bh, true);
            if (out != raw) {
                try { raw.recycle(); } catch (Throwable ignored) {
                }
            }
            return out;
        } catch (Throwable t) {
            try { raw.recycle(); } catch (Throwable ignored) {
            }
            throw t;
        }
    }

    /**
     * v4.38：同步截当前屏幕（全屏 raw）。在工作线程调用。
     * 首选 SystemUI 的 ImageCaptureImpl.captureDisplay(int, null)（它内部走 IWindowManager +
     * ScreenCaptureInternal.createSyncCaptureListener，SystemUI 有 READ_FRAME_BUFFER/CAPTURE_BLACKOUT_CONTENT）；
     * 失败再直接反射 ScreenCaptureInternal 链路。都需要 hidden `WindowManagerGlobal.getWindowManagerService()`。
     */
    private Bitmap captureScreenRaw() throws Throwable {
        Object iwm = windowManagerService();
        if (iwm == null) throw new IllegalStateException("IWindowManager null");
        Throwable first = null;
        try {
            ClassLoader cl = c != null ? c.getClassLoader() : null;
            if (cl == null) cl = IosCC.class.getClassLoader();
            Class<?> ic;
            try {
                ic = Class.forName("com.android.systemui.screenshot.ImageCaptureImpl", false, cl);
            } catch (Throwable t) {
                ic = Class.forName("com.android.systemui.screenshot.ImageCaptureImpl");
            }
            Constructor<?> ctor = null;
            for (Constructor<?> k : ic.getDeclaredConstructors()) {
                if (k.getParameterCount() == 2) {
                    ctor = k;
                    break;
                }
            }
            if (ctor == null) throw new NoSuchMethodException("ImageCaptureImpl ctor");
            ctor.setAccessible(true);
            // 第二参是 CoroutineDispatcher，但 captureDisplay 同步路径不用它；传 null。
            Object inst = ctor.newInstance(iwm, null);
            Method m = ic.getMethod("captureDisplay", int.class, Rect.class);
            m.setAccessible(true);
            Object r = m.invoke(inst, Integer.valueOf(Display.DEFAULT_DISPLAY), null);
            if (r instanceof Bitmap) return (Bitmap) r;
            if (r == null) first = new IllegalStateException("captureDisplay null");
        } catch (Throwable t) {
            first = t;
        }
        try {
            Bitmap b = captureScreenRawDirect(iwm);
            if (b != null) return b;
        } catch (Throwable t) {
            if (first == null) first = t;
        }
        if (first != null) throw first;
        return null;
    }

    /** 兜底：直接走 IWindowManager.captureDisplay + ScreenCaptureInternal 同步 listener。 */
    private Bitmap captureScreenRawDirect(Object iwm) throws Throwable {
        Class<?> sci = Class.forName("android.window.ScreenCaptureInternal");
        Object listener = sci.getMethod("createSyncCaptureListener").invoke(null);
        if (listener == null) return null;
        Class<?> builderCls = Class.forName("android.window.ScreenCaptureInternal$CaptureArgs$Builder");
        Object builder = builderCls.getDeclaredConstructor().newInstance();
        Object args = builderCls.getMethod("build").invoke(builder);
        Class<?> argsCls = Class.forName("android.window.ScreenCaptureInternal$CaptureArgs");
        Class<?> listenerCls = Class.forName("android.window.ScreenCaptureInternal$ScreenCaptureListener");
        Method cap = Class.forName("android.view.IWindowManager")
                .getMethod("captureDisplay", int.class, argsCls, listenerCls);
        cap.setAccessible(true);
        cap.invoke(iwm, Integer.valueOf(Display.DEFAULT_DISPLAY), args, listener);
        Object buffer = listener.getClass().getMethod("getBuffer").invoke(listener);
        if (buffer == null) return null;
        Method asBitmap = buffer.getClass().getMethod("asBitmap");
        asBitmap.setAccessible(true);
        Object b = asBitmap.invoke(buffer);
        return b instanceof Bitmap ? (Bitmap) b : null;
    }

    private static Object windowManagerService() throws Throwable {
        Object cached = sWindowManager;
        if (cached != null) return cached;
        Throwable first = null;
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Method gm = wmg.getMethod("getWindowManagerService");
            gm.setAccessible(true);
            Object r = gm.invoke(null);
            if (r != null) {
                sWindowManager = r;
                return r;
            }
        } catch (Throwable t) {
            first = t;
        }
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method gs = sm.getMethod("getService", String.class);
            gs.setAccessible(true);
            Object binder = gs.invoke(null, "window");
            if (binder != null) {
                Class<?> stub = Class.forName("android.view.IWindowManager$Stub");
                Method as = stub.getMethod("asInterface", Class.forName("android.os.IBinder"));
                as.setAccessible(true);
                Object r = as.invoke(null, binder);
                if (r != null) {
                    sWindowManager = r;
                    return r;
                }
            }
        } catch (Throwable t) {
            if (first == null) first = t;
        }
        if (first != null) throw first;
        throw new IllegalStateException("IWindowManager unavailable");
    }

    private static String brief(Throwable t) {
        if (t == null) return "null";
        String m = t.getMessage();
        if (m == null) m = "";
        if (m.length() > 80) m = m.substring(0, 80);
        return t.getClass().getSimpleName() + (m.isEmpty() ? "" : ":" + m);
    }

    private void prewarmBackdrop() {
        try {
            long now = SystemClock.uptimeMillis();
            if (backdropBase != null && !backdropBase.isRecycled() && now - backdropBaseAt < BACKDROP_CACHE_MS) return;
            Future<Bitmap> f = backdropJob;
            if (f != null) {
                if (!f.isDone()) return;
                try {
                    Bitmap b = f.get();
                    if (b != null) {
                        storeBackdropBase(b, now);
                        return;
                    }
                } catch (Throwable ignored) {
                }
                backdropJob = null;
                backdropFailAt = now;
                return;
            }
            if (now - backdropFailAt < BACKDROP_CACHE_MS) return;
            backdropJob = backdropExec.submit(this::loadWallpaperBackdropBase);
        } catch (Throwable t) {
            logRate("backdrop", "prewarm err " + t);
        }
    }

    private Bitmap waitBackdropBase(long now) {
        Future<Bitmap> f = backdropJob;
        if (f != null && f.isDone()) {
            try {
                Bitmap b = f.get();
                if (b != null) {
                    storeBackdropBase(b, now);
                    return b;
                }
            } catch (Throwable ignored) {
            }
            f = null;
            backdropJob = null;
            backdropFailAt = now;
            return null;
        }
        if (now - backdropFailAt < BACKDROP_CACHE_MS) return null;
        if (f == null) {
            try {
                f = backdropExec.submit(this::loadWallpaperBackdropBase);
                backdropJob = f;
            } catch (Throwable t) {
                backdropFailAt = now;
                logRate("backdrop", "submit err " + t);
                return null;
            }
        }
        try {
            Bitmap b = f.get(BACKDROP_WAIT_MS, TimeUnit.MILLISECONDS);
            if (b != null) {
                storeBackdropBase(b, now);
                return b;
            }
            backdropJob = null;
            backdropFailAt = now;
            logRate("backdrop", "wallpaper empty");
            return null;
        } catch (TimeoutException te) {
            logRate("backdrop", "wallpaper load timeout");
            return null;
        } catch (Throwable t) {
            backdropFailAt = now;
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            logRate("backdrop", "wallpaper load err " + cause);
            return null;
        }
    }

    private void storeBackdropBase(Bitmap b, long now) {
        backdropBase = b;
        backdropBaseAt = now;
        backdropOut = null;
        backdropOutW = 0;
        backdropOutAt = 0;
        backdropFailAt = 0;
        backdropJob = null;
        if (!backdropOkLogged) {
            backdropOkLogged = true;
            logRate("backdrop-ok", "backdrop src=wallpaper " + b.getWidth() + "x" + b.getHeight());
        }
    }

    /** 工作线程：读系统壁纸并裁成屏幕比例；不写共享状态、不记日志（由主线程处理失败）。 */
    private Bitmap loadWallpaperBackdropBase() {
        try {
            WallpaperManager wm = WallpaperManager.getInstance(c);
            if (wm == null) return null;
            Drawable d = null;
            try {
                d = wm.getDrawable();
            } catch (Throwable ignored) {
            }
            if (d == null) {
                try {
                    d = wm.peekDrawable();
                } catch (Throwable ignored) {
                }
            }
            if (d == null) return null;
            int sw = 0;
            int sh = 0;
            try {
                DisplayManager dm = (DisplayManager) c.getSystemService(Context.DISPLAY_SERVICE);
                Display disp = dm == null ? null : dm.getDisplay(Display.DEFAULT_DISPLAY);
                if (disp != null) {
                    DisplayMetrics m = new DisplayMetrics();
                    disp.getRealMetrics(m);
                    sw = m.widthPixels;
                    sh = m.heightPixels;
                }
            } catch (Throwable ignored) {
            }
            if (sw <= 0 || sh <= 0) {
                try {
                    DisplayMetrics m = c.getResources().getDisplayMetrics();
                    sw = m.widthPixels;
                    sh = m.heightPixels;
                } catch (Throwable ignored) {
                }
            }
            if (sw <= 0 || sh <= 0) {
                sw = 1080;
                sh = 2400;
            }
            int bw = Math.min(BACKDROP_BASE_W, Math.max(1, sw));
            int bh = Math.max(1, Math.round(bw * (float) sh / (float) sw));
            if (bh > bw * 4) bh = bw * 4;
            Bitmap out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(out);
            int dw = d.getIntrinsicWidth();
            int dh = d.getIntrinsicHeight();
            if (dw <= 0 || dh <= 0) {
                dw = sw;
                dh = sh;
            }
            // 中心裁切铺满（保持屏幕宽高比）。
            float scale = Math.max((float) bw / (float) dw, (float) bh / (float) dh);
            float tx = (bw - dw * scale) / 2f;
            float ty = (bh - dh * scale) / 2f;
            cv.save();
            cv.translate(tx, ty);
            cv.scale(scale, scale);
            d.setBounds(0, 0, dw, dh);
            d.draw(cv);
            cv.restore();
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------- getters ----------------
    boolean wifiOn() { return wifiOn; }
    boolean wifiConnected() { return wifiConnected; }
    String wifiName() { return wifiName; }
    boolean airplaneOn() { return airplaneOn; }
    boolean bluetoothOn() { return btOn; }
    boolean bluetoothConnected() { return btConnected; }
    boolean mobileDataOn() { return mobileDataOn; }
    boolean hotspotOn() { return hotspotOn; }
    boolean dndOn() { return dndOn; }
    int ringerMode() { return ringer; }
    boolean rotationLocked() { return rotationLocked; }
    boolean lowPowerOn() { return lowPowerOn; }
    boolean flashlightOn() { return flashOn; }
    boolean mediaAvailable() { return mediaAvailable; }
    boolean mediaPlaying() { return mediaPlaying; }
    String mediaTitle() { return mediaTitle; }
    String mediaArtist() { return mediaArtist; }
    Bitmap mediaArtwork() { return mediaArt; }
    int brightness() { return brightness; }
    boolean autoBrightness() { return autoBrightness; }
    int volume() { return volume; }

    // ---------------- actions ----------------
    private void later() {
        main.postDelayed(() -> {
            if (started) {
                try { refreshNow(true); } catch (Throwable ignored) {}
            }
        }, 350L);
    }

    void toggleWifi() {
        try {
            WifiManager wm = (WifiManager) c.getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return;
            boolean ok = wm.setWifiEnabled(!wm.isWifiEnabled());
            logRate("wifi-t", "toggle wifi -> " + ok);
            later();
        } catch (Throwable t) {
            logRate("wifi-t", "toggle wifi err " + t);
        }
    }

    void toggleAirplane() {
        try {
            int cur = Settings.Global.getInt(c.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0);
            int nv = cur == 0 ? 1 : 0;
            boolean ok = Settings.Global.putInt(c.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, nv);
            Intent i = new Intent(Intent.ACTION_AIRPLANE_MODE_CHANGED);
            i.putExtra("state", nv != 0);
            c.sendBroadcast(i);
            logRate("air-t", "toggle airplane -> " + nv + " put=" + ok);
            later();
        } catch (Throwable t) {
            logRate("air-t", "toggle airplane err " + t);
        }
    }

    void toggleBluetooth() {
        try {
            BluetoothManager bm = (BluetoothManager) c.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ba = bm == null ? null : bm.getAdapter();
            if (ba == null) return;
            boolean target = !ba.isEnabled();
            boolean ok;
            if (target) ok = ba.enable(); else ok = ba.disable();
            logRate("bt-t", "toggle bt -> " + target + " ok=" + ok);
            if (!ok) {
                toast("蓝牙开关未生效，可在设置中开启");
                openSettings(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
            }
            later();
        } catch (Throwable t) {
            logRate("bt-t", "toggle bluetooth err " + t);
            toast("蓝牙开关失败：" + t.getClass().getSimpleName());
            openSettings(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        }
    }

    private int defaultDataSub() {
        try {
            Class<?> sm = Class.forName("android.telephony.SubscriptionManager");
            Object v = sm.getMethod("getDefaultDataSubscriptionId").invoke(null);
            if (v instanceof Integer) return (Integer) v;
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private boolean readMobileData() {
        try {
            TelephonyManagerHolder h = telephony();
            if (h.tm == null) return false;
            try {
                Method m = h.tm.getClass().getMethod("isDataEnabled");
                Object v = m.invoke(h.tm);
                if (v instanceof Boolean) return (Boolean) v;
            } catch (Throwable ignored) {
            }
            return Settings.Global.getInt(c.getContentResolver(), "mobile_data", 0) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static final class TelephonyManagerHolder {
        Object tm;
    }

    private TelephonyManagerHolder telephony() {
        TelephonyManagerHolder h = new TelephonyManagerHolder();
        try {
            Object tm = c.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm == null) return h;
            int sub = defaultDataSub();
            if (sub >= 0) {
                try {
                    Method m = tm.getClass().getMethod("createForSubscriptionId", int.class);
                    Object subTm = m.invoke(tm, sub);
                    if (subTm != null) tm = subTm;
                } catch (Throwable ignored) {
                }
            }
            h.tm = tm;
        } catch (Throwable ignored) {
        }
        return h;
    }

    void toggleMobileData() {
        try {
            TelephonyManagerHolder h = telephony();
            boolean target = !readMobileData();
            boolean done = false;
            if (h.tm != null) {
                try {
                    Method m = h.tm.getClass().getMethod("setDataEnabled", boolean.class);
                    m.invoke(h.tm, target);
                    done = true;
                    logRate("md-t", "toggle mobile -> " + target);
                } catch (Throwable t) {
                    logRate("md-t", "setDataEnabled err " + t);
                }
            }
            if (!done) {
                openSettings(new Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
            later();
        } catch (Throwable t) {
            logRate("md-t", "toggle mobile err " + t);
        }
    }

    private boolean readHotspot() {
        try {
            Object cm = c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Method m = cm.getClass().getMethod("getTetheredIfaces");
            Object v = m.invoke(cm);
            if (v instanceof String[]) return ((String[]) v).length > 0;
        } catch (Throwable ignored) {
        }
        return false;
    }

    void toggleHotspot() {
        try {
            boolean target = !readHotspot();
            boolean done = false;
            try {
                Object cm = c.getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    Class<?> cb = Class.forName("android.net.ConnectivityManager$OnStartTetheringCallback");
                    Method m = cm.getClass().getMethod("startTethering", int.class, boolean.class, cb, Handler.class);
                    // OnStartTetheringCallback is an abstract class: can't Proxy; try no-op allocate through Unsafe.
                    Object inst = newTetheringCallback(cb);
                    if (inst != null) {
                        if (target) {
                            m.invoke(cm, 0, false, inst, main);
                        } else {
                            Method sm = cm.getClass().getMethod("stopTethering", int.class);
                            sm.invoke(cm, 0);
                        }
                        done = true;
                        logRate("hs-t", "tether -> " + target);
                    }
                }
            } catch (Throwable t) {
                logRate("hs-t", "tether err " + t);
            }
            if (!done) {
                toast("打开热点设置");
                openSettings(new Intent("android.settings.TETHER_SETTINGS")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                return;
            }
            later();
        } catch (Throwable t) {
            logRate("hs-t", "toggle hotspot err " + t);
        }
    }

    private Object newTetheringCallback(Class<?> cb) {
        try {
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field f = unsafeCls.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            Object unsafe = f.get(null);
            Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);
            return alloc.invoke(unsafe, cb);
        } catch (Throwable t) {
            logRate("unsafe", "tether cb alloc err " + t);
            return null;
        }
    }

    void toggleDnd() {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            boolean on = nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL;
            int f = on ? NotificationManager.INTERRUPTION_FILTER_ALL
                    : NotificationManager.INTERRUPTION_FILTER_PRIORITY;
            nm.setInterruptionFilter(f);
            logRate("dnd-t", "set filter " + f);
            later();
        } catch (Throwable t) {
            logRate("dnd-t", "toggle dnd err " + t);
            toast("勿扰模式切换失败");
        }
    }

    void toggleRinger() {
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int cur = am.getRingerMode();
            int next = cur == AudioManager.RINGER_MODE_NORMAL
                    ? AudioManager.RINGER_MODE_SILENT : AudioManager.RINGER_MODE_NORMAL;
            am.setRingerMode(next);
            logRate("ring-t", "set ringer " + next);
            later();
        } catch (Throwable t) {
            logRate("ring-t", "toggle ringer err " + t);
        }
    }

    void toggleRotationLock() {
        try {
            boolean locked = Settings.System.getInt(c.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 1) == 0;
            Settings.System.putInt(c.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, locked ? 1 : 0);
            logRate("rot-t", "rotation lock -> " + !locked);
            later();
        } catch (Throwable t) {
            logRate("rot-t", "toggle rotation err " + t);
        }
    }

    void toggleLowPower() {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            boolean target = !pm.isPowerSaveMode();
            boolean done = false;
            for (String mn : new String[]{"setPowerSaveModeEnabled", "setPowerSaveMode"}) {
                try {
                    Method m = pm.getClass().getMethod(mn, boolean.class);
                    m.invoke(pm, target);
                    done = true;
                    break;
                } catch (Throwable ignored) {
                }
            }
            if (!done) {
                try {
                    Settings.Global.putInt(c.getContentResolver(), "low_power", target ? 1 : 0);
                    done = true;
                } catch (Throwable ignored) {
                }
            }
            logRate("lp-t", "low power -> " + target + " ok=" + done);
            later();
        } catch (Throwable t) {
            logRate("lp-t", "toggle low power err " + t);
        }
    }

    private String findTorchId() {
        if (torchId != null) return torchId;
        try {
            CameraManager cm = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
            if (cm == null) return null;
            for (String id : cm.getCameraIdList()) {
                try {
                    CameraCharacteristics ch = cm.getCameraCharacteristics(id);
                    Boolean fl = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                    Integer face = ch.get(CameraCharacteristics.LENS_FACING);
                    if (fl != null && fl && (face == null || face != CameraCharacteristics.LENS_FACING_FRONT)) {
                        torchId = id;
                        return id;
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable t) {
            logRate("torch-id", "torch id err " + t);
        }
        return null;
    }

    void toggleFlashlight() {
        try {
            CameraManager cm = (CameraManager) c.getSystemService(Context.CAMERA_SERVICE);
            String id = findTorchId();
            if (cm == null || id == null) {
                toast("未找到闪光灯");
                return;
            }
            boolean target = !flashOn;
            cm.setTorchMode(id, target);
            flashOn = target;
            logRate("torch-t", "torch -> " + target + " id=" + id);
            later();
        } catch (Throwable t) {
            logRate("torch-t", "torch err " + t);
            toast("手电筒不可用");
        }
    }

    private int readBrightnessPct() {
        try {
            int cur = Settings.System.getInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.max(0, Math.min(100, Math.round(cur * 100f / 255f)));
        } catch (Throwable t) {
            return -1;
        }
    }

    void setBrightness(int percent) {
        int p = Math.max(1, Math.min(100, percent));
        brightness = p;
        try {
            boolean ok = false;
            try {
                DisplayManager dm = (DisplayManager) c.getSystemService(Context.DISPLAY_SERVICE);
                if (dm != null) {
                    dm.setBrightness(Display.DEFAULT_DISPLAY, p, DisplayManager.BRIGHTNESS_UNIT_PERCENTAGE);
                    ok = true;
                }
            } catch (Throwable t) {
                logRate("br-t", "dm brightness err " + t);
            }
            try {
                Settings.System.putInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, Math.round(p * 255f / 100f));
            } catch (Throwable ignored) {
            }
            if (!ok) {
                // Settings 写入已作为兜底
            }
        } catch (Throwable t) {
            logRate("br-t", "set brightness err " + t);
        }
    }

    void setVolume(int percent) {
        int p = Math.max(0, Math.min(100, percent));
        volume = p;
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int idx = Math.round(p * max / 100f);
            am.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0);
        } catch (Throwable t) {
            logRate("vol-t", "set volume err " + t);
        }
    }

    // ---------------- media ----------------
    private boolean readMedia() {
        boolean changed = false;
        try {
            MediaSessionManager msm = (MediaSessionManager) c.getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (msm == null) {
                if (mediaAvailable || mediaCtl != null) {
                    mediaAvailable = false; mediaPlaying = false; mediaCtl = null;
                    mediaTitle = ""; mediaArtist = ""; mediaArt = null; lastTrackKey = "";
                    return true;
                }
                return false;
            }
            List<MediaController> list = null;
            try {
                list = msm.getActiveSessions(null);
            } catch (Throwable t) {
                logRate("media-sess", "getActiveSessions err " + t);
                return false;
            }
            MediaController mc = mediaPick.pick(list);
            if (mc == null) {
                if (mediaAvailable || mediaCtl != null) {
                    mediaAvailable = false; mediaPlaying = false; mediaCtl = null;
                    mediaTitle = ""; mediaArtist = ""; mediaArt = null; lastTrackKey = "";
                    return true;
                }
                return false;
            }
            mediaCtl = mc;
            PlaybackState ps = null;
            MediaMetadata md = null;
            try { ps = mc.getPlaybackState(); } catch (Throwable ignored) {}
            try { md = mc.getMetadata(); } catch (Throwable ignored) {}
            boolean playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
            String title = md == null ? null : md.getString(MediaMetadata.METADATA_KEY_TITLE);
            String artist = md == null ? null : md.getString(MediaMetadata.METADATA_KEY_ARTIST);
            if ((title == null || title.trim().isEmpty()) && md != null) {
                title = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
            }
            if ((artist == null || artist.trim().isEmpty()) && md != null) {
                artist = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
            }
            boolean avail = md != null && ((title != null && !title.trim().isEmpty()) || ps != null);
            String nt = title == null ? "" : title;
            String na = artist == null ? "" : artist;
            if (mediaAvailable != avail) { mediaAvailable = avail; changed = true; }
            if (mediaPlaying != playing) { mediaPlaying = playing; changed = true; }
            if (!nt.equals(mediaTitle)) { mediaTitle = nt; changed = true; }
            if (!na.equals(mediaArtist)) { mediaArtist = na; changed = true; }
            String key = (mc.getPackageName() == null ? "" : mc.getPackageName()) + "|" + nt + "|" + na;
            if (!key.equals(lastTrackKey)) {
                lastTrackKey = key;
                Bitmap art = decodeArt(md);
                if (art != null) {
                    mediaArt = art;
                    changed = true;
                } else if (!avail || !nt.isEmpty()) {
                    // 同一首歌可能先无封面后有封面：仅在 key 变化时尝试；无封面清掉旧封面
                    if (mediaArt != null) { mediaArt = null; changed = true; }
                }
            }
        } catch (Throwable t) {
            logRate("media-r", "media read err " + t);
        }
        return changed;
    }

    private Bitmap decodeArt(MediaMetadata md) {
        if (md == null) return null;
        try {
            Bitmap b = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (b == null) b = md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
            if (b == null) return null;
            int max = 320;
            if (b.getWidth() > max || b.getHeight() > max) {
                float s = Math.min(max / (float) b.getWidth(), max / (float) b.getHeight());
                int w = Math.max(1, Math.round(b.getWidth() * s));
                int h = Math.max(1, Math.round(b.getHeight() * s));
                try {
                    return Bitmap.createScaledBitmap(b, w, h, true);
                } catch (Throwable ignored) {
                }
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    void mediaPlayPause() {
        try {
            MediaController mc = mediaCtl;
            if (mc == null) return;
            MediaController.TransportControls tc = mc.getTransportControls();
            if (tc == null) return;
            if (mediaPlaying) tc.pause(); else tc.play();
            later();
        } catch (Throwable t) {
            logRate("media-t", "playpause err " + t);
        }
    }

    void mediaNext() {
        try {
            MediaController mc = mediaCtl;
            if (mc != null && mc.getTransportControls() != null) {
                mc.getTransportControls().skipToNext();
                later();
            }
        } catch (Throwable t) {
            logRate("media-t", "next err " + t);
        }
    }

    void mediaPrevious() {
        try {
            MediaController mc = mediaCtl;
            if (mc != null && mc.getTransportControls() != null) {
                mc.getTransportControls().skipToPrevious();
                later();
            }
        } catch (Throwable t) {
            logRate("media-t", "prev err " + t);
        }
    }

    // ---------------- misc actions ----------------
    void collapse() {
        try {
            boolean ok = false;
            try {
                ok = QShadeBar.collapseNow();
                if (ok) logRate("collapse", "collapse via shadeController");
            } catch (Throwable t) {
                logRate("collapse", "shadeController err " + t);
            }
            if (!ok) try {
                StatusBarManager sbm = c.getSystemService(StatusBarManager.class);
                if (sbm != null) {
                    try {
                        Method m = sbm.getClass().getMethod("collapsePanels");
                        m.setAccessible(true);
                        m.invoke(sbm);
                        ok = true;
                    } catch (Throwable t) {
                        logRate("collapse", "collapsePanels err " + t);
                    }
                }
            } catch (Throwable ignored) {
            }
            if (!ok) {
                try {
                    Intent i = new Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS);
                    i.setPackage("android");
                    c.sendBroadcast(i);
                    ok = true;
                } catch (Throwable t) {
                    logRate("collapse", "close dialogs err " + t);
                }
            }
            logRate("collapse", "collapse ok=" + ok);
        } catch (Throwable t) {
            logRate("collapse", "collapse err " + t);
        }
    }

    private void openSettings(Intent intent) {
        try {
            if (intent == null) return;
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(intent);
        } catch (Throwable t) {
            logRate("open", "open settings err " + t + " " + intent);
        }
    }

    private void launchAfterCollapse(final Intent intent, final String label) {
        try {
            if (intent == null) return;
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            collapse();
            main.postDelayed(() -> {
                try {
                    c.startActivity(intent);
                } catch (Throwable t) {
                    logRate("open", "open " + label + " err " + t);
                    toast("打不开" + label);
                }
            }, 260L);
        } catch (Throwable t) {
            logRate("open", "launch " + label + " err " + t);
        }
    }

    void openTimer() {
        try {
            Intent i = new Intent(AlarmClock.ACTION_SHOW_TIMERS);
            if (i.resolveActivity(c.getPackageManager()) == null) {
                i = new Intent(AlarmClock.ACTION_SHOW_ALARMS);
            }
            launchAfterCollapse(i, "时钟");
        } catch (Throwable t) {
            logRate("open", "timer err " + t);
        }
    }

    void openCalculator() {
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_APP_CALCULATOR);
            Intent launch = null;
            try {
                launch = c.getPackageManager().getLaunchIntentForPackage("com.vivo.calculator");
            } catch (Throwable ignored) {
            }
            if (launch != null) i = launch;
            launchAfterCollapse(i, "计算器");
        } catch (Throwable t) {
            logRate("open", "calculator err " + t);
        }
    }

    void openCamera() {
        try {
            Intent i = new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA);
            launchAfterCollapse(i, "相机");
        } catch (Throwable t) {
            logRate("open", "camera err " + t);
        }
    }

    void toggleScreenMirroring() {
        openMirroring();
    }

    void openMirroring() {
        try {
            Intent i = new Intent("android.settings.CAST_SETTINGS");
            if (i.resolveActivity(c.getPackageManager()) == null) {
                i = new Intent(Settings.ACTION_WIRELESS_SETTINGS);
            }
            launchAfterCollapse(i, "投屏");
        } catch (Throwable t) {
            logRate("open", "mirroring err " + t);
        }
    }

    void openRecorder() {
        try {
            Intent best = null;
            PackageManager pm = c.getPackageManager();
            String[] cands = {"com.vivo.screenrecorder", "com.vivo.screenrecord", "com.vivo.recorder",
                    "com.android.screenrecord", "com.coloros.screenrecorder", "com.oplus.screenrecorder"};
            for (String p : cands) {
                try {
                    Intent li = pm.getLaunchIntentForPackage(p);
                    if (li != null) { best = li; break; }
                } catch (Throwable ignored) {
                }
            }
            if (best == null) {
                try {
                    List<android.content.pm.ApplicationInfo> apps = pm.getInstalledApplications(0);
                    for (android.content.pm.ApplicationInfo ai : apps) {
                        String pn = ai.packageName == null ? "" : ai.packageName.toLowerCase();
                        if (pn.contains("screenrecord") || pn.contains("screenrecorder")) {
                            Intent li = pm.getLaunchIntentForPackage(ai.packageName);
                            if (li != null) { best = li; break; }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (best == null) {
                toast("未找到系统录屏入口");
                logRate("open", "recorder not found");
                return;
            }
            launchAfterCollapse(best, "录屏");
        } catch (Throwable t) {
            logRate("open", "recorder err " + t);
        }
    }

    void openVosSettings() {
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName("com.vos.iosbar", "com.vos.iosbar.SettingsActivity"));
            launchAfterCollapse(i, "Vos 设置");
        } catch (Throwable t) {
            logRate("open", "vos settings err " + t);
        }
    }

    // ---------------- v4.34 统一仿 iOS 控制中心（顶部日期/运营商/状态、玻璃背景、更多开关） ----------------
    /** 顶部左侧日期，如 "12/23 周三 冬月十五"。 */
    String dateHeader() {
        String s = dateHeaderText;
        if (s == null || s.isEmpty()) {
            try {
                s = computeDateHeader();
                dateHeaderText = s;
            } catch (Throwable t) {
                s = "";
            }
        }
        return s == null ? "" : s;
    }
    /** 顶部右侧运营商，如 "中国联通HD"。 */
    String carrierLabel() { return carrier == null ? "" : carrier; }
    int batteryPercent() { return batteryPct; }
    boolean batteryCharging() { return batteryCharging; }
    /** 0..4 信号格（数据卡优先）。 */
    int signalLevel() { return signalBars; }
    /** 0..3 WiFi 格。 */
    int wifiLevel() { return wifiBars; }
    /** 已连接蓝牙设备名，未知/未连接返回 ""。 */
    String bluetoothName() { return btName == null ? "" : btName; }
    /** 自动亮度开关（玻璃控制中心的太阳 A 圆钮）。 */
    void toggleAutoBrightness() {
        try {
            int mode = Settings.System.getInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, 0);
            boolean target = mode != Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC;
            boolean ok = Settings.System.putInt(c.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE,
                    target ? Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC : Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            if (ok) {
                logRate("auto-br", "auto brightness -> " + target);
            } else {
                logRate("auto-br", "auto brightness write false");
                toast("无法切换自动亮度");
            }
        } catch (Throwable t) {
            logRate("auto-br", "auto brightness err " + t);
            toast("无法切换自动亮度");
        }
        later();
    }
    /** v4.38 Alone 深色/对比圆钮：best-effort 切换系统深色模式（UiModeManager），失败 toast。 */
    void toggleDarkMode() {
        try {
            boolean dark = false;
            try {
                dark = (c.getResources().getConfiguration().uiMode
                        & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                        == android.content.res.Configuration.UI_MODE_NIGHT_YES;
            } catch (Throwable ignored) {
            }
            boolean target = !dark;
            Object um = c.getSystemService(Context.UI_MODE_SERVICE);
            if (um == null) {
                logRate("dark-mode", "no UiModeManager");
                toast("无法切换深色模式");
                return;
            }
            try {
                Method m = um.getClass().getMethod("setApplicationNightMode", int.class);
                m.invoke(um, target ? 2 : 1); // MODE_NIGHT_YES=2 / NO=1
                logRate("dark-mode", "setApplicationNightMode -> " + target);
                later();
                return;
            } catch (Throwable t) {
                logRate("dark-mode", "setApplicationNightMode fail " + t.getClass().getSimpleName());
            }
            try {
                Method m = um.getClass().getMethod("setNightMode", int.class);
                m.invoke(um, target ? 2 : 1);
                logRate("dark-mode", "setNightMode -> " + target);
                later();
                return;
            } catch (Throwable t) {
                logRate("dark-mode", "setNightMode fail " + t.getClass().getSimpleName());
            }
            toast("无法切换深色模式");
        } catch (Throwable t) {
            logRate("dark-mode", "toggle err " + t);
            toast("无法切换深色模式");
        }
    }

    /** 电源键（顶部右侧 ⏻）：打开系统电源菜单。 */
    void showPowerMenu() {
        try {
            StatusBarManager sbm = (StatusBarManager) c.getSystemService(Context.STATUS_BAR_SERVICE);
            if (sbm == null) {
                logRate("power", "showPowerMenu no statusbar service");
                toast("无法打开电源菜单");
                return;
            }
            Executor exec = c.getMainExecutor();
            if (exec == null) exec = command -> main.post(command);
            sbm.showPowerMenu(exec, new OutcomeReceiver<Integer, Throwable>() {
                @Override public void onResult(Integer result) {
                    try {
                        logRate("power", "powerMenu result=" + result);
                    } catch (Throwable ignored) {
                    }
                }

                @Override public void onError(Throwable error) {
                    try {
                        logRate("power", "powerMenu err " + error);
                    } catch (Throwable ignored) {
                    }
                    toast("无法打开电源菜单");
                }
            });
            logRate("power", "powerMenu requested");
        } catch (Throwable t) {
            logRate("power", "powerMenu fail " + t);
            toast("无法打开电源菜单");
        }
    }
    /** 供控制中心背景做毛玻璃：返回当前屏幕（或壁纸）的降采样位图；失败返回 null。 */
    Bitmap captureBackdrop(int maxWidth) {
        try {
            int want = maxWidth <= 0 ? BACKDROP_BASE_W : Math.min(maxWidth, 2048);
            long now = SystemClock.uptimeMillis();
            // v4.38：优先返回早期屏幕截屏（Alone 的真实桌面/屏幕模糊底）。
            Bitmap screen = screenBackdrop;
            if (screen != null && (screen.isRecycled() || now - screenBackdropAt >= SCREEN_CACHE_MS)) {
                screenBackdrop = null;
                screenBackdropAt = 0;
                screen = null;
            }
            if (screen == null) screen = awaitScreenBackdrop(now);
            if (screen != null && !screen.isRecycled()) {
                int sw = screen.getWidth();
                if (sw > 0 && sw <= want) return screen;
                if (sw > 0) {
                    int sh = Math.max(1, Math.round(screen.getHeight() * (float) want / (float) sw));
                    Bitmap sOut = Bitmap.createScaledBitmap(screen, want, sh, true);
                    if (sOut != null) return sOut;
                }
            }
            // 兜底：壁纸
            Bitmap base = backdropBase;
            boolean baseFresh = base != null && !base.isRecycled() && now - backdropBaseAt < BACKDROP_CACHE_MS;
            Bitmap out = backdropOut;
            if (out != null && !out.isRecycled() && backdropOutW <= want
                    && now - backdropOutAt < BACKDROP_CACHE_MS) {
                if (!baseFresh) prewarmBackdrop();
                return out;
            }
            if (!baseFresh) {
                if (base == null || base.isRecycled()) {
                    base = waitBackdropBase(now);
                    if (base == null || base.isRecycled()) {
                        logRate("backdrop-null", "backdrop src=null");
                        return null;
                    }
                } else {
                    // 过期缓存先照常返回（避免掉帧），同时后台刷新；下次拿到新壁纸。
                    prewarmBackdrop();
                    Bitmap nb = backdropBase;
                    if (nb != null && !nb.isRecycled()) base = nb;
                }
            }
            if (base == null || base.isRecycled()) {
                logRate("backdrop-null", "backdrop src=null");
                return null;
            }
            int bw = base.getWidth();
            if (bw <= want) {
                backdropOut = base;
                backdropOutW = bw;
                backdropOutAt = now;
                return base;
            }
            int bh = Math.max(1, Math.round(base.getHeight() * (float) want / (float) bw));
            out = Bitmap.createScaledBitmap(base, want, bh, true);
            if (out == null) return null;
            backdropOut = out;
            backdropOutW = want;
            backdropOutAt = now;
            return out;
        } catch (Throwable t) {
            logRate("backdrop", "capture err " + t);
            logRate("backdrop-null", "backdrop src=null");
            return null;
        }
    }
}
