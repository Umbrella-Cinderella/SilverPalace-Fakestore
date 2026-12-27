package com.android.vending;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;

/**
 * Launcher entry. Required on ROMs that forbid starting stopped 3rd-party apps via service bind
 * ("It is forbidden to start a 3rd process by service"): opening this Activity once clears the
 * stopped state and starts both services so game binds succeed.
 */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        startService(new Intent(this, SdtService.class));
        startService(new Intent(this, LicenseService.class));
        TextView tv = new TextView(this);
        tv.setPadding(40, 60, 40, 40);
        tv.setTextSize(17);
        tv.setText("Local Play service is running  (payload ver " + Config.version(this) + ")\n\n"
                + "You can go back to home and launch the game now.");
        setContentView(tv);
    }
}
