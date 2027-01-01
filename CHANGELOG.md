# 更新日志

## v4.87

### 优化
- 简化诊断日志：`bt diag`/`bt diag2`、`sbclock`、`sbclip`、`sbicons`、`port feed` 等高频日志改为受「记录诊断日志」开关控制，默认不再刷屏；`island-diag.log` 单文件超过 8MB 自动轮转为 `.old`
- 关键日志保留：`module boot`、`!!CRASH`、hook/错误、`recents`、歌词/岛异常等

## v4.86

### 修复
- 歌词上岛时整屏黑屏/SystemUI 重启：`LyricBridge` 的 `com.vos.iosbar.LYRIC` 广播从每 250ms 一次降为「换歌 / 换行 / 播放状态变化时发送 + 2 秒心跳」；此前每秒 4 次的非保护广播让 SystemUI 向 system_server 发送过多 Binder，被 ActivityManager 以 “Too many Binders sent to SYSTEM” 杀掉。日志证据：`Uid 10072 sent too many Binders to uid 1000` → `am_kill com.android.systemui / com.vivo.systemuiplugin:island`

