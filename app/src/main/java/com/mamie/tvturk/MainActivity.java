package com.mamie.tvturk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.VideoSize;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {

    // Délais (ms)
    private static final long PREPARE_TIMEOUT = 30000;
    private static final long STALL_TIMEOUT = 30000;
    private static final long FROZEN_TIMEOUT = 60000;
    private static final long WATCHDOG_EVERY = 3000;
    private static final long ZAP_DELAY = 700;
    private static final long INFO_DURATION = 5000;
    private static final long FAILED_SKIP_DURATION = 10 * 60 * 1000;
    private static final long GUARD_RELAUNCH_DELAY = 10000;
    private static final long GUARD_OFF_ADMIN = 30 * 60 * 1000;
    private static final long GUARD_OFF_UNLOCK = 60 * 60 * 1000;
    private static final long BACK_WINDOW = 3000;
    private static final long ARMED_WINDOW = 5000;
    /** Qualité minimale : jamais en dessous de 720p quand la chaîne le permet. */
    private static final int MIN_HEIGHT = 720;
    /** Redémarrage de nuit, entre 4 h 00 et 4 h 10. */
    private static final int NIGHTLY_HOUR = 4;

    private final Handler h = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;

    private PlayerView playerView;
    private ExoPlayer player;
    private TextView info;
    private TextView status;
    private TextView quality;

    private Config config;
    private long[] failedUntil;
    private int index = 0;
    private int streamIdx = 0;
    private int direction = 1;
    private int consecutiveFails = 0;
    private int gen = 0;

    private boolean started = false;
    /** Vrai dès que la chaîne en cours a affiché une première image. */
    private boolean prepared = false;
    private long prepareStart = 0;
    private long lastPos = -1;
    private long lastPosChange = 0;
    private boolean buffering = false;
    private long bufferingSince = 0;
    private int curHeight = 0;
    /** Vrai pendant une attente volontaire (message, pause avant nouvel essai) : le chien de garde ne fait rien. */
    private boolean waiting = false;

    private int backCount = 0;
    private long lastBackTime = 0;
    private long armedUntil = 0;

    private boolean restarting = false;
    private boolean tv = true;
    private AlertDialog adminDialog;
    private Thread poller;
    private volatile boolean polling = false;
    private String lastSync = "jamais";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        tv = App.isTv(this);
        if (tv) enableHomeAlias();
        buildUi();

        config = Config.loadLocal(this);
        failedUntil = new long[config.channels.size()];
        int saved = config.indexOf(prefs.getString("lastChannel", null));
        if (saved < 0) saved = config.indexOf(config.startChannel);
        index = Math.max(0, saved);
    }

    /** Rend l'application disponible comme écran d'accueil (box TV seulement). */
    private void enableHomeAlias() {
        try {
            ComponentName alias = new ComponentName(this, getPackageName() + ".HomeAlias");
            PackageManager pm = getPackageManager();
            if (pm.getComponentEnabledSetting(alias) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                pm.setComponentEnabledSetting(alias, PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP);
            }
        } catch (Exception ignored) {
        }
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        playerView = new PlayerView(this);
        playerView.setUseController(false);
        playerView.setFocusable(false);
        playerView.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT);
        playerView.setShutterBackgroundColor(Color.BLACK);
        playerView.setKeepContentOnPlayerReset(true);
        root.addView(playerView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        info = new TextView(this);
        info.setTextColor(Color.WHITE);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40);
        info.setShadowLayer(6, 2, 2, Color.BLACK);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xCC000000);
        bg.setCornerRadius(dp(16));
        info.setBackground(bg);
        info.setPadding(dp(28), dp(16), dp(28), dp(16));
        info.setVisibility(View.GONE);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        ip.setMargins(dp(40), dp(30), dp(40), dp(30));
        root.addView(info, ip);

        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34);
        status.setGravity(Gravity.CENTER);
        status.setShadowLayer(6, 2, 2, Color.BLACK);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(0xAA000000);
        sbg.setCornerRadius(dp(16));
        status.setBackground(sbg);
        status.setPadding(dp(32), dp(20), dp(32), dp(20));
        status.setVisibility(View.GONE);
        root.addView(status, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        quality = new TextView(this);
        quality.setTextColor(Color.WHITE);
        quality.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        quality.setShadowLayer(3, 1, 1, Color.BLACK);
        quality.setAlpha(0.8f);
        quality.setVisibility(View.GONE);
        FrameLayout.LayoutParams qp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        qp.setMargins(dp(24), dp(16), dp(24), dp(16));
        root.addView(quality, qp);

        setContentView(root);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    // ---------------------------------------------------------------- lecteur ExoPlayer

    private final Player.Listener playerListener = new Player.Listener() {
        @Override
        public void onPlaybackStateChanged(int state) {
            if (state == Player.STATE_BUFFERING) {
                if (!buffering) bufferingSince = System.currentTimeMillis();
                buffering = true;
                if (prepared) h.postDelayed(showLoadingIfStillBuffering, 1500);
            } else if (state == Player.STATE_READY) {
                buffering = false;
                h.removeCallbacks(showLoadingIfStillBuffering);
                lastPosChange = System.currentTimeMillis();
                if (!prepared) {
                    prepared = true;
                    consecutiveFails = 0;
                    if (index < failedUntil.length) failedUntil[index] = 0;
                }
                hideStatus();
            } else if (state == Player.STATE_ENDED) {
                // un direct ne doit pas « finir » : on relance
                final int g = gen;
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (g == gen && !waiting) playStream();
                    }
                });
            }
        }

        @Override
        public void onPlayerError(PlaybackException error) {
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && player != null) {
                // retard sur le direct : on revient simplement au direct
                player.seekToDefaultPosition();
                player.prepare();
                return;
            }
            final int g = gen;
            h.post(new Runnable() {
                @Override
                public void run() {
                    if (g == gen && !waiting) onStreamFailed();
                }
            });
        }

        @Override
        public void onVideoSizeChanged(VideoSize videoSize) {
            if (videoSize.height > 0 && videoSize.height != curHeight) {
                curHeight = videoSize.height;
                showQuality(curHeight);
            }
        }
    };

    private final Runnable showLoadingIfStillBuffering = new Runnable() {
        @Override
        public void run() {
            if (buffering && !waiting) showStatus("Yükleniyor…");
        }
    };

    private void createPlayer() {
        if (player != null) return;
        player = new ExoPlayer.Builder(this).build();
        player.addListener(playerListener);
        playerView.setPlayer(player);
        applyTrackLimits();
    }

    private void releasePlayer() {
        if (player == null) return;
        playerView.setPlayer(null);
        player.removeListener(playerListener);
        player.release();
        player = null;
    }

    /** Qualité entre 720p (si possible) et maxHeight de config.json (1080p par défaut). */
    private void applyTrackLimits() {
        if (player == null || config == null) return;
        int max = config.maxHeight;
        TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon();
        if (max > 0) b.setMaxVideoSize(Integer.MAX_VALUE, max);
        else b.clearVideoSizeConstraints();
        b.setMinVideoSize(0, max > 0 ? Math.min(MIN_HEIGHT, max) : MIN_HEIGHT);
        player.setTrackSelectionParameters(b.build());
    }

    // ---------------------------------------------------------------- cycle de vie

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        App.cancelLaunch(this);
        // de retour dans l'application : le verrouillage reprend tout de suite
        prefs.edit().putLong("guardOffUntil", 0).apply();
        createPlayer();
        if (isInteractive()) {
            playChannel(index, true);
        }
        h.removeCallbacks(watchdog);
        h.postDelayed(watchdog, WATCHDOG_EVERY);
        startPolling();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (started && player != null && prepared && !player.isPlaying() && !waiting) playStream();
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        gen++;
        h.removeCallbacksAndMessages(null);
        stopPolling();
        releasePlayer();
        prepared = false;
        if (adminDialog != null && adminDialog.isShowing()) adminDialog.dismiss();
        // Retour automatique sur la TV si l'application a été quittée par erreur
        if (tv && !restarting && System.currentTimeMillis() > prefs.getLong("guardOffUntil", 0) && isInteractive()) {
            App.scheduleLaunch(this, GUARD_RELAUNCH_DELAY);
        }
    }

    private boolean isInteractive() {
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        return pm == null || pm.isInteractive();
    }

    // ---------------------------------------------------------------- lecture

    private final Runnable zapRunnable = new Runnable() {
        @Override
        public void run() {
            playChannel(index, true);
        }
    };

    private void playChannel(int i, boolean show) {
        if (config.channels.isEmpty()) return;
        index = ((i % config.channels.size()) + config.channels.size()) % config.channels.size();
        streamIdx = 0;
        softRetries = 0;
        prefs.edit().putString("lastChannel", config.channels.get(index).name).apply();
        if (show) showInfo();
        playStream();
    }

    private void playStream() {
        if (!started || player == null) return;
        waiting = false;
        buffering = false;
        prepared = false;
        curHeight = 0;
        gen++;
        h.removeCallbacks(zapRunnable);
        h.removeCallbacks(showLoadingIfStillBuffering);
        Config.Channel ch = config.channels.get(index);
        if (streamIdx >= ch.streams.size()) streamIdx = 0;
        Config.Stream s = ch.streams.get(streamIdx);

        DefaultHttpDataSource.Factory ds = new DefaultHttpDataSource.Factory()
                .setUserAgent(s.userAgent != null && s.userAgent.length() > 0 ? s.userAgent : Config.DEFAULT_UA)
                .setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(10000)
                .setReadTimeoutMs(15000);
        if (s.referer != null && s.referer.length() > 0) {
            Map<String, String> headers = new HashMap<String, String>();
            headers.put("Referer", s.referer);
            ds.setDefaultRequestProperties(headers);
        }
        MediaItem.Builder item = new MediaItem.Builder().setUri(s.url);
        if (s.url.toLowerCase(Locale.ROOT).contains(".m3u8")) item.setMimeType(MimeTypes.APPLICATION_M3U8);

        prepareStart = System.currentTimeMillis();
        lastPos = -1;
        lastPosChange = prepareStart;
        showStatus("Yükleniyor…");
        try {
            player.stop();
            player.setMediaSource(new DefaultMediaSourceFactory(ds).createMediaSource(item.build()));
            player.setPlayWhenReady(true);
            player.prepare();
        } catch (Exception e) {
            final int g = gen;
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (g == gen) onStreamFailed();
                }
            }, 1000);
        }
    }

    private void onStreamFailed() {
        if (!started) return;
        gen++;
        try {
            if (player != null) player.stop();
        } catch (Exception ignored) {
        }
        prepared = false;
        Config.Channel ch = config.channels.get(index);
        streamIdx++;
        if (streamIdx < ch.streams.size()) {
            playStream();
            return;
        }
        final int g = gen;
        waiting = true;
        if (!isNetworkConnected()) {
            showStatus("İnternet bağlantısı bekleniyor…");
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (g == gen) {
                        streamIdx = 0;
                        playStream();
                    }
                }
            }, 15000);
            return;
        }
        failedUntil[index] = System.currentTimeMillis() + FAILED_SKIP_DURATION;
        consecutiveFails++;
        if (consecutiveFails >= config.channels.size()) {
            consecutiveFails = 0;
            showStatus("Yayın bekleniyor…");
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (g == gen) {
                        for (int k = 0; k < failedUntil.length; k++) failedUntil[k] = 0;
                        streamIdx = 0;
                        playStream();
                    }
                }
            }, 30000);
            return;
        }
        showStatus("Bu kanal şu an yayında değil.\nSonraki kanala geçiliyor…");
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (g == gen) playChannel(nextIndex(direction), true);
            }
        }, 4000);
    }

    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!started) return;
            h.postDelayed(this, WATCHDOG_EVERY);
            checkNightlyRestart();
            if (waiting || player == null) return; // attente volontaire en cours : ne pas la casser
            long now = System.currentTimeMillis();
            if (!prepared) {
                if (now - prepareStart > PREPARE_TIMEOUT) onStreamFailed();
                return;
            }
            if (buffering) {
                if (now - bufferingSince > STALL_TIMEOUT) {
                    bufferingSince = now;
                    onStreamFailedSoft();
                }
                return;
            }
            long pos = player.getCurrentPosition();
            if (pos != lastPos) {
                lastPos = pos;
                lastPosChange = now;
            } else if (now - lastPosChange > FROZEN_TIMEOUT) {
                lastPosChange = now;
                onStreamFailedSoft();
            }
        }
    };

    /** Flux figé : on réessaie d'abord le même lien avant de passer au suivant. */
    private int softRetries = 0;

    private void onStreamFailedSoft() {
        if (softRetries < 1) {
            softRetries++;
            playStream();
        } else {
            softRetries = 0;
            onStreamFailed();
        }
    }

    /** Redémarre l'application une fois par nuit (box qui tourne 24h/24). */
    private void checkNightlyRestart() {
        if (!tv || restarting) return;
        Calendar c = Calendar.getInstance();
        if (c.get(Calendar.HOUR_OF_DAY) != NIGHTLY_HOUR || c.get(Calendar.MINUTE) >= 10) return;
        if (SystemClock.elapsedRealtime() - App.startedAt < 60 * 60 * 1000L) return;
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(c.getTime());
        if (today.equals(prefs.getString("nightly", ""))) return;
        prefs.edit().putString("nightly", today).commit();
        restartApp();
    }

    private int nextIndex(int dir) {
        int n = config.channels.size();
        long now = System.currentTimeMillis();
        int i = index;
        for (int k = 0; k < n; k++) {
            i = ((i + dir) % n + n) % n;
            if (failedUntil[i] < now) return i;
        }
        return ((index + dir) % n + n) % n;
    }

    private void zap(int dir) {
        direction = dir;
        consecutiveFails = 0;
        softRetries = 0;
        gen++;
        index = nextIndex(dir);
        streamIdx = 0;
        waiting = true;
        prefs.edit().putString("lastChannel", config.channels.get(index).name).apply();
        showInfo();
        showStatus("Yükleniyor…");
        h.removeCallbacks(zapRunnable);
        h.postDelayed(zapRunnable, ZAP_DELAY);
    }

    private boolean isNetworkConnected() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.isConnected();
        } catch (Exception e) {
            return true;
        }
    }

    // ---------------------------------------------------------------- affichage

    private final Runnable hideInfo = new Runnable() {
        @Override
        public void run() {
            info.setVisibility(View.GONE);
        }
    };

    private void showInfo() {
        if (config.channels.isEmpty()) return;
        info.setText((index + 1) + "   " + config.channels.get(index).name);
        info.setVisibility(View.VISIBLE);
        h.removeCallbacks(hideInfo);
        h.postDelayed(hideInfo, INFO_DURATION);
    }

    private final Runnable hideQuality = new Runnable() {
        @Override
        public void run() {
            quality.setVisibility(View.GONE);
        }
    };

    /** Affiche la qualité réelle de l'image en bas à droite pendant 3 secondes. */
    private void showQuality(int hgt) {
        if (hgt <= 0) return;
        quality.setText(hgt + "p");
        quality.setVisibility(View.VISIBLE);
        h.removeCallbacks(hideQuality);
        h.postDelayed(hideQuality, 3000);
    }

    private void showStatus(String text) {
        status.setText(text);
        status.setVisibility(View.VISIBLE);
    }

    private void hideStatus() {
        status.setVisibility(View.GONE);
    }

    // ---------------------------------------------------------------- télécommande

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        switch (code) {
            case KeyEvent.KEYCODE_VOLUME_UP:
            case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_MUTE:
            case KeyEvent.KEYCODE_POWER:
            case KeyEvent.KEYCODE_SLEEP:
            case KeyEvent.KEYCODE_WAKEUP:
                return super.dispatchKeyEvent(e);
        }
        if (adminDialog != null && adminDialog.isShowing()) return super.dispatchKeyEvent(e);
        if (e.getAction() != KeyEvent.ACTION_DOWN) return true;
        if (e.getRepeatCount() > 0) return true; // touche maintenue : ignorée

        long now = System.currentTimeMillis();
        if (code != KeyEvent.KEYCODE_BACK && code != KeyEvent.KEYCODE_ESCAPE
                && code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER
                && code != KeyEvent.KEYCODE_NUMPAD_ENTER) {
            backCount = 0;
            armedUntil = 0;
        }

        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_PAGE_UP:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                zap(1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_PAGE_DOWN:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                zap(-1);
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
                if (now - lastBackTime > BACK_WINDOW) backCount = 0;
                backCount++;
                lastBackTime = now;
                if (backCount >= 5) {
                    armedUntil = now + ARMED_WINDOW;
                    backCount = 0;
                }
                showInfo();
                return true;
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (now < armedUntil) {
                    armedUntil = 0;
                    backCount = 0;
                    openAdmin();
                } else {
                    backCount = 0;
                    showInfo();
                }
                return true;
            default:
                showInfo();
                return true;
        }
    }

    // ---------------------------------------------------------------- écran tactile (test sur téléphone)

    private float downX, downY;
    private boolean longFired = false;
    private final Runnable longPress = new Runnable() {
        @Override
        public void run() {
            longFired = true;
            openAdmin();
        }
    };

    /** Glisser vers le haut : chaîne suivante ; vers le bas : précédente ; toucher : nom ; appui de 3 s : menu. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                longFired = false;
                h.removeCallbacks(longPress);
                h.postDelayed(longPress, 3000);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (Math.abs(ev.getX() - downX) > dp(30) || Math.abs(ev.getY() - downY) > dp(30)) {
                    h.removeCallbacks(longPress);
                }
                return true;
            case MotionEvent.ACTION_UP:
                h.removeCallbacks(longPress);
                if (longFired) return true;
                float dy = ev.getY() - downY;
                if (dy < -dp(60)) zap(1);
                else if (dy > dp(60)) zap(-1);
                else showInfo();
                return true;
            case MotionEvent.ACTION_CANCEL:
                h.removeCallbacks(longPress);
                return true;
            default:
                return true;
        }
    }

    @Override
    public void onBackPressed() {
        // jamais de sortie par Retour
    }

    // ---------------------------------------------------------------- menu caché

    private void openAdmin() {
        final String[] items = {
                "Fermer ce menu",
                "Choisir une chaîne",
                "Recharger la liste depuis Internet",
                "Redémarrer l'application",
                "Ouvrir les paramètres Android (30 min)",
                "Ouvrir l'accueil Android TV (30 min)",
                "Revenir à la liste intégrée",
                "Infos",
                prefs.getBoolean("forceTv", false) ? "Mode box TV forcé : ACTIVÉ (désactiver)" : "Mode box TV forcé : désactivé (activer)"
        };
        adminDialog = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Menu Türk TV")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        switch (which) {
                            case 1: chooseChannel(); break;
                            case 2: reloadNow(); break;
                            case 3: restartApp(); break;
                            case 4: leaveTo(new Intent(Settings.ACTION_SETTINGS)); break;
                            case 5: openTvHome(); break;
                            case 6:
                                Config.clearLocal(MainActivity.this);
                                applyConfig(Config.loadLocal(MainActivity.this), true);
                                break;
                            case 7: showAbout(); break;
                            case 8: toggleForceTv(); break;
                            default: break;
                        }
                    }
                })
                .create();
        adminDialog.show();
        final AlertDialog shown = adminDialog;
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (shown.isShowing()) shown.dismiss();
            }
        }, 60000);
    }

    private void chooseChannel() {
        String[] names = new String[config.channels.size()];
        for (int i = 0; i < names.length; i++) names[i] = (i + 1) + "  " + config.channels.get(i).name;
        adminDialog = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Chaîne")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        failedUntil[which] = 0;
                        playChannel(which, true);
                    }
                }).create();
        adminDialog.show();
    }

    /** Active ou désactive le mode « box TV » sur une box Android générique. */
    private void toggleForceTv() {
        boolean on = !prefs.getBoolean("forceTv", false);
        prefs.edit().putBoolean("forceTv", on).commit();
        tv = App.isTv(this);
        try {
            ComponentName alias = new ComponentName(this, getPackageName() + ".HomeAlias");
            getPackageManager().setComponentEnabledSetting(alias,
                    tv ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP);
        } catch (Exception ignored) {
        }
        adminDialog = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Mode box TV")
                .setMessage(on
                        ? "Activé : lancement au démarrage et retour automatique.\nAppuyez sur Accueil, choisissez « Türk TV » puis « Toujours »."
                        : (tv ? "Désactivé, mais cet appareil est reconnu comme box TV : rien ne change."
                              : "Désactivé : fonctionnement normal, sans verrouillage."))
                .setPositiveButton("OK", null)
                .create();
        adminDialog.show();
    }

    private void showAbout() {
        StringBuilder sb = new StringBuilder();
        String version = "?";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        sb.append("Version : ").append(version).append(tv ? " (TV)" : " (téléphone)").append('\n');
        sb.append("Chaînes : ").append(config.channels.size()).append('\n');
        sb.append("Dernière synchro : ").append(lastSync).append('\n');
        sb.append("Réglages : ").append(Config.REMOTE_URL).append('\n');
        long now = System.currentTimeMillis();
        StringBuilder ko = new StringBuilder();
        for (int i = 0; i < failedUntil.length; i++) {
            if (failedUntil[i] > now) ko.append(config.channels.get(i).name).append(", ");
        }
        sb.append("Qualité : ").append(curHeight > 0 ? curHeight + "p" : "?")
                .append(" (max ").append(config.maxHeight > 0 ? config.maxHeight + "p" : "auto")
                .append(", min ").append(MIN_HEIGHT).append("p)\n");
        sb.append("En panne : ").append(ko.length() == 0 ? "aucune" : ko.substring(0, ko.length() - 2));
        adminDialog = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Infos")
                .setMessage(sb.toString())
                .setPositiveButton("OK", null)
                .create();
        adminDialog.show();
    }

    private void leaveTo(Intent intent) {
        prefs.edit().putLong("guardOffUntil", System.currentTimeMillis() + GUARD_OFF_ADMIN).apply();
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            prefs.edit().putLong("guardOffUntil", 0).apply();
        }
    }

    private void openTvHome() {
        Intent home = new Intent(Intent.ACTION_MAIN);
        home.addCategory(Intent.CATEGORY_HOME);
        List<ResolveInfo> list = getPackageManager().queryIntentActivities(home, 0);
        for (ResolveInfo ri : list) {
            if (!getPackageName().equals(ri.activityInfo.packageName)) {
                Intent i = new Intent(Intent.ACTION_MAIN);
                i.addCategory(Intent.CATEGORY_HOME);
                i.setComponent(new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name));
                leaveTo(i);
                return;
            }
        }
        leaveTo(new Intent(Settings.ACTION_SETTINGS));
    }

    private void restartApp() {
        restarting = true;
        App.scheduleLaunch(this, 1500);
        finish();
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(0);
            }
        }, 300);
    }

    // ---------------------------------------------------------------- réglages à distance

    private void startPolling() {
        stopPolling();
        polling = true;
        poller = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(5000);
                } catch (InterruptedException e) {
                    return;
                }
                while (polling) {
                    try {
                        final Config c = Config.fetchRemote();
                        Config.saveLocal(MainActivity.this, c);
                        h.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!polling) return;
                                lastSync = new SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE).format(new Date()) + " OK";
                                onRemoteConfig(c);
                            }
                        });
                    } catch (final Exception e) {
                        h.post(new Runnable() {
                            @Override
                            public void run() {
                                lastSync = new SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE).format(new Date())
                                        + " échec (" + e.getMessage() + ")";
                            }
                        });
                    } catch (Throwable ignored) {
                    }
                    try {
                        Thread.sleep(config.checkMinutes * 60000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "config-poller");
        poller.setDaemon(true);
        poller.start();
    }

    private void stopPolling() {
        polling = false;
        if (poller != null) poller.interrupt();
        poller = null;
    }

    private void reloadNow() {
        showStatus("Mise à jour…");
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final Config c = Config.fetchRemote();
                    Config.saveLocal(MainActivity.this, c);
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            applyConfig(c, true);
                        }
                    });
                } catch (Exception e) {
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            applyConfig(config, true);
                        }
                    });
                }
            }
        }).start();
    }

    private void onRemoteConfig(Config c) {
        applyConfig(c, false);
        long last = prefs.getLong("commandId", -1);
        if (last == -1) {
            // premier contact : on mémorise la commande sans l'exécuter
            prefs.edit().putLong("commandId", c.commandId).commit();
            return;
        }
        if (c.commandId > last) {
            prefs.edit().putLong("commandId", c.commandId).commit();
            String a = c.commandAction == null ? "none" : c.commandAction.toLowerCase(Locale.ROOT).trim();
            if (a.equals("reload")) {
                applyConfig(c, true);
            } else if (a.equals("restart")) {
                restartApp();
            } else if (a.equals("play")) {
                int i = config.indexOf(c.commandChannel);
                if (i >= 0) {
                    failedUntil[i] = 0;
                    playChannel(i, true);
                }
            } else if (a.equals("unlock")) {
                prefs.edit().putLong("guardOffUntil", System.currentTimeMillis() + GUARD_OFF_UNLOCK).apply();
                openAdmin();
            }
        }
    }

    /** Applique une nouvelle liste ; force=true relance la lecture même si rien n'a changé. */
    private void applyConfig(Config c, boolean force) {
        boolean same = config.sameChannels(c);
        String current = config.channels.get(index).name;
        Config.Channel oldCh = config.channels.get(index);
        config = c;
        applyTrackLimits();
        if (!same) failedUntil = new long[config.channels.size()];
        if (!same || force) {
            if (force) for (int k = 0; k < failedUntil.length; k++) failedUntil[k] = 0;
            int i = config.indexOf(current);
            boolean streamsChanged = i < 0 || !sameStreams(oldCh, config.channels.get(i));
            if (i < 0) i = Math.max(0, config.indexOf(config.startChannel));
            index = i;
            if (force || streamsChanged || !prepared) {
                playChannel(index, true);
            }
        }
    }

    private static boolean sameStreams(Config.Channel a, Config.Channel b) {
        if (a.streams.size() != b.streams.size()) return false;
        for (int j = 0; j < a.streams.size(); j++) {
            if (!a.streams.get(j).url.equals(b.streams.get(j).url)) return false;
        }
        return true;
    }
}
