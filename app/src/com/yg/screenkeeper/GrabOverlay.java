package com.yg.screenkeeper;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * 抓取当前页面 Activity 的悬浮按钮。
 *
 * 为什么需要它：用户要抓的是「目标应用某个页面」的 Activity，
 * 但按钮在主界面里，点下去就切走了，抓不到那个页面。
 * 所以这里挂一个悬浮窗按钮在屏幕上，用户切到目标页面后点它，
 * 再读无障碍事件里的当前包名/Activity，抓完自动移除。
 *
 * 悬浮窗权限在这里的用途就是显示这个按钮，本身不读 Activity。
 */
public final class GrabOverlay {

    private static View overlay;
    private static WindowManager wm;

    private GrabOverlay() {
    }

    public static void show(final Context ctx, final Runnable onGrabbed) {
        try {
            if (overlay != null) {
                remove();
            }
            wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) return;

            TextView btn = new TextView(ctx);
            btn.setText("抓取当前页面");
            btn.setTextSize(12);
            btn.setTextColor(Color.WHITE);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#FF4CC2FF"));
            bg.setCornerRadius(dp(ctx, 20));
            btn.setBackground(bg);

            int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.END;
            lp.x = dp(ctx, 16);
            lp.y = dp(ctx, 120);

            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    remove();
                    if (onGrabbed != null) {
                        // 延迟一点：等无障碍的窗口事件刷新到目标应用
                        new Handler(Looper.getMainLooper())
                                .postDelayed(onGrabbed, 400);
                    }
                }
            });

            wm.addView(btn, lp);
            overlay = btn;
        } catch (Throwable t) {
            Log.append(ctx, "ERR 悬浮窗抓取: " + t + "\n");
        }
    }

    public static void remove() {
        try {
            if (wm != null && overlay != null) {
                wm.removeView(overlay);
            }
        } catch (Throwable ignored) {
        }
        overlay = null;
    }

    private static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }
}
