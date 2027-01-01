/*
 * The one piece of the ADB pairing flow that still needs the user: the
 * six-digit pairing code shown on "Developer options > Wireless debugging >
 * Pair device with pairing code". {@link AdbPairingDiscovery} supplies the
 * host/port automatically, so this only has to collect the code - done with
 * a notification inline-reply (RemoteInput) instead of bringing the app back
 * to the foreground, matching how Android's own system flows collect short
 * codes without a full screen.
 *
 * <p>The channel is created once, in App#onCreate, alongside the app's other
 * channel (see NotificationUiManager.CHANNEL_ID for that existing pattern).
 */
package io.github.abdurazaaqmohammed.privilege.internal;

import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.RemoteInput;

import io.github.abdurazaaqmohammed.MPManager.R;

public final class AdbPairingNotifier {

    public static final String CHANNEL_ID = "adb_pairing";
    public static final int NOTIFICATION_ID = 784523611;

    public static final String EXTRA_HOST = "adb_pair_host";
    public static final String EXTRA_PAIR_PORT = "adb_pair_port";
    public static final String EXTRA_CONNECT_PORT = "adb_connect_port";
    public static final String REMOTE_INPUT_KEY = "adb_pairing_code_reply";

    private AdbPairingNotifier() {
    }

    @SuppressLint("MissingPermission")
    public static void showCodePrompt(Context context, String host, int pairPort, int connectPort) {
        Context appCtx = context.getApplicationContext();
        NotificationManagerCompat manager = NotificationManagerCompat.from(appCtx);
        if (!manager.areNotificationsEnabled()) return;

        RemoteInput remoteInput = new RemoteInput.Builder(REMOTE_INPUT_KEY)
                .setLabel(appCtx.getString(R.string.adb_pairing_code_label))
                .build();

        Intent intent = new Intent(appCtx, AdbPairingCodeReceiver.class)
                .putExtra(EXTRA_HOST, host)
                .putExtra(EXTRA_PAIR_PORT, pairPort)
                .putExtra(EXTRA_CONNECT_PORT, connectPort);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PendingIntent.FLAG_MUTABLE : 0);
        PendingIntent pendingIntent = PendingIntent.getBroadcast(appCtx, NOTIFICATION_ID, intent, flags);

        NotificationCompat.Action action = new NotificationCompat.Action.Builder(
                R.drawable.ic_logo, appCtx.getString(R.string.adb_pair_connect), pendingIntent)
                .addRemoteInput(remoteInput)
                .build();

        Notification notification = new NotificationCompat.Builder(appCtx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_logo)
                .setContentTitle(appCtx.getString(R.string.adb_pair_title))
                .setContentText(appCtx.getString(R.string.adb_pairing_code_label))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setOnlyAlertOnce(true)
                .addAction(action)
                .build();
        manager.notify(NOTIFICATION_ID, notification);
    }

    @SuppressLint("MissingPermission")
    public static void showResult(Context context, boolean success, String message) {
        Context appCtx = context.getApplicationContext();
        NotificationManagerCompat manager = NotificationManagerCompat.from(appCtx);
        if (!manager.areNotificationsEnabled()) return;
        Notification notification = new NotificationCompat.Builder(appCtx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_logo)
                .setContentTitle(appCtx.getString(R.string.adb_pair_title))
                .setContentText(message)
                .setPriority(success ? NotificationCompat.PRIORITY_DEFAULT : NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .build();
        manager.notify(NOTIFICATION_ID, notification);
    }

    public static void cancel(Context context) {
        NotificationManagerCompat.from(context.getApplicationContext()).cancel(NOTIFICATION_ID);
    }
}
