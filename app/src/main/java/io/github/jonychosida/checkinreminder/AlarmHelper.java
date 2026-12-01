package io.github.jonychosida.checkinreminder;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import java.util.Calendar;

/** 用 AlarmManager 做每天的提醒 / 强制打开闹钟，收到后在 Receiver 里再排下一天的。 */
public class AlarmHelper {
    public static final String ACTION_REMIND = "io.github.jonychosida.checkinreminder.REMIND";
    public static final String ACTION_FORCE = "io.github.jonychosida.checkinreminder.FORCE";
    public static final String ACTION_LOCK_CHECK = "io.github.jonychosida.checkinreminder.LOCK_CHECK";

    public static int remindHour(Context ctx) { return pref(ctx).getInt("remind_hour", 20); }
    public static int remindMinute(Context ctx) { return pref(ctx).getInt("remind_min", 0); }
    public static int forceHour(Context ctx) { return pref(ctx).getInt("force_hour", 22); }
    public static int forceMinute(Context ctx) { return pref(ctx).getInt("force_min", 0); }
    public static int lockMinutes(Context ctx) { return pref(ctx).getInt("lock_minutes", 5); }
    public static boolean noRootMode(Context ctx) { return pref(ctx).getBoolean("no_root_mode", false); }
    public static boolean autoLockOnOpen(Context ctx) { return pref(ctx).getBoolean("auto_lock_on_open", true); }

    public static SharedPreferences pref(Context ctx) {
        return ctx.getSharedPreferences(LockStore.PREFS, Context.MODE_PRIVATE);
    }

    private static PendingIntent pi(Context ctx, String action, int code) {
        Intent it = new Intent(ctx, ReminderReceiver.class).setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(ctx, code, it, flags);
    }

    public static void scheduleAll(Context ctx) {
        scheduleDaily(ctx, ACTION_REMIND, 1001, remindHour(ctx), remindMinute(ctx));
        scheduleDaily(ctx, ACTION_FORCE, 1002, forceHour(ctx), forceMinute(ctx));
    }

    public static void scheduleDaily(Context ctx, String action, int code, int hour, int minute) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, hour);
        c.set(Calendar.MINUTE, minute);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= System.currentTimeMillis()) c.add(Calendar.DAY_OF_YEAR, 1);
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.getTimeInMillis(), pi(ctx, action, code));
        } catch (SecurityException e) {
            // 没有精确闹钟权限时退回普通精确闹钟
            am.setExact(AlarmManager.RTC_WAKEUP, c.getTimeInMillis(), pi(ctx, action, code));
        }
    }

    /** 锁定期间每 1 分钟检查一次的兜底闹钟。 */
    public static void scheduleLockCheck(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long at = System.currentTimeMillis() + 60 * 1000L;
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi(ctx, ACTION_LOCK_CHECK, 1003));
        } catch (SecurityException e) {
            am.setExact(AlarmManager.RTC_WAKEUP, at, pi(ctx, ACTION_LOCK_CHECK, 1003));
        }
    }

    public static void cancelAll(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        am.cancel(pi(ctx, ACTION_REMIND, 1001));
        am.cancel(pi(ctx, ACTION_FORCE, 1002));
        am.cancel(pi(ctx, ACTION_LOCK_CHECK, 1003));
    }
}
