package io.github.jonychosida.checkinreminder;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * v2.3 锁定遮罩：对付 Home 键和多任务键。
 *
 * 为什么 Home / 多任务拦不住：它们是系统级按键，不经过目标 App 的
 * Activity.onBackPressed / dispatchKeyEvent，任何 LSPosed Hook 都
 * 拦不住，系统收到就直接回桌面 / 打开多任务。能做的只有两件事：
 *  1) 切走后立刻把目标 App 拉回来（无障碍 + LockGuardService 已有，
 *     1 秒内拉回，但中间会闪一下桌面 / 多任务）
 *  2) 切走后立刻盖一层全屏遮罩（本类）：遮罩盖在桌面 / 多任务上面，
 *     挡住其他 App 的操作，上面只有“返回继续学习”和“紧急解除锁定”。
 *     点返回学习就回到目标 App，遮罩自动撤掉。
 *
 * 遮罩需要“悬浮窗”权限（权限卡片里第 5 项），没开就盖不上，
 * 此时只剩拉回兜底。遮罩只在“已锁定且前台不是目标 App”时显示，
 * 回到目标 App、锁到期、点紧急解除时自动撤掉，绝不常驻。
 * 在本 App / 系统设置里不盖遮罩，否则点紧急解除时会被遮罩挡住。
 */
public class LockOverlayManager {
    private static final String TAG = "CheckInReminder";
    private static WindowManager wm;
    private static View overlayView;
    private static TextView tvInfo;
    private static Handler handler = new Handler(Looper.getMainLooper());
    private static Runnable ticker;
    private static String currentPkg;
    private static long currentUntil;

    private static int dp(Context ctx, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                ctx.getResources().getDisplayMetrics());
    }

    public static synchronized boolean isShowing() {
        return overlayView != null;
    }

    public static synchronized void show(final Context ctx0, final String pkg, final String appName, final long lockUntil) {
        final Context ctx = ctx0.getApplicationContext();
        handler.post(new Runnable() {
            @Override public void run() {
                try {
                    if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(ctx)) {
                        Log.d(TAG, "overlay skipped: no overlay permission");
                        return;
                    }
                    if (overlayView != null && pkg.equals(currentPkg)) {
                        currentUntil = lockUntil;
                        updateInfo();
                        return;
                    }
                    hideInternal();
                    currentPkg = pkg;
                    currentUntil = lockUntil;

                    LinearLayout root = new LinearLayout(ctx);
                    root.setOrientation(LinearLayout.VERTICAL);
                    root.setGravity(Gravity.CENTER);
                    root.setBackgroundColor(0xCC000000);
                    root.setPadding(dp(ctx, 24), dp(ctx, 24), dp(ctx, 24), dp(ctx, 24));

                    LinearLayout card = new LinearLayout(ctx);
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setGravity(Gravity.CENTER);
                    card.setBackgroundColor(Color.WHITE);
                    card.setPadding(dp(ctx, 24), dp(ctx, 24), dp(ctx, 24), dp(ctx, 24));
                    // 圆角用代码画一个简单的白底卡片（不用资源）
                    try {
                        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
                        d.setColor(Color.WHITE);
                        d.setCornerRadius(dp(ctx, 16));
                        card.setBackground(d);
                    } catch (Exception ignored) {}

                    TextView title = new TextView(ctx);
                    title.setText("锁定中");
                    title.setTextSize(22);
                    title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
                    title.setTextColor(0xFF1C1C1E);
                    title.setGravity(Gravity.CENTER);
                    card.addView(title);

                    tvInfo = new TextView(ctx);
                    tvInfo.setTextSize(14);
                    tvInfo.setTextColor(0xFF8E8E93);
                    tvInfo.setGravity(Gravity.CENTER);
                    tvInfo.setPadding(0, dp(ctx, 8), 0, dp(ctx, 16));
                    card.addView(tvInfo);

                    Button btnBack = new Button(ctx);
                    btnBack.setText("返回继续学习");
                    btnBack.setTextSize(16);
                    btnBack.setTypeface(btnBack.getTypeface(), android.graphics.Typeface.BOLD);
                    btnBack.setTextColor(Color.WHITE);
                    btnBack.setAllCaps(false);
                    try {
                        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
                        d.setColor(0xFF1976D2);
                        d.setCornerRadius(dp(ctx, 12));
                        btnBack.setBackground(d);
                    } catch (Exception ignored) {}
                    LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 48));
                    btnBack.setLayoutParams(btnLp);
                    btnBack.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            String p = currentPkg;
                            hide(ctx);
                            if (p != null) ForceLauncher.forceOpenQuick(ctx, p, ForceLauncher.appName(ctx, p));
                        }
                    });
                    card.addView(btnBack);

                    TextView tvUnlock = new TextView(ctx);
                    tvUnlock.setText("紧急解除锁定");
                    tvUnlock.setTextSize(14);
                    tvUnlock.setTextColor(0xFFFF3B30);
                    tvUnlock.setGravity(Gravity.CENTER);
                    tvUnlock.setPadding(0, dp(ctx, 16), 0, 0);
                    tvUnlock.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) {
                            hide(ctx);
                            try {
                                LockStore.clearAllLocks(ctx);
                            } catch (Exception ignored) {}
                            Intent it = new Intent(ctx, MainActivity.class);
                            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                            ctx.startActivity(it);
                        }
                    });
                    card.addView(tvUnlock);

                    root.addView(card);
                    overlayView = root;
                    updateInfo();

                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
                    if (Build.VERSION.SDK_INT >= 26) lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
                    else lp.type = WindowManager.LayoutParams.TYPE_PHONE;
                    lp.format = PixelFormat.TRANSLUCENT;
                    lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN;
                    lp.width = WindowManager.LayoutParams.MATCH_PARENT;
                    lp.height = WindowManager.LayoutParams.MATCH_PARENT;
                    lp.gravity = Gravity.TOP | Gravity.LEFT;
                    wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
                    wm.addView(overlayView, lp);
                    Log.d(TAG, "overlay shown for " + pkg);

                    if (ticker != null) handler.removeCallbacks(ticker);
                    ticker = new Runnable() {
                        @Override public void run() {
                            if (overlayView == null) return;
                            long rem = currentUntil - System.currentTimeMillis();
                            if (rem <= 0) { hide(ctx); return; }
                            updateInfo();
                            handler.postDelayed(this, 1000);
                        }
                    };
                    handler.postDelayed(ticker, 1000);
                } catch (Exception e) {
                    Log.d(TAG, "overlay show failed: " + e);
                    overlayView = null;
                }
            }
        });
    }

    private static void updateInfo() {
        if (tvInfo == null || currentPkg == null) return;
        long rem = Math.max(0, currentUntil - System.currentTimeMillis());
        long sec = rem / 1000;
        tvInfo.setText("按 Home / 多任务切走了，已锁定\n剩余 " + (sec / 60) + "分" + (sec % 60) + "秒，时间到了自动解除");
    }

    private static void hideInternal() {
        try {
            if (ticker != null) handler.removeCallbacks(ticker);
        } catch (Exception ignored) {}
        ticker = null;
        try {
            if (wm != null && overlayView != null) wm.removeView(overlayView);
        } catch (Exception ignored) {}
        overlayView = null;
        tvInfo = null;
        currentPkg = null;
        currentUntil = 0;
    }

    public static void hide(final Context ctx0) {
        final Context ctx = ctx0 == null ? null : ctx0.getApplicationContext();
        handler.post(new Runnable() {
            @Override public void run() { hideInternal(); }
        });
    }
}
