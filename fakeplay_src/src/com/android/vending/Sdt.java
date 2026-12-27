package com.android.vending;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

/**
 * Local implementation of Play's PairIP key-transfer (SDT) endpoint.
 *
 * Game-side protocol (reversed from KeyImportActiveClient):
 *  - bind: Intent(package="com.android.vending",
 *                action="com.android.vending.securedatatransfer.IAntiTamperKeyTransferService")
 *  - transact(code=1 wrapped | code=2 unwrapped, data, reply, 0)
 *      parcel: interfaceToken, packageName, versionCode, (wrapped only) wrappingKey byte[], listener IBinder, extra int
 *  - callback to listener binder, transact(code=1):
 *      interfaceToken "com.android.vending.securedatatransfer.IAntiTamperKeyTransferResultListener"
 *      + int(1) + Bundle{ "UNWRAPPED_KEY": byte[32] }
 *  The game then imports the AES key into its OWN AndroidKeyStore (saveUnwrappedEncryptionKey)
 *  and decrypts the VM program itself. No hooking, no modified APK, no signature bypass.
 */
public final class Sdt {
    public static final String DESCRIPTOR =
            "com.android.vending.securedatatransfer.IAntiTamperKeyTransferService";
    public static final String LISTENER_DESCRIPTOR =
            "com.android.vending.securedatatransfer.IAntiTamperKeyTransferResultListener";
    private static final String TAG = "LocalPlaySDT";

    public static final class SdtBinder extends Binder {
        private final byte[] key;

        public SdtBinder(byte[] key) { this.key = key; }

        @Override public String getInterfaceDescriptor() { return DESCRIPTOR; }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == IBinder.INTERFACE_TRANSACTION) {
                if (reply != null) reply.writeString(DESCRIPTOR);
                return true;
            }
            if (code != 1 && code != 2) {
                if (reply != null) reply.writeNoException();
                return true;
            }
            try {
                IBinder listener = findListenerBinder(data);
                Log.i(TAG, "key transfer request code=" + code + " listener=" + (listener != null));
                if (reply != null) reply.writeNoException();
                if (listener == null) return true;

                Bundle b = new Bundle();
                b.putByteArray("UNWRAPPED_KEY", key);
                Parcel out = Parcel.obtain();
                Parcel inReply = Parcel.obtain();
                out.writeInterfaceToken(LISTENER_DESCRIPTOR);
                out.writeInt(1);
                b.writeToParcel(out, 0);
                try {
                    listener.transact(1, out, inReply, 0);
                } catch (RemoteException e) {
                    // Game kills its KeyImport process right after success and restarts; harmless.
                    Log.d(TAG, "listener gone after delivery (expected on process restart)");
                } finally {
                    out.recycle();
                    inReply.recycle();
                }
                return true;
            } catch (Throwable t) {
                Log.e(TAG, "SDT onTransact error", t);
                if (reply != null) reply.writeNoException();
                return true;
            }
        }

        /** Robustly locate the callback IBinder near the end of the request parcel. */
        private static IBinder findListenerBinder(Parcel data) {
            int size = data.dataSize();
            IBinder found = null;
            for (int off = 0; off + 4 <= size; off += 4) {
                try {
                    data.setDataPosition(off);
                    IBinder b = data.readStrongBinder();
                    int after = data.dataPosition();
                    if (b != null && size - after <= 12) found = b;
                } catch (Throwable ignore) {
                }
            }
            return found;
        }
    }
}
