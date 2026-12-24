package com.yg.screenkeeper;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** 配置项集中放这里，服务与界面共用。 */
public final class Prefs {

    public static final String NAME = "screenkeeper";

    public static final String KEY_TARGET = "target_pkg";
    public static final String KEY_PACKAGES = "pkg_list";
    public static final String KEY_AUTO_FRONT = "auto_front";
    /** 抓取到的启动 Activity（类名，可空） */
    public static final String KEY_LAUNCH_ACTIVITY = "launch_activity";
    /** 最近抓取的 Activity 历史，每行 "pkg\tactivity" */
    public static final String KEY_ACTIVITY_HISTORY = "activity_history";
    /** 悬浮窗位置 */
    public static final String KEY_OVERLAY_X = "overlay_x";
    public static final String KEY_OVERLAY_Y = "overlay_y";
    /** 「获取页面启动」须知是否已展示过（仅一次） */
    public static final String KEY_GRAB_NOTICE = "grab_notice_shown";
    public static final String KEY_INTERVAL = "interval";
    public static final String KEY_SAVED_BRIGHTNESS = "saved_brightness";
    public static final String KEY_SAVED_TIMEOUT = "saved_timeout";
    /** 用户按电源键退出过：在用户手动重新开始守护之前，不再施加任何保活 */
    public static final String KEY_KEEPALIVE_REVOKED = "keepalive_revoked";
    /** 方向锁定设置快照 */
    public static final String KEY_SAVED_ACCEL_ROT = "saved_accel_rot";
    public static final String KEY_SAVED_USER_ROT = "saved_user_rot";
    /** 首次引导页是否已完成 */
    public static final String KEY_GUIDE_DONE = "guide_done";
    /** 息屏最长时间（分钟）；0 = 无限制 */
    public static final String KEY_HOLD_MINUTES = "hold_minutes";
    /** 是否已设置过息屏时长（首次点开始才弹设置框） */
    public static final String KEY_HOLD_CONFIGURED = "hold_configured";

    private Prefs() {
    }

    public static SharedPreferences get(Context c) {
        return c.getApplicationContext().getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    /* ==================== 当前生效目标 ==================== */

    public static String target(Context c) {
        return get(c).getString(KEY_TARGET, "");
    }

    /**
     * 设置目标（仅包名）。会清掉之前记录的 Activity ——
     * 目标和 Activity 共用一个槽位，新的顶掉旧的。
     */
    public static void setTarget(Context c, String pkg) {
        String p = pkg == null ? "" : pkg;
        get(c).edit()
                .putString(KEY_TARGET, p)
                .putString(KEY_PACKAGES, p)
                .putString(KEY_LAUNCH_ACTIVITY, "")
                .apply();
    }

    /** 设置目标（包名 + 指定 Activity），同样独占这一个槽位 */
    public static void setTargetActivity(Context c, String pkg, String cls) {
        String p = pkg == null ? "" : pkg;
        get(c).edit()
                .putString(KEY_TARGET, p)
                .putString(KEY_PACKAGES, p)
                .putString(KEY_LAUNCH_ACTIVITY, cls == null ? "" : cls)
                .apply();
    }

    /* ==================== 包名列表 ==================== */

    /**
     * 全部包名（换行分隔存 SharedPreferences）。
     * 空列表时回落到旧的单目标，保证从 1.2 升级上来的数据不丢。
     */
    public static List<String> packages(Context c) {
        String raw = get(c).getString(KEY_PACKAGES, "");
        List<String> out = new ArrayList<>();
        if (raw != null && !raw.isEmpty()) {
            for (String line : raw.split("\n")) {
                String s = line.trim();
                if (!s.isEmpty() && !out.contains(s)) out.add(s);
            }
        }
        if (out.isEmpty()) {
            String legacy = target(c);
            if (legacy != null && !legacy.isEmpty()) out.add(legacy);
        }
        // 只保留一个目标：多目标会让"谁在前台算正常"无法判定
        if (out.size() > 1) {
            List<String> one = new ArrayList<>();
            one.add(out.get(0));
            return one;
        }
        return out;
    }

    private static void savePackages(Context c, List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        get(c).edit().putString(KEY_PACKAGES, sb.toString()).apply();
    }

    /**
     * 设置唯一的目标应用。新包名直接替换旧的，不做累加。
     *
     * 为什么只能一个：息屏守护 + 自动拉回前台这两件事都以"当前目标"为前提，
     * 多个目标时"谁在前台算正常"就说不清，来回切换必然打架。
     */
    public static void addPackage(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        List<String> list = new ArrayList<>();
        list.add(pkg);
        savePackages(c, list);
        setTarget(c, pkg);
    }

    public static void removePackage(Context c, String pkg) {
        List<String> list = packages(c);
        if (!list.remove(pkg)) return;
        savePackages(c, list);
        // 删掉的正好是当前目标，就顺延到第一个；列表空了就清空
        if (pkg.equals(target(c))) {
            setTarget(c, list.isEmpty() ? "" : list.get(0));
        }
    }

    /* ==================== 其它 ==================== */

    public static String launchActivity(Context c) {
        return get(c).getString(KEY_LAUNCH_ACTIVITY, "");
    }

    public static void setLaunchActivity(Context c, String cls) {
        get(c).edit().putString(KEY_LAUNCH_ACTIVITY, cls == null ? "" : cls).apply();
    }

    /* ---------- 最近抓取的 Activity 历史（最多 5 条，最新在前） ---------- */

    public static final int HISTORY_MAX = 5;

    /** 返回历史列表，每项是 {pkg, activity, ts} —— 这里简化为 "pkg|act" 字符串 */
    public static List<String> activityHistory(Context c) {
        List<String> out = new ArrayList<>();
        String raw = get(c).getString(KEY_ACTIVITY_HISTORY, "");
        if (raw != null && !raw.isEmpty()) {
            for (String line : raw.split("\n")) {
                if (!line.isEmpty()) out.add(line);
            }
        }
        return out;
    }

    /** 清空历史（下次打开"获取页面启动"时调用） */
    public static void clearActivityHistory(Context c) {
        get(c).edit().putString(KEY_ACTIVITY_HISTORY, "").apply();
    }

    public static void pushActivityHistory(Context c, String pkg, String act) {
        if (pkg == null || pkg.isEmpty()) return;
        String entry = pkg + "|" + (act == null ? "" : act);
        List<String> list = activityHistory(c);
        list.remove(entry);          // 相同条目提到最前
        list.add(0, entry);
        while (list.size() > HISTORY_MAX) list.remove(list.size() - 1);
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        get(c).edit().putString(KEY_ACTIVITY_HISTORY, sb.toString()).apply();
    }

    public static void setOverlayPos(Context c, int x, int y) {
        get(c).edit().putInt(KEY_OVERLAY_X, x).putInt(KEY_OVERLAY_Y, y).apply();
    }

    public static int[] overlayPos(Context c) {
        return new int[]{
                get(c).getInt(KEY_OVERLAY_X, -1),
                get(c).getInt(KEY_OVERLAY_Y, -1)
        };
    }

    public static boolean grabNoticeShown(Context c) {
        return get(c).getBoolean(KEY_GRAB_NOTICE, false);
    }

    public static void setGrabNoticeShown(Context c, boolean v) {
        get(c).edit().putBoolean(KEY_GRAB_NOTICE, v).apply();
    }

    public static boolean autoFront(Context c) {
        return get(c).getBoolean(KEY_AUTO_FRONT, true);
    }

    public static void setAutoFront(Context c, boolean v) {
        get(c).edit().putBoolean(KEY_AUTO_FRONT, v).apply();
    }

    /** 保活是否已被用户撤销（按电源键退出过） */
    public static boolean keepAliveRevoked(Context c) {
        return get(c).getBoolean(KEY_KEEPALIVE_REVOKED, false);
    }

    public static void setKeepAliveRevoked(Context c, boolean v) {
        get(c).edit().putBoolean(KEY_KEEPALIVE_REVOKED, v).apply();
    }

    public static boolean guideDone(Context c) {
        return get(c).getBoolean(KEY_GUIDE_DONE, false);
    }

    public static void setGuideDone(Context c, boolean v) {
        get(c).edit().putBoolean(KEY_GUIDE_DONE, v).apply();
    }

    /** 息屏最长时间（分钟），0 表示无限制 */
    public static int holdMinutes(Context c) {
        return get(c).getInt(KEY_HOLD_MINUTES, 30);
    }

    public static boolean holdConfigured(Context c) {
        return get(c).getBoolean(KEY_HOLD_CONFIGURED, false);
    }

    public static void setHoldConfigured(Context c, boolean v) {
        get(c).edit().putBoolean(KEY_HOLD_CONFIGURED, v).apply();
    }

    public static void setHoldMinutes(Context c, int min) {
        get(c).edit().putInt(KEY_HOLD_MINUTES, Math.max(0, min)).apply();
    }

    public static int interval(Context c) {
        return get(c).getInt(KEY_INTERVAL, 15);
    }

    public static void setInterval(Context c, int sec) {
        get(c).edit().putInt(KEY_INTERVAL, sec).apply();
    }
}
