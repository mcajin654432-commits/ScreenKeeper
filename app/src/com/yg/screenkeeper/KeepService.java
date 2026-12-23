package com.yg.screenkeeper;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

/**
 * 前台守护服务。
 *
 * 核心：通过 Shizuku 拉起 app_process 常驻进程，反射调用
 * SurfaceControl.setDisplayPowerMode(token, POWER_MODE_OFF) 关掉物理显示面板。
 *
 * 与「假黑屏」的区别：
 *   - 面板真的断电，不发光、不耗电、不烧屏
 *   - 系统不睡，目标应用保持 resumed，不会 onPause / 被冻结
 *   - 输入注入照常，脚本/连点器/自动化都能作用于目标
 *   - 输出画面照常合成，屏幕只是不显示出来
 */
public class KeepService extends Service {

    public static final String ACTION_START = "com.yg.screenkeeper.START";
    public static final String ACTION_STOP = "com.yg.screenkeeper.STOP";
    public static final String ACTION_STATUS = "com.yg.screenkeeper.STATUS";
    public static final String EXTRA_MODE = "mode";

    /** 刚关屏后的保护期：这段时间内不判断退出信号，避免瞬态误判 */
    private static final long EXIT_GUARD_MS = 1000;

    /** 拉起目标应用后等多久再关面板（等它真正进前台） */
    private static final long LAUNCH_SETTLE_MS = 1800;


    public static final String CHANNEL_ID = "keep";
    public static final int NOTIF_ID = 1001;

    private static volatile boolean running = false;
    private static volatile String lastStatus = "";

    private PowerManager.WakeLock wakeLock;
    private Handler handler;
    private Thread monitor;
    private Thread exitWatcher;
    private volatile boolean exitWatchRun = false;
    /** 诊断计数 */
    private int diagTick = 0;
    /** hold 是否已到用户设定时长（到点后不再重建，直接结束守护） */
    private volatile boolean holdTimedOut = false;
    /** 面板真正被关掉的时刻，退出检测的保护期从这里算 */
    private volatile long panelOffAt = 0;

    private volatile boolean monitorRun = false;
    private long startedAt = 0;
    private int relaunchCount = 0;

    public static boolean isRunning() {
        return running;
    }

    public static String statusText() {
        return lastStatus;
    }

    /**
     * 屏幕状态广播接收器。
     *
     * 这是最可靠的退出信号来源：用户按电源键 → 系统发 ACTION_SCREEN_OFF，
     * 我们直接收到，不依赖 Shizuku 执行 dumpsys（休眠后 dumpsys 可能被拒或超时）。
     */
    private final BroadcastReceiver screenRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String a = intent == null ? "" : intent.getAction();
            if (!Intent.ACTION_SCREEN_OFF.equals(a)) return;
            if (panelOffAt <= 0) return;
            if (!running) return;

            // ACTION_SCREEN_OFF 是受保护的系统广播，只有系统能发，收到即代表系统休眠。
            // 这里不再同步查 dumpsys，也不设保护期，避免刚关屏就按电源键被吞掉、
            // 同时避免主线程被 Shizuku 调用卡住。
            Log.append(KeepService.this, "收到 ACTION_SCREEN_OFF → 结束守护并撤销保活\n");
            Prefs.setKeepAliveRevoked(KeepService.this, true);
            handler.post(new Runnable() {
                @Override
                public void run() {
                    setStatus("已按电源键，结束守护并撤销保活");
                    stopAll(true);
                    stopSelf();
                }
            });
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        handler = new Handler(Looper.getMainLooper());
        createChannel();
        try {
            IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
            f.addAction(Intent.ACTION_SCREEN_ON);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(screenRx, f, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(screenRx, f);
            }
        } catch (Throwable t) {
            Log.append(this, "ERR 注册屏幕广播: " + t + "\n");
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? ACTION_START : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            stopAll();
            stopSelf();
            return START_NOT_STICKY;
        }

        startForegroundCompat(buildNotification("正在启动…"));
        // 用户主动重新开始守护 → 重新允许保活
        Prefs.setKeepAliveRevoked(this, false);
        running = true;
        startedAt = System.currentTimeMillis();
        relaunchCount = 0;
        holdTimedOut = false;
        panelOffAt = 0;

        acquireWakeLock();
        setStatus("准备启动…");
        updateNotification(buildNotification("准备启动…"));

        // 所有会调 Shizuku 的重活放后台线程：onStartCommand 跑在主线程，
        // 之前 applyKeepAlive / launch / hold 都在主线程，会卡住界面和按键响应。
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    DisplayController.backupTimeout(KeepService.this);
                    DisplayController.backupDisplaySettings(KeepService.this);
                    String keepLog = DisplayController.applyKeepAlive(KeepService.this);
                    if (!running) return;

                    final java.util.List<String> pkgs = Prefs.packages(KeepService.this);
                    final String target = pkgs.isEmpty() ? "" : pkgs.get(0);

                    // 先拉起目标应用，等它稳定，再关面板
                    if (Prefs.autoFront(KeepService.this) && !target.isEmpty()) {
                        String savedAct = Prefs.launchActivity(KeepService.this);
                        Log.append(KeepService.this, "先拉起目标应用: " + target
                                + (savedAct.isEmpty() ? "" : " / " + savedAct) + "\n");
                        Shell.Result lr = DisplayController.launch(target, savedAct);
                        logLaunch(lr);
                    }
                    if (!running) return;

                    setStatus("准备关面板…");
                    updateNotification(buildNotification("准备关面板…"));
                    Log.append(KeepService.this, "START targets=" + pkgs + "\n" + keepLog);

                    handler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (!running) return;
                            turnPanelOffAndStart();
                        }
                    }, LAUNCH_SETTLE_MS);
                } catch (Throwable t) {
                    Log.append(KeepService.this, "ERR 启动: " + t + "\n");
                }
            }
        }, "keep-prepare").start();

        return START_STICKY;
    }

    /**
     * 关面板并启动巡检。单独抽出来是因为它要在"目标应用已进前台"之后才执行。
     */
    private void turnPanelOffAndStart() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                if (!running) return;
                Shell.Result off = PanelPower.hold(KeepService.this);
                if (!off.ok()) {
                    Log.append(KeepService.this, "ERR 面板关闭失败: " + off.text() + "\n");
                    setStatus("面板关闭失败: " + off.text());
                    stopAll(false);
                    stopSelf();
                    return;
                }
                Log.append(KeepService.this, "OK 面板已断电\n");
                panelOffAt = System.currentTimeMillis();

                String target = Prefs.target(KeepService.this);
                setStatus("面板已断电 · 目标=" + (target.isEmpty() ? "未设置" : target));
                updateNotification(buildNotification(getStatusLine()));

                startMonitor();
                startExitWatcher();
            }
        }, "turn-off-panel").start();
    }

    /* ==================== 保活 ==================== */

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "screenkeeper:keep");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire();
        } catch (Throwable t) {
            Log.append(this, "ERR wakelock: " + t + "\n");
        }
    }

    private void releaseWakeLock() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        } catch (Throwable ignored) {
        }
        wakeLock = null;
    }

    /* ==================== 监控循环 ==================== */

    private void startMonitor() {
        if (monitor != null && monitor.isAlive()) return;
        monitorRun = true;
        monitor = new Thread(new Runnable() {
            @Override
            public void run() {
                while (monitorRun) {
                    try {
                        tick();
                    } catch (Throwable t) {
                        Log.append(KeepService.this, "ERR tick: " + t + "\n");
                    }
                    int sec = Math.max(5, Prefs.interval(KeepService.this));
                    for (int i = 0; i < sec * 10 && monitorRun; i++) {
                        try {
                            Thread.sleep(100);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                }
            }
        }, "keep-monitor");
        monitor.setDaemon(true);
        monitor.start();
    }

    /**
     * 独立的退出检测线程（1 秒一轮）。
     *
     * 为什么不能放在 tick 里：tick 默认 15 秒一轮，用户按电源键后锁屏界面会先成为前台，
     * 这 15 秒里 tick 会把目标应用重新拉回前台，表现就是"按了电源键又跳回要保护的应用"。
     * 单独用 1 秒轮询，能在锁屏出现的瞬间就判定退出并停掉一切。
     */
    /**
     * 检查息屏时长是否到期。到期则亮屏并结束守护。
     * @return true 表示已结束守护，tick 应立即返回
     */
    private boolean checkHoldTimeout() {
        int minutes = Prefs.holdMinutes(this);
        if (minutes <= 0) return false;   // 0 = 无限制
        if (panelOffAt <= 0) return false; // 面板还没关，不计时
        long limit = minutes * 60L * 1000L;
        if (System.currentTimeMillis() - panelOffAt < limit) return false;

        holdTimedOut = true;
        Log.append(this, "息屏时长到期(" + minutes + " 分钟) → 亮屏并结束守护\n");
        setStatus("已到设定时长，恢复亮屏");
        stopAll(false);
        stopSelf();
        return true;
    }

    private void startExitWatcher() {
        if (exitWatcher != null && exitWatcher.isAlive()) return;
        exitWatchRun = true;
        exitWatcher = new Thread(new Runnable() {
            @Override
            public void run() {
                while (exitWatchRun) {
                    try {
                        // 保护期：刚关屏的瞬态不判断
                        // 不依赖 isPanelOff()：restartHold 期间该标志会短暂为 false，
                        // 靠它判断会漏检。只要系统真的休眠了就是用户按了电源键。
                        // 保护期从"面板真正关掉"那一刻算，不是从服务启动算，
                        // 否则拉起应用+等待的那 1.8 秒会把保护期吃掉。
                        boolean guardPassed = panelOffAt > 0
                                && System.currentTimeMillis() - panelOffAt > EXIT_GUARD_MS;
                        boolean poweredOff = guardPassed
                                && PanelPower.userPoweredOff(KeepService.this);

                        // 诊断：每 10 轮记一次，能看到检测到底在跑没跑、读到了什么
                        diagTick++;
                        if (diagTick % 10 == 0) {
                            Log.append(KeepService.this,
                                    "[exit-watch] guard=" + guardPassed
                                            + " poweredOff=" + poweredOff
                                            + " dump=" + PanelPower.lastPowerDump().replace("\n", " ")
                                            + "\n");
                        }

                        if (poweredOff) {
                            Log.append(KeepService.this,
                                    "检测到电源键休眠 → 立即结束守护并撤销保活\n");
                            exitWatchRun = false;
                            Prefs.setKeepAliveRevoked(KeepService.this, true);
                            handler.post(new Runnable() {
                                @Override
                                public void run() {
                                    setStatus("已按电源键，结束守护并撤销保活");
                                    stopAll(true);
                                    stopSelf();
                                }
                            });
                            return;
                        }
                    } catch (Throwable t) {
                        Log.append(KeepService.this, "ERR exit-watch: " + t + "\n");
                    }
                    try {
                        Thread.sleep(1000);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "exit-watch");
        exitWatcher.setDaemon(true);
        exitWatcher.start();
    }

    private void tick() {
        // ---- 息屏时长到期：结束守护（不是重建！）----
        // 之前把超时交给 server，server 到点自己亮屏退出，App 发现进程没了又重启它，
        // 表现就是"到点亮一下又继续黑"。现在由 App 统一计时，到点直接停。
        if (checkHoldTimeout()) {
            return;
        }

        java.util.List<String> pkgs = Prefs.packages(this);
        String target = pkgs.isEmpty() ? "" : pkgs.get(0);
        String top = DisplayController.topPackage();
        // 前台落在列表里任意一个包名都算正常，不该抢回来
        boolean isTop = top != null && pkgs.contains(top);

        // ---- hold 进程保活 ----
        // 注意：这里只在"还应该继续黑屏"时才重建。
        // 超时到期走的是 stopAll()（见下面 checkHoldTimeout），不会走到这里，
        // 否则就会出现"到点亮一下、又被重建压黑"的反复。
        if (!PanelPower.holdAlive() && PanelPower.isPanelOff() && !holdTimedOut) {
            Log.append(this, "WARN hold 进程意外退出，重建\n");
            Shell.Result r = PanelPower.restartHold(this);
            if (!r.ok()) Log.append(this, "ERR 重建失败: " + r.text() + "\n");
        }

        // 自动回前台：锁屏/系统界面时不抢，避免用户按电源键后又被拉回去
        if (Prefs.autoFront(this) && !target.isEmpty() && !isTop
                && !DisplayController.isSystemUiForeground(top)
                && !PanelPower.userPoweredOff(this)) {
            if (relaunchCount < 8 || System.currentTimeMillis() - startedAt < 60000) {
                Shell.Result lr = DisplayController.launch(target, Prefs.launchActivity(this));
                logLaunch(lr);
                relaunchCount++;
                Log.append(this, "回前台 " + target + "（原 " + (top.isEmpty() ? "?" : top) + "）\n");
            }
        }

        long up = (System.currentTimeMillis() - startedAt) / 1000;
        setStatus((PanelPower.isPanelOff() ? "面板已断电" : "面板未关闭")
                + " · 已运行 " + fmt(up)
                + " · 目标=" + (pkgs.isEmpty() ? "未设置"
                        : (pkgs.size() == 1 ? pkgs.get(0) : pkgs.size() + " 个包名"))
                + " · 前台=" + (top.isEmpty() ? "?" : top)
                + (isTop ? " ✓" : "")
                + " · 按电源键亮屏可退出");
        updateNotification(buildNotification(getStatusLine()));
    }

    private void logLaunch(Shell.Result r) {
        String t = r == null ? "" : r.text();
        if (t.length() > 200) t = t.substring(0, 200);
        Log.append(this, "launch: " + (r != null && r.ok() ? "OK " : "ERR ") + t + "\n");
    }

    private static String fmt(long sec) {
        long h = sec / 3600, m = (sec % 3600) / 60, s = sec % 60;
        if (h > 0) return h + "h" + m + "m";
        if (m > 0) return m + "m" + s + "s";
        return s + "s";
    }

    /* ==================== 通知 ==================== */

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "息屏守护", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String text) {
        Intent open = new Intent(this, MainActivity.class);
        int piFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlags);

        Intent stop = new Intent(this, KeepService.class).setAction(ACTION_STOP);
        PendingIntent piStop = PendingIntent.getService(this, 1, stop, piFlags);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        b.setContentTitle("息屏守护")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .addAction(new Notification.Action.Builder(
                        android.R.drawable.ic_menu_close_clear_cancel, "停止", piStop).build());
        return b.build();
    }

    private void updateNotification(Notification n) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(NOTIF_ID, n);
        } catch (Throwable ignored) {
        }
    }

    private void startForegroundCompat(Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void setStatus(String s) {
        lastStatus = s;
        Intent i = new Intent(ACTION_STATUS);
        i.setPackage(getPackageName());
        i.putExtra("status", s);
        sendBroadcast(i);
    }

    private String getStatusLine() {
        return lastStatus.isEmpty() ? "运行中" : lastStatus;
    }

    /* ==================== 收尾 ==================== */

    private void stopAll() {
        stopAll(false);
    }

    /**
     * @param revokeKeepAlive true = 连同保活措施一起撤销（用户按电源键退出时用）
     */
    private void stopAll(boolean revokeKeepAlive) {
        monitorRun = false;
        exitWatchRun = false;
        if (monitor != null) monitor.interrupt();
        monitor = null;
        if (exitWatcher != null) exitWatcher.interrupt();
        exitWatcher = null;

        running = false;
        setStatus(revokeKeepAlive ? "已停止，保活已撤销" : "已停止");
        Log.append(this, "STOP revokeKeepAlive=" + revokeKeepAlive + "\n");

        // 全部收尾动作放后台线程：释放 hold → 立刻亮屏 → 再跑 on 确认 / 还原设置 / 撤销保活。
        // 之前 releaseHold + wakeNow 在主线程跑，Shizuku 调用会卡住界面和按键响应。
        final boolean revoke = revokeKeepAlive;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    PanelPower.releaseHold();
                } catch (Throwable t) {
                    Log.append(KeepService.this, "ERR releaseHold: " + t + "\n");
                }
                try {
                    PanelPower.wakeNow();
                } catch (Throwable t) {
                    Log.append(KeepService.this, "ERR wakeNow: " + t + "\n");
                }
                try {
                    PanelPower.onOnce(KeepService.this);
                } catch (Throwable t) {
                    Log.append(KeepService.this, "ERR onOnce: " + t + "\n");
                }
                try {
                    DisplayController.revertSystem(KeepService.this);
                } catch (Throwable ignored) {
                }
                if (revoke) {
                    try {
                        String r = DisplayController.revertKeepAlive(KeepService.this);
                        Log.append(KeepService.this, "撤销保活:\n" + r);
                    } catch (Throwable ignored) {
                    }
                }
                releaseWakeLock();
            }
        }, "stop-cleanup").start();

        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.cancel(NOTIF_ID);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        try {
            unregisterReceiver(screenRx);
        } catch (Throwable ignored) {
        }
        stopAll();
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // 用户把 App 从最近任务划掉 = 明确的"我要退出"信号。
        // 绝不能在这里重启服务继续黑屏——那会让用户彻底退不掉。
        // 正确做法：立刻恢复亮屏并停止守护。
        Log.append(this, "从最近任务划掉 → 恢复亮屏并停止\n");
        setStatus("已从最近任务移除，恢复亮屏");
        stopAll();
        stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    public static void start(Context c, int mode) {
        Intent i = new Intent(c, KeepService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            c.startForegroundService(i);
        } else {
            c.startService(i);
        }
    }

    public static void stop(Context c) {
        c.startService(new Intent(c, KeepService.class).setAction(ACTION_STOP));
    }
}
