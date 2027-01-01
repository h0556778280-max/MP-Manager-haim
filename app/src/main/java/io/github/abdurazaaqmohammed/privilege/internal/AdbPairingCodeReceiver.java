/*
 * Handles the inline-reply action from AdbPairingNotifier's notification:
 * the user typed the six-digit pairing code shown on their own device, and
 * this finishes the pairing using the host/port AdbPairingDiscovery already
 * found over mDNS - no manual IP/port entry needed. android:exported is
 * false: this is only ever invoked through the PendingIntent this app built.
 *
 * <p>Notification actions can run with the app's process already gone, so
 * this is a manifest-registered (not dynamically registered) receiver, and
 * the pairing network call runs under goAsync() rather than assuming the
 * process stays alive after onReceive returns.
 */
package io.github.abdurazaaqmohammed.privilege.internal;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

import androidx.core.app.RemoteInput;

import io.github.abdurazaaqmohammed.MPManager.R;
import io.github.abdurazaaqmohammed.privilege.api.PrivilegeManager;
import io.github.abdurazaaqmohammed.util.Exceptions;
import io.github.abdurazaaqmohammed.util.misc.AppExecutors;

public final class AdbPairingCodeReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        Context appCtx = context.getApplicationContext();
        Bundle remoteInputResults = RemoteInput.getResultsFromIntent(intent);
        CharSequence codeInput = remoteInputResults != null
                ? remoteInputResults.getCharSequence(AdbPairingNotifier.REMOTE_INPUT_KEY) : null;
        String host = intent.getStringExtra(AdbPairingNotifier.EXTRA_HOST);
        int pairPort = intent.getIntExtra(AdbPairingNotifier.EXTRA_PAIR_PORT, -1);
        int connectPort = intent.getIntExtra(AdbPairingNotifier.EXTRA_CONNECT_PORT, -1);
        String code = codeInput != null ? codeInput.toString().trim() : "";

        if (code.isEmpty() || host == null || pairPort <= 0 || connectPort <= 0) {
            AdbPairingNotifier.showResult(appCtx, false,
                    appCtx.getString(R.string.adb_pair_failed, appCtx.getString(R.string.adb_pairing_code_label)));
            return;
        }

        PendingResult pendingResult = goAsync();
        AppExecutors.io().execute(() -> {
            try {
                AdbManager.pairAndConnect(appCtx, host, pairPort, code, connectPort);
                PrivilegeManager.invalidateRouting();
                AdbPairingNotifier.showResult(appCtx, true, appCtx.getString(R.string.adb_pair_success));
            } catch (Exception e) {
                AdbPairingNotifier.showResult(appCtx, false,
                        appCtx.getString(R.string.adb_pair_failed, Exceptions.briefMessage(e)));
            } finally {
                pendingResult.finish();
            }
        });
    }
}
