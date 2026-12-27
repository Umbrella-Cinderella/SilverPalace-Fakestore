package com.sp.launcher;

import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;

/**
 * Runs inside Shizuku's privileged (shell/root) UserService process.
 * Must avoid Android Framework APIs other than Binder/Parcel.
 */
public class ShellUserService extends Binder {
    static final int CODE_RUN = 1;
    static final int CODE_COPY = 2;
    static final int CB_LINE = 1;
    static final int CB_DONE = 2;

    @Override
    protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
        if (code == CODE_RUN) {
            String cmd = data.readString();
            IBinder cb = data.readStrongBinder();
            int exit = run(cmd, cb);
            if (reply != null) reply.writeInt(exit);
            return true;
        }
        if (code == CODE_COPY) {
            String dest = data.readString();
            ParcelFileDescriptor pfd = data.readFileDescriptor();
            boolean ok = copyFd(pfd, dest);
            if (reply != null) reply.writeInt(ok ? 0 : 1);
            return true;
        }
        return super.onTransact(code, data, reply, flags);
    }

    private static boolean copyFd(ParcelFileDescriptor pfd, String dest) {
        if (pfd == null) return false;
        try {
            File target = new File(dest);
            File parent = target.getParentFile();
            if (parent != null) parent.mkdirs();
            FileInputStream in = new FileInputStream(pfd.getFileDescriptor());
            FileOutputStream out = new FileOutputStream(target);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally {
                out.close();
            }
            target.setReadable(true, false);
            target.setWritable(true, false);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { pfd.close(); } catch (Throwable ignore) {}
        }
    }

    private static int run(String cmd, IBinder cb) {
        Process p = null;
        try {
            p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                sendLine(cb, line);
            }
            int exit = p.waitFor();
            sendDone(cb, exit);
            return exit;
        } catch (Throwable t) {
            sendLine(cb, "service error: " + t);
            sendDone(cb, -1);
            return -1;
        } finally {
            if (p != null) p.destroy();
        }
    }

    private static void sendLine(IBinder cb, String line) {
        if (cb == null) return;
        try {
            Parcel out = Parcel.obtain();
            out.writeString(line);
            cb.transact(CB_LINE, out, null, 0);
            out.recycle();
        } catch (Throwable ignore) {
        }
    }

    private static void sendDone(IBinder cb, int exit) {
        if (cb == null) return;
        try {
            Parcel out = Parcel.obtain();
            out.writeInt(exit);
            cb.transact(CB_DONE, out, null, 0);
            out.recycle();
        } catch (Throwable ignore) {
        }
    }
}
