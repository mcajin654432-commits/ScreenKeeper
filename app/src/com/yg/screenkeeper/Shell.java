package com.yg.screenkeeper;

import android.content.pm.PackageManager;
import android.os.ParcelFileDescriptor;

import java.io.InputStream;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;

/**
 * 通过 Shizuku 拿到 ADB shell（uid=2000）执行命令。
 * 不依赖 root，只要 Shizuku 在跑并给了本应用授权。
 */
public final class Shell {

    public static final class Result {
        public int code = -1;
        public String out = "";
        public String err = "";
        public boolean timeout = false;

        public boolean ok() {
            return code == 0;
        }

        public String text() {
            String o = out == null ? "" : out.trim();
            if (!o.isEmpty()) return o;
            return err == null ? "" : err.trim();
        }

        @Override
        public String toString() {
            return "[" + (timeout ? "timeout" : code) + "] " + text();
        }
    }

    private Shell() {
    }

    public static boolean binderAlive() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean granted() {
        try {
            return binderAlive() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean ready() {
        return granted();
    }

    /** 给界面用的一句话状态 */
    public static String stateText() {
        try {
            if (!binderAlive()) return "Shizuku 未运行（先在 Shizuku 里启动服务）";
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) return "Shizuku 已连接，未授权";
            return "Shizuku 已就绪 · shell uid=" + Shizuku.getUid() + " · v" + Shizuku.getVersion();
        } catch (Throwable t) {
            return "Shizuku 状态未知: " + t;
        }
    }

    private static IShizukuService service() {
        try {
            return IShizukuService.Stub.asInterface(Shizuku.getBinder());
        } catch (Throwable t) {
            return null;
        }
    }

    public static Result exec(String command) {
        return exec(command, 12000);
    }

    public static Result exec(String command, long timeoutMs) {
        Result r = new Result();
        IShizukuService svc = service();
        if (svc == null) {
            r.err = "Shizuku binder 不可用";
            return r;
        }

        IRemoteProcess proc;
        try {
            proc = svc.newProcess(new String[]{"sh", "-c", command}, null, null);
        } catch (Throwable t) {
            r.err = "newProcess 失败: " + t.getMessage();
            return r;
        }
        if (proc == null) {
            r.err = "newProcess 返回空";
            return r;
        }

        final StringBuilder outBuf = new StringBuilder();
        final StringBuilder errBuf = new StringBuilder();
        Thread tOut = null;
        Thread tErr = null;
        try {
            ParcelFileDescriptor pOut = proc.getInputStream();
            ParcelFileDescriptor pErr = proc.getErrorStream();
            if (pOut != null) tOut = drain(pOut, outBuf);
            if (pErr != null) tErr = drain(pErr, errBuf);

            final IRemoteProcess p = proc;
            final int[] codeHolder = {-1};
            Thread waiter = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        codeHolder[0] = p.waitFor();
                    } catch (Throwable ignored) {
                    }
                }
            }, "shell-wait");
            waiter.setDaemon(true);
            waiter.start();
            waiter.join(timeoutMs);
            if (waiter.isAlive()) {
                r.timeout = true;
                try {
                    proc.destroy();
                } catch (Throwable ignored) {
                }
                r.code = -1;
            } else {
                r.code = codeHolder[0];
            }
        } catch (Throwable t) {
            r.err = String.valueOf(t.getMessage());
        } finally {
            try {
                if (tOut != null) tOut.join(1500);
            } catch (Throwable ignored) {
            }
            try {
                if (tErr != null) tErr.join(1500);
            } catch (Throwable ignored) {
            }
            try {
                proc.destroy();
            } catch (Throwable ignored) {
            }
        }

        r.out = outBuf.toString();
        r.err = errBuf.toString();
        if (r.code != 0 && r.err.isEmpty() && !r.timeout) {
            r.err = r.out;
        }
        return r;
    }

    private static Thread drain(final ParcelFileDescriptor pfd, final StringBuilder sink) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                InputStream in = null;
                try {
                    in = new ParcelFileDescriptor.AutoCloseInputStream(pfd);
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (sink.length() < 256 * 1024) {
                            sink.append(new String(buf, 0, n));
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    try {
                        if (in != null) in.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "shell-drain");
        t.setDaemon(true);
        t.start();
        return t;
    }
}
