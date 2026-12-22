package com.vos.iosbar

import android.app.Activity
import android.os.Bundle
import android.util.Log

/**
 * 七合一编辑器宿主（参考控制中心）。
 *
 * 参考 APK 的编辑器在 classes2.dex（com.doubao.hidecelltype.SevenEditor），不在编译 classpath，
 * 因此用反射调用它的 **private static** `open(Activity)`：
 *   - 它会把当前 Activity 的 contentView 换成自己的编辑器（无 ActionBar，页面自绘标题/返回）；
 *   - 「保存」和「返回」都会调用 `Activity.recreate()`：重建出的新实例应当直接 finish() 回到设置页，
 *     而不是再次打开编辑器。判断用两条保险：
 *       1) savedInstanceState != null（系统在 recreate 前回调 onSaveInstanceState 时）；
 *       2) Intent 里我们首次打开时写入的 RELAUNCH extra（recreate 复用同一个 Intent）。
 *   - 系统返回键/手势：默认 finish()，同样回到设置页；
 *   - 旋转等常见配置变化由 Manifest 的 configChanges 吃掉，不触发重建。
 */
class CcEditorActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle("七合一编辑")
        val relaunchExtra = intent?.getBooleanExtra(KEY_RELAUNCH, false) == true
        if (savedInstanceState != null || relaunchExtra) {
            // 参考 SevenEditor 的「保存/返回」都走 recreate()，重建这一次就退出回到设置页
            Log.i(
                TAG,
                "cc editor relaunch detected (savedState=" + (savedInstanceState != null)
                    + ", relaunchExtra=" + relaunchExtra + ") -> finish back to settings",
            )
            finish()
            return
        }
        // 留给 recreate() 后的新实例判断；必须在调用参考 open() 之前写入
        try {
            intent?.putExtra(KEY_RELAUNCH, true)
        } catch (t: Throwable) {
            Log.w(TAG, "cc editor mark relaunch extra failed", t)
        }
        try {
            val c = Class.forName(EDITOR_CLASS)
            // 参考：private static void open(android.app.Activity)
            val m = c.getDeclaredMethod("open", Activity::class.java)
            m.isAccessible = true
            m.invoke(null, this)
            Log.i(TAG, "cc editor SevenEditor.open invoked")
        } catch (t: Throwable) {
            Log.w(TAG, "cc editor SevenEditor.open failed (class missing in classes2.dex?)", t)
            finish()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 仅作日志/双保险：saveState 时带个标记，方便确认 recreate 是否走了保存
        outState.putBoolean(KEY_RELAUNCH, true)
    }

    private companion object {
        private const val TAG = "iOSBar"
        private const val EDITOR_CLASS = "com.doubao.hidecelltype.SevenEditor"
        private const val KEY_RELAUNCH = "cc_editor_relaunch"
    }
}
