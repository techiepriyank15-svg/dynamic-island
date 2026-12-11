package com.example.island;

import android.app.Notification;
import android.app.PendingIntent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

public class IslandService extends NotificationListenerService {

    private static final long SHOW_MS = 4000;

    private WindowManager wm;
    private View island;
    private String lastMedia = "";
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Runnable autoHide = this::collapse;

    @Override
    public void onListenerConnected() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
    }

    @Override
    public void onListenerDisconnected() {
        h.post(this::removeNow);
    }

    private boolean isMedia(Notification n) {
        return Notification.CATEGORY_TRANSPORT.equals(n.category)
                || (n.extras != null && n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION));
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (n == null) return;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        if (!Settings.canDrawOverlays(this)) return;

        boolean media = isMedia(n);
        if (sbn.isOngoing() && !media) return;

        Bundle e = n.extras;
        CharSequence title = e.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = e.getCharSequence(Notification.EXTRA_TEXT);
        if (title == null && text == null) return;

        if (media) {
            String key = sbn.getPackageName() + "|" + title + "|" + text;
            if (key.equals(lastMedia)) return;
            lastMedia = key;
        }

        Drawable icon = null;
        if (media) {
            try {
                Icon li = n.getLargeIcon();
                if (li != null) icon = li.loadDrawable(this);
            } catch (Exception ignored) { }
        }
        if (icon == null) {
            try {
                icon = getPackageManager().getApplicationIcon(sbn.getPackageName());
            } catch (Exception ignored) { }
        }

        final Drawable ic = icon;
        final PendingIntent pi = n.contentIntent;
        h.post(() -> show(title, text, ic, pi));
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void show(CharSequence title, CharSequence text, Drawable icon, PendingIntent pi) {
        removeNow();
        if (wm == null) wm = (WindowManager) getSystemService(WINDOW_SERVICE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(14), dp(10), dp(20), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.BLACK);
        bg.setCornerRadius(dp(30));
        root.setBackground(bg);

        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (icon != null) iv.setImageDrawable(icon);
        root.addView(iv, new LinearLayout.LayoutParams(dp(36), dp(36)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), 0, 0, 0);

        TextView tt = new TextView(this);
        tt.setTextColor(Color.WHITE);
        tt.setTextSize(14);
        tt.setTypeface(Typeface.DEFAULT_BOLD);
        tt.setSingleLine(true);
        tt.setEllipsize(TextUtils.TruncateAt.END);
        tt.setText(title == null ? "" : title);
        col.addView(tt);

        TextView tx = new TextView(this);
        tx.setTextColor(Color.parseColor("#BBBBBB"));
        tx.setTextSize(12);
        tx.setMaxLines(2);
        tx.setEllipsize(TextUtils.TruncateAt.END);
        tx.setText(text == null ? "" : text);
        col.addView(tx);

        root.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        root.setOnClickListener(v -> {
            if (pi != null) {
                try { pi.send(); } catch (Exception ignored) { }
            }
            removeNow();
        });

        int w = getResources().getDisplayMetrics().widthPixels - dp(24);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                w,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = dp(8);

        try {
            wm.addView(root, lp);
        } catch (Exception e) {
            return;
        }
        island = root;

        root.setPivotY(0f);
        root.setScaleX(0.3f);
        root.setScaleY(0.5f);
        root.setAlpha(0f);
        root.animate().scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(380)
                .setInterpolator(new OvershootInterpolator(0.9f))
                .start();

        h.removeCallbacks(autoHide);
        h.postDelayed(autoHide, SHOW_MS);
    }

    private void collapse() {
        if (island == null) return;
        island.animate().scaleX(0.3f).scaleY(0.5f).alpha(0f)
                .setDuration(250)
                .withEndAction(this::removeNow)
                .start();
    }

    private void removeNow() {
        h.removeCallbacks(autoHide);
        if (island != null) {
            island.animate().cancel();
            try { wm.removeView(island); } catch (Exception ignored) { }
            island = null;
        }
    }
}
