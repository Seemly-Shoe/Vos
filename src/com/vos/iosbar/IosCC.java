package com.vos.iosbar;

import android.app.NotificationManager;
import android.app.StatusBarManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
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
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.AlarmClock;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.Display;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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

    private final Context c;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MediaSessionPick mediaPick = new MediaSessionPick();
    private final Map<String, Long> logAt = new HashMap<>();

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
            c.registerReceiver(recv, f, Context.RECEIVER_NOT_EXPORTED);
            receiver = recv;
        } catch (Throwable t) {
            logRate("recv", "register recv err " + t);
        }
        registerTorch();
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
}
