package com.vos.iosbar

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle

/**
 * 控制中心定制（参考实现）的偏好读取提供者。
 *
 * 参考 `com.doubao.hidecelltype.Prefs` 会在被注入进程里通过
 * `ContentResolver.call(content://com.vos.iosbar.controlcenter.set, "get", ...)` 读取设置；
 * 这里用**本模块自己的类**（classes.dex）提供同样的 Bundle，读写本应用本地
 * `SharedPreferences("settings")`（与设置页/参考编辑器同一个文件），
 * 避免在应用进程启动时去实例化 classes2.dex 里的参考 Provider。
 */
class CcSettingsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != "get") return Bundle()
        val p = context?.getSharedPreferences("settings", Context.MODE_PRIVATE)
            ?: return Bundle()
        return Bundle().apply {
            putBoolean("qs_custom_v2", p.getBoolean("qs_custom_v2", true))
            putBoolean("qs_toolbar", p.getBoolean("qs_toolbar", true))
            putBoolean("qs_seven_on", p.getBoolean("qs_seven_on", true))
            putBoolean("ios_interaction", p.getBoolean("ios_interaction", true))
            putBoolean("music_card_custom", p.getBoolean("music_card_custom", false))
            putString("qs_seven_order", p.getString("qs_seven_order", "") ?: "")
            putString("qs_seven_disc_colors", p.getString("qs_seven_disc_colors", "") ?: "")
            putString("cc_style", p.getString("cc_style", "ios") ?: "ios")
            putString("cc_layout", p.getString("cc_layout", "alone") ?: "alone")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
