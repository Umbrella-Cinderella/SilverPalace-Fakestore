package com.android.vending;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/** Fake Play licensing service. */
public class LicenseService extends Service {
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return new Licensing.LicBinder(Config.jws(this));
    }
}
