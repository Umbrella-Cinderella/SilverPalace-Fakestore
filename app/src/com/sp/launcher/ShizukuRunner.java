package com.sp.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import rikka.shizuku.Shizuku;

/** Shizuku backend: runs commands in the privileged UserService process. */
final class ShizukuRunner implements RootShell.Runner {
    private final Context ctx;
    private volatile IBinder service;
    private volatile int uid = 2000;
    private final CountDownLatch connected = new CountDownLatch(1);

    ShizukuRunner(Context ctx) {
        this.ctx = ctx;
        bind();
    }

    private void bind() {
        Shizuku.UserServiceArgs args = new Shizuku.UserServiceArgs(
                new ComponentName(ctx, ShellUserService.class))
                .daemon(false)
                .tag("sp-shell-" + ctx.getPackageName())
                .processNameSuffix("sp");
        Shizuku.bindUserService(args, new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                service = binder;
                try { uid = Shizuku.getUid(); } catch (Throwable ignore) {}
                connected.countDown();
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                service = null;
            }
        });
    }

    static boolean ready() {
        try {
            return Shizuku.pingBinder()
                    && Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override public String name() { return uid == 0 ? "Shizuku(root)" : "Shizuku(ADB)"; }
    @Override public int uid() { return uid; }

    @Override
    public RootShell.Result exec(String cmd, boolean log, RootShell.Logger logger) {
        try {
            connected.await(8, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
            Thread.currentThread().interrupt();
        }
        IBinder svc = service;
        if (svc == null) return new RootShell.Result(false, "Shizuku UserService 未连接");

        final StringBuilder all = new StringBuilder();
        final int[] exit = {-1};
        final CountDownLatch done = new CountDownLatch(1);
        IBinder cb = new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                if (code == ShellUserService.CB_LINE) {
                    String line = data.readString();
                    all.append(line).append('\n');
                    if (log && logger != null) logger.log(line);
                    return true;
                }
                if (code == ShellUserService.CB_DONE) {
                    exit[0] = data.readInt();
                    done.countDown();
                    return true;
                }
                return false;
            }
        };
        try {
            Parcel data = Parcel.obtain();
            try {
                data.writeString(cmd);
                data.writeStrongBinder(cb);
                svc.transact(ShellUserService.CODE_RUN, data, null, 0);
            } finally {
                data.recycle();
            }
            done.await(5, TimeUnit.SECONDS);
        } catch (Throwable t) {
            String msg = "Shizuku exec failed: " + t;
            if (log && logger != null) logger.log(msg);
            return new RootShell.Result(false, msg);
        }
        return new RootShell.Result(exit[0] == 0, all.toString());
    }

    @Override
    public RootShell.Result copyFile(File local, String remotePath, RootShell.Logger logger) {
        if (!local.exists()) return new RootShell.Result(false, "local missing: " + local);
        try {
            connected.await(8, TimeUnit.SECONDS);
        } catch (InterruptedException ignore) {
            Thread.currentThread().interrupt();
        }
        IBinder svc = service;
        if (svc == null) return new RootShell.Result(false, "Shizuku UserService 未连接");
        ParcelFileDescriptor pfd = null;
        try {
            pfd = ParcelFileDescriptor.open(local, ParcelFileDescriptor.MODE_READ_ONLY);
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeString(remotePath);
                data.writeFileDescriptor(pfd.getFileDescriptor());
                svc.transact(ShellUserService.CODE_COPY, data, reply, 0);
                int rc = reply.readInt();
                return new RootShell.Result(rc == 0, rc == 0 ? "ok" : "copy failed");
            } finally {
                data.recycle();
                reply.recycle();
            }
        } catch (Throwable t) {
            return new RootShell.Result(false, "Shizuku copy failed: " + t);
        } finally {
            if (pfd != null) try { pfd.close(); } catch (Throwable ignore) {}
        }
    }
}
