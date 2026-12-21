package com.vos.iosbar;

import java.util.Locale;

/**
 * 网络标显示文字：只替换状态栏上看到的文字，不动系统网络识别。
 * 键留空 = 用系统识别的原文（5GA / 5G / 4G）；自定义最长 12 个字符。
 */
final class NetLabel {
    static final String KEY_5GA = "net_label_5ga";
    static final String KEY_5G = "net_label_5g";
    static final String KEY_4G = "net_label_4g";
    static final int MAX_LENGTH = 12;

    private NetLabel() {}

    /** 把原始网络标（5GA / 5G / 4G …）映射成用户设置的显示文字；未设置则回退原文。 */
    static String display(String raw) {
        String source = raw == null ? "" : raw.trim();
        if (source.isEmpty()) return "";
        String custom;
        switch (normalize(source)) {
            case "5GA":
                custom = clean(Conf.get(KEY_5GA, ""));
                break;
            case "5G":
            case "5G+":
                custom = clean(Conf.get(KEY_5G, ""));
                break;
            case "4G":
            case "4G+":
                custom = clean(Conf.get(KEY_4G, ""));
                break;
            default:
                return source;
        }
        return custom.isEmpty() ? source : custom;
    }

    /** 去空白和连字符、转大写：让 5G-A / 5g+ 这类写法都能归到对应档位。 */
    static String normalize(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || c == '-' || c == '\u2010' || c == '\u2011'
                    || c == '\u2012' || c == '\u2013' || c == '\u2014' || c == '\u2212') continue;
            sb.append(c);
        }
        return sb.toString().toUpperCase(Locale.ROOT);
    }

    /** 清洗用户输入：去掉控制符 / 换行，trim，最多 12 个字符。 */
    static String clean(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_LENGTH + 4));
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isISOControl(c)) continue;
            sb.append(c);
        }
        String s = sb.toString().trim();
        return s.length() > MAX_LENGTH ? s.substring(0, MAX_LENGTH).trim() : s;
    }
}
