package io.github.jonychosida.checkinreminder;

import android.app.Notification;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;
import java.util.Set;

/**
 * 防切走兜底：锁定时间内每 1 秒检查一次前台 App（v2.0 是 2 秒，v2.1 改成 1 秒，
 * 只在锁定那几分钟跑，时间一到就停，耗电有限）。
 * 如果用户按 Home / 切到别的 App 且仍在锁定时间内，立刻把目标 App 拉回来。
 * 锁定时间一到（没有任何包还被锁定）就自动停止，避免一直耗电。
 * 无 Root 时这是主锁定手段，配合无障碍服务做到 1 秒内拉回。
 */
public class LockGuardService extends Service {
    private static final String TAG = "CheckInReminder";
    private Handler handler;
    private Runnable checker;

    public static void start(Context ctx) {
        Intent it = new Intent(ctx, LockGuardService.class);
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(it);
            else ctx.startService(it);
        } catch (Exception e) {
            Log.d(TAG, "start LockGuardService failed: " + e);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ForceLauncher.ensureChannels(this);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, ForceLauncher.CHANNEL_REMIND);
        else b = new Notification.Builder(this);
        b.setContentTitle("打卡锁定中")
                .setContentText("锁定时间内不要切走，时间到了自动解除")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setOngoing(true);
        startForeground(7001, b.build());
        handler = new Handler(Looper.getMainLooper());
        checker = new Runnable() {
            @Override
            public void run() {
                checkOnce();
                if (!LockStore.lockedPackages(LockGuardService.this).isEmpty()) {
                    handler.postDelayed(this, 1000L);
                } else {
                    stopSelf();
                }
            }
        };
        handler.post(checker);
    }

    private String foregroundPackage() {
        try {
            UsageStatsManager usm = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return null;
            long end = System.currentTimeMillis();
            UsageEvents events = usm.queryEvents(end - 15 * 1000L, end); // v2.11：只查最近 15 秒，以前查 120 秒太重
            String current = null;
            UsageEvents.Event e = new UsageEvents.Event();
            while (events.hasNextEvent()) {
                events.getNextEvent(e);
                if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    current = e.getPackageName();
                }
            }
            return current;
        } catch (Exception ex) {
            return null;
        }
    }

    private void checkOnce() {
        Set<String> locked = LockStore.lockedPackages(this);
        if (locked.isEmpty()) {
            LockOverlayManager.hide(this);
            stopSelf();
            return;
        }
        String fg = foregroundPackage();
        Log.d(TAG, "lock check, foreground=" + fg + " locked=" + locked);
        if (fg == null) return; // 拿不到前台信息时不乱拉，避免误操作
        // 在本 App 里（点“紧急解除锁定”）和在系统设置里授权时不要拉回，否则出不来
        if ("io.github.jonychosida.checkinreminder".equals(fg)
                || "com.android.settings".equals(fg)
                || "com.google.android.permissioncontroller".equals(fg)) return;
        // 回到目标 App 了：撤遮罩
        if (locked.contains(fg)) {
            LockOverlayManager.hide(this);
            return;
        }
        // v2.3：按 Home / 多任务切走了，先盖遮罩再拉回
        for (String pkg : locked) {
            long until = LockStore.getLockUntil(this, pkg);
            LockOverlayManager.show(this, pkg, ForceLauncher.appName(this, pkg), until);
            Log.d(TAG, "user left locked app " + pkg + ", pulling back");
            ForceLauncher.forceOpenQuick(this, pkg, ForceLauncher.appName(this, pkg));
            break;
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // 从最近任务划掉 App 时系统会杀进程；锁还在就立刻把服务拉起来。
        // START_STICKY 也会让系统稍后重启服务，这里是多一层兜底。
        if (!LockStore.lockedPackages(this).isEmpty()) {
            try { start(this); } catch (Exception ignored) {}
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        if (handler != null && checker != null) handler.removeCallbacks(checker);
        LockOverlayManager.hide(this);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
