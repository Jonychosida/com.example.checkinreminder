package io.github.jonychosida.checkinreminder;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * v2.5 LSPosed 激活识别。
 *
 * 原理（诚实版）：
 *  1) Hook 心跳：MainHook.handleLoadPackage 在目标 App 进程里跑起来时，
 *     立刻通过 LockProvider.call("heartbeat") 把“时间 + 包名”记到本 App
 *     的 SharedPreferences 里（Provider 是系统级跨进程通道，任何进程
 *     都能调，不需要 root / 存储权限，系统会自动拉起本 App 进程）。
 *     同时尽力写一份心跳文件到 /data/local/tmp 兜底（普通 App 不一定
 *     写得进去，写失败不报错，见 LockStore v2.1 的诊断）。
 *  2) 设置界面读心跳：最近一次 Hook 是什么时候、对哪个 App 生效。
 *     心跳只在“打开一次已选 App”时才更新，所以检测前要先打开一次
 *     已选 App 再点“检测”。
 *  3) XposedBridge 只在当前进程被注入时才存在。本 App 自己的进程
 *     一般不会被注入（除非把本 App 也勾进作用域），所以这项多数
 *     时候是“不在当前进程”，不代表没激活——心跳才是主判断。
 *  4) LSPosed 管理器装没装：只查包名 org.lsposed.manager 在不在，
 *     查不到模块在管理器里勾没勾——LSPosed 没有对外提供这个查询接口，
 *     任何 App 都查不到，只能靠心跳间接证明“勾了、重启了、生效了”。
 */
public class XposedStatus {
    private static final String TAG = "CheckInReminder";
    public static final String LSPOSED_MANAGER_PKG = "org.lsposed.manager";

    private static String heartbeatKey(String pkg) {
        return "hook_" + pkg;
    }

    private static String heartbeatFileName(String pkg) {
        return "cir_hook_" + pkg.replace('.', '_') + ".txt";
    }

    /** Hook 侧调用：记录一次心跳。任何异常都吞掉，绝不能影响 Hook 本身。 */
    public static void recordHeartbeat(Context ctx, String pkg) {
        if (ctx == null || pkg == null) return;
        long now = System.currentTimeMillis();
        // ① 主通道：ContentProvider.call，记到本 App 的 SharedPreferences
        try {
            Bundle extras = new Bundle();
            extras.putLong("ts", now);
            ctx.getContentResolver().call(
                    Uri.parse("content://" + LockProvider.AUTHORITY),
                    "heartbeat", pkg, extras);
        } catch (Throwable e) {
            Log.d(TAG, "heartbeat provider call failed: " + e);
        }
        // ② 兜底：心跳文件
        try {
            File f = new File("/data/local/tmp", heartbeatFileName(pkg));
            FileOutputStream os = new FileOutputStream(f);
            os.write(String.valueOf(now).getBytes("UTF-8"));
            os.close();
            try { f.setReadable(true, false); } catch (Exception ignored) {}
            try { Runtime.getRuntime().exec(new String[]{"chmod", "644", f.getAbsolutePath()}); } catch (Exception ignored) {}
        } catch (Throwable e) {
            Log.d(TAG, "heartbeat file write failed: " + e);
        }
    }

    /** 本 App 进程读：某 App 最近一次心跳时间（毫秒），没有返回 0。 */
    public static long readHeartbeat(Context ctx, String pkg) {
        long best = 0;
        try {
            best = Math.max(best, ctx.getSharedPreferences(LockStore.PREFS, Context.MODE_PRIVATE)
                    .getLong(heartbeatKey(pkg), 0));
        } catch (Throwable ignored) {}
        try {
            File f = new File("/data/local/tmp", heartbeatFileName(pkg));
            if (f.exists()) {
                BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                String line = r.readLine();
                r.close();
                if (line != null) best = Math.max(best, Long.parseLong(line.trim()));
            }
        } catch (Throwable ignored) {}
        return best;
    }

    /** 本 App 进程读：已选 App 里最近一次心跳的包名，没有返回 null。 */
    public static String lastHeartbeatPkg(Context ctx, java.util.Collection<String> pkgs) {
        long bestTs = 0;
        String bestPkg = null;
        if (pkgs != null) {
            for (String pkg : pkgs) {
                long ts = readHeartbeat(ctx, pkg);
                if (ts > bestTs) { bestTs = ts; bestPkg = pkg; }
            }
        }
        return bestPkg;
    }

    /** XposedBridge 在当前进程里是否存在（本 App 进程一般没有，见类注释）。 */
    public static boolean isXposedBridgePresent() {
        try {
            Class.forName("de.robv.android.xposed.XposedBridge");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** LSPosed 管理器 App 装了没有。 */
    public static boolean isLsposedManagerInstalled(Context ctx) {
        try {
            ctx.getPackageManager().getPackageInfo(LSPOSED_MANAGER_PKG, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String fmtTime(long ts) {
        if (ts <= 0) return "无";
        return new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(ts));
    }
}
