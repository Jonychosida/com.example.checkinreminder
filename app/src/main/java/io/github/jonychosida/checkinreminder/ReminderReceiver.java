package io.github.jonychosida.checkinreminder;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Set;

/**
 * 提醒 / 强制打开 / 锁定检查 / 开机重排闹钟的接收器。
 * 判断标准只有一个：今天有没有打开过这个 App（UsageStats）。
 * 绝不判断、不伪造“打卡完成”——打卡必须用户自己在 App 里做。
 */
public class ReminderReceiver extends BroadcastReceiver {
    private static final String TAG = "CheckInReminder";

    public static List<String> selectedPackages(Context ctx) {
        Set<String> s = AlarmHelper.pref(ctx).getStringSet("selected_apps", null);
        return s == null ? new ArrayList<String>() : new ArrayList<String>(s);
    }

    /** 今天是否打开过该 App。没有使用情况权限时返回 false（宁可多提醒，不漏提醒）。 */
    public static boolean openedToday(Context ctx, String pkg) {
        try {
            UsageStatsManager usm = (UsageStatsManager) ctx.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return false;
            Calendar c = Calendar.getInstance();
            c.set(Calendar.HOUR_OF_DAY, 0);
            c.set(Calendar.MINUTE, 0);
            c.set(Calendar.SECOND, 0);
            c.set(Calendar.MILLISECOND, 0);
            long start = c.getTimeInMillis();
            long now = System.currentTimeMillis();
            List<UsageStats> list = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, now);
            if (list == null) return false;
            for (UsageStats st : list) {
                if (pkg.equals(st.getPackageName())
                        && st.getLastTimeUsed() >= start
                        && st.getTotalTimeInForeground() > 0) {
                    return true;
                }
            }
        } catch (Exception e) {
            Log.d(TAG, "openedToday failed: " + e);
        }
        return false;
    }

    public static List<String> notOpenedToday(Context ctx) {
        List<String> out = new ArrayList<String>();
        for (String pkg : selectedPackages(ctx)) {
            if (!openedToday(ctx, pkg)) out.add(pkg);
        }
        return out;
    }

    private void postRemindNotification(Context ctx, List<String> pkgs) {
        if (pkgs.isEmpty()) return;
        ForceLauncher.ensureChannels(ctx);
        StringBuilder names = new StringBuilder();
        for (int i = 0; i < pkgs.size(); i++) {
            if (i > 0) names.append("、");
            names.append(ForceLauncher.appName(ctx, pkgs.get(i)));
        }
        Intent it = new Intent(ctx, MainActivity.class);
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(ctx, 2001, it,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(ctx, ForceLauncher.CHANNEL_REMIND);
        else b = new Notification.Builder(ctx);
        b.setContentTitle("该打卡了：" + names)
                .setContentText("今天还没打开 " + names + "，记得去打卡")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentIntent(pi)
                .setAutoCancel(true);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(8001, b.build());
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        Log.d(TAG, "onReceive " + action);
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            // 开机 / 更新后闹钟可能丢了，按保存的时间重排一次
            AlarmHelper.scheduleAll(ctx);
            return;
        }
        if (AlarmHelper.ACTION_REMIND.equals(action)) {
            postRemindNotification(ctx, notOpenedToday(ctx));
            AlarmHelper.scheduleDaily(ctx, AlarmHelper.ACTION_REMIND, 1001,
                    AlarmHelper.remindHour(ctx), AlarmHelper.remindMinute(ctx));
            return;
        }
        if (AlarmHelper.ACTION_FORCE.equals(action)) {
            List<String> todo = notOpenedToday(ctx);
            int lockMin = AlarmHelper.lockMinutes(ctx);
            if (lockMin < 1) lockMin = 1;
            if (lockMin > 30) lockMin = 30;
            long lockUntil = System.currentTimeMillis() + lockMin * 60L * 1000L;
            for (String pkg : todo) {
                LockStore.setLock(ctx, pkg, lockUntil);
                ForceLauncher.forceOpen(ctx, pkg, ForceLauncher.appName(ctx, pkg));
            }
            if (!todo.isEmpty()) {
                LockGuardService.start(ctx);
                AlarmHelper.scheduleLockCheck(ctx);
            }
            AlarmHelper.scheduleDaily(ctx, AlarmHelper.ACTION_FORCE, 1002,
                    AlarmHelper.forceHour(ctx), AlarmHelper.forceMinute(ctx));
            return;
        }
        if (AlarmHelper.ACTION_LOCK_CHECK.equals(action)) {
            if (!LockStore.lockedPackages(ctx).isEmpty()) {
                LockGuardService.start(ctx);
                AlarmHelper.scheduleLockCheck(ctx);
            }
            return;
        }
    }
}
