package com.example.island;

import android.animation.ObjectAnimator;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.CornerPathEffect;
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
import android.os.Build;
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
import android.view.animation.LinearInterpolator;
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
    private static final long EXPAND_MS = 4000;
    private static final long PAUSE_KEEP_MS = 8000;

    // ---- size / look knobs (yahin se chota-bada kar sakte ho) ----
    private static final int TOP_MARGIN_DP = 8;
    private static final int EXPANDED_WIDTH_DP = 250;   // pehle 290 tha
    private static final int ART_BIG_DP = 36;           // pehle 44
    private static final int[] BG_COLORS = {0xFF000000, 0xFF040A1E, 0xFF0A2468, 0xFF1F5BFF};
    private static final int[] BG_COLORS_COMPACT = {0xFF1A46C8, 0xFF000000, 0xFF000000, 0xFF1A46C8};
    private static final int BG_STROKE = 0x405AB0FF;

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
    private ObjectAnimator spinSmall, spinBig;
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

    private GradientDrawable makeBg(int radiusDp, GradientDrawable.Orientation o, int[] colors) {
        GradientDrawable g = new GradientDrawable();
        g.setOrientation(o);
        g.setColors(colors);
        g.setCornerRadius(dp(radiusDp));
        g.setStroke(Math.max(1, dp(1)), BG_STROKE);
        return g;
    }

    private void showNotif(CharSequence title, CharSequence text, Drawable icon, PendingIntent pi) {
        removeNow();
        if (wm == null) wm = (WindowManager) getSystemService(WINDOW_SERVICE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(12), dp(8), dp(16), dp(8));
        root.setBackground(makeBg(24, GradientDrawable.Orientation.LEFT_RIGHT, BG_COLORS));

        ImageView iv = new ImageView(this);
        if (icon != null) iv.setImageDrawable(icon);
        root.addView(iv, new LinearLayout.LayoutParams(dp(28), dp(28)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(12), 0, 0, 0);

        TextView tt = new TextView(this);
        tt.setTextColor(Color.WHITE);
        tt.setTextSize(13);
        tt.setTypeface(Typeface.DEFAULT_BOLD);
        tt.setSingleLine(true);
        tt.setEllipsize(TextUtils.TruncateAt.END);
        tt.setText(title == null ? "" : title);
        col.addView(tt);

        TextView tx = new TextView(this);
        tx.setTextColor(Color.parseColor("#A9C1F0"));
        tx.setTextSize(11);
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

        int w = Math.min(getResources().getDisplayMetrics().widthPixels - dp(24), dp(290));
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
        root.setPadding(dp(8), dp(4), dp(8), dp(4));
        bgDrawable = makeBg(16, GradientDrawable.Orientation.LEFT_RIGHT, BG_COLORS_COMPACT);
        root.setBackground(bgDrawable);

        // ----- compact -----
        compactRow = new LinearLayout(this);
        compactRow.setOrientation(LinearLayout.HORIZONTAL);
        compactRow.setGravity(Gravity.CENTER_VERTICAL);
        artSmall = roundImage(dp(11));
        spinSmall = spin(artSmall);
        compactRow.addView(artSmall, new LinearLayout.LayoutParams(dp(22), dp(22)));
        compactRow.addView(new View(this), new LinearLayout.LayoutParams(dp(44), 1));
        barsSmall = new Bars(this);
        compactRow.addView(barsSmall, new LinearLayout.LayoutParams(dp(16), dp(14)));
        root.addView(compactRow);

        // ----- expanded -----
        expandedBox = new LinearLayout(this);
        expandedBox.setOrientation(LinearLayout.VERTICAL);
        expandedBox.setVisibility(View.GONE);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        artBig = roundImage(dp(ART_BIG_DP / 2));
        spinBig = spin(artBig);
        head.addView(artBig, new LinearLayout.LayoutParams(dp(ART_BIG_DP), dp(ART_BIG_DP)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(10), 0, dp(6), 0);
        tvTitle = new TextView(this);
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(13);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(tvTitle);
        tvArtist = new TextView(this);
        tvArtist.setTextColor(Color.parseColor("#9DB7E8"));
        tvArtist.setTextSize(11);
        tvArtist.setSingleLine(true);
        tvArtist.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(tvArtist);
        head.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        barsBig = new Bars(this);
        head.addView(barsBig, new LinearLayout.LayoutParams(dp(18), dp(14)));
        expandedBox.addView(head);

        progress = new Wave(this);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(16));
        plp.topMargin = dp(6);
        expandedBox.addView(progress, plp);

        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        tvPos = new TextView(this);
        tvPos.setTextColor(Color.parseColor("#9DB7E8"));
        tvPos.setTextSize(10);
        tvTotal = new TextView(this);
        tvTotal.setTextColor(Color.parseColor("#9DB7E8"));
        tvTotal.setTextSize(10);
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
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(34), dp(34));
        LinearLayout.LayoutParams plp2 = new LinearLayout.LayoutParams(dp(42), dp(42));
        plp2.leftMargin = dp(16);
        plp2.rightMargin = dp(16);
        ctl.addView(btnPrev, slp);
        ctl.addView(btnPlay, plp2);
        ctl.addView(btnNext, new LinearLayout.LayoutParams(dp(34), dp(34)));
        LinearLayout.LayoutParams ctlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ctlp.topMargin = dp(4);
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
            island.setPadding(dp(12), dp(10), dp(12), dp(8));
            ((LinearLayout) island).setMinimumWidth(
                    Math.min(getResources().getDisplayMetrics().widthPixels - dp(24), dp(EXPANDED_WIDTH_DP)));
            bgDrawable.setOrientation(GradientDrawable.Orientation.TL_BR);
            bgDrawable.setColors(BG_COLORS);
            bgDrawable.setCornerRadius(dp(24));
            h.removeCallbacks(tick);
            h.post(tick);
        } else {
            island.setPadding(dp(8), dp(4), dp(8), dp(4));
            ((LinearLayout) island).setMinimumWidth(0);
            bgDrawable.setOrientation(GradientDrawable.Orientation.LEFT_RIGHT);
            bgDrawable.setColors(BG_COLORS_COMPACT);
            bgDrawable.setCornerRadius(dp(16));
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

    /**
     * LOCK SCREEN NOTE:
     * TYPE_APPLICATION_OVERLAY lock screen par system hide kar deta hai.
     * Lock screen par sirf TYPE_ACCESSIBILITY_OVERLAY dikhta hai, isliye
     * Accessibility service (IslandAccess) ON honi chahiye.
     */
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
        lp.y = dp(TOP_MARGIN_DP);
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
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
            try { (curWm != null ? curWm : wm).removeView(island); } catch (Exception ignored) { }
            island = null;
        }
        if (spinSmall != null) spinSmall.cancel();
        if (spinBig != null) spinBig.cancel();
        spinSmall = null;
        spinBig = null;
        barsSmall = null;
        barsBig = null;
        mode = NONE;
        expanded = false;
        compactRow = null;
        expandedBox = null;
        progress = null;
        tvTitle = null;
    }

    private ObjectAnimator spin(View v) {
        ObjectAnimator a = ObjectAnimator.ofFloat(v, View.ROTATION, 0f, 360f);
        a.setDuration(9000);
        a.setInterpolator(new LinearInterpolator());
        a.setRepeatCount(ObjectAnimator.INFINITE);
        return a;
    }

    private void setSpin(ObjectAnimator a, boolean run) {
        if (a == null) return;
        if (run) {
            if (!a.isStarted()) a.start();
            else if (a.isPaused()) a.resume();
        } else if (a.isStarted() && !a.isPaused()) {
            a.pause();
        }
    }

    private void applyAnim() {
        if (mode != MUSIC) return;
        boolean pl = isPlaying();
        setSpin(spinSmall, pl && !expanded);
        setSpin(spinBig, pl && expanded);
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

    /** Teen moving lines (equalizer). */
    static class Bars extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean playing;

        Bars(Context c) {
            super(c);
            p.setColor(Color.parseColor("#5AB0FF"));
        }

        void setPlaying(boolean b) {
            playing = b;
            invalidate(); // hamesha invalidate -> animation loop dobara start
        }

        // BUG FIX: jab view GONE -> VISIBLE hota tha to loop restart nahi hota tha,
        // isliye click karne par lines ruki hui dikhti thi.
        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (visibility == View.VISIBLE && playing) invalidate();
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (playing) invalidate();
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
            float[] still = {0.4f, 0.8f, 0.55f};
            for (int i = 0; i < 3; i++) {
                float f = playing
                        ? 0.25f + 0.75f * (0.5f + 0.5f * (float) Math.sin(t * (6f + i * 2.3f) + i * 2.1f))
                        : still[i];
                float bh = hh * f;
                float x = i * bw * 2f;
                float top = (hh - bh) / 2f;
                cv.drawRoundRect(new RectF(x, top, x + bw, top + bh), bw / 2f, bw / 2f, p);
            }
            if (playing) postInvalidateDelayed(33);
        }
    }

    /** Poora progress bar wave hai: played hissa bright + bada wave, baaki halka wave. */
    static class Wave extends View {
        private final Paint played = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rest = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final float d;
        private long posMs, durMs, t0;
        private boolean playing;
        private float phase;

        Wave(Context c) {
            super(c);
            d = c.getResources().getDisplayMetrics().density;
            played.setStyle(Paint.Style.STROKE);
            played.setStrokeWidth(2.6f * d);
            played.setStrokeCap(Paint.Cap.ROUND);
            played.setStrokeJoin(Paint.Join.ROUND);
            played.setColor(Color.parseColor("#6FB1FF"));
            rest.setStyle(Paint.Style.STROKE);
            rest.setStrokeWidth(2f * d);
            rest.setStrokeCap(Paint.Cap.ROUND);
            rest.setStrokeJoin(Paint.Join.ROUND);
            rest.setColor(0x4DFFFFFF);
            knob.setColor(Color.WHITE);
            glow.setColor(0x446FB1FF);
        }

        void setProgress(long pos, long dur, boolean isPlaying) {
            posMs = pos;
            durMs = dur;
            t0 = SystemClock.elapsedRealtime();
            playing = isPlaying;
            invalidate();
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (visibility == View.VISIBLE && playing) invalidate();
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

        private float ampAt(float x, float px, float amp) {
            // played hissa = full amp, aage smooth tarike se chhota wave
            float k = Math.max(0f, Math.min(1f, (x - px) / (16f * d)));
            return amp * (1f - 0.65f * k);
        }

        private float yAt(float x, float x0, float cy, float amp, float px, float wl) {
            return cy + ampAt(x, px, amp) * (float) Math.sin((x - x0) / wl * 6.2832f - phase);
        }

        @Override
        protected void onDraw(Canvas cv) {
            float w = getWidth(), hh = getHeight();
            float cy = hh / 2f, amp = hh * 0.30f;
            float x0 = 6f * d, x1 = w - 6f * d, len = x1 - x0;
            long cur = posMs + (playing ? SystemClock.elapsedRealtime() - t0 : 0);
            float frac = durMs > 0 ? Math.max(0f, Math.min(1f, cur / (float) durMs)) : 0f;
            float px = x0 + len * frac;
            float wl = 14f * d;

            path.reset();
            path.moveTo(x0, yAt(x0, x0, cy, amp, px, wl));
            for (float x = x0 + 2f * d; x < x1; x += 2f * d) {
                path.lineTo(x, yAt(x, x0, cy, amp, px, wl));
            }
            path.lineTo(x1, yAt(x1, x0, cy, amp, px, wl));

            cv.save();
            cv.clipRect(0, 0, px, hh);
            cv.drawPath(path, played);
            cv.restore();

            cv.save();
            cv.clipRect(px, 0, w, hh);
            cv.drawPath(path, rest);
            cv.restore();

            float ky = yAt(px, x0, cy, amp, px, wl);
            cv.drawCircle(px, ky, 7f * d, glow);
            cv.drawCircle(px, ky, 4f * d, knob);

            if (playing) {
                phase += 0.20f;
                postInvalidateDelayed(33);
            }
        }
    }

    /** Controls: 0 = prev, 1 = play, 2 = pause, 3 = next. */
    static class Ctl extends View {
        private int kind;
        private final float d;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glass = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glassRing = new Paint(Paint.ANTI_ALIAS_FLAG);

        Ctl(Context c, int kind) {
            super(c);
            this.kind = kind;
            d = c.getResources().getDisplayMetrics().density;

            p.setStyle(Paint.Style.FILL_AND_STROKE);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(2f * d);

            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(2f * d);
            ring.setColor(0x806FB1FF);

            glass.setColor(0x24FFFFFF);
            glassRing.setStyle(Paint.Style.STROKE);
            glassRing.setStrokeWidth(1f * d);
            glassRing.setColor(0x336FB1FF);

            // press effect (click phir bhi normal kaam karta hai)
            setOnTouchListener((v, e) -> {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.85f).scaleY(0.85f).setDuration(90).start();
                } else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(220)
                            .setInterpolator(new OvershootInterpolator(2.5f)).start();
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

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            disc.setShader(new LinearGradient(0, 0, 0, h,
                    0xFFFFFFFF, 0xFFA9C8FF, Shader.TileMode.CLAMP));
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
            float m = Math.min(w, hh);

            if (kind == 1 || kind == 2) {
                // bada white-blue gradient disc + blue ring
                cv.drawCircle(cx, cy, m / 2f - 1.5f * d, disc);
                cv.drawCircle(cx, cy, m / 2f - 0.8f * d, ring);
                p.setColor(Color.parseColor("#0B1B3F"));
                float s = m * 0.18f;
                p.setPathEffect(new CornerPathEffect(s * 0.35f));
                if (kind == 1) {
                    tri(cv, cx + s * 0.2f, cy, s * 1.05f, 1);
                } else {
                    p.setPathEffect(null);
                    cv.drawRoundRect(new RectF(cx - s * 0.9f, cy - s * 0.95f, cx - s * 0.25f, cy + s * 0.95f),
                            s * 0.3f, s * 0.3f, p);
                    cv.drawRoundRect(new RectF(cx + s * 0.25f, cy - s * 0.95f, cx + s * 0.9f, cy + s * 0.95f),
                            s * 0.3f, s * 0.3f, p);
                }
            } else {
                // glass circle + soft rounded icon
                cv.drawCircle(cx, cy, m / 2f * 0.94f, glass);
                cv.drawCircle(cx, cy, m / 2f * 0.94f, glassRing);
                p.setColor(Color.WHITE);
                float s = m * 0.20f;
                p.setPathEffect(new CornerPathEffect(s * 0.35f));
                if (kind == 0) {
                    cv.drawRoundRect(new RectF(cx - s * 1.2f, cy - s, cx - s * 0.8f, cy + s),
                            s * 0.2f, s * 0.2f, p);
                    tri(cv, cx + s * 0.35f, cy, s, -1);
                } else {
                    cv.drawRoundRect(new RectF(cx + s * 0.8f, cy - s, cx + s * 1.2f, cy + s),
                            s * 0.2f, s * 0.2f, p);
                    tri(cv, cx - s * 0.35f, cy, s, 1);
                }
            }
            p.setPathEffect(null);
        }
    }
}
