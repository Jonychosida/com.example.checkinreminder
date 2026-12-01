package io.github.jonychosida.checkinreminder;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.util.Log;

/**
 * v2.2 主锁通道：导出的 ContentProvider。
 *
 * 为什么需要它：Hook 运行在目标 App 进程里，读不到本 App 的私有
 * SharedPreferences；锁文件在很多手机上写不出去 / 读不到；
 * Settings.Global 又要“修改系统设置”权限，用户没开就写失败。
 * ContentProvider 是系统级跨进程通道：任何进程都能 query 一个
 * exported 的 Provider，不需要 root、不需要存储权限、不需要
 * WRITE_SETTINGS，系统会在 query 时自动拉起本 App 进程。
 *
 * 用法（Hook 侧）：query(content://io.github.jonychosida.checkinreminder.lock/lock/<包名>)
 * 返回一列 lock_until（毫秒时间戳）。查不到返回空 Cursor。
 * 本 App 自己的进程不走 Provider，直接读 SharedPreferences，避免循环。
 */
public class LockProvider extends ContentProvider {
    public static final String AUTHORITY = "io.github.jonychosida.checkinreminder.lock";
    private static final String TAG = "CheckInReminder";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection,
                        String[] selectionArgs, String sortOrder) {
        try {
            Context ctx = getContext();
            if (ctx == null || uri == null) return null;
            String path = uri.getPath(); // /lock/<pkg> 或 /locks 或 /heartbeat/<pkg>
            MatrixCursor c = new MatrixCursor(new String[]{"lock_until"});
            if ("/locks".equals(path)) {
                for (String pkg : LockStore.lockedPackages(ctx)) {
                    c.addRow(new Object[]{LockStore.getLockUntil(ctx, pkg)});
                }
                return c;
            }
            if (path != null && path.startsWith("/heartbeat/")) {
                String pkg = path.substring("/heartbeat/".length());
                c.addRow(new Object[]{XposedStatus.readHeartbeat(ctx, pkg)});
                return c;
            }
            if (path != null && path.startsWith("/lock/")) {
                String pkg = path.substring("/lock/".length());
                long until = LockStore.getLockUntil(ctx, pkg);
                if (until > 0) c.addRow(new Object[]{until});
                return c;
            }
            return c;
        } catch (Exception e) {
            Log.d(TAG, "LockProvider query failed: " + e);
            return null;
        }
    }

    /**
     * v2.5 Hook 心跳：Hook 侧调 call("heartbeat", pkg, {ts})，
     * 把“目标 App 进程里 Hook 跑起来了”这个事实记到本 App 的
     * SharedPreferences（key hook_<pkg>）。本 App 自己读 SP 就行，
     * 不走 Provider，避免循环。
     */
    @Override
    public android.os.Bundle call(String method, String arg, android.os.Bundle extras) {
        try {
            Context ctx = getContext();
            if (ctx == null) return null;
            if ("heartbeat".equals(method) && arg != null) {
                long ts = extras != null ? extras.getLong("ts", 0) : 0;
                if (ts <= 0) ts = System.currentTimeMillis();
                ctx.getSharedPreferences(LockStore.PREFS, Context.MODE_PRIVATE)
                        .edit().putLong("hook_" + arg, ts).apply();
                Log.d(TAG, "heartbeat recorded: " + arg + " ts=" + ts);
                android.os.Bundle out = new android.os.Bundle();
                out.putBoolean("ok", true);
                return out;
            }
        } catch (Exception e) {
            Log.d(TAG, "LockProvider call failed: " + e);
        }
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.item/lock";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) { return null; }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
