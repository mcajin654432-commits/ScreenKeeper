package com.yg.screenkeeper;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 无障碍服务：读取当前前台窗口的包名 + Activity 类名。
 *
 * 为什么需要无障碍：Android 没有公开 API 能直接查到"当前前台 Activity"。
 * 无障碍服务能收到 TYPE_WINDOW_STATE_CHANGED 事件，事件里带 className；
 * 也可从 getWindows() 里读每个窗口的 root 节点包名。
 *
 * 配合「获取页面启动」按钮：用户打开目标页面后点按钮，把当前 Activity 记下来，
 * 之后息屏守护就用 am start -n 包名/Activity 精确拉起，不用 monkey 模糊启动。
 */
public class KeeperAccessibilityService extends AccessibilityService {

    /** 最近一次收到的窗口事件：包名 */
    private static volatile String lastPackage = "";
    /** 最近一次收到的窗口事件：Activity 类名（可能为空） */
    private static volatile String lastClass = "";
    private static volatile long lastTime = 0;

    /** 是否在监听（服务连接后为 true） */
    private static volatile boolean connected = false;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        connected = true;
    }

    /** 校验缓存：当前包声明的 Activity 名集合 */
    private static String cachedPkg = "";
    private static Set<String> cachedActivities = null;

    private boolean isDeclaredActivity(String pkg, String cls) {
        if (cls == null || cls.isEmpty()) return false;
        try {
            if (!pkg.equals(cachedPkg) || cachedActivities == null) {
                PackageInfo pi = getPackageManager()
                        .getPackageInfo(pkg, PackageManager.GET_ACTIVITIES);
                Set<String> set = new HashSet<>();
                if (pi.activities != null) {
                    for (ActivityInfo ai : pi.activities) {
                        if (ai != null && ai.name != null) set.add(ai.name);
                    }
                }
                cachedPkg = pkg;
                cachedActivities = set;
            }
            return cachedActivities.contains(cls);
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        try {
            // 只认窗口状态变化：内容变化事件的 className 常是 FrameLayout/View 这类控件名，
            // 之前没过滤，把真正的 Activity 名覆盖成了 android.widget.FrameLayout。
            if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;

            CharSequence pkg = event.getPackageName();
            CharSequence cls = event.getClassName();
            if (pkg == null || cls == null) return;
            String p = pkg.toString();
            String c = cls.toString();
            if (p.equals("com.android.systemui")) return;
            if (p.equals(getPackageName())) return;

            // 必须是该包在 Manifest 里声明的 Activity，否则不记录
            if (!isDeclaredActivity(p, c)) return;

            lastPackage = p;
            lastClass = c;
            lastTime = System.currentTimeMillis();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        connected = false;
        super.onDestroy();
    }

    /* ==================== 读取当前前台 ==================== */

    /**
     * 读取当前前台 Activity 的完整名（包名/类名）。
     * 优先用事件缓存的 className，拿不到再从窗口根节点兜底。
     */
    public static String currentActivity() {
        try {
            // 1) 最近一次窗口事件
            if (lastPackage != null && !lastPackage.isEmpty()) {
                // 事件之间的时间太久（>3s）就先信一次缓存，后面再用窗口列表校正
                return build(lastPackage, lastClass);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 通过窗口列表读当前前台窗口的包名。
     * 无障碍服务可以枚举所有窗口，取当前 focused / active 的那个。
     */
    public static String currentWindowPackage(KeeperAccessibilityService svc) {
        try {
            List<AccessibilityNodeInfo> roots = new ArrayList<>();
            for (android.view.accessibility.AccessibilityWindowInfo w : svc.getWindows()) {
                if (w == null) continue;
                if (w.getType() == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) {
                    AccessibilityNodeInfo r = w.getRoot();
                    if (r != null && r.getPackageName() != null) {
                        roots.add(r);
                    }
                }
            }
            for (AccessibilityNodeInfo r : roots) {
                CharSequence p = r.getPackageName();
                if (p != null && !p.toString().isEmpty()
                        && !p.toString().equals("com.android.systemui")) {
                    return p.toString();
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String build(String pkg, String cls) {
        if (pkg == null || pkg.isEmpty()) return null;
        if (cls == null || cls.isEmpty()) return pkg;
        // 去掉 android.app.Activity 这种基类名
        if (cls.equals("android.app.Activity") || cls.equals("android.view.View")) {
            return pkg;
        }
        if (cls.startsWith(pkg)) {
            return cls;   // 已经是 包名.类名
        }
        return pkg + "/" + cls;
    }

    /* ==================== 状态查询 ==================== */

    /** 无障碍服务是否已启用（能读到活动） */
    public static boolean isEnabled(Context ctx) {
        try {
            String flat = Settings.Secure.getString(ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (flat == null) return false;
            String me = ctx.getPackageName() + "/" + KeeperAccessibilityService.class.getName();
            String meShort = ctx.getPackageName() + "/." + KeeperAccessibilityService.class.getSimpleName();
            return flat.contains(me) || flat.contains(meShort);
        } catch (Throwable t) {
            return false;
        }
    }

    /** 无障碍服务是否正在运行 */
    public static boolean isConnected() {
        return connected;
    }

    public static String lastPackage() {
        return lastPackage;
    }

    public static String lastClass() {
        return lastClass;
    }

    /** 打开系统无障碍设置页 */
    public static void openSettings(Context ctx) {
        try {
            Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable ignored) {
        }
    }
}
