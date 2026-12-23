package com.yg.screenkeeper.server;

import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;

import java.lang.reflect.Method;

/**
 * 由 app_process 拉起的独立进程（uid=2000 shell），调用 framework @hide API
 * 直接控制物理显示面板的电源模式。
 *
 * 关屏但继续操作的机制是：
 *   SurfaceControl.setDisplayPowerMode(token, POWER_MODE_OFF)
 * 它关的是 SurfaceFlinger 的显示电源，不是 PowerManager 的系统睡眠，
 * 所以应用仍处于 resumed、输入注入照常生效。
 *
 * 取 token 的路径按 Android 版本分：
 *   - Android 10~13：SurfaceControl.getPhysicalDisplayIds / getPhysicalDisplayToken
 *     （或 getBuiltInDisplay / getInternalDisplayToken）
 *   - Android 14+（含 16）：这些方法可能不在 SurfaceControl 里，需要靠
 *     ClassLoaderFactory 从 SYSTEMSERVERCLASSPATH 加载
 *     com.android.server.display.DisplayControl，再调它的同名静态方法。
 *     这一技术方案参考了 scrcpy 的实现思路（Apache-2.0），本文件为独立实现。
 *
 * 用法（app_process 命令行参数）：
 *   off        关闭所有物理屏
 *   on         打开所有物理屏
 *   state      打印当前状态
 *   hold [秒]  关屏后阻塞；进程收到 SIGTERM 或到达超时自动恢复亮屏
 */
public final class Main {

    /** SurfaceControl.POWER_MODE_OFF */
    private static final int POWER_MODE_OFF = 0;
    /** SurfaceControl.POWER_MODE_NORMAL */
    private static final int POWER_MODE_NORMAL = 2;

    /** 失败时留下来的诊断信息，成功时不输出 */
    private static final StringBuilder DIAG = new StringBuilder();

    public static void main(String[] args) {
        int exit = 0;
        try {
            String cmd = args != null && args.length > 0 ? args[0] : "state";
            switch (cmd) {
                case "off":
                    exit = setPower(false) ? 0 : 3;
                    break;
                case "on":
                    exit = setPower(true) ? 0 : 3;
                    break;
                case "state": {
                    Boolean on = isScreenOn();
                    System.out.println("screenOn=" + (on == null ? "unknown" : on));
                    exit = 0;
                    break;
                }
                case "hold": {
                    // 可带超时：hold 1800 表示最多黑 30 分钟后自动亮屏
                    // （防 App 被系统杀死后屏幕永久黑着没人恢复）
                    long maxMs = 0;
                    if (args.length > 1) {
                        try {
                            maxMs = Long.parseLong(args[1]) * 1000L;
                        } catch (Throwable ignored) {
                        }
                    }
                    if (!setPower(false)) {
                        System.out.println("ERR cannot turn off display: " + DIAG);
                        exit = 3;
                        break;
                    }
                    System.out.println("OK hold max=" + (maxMs > 0 ? maxMs / 1000 + "s" : "unlimited"));
                    System.out.flush();
                    installRestoreHook();
                    awaitTermination(maxMs);
                    setPower(true);
                    break;
                }
                default:
                    System.err.println("unknown command: " + cmd);
                    exit = 2;
            }
        } catch (Throwable t) {
            System.err.println("ERR " + t);
            t.printStackTrace();
            exit = 1;
        }
        System.out.flush();
        System.err.flush();
        System.exit(exit);
    }

    /* ==================== 电源控制 ==================== */

    private static boolean setPower(boolean on) {
        DIAG.setLength(0);
        int mode = on ? POWER_MODE_NORMAL : POWER_MODE_OFF;

        boolean ok = applyToPhysicalDisplays(mode);
        if (!ok) {
            diag("physical path failed, trying built-in display");
            ok = applyToBuiltInDisplay(mode);
        }
        return ok;
    }

    /** Android 10+ 主路径：枚举所有物理屏，逐个设置电源模式 */
    private static boolean applyToPhysicalDisplays(int mode) {
        long[] ids = getPhysicalDisplayIds();
        if (ids == null || ids.length == 0) {
            diag("no physical display ids");
            return false;
        }

        boolean all = true;
        for (long id : ids) {
            IBinder token = getPhysicalDisplayToken(id);
            if (token == null) {
                diag("token null for display id " + id);
                all = false;
                continue;
            }
            boolean r = setDisplayPowerMode(token, mode);
            diag("display " + id + " mode=" + mode + " -> " + r);
            all &= r;
        }
        return all;
    }

    /** 老路径 / 部分厂商 ROM 的兜底：内置屏 token */
    private static boolean applyToBuiltInDisplay(int mode) {
        IBinder token = getBuiltInDisplay();
        if (token == null) {
            diag("no built-in display token");
            return false;
        }
        boolean r = setDisplayPowerMode(token, mode);
        diag("built-in mode=" + mode + " -> " + r);
        return r;
    }

    /* ==================== 显示 token 获取 ==================== */

    private static Class<?> surfaceControl() throws ClassNotFoundException {
        return Class.forName("android.view.SurfaceControl");
    }

    /* ---------- com.android.server.display.DisplayControl（Android 14+） ---------- */

    private static Class<?> displayControlClass;
    private static boolean displayControlTried;

    /**
     * 从 SYSTEMSERVERCLASSPATH 加载 com.android.server.display.DisplayControl。
     * 直接 Class.forName 找不到它——services.jar 不在 app_process 的 classpath 里。
     * 实现思路参考 scrcpy（Apache-2.0），本方法为独立编写，未复制其源码。
     * 三步调用序列：
     *   1) ClassLoaderFactory.createClassLoader(dexPath, null, null, systemClassLoader, 0, true, null)
     *   2) loadClass("com.android.server.display.DisplayControl")
     *   3) Runtime.loadLibrary0(DisplayControl.class, "android_servers")
     */
    private static synchronized Class<?> displayControl() {
        if (displayControlTried) return displayControlClass;
        displayControlTried = true;

        try {
            String path = System.getenv("SYSTEMSERVERCLASSPATH");
            if (path == null || path.isEmpty()) {
                diag("SYSTEMSERVERCLASSPATH is empty");
                return null;
            }

            Class<?> factory = Class.forName("com.android.internal.os.ClassLoaderFactory");
            Method create = factory.getDeclaredMethod("createClassLoader",
                    String.class, String.class, String.class,
                    ClassLoader.class, int.class, boolean.class, String.class);
            ClassLoader loader = (ClassLoader) create.invoke(null,
                    path, null, null, ClassLoader.getSystemClassLoader(), 0, true, null);

            Class<?> dc = loader.loadClass("com.android.server.display.DisplayControl");

            Method loadLibrary0 = Runtime.class.getDeclaredMethod("loadLibrary0",
                    Class.class, String.class);
            loadLibrary0.setAccessible(true);
            loadLibrary0.invoke(Runtime.getRuntime(), dc, "android_servers");

            displayControlClass = dc;
            diag("DisplayControl loaded");
        } catch (Throwable t) {
            diag("DisplayControl load failed: " + t);
            displayControlClass = null;
        }
        return displayControlClass;
    }

    private static long[] idsViaDisplayControl() {
        Class<?> dc = displayControl();
        if (dc == null) return null;
        try {
            Method m = dc.getMethod("getPhysicalDisplayIds");
            Object r = m.invoke(null);
            if (r instanceof long[]) return (long[]) r;
        } catch (Throwable t) {
            diag("DisplayControl.getPhysicalDisplayIds failed: " + t);
        }
        return null;
    }

    private static IBinder tokenViaDisplayControl(long id) {
        Class<?> dc = displayControl();
        if (dc == null) return null;
        try {
            Method m = dc.getMethod("getPhysicalDisplayToken", long.class);
            Object r = m.invoke(null, id);
            if (r instanceof IBinder) return (IBinder) r;
        } catch (Throwable t) {
            diag("DisplayControl.getPhysicalDisplayToken failed: " + t);
        }
        return null;
    }

    /* ---------- SurfaceControl 静态方法（Android 10~13） ---------- */

    private static long[] getPhysicalDisplayIds() {
        long[] ids = idsViaDisplayControl();
        if (ids != null && ids.length > 0) return ids;

        try {
            Method m = surfaceControl().getMethod("getPhysicalDisplayIds");
            Object r = m.invoke(null);
            if (r instanceof long[]) return (long[]) r;
        } catch (Throwable t) {
            diag("SurfaceControl.getPhysicalDisplayIds failed: " + t);
        }
        return ids;
    }

    private static IBinder getPhysicalDisplayToken(long id) {
        IBinder token = tokenViaDisplayControl(id);
        if (token != null) return token;

        try {
            Method m = surfaceControl().getMethod("getPhysicalDisplayToken", long.class);
            Object r = m.invoke(null, id);
            if (r instanceof IBinder) return (IBinder) r;
        } catch (Throwable t) {
            diag("SurfaceControl.getPhysicalDisplayToken failed: " + t);
        }
        return null;
    }

    private static IBinder getBuiltInDisplay() {
        // Android 14+ 新增 getInternalDisplayToken（无参）
        if (Build.VERSION.SDK_INT >= 34) {
            IBinder b = tryStatic("getInternalDisplayToken");
            if (b != null) return b;
        }
        // Android 10+ 的 getBuiltInDisplay 已改为无参
        if (Build.VERSION.SDK_INT >= 29) {
            IBinder b = tryStatic("getBuiltInDisplay");
            if (b != null) return b;
        } else {
            try {
                Method m = surfaceControl().getMethod("getBuiltInDisplay", int.class);
                Object r = m.invoke(null, 0);
                if (r instanceof IBinder) return (IBinder) r;
            } catch (Throwable ignored) {
            }
        }
        // 最后兜底：拿第一块物理屏
        long[] ids = getPhysicalDisplayIds();
        if (ids != null && ids.length > 0) {
            return getPhysicalDisplayToken(ids[0]);
        }
        return null;
    }

    private static IBinder tryStatic(String name) {
        try {
            Method m = surfaceControl().getMethod(name);
            Object r = m.invoke(null);
            if (r instanceof IBinder) return (IBinder) r;
        } catch (Throwable ignored) {
        }
        return null;
    }

    /* ---------- 真正关面板的调用 ---------- */

    /**
     * 反射调用 SurfaceControl.setDisplayPowerMode(IBinder, int)。
     * 注意：Android 16 上该方法是 void（旧版有的返回 boolean），
     * 所以 invoke 返回 null 也算成功，只有抛异常/返回 Boolean.FALSE 才算失败。
     */
    private static boolean setDisplayPowerMode(IBinder token, int mode) {
        if (token == null) return false;
        try {
            Method m = surfaceControl().getMethod("setDisplayPowerMode", IBinder.class, int.class);
            Object r = m.invoke(null, token, mode);
            if (r instanceof Boolean) return (Boolean) r;
            return true;
        } catch (Throwable t) {
            diag("setDisplayPowerMode failed: " + t);
            return false;
        }
    }

    /** 读一下当前是否点亮，用于自检；拿不到返回 null，交给 App 走 dumpsys */
    private static Boolean isScreenOn() {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method get = sm.getMethod("getService", String.class);
            IBinder b = (IBinder) get.invoke(null, "power");
            Class<?> stub = Class.forName("android.os.IPowerManager$Stub");
            Method asInterface = stub.getMethod("asInterface", IBinder.class);
            Object pm = asInterface.invoke(null, b);
            Method isOn = pm.getClass().getMethod("isInteractive");
            Object r = isOn.invoke(pm);
            if (r instanceof Boolean) return (Boolean) r;
        } catch (Throwable t) {
            diag("isScreenOn failed: " + t);
        }
        return null;
    }

    /* ==================== hold 模式 ==================== */

    private static final Object STOP_LOCK = new Object();
    private static boolean stopping = false;

    /**
     * 只装 shutdown hook。不监听 stdin：app_process 的 stdin 往往是 /dev/null，
     * 一读就 EOF，会立刻把屏幕又点亮。
     * 恢复亮屏靠三件事：destroy() 发 SIGTERM 触发 hook、hold 超时自动恢复、App 侧监控重建。
     */
    private static void installRestoreHook() {
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    setPower(true);
                } catch (Throwable ignored) {
                }
                // 直接在本进程（shell 身份）发唤醒键：避免再绕一次 Shizuku 拉起
                // input 进程，按电源键后能更快亮屏。
                try {
                    Process p = Runtime.getRuntime().exec(
                            new String[]{"/system/bin/input", "keyevent", "224"});
                    p.waitFor();
                } catch (Throwable ignored) {
                }
            }
        }, "restore-on-exit"));
    }

    private static void awaitTermination(long maxMs) {
        long start = SystemClock.elapsedRealtime();
        synchronized (STOP_LOCK) {
            while (!stopping) {
                if (maxMs > 0 && SystemClock.elapsedRealtime() - start > maxMs) break;
                try {
                    STOP_LOCK.wait(500);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }

    private static void diag(String s) {
        if (DIAG.length() < 2000) {
            if (DIAG.length() > 0) DIAG.append("; ");
            DIAG.append(s);
        }
    }

    private Main() {
    }
}