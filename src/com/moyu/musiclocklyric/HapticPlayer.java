package com.moyu.musiclocklyric;

import android.content.Context;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;

/** MusicLockLyric 2.1.1 震动反馈：1=系统轻震，2=软件特调双击脉冲。 */
public final class HapticPlayer {
    private static long lastMs;

    private HapticPlayer() {}

    public static void play(Context context, int strength) {
        int mode = XConfig.hapticMode;
        if (context == null || mode == 0) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastMs < 140) return;
        lastMs = now;
        try {
            VibratorManager vm = (VibratorManager) context.getSystemService("vibrator_manager");
            Vibrator v = vm != null ? vm.getDefaultVibrator() : null;
            if (v == null || !v.hasVibrator()) return;
            int s = Math.max(1, Math.min(3, strength));
            if (mode == 1) {
                v.vibrate(VibrationEffect.createOneShot((s << 2) + 12, s * 35 + 70));
            } else {
                long j = s;
                v.vibrate(VibrationEffect.createWaveform(
                        new long[]{0, (j << 1) + 10, 18, 6, (j << 3) + 26},
                        new int[]{0, s * 30 + 120, 0, s * 20 + 70, 0}, -1));
            }
        } catch (Throwable ignored) {
        }
    }
}
