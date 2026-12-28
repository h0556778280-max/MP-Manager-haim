package io.github.abdurazaaqmohammed.feature.apk;

import com.android.tools.smali.dexlib2.Opcode;
import com.android.tools.smali.dexlib2.Opcodes;
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile;
import com.android.tools.smali.dexlib2.iface.ClassDef;
import com.android.tools.smali.dexlib2.iface.Method;
import com.android.tools.smali.dexlib2.iface.instruction.Instruction;
import com.android.tools.smali.dexlib2.iface.instruction.NarrowLiteralInstruction;
import com.android.tools.smali.dexlib2.immutable.ImmutableClassDef;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod;
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction10x;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction11n;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction11x;
import com.android.tools.smali.dexlib2.immutable.instruction.ImmutableInstruction22c;
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableTypeReference;
import com.android.tools.smali.dexlib2.writer.io.MemoryDataStore;
import com.android.tools.smali.dexlib2.writer.pool.DexPool;
import com.reandroid.apk.APKLogger;
import com.reandroid.apk.ApkModule;
import com.reandroid.archive.ByteInputSource;
import com.reandroid.archive.InputSource;
import com.reandroid.arsc.chunk.PackageBlock;
import com.reandroid.arsc.chunk.TableBlock;
import com.reandroid.arsc.chunk.xml.AndroidManifestBlock;
import com.reandroid.arsc.chunk.xml.ResXmlAttribute;
import com.reandroid.arsc.chunk.xml.ResXmlDocument;
import com.reandroid.arsc.chunk.xml.ResXmlElement;
import com.reandroid.arsc.model.ResourceEntry;
import com.reandroid.arsc.value.Entry;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

import io.github.abdurazaaqmohammed.utils.ApkZipAlignUtil;

/**
 * Makes an APK trust the certificates that the user installed on the device.
 * The simple edit adds a network security configuration.
 * The deep edit also disables certificate checks in the code, as the apk-mitm tool does.
 * The feature follows the workflow of https://github.com/cfopuser/netfree-apk-editor.
 */
public final class UserCertPatcher {

    private static final int ID_NETWORK_SECURITY_CONFIG = 0x01010527;
    private static final int ID_DEBUGGABLE = 0x0101000f;
    private static final int ID_USES_CLEARTEXT = 0x010104ec;
    private static final String CONFIG_NAME = "mp_user_certificates";
    private static final Pattern DEX_NAME = Pattern.compile("classes\\d*\\.dex");

    private UserCertPatcher() {
    }

    /**
     * Writes a patched copy of the APK. Returns false, and writes nothing,
     * if the APK has no part to change (for example a language split).
     */
    public static boolean patch(File input, File output, boolean deep, boolean debuggable,
                                APKLogger logger) throws Exception {
        boolean changed = false;
        try (ApkModule module = ApkModule.loadApkFile(input)) {
            module.setLoadDefaultFramework(false);
            AndroidManifestBlock manifest = module.getAndroidManifest();
            if (manifest == null) throw new IOException("APK has no AndroidManifest.xml");
            boolean split = manifest.getManifestElement().searchAttributeByName("split") != null;
            ResXmlElement application = manifest.getApplicationElement();
            if (!split) {
                if (application == null) throw new IOException("APK has no application element");
                logger.logMessage("Adding the network security configuration");
                addConfig(module, application);
                if (debuggable) {
                    application.getOrCreateAndroidAttribute("debuggable", ID_DEBUGGABLE)
                            .setValueAsBoolean(true);
                }
                manifest.refresh();
                changed = true;
            }
            if (deep) changed |= patchDexFiles(module, logger);
            if (!changed) return false;

            // The copy has no signature. Remove the old signature data.
            module.getZipEntryMap().removeIf(
                    Pattern.compile("(?i)^META-INF/(MANIFEST\\.MF|.*\\.(SF|RSA|DSA|EC))$"));
            module.getZipEntryMap().remove("stamp-cert-sha256");
            module.setApkSignatureBlock(null);
            module.refreshTable();
            logger.logMessage("Writing APK");
            module.writeApk(output);
        }
        ApkZipAlignUtil.ensureInstallable(output);
        return true;
    }

    /** The certificate checks that are in the code. */
    public enum CodeChecks {
        NONE,
        /** At least one check still has its own code. */
        ACTIVE,
        /** Each check accepts all certificates, as after the deep edit. */
        NEUTRALIZED
    }

    /** What a read-only scan found about an APK's trust of user-installed certificates. */
    public static final class TrustCheck {
        /** Some network security configuration in the APK already trusts user certificates. */
        public final boolean networkConfig;
        /**
         * The code has its own certificate check (a custom TrustManager, HostnameVerifier,
         * or certificate pinner). Even with a trusting network configuration, such a check
         * can still block a user-installed certificate. Only filled in for a deep check.
         */
        public final CodeChecks codeChecks;

        TrustCheck(boolean networkConfig, CodeChecks codeChecks) {
            this.networkConfig = networkConfig;
            this.codeChecks = codeChecks;
        }
    }

    /**
     * Reads an APK, without changing it, to see whether it already trusts user-installed
     * certificates. The simple check only reads the network security configuration, which
     * is quick. The deep check also scans the whole code for a custom certificate check,
     * which takes noticeably longer on a large APK: do not run it automatically.
     */
    public static TrustCheck check(File apk, boolean deep) throws Exception {
        try (ApkModule module = ApkModule.loadApkFile(apk)) {
            module.setLoadDefaultFramework(false);
            boolean networkConfig = networkConfigTrustsUser(module);
            CodeChecks codeChecks = deep ? codeCertChecks(module) : CodeChecks.NONE;
            return new TrustCheck(networkConfig, codeChecks);
        }
    }

    /**
     * The same check, over every APK file of a split bundle. Trusts user certificates
     * only when every file does. One active code check anywhere is enough for the answer.
     * An APK that fails to read is skipped, unless every one of them fails.
     */
    public static TrustCheck checkAll(List<File> apks, boolean deep) throws Exception {
        boolean networkConfig = true;
        CodeChecks codeChecks = CodeChecks.NONE;
        int read = 0;
        Exception failure = null;
        for (File apk : apks) {
            TrustCheck result;
            try {
                result = check(apk, deep);
            } catch (Exception e) {
                failure = e;
                continue;
            }
            read++;
            if (!result.networkConfig) networkConfig = false;
            if (result.codeChecks == CodeChecks.ACTIVE) {
                codeChecks = CodeChecks.ACTIVE;
            } else if (result.codeChecks == CodeChecks.NEUTRALIZED && codeChecks == CodeChecks.NONE) {
                codeChecks = CodeChecks.NEUTRALIZED;
            }
        }
        if (read == 0 && failure != null) throw failure;
        return new TrustCheck(read > 0 && networkConfig, codeChecks);
    }

    private static boolean networkConfigTrustsUser(ApkModule module) throws IOException {
        AndroidManifestBlock manifest = module.getAndroidManifest();
        if (manifest == null) return false;
        ResXmlElement application = manifest.getApplicationElement();
        if (application == null) return false;
        ResXmlAttribute attribute = application.searchAttributeByResourceId(ID_NETWORK_SECURITY_CONFIG);
        if (attribute == null) return false;
        TableBlock table = module.getTableBlock();
        if (table == null) return false;
        ResourceEntry resource = table.getResource(attribute.getData());
        if (resource == null) return false;
        for (Entry entry : resource) {
            String path = entry.getValueAsString();
            if (path == null || !path.startsWith("res/")) continue;
            try {
                ResXmlDocument document = module.loadResXmlDocument(path);
                if (configTrustsUser(document.getDocumentElement())) return true;
            } catch (Exception ignored) {
                // Not binary XML, or unreadable: this entry says nothing either way.
            }
        }
        return false;
    }

    private static boolean configTrustsUser(ResXmlElement element) {
        if (element == null) return false;
        if ("certificates".equals(element.getName())) {
            ResXmlAttribute src = element.searchAttributeByName("src");
            if (src != null && "user".equals(src.getValueAsString())) return true;
        }
        java.util.Iterator<ResXmlElement> children = element.getElements();
        while (children.hasNext()) {
            if (configTrustsUser(children.next())) return true;
        }
        return false;
    }

    /** The same dex scan {@link #patchDexFiles} uses to find code to remove, read-only. */
    private static CodeChecks codeCertChecks(ApkModule module) throws IOException {
        CodeChecks result = CodeChecks.NONE;
        for (InputSource source : module.getZipEntryMap().toArray()) {
            if (!DEX_NAME.matcher(source.getAlias()).matches()) continue;
            byte[] bytes = read(source);
            int version = (bytes[5] - '0') * 10 + (bytes[6] - '0');
            int api = version >= 39 ? 29 : version == 38 ? 27 : version == 37 ? 25 : 23;
            DexBackedDexFile dex = new DexBackedDexFile(Opcodes.forApi(api), bytes);
            for (ClassDef classDef : dex.getClasses()) {
                for (Method method : classDef.getMethods()) {
                    if (!isCheck(classDef, method)) continue;
                    Method neutral = replacement(classDef, method);
                    if (neutral == null) continue;
                    if (!sameCode(method, neutral)) return CodeChecks.ACTIVE;
                    result = CodeChecks.NEUTRALIZED;
                }
            }
        }
        return result;
    }

    /**
     * Excludes the methods that do not decide about a certificate: the issuer list,
     * and the OkHttp overloads that only call another check.
     */
    private static boolean isCheck(ClassDef classDef, Method method) {
        if ("getAcceptedIssuers".equals(method.getName())) return false;
        if (!classDef.getType().endsWith("/CertificatePinner;")) return true;
        List<? extends CharSequence> types = method.getParameterTypes();
        return types.size() == 2 && ("Ljava/util/List;".contentEquals(types.get(1))
                || "Lkotlin/jvm/functions/Function0;".contentEquals(types.get(1)));
    }

    /** Compares the operations and the constants. Register numbers can differ. */
    private static boolean sameCode(Method method, Method other) {
        return operations(method).equals(operations(other));
    }

    private static List<String> operations(Method method) {
        List<String> operations = new ArrayList<>();
        for (Instruction instruction : method.getImplementation().getInstructions()) {
            if (instruction.getOpcode() == Opcode.NOP) continue;
            operations.add(instruction.getOpcode() + (instruction instanceof NarrowLiteralInstruction
                    ? " " + ((NarrowLiteralInstruction) instruction).getNarrowLiteral() : ""));
        }
        return operations;
    }

    private static void addConfig(ApkModule module, ResXmlElement application) throws IOException {
        TableBlock table = module.getTableBlock();
        if (table == null) throw new IOException("APK has no resources.arsc");
        ResXmlAttribute current =
                application.searchAttributeByResourceId(ID_NETWORK_SECURITY_CONFIG);
        ResXmlAttribute cleartext = application.searchAttributeByResourceId(ID_USES_CLEARTEXT);
        // A configuration overrides usesCleartextTraffic. Keep the old behavior.
        boolean allowCleartext = current != null || cleartext == null || cleartext.getData() != 0;
        byte[] xml = buildConfig(allowCleartext);

        if (current != null) {
            boolean replaced = false;
            ResourceEntry resource = table.getResource(current.getData());
            if (resource != null) {
                for (Entry entry : resource) {
                    String path = entry.getValueAsString();
                    if (path != null && path.startsWith("res/")) {
                        module.add(new ByteInputSource(xml, path));
                        replaced = true;
                    }
                }
            }
            if (replaced) return;
        }
        PackageBlock target = null;
        for (PackageBlock pkg : table.listPackages()) {
            target = pkg;
            break;
        }
        if (target == null) throw new IOException("resources.arsc has no package");
        String path = "res/xml/" + CONFIG_NAME + ".xml";
        Entry entry = target.getOrCreate("", "xml", CONFIG_NAME);
        entry.setValueAsString(path);
        module.add(new ByteInputSource(xml, path));
        application.getOrCreateAndroidAttribute("networkSecurityConfig", ID_NETWORK_SECURITY_CONFIG)
                .setValueAsResourceId(entry.getResourceId());
    }

    private static byte[] buildConfig(boolean allowCleartext) {
        ResXmlDocument document = new ResXmlDocument();
        ResXmlElement root = document.newElement("network-security-config");
        ResXmlElement base = root.newElement("base-config");
        if (allowCleartext) {
            base.getOrCreateAttribute(null, null, "cleartextTrafficPermitted", 0)
                    .setValueAsBoolean(true);
        }
        ResXmlElement anchors = base.newElement("trust-anchors");
        anchors.newElement("certificates")
                .getOrCreateAttribute(null, null, "src", 0).setValueAsString("system");
        ResXmlElement user = anchors.newElement("certificates");
        user.getOrCreateAttribute(null, null, "src", 0).setValueAsString("user");
        user.getOrCreateAttribute(null, null, "overridePins", 0).setValueAsBoolean(true);
        document.refreshFull();
        return document.getBytes();
    }

    private static boolean patchDexFiles(ApkModule module, APKLogger logger) throws IOException {
        List<String> names = new ArrayList<>();
        for (InputSource source : module.getZipEntryMap().toArray()) {
            if (DEX_NAME.matcher(source.getAlias()).matches()) names.add(source.getAlias());
        }
        boolean changed = false;
        for (String name : names) {
            byte[] bytes = read(module.getZipEntryMap().getInputSource(name));
            int version = (bytes[5] - '0') * 10 + (bytes[6] - '0');
            int api = version >= 39 ? 29 : version == 38 ? 27 : version == 37 ? 25 : 23;
            DexBackedDexFile dex = new DexBackedDexFile(Opcodes.forApi(api), bytes);
            List<ClassDef> classes = new ArrayList<>();
            int patched = 0;
            for (ClassDef classDef : dex.getClasses()) {
                List<Method> methods = new ArrayList<>();
                int inClass = 0;
                for (Method method : classDef.getMethods()) {
                    Method replacement = replacement(classDef, method);
                    if (replacement != null) inClass++;
                    methods.add(replacement != null ? replacement : method);
                }
                if (inClass == 0) {
                    classes.add(classDef);
                    continue;
                }
                patched += inClass;
                logger.logMessage("Patching " + classDef.getType());
                classes.add(new ImmutableClassDef(classDef.getType(), classDef.getAccessFlags(),
                        classDef.getSuperclass(), classDef.getInterfaces(),
                        classDef.getSourceFile(), classDef.getAnnotations(),
                        classDef.getFields(), methods));
            }
            if (patched == 0) continue;
            DexPool pool = new DexPool(Opcodes.forApi(api));
            for (ClassDef classDef : classes) pool.internClass(classDef);
            MemoryDataStore store = new MemoryDataStore();
            pool.writeTo(store);
            module.add(new ByteInputSource(Arrays.copyOf(store.getData(), store.getSize()), name));
            changed = true;
        }
        return changed;
    }

    /** Returns a new method body for a certificate check, or null. */
    private static Method replacement(ClassDef classDef, Method method) {
        if (method.getImplementation() == null) return null;
        String name = method.getName();
        String returns = method.getReturnType();
        List<? extends CharSequence> types = method.getParameterTypes();
        List<String> interfaces = classDef.getInterfaces();
        String type = classDef.getType();

        boolean trustManager = interfaces.contains("Ljavax/net/ssl/X509TrustManager;")
                || "Ljavax/net/ssl/X509ExtendedTrustManager;".equals(classDef.getSuperclass());
        boolean okHttp = "Lokhttp3/CertificatePinner;".equals(type)
                || "Lcom/squareup/okhttp/CertificatePinner;".equals(type);
        boolean verifier = interfaces.contains("Ljavax/net/ssl/HostnameVerifier;")
                && "verify".equals(name) && "Z".equals(returns) && types.size() == 2
                && "Ljava/lang/String;".contentEquals(types.get(0))
                && "Ljavax/net/ssl/SSLSession;".contentEquals(types.get(1));

        if ("V".equals(returns)
                && ((trustManager && (name.equals("checkClientTrusted")
                || name.equals("checkServerTrusted")))
                || (okHttp && (name.equals("check") || name.equals("check$okhttp"))))) {
            return body(method, 0, new ImmutableInstruction10x(Opcode.RETURN_VOID));
        }
        if (verifier) {
            return body(method, 1,
                    new ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                    new ImmutableInstruction11x(Opcode.RETURN, 0));
        }
        if (trustManager && "getAcceptedIssuers".equals(name) && types.isEmpty()) {
            return body(method, 1,
                    new ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                    new ImmutableInstruction22c(Opcode.NEW_ARRAY, 0, 0,
                            new ImmutableTypeReference("[Ljava/security/cert/X509Certificate;")),
                    new ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0));
        }
        return null;
    }

    private static Method body(Method method, int locals, ImmutableInstruction... instructions) {
        // Registers: the locals, "this", and the parameters. Wide types use two.
        int registers = locals + ((method.getAccessFlags() & 0x8) != 0 ? 0 : 1);
        for (CharSequence type : method.getParameterTypes()) {
            char first = type.charAt(0);
            registers += first == 'J' || first == 'D' ? 2 : 1;
        }
        return new ImmutableMethod(method.getDefiningClass(), method.getName(),
                method.getParameters(), method.getReturnType(), method.getAccessFlags(),
                method.getAnnotations(), method.getHiddenApiRestrictions(),
                new ImmutableMethodImplementation(registers, Arrays.asList(instructions),
                        Collections.emptyList(), Collections.emptyList()));
    }

    private static byte[] read(InputSource source) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = source.openStream()) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }
}
