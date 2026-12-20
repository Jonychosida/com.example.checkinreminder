package io.github.jonychosida.checkinreminder;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.Settings;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 锁定状态的存储。只记录“到什么时候之前不许退出”，不记录、不伪造任何打卡结果。
 *
 * v2.1 诊断：v2.0 的锁文件在很多手机上还是写不出去 / 读不到——
 *  普通 App 没有权限往 /data/local/tmp 写，/sdcard/CheckInReminder 在
 *  Android 11+ 受分区存储限制，目标 App 进程读不到。
 *  所以锁要同时写 4 条通道，Hook 读的时候取最大值，任何一条通了锁就生效：
 *   ① 本 App SharedPreferences（本进程最准）
 *   ② Settings.Global（新增主通道：任何 App 都能读 Global 设置，
 *      不需要 root、不需要存储权限，只需要本 App 有“修改系统设置”权限；
 *      没给这个权限时写会失败，静默跳过，不影响其他通道）
 *   ③ 锁文件 /data/local/tmp + /sdcard/CheckInReminder（旧通道，保留）
 *   ④ root 写锁文件：有 root 时用 su 把锁文件写到 /data/local/tmp 并 chmod 644，
 *      绕过普通 App 写不进 /data/local/tmp 的问题
 */
public class LockStore {
    public static final String PREFS = "checkin";
    // v2.11：进程内缓存。锁只由本 App 写，写的时候同步更新缓存，
    // 读的时候直接用缓存，不再每次读文件 + 查 Settings.Global。
    // 以前无障碍服务每次窗口变化都走一遍磁盘+IPC，在目标 App 里点页面就卡。
    private static final Map<String, Long> cache = new HashMap<String, Long>();
    private static final String TAG = "CheckInReminder";

    public static String globalKey(String pkg) {
        return "cir_lock_" + pkg.replace('.', '_');
    }

    /** 读 Global 通道。没有 Context 时返回 0。 */
    public static long readGlobalLock(Context ctx, String pkg) {
        if (ctx == null) return 0;
        try {
            String v = Settings.Global.getString(ctx.getContentResolver(), globalKey(pkg));
            if (v == null || v.isEmpty()) return 0;
            return Long.parseLong(v.trim());
        } catch (Exception ignored) {
            return 0;
        }
    }

    /** v2.2：查 ContentProvider 锁通道。任何进程都能查，不需要特殊权限。 */
    public static long readProviderLock(Context ctx, String pkg) {
        if (ctx == null) return 0;
        Cursor c = null;
        try {
            Uri uri = Uri.parse("content://io.github.jonychosida.checkinreminder.lock/lock/" + pkg);
            c = ctx.getContentResolver().query(uri, new String[]{"lock_until"}, null, null, null);
            if (c != null && c.moveToFirst()) {
                return c.getLong(0);
            }
        } catch (Exception e) {
            Log.d(TAG, "read Provider lock failed: " + e);
        } finally {
            try { if (c != null) c.close(); } catch (Exception ignored) {}
        }
        return 0;
    }

    public static void writeGlobalLock(Context ctx, String pkg, long lockUntil) {
        if (ctx == null) return;
        try {
            Settings.Global.putString(ctx.getContentResolver(), globalKey(pkg),
                    String.valueOf(lockUntil));
        } catch (Exception e) {
            Log.d(TAG, "write Global lock failed (need WRITE_SETTINGS?): " + e);
        }
    }

    public static long getLockUntil(Context ctx, String pkg) {
        Long c = cache.get(pkg);
        if (c != null) return c;
        long v = 0;
        try {
            v = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getLong("lock_" + pkg, 0);
        } catch (Exception ignored) {}
        long until = Math.max(Math.max(v, readLockFile(pkg)), readGlobalLock(ctx, pkg));
        cache.put(pkg, until);
        return until;
    }

    public static boolean isLocked(Context ctx, String pkg) {
        return getLockUntil(ctx, pkg) > System.currentTimeMillis();
    }

    public static long remainingMs(Context ctx, String pkg) {
        return Math.max(0, getLockUntil(ctx, pkg) - System.currentTimeMillis());
    }

    public static void setLock(Context ctx, String pkg, long lockUntil) {
        cache.put(pkg, lockUntil);
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong("lock_" + pkg, lockUntil).apply();
        writeGlobalLock(ctx, pkg, lockUntil);
        writeLockFile(pkg, lockUntil);
        writeLockFileWithRoot(pkg, lockUntil);
        Log.d(TAG, "setLock " + pkg + " until=" + lockUntil
                + " global=" + readGlobalLock(ctx, pkg)
                + " file=" + readLockFile(pkg));
    }

    public static void clearLock(Context ctx, String pkg) {
        cache.put(pkg, 0L);
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove("lock_" + pkg).apply();
        writeGlobalLock(ctx, pkg, 0);
        writeLockFile(pkg, 0);
        writeLockFileWithRoot(pkg, 0);
    }

    public static void clearAllLocks(Context ctx) {
        cache.clear();
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Set<String> pkgs = new HashSet<String>();
        for (String k : sp.getAll().keySet()) {
            if (k.startsWith("lock_")) pkgs.add(k.substring(5));
        }
        SharedPreferences.Editor e = sp.edit();
        for (String p : pkgs) e.remove("lock_" + p);
        e.apply();
        for (String p : pkgs) {
            writeGlobalLock(ctx, p, 0);
            writeLockFile(p, 0);
            writeLockFileWithRoot(p, 0);
        }
    }

    public static Set<String> lockedPackages(Context ctx) {
        Set<String> out = new HashSet<String>();
        long now = System.currentTimeMillis();
        for (String k : ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getAll().keySet()) {
            if (k.startsWith("lock_")) {
                String pkg = k.substring(5);
                if (getLockUntil(ctx, pkg) > now) out.add(pkg);
            }
        }
        return out;
    }

    // ---- 共享锁文件（供 Hook 进程读取） ----
    public static String lockFileName(String pkg) {
        return "cir_lock_" + pkg.replace('.', '_') + ".txt";
    }

    private static void writeOne(File f, String content) throws Exception {
        FileOutputStream os = new FileOutputStream(f);
        os.write(content.getBytes("UTF-8"));
        os.close();
        try { f.setReadable(true, false); } catch (Exception ignored) {}
        try { f.setWritable(true, true); } catch (Exception ignored) {}
        try { Runtime.getRuntime().exec(new String[]{"chmod", "644", f.getAbsolutePath()}); } catch (Exception ignored) {}
    }

    /** 有 root 时用 su 写锁文件，2 秒超时，不等授权弹窗拖太久。 */
    public static void writeLockFileWithRoot(String pkg, long lockUntil) {
        try {
            String path = "/data/local/tmp/" + lockFileName(pkg);
            String cmd = "echo " + lockUntil + " > " + path + " && chmod 644 " + path;
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            boolean done = p.waitFor(2000, java.util.concurrent.TimeUnit.MILLISECONDS);
            Log.d(TAG, "root write lock " + pkg + " done=" + done + " exit=" + (done ? p.exitValue() : -1));
        } catch (Exception e) {
            Log.d(TAG, "root write lock failed (no root?): " + e);
        }
    }

    public static void writeLockFile(String pkg, long lockUntil) {
        String content = String.valueOf(lockUntil);
        try {
            File f = new File("/data/local/tmp", lockFileName(pkg));
            writeOne(f, content);
        } catch (Exception e) {
            Log.d(TAG, "write /data/local/tmp lock failed: " + e);
        }
        try {
            File dir = new File(Environment.getExternalStorageDirectory(), "CheckInReminder");
            dir.mkdirs();
            File f = new File(dir, lockFileName(pkg));
            writeOne(f, content);
        } catch (Exception e) {
            Log.d(TAG, "write sdcard lock failed: " + e);
        }
        try {
            File dir2 = new File(Environment.getExternalStorageDirectory(),
                    "Android/data/io.github.jonychosida.checkinreminder/files");
            dir2.mkdirs();
            writeOne(new File(dir2, lockFileName(pkg)), content);
        } catch (Exception e) {
            Log.d(TAG, "write external files lock failed: " + e);
        }
    }

    public static long readLockFile(String pkg) {
        long best = 0;
        File[] candidates = new File[]{
                new File("/data/local/tmp", lockFileName(pkg)),
                new File(Environment.getExternalStorageDirectory(),
                        "CheckInReminder/" + lockFileName(pkg))
        };
        for (File f : candidates) {
            try {
                if (!f.exists()) continue;
                BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                String line = r.readLine();
                r.close();
                if (line != null) best = Math.max(best, Long.parseLong(line.trim()));
            } catch (Exception ignored) {}
        }
        return best;
    }
}
