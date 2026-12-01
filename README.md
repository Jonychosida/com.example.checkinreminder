# 强制学习 (Force Study)

每天提醒打卡，超时强制打开并锁定几分钟。LSPosed 模块 + 普通 App 二合一。

Daily check-in reminder: reminds you at a set time, force-opens the app if you
haven't opened it by the deadline, and locks you in it for a few minutes.

**只提醒、只打开 App。打卡必须你自己在 App 里完成。**
本 App 不知道、也不伪造你有没有打完卡，只判断今天打开过没有；
不伪造任何数据、不模拟打卡、不模拟运动。

**Only reminds and opens the app. You must complete the check-in yourself.**
This app only knows whether you opened the app today, never whether you
finished the check-in, and it never fakes any data.

- 当前版本：v2.6（versionCode 8）
- 包名：`io.github.jonychosida.checkinreminder`
- 最低 Android：7.0（API 24），目标 Android 14（API 34）
- 许可证：MIT

## v2.6 改了什么

- **修 LSPosed 激活检测**：v2.5 的心跳在 Hook 刚加载时记，那时
  Application 还没创建，心跳根本记不出去，检测永远显示“未检测到”。
  现在改成目标 App 的 Activity 打开（onResume）时再记一次心跳，
  一定能记到。检测前先打开一次已选 App，再点“检测”。
- **应用列表再优化**：默认只显示前 60 个 + 已选的，点“显示全部应用”
  才展开；状态文字没变就不刷新，避免每秒触发整个页面重新布局。
  之前每秒都刷新状态文字，也是滑动卡的原因之一。

## v2.5 改了什么

- **新增 LSPosed 激活检测**：设置界面多了“LSPosed 激活”卡片。
  Hook 在目标 App 里跑起来时会记一次心跳（通过 ContentProvider，
  不需要 root / 存储权限），卡片显示最近一次 Hook 是什么时候、
  对哪个 App 生效。检测前先打开一次已选 App，再点“检测 LSPosed 激活”。
  没心跳时卡片会告诉你可能原因（模块没勾选 / 作用域没勾 App /
  没重启手机），并有“打开 LSPosed”按钮。
  注意：心跳只能证明 Hook 生效了，查不到 LSPosed 管理器里模块勾没勾——
  LSPosed 没有对外提供这个查询接口，任何 App 都查不到。
- **应用列表不卡了**：以前打开界面就把全部 App 的图标一起解码、全放
  内存，越滑越卡。现在图标懒加载：滑到哪行才在后台单线程加载哪行的
  图标，只缓存最近 48 个，启动时只读应用名，打开就流畅了。

## v2.4 改了什么

- **包名改了**：从 `com.example.checkinreminder` 改成
  `io.github.jonychosida.checkinreminder`。LSPosed 广场要求用自己拥有的域名，
  没有域名就用 `io.github.<用户名>` 开头，`com.example` 通不过。
  功能没变。注意：改了包名就是一个新 App，旧版 v2.3 不会自动升级，
  先卸载旧版再装新版，LSPosed 作用域也要重新勾。

## 功能

- 提醒时间 / 强制打开时间 / 锁定分钟数（1–30 分钟）可自设，默认 20:00 提醒、22:00 强制打开、锁定 5 分钟
- LSPosed 里勾哪个 App，就提醒哪个，不限于百词斩和多邻国（百词斩、多邻国装了会默认勾上）
- 打开已选 App 就自动锁定（默认开，可关）
- 两种运行模式：
  - **Root 模式**：用 `su` 拉起，最稳；锁定靠 LSPosed Hook 拦截返回键
  - **无 Root 模式**：不用 Magisk、不用 LSPosed，靠无障碍服务 + 前台服务拉回
- 返回键锁定：Hook 拦截 `Activity` / `ComponentActivity` / `AppCompatActivity` 的返回键、`OnBackPressedDispatcher` / `OnBackPressedCallback`、手势返回回调，以及 `finish*` / `moveTaskToBack`
- Home / 多任务键：系统级按键，任何 Hook 都拦不住。切走后立刻盖全屏锁定遮罩（需悬浮窗权限），遮罩上点“返回继续学习”就回去，点“紧急解除锁定”就解开
- 锁定自检：状态卡片里“检查锁定通道”会写一个 60 秒测试锁，再从各通道读回来，显示哪条通、哪条不通
- 锁到期自动解除；设置里随时有“紧急解除锁定”，绝不永久锁死

## 安装

1. 从 [Releases](../../releases) 下载最新 APK 安装。
2. Root 模式：打开 LSPosed → 模块 → 勾选「强制学习」，作用域里勾选目标 App，**重启手机**。
3. 打开「强制学习」App，按权限卡片逐项开启：
   通知、精确闹钟、使用情况访问、无障碍服务、悬浮窗、电池无限制、修改系统设置。
   - 无障碍服务：无 Root 锁定和“打开就自动锁定”必需
   - 悬浮窗：Home / 多任务切走后的锁定遮罩必需
   - 电池无限制：不设会被系统杀掉闹钟和服务
   - 修改系统设置：锁跨进程传递的通道之一
4. 设好时间、锁定分钟数，勾好 App，点「保存设置并开启每天提醒」。
5. 先点「测试强制打开」试一次：锁定时按返回应退不出去，按 Home 应出现锁定遮罩。

## 提醒逻辑

- 提醒时间：只对今天还没打开过的已选 App 发通知。
- 强制打开时间：同样只对今天还没打开过的 App 强制打开并锁定；今天打开过的就不动。
- 判断依据是 UsageStats（今天有没有打开过），不是打卡完成状态。

## 如实说明的限制

- 只能知道 App 今天打开过没有，**不知道你在里面到底打完卡没有**。
- 无 Root 时按返回会先退出、1 秒内拉回，不是完全拦住；Root + LSPosed 时返回键才会被直接拦住。
- Home / 多任务键按了会闪一下桌面 / 多任务，再盖遮罩拉回，不是完全拦住。
- 锁屏时系统可能仍需解锁后才能显示强制打开的 App。
- 后台自动拉起可能被电池优化拦截；把电池设为无限制会好很多。

## 锁定是怎么传的

锁只记录“到什么时候之前不许退出”（`lockUntil` 时间戳），Hook / 服务读的时候取最大值，任何一条通了锁就生效：

1. 本 App 的 SharedPreferences（本进程）
2. 导出的 ContentProvider `content://io.github.jonychosida.checkinreminder.lock/lock/<包名>`（主通道，任何进程都能查）
3. Settings.Global（需“修改系统设置”权限）
4. 锁文件 `/data/local/tmp/cir_lock_<包名>.txt`（有 root 时用 `su` 写并 `chmod 644`）

## 怎么打包

需要 JDK 17 和 Android SDK（platform android-34，build-tools 34.0.0），`build.sh` 默认用 `$HOME/jdk-17.0.21.1+2` 和 `$HOME/android-sdk`：

```bash
bash build.sh
```

流程：javac（Xposed API 82 用 `stub/` 里的最小 stub 编译，stub 不打包进 dex，运行时由 LSPosed 提供真实实现）→ d8 → aapt2 link → 加入 `classes.dex` 和 `assets/xposed_init` → zipalign → apksigner 签名。产物在 `app-debug.apk`。

**签名说明**：Release 里附的 APK 是本地生成的自签名 debug key 签的，不是正式 release key。如果你 fork 后自己发版，请生成自己的 release keystore 并妥善保管，换 key 会导致已安装用户无法直接升级（签名不一致）。

源码入口：`app/src/main/java/io/github/jonychosida/checkinreminder/`，主要类：

- `MainActivity` — 设置界面
- `MainHook` — LSPosed Hook（通用，不写死包名）
- `XposedStatus` — LSPosed 激活识别（Hook 心跳）
- `ReminderReceiver` / `AlarmHelper` — 每天的提醒 / 强制打开闹钟
- `LockGuardService` — 1 秒轮询，防切走拉回
- `LockAccessibilityService` — 无障碍服务，窗口一变就拉回 + 打开就自动锁定
- `LockOverlayManager` — Home / 多任务切走后的全屏锁定遮罩
- `LockProvider` / `LockStore` / `ForceLauncher` — 锁的跨进程传递和强制打开

## License

MIT，见 [LICENSE](LICENSE)。
