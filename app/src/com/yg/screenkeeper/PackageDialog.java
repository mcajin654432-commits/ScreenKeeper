package com.yg.screenkeeper;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 包名管理弹窗（按 Guide_UI_Architecture.md 的卡片规范实现）。
 *
 * 规范要点：
 *   - 纯 Java 动态建 View，不使用任何 XML 布局
 *   - 所有 UI 操作走 runOnUiThread
 *   - 弹窗宽度限制为屏幕 85%，不做全屏
 *   - 外层 FrameLayout 留 24dp 边距，卡片白底 + 16dp 圆角
 *   - 色板：#3B71FE 主色 / #F7F8FA 输入底色 / #222222 标题 / #999999 次级
 *
 * 交互：
 *   - 顶部「搜索」按钮 → 展开搜索框过滤列表
 *   - 中间固定高度的小面板可独立滚动（不是整个弹窗滚动）
 *   - 每个包名一条长条，长条右侧内嵌 ✕，点击弹二次确认后删除
 *   - 底部「添加」按钮 → 弹出小的输入弹窗，确定后关闭并刷新列表
 */
public final class PackageDialog {

    /* 与 MainActivity 同一套深色主题色 */
    /** 卡片底色 */
    private static final String C_CARD = "#131C2B";
    /** 输入框 / 长条底色 */
    private static final String C_INPUT = "#1B2839";
    /** 主色（强调、主按钮） */
    private static final String C_PRIMARY = "#4CC2FF";
    /** 主按钮上的文字（深色，配浅蓝底） */
    private static final String C_ON_PRIMARY = "#0B1220";
    /** 主标题文字 */
    private static final String C_TITLE = "#E6EEF9";
    /** 正文 / 包名文字 */
    private static final String C_TEXT = "#C9D6E8";
    /** 次级文字 */
    private static final String C_MUTED = "#7C8DA6";
    /** 危险操作 */
    private static final String C_DANGER = "#7A1F1F";
    /** 面板容器底色 */
    private static final String C_PANEL = "#0F1826";
    /** 描边 */
    private static final String C_STROKE = "#243449";

    private final Activity act;
    private final Runnable onChanged;

    private Dialog dialog;
    private LinearLayout listBox;
    private TextView tvEmpty;
    private EditText etSearch;
    private TextView tvCount;

    private PackageDialog(Activity act, Runnable onChanged) {
        this.act = act;
        this.onChanged = onChanged;
    }

    /** 打开包名管理弹窗；列表变化后回调 onChanged */
    public static void show(final Activity act, final Runnable onChanged) {
        if (act == null || act.isFinishing()) return;
        act.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                try {
                    new PackageDialog(act, onChanged).open();
                } catch (Throwable t) {
                    Log.append(act, "ui_error.log: 包名弹窗渲染失败 " + t + "\n");
                }
            }
        });
    }

    /* ==================== 工具 ==================== */

    private int dp(float v) {
        return Math.round(v * act.getResources().getDisplayMetrics().density);
    }

    private static GradientDrawable bg(String hex, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(hex));
        d.setCornerRadius(radiusDp * c.getResources().getDisplayMetrics().density);
        return d;
    }

    private static GradientDrawable strokeBg(String fill, String stroke, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(fill));
        d.setCornerRadius(radiusDp * c.getResources().getDisplayMetrics().density);
        d.setStroke(Math.max(1, Math.round(1 * c.getResources().getDisplayMetrics().density)),
                Color.parseColor(stroke));
        return d;
    }

    private void toast(String s) {
        Toast.makeText(act, s, Toast.LENGTH_SHORT).show();
    }

    /* ==================== 主弹窗 ==================== */

    private void open() {
        dialog = new Dialog(act);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }

        int margin = dp(24);
        FrameLayout outer = new FrameLayout(act);
        outer.setPadding(margin, margin, margin, margin);

        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(bg(C_CARD, 16, act));
        card.setPadding(margin, margin, margin, margin);
        outer.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        /* ---- 标题行：标题 + 搜索按钮 ---- */
        LinearLayout titleRow = new LinearLayout(act);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(titleRow);

        TextView title = new TextView(act);
        title.setText("包名管理");
        title.setTextSize(18);
        title.setTextColor(Color.parseColor(C_TITLE));
        titleRow.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView btnSearch = new TextView(act);
        btnSearch.setText("搜索");
        btnSearch.setTextSize(13);
        btnSearch.setTextColor(Color.parseColor(C_PRIMARY));
        btnSearch.setGravity(Gravity.CENTER);
        btnSearch.setPadding(dp(14), dp(6), dp(14), dp(6));
        btnSearch.setBackground(bg("#1B2B40", 8, act));
        btnSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean show = etSearch.getVisibility() != View.VISIBLE;
                etSearch.setVisibility(show ? View.VISIBLE : View.GONE);
                if (show) {
                    etSearch.requestFocus();
                } else {
                    etSearch.setText("");
                    fill();
                }
                btnSearch.setText(show ? "收起" : "搜索");
            }
        });
        titleRow.addView(btnSearch, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)));

        /* ---- 搜索框（默认隐藏） ---- */
        etSearch = new EditText(act);
        etSearch.setHint("输入包名或关键字");
        etSearch.setHintTextColor(Color.parseColor(C_MUTED));
        etSearch.setTextColor(Color.parseColor(C_TITLE));
        etSearch.setTextSize(13);
        etSearch.setSingleLine(true);
        etSearch.setInputType(InputType.TYPE_CLASS_TEXT);
        etSearch.setBackground(bg(C_INPUT, 10, act));
        etSearch.setPadding(dp(12), dp(10), dp(12), dp(10));
        etSearch.setVisibility(View.GONE);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, dp(12), 0, 0);
        card.addView(etSearch, slp);
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                fill();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        /* ---- 计数 ---- */
        tvCount = new TextView(act);
        tvCount.setTextSize(11);
        tvCount.setTextColor(Color.parseColor(C_MUTED));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, dp(12), 0, dp(8));
        card.addView(tvCount, clp);

        /* ---- 固定高度的小面板（内部独立滚动，不是整窗滚动） ---- */
        ScrollView panel = new ScrollView(act);
        panel.setVerticalScrollBarEnabled(true);
        panel.setBackground(bg(C_PANEL, 12, act));
        panel.setPadding(dp(10), dp(10), dp(10), dp(10));
        panel.setClipToPadding(false);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(250));
        card.addView(panel, plp);

        listBox = new LinearLayout(act);
        listBox.setOrientation(LinearLayout.VERTICAL);
        panel.addView(listBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        tvEmpty = new TextView(act);
        tvEmpty.setText("还没有设置目标应用");
        tvEmpty.setTextSize(13);
        tvEmpty.setTextColor(Color.parseColor(C_MUTED));
        tvEmpty.setGravity(Gravity.CENTER);
        tvEmpty.setPadding(0, dp(90), 0, dp(90));
        tvEmpty.setVisibility(View.GONE);
        listBox.addView(tvEmpty);

        /* ---- 底部：添加 + 关闭 ---- */
        LinearLayout bottom = new LinearLayout(act);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(0, dp(16), 0, 0);
        card.addView(bottom, blp);

        TextView btnAdd = new TextView(act);
        btnAdd.setText("添加");
        btnAdd.setTextSize(14);
        btnAdd.setTextColor(Color.parseColor(C_ON_PRIMARY));
        btnAdd.setGravity(Gravity.CENTER);
        btnAdd.setBackground(bg(C_PRIMARY, 12, act));
        btnAdd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showAddDialog();
            }
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(0, dp(48), 1f);
        alp.setMargins(0, 0, dp(10), 0);
        bottom.addView(btnAdd, alp);

        TextView btnClose = new TextView(act);
        btnClose.setText("关闭");
        btnClose.setTextSize(14);
        btnClose.setTextColor(Color.parseColor(C_TITLE));
        btnClose.setGravity(Gravity.CENTER);
        btnClose.setBackground(strokeBg(C_INPUT, C_STROKE, 12, act));
        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dialog.dismiss();
            }
        });
        bottom.addView(btnClose, new LinearLayout.LayoutParams(dp(96), dp(48)));

        dialog.setContentView(outer);
        Window w2 = dialog.getWindow();
        if (w2 != null) {
            int width = (int) (act.getResources().getDisplayMetrics().widthPixels * 0.85);
            w2.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();

        fill();
    }

    /* ==================== 列表渲染 ==================== */

    private void fill() {
        if (listBox == null) return;

        List<String> all = Prefs.packages(act);
        String q = etSearch == null ? "" : etSearch.getText().toString().trim().toLowerCase();

        List<String> shown = new ArrayList<>();
        for (String p : all) {
            if (!q.isEmpty() && !p.toLowerCase().contains(q)) continue;
            shown.add(p);
        }

        listBox.removeAllViews();

        if (shown.isEmpty()) {
            listBox.addView(tvEmpty);
            tvEmpty.setVisibility(View.VISIBLE);
            tvEmpty.setText(all.isEmpty() ? "还没有设置目标应用" : "没有匹配的包名");
        } else {
            tvEmpty.setVisibility(View.GONE);
            for (String pkg : shown) {
                listBox.addView(buildStrip(pkg));
            }
        }

        if (tvCount != null) {
            if (all.isEmpty()) {
                tvCount.setText("只保护一个应用，添加新包名会替换当前目标");
            } else if (q.isEmpty()) {
                tvCount.setText("当前目标：" + all.get(0));
            } else {
                tvCount.setText("匹配 " + shown.size() + " / " + all.size());
            }
        }
    }

    /** 一条包名长条：左文字 + 右侧内嵌 ✕（不超出长条） */
    private View buildStrip(final String pkg) {
        LinearLayout strip = new LinearLayout(act);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        strip.setBackground(bg(C_INPUT, 10, act));
        strip.setPadding(dp(14), 0, dp(6), 0);

        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        slp.setMargins(0, 0, 0, dp(8));
        strip.setLayoutParams(slp);

        TextView name = new TextView(act);
        name.setText(pkg);
        name.setTextSize(13);
        name.setTextColor(Color.parseColor(C_TEXT));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        strip.addView(name, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView del = new TextView(act);
        del.setText("✕");
        del.setTextSize(15);
        del.setTextColor(Color.parseColor(C_MUTED));
        del.setGravity(Gravity.CENTER);
        del.setBackground(bg("#243449", 8, act));
        del.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirmDelete(pkg);
            }
        });
        // 34dp 方块，右侧留 6dp 由 strip 的 padding 保证，不会溢出长条
        strip.addView(del, new LinearLayout.LayoutParams(dp(34), dp(34)));

        return strip;
    }

    /* ==================== 删除确认 ==================== */

    private void confirmDelete(final String pkg) {
        final Dialog d = new Dialog(act);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        if (w != null) w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));

        int margin = dp(24);
        FrameLayout outer = new FrameLayout(act);
        outer.setPadding(margin, margin, margin, margin);

        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(bg(C_CARD, 16, act));
        card.setPadding(margin, margin, margin, margin);
        outer.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView t = new TextView(act);
        t.setText("删除包名");
        t.setTextSize(16);
        t.setTextColor(Color.parseColor(C_TITLE));
        card.addView(t);

        TextView msg = new TextView(act);
        msg.setText("确定要删除这个包名吗？\n" + pkg);
        msg.setTextSize(13);
        msg.setTextColor(Color.parseColor(C_MUTED));
        msg.setPadding(0, dp(10), 0, dp(18));
        card.addView(msg);

        LinearLayout btns = new LinearLayout(act);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        card.addView(btns);

        TextView cancel = new TextView(act);
        cancel.setText("取消");
        cancel.setTextSize(14);
        cancel.setTextColor(Color.parseColor(C_TITLE));
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(strokeBg(C_INPUT, C_STROKE, 12, act));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        clp.setMargins(0, 0, dp(10), 0);
        btns.addView(cancel, clp);

        TextView ok = new TextView(act);
        ok.setText("删除");
        ok.setTextSize(14);
        ok.setTextColor(Color.parseColor(C_ON_PRIMARY));
        ok.setGravity(Gravity.CENTER);
        ok.setBackground(bg(C_DANGER, 12, act));
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.removePackage(act, pkg);
                d.dismiss();
                fill();
                if (onChanged != null) onChanged.run();
            }
        });
        btns.addView(ok, new LinearLayout.LayoutParams(0, dp(46), 1f));

        d.setContentView(outer);
        Window w2 = d.getWindow();
        if (w2 != null) {
            int width = (int) (act.getResources().getDisplayMetrics().widthPixels * 0.78);
            w2.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
    }

    /* ==================== 添加输入弹窗 ==================== */

    private void showAddDialog() {
        final Dialog d = new Dialog(act);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        if (w != null) w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));

        int margin = dp(24);
        FrameLayout outer = new FrameLayout(act);
        outer.setPadding(margin, margin, margin, margin);

        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(bg(C_CARD, 16, act));
        card.setPadding(margin, margin, margin, margin);
        outer.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView t = new TextView(act);
        t.setText("添加包名");
        t.setTextSize(16);
        t.setTextColor(Color.parseColor(C_TITLE));
        card.addView(t);

        final EditText et = new EditText(act);
        et.setHint("com.example.app");
        et.setHintTextColor(Color.parseColor(C_MUTED));
        et.setTextColor(Color.parseColor(C_TITLE));
        et.setTextSize(14);
        et.setSingleLine(true);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        et.setBackground(bg(C_INPUT, 10, act));
        et.setPadding(dp(12), dp(12), dp(12), dp(12));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.setMargins(0, dp(14), 0, dp(18));
        card.addView(et, elp);

        LinearLayout btns = new LinearLayout(act);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        card.addView(btns);

        TextView cancel = new TextView(act);
        cancel.setText("取消");
        cancel.setTextSize(14);
        cancel.setTextColor(Color.parseColor(C_TITLE));
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(strokeBg(C_INPUT, C_STROKE, 12, act));
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        clp.setMargins(0, 0, dp(10), 0);
        btns.addView(cancel, clp);

        TextView ok = new TextView(act);
        ok.setText("确定");
        ok.setTextSize(14);
        ok.setTextColor(Color.parseColor(C_ON_PRIMARY));
        ok.setGravity(Gravity.CENTER);
        ok.setBackground(bg(C_PRIMARY, 12, act));
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String pkg = et.getText().toString().trim();
                if (!isValidPackage(pkg)) {
                    toast("包名格式不对，例如 com.example.app");
                    return;
                }
                String old = Prefs.target(act);
                if (pkg.equals(old)) {
                    toast("已经是当前目标了");
                    d.dismiss();
                    return;
                }
                Prefs.addPackage(act, pkg);
                if (!old.isEmpty()) {
                    toast("已替换目标：" + old + " → " + pkg);
                }
                // 小弹窗先消失，再刷新主弹窗列表
                d.dismiss();
                fill();
                if (onChanged != null) onChanged.run();
            }
        });
        btns.addView(ok, new LinearLayout.LayoutParams(0, dp(46), 1f));

        d.setContentView(outer);
        Window w2 = d.getWindow();
        if (w2 != null) {
            int width = (int) (act.getResources().getDisplayMetrics().widthPixels * 0.78);
            w2.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
        et.requestFocus();
    }

    /** 基础包名校验：至少两段，字母开头，只允许字母数字下划线 */
    private boolean isValidPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (!pkg.matches("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")) return false;
        return pkg.length() <= 200;
    }
}
