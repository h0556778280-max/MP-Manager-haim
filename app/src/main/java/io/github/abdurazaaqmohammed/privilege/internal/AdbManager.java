/*
 * Privilege layer — direct ADB (Wireless debugging) transport.
 *
 * Fourth privilege channel, alongside Root, Dhizuku and Shizuku: no root
 * and no separate companion app. Android 11+ "Wireless debugging" lets an
 * app pair with and connect to the device's own adbd over the local Wi-Fi
 * network; once connected, shell commands run as the "shell" uid, the
 * same privilege level Shizuku already runs at. That is why
 * {@link PrivilegedInstaller}'s installer-package spoofing (see its own
 * class doc: "isRootOrShell short-circuits every installer-ownership
 * check") works the same way for this channel: only the shell transport
 * is new, the "pm install-create/-write/-commit" sequence is unchanged.
 *
 * <p>Identity: libadb-android requires a persistent self-signed RSA
 * keypair/certificate, authorized once by the device the first time it is
 * paired (same mechanism as a desktop "adb pair"). This reuses the
 * sun-security-android tree already vendored in this app (see
 * {@code feature/ftp/FtpsCertificateUtil}) instead of adding a second
 * certificate-generation dependency.
 *
 * <p>Library: {@code com.github.MuntashirAkon:libadb-android}. Its own
 * README states plainly that it has never had a security audit, and
 * recommends disconnecting Wireless debugging again once it is not
 * needed — surfaced to the user as a warning in the settings card
 * ({@code R.string.adb_warning}), not hidden.
 */
package io.github.abdurazaaqmohammed.privilege.internal;

import android.content.Context;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Security;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Date;

import android.sun.security.provider.JavaKeyStoreProvider;
import android.sun.security.x509.CertAndKeyGen;
import android.sun.security.x509.X500Name;

import io.github.abdurazaaqmohammed.util.Exceptions;
import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbStream;

public final class AdbManager {

    private static final String KEY_FILE = "adb_identity.key";
    private static final String CERT_FILE = "adb_identity.cert";

    private static volatile Impl instance;
    private static volatile boolean connected;

    private AdbManager() {
    }

    /** Whether a live ADB connection is currently open. */
    public static boolean isConnected() {
        Impl m = instance;
        return connected && m != null && m.isConnected();
    }

    /**
     * Pairs with the device's adbd using the six-digit code shown on
     * "Developer options &gt; Wireless debugging &gt; Pair device with
     * pairing code", then connects using {@code connectPort} (the port
     * shown on the main Wireless debugging screen, which differs from the
     * pairing port above).
     */
    public static void pairAndConnect(Context context, String host, int pairPort, String pairingCode,
                                       int connectPort) throws Exception {
        Impl m = manager(context);
        boolean paired = m.pair(host, pairPort, pairingCode);
        if (!paired) throw new IllegalStateException("Pairing was rejected. Check the code and try again.");
        connect(context, host, connectPort);
    }

    /** Reconnects using a host/port already authorized by a previous pairing. */
    public static void connect(Context context, String host, int port) throws Exception {
        Impl m = manager(context);
        boolean ok = m.connect(host, port);
        connected = ok || m.isConnected();
        if (!connected) throw new IllegalStateException("Could not connect. Make sure Wireless debugging is on.");
    }

    public static void disconnect() {
        try {
            Impl m = instance;
            if (m != null) m.close();
        } catch (Throwable ignored) {
        }
        connected = false;
    }

    /**
     * Runs a shell command the same way {@link ShizukuShell#exec} does,
     * returning the same {@link ShizukuShell.Result} shape so
     * {@link PrivilegedInstaller} can reuse its existing
     * "pm install-create/-write/-commit" logic for this transport too.
     */
    public static ShizukuShell.Result exec(String command, long timeoutSeconds) {
        Impl m = instance;
        if (m == null || !connected) {
            return new ShizukuShell.Result(false, "", "ADB not connected", -1);
        }
        String marker = "MPADBRC";
        try {
            AdbStream stream = m.openStream("shell:(" + command + ") ; echo " + marker + "$?");
            try {
                byte[] bytes = readAll(stream.openInputStream());
                String text = new String(bytes, StandardCharsets.UTF_8);
                int idx = text.lastIndexOf(marker);
                if (idx < 0) return new ShizukuShell.Result(false, text, "no exit marker from adb shell", -1);
                String out = text.substring(0, idx);
                int rc;
                try {
                    rc = Integer.parseInt(text.substring(idx + marker.length()).trim());
                } catch (NumberFormatException e) {
                    rc = -1;
                }
                return new ShizukuShell.Result(rc == 0, out, "", rc);
            } finally {
                stream.close();
            }
        } catch (Throwable t) {
            connected = false;
            return new ShizukuShell.Result(false, "", Exceptions.briefMessage(t), -1);
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static synchronized Impl manager(Context context) throws Exception {
        if (instance == null) instance = new Impl(context.getApplicationContext());
        return instance;
    }

    private static final class Impl extends AbsAdbConnectionManager {
        private final PrivateKey privateKey;
        private final Certificate certificate;

        Impl(Context context) throws Exception {
            setApi(Build.VERSION.SDK_INT);
            File dir = context.getNoBackupFilesDir();
            File keyFile = new File(dir, KEY_FILE);
            File certFile = new File(dir, CERT_FILE);
            if (!keyFile.isFile() || !certFile.isFile()) {
                generateIdentity(keyFile, certFile);
            }
            this.privateKey = loadPrivateKey(keyFile);
            this.certificate = loadCertificate(certFile);
        }

        private static void generateIdentity(File keyFile, File certFile) throws Exception {
            Security.addProvider(new JavaKeyStoreProvider());
            CertAndKeyGen keyGen = new CertAndKeyGen("RSA", "SHA256withRSA");
            keyGen.generate(2048);
            X500Name name = new X500Name("CN=MP Manager, O=MP Manager, L=Mobile, C=WW");
            long tenYears = 10L * 365 * 24 * 60 * 60;
            X509Certificate cert = keyGen.getSelfCertificate(name, new Date(), tenYears);
            writeFile(keyFile, keyGen.getPrivateKey().getEncoded());
            writeFile(certFile, cert.getEncoded());
        }

        private static void writeFile(File file, byte[] bytes) throws Exception {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(bytes);
            }
        }

        private static PrivateKey loadPrivateKey(File file) throws Exception {
            KeyFactory kf = KeyFactory.getInstance("RSA");
            return kf.generatePrivate(new PKCS8EncodedKeySpec(readFile(file)));
        }

        private static X509Certificate loadCertificate(File file) throws Exception {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            try (FileInputStream in = new FileInputStream(file)) {
                return (X509Certificate) cf.generateCertificate(in);
            }
        }

        private static byte[] readFile(File file) throws Exception {
            try (FileInputStream in = new FileInputStream(file)) {
                return readAll(in);
            }
        }

        @Override
        protected PrivateKey getPrivateKey() {
            return privateKey;
        }

        @Override
        protected Certificate getCertificate() {
            return certificate;
        }

        @Override
        protected String getDeviceName() {
            return "MP Manager";
        }
    }
}
