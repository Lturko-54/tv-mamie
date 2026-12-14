package com.ali.tvturk;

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
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.view.ViewGroup;
import java.util.ArrayList;
import android.widget.TextView;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {

    // Délais (ms)
    private static final long PREPARE_TIMEOUT = 25000;
    private static final long STALL_TIMEOUT = 20000;
    private static final long WATCHDOG_EVERY = 3000;
    private static final long ZAP_DELAY = 700;
    private static final long INFO_DURATION = 5000;
    private static final long FAILED_SKIP_DURATION = 10 * 60 * 1000;
    private static final long GUARD_RELAUNCH_DELAY = 10000;
    private static final long GUARD_OFF_ADMIN = 30 * 60 * 1000;
    private static final long GUARD_OFF_UNLOCK = 60 * 60 * 1000;
    private static final long BACK_WINDOW = 3000;
    private static final long ARMED_WINDOW = 5000;

    private final Handler h = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;

    private PlayerView playerView;
    private ExoPlayer player;
    private long bufferingSince = 0;
    /** Dernière cause d'échec : 0 inconnue, 1 bloquée (pays), 2 introuvable. */
    private int lastFailKind = 0;
    private TextView info;
    private TextView status;

    private Config config;
    private long[] failedUntil;
    private int index = 0;
    private int streamIdx = 0;
    private int direction = 1;
    private int consecutiveFails = 0;
    private int gen = 0;

    private boolean started = false;
    private boolean prepared = false;
    private long prepareStart = 0;
    private long lastPos = -1;
    private long lastPosChange = 0;

    private int backCount = 0;
    private long lastBackTime = 0;
    private long armedUntil = 0;

    private boolean restarting = false;
    private boolean waiting = false;
    private boolean buffering = false;
    private static final long FROZEN_TIMEOUT = 60000;
    private boolean tv = true;
    private AlertDialog adminDialog;
    private Thread poller;
    private volatile boolean polling = false;
    private String lastSync = "jamais";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (!Licence.isActive(this)) {
            openActivation();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        tv = false; // version libre : ni verrouillage ni écran d'accueil
        buildUi();

        Licence.applyGroups(this);
        setupProfile();
        config = Config.loadLocal(this);
        Epg.refresh(this, config);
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
                    lastFailKind = 0;
                    if (index < failedUntil.length) failedUntil[index] = 0;
                }
                hideStatus();
            } else if (state == Player.STATE_ENDED) {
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
                player.seekToDefaultPosition();
                player.prepare();
                return;
            }
            Throwable c = error.getCause();
            if (c instanceof HttpDataSource.InvalidResponseCodeException) {
                int code = ((HttpDataSource.InvalidResponseCodeException) c).responseCode;
                lastFailKind = (code == 403 || code == 451) ? 1 : (code == 404 || code == 410) ? 2 : 0;
            }
            final int g = gen;
            h.post(new Runnable() {
                @Override
                public void run() {
                    if (g == gen && !waiting) onStreamFailed();
                }
            });
        }
    };

    private final Runnable showLoadingIfStillBuffering = new Runnable() {
        @Override
        public void run() {
            if (buffering && !waiting) showStatus(Msg.LOADING);
        }
    };

    private void createPlayer() {
        if (player != null) return;
        player = new ExoPlayer.Builder(this).build();
        player.addListener(playerListener);
        playerView.setPlayer(player);
    }

    private void releasePlayer() {
        if (player == null) return;
        playerView.setPlayer(null);
        player.removeListener(playerListener);
        player.release();
        player = null;
    }

    // ---------------------------------------------------------------- cycle de vie

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        recheckLicence();
        App.cancelLaunch(this);
        createPlayer();
        if (profileToChoose) {
            profileToChoose = false;
            chooseProfile();
        } else if (isInteractive()) {
            playChannel(index, true);
        }
        h.removeCallbacks(watchdog);
        h.postDelayed(watchdog, WATCHDOG_EVERY);
        startPolling();
    }

    private void openActivation() {
        startActivity(new Intent(this, ActivationActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }

    /** Revérifie le code en arrière-plan ; s'il a été désactivé, retour à l'écran de code. */
    private void recheckLicence() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                boolean revoked = Licence.recheckRevoked(MainActivity.this);
                if (!revoked && Licence.groupsChanged) {
                    Licence.groupsChanged = false;
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            reloadNow();
                        }
                    });
                }
                if (revoked) {
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            openActivation();
                        }
                    });
                }
            }
        }).start();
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
        final int target = ((i % config.channels.size()) + config.channels.size()) % config.channels.size();
        if (needsPin(target)) {
            final boolean sh = show;
            gen++;
            waiting = true;
            askPin("Chaîne protégée : " + config.channels.get(target).name, new Runnable() {
                @Override
                public void run() {
                    playChannel(target, sh);
                }
            }, new Runnable() {
                @Override
                public void run() {
                    if (needsPin(index) || index == target) {
                        int free = firstFreeChannel();
                        if (free >= 0) playChannel(free, true);
                    } else {
                        playChannel(index, true);
                    }
                }
            });
            return;
        }
        index = ((i % config.channels.size()) + config.channels.size()) % config.channels.size();
        streamIdx = 0;
        softRetries = 0;
        lastFailKind = 0;
        prefs.edit().putString("lastChannel", config.channels.get(index).name).apply();
        addRecent(config.channels.get(index).key());
        if (show) showInfo();
        playStream();
    }

    private void playStream() {
        if (!started || player == null) return;
        waiting = false;
        buffering = false;
        prepared = false;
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
        showStatus(Msg.LOADING);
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
            showStatus(Msg.NO_INTERNET);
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
        Licence.report(this, ch.name, ch.streams.get(0).url);
        consecutiveFails++;
        if (consecutiveFails >= config.channels.size()) {
            consecutiveFails = 0;
            showStatus(Msg.WAITING);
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
        showStatus(Msg.failText(lastFailKind));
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

    private int nextIndex(int dir) {
        int n = config.channels.size();
        long now = System.currentTimeMillis();
        String g = config.channels.get(index).group;
        int i = index, fallback = -1;
        for (int k = 0; k < n; k++) {
            i = ((i + dir) % n + n) % n;
            if (!config.channels.get(i).group.equals(g)) continue;
            if (needsPin(i)) continue;
            if (fallback < 0) fallback = i;
            if (failedUntil[i] < now) return i;
        }
        return fallback < 0 ? index : fallback;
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
        showStatus(Msg.LOADING);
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
        Config.Channel cur = config.channels.get(index);
        int pos = 0;
        for (int k = 0; k <= index; k++) if (config.channels.get(k).group.equals(cur.group)) pos++;
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(
                cur.group + "  ·  " + pos + "   " + (isFav(cur.key()) ? "★ " : "") + (cur.locked ? "🔒 " : "") + cur.name);
        String epg = Epg.nowNext(cur.epgId);
        if (epg != null) {
            int st = sb.length();
            sb.append('\n').append(epg);
            sb.setSpan(new android.text.style.RelativeSizeSpan(0.55f), st, sb.length(), 0);
            sb.setSpan(new android.text.style.ForegroundColorSpan(0xFFDDDDDD), st, sb.length(), 0);
        }
        info.setText(sb);
        info.setCompoundDrawablePadding(dp(16));
        info.setCompoundDrawablesWithIntrinsicBounds(null, null, null, null);
        if (cur.logo != null) {
            final String url = cur.logo;
            Logos.get(this, url, dp(72), new Logos.Callback() {
                @Override
                public void onLogo(android.graphics.drawable.Drawable d) {
                    Config.Channel now = config.channels.isEmpty() ? null : config.channels.get(index);
                    if (now != null && url.equals(now.logo) && info.getVisibility() == View.VISIBLE) {
                        info.setCompoundDrawables(d, null, null, null);
                    }
                }
            });
        }
        info.setVisibility(View.VISIBLE);
        h.removeCallbacks(hideInfo);
        h.postDelayed(hideInfo, INFO_DURATION);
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
        if (panelVisible()) {
            h.removeCallbacks(hidePanelLater);
            h.postDelayed(hidePanelLater, 60000);
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                    hidePanel();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT && chanList.hasFocus()) {
                    groupList.requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT && groupList.hasFocus()) {
                    chanList.requestFocus();
                    return true;
                }
                if ((code == KeyEvent.KEYCODE_MENU || code == KeyEvent.KEYCODE_BOOKMARK
                        || code == KeyEvent.KEYCODE_PROG_YELLOW) && chanList.hasFocus()) {
                    int pos = chanList.getSelectedItemPosition();
                    if (pos >= 0 && pos < panelChannels.size()) toggleFav(pos);
                    return true;
                }
            } else if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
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
                finish();
                return true;
            case 9999:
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
                chooseChannel();
                return true;
            case KeyEvent.KEYCODE_MENU:
                openAdmin();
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
        if (panelVisible()) return super.dispatchTouchEvent(ev);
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
                else chooseChannel();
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
        if (panelVisible()) hidePanel(); else finish();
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
                "Changer de profil"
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
                            case 8: chooseProfile(); break;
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

    private LinearLayout panel;
    private ListView groupList, chanList;
    private final List<String> groups = new ArrayList<String>();
    private final List<Integer> panelChannels = new ArrayList<Integer>();

    private boolean panelVisible() {
        return panel != null && panel.getVisibility() == View.VISIBLE;
    }

    private ArrayAdapter<String> bigAdapter(List<String> items) {
        return new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView t = (TextView) super.getView(position, convertView, parent);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
                t.setTextColor(Color.WHITE);
                return t;
            }
        };
    }

    private void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.HORIZONTAL);
        panel.setBackgroundColor(0xEE101018);
        panel.setPadding(dp(16), dp(16), dp(16), dp(16));
        groupList = new ListView(this);
        chanList = new ListView(this);
        groupList.setBackgroundColor(0x33FFFFFF);
        panel.addView(groupList, new LinearLayout.LayoutParams(dp(220), LinearLayout.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(420), LinearLayout.LayoutParams.MATCH_PARENT);
        cp.leftMargin = dp(12);
        panel.addView(chanList, cp);
        FrameLayout root = (FrameLayout) findViewById(android.R.id.content);
        root.addView(panel, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START));
        panel.setVisibility(View.GONE);

        groupList.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> a, View v, int pos, long id) {
                if (!groups.get(pos).equals(shownGroup)) fillChannels(groups.get(pos), -1);
            }
            @Override
            public void onNothingSelected(AdapterView<?> a) {
            }
        });
        groupList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> a, View v, int pos, long id) {
                if (G_PROFILE.equals(groups.get(pos))) {
                    hidePanel();
                    chooseProfile();
                    return;
                }
                if (G_SEARCH.equals(groups.get(pos))) {
                    askSearch();
                    return;
                }
                fillChannels(groups.get(pos), -1);
                chanList.requestFocus();
                chanList.setSelection(0);
            }
        });
        chanList.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override
            public boolean onItemLongClick(AdapterView<?> a, View v, int pos, long id) {
                toggleFav(pos);
                return true;
            }
        });
        chanList.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> a, View v, int pos, long id) {
                if (pos >= panelChannels.size()) {
                    if (G_SEARCH.equals(shownGroup)) askSearch();
                    return;
                }
                int idx = panelChannels.get(pos);
                hidePanel();
                failedUntil[idx] = 0;
                playChannel(idx, true);
            }
        });
    }

    private String shownGroup;

    static final String G_FAV = "★ Favoris";
    static final String G_RECENT = "⏱ Récents";
    static final String G_SEARCH = "🔍 Recherche";
    static final String G_PROFILE = "👤 Changer de profil";
    private String searchQuery = "";

    private void fillChannels(String group, int selectIdx) {
        shownGroup = group;
        panelChannels.clear();
        if (G_FAV.equals(group)) {
            for (int i = 0; i < config.channels.size(); i++) if (isFav(config.channels.get(i).key())) panelChannels.add(i);
        } else if (G_RECENT.equals(group)) {
            for (String k : recents()) {
                for (int i = 0; i < config.channels.size(); i++) {
                    if (config.channels.get(i).key().equals(k)) {
                        panelChannels.add(i);
                        break;
                    }
                }
            }
        } else if (G_SEARCH.equals(group)) {
            String q = norm(searchQuery);
            if (q.length() > 0) for (int i = 0; i < config.channels.size(); i++) {
                if (norm(config.channels.get(i).name).contains(q)) panelChannels.add(i);
            }
        } else {
            for (int i = 0; i < config.channels.size(); i++) {
                if (config.channels.get(i).group.equals(group)) panelChannels.add(i);
            }
        }
        boolean special = G_FAV.equals(group) || G_RECENT.equals(group) || G_SEARCH.equals(group);
        List<String> names = new ArrayList<String>();
        int sel = 0;
        for (int n = 0; n < panelChannels.size(); n++) {
            int i = panelChannels.get(n);
            Config.Channel c = config.channels.get(i);
            if (i == selectIdx) sel = n;
            names.add((n + 1) + "   " + (isFav(c.key()) ? "★ " : "") + c.name
                    + (special ? "   (" + c.group + ")" : ""));
        }
        if (names.isEmpty()) {
            if (G_FAV.equals(group)) names.add("Appui long sur OK (ou MENU) pour ajouter un favori");
            else if (G_SEARCH.equals(group)) names.add(searchQuery.length() == 0 ? "OK pour chercher" : "Aucun résultat");
            else names.add("Vide");
        }
        chanList.setAdapter(bigAdapter(names));
        chanList.setSelection(sel);
    }

    private static String norm(String s) {
        if (s == null) return "";
        String n = java.text.Normalizer.normalize(s.toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFD);
        return n.replaceAll("\\p{M}", "").replace('ı', 'i').trim();
    }

    private void askSearch() {
        final android.widget.EditText in = new android.widget.EditText(this);
        in.setSingleLine(true);
        in.setText(searchQuery);
        in.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        in.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        adminDialog = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Rechercher une chaîne")
                .setView(in)
                .setPositiveButton("Chercher", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        doSearch(in.getText().toString());
                    }
                })
                .setNegativeButton("Annuler", null)
                .create();
        in.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent ev) {
                doSearch(in.getText().toString());
                if (adminDialog != null) adminDialog.dismiss();
                return true;
            }
        });
        adminDialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        adminDialog.show();
    }

    private void doSearch(String q) {
        searchQuery = q == null ? "" : q.trim();
        fillChannels(G_SEARCH, -1);
        if (!panelChannels.isEmpty()) {
            chanList.requestFocus();
            chanList.setSelection(0);
        }
    }

    // favoris et récents (enregistrés sur la box)

    private java.util.Set<String> favs() {
        return new java.util.LinkedHashSet<String>(java.util.Arrays.asList(
                prefs.getString("favs" + profSuffix(), "").split("\n")));
    }

    private boolean isFav(String k) {
        return favs().contains(k);
    }

    private void toggleFav(int pos) {
        if (pos < 0 || pos >= panelChannels.size()) return;
        Config.Channel c = config.channels.get(panelChannels.get(pos));
        java.util.Set<String> f = favs();
        f.remove("");
        boolean added = !f.remove(c.key());
        if (added) f.add(c.key());
        StringBuilder sb = new StringBuilder();
        for (String x : f) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(x);
        }
        prefs.edit().putString("favs" + profSuffix(), sb.toString()).apply();
        android.widget.Toast.makeText(this, (added ? "★ Ajoutée aux favoris : " : "Retirée des favoris : ") + c.name,
                android.widget.Toast.LENGTH_SHORT).show();
        fillChannels(shownGroup, -1);
        chanList.setSelection(Math.min(pos, Math.max(0, panelChannels.size() - 1)));
    }

    private List<String> recents() {
        List<String> r = new ArrayList<String>();
        for (String x : prefs.getString("recents" + profSuffix(), "").split("\n")) if (x.length() > 0) r.add(x);
        return r;
    }

    private void addRecent(String k) {
        List<String> r = recents();
        r.remove(k);
        r.add(0, k);
        while (r.size() > 10) r.remove(r.size() - 1);
        StringBuilder sb = new StringBuilder();
        for (String x : r) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(x);
        }
        prefs.edit().putString("recents" + profSuffix(), sb.toString()).apply();
    }

    // ---------------------------------------------------------------- PIN parental et profils

    private String profile = "";
    private boolean profileToChoose = false;
    private long unlockedUntil = 0;
    private static final long UNLOCK_MS = 4L * 3600 * 1000;

    private String profSuffix() {
        return profile.length() == 0 ? "" : "_" + profile;
    }

    private boolean needsPin(int i) {
        if (i < 0 || i >= config.channels.size()) return false;
        return config.channels.get(i).locked && System.currentTimeMillis() > unlockedUntil;
    }

    private int firstFreeChannel() {
        int s = Math.max(0, config.indexOf(config.startChannel));
        if (!needsPin(s)) return s;
        for (int k = 0; k < config.channels.size(); k++) if (!needsPin(k)) return k;
        return -1;
    }

    private void askPin(String title, final Runnable ok, final Runnable cancel) {
        final android.widget.EditText in = new android.widget.EditText(this);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        in.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        in.setGravity(Gravity.CENTER);
        in.setHint("Code PIN");
        final boolean[] done = {false};
        final Runnable check = new Runnable() {
            @Override
            public void run() {
                if (done[0]) return;
                done[0] = true;
                if (in.getText().toString().trim().equals(Licence.pin(MainActivity.this))) {
                    unlockedUntil = System.currentTimeMillis() + UNLOCK_MS;
                    if (adminDialog != null) adminDialog.dismiss();
                    ok.run();
                } else {
                    android.widget.Toast.makeText(MainActivity.this, "Code PIN incorrect", android.widget.Toast.LENGTH_SHORT).show();
                    if (adminDialog != null) adminDialog.dismiss();
                    if (cancel != null) cancel.run();
                }
            }
        };
        adminDialog = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle(title)
                .setMessage("Entrez le code PIN parental")
                .setView(in)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        check.run();
                    }
                })
                .setNegativeButton("Annuler", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        done[0] = true;
                        if (cancel != null) cancel.run();
                    }
                })
                .setCancelable(false)
                .create();
        in.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent ev) {
                check.run();
                return true;
            }
        });
        adminDialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        adminDialog.show();
    }

    /** Lit les profils de la personne et applique celui enregistré sur la box. */
    private void setupProfile() {
        org.json.JSONArray ps = Licence.profiles(this);
        if (ps.length() == 0) {
            profile = "";
            Config.kidsMode = false;
            return;
        }
        String saved = prefs.getString("profile", null);
        for (int k = 0; k < ps.length(); k++) {
            org.json.JSONObject p = ps.optJSONObject(k);
            if (p != null && p.optString("nom").equals(saved)) {
                profile = saved;
                Config.kidsMode = p.optBoolean("enfant", false);
                return;
            }
        }
        org.json.JSONObject first = ps.optJSONObject(0);
        profile = first.optString("nom");
        Config.kidsMode = first.optBoolean("enfant", false);
        if (saved == null) profileToChoose = true;
        prefs.edit().putString("profile", profile).apply();
    }

    private void chooseProfile() {
        final org.json.JSONArray ps = Licence.profiles(this);
        if (ps.length() == 0) {
            android.widget.Toast.makeText(this, "Aucun profil défini", android.widget.Toast.LENGTH_SHORT).show();
            if (!prepared) playChannel(index, true);
            return;
        }
        String[] items = new String[ps.length()];
        for (int k = 0; k < ps.length(); k++) {
            org.json.JSONObject p = ps.optJSONObject(k);
            items[k] = (p.optBoolean("enfant", false) ? "🧸 " : "👤 ") + p.optString("nom")
                    + (p.optString("nom").equals(profile) ? "  ✓" : "");
        }
        adminDialog = new AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                .setTitle("Qui regarde ?")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        final org.json.JSONObject p = ps.optJSONObject(which);
                        final boolean kids = p.optBoolean("enfant", false);
                        if (Config.kidsMode && !kids && System.currentTimeMillis() > unlockedUntil) {
                            h.post(new Runnable() {
                                @Override
                                public void run() {
                                    askPin("Quitter le profil enfant", new Runnable() {
                                        @Override
                                        public void run() {
                                            switchProfile(p.optString("nom"), kids);
                                        }
                                    }, new Runnable() {
                                        @Override
                                        public void run() {
                                            if (!prepared) playChannel(index, true);
                                        }
                                    });
                                }
                            });
                        } else {
                            switchProfile(p.optString("nom"), kids);
                        }
                    }
                })
                .setOnCancelListener(new DialogInterface.OnCancelListener() {
                    @Override
                    public void onCancel(DialogInterface d) {
                        if (!prepared) playChannel(index, true);
                    }
                })
                .create();
        adminDialog.show();
    }

    private void switchProfile(String name, boolean kids) {
        profile = name;
        Config.kidsMode = kids;
        if (kids) unlockedUntil = 0;
        prefs.edit().putString("profile", name).apply();
        android.widget.Toast.makeText(this, "Profil : " + name, android.widget.Toast.LENGTH_SHORT).show();
        applyConfig(Config.loadLocal(this), true);
    }

    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    /** OK : liste des chaînes ; Gauche : liste des groupes. */
    private void chooseChannel() {
        if (panel == null) buildPanel();
        groups.clear();
        groups.add(G_FAV);
        groups.add(G_RECENT);
        groups.add(G_SEARCH);
        if (Licence.profiles(this).length() > 0) groups.add(G_PROFILE);
        for (Config.Channel c : config.channels) if (!groups.contains(c.group)) groups.add(c.group);
        String g = config.channels.get(index).group;
        groupList.setAdapter(bigAdapter(new ArrayList<String>(groups)));
        groupList.setSelection(groups.indexOf(g));
        fillChannels(g, index);
        panel.setVisibility(View.VISIBLE);
        chanList.requestFocus();
        h.removeCallbacks(hidePanelLater);
        h.postDelayed(hidePanelLater, 60000);
    }

    private final Runnable hidePanelLater = new Runnable() {
        @Override
        public void run() {
            hidePanel();
        }
    };

    private void hidePanel() {
        if (panel != null) panel.setVisibility(View.GONE);
        h.removeCallbacks(hidePanelLater);
    }

    private void showAbout() {
        StringBuilder sb = new StringBuilder();
        String version = "?";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        sb.append("Version : ").append(version).append(tv ? " (TV)" : " (téléphone)").append('\n');
        sb.append("Abonné : ").append(Licence.owner(this)).append('\n');
        if (profile.length() > 0) sb.append("Profil : ").append(profile).append(Config.kidsMode ? " (enfant)" : "").append('\n');
        sb.append("Chaînes : ").append(config.channels.size()).append('\n');
        sb.append("Dernière synchro : ").append(lastSync).append('\n');
        sb.append("Réglages : ").append(Config.REMOTE_URL).append('\n');
        long now = System.currentTimeMillis();
        StringBuilder ko = new StringBuilder();
        for (int i = 0; i < failedUntil.length; i++) {
            if (failedUntil[i] > now) ko.append(config.channels.get(i).name).append(", ");
        }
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
        if (Config.REMOTE_URL == null || Config.REMOTE_URL.length() == 0) return;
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
                    recheckLicence();
                    try {
                        Config.Channel cur = config.channels.get(index);
                        Licence.heartbeat(MainActivity.this, cur.name, appVersion());
                        Epg.refresh(MainActivity.this, config);
                    } catch (Exception ignored) {
                    }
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
        setupProfile();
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
                            applyConfig(Config.loadLocal(MainActivity.this), true);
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
        Epg.refresh(this, c);
        boolean same = config.sameChannels(c);
        String current = config.channels.get(index).name;
        Config.Channel oldCh = config.channels.get(index);
        config = c;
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
