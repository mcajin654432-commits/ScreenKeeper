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
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 列出应用的 Activity。
 *
 * 不启动任何东西：只做浏览和"选中即设为目标"。
 * 先用 PackageManager 列出所有已安装包名，点开一个包，
 * 用 getPackageInfo(pkg, GET_ACTIVITIES) 列出该包声明的 Activity。
 * 选中的 Activity 会作为"包名 + Activity"目标回传给主页（与仅包名目标共用一个槽位）。
 *
 * 不需要无障碍，只需要包可见性（Manifest 里已声明 QUERY_ALL_PACKAGES）。
 */
public class ActivityListActivity extends Activity {

    public static final String EXTRA_PKG = "pkg";
    public static final String EXTRA_ACTIVITY = "activity";

    private static final int BG = 0xFF0B1220;
    private static final int CARD = 0xFF131C2B;
    private static final int TEXT = 0xFFC9D6E8;
    private static final int MUTED = 0xFF7C8DA6;
    private static final int ACCENT = 0xFF4CC2FF;

    private ListView list;
    private TextView titleTv;
    private TextView countTv;
    private Button backBtn;

    private final List<PackageRow> packages = new ArrayList<>();
    private final List<ActivityRow> activities = new ArrayList<>();
    private boolean inActivities = false;
    private String currentPkg = "";
    private RowAdapter adapter;

    private static class PackageRow {
        String label;
        String pkg;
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
        backBtn.setBackgroundColor(CARD);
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

        countTv = new TextView(this);
        countTv.setTextColor(MUTED);
        countTv.setTextSize(11);
        countTv.setPadding(0, dp(8), 0, dp(8));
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
        packages.clear();
        for (ApplicationInfo ai : apps) {
            PackageRow r = new PackageRow();
            r.pkg = ai.packageName;
            r.label = String.valueOf(pm.getApplicationLabel(ai));
            try {
                r.icon = pm.getApplicationIcon(ai);
            } catch (Throwable ignored) {
            }
            packages.add(r);
        }
        Collections.sort(packages, new Comparator<PackageRow>() {
            @Override
            public int compare(PackageRow a, PackageRow b) {
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        showPackages();
    }

    private void showPackages() {
        inActivities = false;
        currentPkg = "";
        titleTv.setText("Activity 列表");
        countTv.setText("共 " + packages.size() + " 个应用，点击查看 Activity");
        adapter.notifyDataSetChanged();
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
            return inActivities ? activities.size() : packages.size();
        }

        @Override
        public Object getItem(int position) {
            return inActivities ? activities.get(position) : packages.get(position);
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
            row.setBackgroundColor(CARD);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.setMargins(0, 0, 0, dp(6));
            row.setLayoutParams(rlp);

            if (!inActivities) {
                final PackageRow p = packages.get(position);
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