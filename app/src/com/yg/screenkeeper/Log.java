package com.yg.screenkeeper;

import android.content.Context;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 极简运行日志，写到 files/run.log，界面可读。 */
public final class Log {

    private static final int MAX = 400_000;
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private Log() {
    }

    public static File file(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), "run.log");
    }

    public static synchronized void append(Context c, String line) {
        try {
            File f = file(c);
            if (f.length() > MAX) {
                // 简单截断，保留后一半
                String all = read(c);
                String half = all.length() > MAX / 2 ? all.substring(all.length() - MAX / 2) : all;
                FileWriter fw = new FileWriter(f, false);
                fw.write(half);
                fw.close();
            }
            FileWriter fw = new FileWriter(f, true);
            fw.write(FMT.format(new Date()) + "  " + line);
            fw.close();
        } catch (Throwable ignored) {
        }
    }

    public static synchronized String read(Context c) {
        try {
            File f = file(c);
            if (!f.exists()) return "";
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(f.length(), MAX)];
            int n = in.read(buf);
            in.close();
            return n > 0 ? new String(buf, 0, n) : "";
        } catch (Throwable t) {
            return "";
        }
    }

    public static synchronized void clear(Context c) {
        try {
            File f = file(c);
            if (f.exists()) f.delete();
        } catch (Throwable ignored) {
        }
    }
}
