package com.yg.screenkeeper;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 日志导出到 /sdcard/Download/。
 *
 * 三条路径按可靠性依次尝试：
 *   1) MediaStore（Android 10+）—— 系统代写，不需要存储权限，最稳
 *   2) Shizuku 的 shell(uid=2000) 直接写 Download —— 部分设备 shell 有写权限
 *   3) App 自己的外部私有目录 —— 兜底，保证一定能拿到一份
 */
public final class LogExport {

    /** 结果：成功时 path 是用户能看到的位置 */
    public static final class Result {
        public boolean ok;
        public String path = "";
        public String message = "";
    }

    private LogExport() {
    }

    private static String fileName(String prefix) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US);
        return prefix + f.format(new Date()) + ".txt";
    }

    public static Result export(Context ctx) {
        return exportText(ctx, "ScreenKeeper-log-", buildContent(ctx));
    }

    /** 以指定文件名前缀导出一段文本到 Download/（复用同一套三条路径） */
    public static Result exportText(Context ctx, String prefix, String content) {
        Result r = new Result();
        if (content == null || content.isEmpty()) {
            content = "(空)\n";
        }

        // ---- 1) MediaStore 优先 ----
        // 实测 /sdcard/Download 是 drwxrws--- media_rw，shell(uid=2000) 不在该组，写不进去。
        // MediaStore 由系统代写，Android 10+ 不需要任何存储权限，最稳。
        String ms = writeViaMediaStore(ctx, prefix, content);
        if (ms != null) {
            r.ok = true;
            r.path = ms;
            r.message = "已导出到 Download/" + new File(ms).getName();
            Log.append(ctx, "日志已导出(MediaStore) -> " + ms + "\n");
            return r;
        }

        // ---- 2) Shizuku shell 直接写（部分设备 shell 有写权限）----
        if (Shell.ready()) {
            String name = fileName(prefix);
            String remote = "/sdcard/Download/" + name;
            if (writeViaShell(ctx, content, remote)) {
                r.ok = true;
                r.path = remote;
                r.message = "已导出到 Download/" + name;
                Log.append(ctx, "日志已导出(Shizuku) -> " + remote + "\n");
                return r;
            }
        }

        // ---- 3) App 外部私有目录 ----
        String ext = writeToExternalPrivate(ctx, prefix, content);
        if (ext != null) {
            r.ok = true;
            r.path = ext;
            r.message = "已导出到 " + ext;
            Log.append(ctx, "日志已导出(私有目录) -> " + ext + "\n");
            return r;
        }

        r.message = "导出失败：三条路径都不可用";
        Log.append(ctx, "ERR 日志导出失败\n");
        return r;
    }

    /* ==================== 内容拼装 ==================== */

    private static String buildContent(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("ScreenKeeper 日志导出\n");
        sb.append("时间: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
        sb.append("应用: ").append(ctx.getPackageName()).append('\n');
        try {
            sb.append("版本: ").append(ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).versionName).append('\n');
        } catch (Throwable ignored) {
        }
        sb.append("机型: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append("系统: Android ").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("Shizuku: ").append(Shell.stateText()).append('\n');
        sb.append("守护状态: ").append(KeepService.isRunning() ? "运行中" : "未运行").append('\n');
        sb.append("面板断电: ").append(PanelPower.isPanelOff() ? "是" : "否").append('\n');
        sb.append("目标应用: ").append(Prefs.target(ctx)).append('\n');
        sb.append("目标 Activity: ").append(Prefs.launchActivity(ctx)).append('\n');
        sb.append("息屏时长: ").append(Prefs.holdMinutes(ctx) == 0
                ? "无限制" : Prefs.holdMinutes(ctx) + " 分钟").append('\n');
        sb.append("保活状态: ").append(Prefs.keepAliveRevoked(ctx) ? "已撤销" : "生效中").append('\n');
        sb.append("---------- 运行日志 ----------\n");
        sb.append(Log.read(ctx));
        return sb.toString();
    }

    /* ==================== 1) Shizuku shell ==================== */

    private static boolean writeViaShell(Context ctx, String content, String remotePath) {
        try {
            // 日志可能有中文/换行，base64 过去最稳，避免 shell 转义问题
            byte[] data = content.getBytes("UTF-8");
            String b64 = android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP);

            String tmp = remotePath + ".b64";
            Shell.exec("rm -f " + tmp);
            int chunk = 60000;
            for (int i = 0; i < b64.length(); i += chunk) {
                String part = b64.substring(i, Math.min(b64.length(), i + chunk));
                Shell.Result w = Shell.exec("echo -n " + part + " >> " + tmp);
                if (!w.ok()) return false;
            }
            Shell.Result d = Shell.exec("base64 -d " + tmp + " > " + remotePath + " && rm -f " + tmp);
            if (!d.ok()) return false;

            // 回读校验大小
            Shell.Result chk = Shell.exec("stat -c %s " + remotePath);
            try {
                return Long.parseLong(chk.text()) == data.length;
            } catch (Throwable t) {
                return false;
            }
        } catch (Throwable t) {
            Log.append(ctx, "ERR shell 导出: " + t + "\n");
            return false;
        }
    }

    /* ==================== 2) MediaStore ==================== */

    private static String writeViaMediaStore(Context ctx, String prefix, String content) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null;
        OutputStream os = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues cv = new ContentValues();
            String name = fileName(prefix);
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);

            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) return null;

            os = cr.openOutputStream(uri);
            if (os == null) return null;
            os.write(content.getBytes("UTF-8"));
            os.flush();
            os.close();
            os = null;
            return "/sdcard/Download/" + name;
        } catch (Throwable t) {
            Log.append(ctx, "ERR MediaStore 导出: " + t + "\n");
            return null;
        } finally {
            try {
                if (os != null) os.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /* ==================== 3) 外部私有目录 ==================== */

    private static String writeToExternalPrivate(Context ctx, String prefix, String content) {
        try {
            File dir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) dir = ctx.getFilesDir();
            if (!dir.exists() && !dir.mkdirs()) return null;
            File f = new File(dir, fileName(prefix));
            FileOutputStream fo = new FileOutputStream(f);
            fo.write(content.getBytes("UTF-8"));
            fo.close();
            return f.getAbsolutePath();
        } catch (Throwable t) {
            Log.append(ctx, "ERR 私有目录导出: " + t + "\n");
            return null;
        }
    }
}
