package io.magnetswell.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.UUID;

/** Internal player for completed files, the application's range server and HTTPS media. */
public final class PlayerActivity extends Activity implements SurfaceHolder.Callback {
    private static final int MINT = 0xff2fddbf, INK = 0xff092326, WHITE = 0xffffffff;
    private static final int FILL = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final float[] RATES = {.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    private static final String[] LABELS = {"0.5×", "0.75×", "1×", "1.25×", "1.5×", "1.75×", "2×"};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private Uri uri;
    private String progressKey;
    private SharedPreferences progress;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private MediaPlayer player;
    private boolean foreground, prepared, failed, buffering, dragging, finished, localStream;
    private boolean wantsPlay = true, playing, hasFocus, seeking, unseekable;
    private int duration, lastPosition, resumeAt, rate = 2, width, height;
    private int actualRate = 2;
    private long lastSaved;

    private FrameLayout root, chrome;
    private SurfaceView video;
    private SeekBar seek;
    private TextView elapsed, total, status, retry, speed;
    private LinearLayout panel;
    private ProgressBar spinner;
    private Glyph toggle, backward, forward;

    private final BroadcastReceiver unplugged = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) pause(false);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (getActionBar() != null) getActionBar().hide();
        uri = getIntent().getData();
        String scheme = uri == null ? "" : uri.getScheme();
        localStream = "http".equals(scheme) && "127.0.0.1".equals(uri.getHost());
        boolean secure = "https".equals(scheme) && !TextUtils.isEmpty(uri.getHost());
        if (!localStream && !secure && !"file".equals(scheme) && !"content".equals(scheme)) {
            say("请选择本地文件或有效的 HTTPS 视频直链");
            finish();
            return;
        }
        String key = getIntent().getStringExtra("key");
        if (TextUtils.isEmpty(key)) key = uri.toString();
        // Store just a stable opaque key and the position. Never persist an address or filename.
        progressKey = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
        progress = getSharedPreferences("video_progress", MODE_PRIVATE);
        resumeAt = progress.getInt(progressKey, 0);
        if (state != null) {
            resumeAt = state.getInt("position", resumeAt);
            wantsPlay = state.getBoolean("wantsPlay", true);
            rate = state.getInt("rate", 2);
        }
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setOnAudioFocusChangeListener(change -> {
                    if (change < 0 && hasFocus) pause(false);
                }, ui).build();
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        String name = getIntent().getStringExtra("title");
        if (TextUtils.isEmpty(name) || name.contains("://") || name.contains("?")
                || name.startsWith("magnet:")) name = "视频播放";
        buildViews(name, localStream ? "边下边播" : secure ? "在线播放" : "本地播放");
        immersive();
    }

    // The build supports the API 29 SDK, which predates WindowInsetsController.
    @SuppressWarnings("deprecation")
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) immersive();
    }

    private void buildViews(String title, String mode) {
        root = new FrameLayout(this);
        root.setBackgroundColor(0xff030609);
        root.setOnClickListener(v -> {
            if (chrome.getVisibility() == View.VISIBLE && playing && !buffering) hide.run();
            else show();
        });
        video = new SurfaceView(this);
        video.getHolder().addCallback(this);
        root.addView(video, new FrameLayout.LayoutParams(FILL, FILL, Gravity.CENTER));
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) fit();
        });

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setPadding(dp(18), dp(14), dp(18), dp(14));
        panel.setBackground(pill(0xd20b131b, 16));
        spinner = new ProgressBar(this);
        spinner.setIndeterminateTintList(ColorStateList.valueOf(MINT));
        panel.addView(spinner, dp(34), dp(34));
        status = label("", 14, WHITE);
        status.setMaxWidth(dp(280));
        status.setPadding(0, dp(8), 0, dp(8));
        status.setLineSpacing(dp(3), 1f);
        panel.addView(status, WRAP, WRAP);
        retry = label("重新加载", 14, INK);
        retry.setTypeface(Typeface.DEFAULT_BOLD);
        retry.setBackground(pill(MINT, 24));
        retry.setOnClickListener(v -> {
            dropPlayer();
            failed = false;
            wantsPlay = true;
            connect();
        });
        panel.addView(retry, dp(116), dp(44));
        root.addView(panel, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));

        chrome = new FrameLayout(this);
        if (Build.VERSION.SDK_INT >= 28) {
            chrome.setOnApplyWindowInsetsListener((v, insets) -> {
                DisplayCutout cut = insets.getDisplayCutout();
                if (cut == null) v.setPadding(0, 0, 0, 0);
                else v.setPadding(cut.getSafeInsetLeft(), cut.getSafeInsetTop(),
                        cut.getSafeInsetRight(), cut.getSafeInsetBottom());
                return insets;
            });
        }
        root.addView(chrome, FILL, FILL);
        LinearLayout top = row();
        top.setBackground(shade(true));
        top.setPadding(dp(4), dp(8), dp(18), dp(22));
        top.addView(new Glyph("back", "返回", v -> finish()), dp(52), dp(52));
        LinearLayout caption = new LinearLayout(this);
        caption.setOrientation(LinearLayout.VERTICAL);
        TextView file = label(title, 16, WHITE);
        file.setGravity(Gravity.START);
        file.setSingleLine();
        file.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        file.setTypeface(Typeface.DEFAULT_BOLD);
        caption.addView(file, FILL, WRAP);
        TextView kind = label(mode, 12, MINT);
        kind.setGravity(Gravity.START);
        kind.setPadding(0, dp(2), 0, 0);
        caption.addView(kind, FILL, WRAP);
        top.addView(caption, new LinearLayout.LayoutParams(0, WRAP, 1));
        chrome.addView(top, new FrameLayout.LayoutParams(FILL, WRAP, Gravity.TOP));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setBackground(shade(false));
        bottom.setPadding(dp(10), dp(20), dp(10), dp(12));
        LinearLayout timeline = row();
        elapsed = label("00:00", 12, WHITE);
        total = label("--:--", 12, 0xffd1dbe2);
        elapsed.setTypeface(Typeface.MONOSPACE);
        total.setTypeface(Typeface.MONOSPACE);
        timeline.addView(elapsed, WRAP, WRAP);
        seek = new SeekBar(this);
        seek.setContentDescription("播放进度");
        seek.setThumbTintList(ColorStateList.valueOf(MINT));
        seek.setProgressTintList(ColorStateList.valueOf(MINT));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(0x50ffffff));
        seek.setSecondaryProgressTintList(ColorStateList.valueOf(0xaaffffff));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar s) {
                dragging = true;
                ui.removeCallbacks(hide);
            }
            @Override public void onProgressChanged(SeekBar s, int ms, boolean byUser) {
                if (!byUser) return;
                elapsed.setText(clock(ms));
                if (!dragging) jump(ms);
            }
            @Override public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                jump(s.getProgress());
                show();
            }
        });
        timeline.addView(seek, new LinearLayout.LayoutParams(0, dp(44), 1));
        timeline.addView(total, WRAP, WRAP);
        bottom.addView(timeline, FILL, WRAP);

        LinearLayout buttons = row();
        speed = label(LABELS[rate], 15, WHITE);
        speed.setTypeface(Typeface.DEFAULT_BOLD);
        speed.setContentDescription("播放倍速");
        speed.setOnClickListener(v -> chooseRate());
        buttons.addView(speed, dp(56), dp(50));
        buttons.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        backward = new Glyph("prev", "后退十秒", v -> jump(lastPosition - 10000L));
        buttons.addView(backward, dp(54), dp(50));
        toggle = new Glyph("play", "播放", v -> {
            if (!prepared) return;
            if (playing) pause(false);
            else {
                if (finished) jump(0);
                wantsPlay = true;
                start();
            }
        });
        buttons.addView(toggle, dp(54), dp(54));
        forward = new Glyph("next", "快进十秒", v -> jump(lastPosition + 10000L));
        buttons.addView(forward, dp(54), dp(50));
        buttons.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        buttons.addView(new Glyph("rotate", "切换横竖屏", v -> {
            boolean wide = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            setRequestedOrientation(wide ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                    : ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            show();
        }), dp(56), dp(50));
        bottom.addView(buttons, FILL, WRAP);
        chrome.addView(bottom, new FrameLayout.LayoutParams(FILL, WRAP, Gravity.BOTTOM));
        setContentView(root);
        updateButtons();
    }

    private void connect() {
        if (!foreground || failed || player != null || !video.getHolder().getSurface().isValid()) return;
        finished = unseekable = false;
        actualRate = 2;
        duration = 0;
        seek.setSecondaryProgress(0);
        busy(true);
        final MediaPlayer p = new MediaPlayer();
        player = p;
        p.setOnVideoSizeChangedListener((mp, w, h) -> {
            if (player != mp) return;
            width = w;
            height = h;
            fit();
        });
        p.setOnPreparedListener(mp -> {
            if (mp != player) return;
            prepared = true;
            duration = Math.max(0, mp.getDuration());
            total.setText(duration > 0 ? clock(duration) : "--:--");
            seek.setMax(Math.max(1, duration));
            busy(false);
            if (!unseekable && resumeAt > 0 && resumeAt < duration - 1500) {
                jump(resumeAt);
                if (resumeAt > 3000 && foreground) say("从 " + clock(resumeAt) + " 继续播放");
            } else {
                lastPosition = 0;
                elapsed.setText("00:00");
                seek.setProgress(0);
            }
            if (wantsPlay) start();
            updateButtons();
        });
        p.setOnBufferingUpdateListener((mp, percent) -> {
            if (mp == player && duration > 0) seek.setSecondaryProgress((int) ((long) duration * percent / 100));
        });
        p.setOnSeekCompleteListener(mp -> {
            if (mp == player) seeking = false;
        });
        p.setOnInfoListener((mp, what, extra) -> {
            if (mp != player) return false;
            if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) busy(true);
            else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) busy(false);
            else if (what == MediaPlayer.MEDIA_INFO_NOT_SEEKABLE) {
                unseekable = true;
                seeking = false;
                updateButtons();
            } else return false;
            return true;
        });
        p.setOnCompletionListener(mp -> {
            if (mp != player) return;
            playing = wantsPlay = seeking = false;
            finished = true;
            releaseAudio();
            ui.removeCallbacks(tick);
            progress.edit().remove(progressKey).apply();
            lastPosition = duration;
            resumeAt = 0;
            elapsed.setText(clock(duration));
            seek.setProgress(duration);
            busy(false);
            updateButtons();
            show();
        });
        p.setOnErrorListener((mp, what, extra) -> {
            if (mp == player) {
                if (extra == MediaPlayer.MEDIA_ERROR_UNSUPPORTED || extra == MediaPlayer.MEDIA_ERROR_MALFORMED)
                    fail("系统无法解码这段视频，请检查视频格式或文件是否完整。");
                else fail(sourceError());
            }
            return true;
        });
        try {
            p.setAudioAttributes(focus.getAudioAttributes());
            p.setDisplay(video.getHolder());
            // Do not send HTTPS or loopback URLs through a content resolver.
            if (localStream || "https".equals(uri.getScheme())) p.setDataSource(uri.toString());
            else p.setDataSource(this, uri);
            p.prepareAsync();
        } catch (IOException | RuntimeException e) {
            fail(sourceError());
        }
    }

    private String sourceError() {
        if (localStream) return "暂时读不到视频数据。请检查下载是否暂停，或等更多分片下载后重试。";
        if ("https".equals(uri.getScheme())) return "无法播放，请检查网络、链接有效期和视频格式。需要可直接播放的视频地址。";
        return "无法读取视频，请检查文件是否完整、可访问，或改用系统支持的格式。";
    }

    private void fail(String reason) {
        dropPlayer();
        failed = true;
        spinner.setVisibility(View.GONE);
        status.setText(reason);
        retry.setVisibility(View.VISIBLE);
        panel.setVisibility(View.VISIBLE);
        show();
    }

    private final Runnable delayed = () -> {
        if (!buffering) return;
        status.setText(localStream ? "正在等待视频分片，请确认任务仍在下载。" : "加载时间较长，可以继续等待或重新加载。");
        retry.setVisibility(View.VISIBLE);
    };

    private void busy(boolean waiting) {
        buffering = waiting;
        ui.removeCallbacks(delayed);
        panel.setVisibility(waiting ? View.VISIBLE : View.GONE);
        if (waiting) {
            retry.setVisibility(View.GONE);
            spinner.setVisibility(View.VISIBLE);
            status.setText(localStream ? "正在缓冲视频分片" : "正在加载视频");
            ui.postDelayed(delayed, 20000);
        }
        show();
    }

    private void fit() {
        int maxW = root.getWidth(), maxH = root.getHeight();
        if (maxW < 1 || maxH < 1 || width < 1 || height < 1) return;
        double scale = Math.min(maxW / (double) width, maxH / (double) height);
        video.setLayoutParams(new FrameLayout.LayoutParams(Math.max(1, (int) (width * scale)),
                Math.max(1, (int) (height * scale)), Gravity.CENTER));
    }

    private void start() {
        if (!prepared || !foreground || playing || !wantsPlay) return;
        hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        if (!hasFocus) {
            wantsPlay = false;
            say("暂时无法获取音频焦点，请稍后再试");
            return;
        }
        try {
            player.start();
            playing = true;
            applyRate();
            ui.removeCallbacks(tick);
            ui.post(tick);
            updateButtons();
            show();
        } catch (IllegalStateException ex) {
            fail(sourceError());
        }
    }

    private void pause(boolean keepRequest) {
        if (!keepRequest) wantsPlay = false;
        if (playing && prepared) {
            try {
                player.pause();
                if (!dragging && !seeking) lastPosition = Math.max(0, player.getCurrentPosition());
            } catch (IllegalStateException ignored) { }
            save();
        }
        playing = false;
        releaseAudio();
        ui.removeCallbacks(tick);
        updateButtons();
        show();
    }

    private void releaseAudio() {
        if (hasFocus) audio.abandonAudioFocusRequest(focus);
        hasFocus = false;
    }

    private void jump(long ms) {
        if (!prepared || unseekable || duration < 1) return;
        int dest = (int) Math.min(duration - 1, Math.max(0, ms));
        try {
            player.seekTo(dest, MediaPlayer.SEEK_CLOSEST);
            seeking = true;
            finished = false;
            lastPosition = dest;
            elapsed.setText(clock(dest));
            seek.setProgress(dest);
            show();
        } catch (IllegalStateException ex) {
            say("这段视频暂时无法跳转");
        }
    }

    private void chooseRate() {
        if (!prepared) return;
        ui.removeCallbacks(hide);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("播放倍速").setSingleChoiceItems(LABELS, rate, (d, index) -> {
                    rate = index;
                    speed.setText(LABELS[rate]);
                    if (playing) applyRate();
                    d.dismiss();
                }).setOnDismissListener(d -> show()).show();
    }

    private void applyRate() {
        if (actualRate == rate) return;
        try {
            player.setPlaybackParams(new PlaybackParams().allowDefaults().setSpeed(RATES[rate]).setPitch(1f));
            actualRate = rate;
        } catch (RuntimeException e) {
            say("当前设备或片源不支持该倍速");
            rate = actualRate;
            speed.setText(LABELS[rate]);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!prepared || !playing || !foreground) return;
            if (!dragging && !seeking) {
                try {
                    lastPosition = Math.max(0, player.getCurrentPosition());
                } catch (IllegalStateException ignored) { return; }
                elapsed.setText(clock(lastPosition));
                seek.setProgress(lastPosition);
                if (android.os.SystemClock.elapsedRealtime() - lastSaved > 5000) save();
            }
            ui.postDelayed(this, 400);
        }
    };

    private void save() {
        if (!prepared || duration <= 0 || finished || unseekable) return;
        resumeAt = lastPosition;
        lastSaved = android.os.SystemClock.elapsedRealtime();
        if (lastPosition > 3000 && lastPosition < duration - 1500)
            progress.edit().putInt(progressKey, lastPosition).apply();
        else progress.edit().remove(progressKey).apply();
    }

    private void dropPlayer() {
        save();
        ui.removeCallbacks(tick);
        ui.removeCallbacks(delayed);
        ui.removeCallbacks(hide);
        releaseAudio();
        MediaPlayer old = player;
        player = null;
        prepared = playing = dragging = buffering = seeking = false;
        if (old != null) old.release();
        if (toggle != null) updateButtons();
    }

    private void updateButtons() {
        if (toggle == null) return;
        toggle.kind = playing ? "pause" : "play";
        toggle.setContentDescription(playing ? "暂停" : finished ? "重新播放" : "播放");
        toggle.invalidate();
        toggle.setEnabled(prepared);
        toggle.setAlpha(prepared ? 1f : .45f);
        speed.setEnabled(prepared);
        for (View b : new View[]{seek, backward, forward}) {
            b.setEnabled(prepared && !unseekable && duration > 0);
            b.setAlpha(b.isEnabled() ? 1f : .4f);
        }
        root.setKeepScreenOn(playing);
    }

    private final Runnable hide = () -> chrome.setVisibility(View.INVISIBLE);
    private void show() {
        if (chrome == null) return;
        ui.removeCallbacks(hide);
        chrome.setVisibility(View.VISIBLE);
        if (playing && !buffering && !dragging) ui.postDelayed(hide, 3500);
    }

    @Override protected void onResume() {
        super.onResume();
        if (root == null) return;
        foreground = true;
        registerReceiver(unplugged, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        connect();
        start();
    }

    @Override protected void onPause() {
        if (foreground) {
            foreground = false;
            unregisterReceiver(unplugged);
            pause(true);
        }
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean("wantsPlay", wantsPlay);
        state.putInt("position", prepared && !finished ? lastPosition : resumeAt);
        state.putInt("rate", rate);
    }

    @Override protected void onStop() {
        dropPlayer();
        super.onStop();
    }

    @Override protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override public void surfaceCreated(SurfaceHolder holder) { connect(); }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) { }
    @Override public void surfaceDestroyed(SurfaceHolder holder) { dropPlayer(); }

    private int dp(int d) { return Math.round(d * getResources().getDisplayMetrics().density); }
    private void say(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    private static String clock(int ms) {
        int sec = Math.max(0, ms / 1000);
        return sec >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60)
                : String.format(Locale.ROOT, "%02d:%02d", sec / 60, sec % 60);
    }

    private TextView label(String text, float size, int color) {
        TextView t = new TextView(this);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(color);
        t.setTextSize(size);
        t.setText(text);
        return t;
    }

    private LinearLayout row() {
        LinearLayout l = new LinearLayout(this);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private GradientDrawable pill(int color, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radius));
        return bg;
    }

    private GradientDrawable shade(boolean top) {
        return new GradientDrawable(top ? GradientDrawable.Orientation.TOP_BOTTOM
                : GradientDrawable.Orientation.BOTTOM_TOP, new int[] {0xe003070b, 0x9903070b, Color.TRANSPARENT});
    }

    /** Resolution-independent controls without a dependency on the device's emoji font. */
    private final class Glyph extends View {
        String kind;
        private final Paint pen = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        Glyph(String id, String description, OnClickListener action) {
            super(PlayerActivity.this);
            kind = id;
            setContentDescription(description);
            setOnClickListener(action);
            setFocusable(true);
        }

        @Override protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        @Override protected void onDraw(Canvas c) {
            final float s = Math.min(getWidth(), getHeight()) / 48f;
            c.save();
            c.translate(getWidth() / 2f, getHeight() / 2f);
            c.scale(s, s);
            pen.setStyle(Paint.Style.FILL);
            if (isPressed() || isFocused()) {
                pen.setColor(0x35ffffff);
                c.drawCircle(0, 0, 23, pen);
            }
            pen.setColor(WHITE);
            pen.setStrokeWidth(2);
            pen.setStrokeCap(Paint.Cap.ROUND);
            pen.setStrokeJoin(Paint.Join.ROUND);
            pen.setStyle(Paint.Style.STROKE);
            path.reset();
            switch (kind) {
                case "back":
                    path.moveTo(4, -9); path.lineTo(-5, 0); path.lineTo(4, 9);
                    c.drawPath(path, pen);
                    break;
                case "prev":
                case "next":
                    int side = kind.equals("prev") ? 1 : -1;
                    c.save();
                    c.scale(side, 1);
                    c.drawArc(-11, -10, 11, 12, -85, 305, false, pen);
                    path.moveTo(4, -14); path.lineTo(-1, -10); path.lineTo(4, -6);
                    c.drawPath(path, pen);
                    c.restore();
                    pen.setStyle(Paint.Style.FILL);
                    pen.setTextAlign(Paint.Align.CENTER);
                    pen.setTextSize(10);
                    pen.setTypeface(Typeface.DEFAULT_BOLD);
                    c.drawText("10", 0, 5, pen);
                    break;
                case "rotate":
                    c.drawRoundRect(-10, -6, 10, 6, 1.5f, 1.5f, pen);
                    path.moveTo(-4, -11); path.lineTo(4, -11); path.lineTo(1, -14);
                    path.moveTo(4, 11); path.lineTo(-4, 11); path.lineTo(-1, 14);
                    c.drawPath(path, pen);
                    break;
                default:
                    pen.setStyle(Paint.Style.FILL);
                    pen.setColor(isPressed() ? WHITE : MINT);
                    c.drawCircle(0, 0, 22, pen);
                    pen.setColor(INK);
                    if (kind.equals("play")) {
                        path.moveTo(-5, -8); path.lineTo(9, 0); path.lineTo(-5, 8); path.close();
                        c.drawPath(path, pen);
                    } else {
                        c.drawRoundRect(-6, -7, -2, 7, 1, 1, pen);
                        c.drawRoundRect(2, -7, 6, 7, 1, 1, pen);
                    }
            }
            c.restore();
        }
    }
}
