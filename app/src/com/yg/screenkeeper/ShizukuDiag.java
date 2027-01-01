package com.yg.screenkeeper;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.os.Build;
import android.os.Bundle;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import rikka.shizuku.Shizuku;

/**
 * Shizuku / ADB 权限申请流程诊断。
 *
 * 记录：binder 是否收到 / 是否断开 / 权限申请结果，以及应用自身的 Shizuku 配置
 * （uses-permission、application 的 V3_SUPPORT 元数据、ShizukuProvider 声明）。
 * 在引导页点「导出 ADB 权限日志」时，把下面所有信息拼成文本导出到 Download/。
 */
public final class ShizukuDiag {

    private static final int MAX_EVENTS = 200;
    private static final List<String> EVENTS =
            Collections.synchronizedList(new ArrayList<String>());
    private static final SimpleDateFormat TF =
            new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private static boolean installed = false;
    private static Context appCtx;

    private static final Shizuku.OnBinderReceivedListener RECEIVED =
            new Shizuku.OnBinderReceivedListener() {
                @Override
                public void onBinderReceived() {
                    event("收到 binder（OnBinderReceivedListener）");
                }
            };

    private static final Shizuku.OnBinderDeadListener DEAD =
            new Shizuku.OnBinderDeadListener() {
                @Override
                public void onBinderDead() {
                    event("binder 断开（OnBinderDeadListener）");
                }
            };

    private static final Shizuku.OnRequestPermissionResultListener PERM =
            new Shizuku.OnRequestPermissionResultListener() {
                @Override
                public void onRequestPermissionResult(int requestCode, int grantResult) {
                    event("权限申请结果 requestCode=" + requestCode + " grantResult=" + grantResult);
                }
            };

    private ShizukuDiag() {
    }

    /** 安装一次事件监听（幂等）。每个进程只装一次，Activity 重建不重复添加。 */
    public static synchronized void install(Context ctx) {
        appCtx = ctx.getApplicationContext();
        if (installed) return;
        installed = true;
        event("安装 Shizuku 事件监听（进程启动）");
        try {
            Shizuku.addBinderReceivedListenerSticky(RECEIVED);
        } catch (Throwable t) {
            event("addBinderReceivedListener 失败: " + t);
        }
        try {
            Shizuku.addBinderDeadListener(DEAD);
        } catch (Throwable t) {
            event("addBinderDeadListener 失败: " + t);
        }
        try {
            Shizuku.addRequestPermissionResultListener(PERM);
        } catch (Throwable t) {
            event("addRequestPermissionResultListener 失败: " + t);
        }
    }

    public static void event(String msg) {
        String line = TF.format(new Date()) + " " + msg;
        synchronized (EVENTS) {
            EVENTS.add(line);
            while (EVENTS.size() > MAX_EVENTS) EVENTS.remove(0);
        }
        try {
            if (appCtx != null) Log.append(appCtx, "[shizuku] " + msg + "\n");
        } catch (Throwable ignored) {
        }
    }

    /* ==================== 导出 ==================== */

    public static LogExport.Result export(Context ctx) {
        return LogExport.exportText(ctx, "ScreenKeeper-shizuku-log-", buildReport(ctx));
    }

    public static String buildReport(Context ctx) {
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US);
        sb.append("ScreenKeeper ADB/Shizuku 权限诊断日志\n");
        sb.append("时间: ").append(df.format(new Date())).append('\n');

        PackageManager pm = ctx.getPackageManager();
        String pkg = ctx.getPackageName();

        PackageInfo self = null;
        try {
            self = pm.getPackageInfo(pkg,
                    PackageManager.GET_PERMISSIONS | PackageManager.GET_PROVIDERS
                            | PackageManager.GET_META_DATA);
        } catch (Throwable ignored) {
        }
        sb.append("应用: ").append(pkg);
        if (self != null) {
            sb.append(" versionName=").append(self.versionName)
                    .append(" versionCode=").append(self.getLongVersionCode());
        }
        sb.append('\n');
        sb.append("设备: ").append(Build.MANUFACTURER).append(' ').append(Build.BRAND)
                .append(' ').append(Build.MODEL).append('\n');
        sb.append("系统: Android ").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(") display=")
                .append(Build.DISPLAY).append('\n');
        sb.append("本应用 uid: ").append(android.os.Process.myUid()).append('\n');

        // ---- Shizuku 应用 ----
        sb.append("\n---------- Shizuku 应用 ----------\n");
        PackageInfo sh = null;
        try {
            sh = pm.getPackageInfo("moe.shizuku.privileged.api", 0);
        } catch (Throwable ignored) {
        }
        if (sh == null) {
            sb.append("未安装 moe.shizuku.privileged.api（或不可见）\n");
        } else {
            sb.append("已安装: versionName=").append(sh.versionName)
                    .append(" versionCode=").append(sh.getLongVersionCode())
                    .append(" uid=").append(sh.applicationInfo != null ? sh.applicationInfo.uid : -1)
                    .append('\n');
            boolean enabled = sh.applicationInfo != null && sh.applicationInfo.enabled;
            sb.append("应用 enabled=").append(enabled).append('\n');
        }
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
                StringBuilder ps = new StringBuilder();
                if (procs != null) {
                    for (ActivityManager.RunningAppProcessInfo p : procs) {
                        if (p.processName != null && p.processName.contains("shizuku")) {
                            ps.append(p.processName).append("(pid=").append(p.pid).append(") ");
                        }
                    }
                }
                sb.append("Shizuku 相关进程(getRunningAppProcesses): ")
                        .append(ps.length() == 0 ? "无（或受系统限制不可见）" : ps.toString()).append('\n');
            }
        } catch (Throwable t) {
            sb.append("getRunningAppProcesses 失败: ").append(t).append('\n');
        }

        // ---- 本应用 Shizuku 配置 ----
        sb.append("\n---------- 本应用 Shizuku 配置 ----------\n");
        boolean hasPerm = false;
        if (self != null && self.requestedPermissions != null) {
            for (String p : self.requestedPermissions) {
                if ("moe.shizuku.manager.permission.API_V23".equals(p)) hasPerm = true;
            }
        }
        sb.append("声明 uses-permission API_V23: ").append(hasPerm).append('\n');

        boolean v3App = false;
        if (self != null && self.applicationInfo != null && self.applicationInfo.metaData != null) {
            v3App = self.applicationInfo.metaData.getBoolean("moe.shizuku.client.V3_SUPPORT", false);
            sb.append("application metaData 全部键: ");
            Bundle md = self.applicationInfo.metaData;
            for (String k : md.keySet()) {
                sb.append(k).append('=').append(String.valueOf(md.get(k))).append("; ");
            }
            sb.append('\n');
        }
        sb.append("application metaData V3_SUPPORT: ").append(v3App).append('\n');

        ProviderInfo selfProv = null;
        if (self != null && self.providers != null) {
            for (ProviderInfo pi : self.providers) {
                if (pi.authority != null && pi.authority.endsWith(".shizuku")) {
                    selfProv = pi;
                }
            }
        }
        if (selfProv != null) {
            sb.append("provider: name=").append(selfProv.name)
                    .append(" authority=").append(selfProv.authority)
                    .append(" exported=").append(selfProv.exported)
                    .append(" readPermission=").append(selfProv.readPermission)
                    .append(" writePermission=").append(selfProv.writePermission)
                    .append('\n');
            if (selfProv.metaData != null) {
                sb.append("provider metaData V3_SUPPORT: ")
                        .append(selfProv.metaData.getBoolean("moe.shizuku.client.V3_SUPPORT", false))
                        .append('\n');
            }
        } else {
            sb.append("provider: 未找到 <包名>.shizuku 的 provider 声明\n");
        }
        try {
            ProviderInfo resolved = pm.resolveContentProvider(pkg + ".shizuku", PackageManager.GET_META_DATA);
            sb.append("resolveContentProvider(").append(pkg).append(".shizuku): ")
                    .append(resolved != null ? resolved.name : "null").append('\n');
        } catch (Throwable t) {
            sb.append("resolveContentProvider 失败: ").append(t).append('\n');
        }

        // ---- 运行时状态 ----
        sb.append("\n---------- 运行时状态 ----------\n");
        boolean binderNotNull = false;
        try {
            binderNotNull = Shizuku.getBinder() != null;
        } catch (Throwable t) {
            sb.append("getBinder 异常: ").append(t).append('\n');
        }
        sb.append("getBinder() != null: ").append(binderNotNull).append('\n');

        boolean ping = false;
        try {
            ping = Shizuku.pingBinder();
        } catch (Throwable t) {
            sb.append("pingBinder 异常: ").append(t).append('\n');
        }
        sb.append("pingBinder(): ").append(ping).append('\n');

        try {
            sb.append("isPreV11(): ").append(Shizuku.isPreV11()).append('\n');
        } catch (Throwable t) {
            sb.append("isPreV11 异常: ").append(t).append('\n');
        }
        try {
            sb.append("Shizuku.getVersion(): ").append(Shizuku.getVersion()).append('\n');
        } catch (Throwable t) {
            sb.append("getVersion 异常: ").append(t).append('\n');
        }
        try {
            sb.append("Shizuku.getUid(): ").append(Shizuku.getUid()).append('\n');
        } catch (Throwable t) {
            sb.append("getUid 异常: ").append(t).append('\n');
        }
        try {
            int grant = Shizuku.checkSelfPermission();
            sb.append("checkSelfPermission(): ").append(grant)
                    .append(grant == PackageManager.PERMISSION_GRANTED ? " (GRANTED)" : " (DENIED)")
                    .append('\n');
        } catch (Throwable t) {
            sb.append("checkSelfPermission 异常: ").append(t).append('\n');
        }
        try {
            sb.append("shouldShowRequestPermissionRationale(): ")
                    .append(Shizuku.shouldShowRequestPermissionRationale()).append('\n');
        } catch (Throwable t) {
            sb.append("shouldShowRequestPermissionRationale 异常: ").append(t).append('\n');
        }
        try {
            sb.append("Shizuku.getServerPatchVersion(): ")
                    .append(Shizuku.getServerPatchVersion()).append('\n');
        } catch (Throwable t) {
            sb.append("getServerPatchVersion 异常: ").append(t).append('\n');
        }
        sb.append("Shell.ready(): ").append(Shell.ready()).append('\n');
        sb.append("Shell.stateText(): ").append(Shell.stateText()).append('\n');

        // ---- 事件记录 ----
        sb.append("\n---------- Shizuku 事件记录（本次进程） ----------\n");
        synchronized (EVENTS) {
            if (EVENTS.isEmpty()) {
                sb.append("(无)\n");
            } else {
                for (String e : EVENTS) sb.append(e).append('\n');
            }
        }

        // ---- 自动判断 ----
        sb.append("\n---------- 自动判断 ----------\n");
        if (sh == null) {
            sb.append("环境问题：Shizuku 未安装或本应用看不到 Shizuku 包。\n");
        }
        if (!hasPerm) {
            sb.append("软件问题：Manifest 没有声明 moe.shizuku.manager.permission.API_V23。\n");
        }
        if (!v3App) {
            sb.append("软件问题：application metaData 缺少 moe.shizuku.client.V3_SUPPORT，"
                    + "Shizuku 的授权管理列表不会显示本应用（该 meta-data 必须放在 <application> 下）。\n");
        }
        if (selfProv != null
                && !"android.permission.INTERACT_ACROSS_USERS_FULL".equals(selfProv.readPermission)) {
            sb.append("软件问题：ShizukuProvider 的 android:permission 不是 "
                    + "android.permission.INTERACT_ACROSS_USERS_FULL（当前="
                    + selfProv.readPermission + "）。Shizuku 以 shell(uid 2000) 调用本 provider 时会被拒，"
                    + "binder 送不到本应用。\n");
        }
        if (!ping) {
            sb.append("binder 未收到：本应用从未拿到 Shizuku binder。可能：\n"
                    + "  1) 新装/更新本应用后 Shizuku 服务还没向它分发 binder——打开 Shizuku 重启服务一次，"
                    + "或强行停止本应用再打开；\n"
                    + "  2) Shizuku 服务已停止（服务端进程被杀）；\n"
                    + "  3) 样机 ROM 限制（Shizuku 的进程/UID 监听失效），可换一台机器或重启 Shizuku 对比。\n");
        } else {
            try {
                int g = Shizuku.checkSelfPermission();
                if (g != PackageManager.PERMISSION_GRANTED) {
                    sb.append("binder 正常，但本应用还未获得 Shizuku 授权——在引导页点「申请 Shizuku 权限」。\n");
                } else {
                    sb.append("Shizuku binder 与授权均正常。\n");
                }
            } catch (Throwable ignored) {
            }
        }
        return sb.toString();
    }
}
