package com.android.vending;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import android.util.Base64;

/** Fake Play key-transfer service. */
public class SdtService extends Service {
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return new Sdt.SdtBinder(Base64.decode(Config.keyB64(this), Base64.DEFAULT));
    }
}
