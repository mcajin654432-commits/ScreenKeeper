package com.yg.screenkeeper;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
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
 * 列出应用的 Activity。
 *
 * 不启动任何东西：只做浏览和"选中即设为目标"。
 * 先用 PackageManager 列出所有已安装包名（默认隐藏系统应用，可切换），
 * 点开一个包，用 getPackageInfo(pkg, GET_ACTIVITIES) 列出该包声明的 Activity。
 * 选中的 Activity 会作为"包名 + Activity"目标回传给主页（与仅包名目标共用一个槽位）。
 *
 * 不需要无障碍，只需要包可见性（Manifest 里已声明 QUERY_ALL_PACKAGES）。
 */
public class ActivityListActivity extends Activity {

    public static final String EXTRA_PKG = "pkg";
    public static final String EXTRA_ACTIVITY = "activity";

    private static final int BG = 0xFF0B1220;
    private static final int CARD = 0xFF131C2B;
    private static final int INPUT = 0xFF1B2839;
    private static final int STROKE = 0xFF243449;
    private static final int TEXT = 0xFFC9D6E8;
    private static final int MUTED = 0xFF7C8DA6;
    private static final int ACCENT = 0xFF4CC2FF;

    private ListView list;
    private TextView titleTv;
    private TextView countTv;
    private Button backBtn;
    private EditText etSearch;
    private TextView btnSystem;
    private boolean showSystem = false;

    private final List<PackageRow> allPackages = new ArrayList<>();
    private final List<PackageRow> shownPackages = new ArrayList<>();
    private final List<ActivityRow> activities = new ArrayList<>();
    private boolean inActivities = false;
    private String currentPkg = "";
    private RowAdapter adapter;

    private static class PackageRow {
        String label;
        String pkg;
        boolean system;
        Drawable icon;
    }

    private static class ActivityRow {
        String name;      // 完整类名
        String shortName; // 最后一段
        boolean exported;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable bg(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusDp * getResources().getDisplayMetrics().density);
        return d;
    }

    private GradientDrawable strokeBg(int fill, int stroke, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(radiusDp * getResources().getDisplayMetrics().density);
        d.setStroke(Math.max(1, Math.round(getResources().getDisplayMetrics().density)), stroke);
        return d;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        loadPackages();
    }

    @Override
    public void onBackPressed() {
        if (inActivities) {
            showPackages();
            return;
        }
        super.onBackPressed();
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(14), dp(16), dp(14), 0);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(head);

        backBtn = new Button(this);
        backBtn.setText("←");
        backBtn.setTextSize(16);
        backBtn.setTextColor(TEXT);
        backBtn.setBackground(strokeBg(INPUT, STROKE, 12));
        backBtn.setAllCaps(false);
        backBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (inActivities) showPackages();
                else finish();
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(46), dp(40));
        blp.setMargins(0, 0, dp(10), 0);
        head.addView(backBtn, blp);

        titleTv = new TextView(this);
        titleTv.setText("Activity 列表");
        titleTv.setTextColor(ACCENT);
        titleTv.setTextSize(18);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(titleTv);

        // 搜索框：默认隐藏，点「搜索」才展开
        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srp = new LinearLayout.LayoutParams(-1, -2);
        srp.setMargins(0, dp(10), 0, 0);
        root.addView(searchRow, srp);

        etSearch = new EditText(this);
        etSearch.setHint("搜索应用名或包名");
        etSearch.setHintTextColor(MUTED);
        etSearch.setTextColor(TEXT);
        etSearch.setTextSize(13);
        etSearch.setSingleLine(true);
        etSearch.setInputType(InputType.TYPE_CLASS_TEXT);
        etSearch.setBackground(bg(INPUT, 10));
        etSearch.setPadding(dp(12), dp(10), dp(12), dp(10));
        etSearch.setVisibility(View.GONE);
        searchRow.addView(etSearch, new LinearLayout.LayoutParams(0, -2, 1f));
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                if (!inActivities) applyFilter();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        final TextView btnSearch = new TextView(this);
        btnSearch.setText("搜索");
        btnSearch.setTextSize(13);
        btnSearch.setTextColor(ACCENT);
        btnSearch.setGravity(Gravity.CENTER);
        btnSearch.setBackground(bg(0xFF1B2B40, 10));
        btnSearch.setPadding(dp(12), dp(8), dp(12), dp(8));
        btnSearch.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean show = etSearch.getVisibility() != View.VISIBLE;
                etSearch.setVisibility(show ? View.VISIBLE : View.GONE);
                if (show) {
                    etSearch.requestFocus();
                } else {
                    etSearch.setText("");
                    if (!inActivities) applyFilter();
                }
                btnSearch.setText(show ? "收起" : "搜索");
            }
        });
        LinearLayout.LayoutParams bsLp = new LinearLayout.LayoutParams(dp(64), dp(38));
        bsLp.setMargins(dp(8), 0, 0, 0);
        searchRow.addView(btnSearch, bsLp);

        // 系统应用开关：默认隐藏系统应用
        btnSystem = new TextView(this);
        btnSystem.setText("显示系统应用");
        btnSystem.setTextSize(12);
        btnSystem.setTextColor(MUTED);
        btnSystem.setGravity(Gravity.CENTER_VERTICAL);
        btnSystem.setPadding(dp(2), dp(8), dp(2), dp(8));
        btnSystem.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSystem = !showSystem;
                btnSystem.setText(showSystem ? "隐藏系统应用" : "显示系统应用");
                btnSystem.setTextColor(showSystem ? ACCENT : MUTED);
                if (!inActivities) applyFilter();
            }
        });
        root.addView(btnSystem);

        countTv = new TextView(this);
        countTv.setTextColor(MUTED);
        countTv.setTextSize(11);
        countTv.setPadding(0, 0, 0, dp(8));
        root.addView(countTv);

        list = new ListView(this);
        list.setDividerHeight(0);
        list.setBackgroundColor(BG);
        list.setClipToPadding(false);
        adapter = new RowAdapter();
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));

        return root;
    }

    private void loadPackages() {
        PackageManager pm = getPackageManager();
        List<ApplicationInfo> apps;
        try {
            apps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
        } catch (Throwable t) {
            countTv.setText("读取应用列表失败");
            return;
        }
        allPackages.clear();
        for (ApplicationInfo ai : apps) {
            PackageRow r = new PackageRow();
            r.pkg = ai.packageName;
            r.label = String.valueOf(pm.getApplicationLabel(ai));
            r.system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            try {
                r.icon = pm.getApplicationIcon(ai);
            } catch (Throwable ignored) {
            }
            allPackages.add(r);
        }
        Collections.sort(allPackages, new Comparator<PackageRow>() {
            @Override
            public int compare(PackageRow a, PackageRow b) {
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        showPackages();
    }

    private void applyFilter() {
        String q = etSearch == null ? "" : etSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
        shownPackages.clear();
        for (PackageRow r : allPackages) {
            if (!showSystem && r.system) continue;
            if (!q.isEmpty()) {
                boolean hit = r.label.toLowerCase(Locale.ROOT).contains(q)
                        || r.pkg.toLowerCase(Locale.ROOT).contains(q);
                if (!hit) continue;
            }
            shownPackages.add(r);
        }
        countTv.setText("共 " + shownPackages.size() + " 个应用，点击查看 Activity");
        adapter.notifyDataSetChanged();
    }

    private void showPackages() {
        inActivities = false;
        currentPkg = "";
        titleTv.setText("Activity 列表");
        applyFilter();
    }

    private void showActivities(String pkg, String label) {
        PackageManager pm = getPackageManager();
        activities.clear();
        try {
            PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_ACTIVITIES);
            ActivityInfo[] acts = pi.activities;
            if (acts != null) {
                for (ActivityInfo ai : acts) {
                    if (ai == null || ai.name == null) continue;
                    ActivityRow r = new ActivityRow();
                    r.name = ai.name;
                    int dot = ai.name.lastIndexOf('.');
                    r.shortName = dot >= 0 ? ai.name.substring(dot + 1) : ai.name;
                    r.exported = ai.exported;
                    activities.add(r);
                }
            }
        } catch (Throwable t) {
            // 拿不到就空列表
        }
        Collections.sort(activities, new Comparator<ActivityRow>() {
            @Override
            public int compare(ActivityRow a, ActivityRow b) {
                return a.name.compareToIgnoreCase(b.name);
            }
        });

        inActivities = true;
        currentPkg = pkg;
        titleTv.setText(label + " 的 Activity");
        countTv.setText(activities.isEmpty()
                ? "该应用没有可列出的 Activity"
                : "共 " + activities.size() + " 个，点击设为“包名 + Activity”目标");
        adapter.notifyDataSetChanged();
    }

    private class RowAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return inActivities ? activities.size() : shownPackages.size();
        }

        @Override
        public Object getItem(int position) {
            return inActivities ? activities.get(position) : shownPackages.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row = new LinearLayout(ActivityListActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(bg(CARD, 12));
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.setMargins(0, 0, 0, dp(6));
            row.setLayoutParams(rlp);

            if (!inActivities) {
                final PackageRow p = shownPackages.get(position);
                ImageView icon = new ImageView(ActivityListActivity.this);
                if (p.icon != null) icon.setImageDrawable(p.icon);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(38), dp(38));
                ilp.setMargins(0, 0, dp(12), 0);
                row.addView(icon, ilp);

                LinearLayout col = new LinearLayout(ActivityListActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

                TextView name = new TextView(ActivityListActivity.this);
                name.setText(p.label);
                name.setTextColor(TEXT);
                name.setTextSize(14);
                col.addView(name);

                TextView pkg = new TextView(ActivityListActivity.this);
                pkg.setText(p.pkg);
                pkg.setTextColor(MUTED);
                pkg.setTextSize(10);
                pkg.setSingleLine(true);
                pkg.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                col.addView(pkg);

                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showActivities(p.pkg, p.label);
                    }
                });
            } else {
                final ActivityRow a = activities.get(position);
                LinearLayout col = new LinearLayout(ActivityListActivity.this);
                col.setOrientation(LinearLayout.VERTICAL);
                row.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));

                TextView name = new TextView(ActivityListActivity.this);
                name.setText(a.shortName);
                name.setTextColor(TEXT);
                name.setTextSize(14);
                col.addView(name);

                TextView full = new TextView(ActivityListActivity.this);
                full.setText(a.name + (a.exported ? "" : "  · 未导出"));
                full.setTextColor(MUTED);
                full.setTextSize(10);
                full.setSingleLine(true);
                full.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                col.addView(full);

                row.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Intent data = new Intent();
                        data.putExtra(EXTRA_PKG, currentPkg);
                        data.putExtra(EXTRA_ACTIVITY, a.name);
                        setResult(RESULT_OK, data);
                        finish();
                    }
                });
            }
            return row;
        }
    }
}
