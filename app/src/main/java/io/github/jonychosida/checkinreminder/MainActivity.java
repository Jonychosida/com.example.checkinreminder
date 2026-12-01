package io.github.jonychosida.checkinreminder;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.AppOpsManager;
import android.app.NotificationManager;
import android.app.TimePickerDialog;
import android.os.PowerManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.TimePicker;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 强制学习 v2.6 - 设置界面（简洁卡片式：浅灰底 + 白色圆角卡片 + 圆角主按钮）。
 * 全部用代码建界面，不依赖外部库 / XML 布局。
 * v2 改动：
 *  - 新增“运行模式”卡片：Root 模式 / 无 Root 模式一键切换，无 Root 时不碰 su，
 *    靠无障碍服务 + 前台服务（2 秒轮询）拉回；
 *  - 权限卡片从 3 项扩到 6 项：通知 / 精确闹钟 / 使用情况 / 无障碍服务 /
 *    悬浮窗 / 电池无限制，每项实时显示已授予/未授予；
 *  - 锁定卡片加 3/5/10/15 分钟快捷按钮；
 *  - 顶部状态行实时显示“运行中/未设置”和锁定倒计时。
 * 只提醒、只打开 App，打卡必须你自己在 App 里完成。
 */
public class MainActivity extends Activity {
    // ---- LSPosed 风格配色 ----
    private static final int COLOR_BG = 0xFFF2F2F7;
    private static final int COLOR_CARD = 0xFFFFFFFF;
    private static final int COLOR_TEXT = 0xFF1C1C1E;
    private static final int COLOR_HINT = 0xFF8E8E93;
    private static final int COLOR_DIVIDER = 0xFFE5E5EA;
    private static final int COLOR_ACCENT = 0xFF1976D2;
    private static final int COLOR_GREEN = 0xFF34C759;
    private static final int COLOR_RED = 0xFFFF3B30;

    private int remindHour = 20, remindMin = 0, forceHour = 22, forceMin = 0, lockMinutes = 5;
    private boolean noRootMode = false;
    private boolean autoLockOnOpen = true;

    private TextView tvRemindTime, tvForceTime, tvLockValue;
    private TextView tvLockStatus, tvNextTime, tvHeaderStatus, tvModeHint, tvDiag;
    private TextView tvXposedStatus;
    private Switch swAutoLock;
    private TextView tvPermNotif, tvPermAlarm, tvPermUsage;
    private TextView tvPermA11y, tvPermOverlay, tvPermBattery, tvPermWriteSettings;
    private Button btnModeRoot, btnModeNoRoot;
    private TextView tvSelectedCount;
    private SeekBar sbLock;
    private ListView lvApps;
    private AppAdapter appAdapter;

    private List<AppEntry> allApps = new ArrayList<AppEntry>();
    private List<AppEntry> shownApps = new ArrayList<AppEntry>();
    private Map<String, Boolean> selected = new LinkedHashMap<String, Boolean>();
    private Map<String, String> nameCache = new LinkedHashMap<String, String>();
    // v2.6：列表只先显示前 60 个 + 已选的，点“显示全部”才展开。
    // 以前一次把几百行全交给 ListView，ScrollView 里每次布局都要量一遍，
    // 滑起来就卡。搜索时搜全部，不受 60 个限制。
    private boolean showAllApps = false;
    private String appFilter = "";
    private Button btnShowAllApps;
    private static final int APP_LIST_PAGE = 60;
    // v2.6：状态文字每秒刷一次，但文字没变就不 setText。
    // 以前每秒都 setText，ScrollView 每秒重新布局一遍，也是卡的来源之一。
    private String lastLockStatusText = null;
    private String lastNextTimeText = null;
    private String lastHeaderText = null;
    private String lastXposedText = null;
    // v2.5 卡顿优化：图标不再启动时全量加载（几百个图标一起解码 + 全放内存，
    // 是打开界面卡、越滑越卡的主因）。只缓存最近 48 个可见行的图标，
    // 滑到哪行再在后台线程加载哪行的图标，加载完只刷新还在显示同一包名的行。
    private Map<String, Drawable> iconCache = new LinkedHashMap<String, Drawable>();
    private Set<String> loadingIcons = new HashSet<String>();
    private java.util.concurrent.ExecutorService iconLoader =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private int statusTick = 0;

    private Handler handler = new Handler(Looper.getMainLooper());
    private Runnable statusUpdater;

    private static class AppEntry {
        String name; String pkg; Drawable icon;
        AppEntry(String n, String p) { name = n; pkg = p; }
    }

    /** App 名只查一次 PackageManager，之后走缓存——旧版每秒刷新都重新查，是卡顿主因之一。 */
    private String cachedAppName(String pkg) {
        String n = nameCache.get(pkg);
        if (n != null) return n;
        n = ForceLauncher.appName(this, pkg);
        nameCache.put(pkg, n);
        return n;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private GradientDrawable roundedBg(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable outlineBg(int strokeColor, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.WHITE);
        d.setStroke(dp(1), strokeColor);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(roundedBg(COLOR_CARD, 16));
        if (Build.VERSION.SDK_INT >= 21) c.setElevation(dp(2));
        c.setPadding(dp(16), dp(8), dp(16), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(12));
        c.setLayoutParams(lp);
        return c;
    }

    private TextView sectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTextColor(COLOR_HINT);
        tv.setPadding(dp(4), dp(8), dp(4), dp(6));
        return tv;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(COLOR_DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        lp.setMargins(0, dp(4), 0, dp(4));
        v.setLayoutParams(lp);
        return v;
    }

    private TextView label(String text, int sizeSp, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(sizeSp);
        tv.setTextColor(COLOR_TEXT);
        if (bold) tv.setTypeface(tv.getTypeface(), android.graphics.Typeface.BOLD);
        return tv;
    }

    private TextView hint(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTextColor(COLOR_HINT);
        return tv;
    }

    private static String fmtTime(int h, int m) {
        return String.format("%02d:%02d", h, m);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ForceLauncher.ensureChannels(this);
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        loadTimes();

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(COLOR_BG);
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(24));
        sv.addView(root);
        setContentView(sv);

        // ---------- 顶部标题卡片 ----------
        LinearLayout header = card();
        header.setPadding(dp(16), dp(16), dp(16), dp(16));
        TextView title = label("强制学习", 26, true);
        header.addView(title);
        TextView sub = new TextView(this);
        sub.setText("到点提醒打卡，超时强制打开并锁定");
        sub.setTextSize(14);
        sub.setTextColor(COLOR_HINT);
        sub.setPadding(0, dp(4), 0, 0);
        header.addView(sub);
        tvHeaderStatus = new TextView(this);
        tvHeaderStatus.setTextSize(13);
        tvHeaderStatus.setTextColor(COLOR_ACCENT);
        tvHeaderStatus.setPadding(0, dp(8), 0, 0);
        header.addView(tvHeaderStatus);
        root.addView(header);

        // ---------- 0. 运行模式 ----------
        root.addView(sectionTitle("运行模式"));
        LinearLayout modeCard = card();
        modeCard.setPadding(dp(16), dp(12), dp(16), dp(12));
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        btnModeRoot = new Button(this);
        btnModeRoot.setText("Root 模式");
        btnModeRoot.setTextSize(14);
        btnModeRoot.setAllCaps(false);
        LinearLayout.LayoutParams modeHalf = new LinearLayout.LayoutParams(0, dp(44), 1f);
        modeHalf.setMargins(0, 0, dp(6), 0);
        btnModeRoot.setLayoutParams(modeHalf);
        btnModeRoot.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setNoRootMode(false); }
        });
        btnModeNoRoot = new Button(this);
        btnModeNoRoot.setText("无 Root 模式");
        btnModeNoRoot.setTextSize(14);
        btnModeNoRoot.setAllCaps(false);
        LinearLayout.LayoutParams modeHalf2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        modeHalf2.setMargins(dp(6), 0, 0, 0);
        btnModeNoRoot.setLayoutParams(modeHalf2);
        btnModeNoRoot.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setNoRootMode(true); }
        });
        modeRow.addView(btnModeRoot);
        modeRow.addView(btnModeNoRoot);
        modeCard.addView(modeRow);
        tvModeHint = hint("");
        tvModeHint.setPadding(0, dp(8), 0, dp(2));
        modeCard.addView(tvModeHint);
        root.addView(modeCard);
        refreshModeUI();

        // ---------- v2.5 LSPosed 激活检测 ----------
        root.addView(sectionTitle("LSPosed 激活"));
        LinearLayout xposedCard = card();
        xposedCard.setPadding(dp(16), dp(12), dp(16), dp(12));
        tvXposedStatus = new TextView(this);
        tvXposedStatus.setTextSize(14);
        tvXposedStatus.setTextColor(COLOR_TEXT);
        xposedCard.addView(tvXposedStatus);
        TextView xposedHint = hint("Hook 在目标 App 里跑起来时会记一次心跳。检测前先打开一次已选 App，再点“检测”。心跳只能证明 Hook 生效了，查不到 LSPosed 管理器里模块勾没勾——LSPosed 没给这个查询接口。");
        xposedHint.setPadding(0, dp(6), 0, dp(2));
        xposedCard.addView(xposedHint);
        LinearLayout xposedRow = new LinearLayout(this);
        xposedRow.setOrientation(LinearLayout.HORIZONTAL);
        xposedRow.setPadding(0, dp(8), 0, 0);
        Button btnXposedCheck = secondaryButton("检测 LSPosed 激活");
        btnXposedCheck.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                refreshXposedStatus();
                Toast.makeText(MainActivity.this, "已检测，看上面的结果", Toast.LENGTH_SHORT).show();
            }
        });
        LinearLayout.LayoutParams xHalf = new LinearLayout.LayoutParams(0, dp(44), 1f);
        xHalf.setMargins(0, 0, dp(6), 0);
        btnXposedCheck.setLayoutParams(xHalf);
        Button btnXposedOpen = secondaryButton("打开 LSPosed");
        btnXposedOpen.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    Intent i = getPackageManager().getLaunchIntentForPackage(XposedStatus.LSPOSED_MANAGER_PKG);
                    if (i != null) startActivity(i);
                    else Toast.makeText(MainActivity.this, "没装 LSPosed 管理器", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "打不开 LSPosed 管理器", Toast.LENGTH_SHORT).show();
                }
            }
        });
        LinearLayout.LayoutParams xHalf2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        xHalf2.setMargins(dp(6), 0, 0, 0);
        btnXposedOpen.setLayoutParams(xHalf2);
        xposedRow.addView(btnXposedCheck);
        xposedRow.addView(btnXposedOpen);
        xposedCard.addView(xposedRow);
        root.addView(xposedCard);

        // ---------- 1. 时间设置 ----------
        root.addView(sectionTitle("时间设置"));
        LinearLayout timeCard = card();
        timeCard.addView(timeRow("提醒时间", "每天到点发通知提醒你打卡", true));
        timeCard.addView(divider());
        timeCard.addView(timeRow("强制打开时间", "超时没打开就强制拉到前台", false));
        root.addView(timeCard);

        // ---------- 2. 锁定时间 ----------
        root.addView(sectionTitle("锁定时间"));
        LinearLayout lockCard = card();
        LinearLayout lockHead = new LinearLayout(this);
        lockHead.setOrientation(LinearLayout.HORIZONTAL);
        lockHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView lockLabel = label("锁定", 16, false);
        lockHead.addView(lockLabel);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        View spacer = new View(this);
        spacer.setLayoutParams(sp);
        lockHead.addView(spacer);
        tvLockValue = label(lockMinutes + " 分钟", 16, true);
        tvLockValue.setTextColor(COLOR_ACCENT);
        lockHead.addView(tvLockValue);
        lockCard.addView(lockHead);

        sbLock = new SeekBar(this);
        sbLock.setMax(29); // 0..29 对应 1..30 分钟（minSdk 24 没有 setMin）
        sbLock.setProgress(lockMinutes - 1);
        sbLock.setPadding(dp(4), dp(8), dp(4), dp(4));
        sbLock.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                lockMinutes = p + 1;
                tvLockValue.setText(lockMinutes + " 分钟");
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        lockCard.addView(sbLock);
        LinearLayout minMax = new LinearLayout(this);
        minMax.setOrientation(LinearLayout.HORIZONTAL);
        TextView minTv = hint("1 分钟");
        minTv.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView maxTv = hint("30 分钟");
        maxTv.setGravity(Gravity.END);
        maxTv.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        minMax.addView(minTv);
        minMax.addView(maxTv);
        lockCard.addView(minMax);
        // 快捷分钟：3 / 5 / 10 / 15
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setPadding(0, dp(6), 0, dp(2));
        int[] quick = new int[]{3, 5, 10, 15};
        for (int i = 0; i < quick.length; i++) {
            final int mins = quick[i];
            Button chip = new Button(this);
            chip.setText(mins + "分钟");
            chip.setTextSize(13);
            chip.setTextColor(COLOR_ACCENT);
            chip.setAllCaps(false);
            chip.setBackground(roundedBg(0xFFE3F0FB, 16));
            chip.setPadding(dp(8), dp(4), dp(8), dp(4));
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(0, dp(36), 1f);
            if (i > 0) chipLp.setMargins(dp(6), 0, 0, 0);
            chip.setLayoutParams(chipLp);
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    lockMinutes = mins;
                    sbLock.setProgress(lockMinutes - 1);
                    tvLockValue.setText(lockMinutes + " 分钟");
                }
            });
            chipRow.addView(chip);
        }
        lockCard.addView(chipRow);
        TextView lockHint = hint("返回键：锁定时间内直接拦住。Home / 多任务键：系统不让直接拦，按了会立刻盖锁定遮罩并拉回，遮罩上点“返回继续学习”就回去。遮罩需要开“悬浮窗”权限。");
        lockHint.setPadding(0, dp(6), 0, dp(6));
        lockCard.addView(lockHint);
        lockCard.addView(divider());
        LinearLayout autoRow = new LinearLayout(this);
        autoRow.setOrientation(LinearLayout.HORIZONTAL);
        autoRow.setGravity(Gravity.CENTER_VERTICAL);
        autoRow.setPadding(0, dp(8), 0, dp(8));
        LinearLayout autoLeft = new LinearLayout(this);
        autoLeft.setOrientation(LinearLayout.VERTICAL);
        autoLeft.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        autoLeft.addView(label("打开已选 App 就自动锁定", 15, false));
        TextView autoHint = hint("不用等到强制打开时间，手动打开也锁；需要开无障碍服务");
        autoHint.setPadding(0, dp(2), 0, 0);
        autoLeft.addView(autoHint);
        autoRow.addView(autoLeft);
        swAutoLock = new Switch(this);
        swAutoLock.setChecked(autoLockOnOpen);
        swAutoLock.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                autoLockOnOpen = swAutoLock.isChecked();
                AlarmHelper.pref(MainActivity.this).edit()
                        .putBoolean("auto_lock_on_open", autoLockOnOpen).apply();
                Toast.makeText(MainActivity.this,
                        autoLockOnOpen ? "已开：打开已选 App 就锁定" : "已关：只在强制打开时锁定",
                        Toast.LENGTH_SHORT).show();
            }
        });
        autoRow.addView(swAutoLock);
        lockCard.addView(autoRow);
        root.addView(lockCard);

        // ---------- 3. 选择应用 ----------
        root.addView(sectionTitle("选择应用"));
        LinearLayout appCard = card();
        appCard.setPadding(dp(16), dp(12), dp(16), dp(12));
        final EditText etSearch = new EditText(this);
        etSearch.setHint("搜索应用");
        etSearch.setTextSize(14);
        etSearch.setBackground(roundedBg(0xFFF2F2F7, 10));
        etSearch.setPadding(dp(12), dp(10), dp(12), dp(10));
        etSearch.setSingleLine(true);
        appCard.addView(etSearch);

        tvSelectedCount = hint("已选 0 个");
        tvSelectedCount.setPadding(dp(2), dp(8), dp(2), dp(2));
        appCard.addView(tvSelectedCount);

        lvApps = new ListView(this);
        lvApps.setDivider(null);
        lvApps.setDividerHeight(0);
        lvApps.setBackgroundColor(Color.TRANSPARENT);
        lvApps.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(360)));
        // 列表内部可滚动，不被外层 ScrollView 抢走手势
        lvApps.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
                return false;
            }
        });
        appAdapter = new AppAdapter();
        lvApps.setAdapter(appAdapter);
        appCard.addView(lvApps);
        // v2.6：默认只显示前 60 个 + 已选的，点一下才展开全部。
        btnShowAllApps = secondaryButton("显示全部应用");
        btnShowAllApps.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showAllApps = true;
                applyAppListView();
            }
        });
        LinearLayout.LayoutParams showAllLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
        showAllLp.setMargins(0, dp(8), 0, 0);
        btnShowAllApps.setLayoutParams(showAllLp);
        appCard.addView(btnShowAllApps);
        root.addView(appCard);

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                appFilter = s.toString().trim();
                filterApps(appFilter);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        buildAppList();

        // ---------- 4. 权限状态 ----------
        root.addView(sectionTitle("权限状态"));
        LinearLayout permCard = card();
        permCard.addView(permRow("通知", "没有通知就收不到提醒", 0));
        permCard.addView(divider());
        permCard.addView(permRow("精确闹钟", "到点准时提醒和强制打开", 1));
        permCard.addView(divider());
        permCard.addView(permRow("使用情况访问", "判断今天打开过没有", 2));
        permCard.addView(divider());
        permCard.addView(permRow("无障碍服务", "无 Root 锁定必需：切走立刻拉回", 3));
        permCard.addView(divider());
        permCard.addView(permRow("悬浮窗", "后台拉起被拦截时的兜底", 4));
        permCard.addView(divider());
        permCard.addView(permRow("电池无限制", "不设会被系统杀掉闹钟和服务", 5));
        permCard.addView(divider());
        permCard.addView(permRow("修改系统设置", "锁跨进程传递必需，没开锁可能读不到", 6));
        root.addView(permCard);

        // ---------- 5. 状态 ----------
        root.addView(sectionTitle("状态"));
        LinearLayout statusCard = card();
        statusCard.setPadding(dp(16), dp(14), dp(16), dp(14));
        tvLockStatus = new TextView(this);
        tvLockStatus.setTextSize(14);
        tvLockStatus.setTextColor(COLOR_TEXT);
        statusCard.addView(tvLockStatus);
        tvNextTime = new TextView(this);
        tvNextTime.setTextSize(13);
        tvNextTime.setTextColor(COLOR_HINT);
        tvNextTime.setPadding(0, dp(6), 0, 0);
        statusCard.addView(tvNextTime);
        tvDiag = new TextView(this);
        tvDiag.setTextSize(12);
        tvDiag.setTextColor(COLOR_HINT);
        tvDiag.setPadding(0, dp(8), 0, 0);
        statusCard.addView(tvDiag);
        Button btnDiag = secondaryButton("检查锁定通道");
        btnDiag.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { runLockDiag(); }
        });
        LinearLayout.LayoutParams diagLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
        diagLp.setMargins(0, dp(10), 0, 0);
        btnDiag.setLayoutParams(diagLp);
        statusCard.addView(btnDiag);
        root.addView(statusCard);

        // ---------- 保存（主按钮） ----------
        Button btnSave = new Button(this);
        btnSave.setText("保存设置并开启每天提醒");
        btnSave.setTextSize(16);
        btnSave.setTypeface(btnSave.getTypeface(), android.graphics.Typeface.BOLD);
        btnSave.setTextColor(Color.WHITE);
        btnSave.setAllCaps(false);
        btnSave.setBackground(roundedBg(COLOR_ACCENT, 12));
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(48));
        saveLp.setMargins(0, dp(4), 0, dp(12));
        btnSave.setLayoutParams(saveLp);
        btnSave.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveSettings(); }
        });
        root.addView(btnSave);

        // ---------- 两个测试按钮 ----------
        LinearLayout testRow = new LinearLayout(this);
        testRow.setOrientation(LinearLayout.HORIZONTAL);
        Button btnTestRemind = secondaryButton("测试提醒");
        btnTestRemind.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sendBroadcast(new Intent(MainActivity.this, ReminderReceiver.class)
                        .setAction(AlarmHelper.ACTION_REMIND));
                Toast.makeText(MainActivity.this, "已发送测试提醒（只列出今天没打开过的）",
                        Toast.LENGTH_SHORT).show();
            }
        });
        Button btnTestForce = secondaryButton("测试强制打开");
        btnTestForce.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { testForceOpen(); }
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(44), 1f);
        half.setMargins(0, 0, dp(6), 0);
        btnTestRemind.setLayoutParams(half);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        half2.setMargins(dp(6), 0, 0, 0);
        btnTestForce.setLayoutParams(half2);
        testRow.addView(btnTestRemind);
        testRow.addView(btnTestForce);
        root.addView(testRow);

        // ---------- 紧急解除锁定 ----------
        Button btnUnlock = new Button(this);
        btnUnlock.setText("紧急解除锁定");
        btnUnlock.setTextSize(14);
        btnUnlock.setTextColor(COLOR_RED);
        btnUnlock.setAllCaps(false);
        btnUnlock.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout.LayoutParams unlockLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        unlockLp.setMargins(0, dp(8), 0, 0);
        btnUnlock.setLayoutParams(unlockLp);
        btnUnlock.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                LockStore.clearAllLocks(MainActivity.this);
                LockOverlayManager.hide(MainActivity.this);
                stopService(new Intent(MainActivity.this, LockGuardService.class));
                refreshLockStatus();
                Toast.makeText(MainActivity.this, "已解除全部锁定", Toast.LENGTH_SHORT).show();
            }
        });
        root.addView(btnUnlock);

        TextView foot = hint("v2.6 · 只提醒、只打开 App，打卡必须你自己在 App 里完成。\n本 App 不知道、也不伪造你有没有打完卡，只判断今天打开过没有。返回键直接拦住；Home / 多任务键系统不让直接拦，按了会盖锁定遮罩并拉回，遮罩需要悬浮窗权限。锁屏时系统可能仍需解锁后才能显示强制打开的 App。");
        foot.setPadding(dp(4), dp(12), dp(4), 0);
        foot.setGravity(Gravity.CENTER);
        root.addView(foot);

        refreshPermStatus();
        refreshLockStatus();
        refreshXposedStatus();
        // v2.1 节流：锁定倒计时每秒刷一次就够了，权限状态 5 秒刷一次。
        // 旧版每秒把通知/闹钟/使用情况/无障碍/悬浮窗/电池全查一遍，是卡顿主因。
        statusUpdater = new Runnable() {
            @Override public void run() {
                statusTick++;
                refreshLockStatus();
                if (statusTick % 10 == 0) { refreshPermStatus(); refreshXposedStatus(); }
                handler.postDelayed(this, 1000);
            }
        };
        handler.post(statusUpdater);
    }

    private Button secondaryButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(14);
        b.setTextColor(COLOR_ACCENT);
        b.setAllCaps(false);
        b.setBackground(outlineBg(COLOR_ACCENT, 10));
        return b;
    }

    /** 时间设置的一行：左标签+说明，右药丸形时间按钮，点开 TimePickerDialog。 */
    private LinearLayout timeRow(String labelText, String hintText, final boolean isRemind) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        left.addView(label(labelText, 16, false));
        TextView h = hint(hintText);
        h.setPadding(0, dp(2), 0, 0);
        left.addView(h);
        row.addView(left);

        final Button pill = new Button(this);
        pill.setTextSize(16);
        pill.setTypeface(pill.getTypeface(), android.graphics.Typeface.BOLD);
        pill.setTextColor(COLOR_ACCENT);
        pill.setAllCaps(false);
        pill.setBackground(roundedBg(0xFFE3F0FB, 20));
        pill.setPadding(dp(16), dp(6), dp(16), dp(6));
        if (isRemind) {
            tvRemindTime = pill;
            pill.setText(fmtTime(remindHour, remindMin));
        } else {
            tvForceTime = pill;
            pill.setText(fmtTime(forceHour, forceMin));
        }
        pill.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int h = isRemind ? remindHour : forceHour;
                int m = isRemind ? remindMin : forceMin;
                new TimePickerDialog(MainActivity.this,
                        new TimePickerDialog.OnTimeSetListener() {
                            @Override public void onTimeSet(TimePicker view, int hour, int minute) {
                                if (isRemind) {
                                    remindHour = hour; remindMin = minute;
                                    tvRemindTime.setText(fmtTime(hour, minute));
                                } else {
                                    forceHour = hour; forceMin = minute;
                                    tvForceTime.setText(fmtTime(hour, minute));
                                }
                                refreshNextTime();
                            }
                        }, h, m, true).show();
            }
        });
        row.addView(pill);
        return row;
    }

    /** 权限状态的一行：左标签+说明，右状态文字 + “去开启”小按钮。 */
    private LinearLayout permRow(String labelText, String hintText, final int kind) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        left.addView(label(labelText, 15, false));
        TextView h = hint(hintText);
        h.setPadding(0, dp(2), 0, 0);
        left.addView(h);
        row.addView(left);

        final TextView status = new TextView(this);
        status.setTextSize(13);
        status.setPadding(0, 0, dp(8), 0);
        if (kind == 0) tvPermNotif = status;
        else if (kind == 1) tvPermAlarm = status;
        else if (kind == 2) tvPermUsage = status;
        else if (kind == 3) tvPermA11y = status;
        else if (kind == 4) tvPermOverlay = status;
        else if (kind == 5) tvPermBattery = status;
        else tvPermWriteSettings = status;
        row.addView(status);

        Button go = new Button(this);
        go.setText("去开启");
        go.setTextSize(13);
        go.setTextColor(COLOR_ACCENT);
        go.setAllCaps(false);
        go.setBackground(roundedBg(0xFFE3F0FB, 16));
        go.setPadding(dp(12), dp(4), dp(12), dp(4));
        go.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openPermission(kind); }
        });
        row.addView(go);
        return row;
    }

    private void openPermission(int kind) {
        try {
            if (kind == 0) {
                if (Build.VERSION.SDK_INT >= 33) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
                } else {
                    startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()));
                }
            } else if (kind == 1) {
                if (Build.VERSION.SDK_INT >= 31) {
                    startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                            Uri.parse("package:" + getPackageName())));
                } else {
                    Toast.makeText(this, "当前系统版本不需要精确闹钟权限", Toast.LENGTH_SHORT).show();
                }
            } else if (kind == 2) {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
                Toast.makeText(this, "请在列表里找到“强制学习”，打开“允许使用情况访问”",
                        Toast.LENGTH_LONG).show();
            } else if (kind == 3) {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                Toast.makeText(this, "在无障碍里找到“强制学习锁定服务”，打开它",
                        Toast.LENGTH_LONG).show();
            } else if (kind == 4) {
                if (Build.VERSION.SDK_INT >= 23) {
                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + getPackageName())));
                } else {
                    Toast.makeText(this, "当前系统版本不需要悬浮窗权限", Toast.LENGTH_SHORT).show();
                }
            } else if (kind == 5) {
                try {
                    startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:" + getPackageName())));
                } catch (Exception e2) {
                    startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    Toast.makeText(this, "在电池优化里把“强制学习”设成“不优化”",
                            Toast.LENGTH_LONG).show();
                }
            } else {
                if (Build.VERSION.SDK_INT >= 23) {
                    startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:" + getPackageName())));
                    Toast.makeText(this, "打开“允许修改系统设置”，锁才能跨进程传给目标 App",
                            Toast.LENGTH_LONG).show();
                }
            }
        } catch (Exception e) {
            Toast.makeText(this, "打不开设置：" + e, Toast.LENGTH_SHORT).show();
        }
    }

    private void loadTimes() {
        SharedPreferences sp = AlarmHelper.pref(this);
        remindHour = sp.getInt("remind_hour", 20);
        remindMin = sp.getInt("remind_min", 0);
        forceHour = sp.getInt("force_hour", 22);
        forceMin = sp.getInt("force_min", 0);
        lockMinutes = clamp(sp.getInt("lock_minutes", 5), 1, 30);
        noRootMode = sp.getBoolean("no_root_mode", false);
        autoLockOnOpen = sp.getBoolean("auto_lock_on_open", true);
    }

    private void setNoRootMode(boolean noRoot) {
        noRootMode = noRoot;
        AlarmHelper.pref(this).edit().putBoolean("no_root_mode", noRoot).apply();
        refreshModeUI();
        Toast.makeText(this, noRoot ? "已切换到无 Root 模式：记得开无障碍服务" : "已切换到 Root 模式",
                Toast.LENGTH_SHORT).show();
    }

    private void refreshModeUI() {
        if (btnModeRoot == null || btnModeNoRoot == null) return;
        if (noRootMode) {
            btnModeNoRoot.setBackground(roundedBg(COLOR_ACCENT, 10));
            btnModeNoRoot.setTextColor(Color.WHITE);
            btnModeRoot.setBackground(roundedBg(0xFFE3F0FB, 10));
            btnModeRoot.setTextColor(COLOR_ACCENT);
        } else {
            btnModeRoot.setBackground(roundedBg(COLOR_ACCENT, 10));
            btnModeRoot.setTextColor(Color.WHITE);
            btnModeNoRoot.setBackground(roundedBg(0xFFE3F0FB, 10));
            btnModeNoRoot.setTextColor(COLOR_ACCENT);
        }
        if (tvModeHint != null) {
            tvModeHint.setText(noRootMode
                    ? "无 Root：不用 Magisk，不用 LSPosed。靠无障碍服务 + 前台服务拉回，记得开下面“无障碍服务”和“电池无限制”。"
                    : "Root：用 su 拉起最稳，锁定靠 LSPosed Hook 拦截返回键。LSPosed 里要勾模块和目标 App 并重启。");
        }
    }

    private boolean isPreChecked(String pkg) {
        return "com.duolingo".equals(pkg)
                || "com.jiongji.andriod.BaiCiZhan".equals(pkg)
                || pkg.startsWith("com.baicizhan")
                || pkg.toLowerCase().contains("baici");
    }

    private void buildAppList() {
        // v2.1：应用列表放后台线程查，查完再回主线程刷新。
        // 旧版在 onCreate 主线程里查全部已安装 App + 读图标，打开界面就卡一下。
        if (tvSelectedCount != null) tvSelectedCount.setText("正在加载应用…");
        new Thread(new Runnable() {
            @Override public void run() {
                SharedPreferences sp = AlarmHelper.pref(MainActivity.this);
                Set<String> saved = sp.getStringSet("selected_apps", null);
                final boolean hasSaved = saved != null;
                final Set<String> savedCopy = saved == null ? null : new HashSet<String>(saved);
                Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> infos = getPackageManager().queryIntentActivities(main, 0);
                final List<AppEntry> tmp = new ArrayList<AppEntry>();
                for (ResolveInfo ri : infos) {
                    String pkg = ri.activityInfo.packageName;
                    if (pkg.equals(getPackageName())) continue;
                    String name = ri.loadLabel(getPackageManager()).toString();
                    AppEntry e = new AppEntry(name, pkg);
                    // v2.5：这里不再读图标。图标在列表滑到那行时才懒加载，
                    // 否则几百个图标一起解码，启动就卡、内存也涨。
                    tmp.add(e);
                }
                Collections.sort(tmp, new Comparator<AppEntry>() {
                    @Override public int compare(AppEntry a, AppEntry b) {
                        return a.name.compareToIgnoreCase(b.name);
                    }
                });
                handler.post(new Runnable() {
                    @Override public void run() {
                        allApps.clear();
                        selected.clear();
                        for (AppEntry e : tmp) {
                            allApps.add(e);
                            boolean checked = hasSaved ? savedCopy.contains(e.pkg) : isPreChecked(e.pkg);
                            selected.put(e.pkg, checked);
                        }
                        updateSelectedCount();
                        applyAppListView();
                    }
                });
            }
        }).start();
    }

    /** v2.6：决定列表显示哪些行。没搜、没点“显示全部”时只显示前 60 个 + 已选的。 */
    private void applyAppListView() {
        shownApps.clear();
        String q = appFilter == null ? "" : appFilter.toLowerCase();
        if (!q.isEmpty()) {
            for (AppEntry e : allApps) {
                if (e.name.toLowerCase().contains(q)
                        || e.pkg.toLowerCase().contains(q)) shownApps.add(e);
            }
        } else if (showAllApps) {
            shownApps.addAll(allApps);
        } else {
            int n = Math.min(APP_LIST_PAGE, allApps.size());
            for (int i = 0; i < n; i++) shownApps.add(allApps.get(i));
            for (AppEntry e : allApps) {
                Boolean c = selected.get(e.pkg);
                if (c != null && c && !shownApps.contains(e)) shownApps.add(e);
            }
        }
        if (btnShowAllApps != null) {
            if (!q.isEmpty() || showAllApps || allApps.size() <= APP_LIST_PAGE) {
                btnShowAllApps.setVisibility(View.GONE);
            } else {
                btnShowAllApps.setVisibility(View.VISIBLE);
                btnShowAllApps.setText("显示全部应用（共 " + allApps.size()
                        + " 个，当前显示 " + shownApps.size() + " 个）");
            }
        }
        if (appAdapter != null) appAdapter.notifyDataSetChanged();
    }

    private void filterApps(String q) {
        applyAppListView();
    }

    /** v2.5：后台单线程加载一个 App 图标，入缓存（最多 48 个，满了清最旧的）。 */
    private void loadIconAsync(final ImageView icon, final String pkg) {
        synchronized (loadingIcons) {
            if (loadingIcons.contains(pkg)) return;
            loadingIcons.add(pkg);
        }
        icon.setTag(pkg);
        iconLoader.execute(new Runnable() {
            @Override public void run() {
                Drawable d = null;
                try { d = getPackageManager().getApplicationIcon(pkg); } catch (Exception ignored) {}
                synchronized (loadingIcons) { loadingIcons.remove(pkg); }
                if (d == null) return;
                synchronized (iconCache) {
                    iconCache.put(pkg, d);
                    while (iconCache.size() > 48) {
                        String oldest = iconCache.keySet().iterator().next();
                        iconCache.remove(oldest);
                    }
                }
                final Drawable drawable = d;
                handler.post(new Runnable() {
                    @Override public void run() {
                        // 行被复用去显示别的 App 了就不贴，避免错图标
                        if (pkg.equals(icon.getTag())) icon.setImageDrawable(drawable);
                    }
                });
            }
        });
    }

    private void updateSelectedCount() {
        int n = 0;
        for (Boolean b : selected.values()) if (b != null && b) n++;
        if (tvSelectedCount != null) tvSelectedCount.setText("已选 " + n + " 个");
    }

    private class AppAdapter extends BaseAdapter {
        @Override public int getCount() { return shownApps.size(); }
        @Override public Object getItem(int p) { return shownApps.get(p); }
        @Override public long getItemId(int p) { return p; }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            // v2.1：复用 convertView + 缓存图标。旧版每次滑动都新建一整行、
            // 重新查一次图标，列表一滑就卡。
            final AppEntry e = shownApps.get(position);
            LinearLayout row;
            ImageView icon;
            TextView nameTv, pkgTv;
            final Switch sw;
            if (convertView instanceof LinearLayout) {
                row = (LinearLayout) convertView;
                Object[] holder = (Object[]) row.getTag();
                icon = (ImageView) holder[0];
                nameTv = (TextView) holder[1];
                pkgTv = (TextView) holder[2];
                sw = (Switch) holder[3];
            } else {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(8), 0, dp(8));
                icon = new ImageView(MainActivity.this);
                LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(48), dp(48));
                iconLp.setMargins(0, 0, dp(12), 0);
                icon.setLayoutParams(iconLp);
                row.addView(icon);
                LinearLayout text = new LinearLayout(MainActivity.this);
                text.setOrientation(LinearLayout.VERTICAL);
                text.setLayoutParams(new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                nameTv = label("", 15, true);
                text.addView(nameTv);
                pkgTv = hint("");
                pkgTv.setPadding(0, dp(2), 0, 0);
                text.addView(pkgTv);
                row.addView(text);
                sw = new Switch(MainActivity.this);
                row.addView(sw);
                row.setTag(new Object[]{icon, nameTv, pkgTv, sw});
            }
            // v2.5 图标懒加载：先画默认图标，缓存命中直接用，没命中就后台
            // 线程单线程顺序加载，加载完只刷新还在显示同一包名的行，
            // 滑得快也不会把错图标贴到复用的行上，也不会起一堆线程抢 CPU。
            Drawable cached;
            synchronized (iconCache) { cached = iconCache.get(e.pkg); }
            if (cached != null) {
                icon.setImageDrawable(cached);
            } else {
                icon.setImageResource(android.R.drawable.sym_def_app_icon);
                loadIconAsync(icon, e.pkg);
            }
            nameTv.setText(e.name);
            pkgTv.setText(e.pkg);
            Boolean cur = selected.get(e.pkg);
            sw.setOnClickListener(null);
            sw.setChecked(cur != null && cur);
            sw.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    selected.put(e.pkg, sw.isChecked());
                    updateSelectedCount();
                }
            });
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean next = !(selected.get(e.pkg) != null && selected.get(e.pkg));
                    selected.put(e.pkg, next);
                    sw.setChecked(next);
                    updateSelectedCount();
                }
            });
            return row;
        }
    }

    private void saveSettings() {
        int rh = clamp(remindHour, 0, 23);
        int rm = clamp(remindMin, 0, 59);
        int fh = clamp(forceHour, 0, 23);
        int fm = clamp(forceMin, 0, 59);
        int lock = clamp(lockMinutes, 1, 30);
        Set<String> sel = new HashSet<String>();
        for (Map.Entry<String, Boolean> e : selected.entrySet()) {
            if (e.getValue() != null && e.getValue()) sel.add(e.getKey());
        }
        AlarmHelper.pref(this).edit()
                .putInt("remind_hour", rh).putInt("remind_min", rm)
                .putInt("force_hour", fh).putInt("force_min", fm)
                .putInt("lock_minutes", lock)
                .putBoolean("no_root_mode", noRootMode)
                .putBoolean("auto_lock_on_open", autoLockOnOpen)
                .putStringSet("selected_apps", sel)
                .apply();
        AlarmHelper.scheduleAll(this);
        refreshNextTime();
        Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show();
    }

    /** v2.2 自检：写一个 60 秒测试锁，再从各通道读回来，看哪条通、哪条不通。 */
    private void runLockDiag() {
        String pkg = null;
        for (Map.Entry<String, Boolean> e : selected.entrySet()) {
            if (e.getValue() != null && e.getValue()) { pkg = e.getKey(); break; }
        }
        if (pkg == null) {
            Toast.makeText(this, "先勾选至少一个 App 再检查", Toast.LENGTH_SHORT).show();
            return;
        }
        long until = System.currentTimeMillis() + 60 * 1000L;
        LockStore.setLock(this, pkg, until);
        long now = System.currentTimeMillis();
        long sp = getSharedPreferences(LockStore.PREFS, MODE_PRIVATE).getLong("lock_" + pkg, 0);
        long prov = LockStore.readProviderLock(this, pkg);
        long glob = LockStore.readGlobalLock(this, pkg);
        long file = LockStore.readLockFile(pkg);
        boolean a11y = LockAccessibilityService.isEnabled(this);
        boolean canWrite = true;
        try { if (Build.VERSION.SDK_INT >= 23) canWrite = Settings.System.canWrite(this); } catch (Exception ignored) {}
        StringBuilder sb = new StringBuilder();
        sb.append("自检：").append(cachedAppName(pkg)).append("\n");
        sb.append("本进程 SP：").append(sp > now ? "通" : "不通").append("  ");
        sb.append("Provider：").append(prov > now ? "通" : "不通").append("  ");
        sb.append("Global：").append(glob > now ? "通" : "不通").append("\n");
        sb.append("锁文件：").append(file > now ? "通" : "不通").append("  ");
        sb.append("无障碍：").append(a11y ? "已开" : "未开").append("  ");
        sb.append("修改系统设置：").append(canWrite ? "已开" : "未开").append("\n");
        sb.append("自动锁定：").append(autoLockOnOpen ? "开" : "关");
        sb.append(" · 已设 60 秒测试锁，60 秒后自动解");
        if (tvDiag != null) tvDiag.setText(sb.toString());
        Toast.makeText(this, "自检完成，看状态卡片里的结果", Toast.LENGTH_SHORT).show();
        refreshLockStatus();
    }

    private void testForceOpen() {
        // v2.1 修复：旧版只锁第一个已选 App，你测第二个 App 时当然锁不住。
        // 现在把所有已选 App 都锁上，只打开第一个让你测。
        List<String> sel = new ArrayList<String>();
        for (Map.Entry<String, Boolean> e : selected.entrySet()) {
            if (e.getValue() != null && e.getValue()) sel.add(e.getKey());
        }
        if (sel.isEmpty()) {
            Toast.makeText(this, "先勾选至少一个 App", Toast.LENGTH_SHORT).show();
            return;
        }
        int lock = clamp(lockMinutes, 1, 30);
        long until = System.currentTimeMillis() + lock * 60L * 1000L;
        for (String pkg : sel) LockStore.setLock(this, pkg, until);
        String first = sel.get(0);
        ForceLauncher.forceOpen(this, first, ForceLauncher.appName(this, first));
        LockGuardService.start(this);
        AlarmHelper.scheduleLockCheck(this);
        Toast.makeText(this, "已锁定 " + sel.size() + " 个 App " + lock + " 分钟，先打开了 "
                + ForceLauncher.appName(this, first), Toast.LENGTH_SHORT).show();
    }

    private void refreshLockStatus() {
        if (tvLockStatus == null) return;
        StringBuilder sb = new StringBuilder();
        boolean any = false;
        for (Map.Entry<String, Boolean> e : selected.entrySet()) {
            long rem = LockStore.remainingMs(this, e.getKey());
            if (rem > 0) {
                any = true;
                long sec = rem / 1000;
                sb.append(cachedAppName(e.getKey()))
                        .append(" 锁定中，剩余 ").append(sec / 60).append("分")
                        .append(sec % 60).append("秒\n");
            }
        }
        if (!any) sb.append("当前没有锁定的 App");
        String lockText = sb.toString().trim();
        // v2.6：文字没变就不 setText，避免每秒触发 ScrollView 重新布局
        if (!lockText.equals(lastLockStatusText)) {
            lastLockStatusText = lockText;
            tvLockStatus.setText(lockText);
        }
        if (tvHeaderStatus != null) {
            String h = any ? "● 锁定中" : "○ 未锁定 · " + (noRootMode ? "无 Root 模式" : "Root 模式");
            if (!h.equals(lastHeaderText)) {
                lastHeaderText = h;
                tvHeaderStatus.setText(h);
            }
        }
        refreshNextTime();
    }

    /** v2.5：读 Hook 心跳，判断 LSPosed 激活没有。 */
    private void refreshXposedStatus() {
        if (tvXposedStatus == null) return;
        List<String> sel = new ArrayList<String>();
        for (Map.Entry<String, Boolean> e : selected.entrySet()) {
            if (e.getValue() != null && e.getValue()) sel.add(e.getKey());
        }
        String pkg = XposedStatus.lastHeartbeatPkg(this, sel);
        long ts = pkg == null ? 0 : XposedStatus.readHeartbeat(this, pkg);
        boolean bridge = XposedStatus.isXposedBridgePresent();
        boolean manager = XposedStatus.isLsposedManagerInstalled(this);
        StringBuilder sb = new StringBuilder();
        if (bridge) sb.append("● 已激活：XposedBridge 已注入当前进程\n");
        if (ts > 0) {
            sb.append("● 已激活：最近一次 Hook 在 ")
                    .append(XposedStatus.fmtTime(ts))
                    .append("，目标 ").append(cachedAppName(pkg)).append("\n");
            if (System.currentTimeMillis() - ts > 24L * 3600 * 1000) {
                sb.append("心跳超过一天了，重启后还没打开过已选 App 吧\n");
            }
        } else {
            sb.append("○ 未检测到 Hook 心跳\n");
        }
        if (!manager) {
            sb.append("LSPosed 管理器未安装");
        } else if (ts <= 0 && !bridge) {
            sb.append("可能原因：模块没勾选 / 作用域没勾 App / 没重启手机。\n先打开一次已选 App，再点“检测 LSPosed 激活”。");
        }
        String xposedText = sb.toString().trim();
        if (!xposedText.equals(lastXposedText)) {
            lastXposedText = xposedText;
            tvXposedStatus.setText(xposedText);
        }
        tvXposedStatus.setTextColor((ts > 0 || bridge) ? COLOR_GREEN : COLOR_RED);
    }

    private void refreshNextTime() {
        if (tvNextTime == null) return;
        String text = "下次提醒 " + fmtTime(remindHour, remindMin)
                + "  ·  下次强制打开 " + fmtTime(forceHour, forceMin);
        if (!text.equals(lastNextTimeText)) {
            lastNextTimeText = text;
            tvNextTime.setText(text);
        }
    }

    private void refreshPermStatus() {
        // 通知
        if (tvPermNotif != null) {
            boolean ok = false;
            try {
                if (Build.VERSION.SDK_INT >= 24) {
                    NotificationManager nm = (NotificationManager)
                            getSystemService(Context.NOTIFICATION_SERVICE);
                    ok = nm != null && nm.areNotificationsEnabled();
                } else ok = true;
            } catch (Exception ignored) {}
            tvPermNotif.setText(ok ? "已授予" : "未授予");
            tvPermNotif.setTextColor(ok ? COLOR_GREEN : COLOR_RED);
        }
        // 精确闹钟
        if (tvPermAlarm != null) {
            boolean ok = true;
            try {
                if (Build.VERSION.SDK_INT >= 31) {
                    AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
                    ok = am != null && am.canScheduleExactAlarms();
                }
            } catch (Exception ignored) {}
            tvPermAlarm.setText(ok ? "已授予" : "未授予");
            tvPermAlarm.setTextColor(ok ? COLOR_GREEN : COLOR_RED);
        }
        // 使用情况访问
        if (tvPermUsage != null) {
            boolean ok = false;
            try {
                AppOpsManager aom = (AppOpsManager) getSystemService(Context.APP_OPS_SERVICE);
                ok = aom != null && aom.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                        android.os.Process.myUid(), getPackageName()) == AppOpsManager.MODE_ALLOWED;
            } catch (Exception ignored) {}
            tvPermUsage.setText(ok ? "已授予" : "未授予");
            tvPermUsage.setTextColor(ok ? COLOR_GREEN : COLOR_RED);
        }
        // 无障碍服务（无 Root 锁定必需）
        if (tvPermA11y != null) {
            boolean ok = LockAccessibilityService.isEnabled(this);
            tvPermA11y.setText(ok ? "已开启" : "未开启");
            tvPermA11y.setTextColor(ok ? COLOR_GREEN : COLOR_RED);
        }
        // 悬浮窗
        if (tvPermOverlay != null) {
            boolean ok = true;
            try {
                if (Build.VERSION.SDK_INT >= 23) ok = Settings.canDrawOverlays(this);
            } catch (Exception ignored) {}
            tvPermOverlay.setText(ok ? "已授予" : "未授予");
            tvPermOverlay.setTextColor(ok ? COLOR_GREEN : COLOR_RED);
        }
        // 电池无限制
        if (tvPermBattery != null) {
            boolean ok = false;
            try {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                ok = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
            } catch (Exception ignored) {}
            tvPermBattery.setText(ok ? "已授予" : "未授予");
            tvPermBattery.setTextColor(ok ? COLOR_GREEN : COLOR_RED);
        }
        // 修改系统设置（Global 锁通道）
        if (tvPermWriteSettings != null) {
            boolean ok = true;
            try {
                if (Build.VERSION.SDK_INT >= 23) ok = Settings.System.canWrite(this);
            } catch (Exception ignored) {}
            tvPermWriteSettings.setText(ok ? "已授予" : "未授予");
            tvPermWriteSettings.setTextColor(ok ? COLOR_GREEN : COLOR_RED);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshModeUI();
        refreshPermStatus();
        refreshLockStatus();
        refreshXposedStatus();
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    @Override
    protected void onDestroy() {
        if (handler != null && statusUpdater != null) handler.removeCallbacks(statusUpdater);
        if (iconLoader != null) iconLoader.shutdownNow();
        super.onDestroy();
    }
}
