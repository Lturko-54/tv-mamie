package com.mamie.tvturk;

import android.app.AlarmManager;
import android.app.Application;
import android.app.PendingIntent;
import android.app.UiModeManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;

/** Redémarre l'application automatiquement en cas de plantage. */
public class App extends Application {

    /** Heure de démarrage du processus (horloge depuis l'allumage). */
    public static long startedAt = 0;

    @Override
    public void onCreate() {
        super.onCreate();
        startedAt = android.os.SystemClock.elapsedRealtime();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    if (isTv(App.this)) scheduleLaunch(App.this, 3000);
                } catch (Throwable ignored) {
                }
                android.os.Process.killProcess(android.os.Process.myPid());
                System.exit(10);
            }
        });
    }

    /** Vrai sur une box Android TV, faux sur un téléphone ou une tablette. */
    public static boolean isTv(Context ctx) {
        // mode « box TV » forcé depuis le menu caché (box Android génériques)
        if (ctx.getSharedPreferences("tv", Context.MODE_PRIVATE).getBoolean("forceTv", false)) return true;
        try {
            UiModeManager m = (UiModeManager) ctx.getSystemService(Context.UI_MODE_SERVICE);
            if (m != null && m.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) return true;
        } catch (Exception ignored) {
        }
        return ctx.getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK);
    }

    /** Programme l'ouverture de l'écran TV dans delayMs millisecondes. */
    public static void scheduleLaunch(Context ctx, long delayMs) {
        Intent i = new Intent(ctx, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent pi = PendingIntent.getActivity(ctx, 4242, i,
                PendingIntent.FLAG_UPDATE_CURRENT);
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        am.setExact(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + delayMs, pi);
    }

    public static void cancelLaunch(Context ctx) {
        Intent i = new Intent(ctx, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent pi = PendingIntent.getActivity(ctx, 4242, i,
                PendingIntent.FLAG_UPDATE_CURRENT);
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        am.cancel(pi);
    }
}
