package io.github.jonychosida.checkinreminder;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

/**
 * 强制打开目标 App 的多重兜底：
 *  Root 模式（默认，有 root 时）：
 *  1. root：su 执行 am start（能绕过 Android 10+ 后台启动限制，最可靠）
 *  2. 普通启动 Intent + FLAG_ACTIVITY_NEW_TASK | CLEAR_TOP | REORDER_TO_FRONT
 *  3. 高优先级全屏 Intent 通知（锁屏/后台被拦截时的兜底）
 *  无 Root 模式（设置里打开“无 Root 模式”后）：
 *  1. 不尝试 su，避免弹 root 授权 / 8 秒等待，直接走普通启动
 *  2. 同时发全屏通知兜底
 *  3. 靠 LockGuardService（2 秒轮询）+ 无障碍服务（窗口变化立刻拉回）做锁定，
 *     不依赖 LSPosed。缺点是后台拉起可能被电池优化拦截，所以无 Root 模式
 *     必须把电池设成“无限制”，并打开无障碍服务。
 * 锁屏状态下系统可能仍需解锁后才能显示——这一点在 README 和 App 内已如实说明。
 */
public class ForceLauncher {
    private static final String TAG = "CheckInReminder";
    public static final String CHANNEL_ID = "checkin_force";
    public static final String CHANNEL_REMIND = "checkin_remind";

    public static void ensureChannels(Context ctx) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(CHANNEL_REMIND) == null) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL_REMIND, "打卡提醒",
                    NotificationManager.IMPORTANCE_DEFAULT));
        }
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "强制打开打卡 App",
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("到强制打开时间，把没打卡的 App 拉到前台");
            nm.createNotificationChannel(ch);
        }
    }

    /** 返回目标 App 的启动组件 "包名/启动Activity类名"，取不到返回 null。 */
    public static String launchComponent(Context ctx, String pkg) {
        try {
            Intent it = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (it == null || it.getComponent() == null) return null;
            return it.getComponent().getPackageName() + "/" + it.getComponent().getClassName();
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean tryRootLaunch(Context ctx, String pkg) {
        String comp = launchComponent(ctx, pkg);
        if (comp == null) return false;
        String[] cmds = new String[]{
                "am start -W -n " + comp,
                "monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1"
        };
        for (String cmd : cmds) {
            try {
                Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
                boolean done = p.waitFor(3000, java.util.concurrent.TimeUnit.MILLISECONDS);
                int code = done ? p.exitValue() : -1;
                Log.d(TAG, "root launch [" + cmd + "] exit=" + code);
                if (done && code == 0) return true;
            } catch (Exception e) {
                Log.d(TAG, "root launch failed: " + e);
            }
        }
        return false;
    }

    public static boolean tryNormalLaunch(Context ctx, String pkg) {
        try {
            Intent it = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (it == null) return false;
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            ctx.startActivity(it);
            Log.d(TAG, "normal launch " + pkg);
            return true;
        } catch (Exception e) {
            Log.d(TAG, "normal launch failed " + pkg + ": " + e);
            return false;
        }
    }

    /** 全屏 Intent 通知兜底：点通知 / 亮屏时直接进目标 App。 */
    public static void postFullscreenNotification(Context ctx, String pkg, String appName) {
        try {
            ensureChannels(ctx);
            Intent it = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (it == null) return;
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            PendingIntent pi = PendingIntent.getActivity(ctx, pkg.hashCode(), it,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) {
                b = new Notification.Builder(ctx, CHANNEL_ID);
            } else {
                b = new Notification.Builder(ctx);
            }
            b.setContentTitle("该打卡了：" + appName)
                    .setContentText("到强制打开时间了，点我打开 " + appName + " 打卡")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentIntent(pi)
                    .setFullScreenIntent(pi, true)
                    .setAutoCancel(true)
                    .setPriority(Notification.PRIORITY_MAX);
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(9000 + Math.abs(pkg.hashCode()) % 1000, b.build());
        } catch (Exception e) {
            Log.d(TAG, "fullscreen notification failed: " + e);
        }
    }

    private static Boolean cachedRoot = null;
    private static long cachedRootAt = 0;

    /** 检测 su 是否可用，5 分钟缓存一次，避免每次都等 8 秒。 */
    public static boolean isRootAvailable() {
        long now = System.currentTimeMillis();
        if (cachedRoot != null && now - cachedRootAt < 5 * 60 * 1000L) return cachedRoot;
        boolean ok = false;
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", "id"});
            boolean done = p.waitFor(3000, java.util.concurrent.TimeUnit.MILLISECONDS);
            ok = done && p.exitValue() == 0;
        } catch (Exception ignored) {}
        cachedRoot = ok;
        cachedRootAt = now;
        Log.d(TAG, "isRootAvailable=" + ok);
        return ok;
    }

    public static boolean isNoRootMode(Context ctx) {
        try {
            return ctx.getSharedPreferences(LockStore.PREFS, Context.MODE_PRIVATE)
                    .getBoolean("no_root_mode", false);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 快速拉回专用：给 LockGuardService / 无障碍服务用。
     * v2.0 的 Bug：拉回也先走 root，su 没授权 / 弹授权时要等 3-8 秒，
     * 用户早就切走了，看起来像锁不住。快速拉回先普通启动（App 刚在前台，
     * 普通启动基本不会被拦截），失败再走 root / 通知，1 秒内就能拉回。
     */
    public static void forceOpenQuick(Context ctx, String pkg, String appName) {
        Log.d(TAG, "forceOpenQuick " + pkg);
        if (tryNormalLaunch(ctx, pkg)) return;
        if (!isNoRootMode(ctx) && tryRootLaunch(ctx, pkg)) return;
        postFullscreenNotification(ctx, pkg, appName);
    }

    /** 对外唯一入口：无 Root 模式跳过 su；Root 模式 root -> 普通启动 -> 全屏通知。 */
    public static void forceOpen(Context ctx, String pkg, String appName) {
        Log.d(TAG, "forceOpen " + pkg + " noRootMode=" + isNoRootMode(ctx));
        if (!isNoRootMode(ctx)) {
            if (tryRootLaunch(ctx, pkg)) return;
        }
        if (tryNormalLaunch(ctx, pkg)) {
            // 普通启动在后台可能被系统拦截，同时发全屏通知做兜底
            postFullscreenNotification(ctx, pkg, appName);
            return;
        }
        postFullscreenNotification(ctx, pkg, appName);
    }

    public static String appName(Context ctx, String pkg) {
        try {
            PackageManager pm = ctx.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return pkg;
        }
    }
}
