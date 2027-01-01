package com.yg.screenkeeper;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import rikka.shizuku.Shizuku;

/**
 * 首次使用引导页：按顺序把需要的权限给齐。
 *
 * 步骤：
 *   1. Shizuku 服务是否在运行
 *   2. 给本 App 授予 Shizuku 权限
 *   3. 通知权限（前台服务通知，Android 13+ 需要）
 *   4. 电池优化白名单（防止服务被杀）
 *   5. 完成 → 进入主界面
 *
 * 每一步都实时反映当前状态，已完成的打勾。
 */
public class GuideActivity extends Activity {

    private static final int REQ_SHIZUKU = 2001;
    private static final int REQ_NOTIFY = 2002;

    private static final int BG = 0xFF0B1220;
    private static final int CARD = 0xFF131C2B;
    private static final int ACCENT = 0xFF4CC2FF;
    private static final int TEXT = 0xFFC9D6E8;
    private static final int MUTED = 0xFF7C8DA6;
    private static final int OK = 0xFF8FE388;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView tvStep1;
    private TextView tvStep2;
    private TextView tvStep3;
    private TextView tvStep4;
    private TextView tvStep5;
    private TextView tvStep6;
    private Button btnAction;
    private Button btnSkip;
    private Button btnExport;

    private final Shizuku.OnBinderReceivedListener binderListener =
            new Shizuku.OnBinderReceivedListener() {
                @Override
                public void onBinderReceived() {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            refresh();
                        }
                    });
                }
            };

    private final Shizuku.OnBinderDeadListener deadListener =
            new Shizuku.OnBinderDeadListener() {
                @Override
                public void onBinderDead() {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            refresh();
                        }
                    });
                }
            };

    private final Shizuku.OnRequestPermissionResultListener permListener =
            new Shizuku.OnRequestPermissionResultListener() {
                @Override
                public void onRequestPermissionResult(int requestCode, int grantResult) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            refresh();
                        }
                    });
                }
            };

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static GradientDrawable bg(String hex, float radius, Activity a) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(hex));
        d.setCornerRadius(radius * a.getResources().getDisplayMetrics().density);
        return d;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 已经走过引导（且 Shizuku 已授权）就直接进主界面，不重复打扰
        if (Prefs.guideDone(this) && Shell.ready()) {
            startActivity(new Intent(this, MainActivity.class));
            finish();
            return;
        }

        setContentView(buildUi());
        ShizukuDiag.install(this);
        try {
            Shizuku.addRequestPermissionResultListener(permListener);
            Shizuku.addBinderReceivedListener(binderListener);
            Shizuku.addBinderDeadListener(deadListener);
        } catch (Throwable ignored) {
        }
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onDestroy() {
        try {
            Shizuku.removeRequestPermissionResultListener(permListener);
            Shizuku.removeBinderReceivedListener(binderListener);
            Shizuku.removeBinderDeadListener(deadListener);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    /* ==================== UI ==================== */

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(36), dp(20), dp(24));
        scroll.addView(root, new ViewGroup.LayoutParams(-1, -2));

        TextView title = new TextView(this);
        title.setText("开始使用前");
        title.setTextColor(ACCENT);
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("按下面顺序把权限给齐，之后就能正常息屏守护了。\n已完成的会打勾，随时可以回来看。");
        sub.setTextColor(MUTED);
        sub.setTextSize(12);
        sub.setPadding(0, dp(8), 0, dp(20));
        sub.setLineSpacing(dp(4), 1f);
        root.addView(sub);

        tvStep1 = step(root, "1", "启动 Shizuku 服务",
                "Shizuku 需要在手机里运行着，本 App 才能借到 ADB 权限。\n没启动的话先去 Shizuku 里点「启动服务」。");

        tvStep2 = step(root, "2", "授予本应用 Shizuku 权限",
                "点下面的按钮，在 Shizuku 弹窗里选「允许」。\n没有这一步就无法关面板。");

        tvStep3 = step(root, "3", "加入电池优化白名单",
                "防止系统在息屏时把本 App 杀掉。\n这一步不强制，但强烈建议做。");

        tvStep4 = step(root, "4", "允许通知",
                "息屏守护会挂一条常驻通知，用于随时停止。\nAndroid 13 以上需要单独授权。");

        tvStep5 = step(root, "5", "悬浮窗权限",
                "用于在锁屏上显示状态提示。\n部分机型需要单独授权才能正常工作。");

        tvStep6 = step(root, "6", "应用列表权限",
                "用于读取已安装应用，供你选择要保活的目标应用。");

        // 底部按钮
        btnAction = new Button(this);
        btnAction.setAllCaps(false);
        btnAction.setTextSize(15);
        btnAction.setTextColor(Color.parseColor("#0B1220"));
        btnAction.setBackground(bg("#4CC2FF", 14, this));
        btnAction.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                doNextAction();
            }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-1, dp(52));
        alp.setMargins(0, dp(20), 0, dp(10));
        root.addView(btnAction, alp);

        btnExport = new Button(this);
        btnExport.setText("导出 ADB 权限日志");
        btnExport.setAllCaps(false);
        btnExport.setTextSize(13);
        btnExport.setTextColor(TEXT);
        GradientDrawable exBg = new GradientDrawable();
        exBg.setColor(CARD);
        exBg.setCornerRadius(12 * getResources().getDisplayMetrics().density);
        exBg.setStroke(Math.max(1, Math.round(getResources().getDisplayMetrics().density)),
                Color.parseColor("#243449"));
        btnExport.setBackground(exBg);
        btnExport.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LogExport.Result r = ShizukuDiag.export(GuideActivity.this);
                toast(r.message);
            }
        });
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, dp(44));
        elp.setMargins(0, 0, 0, dp(10));
        root.addView(btnExport, elp);

        btnSkip = new Button(this);
        btnSkip.setText("跳过，直接进入");
        btnSkip.setAllCaps(false);
        btnSkip.setTextSize(13);
        btnSkip.setTextColor(MUTED);
        btnSkip.setBackgroundColor(Color.TRANSPARENT);
        btnSkip.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finishToMain();
            }
        });
        root.addView(btnSkip, new LinearLayout.LayoutParams(-1, dp(44)));

        return scroll;
    }

    private TextView step(LinearLayout parent, String num, String title, String desc) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(bg("#131C2B", 14, this));
        card.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, dp(10));
        parent.addView(card, lp);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(head);

        TextView badge = new TextView(this);
        badge.setText(num);
        badge.setTextSize(12);
        badge.setTextColor(Color.parseColor("#0B1220"));
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(bg("#4CC2FF", 20, this));
        head.addView(badge, new LinearLayout.LayoutParams(dp(24), dp(24)));

        TextView t = new TextView(this);
        t.setText("  " + title);
        t.setTextColor(TEXT);
        t.setTextSize(15);
        head.addView(t);

        View sp = new View(this);
        head.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView state = new TextView(this);
        state.setText("待完成");
        state.setTextColor(MUTED);
        state.setTextSize(11);
        head.addView(state);

        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextColor(MUTED);
        d.setTextSize(11);
        d.setPadding(0, dp(8), 0, 0);
        d.setLineSpacing(dp(3), 1f);
        card.addView(d);

        return state;
    }

    /* ==================== 逻辑 ==================== */

    private void refresh() {
        boolean shizukuRunning = false;
        boolean shizukuGranted = false;
        try {
            shizukuRunning = Shizuku.pingBinder();
            shizukuGranted = shizukuRunning
                    && Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
        }
        boolean notifyOk = hasNotify();
        boolean batteryOk = ignoredBattery();
        boolean overlayOk = hasOverlay();
        boolean appListOk = hasAppList();

        setState(tvStep1, shizukuRunning, shizukuRunning ? "已运行" : "未运行");
        setState(tvStep2, shizukuGranted, shizukuGranted ? "已授权" : "未授权");
        setState(tvStep3, batteryOk, batteryOk ? "已加入" : "未加入");
        setState(tvStep4, notifyOk, notifyOk ? "已允许" : "未允许");
        setState(tvStep5, overlayOk, overlayOk ? "已允许" : "未允许");
        setState(tvStep6, appListOk, appListOk ? "已允许" : "未允许");

        if (!shizukuRunning) {
            btnAction.setText("去启动 Shizuku");
        } else if (!shizukuGranted) {
            btnAction.setText("申请 Shizuku 权限");
        } else if (!batteryOk) {
            btnAction.setText("加入电池优化白名单");
        } else if (!notifyOk) {
            btnAction.setText("允许通知");
        } else if (!overlayOk) {
            btnAction.setText("允许悬浮窗");
        } else if (!appListOk) {
            btnAction.setText("允许应用列表");
        } else {
            btnAction.setText("全部就绪，进入应用");
        }
    }

    private void setState(TextView tv, boolean ok, String text) {
        if (tv == null) return;
        tv.setText(ok ? "✓ " + text : text);
        tv.setTextColor(Color.parseColor(ok ? "#8FE388" : "#7C8DA6"));
    }

    private boolean hasNotify() {
        try {
            if (Build.VERSION.SDK_INT < 33) return true;
            return checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 悬浮窗权限 */
    private boolean hasOverlay() {
        try {
            return Settings.canDrawOverlays(this);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 应用列表权限：Android 11+ 用 QUERY_ALL_PACKAGES 权限，低版本自动拥有 */
    private boolean hasAppList() {
        try {
            if (Build.VERSION.SDK_INT < 30) return true;
            return checkSelfPermission("android.permission.QUERY_ALL_PACKAGES")
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            // 有些 ROM 不支持该权限查询，视为已拥有
            return true;
        }
    }

    private boolean ignoredBattery() {
        try {
            android.os.PowerManager pm =
                    (android.os.PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void doNextAction() {
        boolean shizukuRunning = false;
        boolean shizukuGranted = false;
        try {
            shizukuRunning = Shizuku.pingBinder();
            shizukuGranted = shizukuRunning
                    && Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
        }

        if (!shizukuRunning) {
            ShizukuDiag.event("未运行 → 打开 Shizuku 应用");
            openApp("moe.shizuku.privileged.api");
            return;
        }
        if (!shizukuGranted) {
            try {
                ShizukuDiag.event("调用 Shizuku.requestPermission(" + REQ_SHIZUKU + ")");
                Shizuku.requestPermission(REQ_SHIZUKU);
            } catch (Throwable t) {
                ShizukuDiag.event("requestPermission 异常: " + t);
                toast("请求失败: " + t.getMessage());
            }
            return;
        }
        if (!ignoredBattery()) {
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Throwable t) {
                toast("请手动在电池设置里允许后台运行");
            }
            return;
        }
        if (!hasNotify()) {
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFY);
                }
            } catch (Throwable t) {
                openNotificationSettings();
            }
            return;
        }
        if (!hasOverlay()) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Throwable t) {
                toast("请到设置里允许悬浮窗");
            }
            return;
        }
        if (!hasAppList()) {
            try {
                requestPermissions(new String[]{"android.permission.QUERY_ALL_PACKAGES"}, 2003);
            } catch (Throwable t) {
                toast("请到设置里允许读取应用列表");
            }
            return;
        }
        finishToMain();
    }

    private void openNotificationSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private void openApp(String pkg) {
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) {
            toast("没装 Shizuku");
            return;
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (Throwable t) {
            toast("打开失败: " + t.getMessage());
        }
    }

    private void finishToMain() {
        Prefs.setGuideDone(this, true);
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show();
    }
}
