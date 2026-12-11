package com.example.island;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class IslandService extends NotificationListenerService {

    private static final int NONE = 0, NOTIF = 1, MUSIC = 2;
    private static final long NOTIF_MS = 4000;
    private static final long EXPAND_MS = 5000;
    private static final long PAUSE_KEEP_MS = 8000;

    private final Handler h = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private MediaSessionManager msm;

    private View island;
    private int mode = NONE;
    private boolean expanded = false;

    private MediaController mc;
    private boolean musicActive = false;
    private String lastExpandedKey = "";
    private final ArrayList<Watch> watches = new ArrayList<>();

    private GradientDrawable bgDrawable;
    private LinearLayout compactRow, expandedBox;
    private ImageView artSmall, artBig;
    private TextView tvTitle, tvArtist, tvPos, tvTotal;
    private ProgressBar progress;
    private Ctl btnPrev, btnPlay, btnNext;

    private final Runnable notifHide = this::collapseNotif;
    private final Runnable collapseR = () -> setExpanded(false);
    private final Runnable pauseHide = () -> {
        musicActive = false;
        if (mode == MUSIC) removeNow();
    };
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            updateProgress();
            if (mode == MUSIC && expanded && isPlaying()) h.postDelayed(this, 1000);
        }
    };

    private final MediaSessionManager.OnActiveSessionsChangedListener sessL = this::onSessions;

    // ---------- lifecycle ----------

    @Override
    public void onListenerConnected() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        msm = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
        try {
            ComponentName cn = new ComponentName(this, IslandService.class);
            msm.addOnActiveSessionsChangedListener(sessL, cn, h);
            onSessions(msm.getActiveSessions(cn));
        } catch (Exception ignored) { }
    }

    @Override
    public void onListenerDisconnected() {
        try { if (msm != null) msm.removeOnActiveSessionsChangedListener(sessL); } catch (Exception ignored) { }
        for (Watch w : watches) {
            try { w.c.unregisterCallback(w); } catch (Exception ignored) { }
        }
        watches.clear();
        h.post(this::removeNow);
    }

    // ---------- notifications ----------

    private boolean isMedia(Notification n) {
        return Notification.CATEGORY_TRANSPORT.equals(n.category)
                || (n.extras != null && n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION));
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        if (n == null) return;
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        if (sbn.isOngoing() || isMedia(n)) return;
        if (!Settings.canDrawOverlays(this)) return;

        Bundle e = n.extras;
        CharSequence title = e.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = e.getCharSequence(Notification.EXTRA_TEXT);
        if (title == null && text == null) return;

        Drawable icon = null;
        try {
            icon = getPackageManager().getApplicationIcon(sbn.getPackageName());
        } catch (Exception ignored) { }

        final Drawable ic = icon;
        final PendingIntent pi = n.contentIntent;
        h.post(() -> showNotif(title, text, ic, pi));
    }

    private void showNotif(CharSequence title, CharSequence text, Drawable icon, PendingIntent pi) {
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
            restoreMusic();
        });

        int w = getResources().getDisplayMetrics().widthPixels - dp(24);
        root.setAlpha(0f);
        if (!addWindow(root, w)) return;
        island = root;
        mode = NOTIF;
        popIn(root);

        h.postDelayed(notifHide, NOTIF_MS);
    }

    private void collapseNotif() {
        if (mode != NOTIF || island == null) return;
        final View v = island;
        v.animate().scaleX(0.3f).scaleY(0.5f).alpha(0f)
                .setDuration(250)
                .withEndAction(() -> {
                    if (island == v) {
                        removeNow();
                        restoreMusic();
                    }
                })
                .start();
    }

    // ---------- media sessions ----------

    private class Watch extends MediaController.Callback {
        final MediaController c;
        Watch(MediaController c) { this.c = c; }
        @Override public void onPlaybackStateChanged(PlaybackState s) { onState(c); }
        @Override public void onMetadataChanged(MediaMetadata m) { onMeta(c); }
        @Override public void onSessionDestroyed() { onGone(c); }
    }

    private boolean same(MediaController a, MediaController b) {
        return a != null && b != null && a.getSessionToken().equals(b.getSessionToken());
    }

    private void onSessions(List<MediaController> list) {
        for (Watch w : watches) {
            try { w.c.unregisterCallback(w); } catch (Exception ignored) { }
        }
        watches.clear();
        if (list == null) list = new ArrayList<>();

        MediaController playing = null;
        boolean stillThere = false;
        for (MediaController c : list) {
            Watch w = new Watch(c);
            c.registerCallback(w, h);
            watches.add(w);
            PlaybackState s = c.getPlaybackState();
            if (s != null && s.getState() == PlaybackState.STATE_PLAYING && playing == null) playing = c;
            if (same(c, mc)) stillThere = true;
        }

        if (playing != null) {
            onState(playing);
        } else if (!stillThere && mc != null) {
            mc = null;
            musicActive = false;
            if (mode == MUSIC) removeNow();
        }
    }

    private void onState(MediaController c) {
        PlaybackState s = c.getPlaybackState();
        int st = s == null ? PlaybackState.STATE_NONE : s.getState();

        if (st == PlaybackState.STATE_PLAYING) {
            mc = c;
            musicActive = true;
            h.removeCallbacks(pauseHide);
            ensureMusic();
            updateMusicUi();
            if (mode == MUSIC && expanded) {
                h.removeCallbacks(tick);
                h.post(tick);
            }
            return;
        }

        if (!same(c, mc)) return;

        if (st == PlaybackState.STATE_PAUSED) {
            h.removeCallbacks(pauseHide);
            h.postDelayed(pauseHide, PAUSE_KEEP_MS);
            updateMusicUi();
        } else if (st == PlaybackState.STATE_STOPPED || st == PlaybackState.STATE_NONE
                || st == PlaybackState.STATE_ERROR) {
            musicActive = false;
            h.removeCallbacks(pauseHide);
            if (mode == MUSIC) removeNow();
        } else {
            updateMusicUi();
        }
    }

    private void onMeta(MediaController c) {
        if (!same(c, mc)) return;
        String key = currentKey();
        if (mode == MUSIC) {
            updateMusicUi();
            if (!key.isEmpty() && !key.equals(lastExpandedKey)) {
                lastExpandedKey = key;
                expandTemp();
            }
        } else if (musicActive) {
            ensureMusic();
        }
    }

    private void onGone(MediaController c) {
        if (same(c, mc)) {
            mc = null;
            musicActive = false;
            if (mode == MUSIC) removeNow();
        }
    }

    private boolean isPlaying() {
        if (mc == null) return false;
        PlaybackState s = mc.getPlaybackState();
        return s != null && s.getState() == PlaybackState.STATE_PLAYING;
    }

    private String currentKey() {
        if (mc == null) return "";
        MediaMetadata m = mc.getMetadata();
        if (m == null) return "";
        String t = m.getString(MediaMetadata.METADATA_KEY_TITLE);
        String a = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (t == null) return "";
        return t + "|" + (a == null ? "" : a);
    }

    private void restoreMusic() {
        if (musicActive) ensureMusic();
    }

    // ---------- music island ----------

    private void ensureMusic() {
        if (mode == NOTIF) return;
        if (!Settings.canDrawOverlays(this)) return;
        if (mc == null) return;
        if (wm == null) wm = (WindowManager) getSystemService(WINDOW_SERVICE);

        if (mode == MUSIC && island != null) {
            updateMusicUi();
            return;
        }

        View root = buildMusicView();
        root.setAlpha(0f);
        if (!addWindow(root, LinearLayout.LayoutParams.WRAP_CONTENT)) return;
        island = root;
        mode = MUSIC;
        expanded = false;
        popIn(root);
        updateMusicUi();

        String key = currentKey();
        if (!key.isEmpty() && !key.equals(lastExpandedKey)) {
            lastExpandedKey = key;
            expandTemp();
        }
    }

    private View buildMusicView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(5), dp(10), dp(5));
        bgDrawable = new GradientDrawable();
        bgDrawable.setColor(Color.BLACK);
        bgDrawable.setCornerRadius(dp(20));
        root.setBackground(bgDrawable);

        compactRow = new LinearLayout(this);
        compactRow.setOrientation(LinearLayout.HORIZONTAL);
        compactRow.setGravity(Gravity.CENTER_VERTICAL);
        artSmall = roundImage(dp(8));
        compactRow.addView(artSmall, new LinearLayout.LayoutParams(dp(26), dp(26)));
        compactRow.addView(new View(this), new LinearLayout.LayoutParams(dp(56), 1));
        compactRow.addView(new Bars(this), new LinearLayout.LayoutParams(dp(18), dp(16)));
        root.addView(compactRow);

        expandedBox = new LinearLayout(this);
        expandedBox.setOrientation(LinearLayout.VERTICAL);
        expandedBox.setVisibility(View.GONE);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        artBig = roundImage(dp(12));
        head.addView(artBig, new LinearLayout.LayoutParams(dp(56), dp(56)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), 0, dp(8), 0);
        tvTitle = new TextView(this);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(16);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(tvTitle);
        tvArtist = new TextView(this);
        tvArtist.setTextColor(Color.parseColor("#AAAAAA"));
        tvArtist.setTextSize(13);
        tvArtist.setSingleLine(true);
        tvArtist.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(tvArtist);
        head.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(new Bars(this), new LinearLayout.LayoutParams(dp(22), dp(18)));
        expandedBox.addView(head);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(ColorStateList.valueOf(Color.WHITE));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#55FFFFFF")));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(4));
        plp.topMargin = dp(14);
        expandedBox.addView(progress, plp);

        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        tvPos = new TextView(this);
        tvPos.setTextColor(Color.parseColor("#AAAAAA"));
        tvPos.setTextSize(11);
        tvTotal = new TextView(this);
        tvTotal.setTextColor(Color.parseColor("#AAAAAA"));
        tvTotal.setTextSize(11);
        tvTotal.setGravity(Gravity.END);
        times.addView(tvPos, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        times.addView(tvTotal, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        expandedBox.addView(times);

        LinearLayout ctl = new LinearLayout(this);
        ctl.setOrientation(LinearLayout.HORIZONTAL);
        ctl.setGravity(Gravity.CENTER);
        btnPrev = new Ctl(this, 0);
        btnPlay = new Ctl(this, 2);
        btnNext = new Ctl(this, 3);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(64), dp(46));
        ctl.addView(btnPrev, clp);
        ctl.addView(btnPlay, clp);
        ctl.addView(btnNext, clp);
        LinearLayout.LayoutParams ctlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ctlp.topMargin = dp(6);
        expandedBox.addView(ctl, ctlp);
        root.addView(expandedBox);

        btnPrev.setOnClickListener(v -> {
            if (mc != null) mc.getTransportControls().skipToPrevious();
            bump();
        });
        btnNext.setOnClickListener(v -> {
            if (mc != null) mc.getTransportControls().skipToNext();
            bump();
        });
        btnPlay.setOnClickListener(v -> {
            if (mc != null) {
                if (isPlaying()) mc.getTransportControls().pause();
                else mc.getTransportControls().play();
            }
            bump();
        });

        root.setOnClickListener(v -> {
            if (expanded) setExpanded(false);
            else expandTemp();
        });
        return root;
    }

    private void bump() {
        h.removeCallbacks(collapseR);
        h.postDelayed(collapseR, EXPAND_MS + 2000);
    }

    private void expandTemp() {
        setExpanded(true);
        h.removeCallbacks(collapseR);
        h.postDelayed(collapseR, EXPAND_MS);
    }

    private void setExpanded(boolean e) {
        if (mode != MUSIC || island == null || compactRow == null) return;
        expanded = e;
        compactRow.setVisibility(e ? View.GONE : View.VISIBLE);
        expandedBox.setVisibility(e ? View.VISIBLE : View.GONE);
        if (e) {
            island.setPadding(dp(18), dp(16), dp(18), dp(10));
            ((LinearLayout) island).setMinimumWidth(
                    getResources().getDisplayMetrics().widthPixels - dp(24));
            bgDrawable.setCornerRadius(dp(34));
            h.removeCallbacks(tick);
            h.post(tick);
        } else {
            island.setPadding(dp(10), dp(5), dp(10), dp(5));
            ((LinearLayout) island).setMinimumWidth(0);
            bgDrawable.setCornerRadius(dp(20));
            h.removeCallbacks(tick);
            h.removeCallbacks(collapseR);
        }
        island.requestLayout();
        popIn(island);
    }

    private void updateMusicUi() {
        if (mode != MUSIC || island == null || mc == null || tvTitle == null) return;
        MediaMetadata m = mc.getMetadata();
        String title = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_TITLE);
        String artist = m == null ? null : m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (artist == null && m != null) artist = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        tvTitle.setText(title == null ? "Playing" : title);
        tvArtist.setText(artist == null ? "" : artist);

        Bitmap bmp = null;
        if (m != null) {
            bmp = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
            if (bmp == null) bmp = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
            if (bmp == null) bmp = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        }
        if (bmp != null) {
            artSmall.setImageBitmap(bmp);
            artBig.setImageBitmap(bmp);
        } else {
            try {
                Drawable d = getPackageManager().getApplicationIcon(mc.getPackageName());
                artSmall.setImageDrawable(d);
                artBig.setImageDrawable(d);
            } catch (Exception ignored) { }
        }
        btnPlay.setKind(isPlaying() ? 2 : 1);
        updateProgress();
    }

    private void updateProgress() {
        if (progress == null || mc == null) return;
        PlaybackState s = mc.getPlaybackState();
        MediaMetadata m = mc.getMetadata();
        long dur = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long pos = 0;
        if (s != null) {
            pos = Math.max(0, s.getPosition());
            if (s.getState() == PlaybackState.STATE_PLAYING) {
                long dt = SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime();
                pos += (long) (dt * s.getPlaybackSpeed());
            }
        }
        if (dur > 0) {
            pos = Math.max(0, Math.min(pos, dur));
            progress.setProgress((int) (pos * 1000 / dur));
            tvTotal.setText(fmt(dur));
        } else {
            progress.setProgress(0);
            tvTotal.setText("--:--");
        }
        tvPos.setText(fmt(pos));
    }

    private String fmt(long ms) {
        long s = ms / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    // ---------- window helpers ----------

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private boolean addWindow(View v, int width) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                width,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = dp(8);
        try {
            wm.addView(v, lp);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void popIn(final View v) {
        v.post(() -> {
            v.setPivotX(v.getWidth() / 2f);
            v.setPivotY(0f);
            v.setScaleX(0.3f);
            v.setScaleY(0.5f);
            v.setAlpha(0f);
            v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(380)
                    .setInterpolator(new OvershootInterpolator(0.9f))
                    .start();
        });
    }

    private void removeNow() {
        h.removeCallbacks(notifHide);
        h.removeCallbacks(collapseR);
        h.removeCallbacks(tick);
        if (island != null) {
            island.animate().cancel();
            try { wm.removeView(island); } catch (Exception ignored) { }
            island = null;
        }
        mode = NONE;
        expanded = false;
        compactRow = null;
        expandedBox = null;
        progress = null;
        tvTitle = null;
    }

    private ImageView roundImage(final int radius) {
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setClipToOutline(true);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        return iv;
    }

    // ---------- small drawn views ----------

    static class Bars extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Bars(Context c) {
            super(c);
            p.setColor(Color.parseColor("#FF9F0A"));
        }
        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), hh = getHeight(), bw = w / 5f;
            float[] hs = {0.45f, 1f, 0.7f};
            for (int i = 0; i < 3; i++) {
                float bh = hh * hs[i];
                float x = i * bw * 2f;
                float top = (hh - bh) / 2f;
                cv.drawRoundRect(new RectF(x, top, x + bw, top + bh), bw / 2f, bw / 2f, p);
            }
        }
    }

    static class Ctl extends View {
        private int kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Ctl(Context c, int kind) {
            super(c);
            this.kind = kind;
            p.setColor(Color.WHITE);
        }
        void setKind(int k) {
            if (k != kind) {
                kind = k;
                invalidate();
            }
        }
        private void tri(Canvas cv, float x, float cy, float s, int dir) {
            Path path = new Path();
            path.moveTo(x - dir * 0.8f * s, cy - s);
            path.lineTo(x - dir * 0.8f * s, cy + s);
            path.lineTo(x + dir * 0.9f * s, cy);
            path.close();
            cv.drawPath(path, p);
        }
        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), hh = getHeight();
            float cx = w / 2f, cy = hh / 2f;
            float s = Math.min(w, hh) * 0.27f;
            if (kind == 0) {
                tri(cv, cx - s * 0.85f, cy, s, -1);
                tri(cv, cx + s * 0.85f, cy, s, -1);
            } else if (kind == 3) {
                tri(cv, cx - s * 0.85f, cy, s, 1);
                tri(cv, cx + s * 0.85f, cy, s, 1);
            } else if (kind == 1) {
                tri(cv, cx, cy, s * 1.3f, 1);
            } else {
                cv.drawRect(cx - s * 0.9f, cy - s * 1.1f, cx - s * 0.2f, cy + s * 1.1f, p);
                cv.drawRect(cx + s * 0.2f, cy - s * 1.1f, cx + s * 0.9f, cy + s * 1.1f, p);
            }
        }
    }
}
