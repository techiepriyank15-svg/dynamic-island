package com.example.island;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Shader;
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
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class IslandService extends NotificationListenerService {

    private static final int NONE = 0, NOTIF = 1, MUSIC = 2;
    private static final long NOTIF_MS = 4000;
    private static final long EXPAND_MS = 4500;
    private static final long PAUSE_KEEP_MS = 8000;

    private static final int[] COMPACT_COLORS = {0xFF04070E, 0xFF0A1D42, 0xFF1A4FD6};
    private static final int[] EXPANDED_COLORS = {0xFF03050A, 0xFF091B3D, 0xFF123B88, 0xFF1D63FF};

    private final Handler h = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private WindowManager curWm;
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
    private Wave progress;
    private Bars barsSmall, barsBig;
    private Ctl btnPrev, btnPlay, btnStop, btnNext;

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
        if (!canShow()) return;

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

    private GradientDrawable makeBg(int[] colors, float radiusPx, GradientDrawable.Orientation ori, int strokeWidthPx, int strokeColor) {
        GradientDrawable bg = new GradientDrawable();
        bg.setOrientation(ori);
        bg.setColors(colors);
        bg.setCornerRadius(radiusPx);
        if (strokeWidthPx > 0) {
            bg.setStroke(strokeWidthPx, strokeColor);
        }
        return bg;
    }

    private void showNotif(CharSequence title, CharSequence text, Drawable icon, PendingIntent pi) {
        removeNow();
        if (wm == null) wm = (WindowManager) getSystemService(WINDOW_SERVICE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(10), dp(6), dp(14), dp(6));
        root.setBackground(makeBg(EXPANDED_COLORS, dp(22),
                GradientDrawable.Orientation.LEFT_RIGHT, dp(1), Color.parseColor("#555AA9FF")));

        ImageView iv = new ImageView(this);
        if (icon != null) iv.setImageDrawable(icon);
        root.addView(iv, new LinearLayout.LayoutParams(dp(26), dp(26)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(10), 0, 0, 0);

        TextView tt = new TextView(this);
        tt.setTextColor(Color.WHITE);
        tt.setTextSize(12.5f);
        tt.setTypeface(Typeface.DEFAULT_BOLD);
        tt.setSingleLine(true);
        tt.setEllipsize(TextUtils.TruncateAt.END);
        tt.setText(title == null ? "" : title);
        col.addView(tt);

        TextView tx = new TextView(this);
        tx.setTextColor(Color.parseColor("#B6D4FF"));
        tx.setTextSize(10.5f);
        tx.setMaxLines(1);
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

        int w = Math.min(getResources().getDisplayMetrics().widthPixels - dp(28), dp(268));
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
                .setDuration(220)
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
        if (!canShow()) return;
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
        root.setPadding(dp(7), dp(4), dp(7), dp(4));
        bgDrawable = makeBg(COMPACT_COLORS, dp(15),
                GradientDrawable.Orientation.LEFT_RIGHT, dp(1), Color.parseColor("#4457A6FF"));
        root.setBackground(bgDrawable);

        compactRow = new LinearLayout(this);
        compactRow.setOrientation(LinearLayout.HORIZONTAL);
        compactRow.setGravity(Gravity.CENTER_VERTICAL);
        artSmall = roundImage(dp(10));
        compactRow.addView(artSmall, new LinearLayout.LayoutParams(dp(20), dp(20)));
        compactRow.addView(new View(this), new LinearLayout.LayoutParams(dp(34), 1));
        barsSmall = new Bars(this);
        compactRow.addView(barsSmall, new LinearLayout.LayoutParams(dp(15), dp(12)));
        root.addView(compactRow);

        expandedBox = new LinearLayout(this);
        expandedBox.setOrientation(LinearLayout.VERTICAL);
        expandedBox.setVisibility(View.GONE);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        artBig = roundImage(dp(19));
        head.addView(artBig, new LinearLayout.LayoutParams(dp(38), dp(38)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(8), 0, dp(6), 0);
        tvTitle = new TextView(this);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(13);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(tvTitle);
        tvArtist = new TextView(this);
        tvArtist.setTextColor(Color.parseColor("#A7C9FF"));
        tvArtist.setTextSize(11);
        tvArtist.setSingleLine(true);
        tvArtist.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(tvArtist);
        head.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        barsBig = new Bars(this);
        head.addView(barsBig, new LinearLayout.LayoutParams(dp(16), dp(13)));
        expandedBox.addView(head);

        progress = new Wave(this);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(15));
        plp.topMargin = dp(6);
        expandedBox.addView(progress, plp);

        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        tvPos = new TextView(this);
        tvPos.setTextColor(Color.parseColor("#A7C9FF"));
        tvPos.setTextSize(9.5f);
        tvTotal = new TextView(this);
        tvTotal.setTextColor(Color.parseColor("#A7C9FF"));
        tvTotal.setTextSize(9.5f);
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
        btnStop = new Ctl(this, 4);
        btnNext = new Ctl(this, 3);

        LinearLayout.LayoutParams sideLp = new LinearLayout.LayoutParams(dp(34), dp(30));
        sideLp.leftMargin = dp(3);
        sideLp.rightMargin = dp(3);

        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        playLp.leftMargin = dp(6);
        playLp.rightMargin = dp(6);

        ctl.addView(btnPrev, sideLp);
        ctl.addView(btnPlay, playLp);
        ctl.addView(btnStop, sideLp);
        ctl.addView(btnNext, sideLp);

        LinearLayout.LayoutParams ctlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ctlp.topMargin = dp(3);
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
        btnStop.setOnClickListener(v -> {
            if (mc != null) mc.getTransportControls().stop();
            musicActive = false;
            h.removeCallbacks(pauseHide);
            removeNow();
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
            island.setPadding(dp(11), dp(9), dp(11), dp(6));
            ((LinearLayout) island).setMinimumWidth(
                    Math.min(getResources().getDisplayMetrics().widthPixels - dp(28), dp(268)));
            bgDrawable.setOrientation(GradientDrawable.Orientation.TL_BR);
            bgDrawable.setColors(EXPANDED_COLORS);
            bgDrawable.setCornerRadius(dp(24));
            bgDrawable.setStroke(dp(1), Color.parseColor("#6666B2FF"));
            h.removeCallbacks(tick);
            h.post(tick);
        } else {
            island.setPadding(dp(7), dp(4), dp(7), dp(4));
            ((LinearLayout) island).setMinimumWidth(0);
            bgDrawable.setOrientation(GradientDrawable.Orientation.LEFT_RIGHT);
            bgDrawable.setColors(COMPACT_COLORS);
            bgDrawable.setCornerRadius(dp(15));
            bgDrawable.setStroke(dp(1), Color.parseColor("#4457A6FF"));
            h.removeCallbacks(tick);
            h.removeCallbacks(collapseR);
        }
        applyAnim();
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
        applyAnim();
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
            progress.setProgress(pos, dur, isPlaying());
            tvTotal.setText(fmt(dur));
        } else {
            progress.setProgress(0, 0, false);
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

    private boolean canShow() {
        return IslandAccess.instance != null || Settings.canDrawOverlays(this);
    }

    @SuppressWarnings("deprecation")
    private boolean addWindow(View v, int width) {
        IslandAccess acc = IslandAccess.instance;
        WindowManager useWm = acc != null
                ? (WindowManager) acc.getSystemService(WINDOW_SERVICE) : wm;
        int type = acc != null
                ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                width,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = dp(6);
        try {
            useWm.addView(v, lp);
            curWm = useWm;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void popIn(final View v) {
        v.post(() -> {
            v.setPivotX(v.getWidth() / 2f);
            v.setPivotY(0f);
            v.setScaleX(0.35f);
            v.setScaleY(0.55f);
            v.setAlpha(0f);
            v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(280)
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
            try { (curWm != null ? curWm : wm).removeView(island); } catch (Exception ignored) { }
            island = null;
        }
        barsSmall = null;
        barsBig = null;
        mode = NONE;
        expanded = false;
        compactRow = null;
        expandedBox = null;
        progress = null;
        tvTitle = null;
    }

    private void applyAnim() {
        if (mode != MUSIC) return;
        boolean pl = isPlaying();
        if (barsSmall != null) barsSmall.setPlaying(pl);
        if (barsBig != null) barsBig.setPlaying(pl);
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
        private boolean playing;

        Bars(Context c) {
            super(c);
            p.setColor(Color.parseColor("#66C2FF"));
        }

        void setPlaying(boolean b) {
            if (playing != b) {
                playing = b;
                invalidate();
            }
        }

        @Override
        protected void onScreenStateChanged(int screenState) {
            super.onScreenStateChanged(screenState);
            if (screenState == View.SCREEN_STATE_ON && playing) invalidate();
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility == View.VISIBLE && playing) invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), hh = getHeight(), bw = w / 5f;
            float t = SystemClock.uptimeMillis() / 1000f;
            float[] still = {0.42f, 0.85f, 0.58f};
            for (int i = 0; i < 3; i++) {
                float f = playing
                        ? 0.25f + 0.75f * (0.5f + 0.5f * (float) Math.sin(t * (5.2f + i * 2f) + i * 2.1f))
                        : still[i];
                float bh = hh * f;
                float x = i * bw * 2f;
                float top = (hh - bh) / 2f;
                cv.drawRoundRect(new RectF(x, top, x + bw, top + bh), bw / 2f, bw / 2f, p);
            }
            if (playing) postInvalidateDelayed(50);
        }
    }

    static class Wave extends View {
        private final Paint played = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rest = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float d;
        private long posMs, durMs, t0;
        private boolean playing;
        private float phase;
        private int lastShaderW = -1;

        Wave(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            played.setStyle(Paint.Style.STROKE);
            played.setStrokeWidth(2.2f * d);
            played.setStrokeCap(Paint.Cap.ROUND);
            played.setStrokeJoin(Paint.Join.ROUND);
            played.setColor(Color.parseColor("#5CC8FF"));

            rest.setStyle(Paint.Style.STROKE);
            rest.setStrokeWidth(1.8f * d);
            rest.setStrokeCap(Paint.Cap.ROUND);
            rest.setColor(Color.parseColor("#3866B3FF"));

            halo.setColor(Color.parseColor("#3A4DA6FF"));
            knob.setColor(Color.WHITE);
        }

        void setProgress(long pos, long dur, boolean isPlaying) {
            posMs = pos;
            durMs = dur;
            t0 = SystemClock.elapsedRealtime();
            playing = isPlaying;
            invalidate();
        }

        @Override
        protected void onScreenStateChanged(int screenState) {
            super.onScreenStateChanged(screenState);
            if (screenState == View.SCREEN_STATE_ON && playing) invalidate();
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility == View.VISIBLE && playing) invalidate();
        }

        @Override
        protected void onDraw(Canvas cv) {
            int iw = getWidth();
            float w = iw, hh = getHeight();
            if (w <= 0f || hh <= 0f) return;

            float cy = hh / 2f;
            float amp = playing ? hh * 0.25f : hh * 0.06f;
            float x0 = 5f * d, x1 = w - 5f * d, len = Math.max(1f, x1 - x0);
            long cur = posMs + (playing ? SystemClock.elapsedRealtime() - t0 : 0);
            float frac = durMs > 0 ? Math.max(0f, Math.min(1f, cur / (float) durMs)) : 0f;
            float px = x0 + len * frac;

            if (iw != lastShaderW) {
                lastShaderW = iw;
                played.setShader(new LinearGradient(x0, cy, Math.max(x0 + 1f, x1), cy,
                        new int[]{Color.parseColor("#3B82F6"), Color.parseColor("#67E8F9")},
                        null, Shader.TileMode.CLAMP));
            }

            path.reset();
            float wl = 13f * d;
            boolean first = true;
            for (float x = x0; x < px; x += 3f * d) {
                float y = cy + amp * (float) Math.sin((x - x0) / wl * 6.2832f - phase);
                if (first) { path.moveTo(x, y); first = false; }
                else path.lineTo(x, y);
            }
            if (!first) {
                float endY = cy + amp * (float) Math.sin((px - x0) / wl * 6.2832f - phase);
                path.lineTo(px, endY);
                cv.drawPath(path, played);
            }
            cv.drawLine(px, cy, x1, cy, rest);
            cv.drawCircle(px, cy, 5.5f * d, halo);
            cv.drawCircle(px, cy, 3.3f * d, knob);

            if (playing) {
                phase += 0.28f;
                postInvalidateDelayed(50);
            }
        }
    }

    static class Ctl extends View {
        // 0 = prev, 1 = play, 2 = pause, 3 = next, 4 = stop
        private int kind;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);

        Ctl(Context c, int kind) {
            super(c);
            this.kind = kind;
            float d = c.getResources().getDisplayMetrics().density;
            p.setStyle(Paint.Style.FILL_AND_STROKE);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(1.8f * d);

            disc.setColor(Color.parseColor("#4DA6FF"));
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(1.3f * d);
            ring.setColor(Color.parseColor("#6699CCFF"));

            setOnTouchListener((v, ev) -> {
                if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.86f).scaleY(0.86f).setDuration(80).start();
                } else if (ev.getAction() == MotionEvent.ACTION_UP || ev.getAction() == MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120)
                            .setInterpolator(new OvershootInterpolator(1.2f)).start();
                }
                return false;
            });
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
            path.lineTo(x + dir * 0.92f * s, cy);
            path.close();
            cv.drawPath(path, p);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), hh = getHeight();
            float cx = w / 2f, cy = hh / 2f;
            float m = Math.min(w, hh);

            if (kind == 1 || kind == 2) {
                float r = m / 2f * 0.9f;
                cv.drawCircle(cx, cy, r, disc);
                cv.drawCircle(cx, cy, r, ring);
                p.setColor(Color.parseColor("#050D1E"));
                float s = m * 0.18f;
                if (kind == 1) {
                    tri(cv, cx + s * 0.16f, cy, s * 1.05f, 1);
                } else {
                    cv.drawRoundRect(new RectF(cx - s * 0.85f, cy - s * 0.95f, cx - s * 0.22f, cy + s * 0.95f),
                            s * 0.25f, s * 0.25f, p);
                    cv.drawRoundRect(new RectF(cx + s * 0.22f, cy - s * 0.95f, cx + s * 0.85f, cy + s * 0.95f),
                            s * 0.25f, s * 0.25f, p);
                }
            } else if (kind == 4) {
                cv.drawCircle(cx, cy, m / 2f * 0.76f, ring);
                p.setColor(Color.parseColor("#93C5FD"));
                float s = m * 0.15f;
                cv.drawRoundRect(new RectF(cx - s, cy - s, cx + s, cy + s),
                        s * 0.35f, s * 0.35f, p);
            } else {
                p.setColor(Color.parseColor("#E0F2FE"));
                float s = m * 0.22f;
                if (kind == 0) {
                    cv.drawRoundRect(new RectF(cx - s * 1.15f, cy - s * 0.9f, cx - s * 0.8f, cy + s * 0.9f),
                            s * 0.2f, s * 0.2f, p);
                    tri(cv, cx + s * 0.32f, cy, s * 0.9f, -1);
                } else {
                    cv.drawRoundRect(new RectF(cx + s * 0.8f, cy - s * 0.9f, cx + s * 1.15f, cy + s * 0.9f),
                            s * 0.2f, s * 0.2f, p);
                    tri(cv, cx - s * 0.32f, cy, s * 0.9f, 1);
                }
            }
        }
    }
}
