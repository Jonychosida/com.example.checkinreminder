package io.github.jonychosida.checkinreminder;

import android.app.Activity;
import android.content.Context;
import android.util.Log;
import android.view.KeyEvent;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 通用 LSPosed Hook，不写死包名：LSPosed 作用域里勾了哪个 App，就对哪个生效。
 *
 * v2.2 为什么 v2.1 还是锁不住（三个根因）：
 *  1) 百词斩 / 多邻国这类现代 App 根本不走 Activity.onBackPressed。
 *     它们是 AndroidX App：ComponentActivity / AppCompatActivity 自己
 *     重写了 onBackPressed 和 dispatchKeyEvent，返回走
 *     OnBackPressedDispatcher -> OnBackPressedCallback.handleOnBackPressed。
 *     Hook 基类 Activity 的方法，子类重写后根本调不到。
 *     本版改成按目标 App 的 ClassLoader 逐个 Hook 实际的类：
 *     ComponentActivity、AppCompatActivity、FragmentActivity，
 *     再加 OnBackPressedCallback.handleOnBackPressed（真正的回调入口）。
 *  2) 跨进程锁通道还是不可靠：锁文件写不出去，Global 要 WRITE_SETTINGS
 *     权限。本版加 ContentProvider（LockProvider）做主通道：任何进程
 *     都能 query，不需要 root / 存储 / WRITE_SETTINGS，系统会自动拉起
 *     本 App 进程回锁。isLocked() 优先查 Provider，再查 SP / 文件 / Global，
 *     取最大值，任何一条通了锁就生效。
 *  3) 锁只在“强制打开 / 测试”那一刻才设。用户手动打开 App 测，
 *     根本没设过锁，当然退得出去。本版加“打开已选 App 就自动锁定”
 *     （无障碍服务里做，见 LockAccessibilityService），手动打开也锁。
 *
 *  只在 lockUntil 未过期时拦截，过期自动恢复，绝不永久锁死。
 *  Home 键是系统级的，任何 Hook 都拦不住 Home，Home 切走靠
 *  LockGuardService（1 秒轮询）+ 无障碍服务（窗口变化立刻拉回）兜底。
 */
public class MainHook implements IXposedHookLoadPackage {
    private static final String TAG = "CheckInReminder";
    private static final String MODULE_PKG = "io.github.jonychosida.checkinreminder";

    private Context appContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object app = at.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) return (Context) app;
        } catch (Throwable ignored) {}
        return null;
    }

    private boolean cachedLocked = false;
    private long cachedLockedAt = 0;

    private boolean isLocked(Context ctx, String pkg) {
        // v2.11：2 秒内复用上次结果。以前每次返回/finish 检查都走
        // Provider IPC + 读文件 + 查 Global，在目标 App 里点页面就卡。
        long nowMs = System.currentTimeMillis();
        if (nowMs - cachedLockedAt < 2000) return cachedLocked;
        boolean r = isLockedSlow(ctx, pkg);
        cachedLocked = r;
        cachedLockedAt = nowMs;
        return r;
    }

    private boolean isLockedSlow(Context ctx, String pkg) {
        if (ctx == null) ctx = appContext();
        if (ctx == null) return false;
        long now = System.currentTimeMillis();
        // ① 主通道：ContentProvider
        try {
            if (LockStore.readProviderLock(ctx, pkg) > now) return true;
        } catch (Throwable ignored) {}
        // ② 本模块 SharedPreferences
        try {
            Context modCtx = ctx.createPackageContext(MODULE_PKG,
                    Context.CONTEXT_IGNORE_SECURITY);
            long until = modCtx.getSharedPreferences(LockStore.PREFS, Context.MODE_PRIVATE)
                    .getLong("lock_" + pkg, 0);
            if (until > now) return true;
        } catch (Throwable ignored) {}
        // ③ 锁文件
        try {
            if (LockStore.readLockFile(pkg) > now) return true;
        } catch (Throwable ignored) {}
        // ④ Settings.Global
        try {
            if (LockStore.readGlobalLock(ctx, pkg) > now) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    private boolean isLockedForPkg(String pkg) {
        return isLocked(appContext(), pkg);
    }

    private void hookSafely(String label, Runnable r) {
        try { r.run(); } catch (Throwable t) { Log.d(TAG, "hook " + label + " skipped: " + t); }
    }

    private XC_MethodHook backHook(final String pkg, final String where) {
        return new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Context ctx = null;
                try { ctx = (Context) param.thisObject; } catch (Throwable ignored) {}
                if (ctx == null) ctx = appContext();
                if (isLocked(ctx, pkg)) {
                    Log.d(TAG, "locked, back blocked (" + where + "): " + pkg);
                    param.setResult(null);
                }
            }
        };
    }

    private XC_MethodHook keyHook(final String pkg, final String where) {
        return new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                KeyEvent e = (KeyEvent) param.args[0];
                if (e == null || e.getKeyCode() != KeyEvent.KEYCODE_BACK) return;
                if (e.getAction() != KeyEvent.ACTION_DOWN) return;
                Context ctx = null;
                try { ctx = (Context) param.thisObject; } catch (Throwable ignored) {}
                if (ctx == null) ctx = appContext();
                if (isLocked(ctx, pkg)) {
                    Log.d(TAG, "locked, back key blocked (" + where + "): " + pkg);
                    param.setResult(true);
                }
            }
        };
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam.packageName.startsWith("android")
                || lpparam.packageName.equals(MODULE_PKG)) return;
        final String pkg = lpparam.packageName;
        final ClassLoader cl = lpparam.classLoader;

        hookSafely("onResume", new Runnable() {
            @Override public void run() {
                XposedHelpers.findAndHookMethod(Activity.class, "onResume", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        // v2.11：只记日志，不查锁。以前每次切页面（onResume）
                        // 都走一遍 Provider IPC + 读文件，在目标 App 里点页面就卡。
                        Log.d(TAG, "app opened: " + pkg);
                    }
                });
            }
        });

        // 基类 Activity：onBackPressed / dispatchKeyEvent / finish* / moveTaskToBack
        hookSafely("Activity.onBackPressed", new Runnable() {
            @Override public void run() {
                XposedHelpers.findAndHookMethod(Activity.class, "onBackPressed", backHook(pkg, "Activity.onBackPressed"));
            }
        });
        hookSafely("Activity.dispatchKeyEvent", new Runnable() {
            @Override public void run() {
                XposedHelpers.findAndHookMethod(Activity.class, "dispatchKeyEvent", KeyEvent.class, keyHook(pkg, "Activity.dispatchKeyEvent"));
            }
        });
        String[] finishMethods = new String[]{"finish", "finishAffinity", "finishAndRemoveTask", "finishAfterTransition"};
        for (final String m : finishMethods) {
            hookSafely("Activity." + m, new Runnable() {
                @Override public void run() {
                    try {
                        XposedHelpers.findAndHookMethod(Activity.class, m, new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                Activity act = (Activity) param.thisObject;
                                // v2.11：finish / finishAfterTransition 只拦根 Activity。
                                // App 内切页面经常 finish 当前页，全拦会让多邻国里
                                // 有些页面打不开；finishAffinity / finishAndRemoveTask
                                // 是退出整个任务，照拦。
                                boolean exitsApp = m.startsWith("finishA")
                                        || m.startsWith("finishAnd");
                                if (!exitsApp) {
                                    try { exitsApp = act.isTaskRoot(); }
                                    catch (Throwable ignored) { exitsApp = true; }
                                }
                                if (exitsApp && isLocked(act, pkg)) {
                                    Log.d(TAG, "locked, " + m + " blocked: " + pkg);
                                    param.setResult(null);
                                }
                            }
                        });
                    } catch (Throwable t) {
                        Log.d(TAG, "hook " + m + " skipped: " + t);
                    }
                }
            });
        }
        hookSafely("Activity.moveTaskToBack", new Runnable() {
            @Override public void run() {
                XposedHelpers.findAndHookMethod(Activity.class, "moveTaskToBack", boolean.class, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        Activity act = (Activity) param.thisObject;
                        if (isLocked(act, pkg)) {
                            Log.d(TAG, "locked, moveTaskToBack blocked: " + pkg);
                            param.setResult(true);
                        }
                    }
                });
            }
        });

        // AndroidX 实际 Activity 类：子类重写了 onBackPressed / dispatchKeyEvent，
        // 只 Hook 基类拦不住，必须按 ClassLoader 逐个 Hook。
        final String[] activityClasses = new String[]{
                "androidx.activity.ComponentActivity",
                "androidx.appcompat.app.AppCompatActivity",
                "androidx.fragment.app.FragmentActivity"
        };
        for (final String className : activityClasses) {
            hookSafely(className, new Runnable() {
                @Override public void run() {
                    try {
                        Class<?> c = Class.forName(className, false, cl);
                        try {
                            XposedHelpers.findAndHookMethod(c, "onBackPressed", backHook(pkg, className + ".onBackPressed"));
                        } catch (Throwable t) { Log.d(TAG, className + ".onBackPressed skipped: " + t); }
                        try {
                            XposedHelpers.findAndHookMethod(c, "dispatchKeyEvent", KeyEvent.class, keyHook(pkg, className + ".dispatchKeyEvent"));
                        } catch (Throwable t) { Log.d(TAG, className + ".dispatchKeyEvent skipped: " + t); }
                    } catch (Throwable t) {
                        Log.d(TAG, className + " not present, skipped");
                    }
                }
            });
        }

        // AndroidX 返回分发器 + 真正的回调入口
        hookSafely("OnBackPressedDispatcher", new Runnable() {
            @Override public void run() {
                try {
                    Class<?> c = Class.forName("androidx.activity.OnBackPressedDispatcher", false, cl);
                    XposedHelpers.findAndHookMethod(c, "onBackPressed", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (isLockedForPkg(pkg)) {
                                Log.d(TAG, "locked, dispatcher back blocked: " + pkg);
                                param.setResult(null);
                            }
                        }
                    });
                } catch (Throwable t) {
                    Log.d(TAG, "OnBackPressedDispatcher not present, skipped");
                }
            }
        });
        hookSafely("OnBackPressedCallback", new Runnable() {
            @Override public void run() {
                try {
                    Class<?> c = Class.forName("androidx.activity.OnBackPressedCallback", false, cl);
                    XposedHelpers.findAndHookMethod(c, "handleOnBackPressed", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (isLockedForPkg(pkg)) {
                                Log.d(TAG, "locked, callback back blocked: " + pkg);
                                param.setResult(null);
                            }
                        }
                    });
                } catch (Throwable t) {
                    Log.d(TAG, "OnBackPressedCallback not present, skipped");
                }
            }
        });
        // Android 13+ 手势返回回调
        hookSafely("OnBackInvokedCallback", new Runnable() {
            @Override public void run() {
                try {
                    Class<?> c = Class.forName("android.window.OnBackInvokedCallback", false, cl);
                    XposedHelpers.findAndHookMethod(c, "onBackInvoked", new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (isLockedForPkg(pkg)) {
                                Log.d(TAG, "locked, onBackInvoked blocked: " + pkg);
                                param.setResult(null);
                            }
                        }
                    });
                } catch (Throwable t) {
                    Log.d(TAG, "OnBackInvokedCallback skipped: " + t);
                }
            }
        });
    }
}
