package com.yg.screenkeeper;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 所有"系统级"动作都走 ADB shell（经 Shizuku），不依赖 root。
 * 命令全部按 Android 12~15 通用写法，个别厂商 ROM 不认的会回落到备选。
 */
public final class DisplayController {

    private DisplayController() {
    }

    /* ==================== 息屏 / 亮屏 ==================== */

    /** 真息屏：KEYCODE_SLEEP */
    public static Shell.Result screenOff() {
        Shell.Result r = Shell.exec("input keyevent 223");
        if (!r.ok()) {
            r = Shell.exec("input keyevent KEYCODE_SLEEP");
        }
        return r;
    }

    /** 亮屏：KEYCODE_WAKEUP + 解锁界面消掉 */
    public static Shell.Result wakeUp() {
        Shell.Result r = Shell.exec("input keyevent 224");
        if (!r.ok()) {
            r = Shell.exec("input keyevent KEYCODE_WAKEUP");
        }
        Shell.exec("wm dismiss-keyguard");
        return r;
    }

    public static boolean isScreenOn() {
        // Android 12~16：dumpsys display 的 mScreenState 反映的是物理面板真实状态，
        // 也是唯一能区分"面板被 setDisplayPowerMode 关掉"和"系统 Awake"的信号。
        Shell.Result r = Shell.exec("dumpsys display | grep mScreenState");
        String t = r.out == null ? "" : r.out;
        if (t.contains("mScreenState=ON")) return true;
        if (t.contains("mScreenState=OFF") || t.contains("mScreenState=DOZE")
                || t.contains("mScreenState=DOZING")) return false;

        // 兜底：看窗口焦点是否为空（锁屏/灭屏时通常为 null）
        // 注意不能用 mWakefulness 判断——面板断电时系统仍是 Awake，会误判成"亮"。
        Shell.Result r2 = Shell.exec("dumpsys window | grep mCurrentFocus");
        String t2 = r2.out == null ? "" : r2.out;
        if (t2.contains("mCurrentFocus=null")) return false;
        return !t2.trim().isEmpty();
    }

    /* ==================== 显示设置快照 / 还原 ==================== */

    /**
     * 保存当前会影响"方向锁定"的系统设置。
     *
     * 为什么需要：某些 ROM（MIUI/HyperOS）在 shell 注入 WAKEUP、
     * 或改 stay_on 时，会顺带把 accelerometer_rotation / user_rotation 重置，
     * 表现为用户明明锁了竖屏，守护结束后变成自动旋转。
     * 这里在开始守护前存一份，退出时原样写回。
     */
    public static void backupDisplaySettings(Context ctx) {
        try {
            SharedPreferences sp = Prefs.get(ctx);
            if (sp.getInt(Prefs.KEY_SAVED_ACCEL_ROT, -1) >= 0) return;  // 已存过
            int accel = parseInt(Shell.exec("settings get system accelerometer_rotation").text(), -1);
            int userRot = parseInt(Shell.exec("settings get system user_rotation").text(), -1);
            sp.edit()
                    .putInt(Prefs.KEY_SAVED_ACCEL_ROT, accel)
                    .putInt(Prefs.KEY_SAVED_USER_ROT, userRot)
                    .apply();
            Log.append(ctx, "已保存方向设置 accel=" + accel + " userRot=" + userRot + "\n");
        } catch (Throwable t) {
            Log.append(ctx, "ERR 保存方向设置: " + t + "\n");
        }
    }

    /** 还原方向锁定设置 */
    public static String restoreDisplaySettings(Context ctx) {
        StringBuilder log = new StringBuilder();
        try {
            SharedPreferences sp = Prefs.get(ctx);
            int accel = sp.getInt(Prefs.KEY_SAVED_ACCEL_ROT, -1);
            int userRot = sp.getInt(Prefs.KEY_SAVED_USER_ROT, -1);
            if (accel >= 0) {
                log.append(cmd("settings put system accelerometer_rotation " + accel));
                sp.edit().remove(Prefs.KEY_SAVED_ACCEL_ROT).apply();
            }
            if (userRot >= 0) {
                log.append(cmd("settings put system user_rotation " + userRot));
                sp.edit().remove(Prefs.KEY_SAVED_USER_ROT).apply();
            }
        } catch (Throwable t) {
            log.append("ERR 还原方向设置: ").append(t).append('\n');
        }
        return log.toString();
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s == null ? "" : s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    /** 屏幕超时（毫秒）。熄屏挂机时调小，恢复时还原。 */
    public static int getScreenTimeout() {
        Shell.Result r = Shell.exec("settings get system screen_off_timeout");
        try {
            return Integer.parseInt(r.text());
        } catch (Throwable t) {
            return 60000;
        }
    }

    public static void setScreenTimeout(int ms) {
        Shell.exec("settings put system screen_off_timeout " + ms);
    }

    /** 进守护前备份超时值，退出时还原 */
    public static void backupTimeout(Context ctx) {
        int cur = getScreenTimeout();
        if (Prefs.get(ctx).getInt(Prefs.KEY_SAVED_TIMEOUT, -1) < 0) {
            Prefs.get(ctx).edit().putInt(Prefs.KEY_SAVED_TIMEOUT, cur).apply();
        }
    }

    public static void restoreTimeout(Context ctx) {
        int saved = Prefs.get(ctx).getInt(Prefs.KEY_SAVED_TIMEOUT, -1);
        if (saved > 0) {
            setScreenTimeout(saved);
            Prefs.get(ctx).edit().remove(Prefs.KEY_SAVED_TIMEOUT).apply();
        }
    }

    /** 系统亮度 0~255，-1 = 自动 */
    public static int getBrightness() {
        Shell.Result r = Shell.exec("settings get system screen_brightness");
        try {
            return Integer.parseInt(r.text());
        } catch (Throwable t) {
            return 128;
        }
    }

    public static void setBrightness(int value) {
        Shell.exec("settings put system screen_brightness " + Math.max(0, Math.min(255, value)));
    }

    /* ==================== 前台 / 拉起目标 ==================== */

    /** 当前前台包名，拿不到返回空串 */
    public static String topPackage() {
        // 优化：dumpsys activity activities 输出极大（几 MB），
        // 即使 grep 也是在设备端解析完整 dump。
        // 改用 dumpsys window 的 mCurrentFocus，输出小得多，一次就够。
        Shell.Result r = Shell.exec("dumpsys window | grep mCurrentFocus", 6000);
        String t = r.out == null ? "" : r.out;
        int i = t.indexOf(" u0 ");
        if (i >= 0) {
            String s = t.substring(i + 4);
            int sp = s.indexOf('/');
            if (sp > 0) {
                String pkg = s.substring(0, sp).trim();
                if (pkg.contains(".")) return pkg;
            }
        }

        // 备用：activity 的 topResumed（只在上面失败时才跑）
        Shell.Result r2 = Shell.exec("dumpsys activity activities | grep topResumedActivity", 8000);
        String t2 = r2.out == null ? "" : r2.out;
        int j = t2.indexOf(" u0 ");
        if (j >= 0) {
            String s = t2.substring(j + 4);
            int sp = s.indexOf('/');
            int sp2 = s.indexOf(' ');
            int end = sp > 0 ? sp : (sp2 > 0 ? sp2 : s.length());
            String pkg = s.substring(0, end).trim();
            if (pkg.contains(".")) return pkg;
        }
        return "";
    }

    /** 拉起目标应用（仅包名，走 monkey 模糊启动） */
    public static Shell.Result launch(String pkg) {
        return launch(pkg, null);
    }

    /**
     * 拉起目标应用。
     *
     * @param savedActivity 目标指定的 Activity（包名+Activity 目标时用）；为空则只按包名启动
     */
    public static Shell.Result launch(String pkg, String savedActivity) {
        if (pkg == null || pkg.isEmpty()) {
            Shell.Result r = new Shell.Result();
            r.err = "未选择目标应用";
            return r;
        }
        // 有指定 Activity：显式启动那个页面
        if (savedActivity != null && !savedActivity.isEmpty()) {
            String act = savedActivity.contains("/") ? savedActivity : pkg + "/" + savedActivity;
            // 校验属于目标包（排除 android.widget.FrameLayout 这类误存的控件类名）
            if (act.startsWith(pkg + "/") || act.startsWith(pkg + ".")) {
                Shell.Result r = Shell.exec("am start -n " + act, 15000);
                if (isAmStartOk(r)) return r;
            }
        }
        // 仅包名：按 LAUNCHER 隐式启动
        Shell.Result r = Shell.exec("monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1", 15000);
        if (r.ok() && !r.out.contains("No activities found")) return r;
        // 兜底
        return Shell.exec("am start -n \"$(cmd package resolve-activity --brief " + pkg
                + " | tail -1)\"", 15000);
    }

    /** am start 成功判定：exit 0 且输出不含错误 */
    private static boolean isAmStartOk(Shell.Result r) {
        if (r == null || !r.ok()) return false;
        String all = (r.out == null ? "" : r.out) + "\n" + (r.err == null ? "" : r.err);
        return !(all.contains("Error:") || all.contains("Error type")
                || all.contains("Permission Denial") || all.contains("does not exist"));
    }

    /**
     * 通过 dumpsys 拿当前前台 Activity 组件（包名/Activity）。
     * 用作抓取失败时的兜底（比如无障碍事件 class 名不是 Activity）。
     */
    public static String currentTopActivityComponent() {
        try {
            Shell.Result r = Shell.exec("dumpsys activity activities | grep topResumedActivity | head -1", 8000);
            String t = r.out == null ? "" : r.out;
            int i = t.indexOf(" u0 ");
            if (i < 0) return null;
            String rest = t.substring(i + 4).trim();
            int end = rest.length();
            int sp = rest.indexOf(' ');
            if (sp > 0) end = sp;
            int brace = rest.indexOf('}');
            if (brace > 0 && brace < end) end = brace;
            String comp = rest.substring(0, end).trim();
            if (comp.contains("/")) return comp;
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 解析目标应用的启动 Activity，返回 "包名/Activity" 形式，失败返回 null。
     */
    public static String resolveLauncherActivity(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        try {
            Shell.Result r = Shell.exec("cmd package resolve-activity --brief " + pkg
                    + " | tail -1", 10000);
            String t = r.text();
            if (t == null) return null;
            t = t.trim();
            if (t.isEmpty() || t.startsWith("No activity")) return null;
            if (!t.contains("/")) return null;
            if (!t.startsWith(pkg)) return null;
            return t;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 自检：逐条跑关键命令，返回可读报告 */
    public static String selfTest() {
        StringBuilder sb = new StringBuilder();
        sb.append("shell uid = ").append(Shell.exec("id").text()).append('\n');
        sb.append("屏幕状态 = ").append(isScreenOn() ? "亮" : "灭").append('\n');
        sb.append("前台应用 = ").append(topPackage()).append('\n');
        sb.append("超时设置 = ").append(getScreenTimeout()).append(" ms\n");
        sb.append("亮度设置 = ").append(getBrightness()).append('\n');
        sb.append("wakelock 写入测试: ").append(
                Shell.exec("settings put system screen_off_timeout " + getScreenTimeout()).ok() ? "OK" : "FAIL").append('\n');
        sb.append("dumpsys deviceidle: ").append(
                Shell.exec("dumpsys deviceidle | head -2").ok() ? "OK" : "FAIL").append('\n');
        sb.append("svc 可用: ").append(Shell.exec("svc power stayon false").ok() ? "OK" : "FAIL").append('\n');
        return sb.toString();
    }

    /* ==================== 保活 / 后台限制 ==================== */

    /**
     * 一次把所有"别杀我"的开关打开。
     * 自己（本 App）和所有目标应用走同一套规则——只保目标不保自己，
     * 前台服务一被杀就没人维持面板状态了，所以自己必须一起保。
     */
    public static String applyKeepAlive(Context ctx) {
        StringBuilder log = new StringBuilder();
        String self = ctx.getPackageName();

        // 1) 先保自己：前台服务 + app_process 子进程都挂在本 App 上
        log.append(keepOne(self));

        // 2) 再保所有目标应用
        for (String pkg : Prefs.packages(ctx)) {
            if (pkg.isEmpty() || pkg.equals(self)) continue;
            log.append(keepOne(pkg));
        }

        // 3) 整机层面：关掉 Doze 深度休眠与自适应电池（合并成一次）
        Shell.Result g = Shell.exec(
                "dumpsys deviceidle disable; "
                        + "settings put global app_standby_enabled 0; "
                        + "settings put global adaptive_battery_management_enabled 0", 15000);
        log.append((g.ok() ? "OK  " : "ERR ") + "global keepalive\n");
        return log.toString();
    }

    /**
     * 对单个包名施加全部保活措施。
     *
     * 优化：8 条命令合并成 1 次 sh -c 执行。
     * 每次 Shell.exec 都是一次 Shizuku 跨进程往返（几十~上百毫秒），
     * 原来 8 条 × 2 个包 = 16 次往返，实测要 3 秒多；
     * 合并后 2 次，几百毫秒。
     */
    private static String keepOne(String pkg) {
        String script = "dumpsys deviceidle whitelist +" + pkg + "; "
                + "cmd deviceidle whitelist +" + pkg + "; "
                + "cmd appops set " + pkg + " RUN_IN_BACKGROUND allow; "
                + "cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow; "
                + "cmd appops set " + pkg + " START_FOREGROUND allow; "
                + "cmd appops set " + pkg + " WAKE_LOCK allow; "
                + "am set-standby-bucket " + pkg + " active; "
                + "cmd activity set-inactive " + pkg + " false";
        Shell.Result r = Shell.exec(script, 20000);
        return (r.ok() ? "OK  " : "ERR ") + "keep " + pkg + "\n";
    }

    /** 只保自己（服务启动早期就要调，别等目标确定） */
    public static String keepSelf(Context ctx) {
        return keepOne(ctx.getPackageName());
    }

    /**
     * 撤销全部保活措施。
     *
     * 用户按电源键 = 明确"我不要保活了"，所以要连保活一起撤掉，
     * 不能只停服务——否则白名单、standby bucket、appops 还留着，
     * 下次任何东西都可能把它再拉起来。
     */
    public static String revertKeepAlive(Context ctx) {
        StringBuilder log = new StringBuilder();
        String self = ctx.getPackageName();

        // 自己
        log.append(unkeepOne(self));

        // 所有目标应用
        for (String pkg : Prefs.packages(ctx)) {
            if (pkg.isEmpty() || pkg.equals(self)) continue;
            log.append(unkeepOne(pkg));
        }

        // 整机层面恢复（合并成一次）
        Shell.Result g = Shell.exec(
                "dumpsys deviceidle enable; "
                        + "settings put global app_standby_enabled 1; "
                        + "settings put global adaptive_battery_management_enabled 1", 15000);
        log.append((g.ok() ? "OK  " : "ERR ") + "global unkeep\n");
        return log.toString();
    }

    /** 撤销单个包名的保活措施（同样合并成一次执行） */
    private static String unkeepOne(String pkg) {
        String script = "cmd deviceidle whitelist -" + pkg + "; "
                + "dumpsys deviceidle whitelist -" + pkg + "; "
                + "cmd appops set " + pkg + " RUN_IN_BACKGROUND default; "
                + "cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND default; "
                + "cmd appops set " + pkg + " START_FOREGROUND default; "
                + "cmd appops set " + pkg + " WAKE_LOCK default; "
                + "am set-standby-bucket " + pkg + " rare; "
                + "cmd activity set-inactive " + pkg + " true";
        Shell.Result r = Shell.exec(script, 20000);
        return (r.ok() ? "OK  " : "ERR ") + "unkeep " + pkg + "\n";
    }

    /** 还原被改过的系统设置 */
    public static String revertSystem(Context ctx) {
        StringBuilder log = new StringBuilder();
        log.append(cmd("dumpsys deviceidle enable"));
        log.append(cmd("settings put global app_standby_enabled 1"));
        int b = Prefs.get(ctx).getInt(Prefs.KEY_SAVED_BRIGHTNESS, -1);
        if (b >= 0) {
            setBrightness(b);
            Prefs.get(ctx).edit().remove(Prefs.KEY_SAVED_BRIGHTNESS).apply();
            log.append("brightness restored -> ").append(b).append('\n');
        }
        restoreTimeout(ctx);
        log.append(restoreDisplaySettings(ctx));
        return log.toString();
    }

    private static String cmd(String c) {
        Shell.Result r = Shell.exec(c, 8000);
        String s = r.text();
        if (s.length() > 200) s = s.substring(0, 200) + "…";
        return (r.ok() ? "OK  " : "ERR ") + c + (s.isEmpty() ? "" : "  → " + s) + "\n";
    }

    /**
     * 前台是不是锁屏 / 系统界面（SystemUI、锁屏、桌面）。
     * 用户按电源键唤醒后这些会先出现，此时不该把目标应用抢回前台。
     */
    public static boolean isSystemUiForeground(String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        String p = pkg.toLowerCase(java.util.Locale.ROOT);
        return p.equals("com.android.systemui")
                || p.startsWith("com.android.systemui")
                || p.contains("keyguard")
                || p.contains("lockscreen")
                || p.contains("statusbar")
                || p.contains("notificationshade")
                || p.contains("com.miui.aod")
                || p.contains("com.android.systemui.recents");
    }

    /** 目标是否真的在前台 */
    public static boolean isTargetForeground(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        return pkg.equals(topPackage());
    }
}
