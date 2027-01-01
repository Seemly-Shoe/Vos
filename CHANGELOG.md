# 更新日志

## v4.90

### 修复
- 打开 Vos 就弹「正在检查 root 权限…」加载弹窗：该弹窗被自动更新检查误触发；现在启动时自动检查/手动「检查更新」都不再弹加载框，只有检查结果（有新版本/已是最新/失败）才弹提示

## v4.89

### 修复
- 歌词上岛仍触发 SystemUI 被 “Too many Binders sent to SYSTEM” 杀掉：`LyricBridge` 改为事件驱动：
  - `OnActiveSessionsChangedListener` 监听活动会话
  - `MediaController.Callback` 接收元数据 / 播放状态变化
  - 只在换会话或 **每 5 秒兜底扫描** 时调用 `getActiveSessions` / `getMetadata` / `getPlaybackState`
  - 1 秒本地 tick 只推算歌词位置并发广播（换行/换歌/状态变化 + 3 秒心跳）
- 副作用：个别播放器拖动进度后不回调时，位置最多 5 秒后由兜底扫描校正；换歌/暂停/继续走 Callback 实时更新

## v4.88

### 修复
- 歌词上岛仍偶发 SystemUI 重启/黑屏：`LyricBridge` 的媒体会话轮询从 250ms 降到 1 秒（`getActiveSessions` / `getMetadata` 每次都会向 system_server 发 Binder，之前 4 次/秒累积触发 “Too many Binders sent to SYSTEM”）；广播心跳放宽到 3 秒
- 日志证据：v4.87 下仍有 `Uid 10072 sent too many Binders to uid 1000` → `am_kill com.android.systemui / com.vivo.systemuiplugin:island`

## v4.87

### 优化
- 简化诊断日志：`bt diag`/`bt diag2`、`sbclock`、`sbclip`、`sbicons`、`port feed` 等高频日志改为受「记录诊断日志」开关控制，默认不再刷屏；`island-diag.log` 单文件超过 8MB 自动轮转为 `.old`
- 关键日志保留：`module boot`、`!!CRASH`、hook/错误、`recents`、歌词/岛异常等

## v4.86

### 修复
- 歌词上岛时整屏黑屏/SystemUI 重启：`LyricBridge` 的 `com.vos.iosbar.LYRIC` 广播从每 250ms 一次降为「换歌 / 换行 / 播放状态变化时发送 + 2 秒心跳」；此前每秒 4 次的非保护广播让 SystemUI 向 system_server 发送过多 Binder，被 ActivityManager 以 “Too many Binders sent to SYSTEM” 杀掉。日志证据：`Uid 10072 sent too many Binders to uid 1000` → `am_kill com.android.systemui / com.vivo.systemuiplugin:island`

