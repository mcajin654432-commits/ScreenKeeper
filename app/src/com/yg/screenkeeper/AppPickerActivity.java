package com.yg.screenkeeper;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 独立的应用选择页面（不再用弹窗）。
 * 支持搜索、显示图标、区分系统应用；选中后通过 setResult 回传包名。
 */
public class AppPickerActivity extends Activity {

    public static final String EXTRA_SELECTED = "selected_pkg";

    private static final int BG = 0xFF0B1220;
    private static final int CARD = 0xFF131C2B;
    private static final int INPUT = 0xFF1B2839;
    private static final int STROKE = 0xFF243449;
    private static final int TEXT = 0xFFC9D6E8;
    private static final int MUTED = 0xFF7C8DA6;
    private static final int ACCENT = 0xFF4CC2FF;

    private final List<Item> all = new ArrayList<>();
    private final List<Item> shown = new ArrayList<>();
    private AppAdapter adapter;
    private EditText etSearch;
    private TextView tvCount;
    private Button btnSystem;
    private boolean showSystem = false;

    private static class Item {
        String label;
        String pkg;
        boolean system;
        Drawable icon;
    }

    /** 首行圆上两角，末行圆下两角，中间行无圆角 */
    private GradientDrawable edgeRowBg(boolean first, boolean last) {
        float r = 12 * getResources().getDisplayMetrics().density;
        GradientDrawable d = new GradientDrawable();
        d.setColor(CARD);
        if (first && last) {
            d.setCornerRadius(r);
        } else if (first) {
            d.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        } else if (last) {
            d.setCornerRadii(new float[]{0, 0, 0, 0, r, r, r, r});
        } else {
            d.setCornerRadius(0);
        }
        return d;
    }

    private GradientDrawable roundBg(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusDp * getResources().getDisplayMetrics().density);
        return d;
    }

    private GradientDrawable roundStroke(int fill, int stroke, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusDp * getResources().getDisplayMetrics().density);
        d.setStroke(Math.max(1, Math.round(getResources().getDisplayMetrics().density)), stroke);
        return d;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        loadApps();
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(14), dp(16), dp(14), 0);

        // 顶部：标题 + 返回
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(head);

        Button back = new Button(this);
        back.setText("←");
        back.setTextSize(16);
        back.setTextColor(TEXT);
        back.setBackground(roundStroke(INPUT, STROKE, 12));
        back.setAllCaps(false);
        back.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finish();
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(46), dp(40));
        blp.setMargins(0, 0, dp(10), 0);
        head.addView(back, blp);

        TextView title = new TextView(this);
        title.setText("选择要保活的应用");
        title.setTextColor(ACCENT);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title);

        // 搜索框
        etSearch = new EditText(this);
        etSearch.setHint("搜索应用名或包名");
        etSearch.setHintTextColor(MUTED);
        etSearch.setTextColor(TEXT);
        etSearch.setTextSize(14);
        etSearch.setSingleLine(true);
        etSearch.setInputType(InputType.TYPE_CLASS_TEXT);
        etSearch.setBackground(roundBg(INPUT, 10));
        etSearch.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2);
        slp.setMargins(0, dp(12), 0, dp(8));
        root.addView(etSearch, slp);
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                applyFilter();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        // 过滤条
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(bar);

        tvCount = new TextView(this);
        tvCount.setTextColor(MUTED);
        tvCount.setTextSize(12);
        bar.addView(tvCount);

        View spacer = new View(this);
        bar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        btnSystem = new Button(this);
        btnSystem.setText("显示系统应用");
        btnSystem.setTextSize(11);
        btnSystem.setAllCaps(false);
        btnSystem.setTextColor(TEXT);
        btnSystem.setBackground(roundStroke(INPUT, STROKE, 10));
        btnSystem.setPadding(dp(10), dp(4), dp(10), dp(4));
        btnSystem.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSystem = !showSystem;
                btnSystem.setText(showSystem ? "隐藏系统应用" : "显示系统应用");
                btnSystem.setTextColor(showSystem ? ACCENT : TEXT);
                applyFilter();
            }
        });
        bar.addView(btnSystem, new LinearLayout.LayoutParams(-2, dp(36)));

        // 列表
        ListView list = new ListView(this);
        list.setDividerHeight(0);
        list.setBackgroundColor(BG);
        list.setPadding(0, dp(6), 0, 0);
        list.setClipToPadding(false);
        adapter = new AppAdapter();
        list.setAdapter(adapter);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-1, 0, 1f);
        root.addView(list, llp);

        return root;
    }

    private void loadApps() {
        PackageManager pm = getPackageManager();
        List<ApplicationInfo> apps;
        try {
            apps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
        } catch (Throwable t) {
            tvCount.setText("读取应用列表失败");
            return;
        }

        all.clear();
        for (ApplicationInfo ai : apps) {
            if (getPackageName().equals(ai.packageName)) continue;
            Item it = new Item();
            it.pkg = ai.packageName;
            it.label = String.valueOf(pm.getApplicationLabel(ai));
            it.system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            try {
                it.icon = pm.getApplicationIcon(ai);
            } catch (Throwable ignored) {
            }
            all.add(it);
        }

        Collections.sort(all, new Comparator<Item>() {
            @Override
            public int compare(Item a, Item b) {
                return a.label.compareToIgnoreCase(b.label);
            }
        });

        applyFilter();
    }

    private void applyFilter() {
        String q = etSearch == null ? "" : etSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        for (Item it : all) {
            if (!showSystem && it.system) continue;
            if (!q.isEmpty()) {
                boolean hit = it.label.toLowerCase(Locale.ROOT).contains(q)
                        || it.pkg.toLowerCase(Locale.ROOT).contains(q);
                if (!hit) continue;
            }
            shown.add(it);
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        if (tvCount != null) tvCount.setText("共 " + shown.size() + " 个");
    }

    private void pick(Item it) {
        Prefs.setTarget(this, it.pkg);
        Intent data = new Intent();
        data.putExtra(EXTRA_SELECTED, it.pkg);
        setResult(RESULT_OK, data);
        finish();
    }

    private class AppAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int position) {
            return shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            final Item it = shown.get(position);
            final boolean first = position == 0;
            final boolean last = position == getCount() - 1;

            LinearLayout row = new LinearLayout(AppPickerActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            // 圆角只给列表首行和末行：首行上面两角、末行下面两角，中间行直角
            row.setBackground(edgeRowBg(first, last));
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.setMargins(0, 0, 0, dp(first ? 6 : 0));
            row.setLayoutParams(rlp);

            ImageView icon = new ImageView(AppPickerActivity.this);
            if (it.icon != null) icon.setImageDrawable(it.icon);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(38), dp(38));
            ilp.setMargins(0, 0, dp(12), 0);
            row.addView(icon, ilp);

            LinearLayout col = new LinearLayout(AppPickerActivity.this);
            col.setOrientation(LinearLayout.VERTICAL);
            row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView name = new TextView(AppPickerActivity.this);
            name.setText(it.label);
            name.setTextColor(TEXT);
            name.setTextSize(14);
            col.addView(name);

            TextView pkg = new TextView(AppPickerActivity.this);
            pkg.setText(it.pkg + (it.system ? "  · 系统" : ""));
            pkg.setTextColor(MUTED);
            pkg.setTextSize(10);
            col.addView(pkg);

            boolean isCurrent = it.pkg.equals(Prefs.target(AppPickerActivity.this));
            TextView mark = new TextView(AppPickerActivity.this);
            mark.setText(isCurrent ? "✓" : "");
            mark.setTextColor(ACCENT);
            mark.setTextSize(16);
            row.addView(mark);

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    pick(it);
                }
            });
            return row;
        }
    }
}
