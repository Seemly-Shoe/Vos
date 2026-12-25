package com.vos.iosbar;

/** Snapshot of everything the bar needs to draw. */
public final class StatusState {
    public String time = "9:41";
    public String date = "";
    public String netType = "";          // 当前数据卡制式：5GA / 5G / 4G / 3G / 2G（原始值，显示映射在绘制时做）
    public String carrier = "";
    public int battery = 100;
    public boolean charging = false;
    public boolean fastCharge = false;
    public boolean powerSave = false;
    public int ringer = 2;              // 0 silent, 1 vibrate, 2 normal
    public boolean alarm = false;
    public boolean headphones = false;
    public boolean headsetBt = false;
    public int headsetBattery = -1;
    public boolean rotationLocked = false;
    public boolean dnd = false;
    public boolean vpn = false;
    public boolean wifi = false;
    public boolean hotspot = false;        // v4.35 个人热点开启（WifiManager/tether/属性多级探测）
    public boolean locationActive = false; // 有应用正在使用定位时显示 iOS 定位箭头
    public boolean btOn = false;           // v4.37 蓝牙适配器开启（侧边蓝牙图标用）
    public boolean btConnected = false;    // v4.37 蓝牙有设备连接（音频/GATT 等）
    public String netSpeed = "";           // v4.37 实时网速文字，如 "0K/s"/"128K/s"/"1.2M/s"；未开启时 ""
    public int wifiLevel = 3;            // 1..3，按真实 RSSI 映射
    public int wifiRssi = -100;
    public boolean airplane = false;
    public boolean hasSim = false;
    public boolean mobileData = false;
    public int simCount = 0;             // 0..2
    public int[] signal = {0, 0};        // 每张卡 0..4
    public boolean[] simInService = {false, false};
    public String[] simType = {"", ""};
    public String[] simCarrier = {"", ""};
    public int dataSim = 0;              // 数据卡下标，用于对齐 5G 标签

    public void copyFrom(StatusState o) {
        time = o.time;
        date = o.date;
        netType = o.netType;
        carrier = o.carrier;
        battery = o.battery;
        charging = o.charging;
        fastCharge = o.fastCharge;
        powerSave = o.powerSave;
        wifi = o.wifi;
        hotspot = o.hotspot;
        locationActive = o.locationActive;
        btOn = o.btOn;
        btConnected = o.btConnected;
        netSpeed = o.netSpeed;
        wifiLevel = o.wifiLevel;
        wifiRssi = o.wifiRssi;
        airplane = o.airplane;
        hasSim = o.hasSim;
        mobileData = o.mobileData;
        simCount = o.simCount;
        signal = o.signal.clone();
        simInService = o.simInService.clone();
        simType = o.simType.clone();
        simCarrier = o.simCarrier.clone();
        dataSim = o.dataSim;
    }
}
