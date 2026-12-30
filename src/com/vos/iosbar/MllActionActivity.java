package com.vos.iosbar;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.moyu.musiclocklyric.Keys;

import java.util.HashMap;
import java.util.Map;

/** MusicLockLyric 2.1.1 自动化入口：musiclocklyric://action?cmd=...&value=... */
public class MllActionActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        final Uri uri = getIntent() != null ? getIntent().getData() : null;
        final Handler h = new Handler(Looper.getMainLooper());
        final boolean[] done = {false};
        Runnable finish = () -> { if (!done[0]) { done[0] = true; finish(); } };
        h.postDelayed(finish, 2500);
        if (uri == null) { toast("缺少 musiclocklyric://action 参数"); h.postDelayed(finish, 300); return; }
        final Map<String, Object> m = new HashMap<>();
        try {
            String cmd = uri.getQueryParameter("cmd");
            if (cmd == null) cmd = "";
            cmd = cmd.trim().toLowerCase();
            String v = uri.getQueryParameter("value");
            if (v == null) v = uri.getQueryParameter("on");
            switch (cmd) {
                case "enabled": case "show_lyric": case "blur_bg": case "online": case "word": case "bounce":
                case "glow": case "align": case "cover_accent": case "vinyl_dim": case "translate": case "translate_enabled": {
                    String k = cmd.equals("enabled") ? Keys.K_ENABLED : cmd.equals("show_lyric") ? Keys.K_SHOW_LYRIC
                            : cmd.equals("blur_bg") ? Keys.K_BLUR_BG : cmd.equals("online") ? Keys.K_ONLINE
                            : cmd.equals("word") ? Keys.K_WORD_BY_WORD : cmd.equals("bounce") ? Keys.K_BOUNCE
                            : cmd.equals("glow") ? Keys.K_GLOW : cmd.equals("align") ? Keys.K_ALIGN_CENTER
                            : cmd.equals("cover_accent") ? Keys.K_COVER_ACCENT : cmd.equals("vinyl_dim") ? Keys.K_VINYL_DIM_BG
                            : cmd.equals("translate") ? Keys.K_TRANSLATE_ENABLED : Keys.K_TRANSLATE_ENABLED;
                    m.put(k, Keys.str(Keys.parseBool(v, true)));
                    break;
                }
                case "bounce_mode": m.put(Keys.K_BOUNCE_MODE, v == null ? "apple" : v); break;
                case "layout": m.put(Keys.K_LAYOUT_STYLE, v == null ? "classic" : v); break;
                case "effect": m.put(Keys.K_SPECIAL_EFFECT, v == null ? "none" : v); break;
                case "theme": m.put(Keys.K_THEME_ID, v == null ? "apple" : v); break;
                case "accent": m.put(Keys.K_ACCENT_COLOR, v == null ? "FFFFFFFF" : v); break;
                case "lyric_blur": m.put(Keys.K_LYRIC_BLUR, String.valueOf(clamp(v, 0, 100, 55))); break;
                case "size": m.put(Keys.K_SIZE_SP, String.valueOf(clamp(v, 18, 36, 24))); break;
                case "top": m.put(Keys.K_TOP_PCT, String.valueOf(clamp(v, 18, 50, 20))); break;
                case "offset": case "set_offset": m.put(Keys.K_OFFSET_MS, String.valueOf(clamp(v, -2000, 2000, 0))); break;
                case "strength": m.put(Keys.K_EFFECT_STRENGTH, String.valueOf(clamp(v, 1, 3, 2))); break;
                case "dim": m.put(Keys.K_BG_DIM, String.valueOf(clamp(v, 0, 80, 32))); break;
                case "bg_strength": m.put(Keys.K_BG_STRENGTH, String.valueOf(clamp(v, 0, 100, 64))); break;
                case "haptic": m.put(Keys.K_HAPTIC_MODE, String.valueOf(clamp(v, 0, 2, 0))); break;
                case "anim": case "anim_strength": m.put(Keys.K_ANIM_STRENGTH, String.valueOf(clamp(v, 0, 2, 1))); break;
                case "effect_strength": m.put(Keys.K_EFFECT_STRENGTH, String.valueOf(clamp(v, 1, 3, 2))); break;
                default: toast("未知命令: " + cmd); h.postDelayed(finish, 300); return;
            }
        } catch (Throwable t) {
            toast("执行失败: " + t.getMessage()); h.postDelayed(finish, 300); return;
        }
        Remote.listen(() -> {
            try {
                Remote.putAllTyped(Keys.GROUP, m);
                toast("已执行");
            } catch (Throwable t) {
                toast("执行失败: " + t.getMessage());
            }
            h.postDelayed(finish, 300);
        });
    }

    private static int clamp(String v, int min, int max, int def) {
        try { int n = Integer.parseInt(v.trim()); return Math.max(min, Math.min(max, n)); } catch (Throwable t) { return def; }
    }

    private void toast(String s) {
        try { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) { }
    }
}
