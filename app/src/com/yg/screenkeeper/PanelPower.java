package com.yg.screenkeeper;

import android.content.Context;
import android.os.PowerManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;

/**
 * 面板电源控制器。
 *
 * 机制（技术方案参考 scrcpy，Apache-2.0；本文件为独立实现）：
 *   app_process 以 shell(uid=2000) 身份加载 keeper-server.jar，
 *   反射调用 SurfaceControl.setDisplayPowerMode(token, POWER_MODE_OFF)
 *   关闭物理显示面板，但系统不进入睡眠，应用保持 resumed，输入照常。
 *
 * 为什么普通 App 做不到：setDisplayPowerMode 是 @hide 且需要
 * INJECT_EVENTS / shell 级权限；只有通过 app_process 以 shell 身份运行才行。
 */
public final class PanelPower {

    public static final String REMOTE_DIR = "/data/local/tmp";
    public static final String REMOTE_JAR = REMOTE_DIR + "/keeper-server.jar";
    private static final String ASSET = "keeper-server.jar";
    /**
     * hold 进程超时参数。
     *
     * 传 0 = server 端不设上限，由 App 的 checkHoldTimeout() 统一计时。
     * 为什么不让 server 自己超时：server 到点会自己 setPower(true) 然后退出，
     * App 发现进程没了又去重建，表现就是"到点亮一下又继续黑"。
     * 计时归 App，超时就直接结束守护，语义清晰。
     */
    private static int holdSeconds(Context ctx) {
        return 0;
    }

    /** hold 模式的常驻进程，进程活着 = 屏幕黑着 */
    /** 最近一次 dumpsys power 的原始输出，供诊断日志使用 */
    private static volatile String lastPowerDump = "";

    private static IRemoteProcess holdProc;
    private static volatile boolean panelOff = false;

    private PanelPower() {
    }

    public static boolean isPanelOff() {
        return panelOff;
    }

    public static boolean holdAlive() {
        try {
            return holdProc != null && holdProc.alive();
        } catch (Throwable t) {
            return false;
        }
    }

    private static IShizukuService service() {
        try {
            return IShizukuService.Stub.asInterface(Shizuku.getBinder());
        } catch (Throwable t) {
            return null;
        }
    }

    /* ==================== 部署 ==================== */

    /** 把 jar 推送到 /data/local/tmp，返回是否就绪 */
    public static synchronized boolean deploy(Context ctx) {
        if (!Shell.ready()) return false;

        // 先看远端是否已有且大小一致，避免每次重推
        File local = new File(ctx.getCacheDir(), ASSET);
        try {
            if (!local.exists() || local.length() == 0) {
                copyAsset(ctx, ASSET, local);
            }
        } catch (Throwable t) {
            Log.append(ctx, "ERR 释放 jar: " + t + "\n");
            return false;
        }

        long localLen = local.length();
        Shell.Result chk = Shell.exec("stat -c %s " + REMOTE_JAR);
        if (chk.ok() && String.valueOf(localLen).equals(chk.text())) {
            return true;
        }

        // 用 shell 的 cat 写入（uid=2000 对 /data/local/tmp 有写权限）
        Shell.Result w = Shell.exec("cat > " + REMOTE_JAR + " < " + local.getAbsolutePath());
        if (!w.ok()) {
            // 本地路径 shell 读不到，改用 Shizuku 直写
            if (!pushViaShizuku(ctx, local)) {
                Log.append(ctx, "ERR 推送 jar 失败: " + w.text() + "\n");
                return false;
            }
        }

        Shell.Result after = Shell.exec("stat -c %s " + REMOTE_JAR);
        boolean ok = after.ok() && String.valueOf(localLen).equals(after.text());
        Log.append(ctx, (ok ? "OK " : "ERR ") + "jar 部署 " + REMOTE_JAR
                + " size=" + after.text() + " expect=" + localLen + "\n");
        return ok;
    }

    private static void copyAsset(Context ctx, String name, File dst) throws Exception {
        InputStream in = ctx.getAssets().open(name);
        OutputStream out = new FileOutputStream(dst);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.close();
        in.close();
    }

    /**
     * shell 读不到 App 私有目录，所以用 Shizuku 的 shell 直接 cp：
     * 先写到 /data/local/tmp 的临时文件，通过 cat 管道逐块写。
     */
    private static boolean pushViaShizuku(Context ctx, File local) {
        try {
            byte[] data = new byte[(int) local.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(local);
            int off = 0;
            while (off < data.length) {
                int r = in.read(data, off, data.length - off);
                if (r < 0) break;
                off += r;
            }
            in.close();

            // base64 走管道，避免二进制被 shell 解析
            String b64 = android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP);
            // 分块，避免单条命令过长
            int chunk = 60000;
            Shell.exec("rm -f " + REMOTE_JAR + ".b64");
            for (int i = 0; i < b64.length(); i += chunk) {
                String part = b64.substring(i, Math.min(b64.length(), i + chunk));
                Shell.Result r = Shell.exec("echo -n " + part + " >> " + REMOTE_JAR + ".b64");
                if (!r.ok()) return false;
            }
            Shell.Result d = Shell.exec("base64 -d " + REMOTE_JAR + ".b64 > " + REMOTE_JAR
                    + " && rm -f " + REMOTE_JAR + ".b64");
            return d.ok();
        } catch (Throwable t) {
            Log.append(ctx, "ERR base64 推送: " + t + "\n");
            return false;
        }
    }

    /* ==================== 控制 ==================== */

    /** 关面板并常驻（hold）。进程活着一日，屏幕就黑着。 */
    public static synchronized Shell.Result hold(Context ctx) {
        if (!Shell.ready()) return err("Shizuku 未就绪");
        if (!deploy(ctx)) return err("server jar 部署失败");

        releaseHold();

        IShizukuService svc = service();
        if (svc == null) return err("Shizuku binder 不可用");

        String[] cmd = {
                "sh", "-c",
                "CLASSPATH=" + REMOTE_JAR
                        + " app_process / com.yg.screenkeeper.server.Main hold "
                        + holdSeconds(ctx)
        };
        try {
            IRemoteProcess p = svc.newProcess(cmd, null, null);
            if (p == null) return err("newProcess 返回空");
            holdProc = p;
            panelOff = true;

            // 握手输出改成"尽力读"：等 600ms，读到就记，读不到也不耽误。
            // 原来固定等 4 秒，日志里 hold: 后面经常是空的（server 的输出被缓冲了），
            // 白等 4 秒就是启动卡顿的主因之一。
            String line = readLine(p, 600);
            Log.append(ctx, "hold: " + (line == null || line.isEmpty() ? "(no handshake)" : line) + "\n");

            boolean alive = false;
            try {
                alive = p.alive();
            } catch (Throwable ignored) {
            }
            if (!alive) {
                releaseHold();
                return err("hold 进程启动后立即退出: " + line);
            }
            return ok("面板已断电（hold 进程 pid 存活）");
        } catch (Throwable t) {
            Log.append(ctx, "ERR hold: " + t + "\n");
            return err("hold 失败: " + t.getMessage());
        }
    }

    /**
     * 最快速度点亮面板（几十毫秒级）。
     *
     * 为什么不用 onOnce()：它要起 app_process 加载 dex，实测 1~2 秒。
     * 退出时用户按了电源键，最期待的是"立刻亮"，所以先用最轻的 shell 命令：
     *   input keyevent 224 (KEYCODE_WAKEUP)
     * 这条是 shell 直接调 InputManager，不用起 JVM。
     * onOnce() 仍然会在后台补一次，确保面板电源状态正确。
     */
    public static void wakeNow() {
        try {
            if (!Shell.ready()) return;
            Shell.exec("input keyevent 224", 3000);
        } catch (Throwable ignored) {
        }
    }

    /** 恢复亮屏并结束 hold 进程 */
    public static synchronized void releaseHold() {
        try {
            if (holdProc != null) {
                holdProc.destroy();
            }
        } catch (Throwable ignored) {
        }
        holdProc = null;
        panelOff = false;
    }

    /** 带自动升级的重启：先 destroy 旧 hold，再开新的；全部失败则立刻亮屏、不留黑屏 */
    public static synchronized Shell.Result restartHold(Context ctx) {
        releaseHold();
        Shell.Result r = hold(ctx);
        if (!r.ok()) {
            Log.append(ctx, "ERR hold 失败，保证亮屏\n");
            PanelPower.onOnce(ctx);
        }
        return r;
    }

    /**
     * 亮屏并停掉守护：无论在不在运行，先处理 hold 进程，再强制开面板。
     * 给「亮屏并停止」按钮用——哪怕 App 以为没在守护，也一定把面板打开。
     */
    public static synchronized Shell.Result forceWake(Context ctx) {
        releaseHold();
        try {
            Shell.exec("rm -f " + REMOTE_JAR + ".b64");
        } catch (Throwable ignored) {
        }
        Shell.Result r = err("Shizuku 未就绪");
        if (Shell.ready()) {
            if (deploy(ctx)) {
                r = runCmd(ctx, "on");
            }
        }
        // 最后兜底：shell KEYCODE_WAKEUP，至少能让屏幕重新亮
        try {
            Shell.exec("input keyevent 224");
        } catch (Throwable ignored) {
        }
        panelOff = false;
        return r;
    }

    /** 一次性关屏（不常驻，退出就恢复） */
    public static Shell.Result offOnce(Context ctx) {
        return runCmd(ctx, "off");
    }

    /** 一次性亮屏 */
    public static Shell.Result onOnce(Context ctx) {
        return runCmd(ctx, "on");
    }

    private static Shell.Result runCmd(Context ctx, String sub) {
        if (!Shell.ready()) return err("Shizuku 未就绪");
        if (!deploy(ctx)) return err("server jar 部署失败");
        Shell.Result r = Shell.exec("CLASSPATH=" + REMOTE_JAR
                + " app_process / com.yg.screenkeeper.server.Main " + sub, 15000);
        Log.append(ctx, sub + ": " + r + "\n");
        if (r.ok() && "off".equals(sub)) panelOff = true;
        if (r.ok() && "on".equals(sub)) panelOff = false;
        return r;
    }

    /**
     * 用户是否用实体按键（电源键）把系统从"已唤醒"变成了"睡眠"。
     *
     * 注意这里不能用 dumpsys display 的 mScreenState：
     * setDisplayPowerMode 只改 SurfaceFlinger 的显示电源，不会回流到
     * DisplayManagerService，所以 mScreenState 一直是 ON，用来判断会永远误判。
     *
     * 能用的信号是 PowerManagerService：
     *   - 面板被 setDisplayPowerMode 关掉时：系统仍 Awake，mWakefulness=Awake、mIsInteractive=true
     *   - 用户按电源键真正休眠时：mWakefulness=Asleep、mIsInteractive=false
     * 所以"Asleep / false"才代表用户主动想退出。
     */
    public static boolean userPoweredOff(Context ctx) {
        // 首选进程内直接问 PowerManager，不走 shell、不跨进程：
        // 面板被 setDisplayPowerMode 关掉时 isInteractive() 仍是 true；
        // 用户按电源键让系统休眠后变成 false。开销几乎为零，适合每秒轮询。
        try {
            android.os.PowerManager pm = (android.os.PowerManager)
                    ctx.getApplicationContext().getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                boolean interactive = pm.isInteractive();
                lastPowerDump = "isInteractive=" + interactive;
                return !interactive;
            }
        } catch (Throwable t) {
            lastPowerDump = "isInteractive err: " + t;
        }

        // 兜底：进程内拿不到再走 shell
        if (!Shell.ready()) return false;
        Shell.Result r = Shell.exec("dumpsys power | grep -E 'mWakefulness|mIsInteractive'");
        String t = r.out == null ? "" : r.out;
        lastPowerDump = t;
        if (t.isEmpty()) return false;

        if (t.contains("mWakefulness=Asleep")) return true;
        if (t.contains("mWakefulness=Dozing")) return true;
        if (t.contains("mIsInteractive=false") || t.contains("mIsInteractive: false")) return true;
        return false;
    }

    /** 最近一次读到的电源状态原文（诊断用） */
    public static String lastPowerDump() {
        return lastPowerDump;
    }

    /** 面板是不是真的黑着（用于状态展示，不参与退出判断） */
    public static boolean panelProbablyOff(Context ctx) {
        return isPanelOff() && holdAlive();
    }

    /* ==================== 工具 ==================== */

    private static String readLine(IRemoteProcess p, long timeoutMs) {
        try {
            android.os.ParcelFileDescriptor pfd = p.getInputStream();
            if (pfd == null) return null;
            java.io.InputStream in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd);
            final StringBuilder sb = new StringBuilder();
            final Object lock = new Object();
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        int c;
                        while ((c = in.read()) >= 0) {
                            synchronized (lock) {
                                sb.append((char) c);
                                if (c == '\n') break;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            t.setDaemon(true);
            t.start();
            t.join(timeoutMs);
            synchronized (lock) {
                return sb.toString().trim();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static Shell.Result ok(String msg) {
        Shell.Result r = new Shell.Result();
        r.code = 0;
        r.out = msg;
        return r;
    }

    private static Shell.Result err(String msg) {
        Shell.Result r = new Shell.Result();
        r.code = -1;
        r.err = msg;
        return r;
    }
}
