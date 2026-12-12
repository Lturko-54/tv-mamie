package com.mamie.tvturk;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Lance la TV au démarrage de la box et après une mise à jour de l'application. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (App.isTv(context)) App.scheduleLaunch(context, 4000);
    }
}
