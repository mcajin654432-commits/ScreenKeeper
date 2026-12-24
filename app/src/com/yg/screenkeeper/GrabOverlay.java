package com.yg.screenkeeper;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 抓取页面 Activity 的悬浮面板。
 *
 * 面板结构：
 *   ┌──────────────────────────┐
 *   │ ═══ 拖动区域（长按拖动） ═══ │
 *   │ 抓取当前页面                │
 *   │ ┌──────────────────────┐ │
 *   │ │ [图标] Activity 名称   │ │  ← 最近 5 次记录，可滚动
 *   │ │ [图标] Activity 名称   │ │     同一软件不折叠
 *   │ │ ...                    │ │
 *   │ └──────────────────────┘ │
 *   └──────────────────────────┘
 *
 * 点「抓取当前页面」→ 读取当前前台 Activity 并加入历史；
 * 点历史里某一项 → 把它设为目标（包名+Activity）。
 */
public final class GrabOverlay {

    private static View panel;
    private static WindowManager wm;
    private static WindowManager.LayoutParams lp;
    private static LinearLayout historyBox;
    private static Context overlayCtx;
    private static Callback savedOnSelect;
    private static Runnable savedOnClose;

    private GrabOverlay() {
    }

    private static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    private static GradientDrawable bg(int color, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusDp * c.getResources().getDisplayMetrics().density);
        return d;
    }

    /** 是否正在显示面板 */
    public static boolean isShown() {
        return panel != null;
    }

    /**
     * 显示悬浮面板。
     * @param onGrab 点「抓取当前页面」时回调；由调用方负责读当前 Activity 并写历史
     * @param onSelect 点历史项时回调，参数为 "pkg|activity"
     * @param onClose 关闭面板时回调
     */
    public static void show(final Context ctx, final Runnable onGrab,
                            final Callback onSelect, final Runnable onClose) {
        try {
            if (panel != null) remove(onClose);
            wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;

            final Context app = ctx.getApplicationContext();

            LinearLayout root = new LinearLayout(app);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackground(bg(0xFF131C2B, 14, app));
            root.setPadding(dp(app, 10), dp(app, 8), dp(app, 10), dp(app, 10));

            // ---- 顶部按钮行：圆形十字拖动按钮 + 清空按钮 ----
            LinearLayout topRow = new LinearLayout(app);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(-1, -2);
            trlp.setMargins(0, 0, 0, dp(app, 4));
            root.addView(topRow, trlp);

            // 圆形十字按钮（长按拖动悬浮窗）
            GradientDrawable circleBg = new GradientDrawable();
            circleBg.setShape(GradientDrawable.OVAL);
            circleBg.setColor(Color.parseColor("#1B2839"));
            circleBg.setStroke(Math.max(1, Math.round(app.getResources().getDisplayMetrics().density)),
                    Color.parseColor("#4CC2FF"));
            // 自绘：圆形底 + 十字（两条矩形）
            final int cSize = dp(app, 30);
            final int armW = Math.max(2, dp(app, 3));
            final int armL = dp(app, 14);
            View drag = new View(app) {
                @Override
                protected void onDraw(android.graphics.Canvas canvas) {
                    super.onDraw(canvas);
                    android.graphics.Paint p = new android.graphics.Paint();
                    p.setColor(Color.parseColor("#4CC2FF"));
                    p.setAntiAlias(true);
                    float cx = getWidth() / 2f, cy = getHeight() / 2f;
                    canvas.drawRoundRect(cx - armL / 2f, cy - armW / 2f,
                            cx + armL / 2f, cy + armW / 2f, armW / 2f, armW / 2f, p);
                    canvas.drawRoundRect(cx - armW / 2f, cy - armL / 2f,
                            cx + armW / 2f, cy + armL / 2f, armW / 2f, armW / 2f, p);
                }
            };
            drag.setBackground(circleBg);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(cSize, cSize);
            dlp.setMargins(0, 0, dp(app, 8), 0);
            topRow.addView(drag, dlp);

            // 清空按钮
            TextView clear = new TextView(app);
            clear.setText("清空");
            clear.setTextSize(11);
            clear.setTextColor(Color.parseColor("#C9D6E8"));
            clear.setGravity(Gravity.CENTER);
            clear.setPadding(dp(app, 8), dp(app, 4), dp(app, 8), dp(app, 4));
            GradientDrawable clearBg = new GradientDrawable();
            clearBg.setColor(Color.parseColor("#1B2839"));
            clearBg.setCornerRadius(8 * app.getResources().getDisplayMetrics().density);
            clearBg.setStroke(Math.max(1, Math.round(app.getResources().getDisplayMetrics().density)),
                    Color.parseColor("#243449"));
            clear.setBackground(clearBg);
            clear.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Prefs.clearActivityHistory(app);
                    refreshHistory();
                }
            });
            topRow.addView(clear, new LinearLayout.LayoutParams(-2, dp(app, 30)));

            // ---- 抓取按钮 ----
            TextView grab = new TextView(app);
            grab.setText("抓取当前页面");
            grab.setTextSize(12);
            grab.setTextColor(Color.WHITE);
            grab.setGravity(Gravity.CENTER);
            grab.setPadding(dp(app, 10), dp(app, 7), dp(app, 10), dp(app, 7));
            grab.setBackground(bg(0xFF4CC2FF, 12, app));
            root.addView(grab, new LinearLayout.LayoutParams(-1, dp(app, 36)));
            grab.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (onGrab != null) onGrab.run();
                }
            });

            // ---- 历史列表（最多 5 条，可滚动） ----
            ScrollView scroll = new ScrollView(app);
            scroll.setVerticalScrollBarEnabled(true);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(app, 128));
            slp.setMargins(0, dp(app, 8), 0, 0);
            root.addView(scroll, slp);

            LinearLayout listBox = new LinearLayout(app);
            listBox.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(listBox, new ViewGroup.LayoutParams(-1, -2));

            // 填充历史
            fillHistory(app, listBox, onSelect, onClose);

            // ---- 拖动：长按拖动条拖动 ----
            drag.setOnTouchListener(new DragTouch(ctx));

            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

            lp = new WindowManager.LayoutParams(
                    dp(app, 200),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            int[] pos = Prefs.overlayPos(app);
            lp.x = pos[0] >= 0 ? pos[0] : dp(app, 20);
            lp.y = pos[1] >= 0 ? pos[1] : dp(app, 120);

            wm.addView(root, lp);
            panel = root;
            historyBox = listBox;
            overlayCtx = app;
            savedOnSelect = onSelect;
            savedOnClose = onClose;
        } catch (Throwable t) {
            Log.append(ctx, "ERR 悬浮窗面板: " + t + "\n");
        }
    }

    /** 重新加载历史列表（不重建窗口） */
    public static void refreshHistory() {
        try {
            if (panel == null || historyBox == null || overlayCtx == null) return;
            final Context app = overlayCtx;
            historyBox.removeAllViews();
            fillHistory(app, historyBox, savedOnSelect, savedOnClose);
        } catch (Throwable ignored) {
        }
    }

    private static void fillHistory(Context app, LinearLayout listBox,
                                   final Callback onSelect, final Runnable onClose) {
        List<String> hist = Prefs.activityHistory(app);
        if (hist.isEmpty()) {
            TextView empty = new TextView(app);
            empty.setText("还没有记录");
            empty.setTextSize(11);
            empty.setTextColor(Color.parseColor("#7C8DA6"));
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(app, 30), 0, dp(app, 30));
            listBox.addView(empty, new LinearLayout.LayoutParams(-1, -2));
        } else {
            for (String entry : hist) {
                listBox.addView(historyRow(app, entry, onSelect, onClose));
            }
        }
    }

    private static View historyRow(Context app, final String entry,
                                   final Callback onSelect, final Runnable onClose) {
        String[] parts = entry.split("\\|", 2);
        String pkg = parts[0];
        String act = parts.length > 1 ? parts[1] : "";

        LinearLayout row = new LinearLayout(app);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(bg(0xFF0F1826, 8, app));
        row.setPadding(dp(app, 6), dp(app, 6), dp(app, 6), dp(app, 6));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
        rlp.setMargins(0, 0, 0, dp(app, 4));
        row.setLayoutParams(rlp);

        ImageView icon = new ImageView(app);
        try {
            Drawable d = app.getPackageManager().getApplicationIcon(pkg);
            if (d != null) icon.setImageDrawable(d);
        } catch (Throwable ignored) {
        }
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(app, 24), dp(app, 24));
        ilp.setMargins(0, 0, dp(app, 8), 0);
        row.addView(icon, ilp);

        LinearLayout col = new LinearLayout(app);
        col.setOrientation(LinearLayout.VERTICAL);
        row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

        TextView name = new TextView(app);
        String shortAct = act;
        int dot = act.lastIndexOf('.');
        if (dot >= 0) shortAct = act.substring(dot + 1);
        if (shortAct.isEmpty()) shortAct = pkg;
        name.setText(shortAct);
        name.setTextSize(11);
        name.setTextColor(Color.parseColor("#C9D6E8"));
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(name);

        TextView pkgTv = new TextView(app);
        pkgTv.setText(pkg);
        pkgTv.setTextSize(9);
        pkgTv.setTextColor(Color.parseColor("#7C8DA6"));
        pkgTv.setSingleLine(true);
        pkgTv.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        col.addView(pkgTv);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (onSelect != null) onSelect.onSelect(entry);
                remove(onClose);
            }
        });
        return row;
    }

    /** 长按拖动条拖动悬浮窗 */
    private static final class DragTouch implements View.OnTouchListener {
        private final Context ctx;
        private float downX, downY;
        private int startX, startY;
        private boolean dragging;

        DragTouch(Context ctx) {
            this.ctx = ctx;
        }

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    if (lp != null) {
                        startX = lp.x;
                        startY = lp.y;
                    }
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (lp == null) return true;
                    float dx = e.getRawX() - downX;
                    float dy = e.getRawY() - downY;
                    if (Math.abs(dx) > dp(ctx, 6) || Math.abs(dy) > dp(ctx, 6)) {
                        dragging = true;
                    }
                    if (dragging) {
                        lp.x = startX + (int) dx;
                        lp.y = startY + (int) dy;
                        try {
                            wm.updateViewLayout(panel, lp);
                        } catch (Throwable ignored) {
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging && lp != null) {
                        Prefs.setOverlayPos(ctx, lp.x, lp.y);
                    }
                    dragging = false;
                    return true;
            }
            return false;
        }
    }

    public static void remove() {
        remove(null);
    }

    public static void remove(Runnable onClose) {
        try {
            if (wm != null && panel != null) {
                wm.removeView(panel);
            }
        } catch (Throwable ignored) {
        }
        panel = null;
        if (onClose != null) {
            try {
                new Handler(Looper.getMainLooper()).post(onClose);
            } catch (Throwable ignored) {
            }
        }
    }

    public interface Callback {
        void onSelect(String entry);
    }
}
