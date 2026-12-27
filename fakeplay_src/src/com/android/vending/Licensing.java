package com.android.vending;

import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;

/**
 * Local implementation of Play's ILicensingService (V2) endpoint for PairIP LicenseClient.
 *
 * Protocol (reversed from LicenseClient):
 *  - bind: Intent(package="com.android.vending",
 *                action="com.android.vending.licensing.ILicensingService")
 *  - transact(code=2, data, reply, 0): interfaceToken, packageName, listener IBinder, extras Bundle
 *  - callback to listener binder, transact(code=1):
 *      interfaceToken "com.android.vending.licensing.ILicenseV2ResultListener"
 *      + int(0 response code LICENSED) + int(1) + Bundle{ "LICENSE_DATA": jws }
 *  LicenseResponseHelper.validateResponse() verifies the RS256 signature with Google's embedded public key.
 *  The JWS contains only iat / packageName / appSpecificUserId (no nonce, no expiry) and is replayable.
 */
public final class Licensing {
    public static final String DESCRIPTOR = "com.android.vending.licensing.ILicensingService";
    public static final String CALLBACK_DESCRIPTOR = "com.android.vending.licensing.ILicenseV2ResultListener";
    private static final String TAG = "LocalPlayLicense";

    public static final class LicBinder extends Binder {
        private final String jws;

        public LicBinder(String jws) { this.jws = jws; }

        @Override public String getInterfaceDescriptor() { return DESCRIPTOR; }

        @Override
        protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
            if (code == IBinder.INTERFACE_TRANSACTION) {
                if (reply != null) reply.writeString(DESCRIPTOR);
                return true;
            }
            if (code != 2) {
                if (reply != null) reply.writeNoException();
                return true;
            }
            try {
                IBinder cb = findCallbackBinder(data);
                Log.i(TAG, "license request; replying with payload JWS (cb=" + (cb != null) + ")");
                if (reply != null) reply.writeNoException();
                if (cb == null) return true;

                Bundle b = new Bundle();
                b.putString("LICENSE_DATA", jws);
                Parcel out = Parcel.obtain();
                Parcel inReply = Parcel.obtain();
                out.writeInterfaceToken(CALLBACK_DESCRIPTOR);
                out.writeInt(0);
                out.writeInt(1);
                b.writeToParcel(out, 0);
                try {
                    cb.transact(1, out, inReply, 0);
                } finally {
                    out.recycle();
                    inReply.recycle();
                }
            } catch (Throwable t) {
                Log.e(TAG, "license onTransact error", t);
                if (reply != null) reply.writeNoException();
            }
            return true;
        }

        private static IBinder findCallbackBinder(Parcel data) {
            int size = data.dataSize();
            IBinder found = null;
            for (int off = 0; off + 4 <= size; off += 4) {
                try {
                    data.setDataPosition(off);
                    IBinder b = data.readStrongBinder();
                    int after = data.dataPosition();
                    if (b != null && size - after <= 24) found = b;
                } catch (Throwable ignore) {
                }
            }
            return found;
        }
    }
}
