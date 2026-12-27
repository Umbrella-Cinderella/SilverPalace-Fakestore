package com.android.vending;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.Charset;

/**
 * Resolves key/JWS at runtime so one prebuilt fake Play APK works for any payload version.
 * Priority:
 *   1) /data/local/tmp/sp_launcher/payload.json  (written by SPLauncher Android app via root)
 *   2) <externalFilesDir>/payload.json
 *   3) compiled Payload constants (embedded default for this version)
 */
final class Config {
    private static final String TAG = "LocalPlay";
    private static final String SHARED_PATH = "/data/local/tmp/sp_launcher/payload.json";
    private static final String SHELL_PATH = "/data/local/tmp/sp_launcher_payload.json";
    private static final String REL_PATH = "payload.json";

    static String keyB64(Context ctx) {
        return read(ctx, "key_b64", Payload.KEY_B64);
    }

    static String jws(Context ctx) {
        return read(ctx, "jws", Payload.JWS);
    }

    static String version(Context ctx) {
        return read(ctx, "ver", "53");
    }

    private static String read(Context ctx, String key, String fallback) {
        File shared = new File(SHARED_PATH);
        String v = tryRead(shared, key);
        if (v != null) return v;
        File shell = new File(SHELL_PATH);
        v = tryRead(shell, key);
        if (v != null) return v;
        File ext = new File(ctx.getExternalFilesDir(null), REL_PATH);
        v = tryRead(ext, key);
        if (v != null) return v;
        return fallback;
    }

    private static String tryRead(File f, String key) {
        try {
            if (f.exists() && f.canRead()) {
                byte[] raw = readAll(f);
                String val = new JSONObject(new String(raw, Charset.forName("UTF-8"))).optString(key, null);
                if (val != null && !val.isEmpty() && !val.startsWith("在这里")) return val;
            }
        } catch (Throwable t) {
            Log.w(TAG, "failed reading " + f + ": " + t);
        }
        return null;
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } finally {
            in.close();
        }
    }
}
