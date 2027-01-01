/*
 * Automatic discovery for the ADB (Wireless debugging) privilege channel.
 *
 * Without this, pairing needs the IP address and two separate port numbers
 * copied by hand from "Developer options > Wireless debugging" (see
 * {@link AdbManager} and the manual dialog in SettingsController). Android
 * advertises both the pairing service and the main connect service over
 * local-network service discovery (mDNS/NSD) while that screen is open, so
 * the host and port can be read automatically instead. libadb-android's own
 * {@link AdbMdns} wraps the two service types this needs:
 * "_adb-tls-pairing._tcp" (only advertised while the user has "Pair device
 * with pairing code" open) and "_adb-tls-connect._tcp" (advertised whenever
 * Wireless debugging itself is on, including after a previous pairing).
 *
 * <p>The six-digit pairing code itself is never exposed to apps - the user
 * still reads it off their own screen - so discovering the pairing service
 * only removes the IP/port typing, not the code entry. See
 * {@link AdbPairingNotifier} for how the code is collected afterward.
 */
package io.github.abdurazaaqmohammed.privilege.internal;

import android.content.Context;

import java.net.InetAddress;

import io.github.muntashirakon.adb.android.AdbMdns;

public final class AdbPairingDiscovery {

    public interface Listener {
        /** Fires only while "Pair device with pairing code" is open on the device. */
        void onPairingServiceFound(String host, int port);

        /** Fires whenever Wireless debugging's main connect service is reachable. */
        void onConnectServiceFound(String host, int port);
    }

    private AdbMdns pairingMdns;
    private AdbMdns connectMdns;

    public void start(Context context, Listener listener) {
        stop();
        Context appCtx = context.getApplicationContext();
        pairingMdns = new AdbMdns(appCtx, AdbMdns.SERVICE_TYPE_TLS_PAIRING, (InetAddress host, int port) -> {
            if (host != null && port > 0) listener.onPairingServiceFound(host.getHostAddress(), port);
        });
        connectMdns = new AdbMdns(appCtx, AdbMdns.SERVICE_TYPE_TLS_CONNECT, (InetAddress host, int port) -> {
            if (host != null && port > 0) listener.onConnectServiceFound(host.getHostAddress(), port);
        });
        pairingMdns.start();
        connectMdns.start();
    }

    public void stop() {
        if (pairingMdns != null) pairingMdns.stop();
        if (connectMdns != null) connectMdns.stop();
        pairingMdns = null;
        connectMdns = null;
    }
}
