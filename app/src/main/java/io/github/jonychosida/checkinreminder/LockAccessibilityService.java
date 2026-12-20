package io.github.jonychosida.checkinreminder;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import java.util.Set;

/**
 * 无 Root 锁定：无障碍服务。
 *
 * 原理：系统会在前台 App 变化时立刻回调 onAccessibilityEvent
 * （TYPE_WINDOW_STATE_CHANGED），比 LockGuardService 的 2 秒轮询更快，
 * 几乎是“刚切走就拉回”。不需要 root、不需要 LSPosed、不需要 Magisk。
 *
 * 限制（要如实说清楚）：
 *  - 它拦不住返回键本身：按返回退出到桌面/上一个 App 后，服务是立刻
 *    把目标 App 再拉回前台，看起来像“退不出去”，但中间会闪一下桌面。
 *    想做到按返回完全不动，必须用 LSPosed Hook（上面 MainHook 那套）。
 *  - 必须在系统设置里手动打开：设置 → 无障碍 → 强制学习 → 开。
 *    关掉它，无 Root 锁定就只剩 2 秒轮询兜底。
 *  - 本 App 里（点“紧急解除锁定”）和系统设置里不拉回，否则出不来。
 */
public class LockAccessibilityService extends AccessibilityService {
    private static final String TAG = "CheckInReminder";
    private static final String MODULE_PKG = "io.github.jonychosida.checkinreminder";
    private long lastPullMs = 0;
    private String lastFg = null;
    private long lastFgAt = 0;

    public static boolean isEnabled(android.content.Context ctx) {
        try {
            String enabled = Settings.Secure.getString(ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (TextUtils.isEmpty(enabled)) return false;
            String me = MODULE_PKG + "/" + LockAccessibilityService.class.getName();
            // 有些系统只写类名简称，两种都认
            return enabled.contains(me) || enabled.contains(LockAccessibilityService.class.getName());
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        AccessibilityServiceInfo info = new AccessibilityServiceInfo();
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED;
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
        info.flags = AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
                | AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        // 关键：不设 FLAG_REQUEST_TOUCH_EXPLORATION_MODE，不抢触摸，不影响正常使用
        info.notificationTimeout = 100;
        setServiceInfo(info);
        Log.d(TAG, "accessibility service connected");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String fg = pkgCs.toString();
        // v2.11：同包名 300ms 内的重复事件直接忽略。App 内切页面时
        // 窗口变化事件一连串来，每次都查锁就是卡顿来源。
        long nowMs = System.currentTimeMillis();
        if (fg.equals(lastFg) && nowMs - lastFgAt < 300) return;
        lastFg = fg;
        lastFgAt = nowMs;
        // v2.11：已经在被锁的 App 里就直接返回，不走自动锁定检查。
        // 以前在多邻国里点每个页面都先查一遍自动锁定（读 SP + 查锁）。
        if (LockStore.lockedPackages(this).contains(fg)) {
            LockOverlayManager.hide(this);
            return;
        }
        // v2.2 自动锁定：手动打开已选 App 也锁。旧版锁只在强制打开/测试那一刻才设，
        // 用户手动打开 App 测，根本没设过锁，当然退得出去。
        // 开关在设置界面“打开已选 App 就自动锁定”，默认开，不想要就关掉。
        // 在本 App / 设置里不触发，避免点“紧急解除锁定”时又被锁上。
        if (!MODULE_PKG.equals(fg)
                && !"com.android.settings".equals(fg)
                && !"com.android.systemui".equals(fg)) {
            try {
                if (AlarmHelper.autoLockOnOpen(this)
                        && ReminderReceiver.selectedPackages(this).contains(fg)
                        && !LockStore.isLocked(this, fg)) {
                    int lockMin = AlarmHelper.lockMinutes(this);
                    if (lockMin < 1) lockMin = 1;
                    if (lockMin > 30) lockMin = 30;
                    long until = System.currentTimeMillis() + lockMin * 60L * 1000L;
                    LockStore.setLock(this, fg, until);
                    LockGuardService.start(this);
                    Log.d(TAG, "auto-lock on open: " + fg + " for " + lockMin + " min");
                }
            } catch (Exception e) {
                Log.d(TAG, "auto-lock failed: " + e);
            }
        }
        Set<String> locked = LockStore.lockedPackages(this);
        if (locked.isEmpty()) {
            LockOverlayManager.hide(this);
            return;
        }
        if (MODULE_PKG.equals(fg)
                || "com.android.settings".equals(fg)
                || "com.android.systemui".equals(fg)
                || "com.google.android.permissioncontroller".equals(fg)) return;
        // 回到被锁定的 App 里：撤遮罩，不用动
        if (locked.contains(fg)) {
            LockOverlayManager.hide(this);
            return;
        }
        // v2.3：按 Home / 多任务切走了。先盖遮罩挡住桌面/多任务，再拉回目标 App。
        // 遮罩盖上后用户点“返回继续学习”就回去，点“紧急解除锁定”就进设置页解开。
        for (String pkg : locked) {
            long until = LockStore.getLockUntil(this, pkg);
            LockOverlayManager.show(this, pkg, ForceLauncher.appName(this, pkg), until);
            break;
        }
        long now = System.currentTimeMillis();
        if (now - lastPullMs < 500) return; // 500ms 内只拉一次，避免循环拉起
        lastPullMs = now;
        for (String pkg : locked) {
            Log.d(TAG, "accessibility: user left " + pkg + " to " + fg + ", pulling back");
            ForceLauncher.forceOpenQuick(this, pkg, ForceLauncher.appName(this, pkg));
            break; // 一次只拉一个，避免连续拉多个
        }
    }

    @Override
    public void onInterrupt() {
    }
}
