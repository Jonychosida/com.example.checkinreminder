# 强制学习 (Force Study)

每天提醒打卡，超时强制打开并锁定几分钟。LSPosed 模块 + 普通 App 二合一。

**只提醒、只打开 App。打卡必须你自己在 App 里完成。**
本 App 只判断今天打开过没有，不知道、也不伪造你有没有打完卡。

- 当前版本：v2.10，包名 `io.github.jonychosida.checkinreminder`
- 最低 Android 7.0，许可证 MIT

## 安装

1. 从 [Releases](../../releases) 下载最新 APK 安装。
2. Root 模式：打开 LSPosed → 模块 → 勾选「强制学习」，作用域里勾选目标 App，**重启手机**。
3. 打开「强制学习」App，按权限卡片逐项开启：通知、精确闹钟、使用情况访问、无障碍服务、悬浮窗、电池无限制、修改系统设置。
4. 设好提醒时间、强制打开时间、锁定分钟数（1–30 分钟），勾好 App，点「保存设置并开启每天提醒」。
5. 先点「测试强制打开」试一次：锁定时按返回应退不出去，按 Home 应出现锁定遮罩。

## 注意

- LSPosed 里勾哪个 App，就提醒哪个，不限于百词斩和多邻国。
- 提醒时间 / 强制打开时间只对今天还没打开过的 App 生效，判断依据是使用情况访问（今天有没有打开过）。
- 锁到期自动解除，设置里随时有「紧急解除锁定」，绝不永久锁死。
- Home / 多任务键是系统级的，拦不住，切走后会盖全屏锁定遮罩拉回，需要悬浮窗权限。
- 无 Root 时按返回会先退出、1 秒内拉回；Root + LSPosed 时返回键才会被直接拦住。
- 无障碍服务是无 Root 锁定必需的；电池设为无限制，不然闹钟和服务可能被系统杀掉。

源码在 `app/src/main/java/io/github/jonychosida/checkinreminder/`，用 `build.sh` 打包（需 JDK 17 + Android SDK 34）。Release 里附的 APK 是本地自签名 debug key 签的，换 key 会导致已安装用户无法直接升级。

## License

MIT，见 [LICENSE](LICENSE)。
