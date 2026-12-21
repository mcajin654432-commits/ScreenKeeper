package com.yg.screenkeeper;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import rikka.shizuku.Shizuku;

/**
 * 主界面：顶栏 + 三个 Tab（主页 / 日志 / 设置）+ 底栏。
 *
 * 主页：状态、目标应用、息屏保活（主操作）
 * 日志：运行日志、导出、清空
 * 设置：Shizuku 权限、面板测试、息屏时长、选项、系统授权、引导
 */
public class MainActivity extends Activity {

    private static final int REQ_SHIZUKU = 1001;
    private static final int REQ_PICK = 1002;

    /* 配色 */
    private static final int C_BG = 0xFF0B1220;
    private static final int C_CARD = 0xFF131C2B;
    private static final int C_ACCENT = 0xFF4CC2FF;
    private static final int C_TEXT = 0xFFC9D6E8;
    private static final int C_TITLE = 0xFFE6EEF9;
    private static final int C_MUTED = 0xFF7C8DA6;
    private static final int C_OK = 0xFF8FE388;
    private static final int C_ERR = 0xFFFF8A80;
    private static final int C_PRIMARY = 0xFF12467A;

    private static final String[] TAB_NAMES = {"息屏守护", "日志", "设置"};
    private static final int[] TAB_ICONS = {
            R.drawable.ic_tab_home, R.drawable.ic_tab_log, R.drawable.ic_tab_settings
    };

    private static final int TAB_HOME = 0;
    private static final int TAB_LOG = 1;
    private static final int TAB_SETTINGS = 2;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private int currentTab = TAB_HOME;

    /* 顶栏 */
    /** 顶栏标题：只显示当前页名字 */
    private TextView topTitle;

    /* 内容区 */
    private FrameLayout content;
    private View pageHome;
    private View pageLog;
    private View pageSettings;

    /* 底栏 */
    private LinearLayout[] navItems = new LinearLayout[3];

    /* 主页控件 */
    private TextView tvState;
    private TextView tvTarget;
    private ImageView ivTargetIcon;
    private TextView tvShizukuMini;
    private Button btnStart;

    /* 日志页 */
    private TextView tvLog;

    /* 设置页 */
    private TextView tvShizuku;
    private Switch swFront;
    private EditText etInterval;
    private EditText etHold;
    private TextView tvHoldHint;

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

    private final BroadcastReceiver statusRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refresh();
        }
    };

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private static GradientDrawable bg(int color, float radiusDp, Activity a) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusDp * a.getResources().getDisplayMetrics().density);
        return d;
    }

    private static GradientDrawable strokeBg(int fill, int stroke, float radiusDp, Activity a) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusDp * a.getResources().getDisplayMetrics().density);
        d.setStroke(Math.max(1, Math.round(a.getResources().getDisplayMetrics().density)), stroke);
        return d;
    }

    /* ==================== 生命周期 ==================== */

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildRoot());

        try {
            Shizuku.addRequestPermissionResultListener(permListener);
            Shizuku.addBinderReceivedListener(new Shizuku.OnBinderReceivedListener() {
                @Override
                public void onBinderReceived() {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            refresh();
                        }
                    });
                }
            });
        } catch (Throwable ignored) {
        }

        IntentFilter f = new IntentFilter(KeepService.ACTION_STATUS);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(statusRx, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(statusRx, f);
        }

        switchTab(TAB_HOME);
        refresh();

        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                refresh();
            }
        }, 1200);

        // 自保活：用户按电源键撤销过就跳过
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (!Shell.ready()) return;
                if (Prefs.keepAliveRevoked(MainActivity.this)) {
                    Log.append(MainActivity.this, "保活已撤销，跳过自保活\n");
                    return;
                }
                DisplayController.keepSelf(MainActivity.this);
            }
        }, "self-keepalive").start();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onDestroy() {
        try {
            unregisterReceiver(statusRx);
        } catch (Throwable ignored) {
        }
        try {
            Shizuku.removeRequestPermissionResultListener(permListener);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK && resultCode == RESULT_OK) {
            String pkg = data != null ? data.getStringExtra(AppPickerActivity.EXTRA_SELECTED) : null;
            if (pkg != null && !pkg.isEmpty()) {
                Prefs.setTarget(this, pkg);
            }
            refresh();
        }
    }

    /* ==================== 骨架：顶栏 / 内容 / 底栏 ==================== */

    private View buildRoot() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);

        root.addView(buildTopBar(), new LinearLayout.LayoutParams(-1, dp(56)));

        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1f));

        pageHome = buildHomePage();
        pageLog = buildLogPage();
        pageSettings = buildSettingsPage();
        content.addView(pageHome);
        content.addView(pageLog);
        content.addView(pageSettings);

        root.addView(buildBottomBar(), new LinearLayout.LayoutParams(-1, dp(58)));
        return root;
    }

    /** 顶栏：只显示当前页标题，不可点击，切换由底栏负责 */
    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(C_CARD);
        bar.setPadding(dp(20), 0, dp(20), 0);

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(24), dp(24));
        llp.setMargins(0, 0, dp(10), 0);
        bar.addView(logo, llp);

        topTitle = new TextView(this);
        topTitle.setTextSize(17);
        topTitle.setTextColor(C_TITLE);
        topTitle.setTypeface(Typeface.DEFAULT_BOLD);
        bar.addView(topTitle);

        return bar;
    }

    /** 底栏：三个按钮 */
    private View buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(C_CARD);
        bar.setPadding(0, dp(4), 0, dp(4));

        String[] names = {"主页", "日志", "设置"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            // 两个轴都居中：子控件按此对齐
            item.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL);
            item.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    switchTab(idx);
                }
            });

            // 短横线：选中指示，固定宽度居中
            View dot = new View(this);
            dot.setBackground(bg(C_MUTED, 8, this));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(18), dp(3));
            dlp.setMargins(0, 0, 0, dp(4));
            dlp.gravity = Gravity.CENTER_HORIZONTAL;
            item.addView(dot, dlp);

            // 图标：文字上方
            ImageView icon = new ImageView(this);
            icon.setImageResource(TAB_ICONS[i]);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(22), dp(22));
            ilp.gravity = Gravity.CENTER_HORIZONTAL;
            item.addView(icon, ilp);

            // 文字
            TextView t = new TextView(this);
            t.setText(names[i]);
            t.setTextSize(11);
            t.setGravity(Gravity.CENTER);
            t.setIncludeFontPadding(false);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp.gravity = Gravity.CENTER_HORIZONTAL;
            item.addView(t, tlp);

            bar.addView(item, new LinearLayout.LayoutParams(0, -1, 1f));
            navItems[i] = item;
        }
        return bar;
    }

    private void switchTab(int idx) {
        currentTab = idx;
        pageHome.setVisibility(idx == TAB_HOME ? View.VISIBLE : View.GONE);
        pageLog.setVisibility(idx == TAB_LOG ? View.VISIBLE : View.GONE);
        pageSettings.setVisibility(idx == TAB_SETTINGS ? View.VISIBLE : View.GONE);

        // 顶栏只显示当前页名字
        if (topTitle != null) {
            topTitle.setText(TAB_NAMES[idx]);
        }

        for (int i = 0; i < 3; i++) {
            boolean sel = i == idx;
            if (navItems[i] != null) {
                LinearLayout item = navItems[i];
                // 子控件顺序：dot(0), icon(1), label(2)
                TextView label = (TextView) item.getChildAt(2);
                label.setTextColor(sel ? C_ACCENT : C_MUTED);
                ImageView icon = (ImageView) item.getChildAt(1);
                icon.setColorFilter(sel ? C_ACCENT : C_MUTED);
                View dot = item.getChildAt(0);
                dot.setBackground(bg(sel ? C_ACCENT : C_MUTED, 8, this));
            }
        }
        if (idx == TAB_LOG) refreshLog();
    }

    /* ==================== 主页 ==================== */

    private View buildHomePage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(C_BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(16));
        scroll.addView(root, new ViewGroup.LayoutParams(-1, -2));

        // 状态卡
        LinearLayout card = card(root, "状态");
        tvState = new TextView(this);
        tvState.setTextSize(12);
        tvState.setTextColor(C_TEXT);
        tvState.setLineSpacing(dp(3), 1f);
        tvState.setPadding(0, dp(8), 0, dp(4));
        card.addView(tvState);

        tvShizukuMini = new TextView(this);
        tvShizukuMini.setTextSize(11);
        tvShizukuMini.setTextColor(C_MUTED);
        tvShizukuMini.setPadding(0, 0, 0, dp(4));
        card.addView(tvShizukuMini);

        // 目标应用卡：图标 + 文字一行
        LinearLayout card2 = card(root, "目标应用");
        LinearLayout targetRow = new LinearLayout(this);
        targetRow.setOrientation(LinearLayout.HORIZONTAL);
        targetRow.setGravity(Gravity.CENTER_VERTICAL);
        targetRow.setPadding(0, dp(8), 0, dp(10));

        ivTargetIcon = new ImageView(this);
        ivTargetIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        iconLp.setMargins(0, 0, dp(12), 0);
        targetRow.addView(ivTargetIcon, iconLp);

        tvTarget = new TextView(this);
        tvTarget.setTextSize(13);
        tvTarget.setTextColor(C_TEXT);
        tvTarget.setLineSpacing(dp(2), 1f);
        targetRow.addView(tvTarget, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        card2.addView(targetRow);

        LinearLayout row2 = row(card2);
        row2.addView(btn("选择应用", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivityForResult(new Intent(MainActivity.this, AppPickerActivity.class), REQ_PICK);
            }
        }));
        row2.addView(btn("输入包名", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                PackageDialog.show(MainActivity.this, new Runnable() {
                    @Override
                    public void run() {
                        refresh();
                    }
                });
            }
        }));

        // 主操作
        LinearLayout card3 = card(root, "息屏保活");
        btnStart = new Button(this);
        btnStart.setAllCaps(false);
        btnStart.setText("开始息屏保活");
        btnStart.setTextSize(16);
        btnStart.setTextColor(Color.WHITE);
        btnStart.setGravity(Gravity.CENTER);
        btnStart.setTypeface(Typeface.DEFAULT_BOLD);
        btnStart.setBackground(bg(C_PRIMARY, 14, this));
        btnStart.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (KeepService.isRunning()) {
                    KeepService.stop(MainActivity.this);
                    ui.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            refresh();
                        }
                    }, 600);
                } else {
                    if (!checkReady()) return;
                    showHoldDurationDialog();
                }
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, dp(56));
        blp.setMargins(0, dp(10), 0, dp(2));
        card3.addView(btnStart, blp);

        return scroll;
    }

    /* ==================== 日志页 ==================== */

    private View buildLogPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_BG);
        root.setPadding(dp(16), dp(16), dp(16), dp(8));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(bar);

        TextView title = new TextView(this);
        title.setText("运行日志");
        title.setTextColor(C_TITLE);
        title.setTextSize(15);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        bar.addView(btn("导出", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportLog();
            }
        }));
        bar.addView(btn("清空", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Log.clear(MainActivity.this);
                refreshLog();
                toast("已清空");
            }
        }));

        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(bg(C_CARD, 12, this));
        scroll.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, 0, 1f);
        slp.setMargins(0, dp(10), 0, 0);
        root.addView(scroll, slp);

        tvLog = new TextView(this);
        tvLog.setTextSize(10);
        tvLog.setTextColor(C_MUTED);
        tvLog.setTypeface(Typeface.MONOSPACE);
        tvLog.setLineSpacing(dp(2), 1f);
        scroll.addView(tvLog);

        return root;
    }

    /* ==================== 设置页 ==================== */

    private View buildSettingsPage() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(C_BG);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(16), dp(16), dp(16));
        scroll.addView(root, new ViewGroup.LayoutParams(-1, -2));

        // Shizuku
        LinearLayout card1 = card(root, "Shizuku");
        tvShizuku = new TextView(this);
        tvShizuku.setTextSize(12);
        tvShizuku.setTextColor(C_TEXT);
        tvShizuku.setPadding(0, dp(8), 0, dp(8));
        card1.addView(tvShizuku);

        LinearLayout row1 = row(card1);
        row1.addView(btn("申请授权", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestShizuku();
            }
        }));
        row1.addView(btn("打开 Shizuku", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openApp("moe.shizuku.privileged.api");
            }
        }));
        row1.addView(btn("权限引导", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setGuideDone(MainActivity.this, false);
                startActivity(new Intent(MainActivity.this, GuideActivity.class));
            }
        }));

        // 息屏时长
        LinearLayout card2 = card(root, "息屏时长");
        LinearLayout rowH = row(card2);
        etHold = new EditText(this);
        etHold.setInputType(InputType.TYPE_CLASS_NUMBER);
        etHold.setText(String.valueOf(Prefs.holdMinutes(this)));
        etHold.setTextColor(C_TEXT);
        etHold.setTextSize(13);
        etHold.setBackground(bg(C_BG, 8, this));
        etHold.setPadding(dp(10), dp(8), dp(10), dp(8));
        rowH.addView(etHold, new LinearLayout.LayoutParams(dp(70), -2));

        TextView unit = new TextView(this);
        unit.setText(" 分钟");
        unit.setTextColor(C_MUTED);
        unit.setTextSize(12);
        rowH.addView(unit);

        View sp = new View(this);
        rowH.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));

        rowH.addView(btn("保存", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    int m = Integer.parseInt(etHold.getText().toString().trim());
                    Prefs.setHoldMinutes(MainActivity.this, Math.max(0, Math.min(1440, m)));
                } catch (Throwable ignored) {
                }
                etHold.setText(String.valueOf(Prefs.holdMinutes(MainActivity.this)));
                updateHoldHint();
                toast("已保存");
            }
        }));
        rowH.addView(btn("无限制", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.setHoldMinutes(MainActivity.this, 0);
                etHold.setText("0");
                updateHoldHint();
                toast("已设为无限制");
            }
        }));

        tvHoldHint = new TextView(this);
        tvHoldHint.setTextSize(11);
        tvHoldHint.setPadding(0, dp(8), 0, 0);
        card2.addView(tvHoldHint);
        updateHoldHint();

        // 选项
        LinearLayout card3 = card(root, "选项");
        swFront = new Switch(this);
        swFront.setText("目标掉到后台就拉回前台");
        swFront.setTextColor(C_TEXT);
        swFront.setTextSize(12);
        swFront.setChecked(Prefs.autoFront(this));
        swFront.setPadding(0, dp(8), 0, dp(6));
        swFront.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                Prefs.setAutoFront(MainActivity.this, checked);
            }
        });
        card3.addView(swFront);

        LinearLayout row3 = row(card3);
        TextView tl = new TextView(this);
        tl.setText("巡检间隔");
        tl.setTextColor(C_MUTED);
        tl.setTextSize(12);
        tl.setGravity(Gravity.CENTER_VERTICAL);
        row3.addView(tl);

        etInterval = new EditText(this);
        etInterval.setInputType(InputType.TYPE_CLASS_NUMBER);
        etInterval.setText(String.valueOf(Prefs.interval(this)));
        etInterval.setTextColor(C_TEXT);
        etInterval.setTextSize(13);
        etInterval.setBackground(bg(C_BG, 8, this));
        etInterval.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(dp(70), -2);
        elp.setMargins(dp(8), 0, dp(8), 0);
        row3.addView(etInterval, elp);

        TextView unit2 = new TextView(this);
        unit2.setText("秒");
        unit2.setTextColor(C_MUTED);
        unit2.setTextSize(12);
        row3.addView(unit2);

        View sp2 = new View(this);
        row3.addView(sp2, new LinearLayout.LayoutParams(0, 1, 1f));

        row3.addView(btn("保存", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    int s = Integer.parseInt(etInterval.getText().toString().trim());
                    Prefs.setInterval(MainActivity.this, Math.max(5, Math.min(600, s)));
                } catch (Throwable ignored) {
                }
                etInterval.setText(String.valueOf(Prefs.interval(MainActivity.this)));
                toast("已保存");
            }
        }));

        // 面板测试
        LinearLayout card4 = card(root, "面板测试");
        LinearLayout row4 = row(card4);
        row4.addView(btn("仅关面板测试", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (!Shell.ready()) {
                    toast("先给 Shizuku 授权");
                    return;
                }
                showTestConfirm();
            }
        }));

        // 系统授权
        LinearLayout card5 = card(root, "系统授权");
        LinearLayout row5 = row(card5);
        row5.addView(btn("通知权限", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                startActivity(i);
            }
        }));
        row5.addView(btn("电池白名单", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            }
        }));

        return scroll;
    }

    /* ==================== 通用控件 ==================== */

    private LinearLayout card(LinearLayout parent, String title) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(bg(C_CARD, 14, this));
        card.setPadding(dp(14), dp(12), dp(14), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, 0, 0, dp(12));
        parent.addView(card, lp);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(C_ACCENT);
        t.setTextSize(13);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        card.addView(t);
        return card;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(4), 0, 0);
        parent.addView(r);
        return r;
    }

    private Button btn(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(11);
        b.setTextColor(C_TEXT);
        b.setBackground(strokeBg(C_BG, 0xFF243449, 10, this));
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(38));
        lp.setMargins(0, 0, dp(8), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void toast(String s) {
        android.widget.Toast.makeText(this, s == null ? "" : s, android.widget.Toast.LENGTH_SHORT).show();
    }

    /* ==================== 逻辑 ==================== */

    private void requestShizuku() {
        try {
            if (!Shizuku.pingBinder()) {
                toast("Shizuku 未运行");
                return;
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                toast("已授权");
                refresh();
                return;
            }
            Shizuku.requestPermission(REQ_SHIZUKU);
        } catch (Throwable t) {
            toast("请求失败");
        }
    }

    private boolean checkReady() {
        if (!Shell.ready()) {
            toast("先给 Shizuku 授权");
            switchTab(TAB_SETTINGS);
            return false;
        }
        return true;
    }

    private void openApp(String pkg) {
        Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
        if (i == null) {
            toast("未安装");
            return;
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            startActivity(i);
        } catch (Throwable t) {
            toast("打开失败");
        }
    }

    private void exportLog() {
        toast("正在导出…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final LogExport.Result r = LogExport.export(MainActivity.this);
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        toast(r.message);
                        refreshLog();
                    }
                });
            }
        }, "log-export").start();
    }

    /** 弹窗 1：设置息屏时长 */
    private void showHoldDurationDialog() {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        int cur = Prefs.holdMinutes(this);
        et.setText(String.valueOf(cur > 0 ? cur : 0));
        et.setTextColor(C_TITLE);
        et.setTextSize(14);
        et.setBackground(strokeBg(C_BG, 0xFF243449, 8, this));
        et.setPadding(dp(12), dp(10), dp(12), dp(10));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);

        TextView tip = new TextView(this);
        tip.setText("息屏时长（分钟，0 = 无限制）");
        tip.setTextColor(C_MUTED);
        tip.setTextSize(12);
        box.addView(tip);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, 0);
        row.addView(et, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(72), dp(40));
        rlp.setMargins(dp(8), 0, 0, 0);
        row.addView(btn("无限制", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                et.setText("0");
            }
        }), rlp);
        box.addView(row);

        new android.app.AlertDialog.Builder(this)
                .setTitle("设置息屏时长")
                .setView(box)
                .setPositiveButton("下一步", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        try {
                            int m = Integer.parseInt(et.getText().toString().trim());
                            Prefs.setHoldMinutes(MainActivity.this, Math.max(0, Math.min(1440, m)));
                        } catch (Throwable ignored) {
                        }
                        showNoticeDialog();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 弹窗 2：使用须知 */
    private void showNoticeDialog() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("使用须知")
                .setMessage("息屏后，按一次电源键即可唤醒屏幕并退出守护。\n\n"
                        + "息屏期间系统处于唤醒状态，但显示面板已断电。\n\n"
                        + "点击「确定」开始息屏保活。")
                .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        startKeepNow();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void startKeepNow() {
        KeepService.start(this, 0);
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                refresh();
            }
        }, 1200);
    }

    /** 仅关面板测试的确认弹窗 */
    private void showTestConfirm() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("仅关面板测试")
                .setMessage("将关闭物理显示面板 3 秒，3 秒后自动恢复亮屏。")
                .setPositiveButton("开始测试", new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int w) {
                        runPanelTest();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void runPanelTest() {
        Shell.Result r = PanelPower.offOnce(this);
        if (!r.ok()) {
            toast("失败");
            return;
        }
        toast("已关，3 秒后自动亮");
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                PanelPower.onOnce(MainActivity.this);
                refresh();
            }
        }, 3000);
    }

    /** 息屏时长说明 */
    private void updateHoldHint() {
        if (tvHoldHint == null) return;
        int m = Prefs.holdMinutes(this);
        if (m == 0) {
            tvHoldHint.setText("无限制：不会自动亮屏");
            tvHoldHint.setTextColor(0xFFFFB74D);
        } else {
            tvHoldHint.setText("到 " + m + " 分钟自动亮屏");
            tvHoldHint.setTextColor(C_MUTED);
        }
    }

    private void refreshLog() {
        if (tvLog == null) return;
        String log = Log.read(this);
        if (log.length() > 8000) log = log.substring(log.length() - 8000);
        tvLog.setText(log.isEmpty() ? "（暂无日志）" : log);
    }

    private void refresh() {
        boolean run = KeepService.isRunning();
        boolean shizuku = Shell.ready();

        // 顶栏/Tab 保持

        // 主页状态
        if (tvState != null) {
            StringBuilder sb = new StringBuilder();
            sb.append(run ? "● 运行中" : "○ 未运行");
            if (PanelPower.isPanelOff()) sb.append("   面板已断电");
            String st = KeepService.statusText();
            if (st != null && !st.isEmpty()) sb.append("\n").append(st);
            if (Prefs.keepAliveRevoked(this)) sb.append("\n保活已撤销");
            tvState.setText(sb.toString());
            tvState.setTextColor(run ? C_OK : C_TEXT);
        }
        if (tvShizukuMini != null) {
            tvShizukuMini.setText(shizuku ? "Shizuku 已连接" : "Shizuku 未连接");
            tvShizukuMini.setTextColor(shizuku ? C_OK : C_ERR);
        }
        if (btnStart != null) {
            btnStart.setText(run ? "停止息屏保活" : "开始息屏保活");
            btnStart.setBackground(bg(run ? 0xFF7A1F1F : C_PRIMARY, 14, this));
        }

        // 目标应用
        String target = Prefs.target(this);
        if (tvTarget != null) {
            if (target.isEmpty()) {
                tvTarget.setText("未设置");
                tvTarget.setTextColor(C_ERR);
                if (ivTargetIcon != null) {
                    ivTargetIcon.setImageDrawable(null);
                    ivTargetIcon.setBackground(null);
                }
            } else {
                String label = target;
                try {
                    ApplicationInfo ai = getPackageManager().getApplicationInfo(target, 0);
                    label = getPackageManager().getApplicationLabel(ai) + "\n" + target;
                    // 目标应用图标
                    if (ivTargetIcon != null) {
                        ivTargetIcon.setImageDrawable(getPackageManager().getApplicationIcon(ai));
                    }
                } catch (Throwable ignored) {
                    // 图标取不到就给个默认占位
                    if (ivTargetIcon != null) {
                        ivTargetIcon.setImageResource(R.drawable.ic_tab_home);
                    }
                }
                tvTarget.setText(label);
                tvTarget.setTextColor(C_TEXT);
            }
        }

        // 设置页
        if (tvShizuku != null) {
            tvShizuku.setText(Shell.stateText());
            tvShizuku.setTextColor(shizuku ? C_OK : C_ERR);
        }

        if (currentTab == TAB_LOG) refreshLog();
    }
}
