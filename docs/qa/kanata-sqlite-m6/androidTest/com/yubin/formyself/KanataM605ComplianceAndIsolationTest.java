package com.yubin.formyself;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.res.XmlResourceParser;
import android.os.Build;
import android.os.Debug;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.MethodSorters;
import org.xmlpull.v1.XmlPullParser;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import javax.crypto.Cipher;
import javax.crypto.Mac;

import static org.junit.Assert.*;

/**
 * M6-05 Final Compliance, KDF Profile 0x0001, Android OS Backup Isolation,
 * and Fail-Closed Unknown/Legacy Binary Isolation Verification Suite.
 *
 * Compatible with Android API 24, 25, 33, and 34+ (pure Native, zero WebView dependency).
 */
@RunWith(AndroidJUnit4.class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class KanataM605ComplianceAndIsolationTest {
    private static final String TAG = "KanataM605";

    private Context ctx;
    private File testRoot;
    private String hmacAlias;
    private String aeadAlias;

    @Before
    public void setUp() {
        ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        System.loadLibrary("sqlcipher");
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        testRoot = new File(ctx.getNoBackupFilesDir(), "m605-audit-" + suffix);
        assertTrue(testRoot.mkdirs() || testRoot.isDirectory());
        hmacAlias = "com.yubin.formyself.m605.hmac." + suffix;
        aeadAlias = "com.yubin.formyself.m605.aead." + suffix;
    }

    @After
    public void tearDown() {
        deleteKeystoreAliasQuiet(hmacAlias);
        deleteKeystoreAliasQuiet(aeadAlias);
        deleteRecursive(testRoot);
    }

    private static long readVmRssKiB() {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/self/status"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("VmRSS:")) {
                    String num = line.replaceAll("[^0-9]", "");
                    if (!num.isEmpty()) return Long.parseLong(num);
                }
            }
        } catch (Exception ignored) {}
        return -1L;
    }

    @Test
    public void m605_01_kdfProfile0x0001StrictUtf8KatLatencyMemoryAndCancel() throws Exception {
        assertEquals(0x0001, KanataM6PortableCrypto.PRODUCTION_PROFILE);
        assertEquals(0xff01, KanataM6PortableCrypto.SYNTHETIC_PROFILE);
        assertNotEquals(KanataM6PortableCrypto.PRODUCTION_PROFILE, KanataM6PortableCrypto.SYNTHETIC_PROFILE);

        JSONObject vectors;
        try (InputStream is = ctx.getAssets().open("vectors-v1.json")) {
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            vectors = new JSONObject(new String(baos.toByteArray(), StandardCharsets.UTF_8));
        }
        String katPassword = vectors.getString("password");
        byte[] salt16 = KanataM6PortableCrypto.hexToBytes(vectors.getJSONObject("material").getString("saltHex"));
        byte[] backupId16 = KanataM6PortableCrypto.hexToBytes(vectors.getJSONObject("material").getString("backupIdHex"));
        byte[] kekDomainSalt = KanataM6PortableCrypto.concat(
                "KPB1/KEK\0".getBytes(StandardCharsets.US_ASCII), salt16, backupId16);
        String expectedBaseKekHex = vectors.getJSONObject("emptyPackage").getString("baseKekHex");

        byte[] katPwBytes = KanataM6PortableCrypto.encodeStrictPasswordUtf8(katPassword);
        long tCold0 = SystemClock.elapsedRealtime();
        byte[] derivedCold = KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(katPwBytes, kekDomainSalt, 600_000, 32, null);
        long coldMs = SystemClock.elapsedRealtime() - tCold0;
        assertEquals("Profile 0x0001/v1 600k PBKDF2 KAT mismatch", expectedBaseKekHex,
                KanataM6PortableCrypto.bytesToHex(derivedCold));

        long rssBefore = readVmRssKiB();
        long tWarm0 = SystemClock.elapsedRealtime();
        byte[] derivedWarm = KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(katPwBytes, kekDomainSalt, 600_000, 32, null);
        long warmMs = SystemClock.elapsedRealtime() - tWarm0;
        long rssAfter = readVmRssKiB();
        assertArrayEquals(derivedCold, derivedWarm);
        KanataM6PortableCrypto.zeroize(katPwBytes, derivedCold, derivedWarm);

        byte[] edgeSalt = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);
        byte[] asciiOut = KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(
                KanataM6PortableCrypto.encodeStrictPasswordUtf8("Ascii-Pass-0001!"), edgeSalt, 1000, 32, null);
        byte[] cnOut = KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(
                KanataM6PortableCrypto.encodeStrictPasswordUtf8("中文主密码测试"), edgeSalt, 1000, 32, null);
        byte[] astralOut = KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(
                KanataM6PortableCrypto.encodeStrictPasswordUtf8("🔐📦🚀"), edgeSalt, 1000, 32, null);
        byte[] nfcOut = KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(
                KanataM6PortableCrypto.encodeStrictPasswordUtf8("\u00e9"), edgeSalt, 1000, 32, null);
        byte[] nfdOut = KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(
                KanataM6PortableCrypto.encodeStrictPasswordUtf8("e\u0301"), edgeSalt, 1000, 32, null);
        assertFalse("NFC and NFD must produce distinct derived keys", MessageDigest.isEqual(nfcOut, nfdOut));
        byte[] bomOut = KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(
                KanataM6PortableCrypto.encodeStrictPasswordUtf8("\ufeffsecret"), edgeSalt, 1000, 32, null);
        byte[] noBomOut = KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc(
                KanataM6PortableCrypto.encodeStrictPasswordUtf8("secret"), edgeSalt, 1000, 32, null);
        assertFalse("Leading BOM must be preserved", MessageDigest.isEqual(bomOut, noBomOut));

        String exact1024Ascii = repeatChar('A', 1024);
        assertEquals(1024, KanataM6PortableCrypto.encodeStrictPasswordUtf8(exact1024Ascii).length);
        String exact1024Astral = repeatStr("\uD83D\uDCE6", 256);
        assertEquals(1024, KanataM6PortableCrypto.encodeStrictPasswordUtf8(exact1024Astral).length);
        String over1024Ascii = repeatChar('A', 1025);
        String over1024Astral = repeatStr("\uD83D\uDCE6", 257);
        for (String bad : new String[] { "", over1024Ascii, over1024Astral, "\uD800", "\uDC00", "ok\uD83D", "\uDCE6bad" }) {
            try {
                KanataM6PortableCrypto.encodeStrictPasswordUtf8(bad);
                fail("Expected INVALID_PASSWORD_INPUT rejection");
            } catch (KanataM6PortableCrypto.PortableException expected) {
                assertEquals(KanataM6PortableCrypto.ERR_INVALID_PASSWORD_INPUT, expected.code);
            }
        }

        byte[] cancelBuf = new byte[32];
        AtomicBoolean cancelled = new AtomicBoolean(false);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicLong cancelStartNs = new AtomicLong();
        AtomicLong cancelEndNs = new AtomicLong();
        AtomicReference<Throwable> cancelErr = new AtomicReference<>();
        byte[] cancelPw = KanataM6PortableCrypto.encodeStrictPasswordUtf8("cancel-profile-0001");
        Thread t = new Thread(() -> {
            started.countDown();
            try {
                KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAllocInto(cancelPw, kekDomainSalt, 600_000, 32, cancelled, cancelBuf);
            } catch (Throwable ex) {
                cancelErr.set(ex);
            } finally {
                cancelEndNs.set(SystemClock.elapsedRealtimeNanos());
                finished.countDown();
            }
        });
        t.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        SystemClock.sleep(20L);
        cancelStartNs.set(SystemClock.elapsedRealtimeNanos());
        cancelled.set(true);
        assertTrue(finished.await(5, TimeUnit.SECONDS));
        t.join(5000);
        assertTrue(cancelErr.get() instanceof KanataM6PortableCrypto.PortableException);
        assertEquals(KanataM6PortableCrypto.ERR_CANCELLED,
                ((KanataM6PortableCrypto.PortableException) cancelErr.get()).code);
        for (byte b : cancelBuf) assertEquals(0, b);
        long cancelLatencyMs = (cancelEndNs.get() - cancelStartNs.get()) / 1_000_000L;

        String hmacProvider = Mac.getInstance("HmacSHA256").getProvider().getName();
        String gcmProvider = Cipher.getInstance("AES/GCM/NoPadding").getProvider().getName();

        JSONObject report = new JSONObject()
                .put("sdkInt", Build.VERSION.SDK_INT)
                .put("release", Build.VERSION.RELEASE)
                .put("productionProfile", "0x0001")
                .put("syntheticProfile", "0xff01")
                .put("profileIsolated", true)
                .put("hmacProvider", hmacProvider)
                .put("gcmProvider", gcmProvider)
                .put("pbkdf2Impl", "KanataM6PortableCrypto.pbkdf2HmacSha256ZeroAlloc")
                .put("katMatchesWebAndPython", true)
                .put("cold600kMs", coldMs)
                .put("warm600kMs", warmMs)
                .put("rssBeforeKiB", rssBefore)
                .put("rssAfterKiB", rssAfter)
                .put("nativeHeapBytes", Debug.getNativeHeapAllocatedSize())
                .put("cancelLatencyMs", cancelLatencyMs)
                .put("asciiHex", KanataM6PortableCrypto.bytesToHex(asciiOut))
                .put("chineseHex", KanataM6PortableCrypto.bytesToHex(cnOut))
                .put("astralHex", KanataM6PortableCrypto.bytesToHex(astralOut))
                .put("nfcHex", KanataM6PortableCrypto.bytesToHex(nfcOut))
                .put("nfdHex", KanataM6PortableCrypto.bytesToHex(nfdOut))
                .put("bomHex", KanataM6PortableCrypto.bytesToHex(bomOut))
                .put("boundary1024Pass1025Reject", true)
                .put("status", "PASS");
        Log.i(TAG, "M605_KDF_PROFILE_0001=" + report.toString());

        KanataM6PortableCrypto.zeroize(cancelPw, asciiOut, cnOut, astralOut, nfcOut, nfdOut, bomOut, noBomOut);
    }

    @Test
    public void m605_02_androidOsBackupAndDataExtractionIsolationAudit() throws Exception {
        File defaultControlRoot = KanataDurableTxControl.defaultControlRoot(ctx);
        String noBackupPath = ctx.getNoBackupFilesDir().getCanonicalPath();
        assertTrue("Control root must reside under getNoBackupFilesDir()",
                defaultControlRoot.getCanonicalPath().startsWith(noBackupPath));

        int backupRulesRes = ctx.getResources().getIdentifier("backup_rules", "xml", ctx.getPackageName());
        int extractionRulesRes = ctx.getResources().getIdentifier("data_extraction_rules", "xml", ctx.getPackageName());
        assertTrue("backup_rules.xml resource missing", backupRulesRes != 0);
        assertTrue("data_extraction_rules.xml resource missing", extractionRulesRes != 0);

        Set<String> legacyExcludes = parseExcludes(ctx.getResources().getXml(backupRulesRes), null);
        Set<String> cloudExcludes = parseExcludes(ctx.getResources().getXml(extractionRulesRes), "cloud-backup");
        Set<String> transferExcludes = parseExcludes(ctx.getResources().getXml(extractionRulesRes), "device-transfer");

        String[] requiredExcludes = new String[] {
                "file:formyself",
                "file:kanata-tx-control-v1",
                "file:spool",
                "sharedpref:CapacitorStorage.xml",
                "sharedpref:NativeBiometricSharedPreferences.xml",
                "sharedpref:.",
                "database:."
        };
        for (String req : requiredExcludes) {
            assertTrue("Missing fullBackupContent exclude: " + req, legacyExcludes.contains(req));
            assertTrue("Missing cloud-backup exclude: " + req, cloudExcludes.contains(req));
            assertTrue("Missing device-transfer exclude: " + req, transferExcludes.contains(req));
        }

        ApplicationInfo appInfo = ctx.getApplicationInfo();
        boolean allowBackupFlag = (appInfo.flags & ApplicationInfo.FLAG_ALLOW_BACKUP) != 0;

        JSONObject audit = new JSONObject()
                .put("sdkInt", Build.VERSION.SDK_INT)
                .put("allowBackupFlag", allowBackupFlag)
                .put("controlRootInNoBackupDir", true)
                .put("controlRootPath", defaultControlRoot.getCanonicalPath())
                .put("legacyFullBackupExcludes", new JSONArray(legacyExcludes))
                .put("cloudBackupExcludes", new JSONArray(cloudExcludes))
                .put("deviceTransferExcludes", new JSONArray(transferExcludes))
                .put("status", "PASS");
        Log.i(TAG, "M605_OS_BACKUP_ISOLATION=" + audit.toString());
    }

    @Test
    public void m605_03_oldBinaryUnknownStateAndFailClosedIsolation() throws Exception {
        KanataDurableTxControl.KeyBackend kb = KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE;
        File subRoot = new File(testRoot, "fail-closed-ctrl");
        KanataDurableTxControl.GenerationRegistration gen0 =
                KanataDurableTxControl.GenerationRegistration.absentGeneration("gen-absent-0");
        KanataDurableTxControl.initializeControlRoot(
                ctx, subRoot, hmacAlias, aeadAlias, "", gen0, kb, KanataDurableTxControl.FaultInjector.NONE);

        File headFile = new File(subRoot, "head.json");
        byte[] origHead = KanataM6SchemeCExporter.readSmallFileBounded(headFile, 65536);
        byte[] tamperedHead = Arrays.copyOf(origHead, origHead.length);
        tamperedHead[tamperedHead.length / 2] ^= 0x01;
        try (FileOutputStream fos = new FileOutputStream(headFile, false)) {
            fos.write(tamperedHead);
            fos.getFD().sync();
        }
        KanataDurableTxControl.AuthoritativeState tamperedState = KanataDurableTxControl.probe(
                ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(tamperedState.blocked);
        assertEquals("BLOCKED_CORRUPT_OR_UNKNOWN", tamperedState.recoveryAction);

        // Restore valid head & obtain authoritative installationId + baseline record for validly-signed future/unknown tests.
        try (FileOutputStream fos = new FileOutputStream(headFile, false)) {
            fos.write(origHead);
            fos.getFD().sync();
        }
        KanataDurableTxControl.AuthoritativeState validBaseline = KanataDurableTxControl.probe(
                ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertFalse(validBaseline.blocked);
        String instId = validBaseline.installation.installationId;
        File recordsDir = new File(subRoot, "records");
        File origRecordFile = new File(recordsDir, validBaseline.headRecord.recordDigest + ".json");
        assertTrue("Authoritative record file must exist", origRecordFile.isFile());
        byte[] origRecordBytes = KanataM6SchemeCExporter.readSmallFileBounded(origRecordFile, 65536);

        // Decode original canonical head & record payloads from authenticated envelopes ("canonical" base64 + "macHex").
        JSONObject origHeadEnv = new JSONObject(new String(origHead, StandardCharsets.UTF_8));
        JSONObject origHeadCanonical = new JSONObject(new String(
                Base64.decode(origHeadEnv.getString("canonical"), Base64.NO_WRAP), StandardCharsets.UTF_8));
        JSONObject origRecEnv = new JSONObject(new String(origRecordBytes, StandardCharsets.UTF_8));
        JSONObject origRecCanonical = new JSONObject(new String(
                Base64.decode(origRecEnv.getString("canonical"), Base64.NO_WRAP), StandardCharsets.UTF_8));

        // 1) Validly HMAC-signed future protocolVersion=999 in head.json -> Fail-Closed BLOCKED!
        JSONObject futureVerHead = new JSONObject(origHeadCanonical.toString());
        futureVerHead.put("protocolVersion", 999);
        writeBytesDurable(headFile, buildSignedTxEnvelope(kb, hmacAlias, instId, "head", futureVerHead));
        KanataDurableTxControl.AuthoritativeState unknownVerState = KanataDurableTxControl.probe(
                ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue("Unknown protocolVersion must be blocked", unknownVerState.blocked);
        assertEquals("BLOCKED_CORRUPT_OR_UNKNOWN", unknownVerState.recoveryAction);

        // 2) Validly HMAC-signed unknown state="FUTURE_UNKNOWN_STATE" in content-addressed record -> Fail-Closed BLOCKED!
        JSONObject unknownStateRec = new JSONObject(origRecCanonical.toString());
        unknownStateRec.put("state", "FUTURE_UNKNOWN_STATE");
        byte[] unknownStateRecBytes = buildSignedTxEnvelope(kb, hmacAlias, instId, "record", unknownStateRec);
        String unknownStateDigest = KanataDurableTxControl.sha256Hex(unknownStateRecBytes);
        File unknownStateRecFile = new File(recordsDir, unknownStateDigest + ".json");
        writeBytesDurable(unknownStateRecFile, unknownStateRecBytes);
        JSONObject headPointUnknownState = new JSONObject(origHeadCanonical.toString());
        headPointUnknownState.put("recordDigest", unknownStateDigest);
        writeBytesDurable(headFile, buildSignedTxEnvelope(kb, hmacAlias, instId, "head", headPointUnknownState));
        KanataDurableTxControl.AuthoritativeState unknownStateResult = KanataDurableTxControl.probe(
                ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue("Unknown state must be blocked", unknownStateResult.blocked);
        assertEquals("BLOCKED_CORRUPT_OR_UNKNOWN", unknownStateResult.recoveryAction);
        unknownStateRecFile.delete();

        // 3) Validly HMAC-signed unknown/missing activeGenerationId="gen-nonexistent-999" -> Fail-Closed BLOCKED!
        JSONObject missingGenRec = new JSONObject(origRecCanonical.toString());
        missingGenRec.put("activeGenerationId", "gen-nonexistent-999");
        byte[] missingGenRecBytes = buildSignedTxEnvelope(kb, hmacAlias, instId, "record", missingGenRec);
        String missingGenDigest = KanataDurableTxControl.sha256Hex(missingGenRecBytes);
        File missingGenRecFile = new File(recordsDir, missingGenDigest + ".json");
        writeBytesDurable(missingGenRecFile, missingGenRecBytes);
        JSONObject headPointMissingGen = new JSONObject(origHeadCanonical.toString());
        headPointMissingGen.put("recordDigest", missingGenDigest);
        headPointMissingGen.put("activeGenerationId", "gen-nonexistent-999");
        writeBytesDurable(headFile, buildSignedTxEnvelope(kb, hmacAlias, instId, "head", headPointMissingGen));
        KanataDurableTxControl.AuthoritativeState missingGenState = KanataDurableTxControl.probe(
                ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue("Unknown/missing generation must be blocked", missingGenState.blocked);
        assertEquals("BLOCKED_CORRUPT_OR_UNKNOWN", missingGenState.recoveryAction);
        missingGenRecFile.delete();

        // 4) Restore valid head, then delete Keystore HMAC key -> TX_CONTROL_KEY_UNAVAILABLE Fail-Closed!
        writeBytesDurable(headFile, origHead);
        try (FileOutputStream fos = new FileOutputStream(headFile, false)) {
            fos.write(origHead);
            fos.getFD().sync();
        }
        deleteKeystoreAliasQuiet(hmacAlias);
        KanataDurableTxControl.AuthoritativeState missingKeyState = KanataDurableTxControl.probe(
                ctx, subRoot, kb, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(missingKeyState.blocked);
        assertEquals("TX_CONTROL_KEY_UNAVAILABLE", missingKeyState.reasonCode);

        // 5) Real KanataM6StagingRestoreEngine KPB1 header parser rejects unknown version, profile, scope, and non-zero reserved bytes!
        KanataM6PortableCatalog catalog = KanataM6PortableCatalog.load(ctx);
        byte[] dummyRawKey = new byte[32];
        Arrays.fill(dummyRawKey, (byte) 0x42);

        String[] badCases = new String[] { "unknown_version", "unknown_profile", "unknown_scope", "nonzero_reserved" };
        for (String badCase : badCases) {
            byte[] kpbBytes = new byte[KanataM6PortableCrypto.PREFIX_SIZE + 64];
            System.arraycopy(KanataM6PortableCrypto.MAGIC, 0, kpbBytes, 0, 8);
            KanataM6PortableCrypto.writeU16BE(kpbBytes, 8,
                    "unknown_version".equals(badCase) ? 99 : KanataM6PortableCrypto.FORMAT_VERSION);
            KanataM6PortableCrypto.writeU16BE(kpbBytes, 10, KanataM6PortableCrypto.CIPHER_SUITE);
            KanataM6PortableCrypto.writeU16BE(kpbBytes, 12,
                    "unknown_profile".equals(badCase) ? 0x0002 : KanataM6PortableCrypto.SYNTHETIC_PROFILE);
            KanataM6PortableCrypto.writeU16BE(kpbBytes, 14, 0);
            KanataM6PortableCrypto.writeU32BE(kpbBytes, 16, KanataM6PortableCrypto.SYNTHETIC_ITERATIONS);
            kpbBytes[52] = (byte) ("unknown_scope".equals(badCase) ? 9 : KanataM6PortableCrypto.SCOPE_KANATA_SINGLE);
            kpbBytes[53] = (byte) KanataM6PortableCrypto.PAYLOAD_LOGICAL_V1;
            KanataM6PortableCrypto.writeU32BE(kpbBytes, 54, KanataM6PortableCrypto.FRAME_LIMIT);
            if ("nonzero_reserved".equals(badCase)) {
                kpbBytes[60] = 0x7f;
            }
            File badFile = new File(testRoot, "bad-" + badCase + ".kpb1");
            try (FileOutputStream fos = new FileOutputStream(badFile, false)) {
                fos.write(kpbBytes);
                fos.getFD().sync();
            }
            File workDir = new File(testRoot, "work-" + badCase);
            File stageDir = new File(testRoot, "stage-" + badCase);
            workDir.mkdirs();
            stageDir.mkdirs();
            try {
                KanataM6StagingRestoreEngine.prepareStagingFromFile(
                        badFile, "test-password", catalog, workDir, stageDir,
                        dummyRawKey, null, 200, new AtomicBoolean(false), null, "bad-" + badCase);
                fail("Real KPB1 staging parser must reject " + badCase);
            } catch (KanataM6PortableCrypto.PortableException expected) {
                assertEquals("Unexpected error code for " + badCase,
                        KanataM6PortableCrypto.ERR_UNSUPPORTED_FORMAT, expected.code);
            }
        }

        Log.i(TAG, "M605_FAIL_CLOSED_ISOLATION=" + new JSONObject()
                .put("tamperedHeadBlocked", tamperedState.blocked)
                .put("unknownProtocolVersionBlocked", unknownVerState.blocked)
                .put("unknownStateBlocked", unknownStateResult.blocked)
                .put("missingGenerationBlocked", missingGenState.blocked)
                .put("missingKeystoreKeyCode", missingKeyState.reasonCode)
                .put("kpb1RealEngineRejectedUnknownVersionProfileScopeReserved", true)
                .put("status", "PASS")
                .toString());
    }

    private static byte[] buildSignedTxEnvelope(
            KanataDurableTxControl.KeyBackend kb,
            String hmacAlias,
            String installationId,
            String purpose,
            JSONObject canonicalJson) throws Exception {
        byte[] canonicalBytes = canonicalJson.toString().getBytes(StandardCharsets.UTF_8);
        byte[] prefix = ("ForMyself/TxControl/v1\0" + installationId + "\0" + purpose + "\0")
                .getBytes(StandardCharsets.UTF_8);
        byte[] macInput = new byte[prefix.length + canonicalBytes.length];
        System.arraycopy(prefix, 0, macInput, 0, prefix.length);
        System.arraycopy(canonicalBytes, 0, macInput, prefix.length, canonicalBytes.length);
        byte[] mac = kb.hmacSha256(hmacAlias, macInput);
        JSONObject env = new JSONObject();
        env.put("canonical", Base64.encodeToString(canonicalBytes, Base64.NO_WRAP));
        env.put("macHex", KanataM6PortableCrypto.bytesToHex(mac));
        return env.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void writeBytesDurable(File target, byte[] bytes) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(target, false)) {
            fos.write(bytes);
            fos.getFD().sync();
        }
    }

    private static Set<String> parseExcludes(XmlResourceParser parser, String requiredSection) throws Exception {
        Set<String> excludes = new HashSet<>();
        boolean inSection = (requiredSection == null);
        try {
            int event = parser.getEventType();
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    String tag = parser.getName();
                    if (requiredSection != null && requiredSection.equals(tag)) {
                        inSection = true;
                    } else if (inSection && "exclude".equals(tag)) {
                        String domain = parser.getAttributeValue(null, "domain");
                        String path = parser.getAttributeValue(null, "path");
                        if (domain != null && path != null) {
                            excludes.add(domain + ":" + path);
                        }
                    }
                } else if (event == XmlPullParser.END_TAG) {
                    if (requiredSection != null && requiredSection.equals(parser.getName())) {
                        inSection = false;
                    }
                }
                event = parser.next();
            }
        } finally {
            parser.close();
        }
        return excludes;
    }

    private static String repeatChar(char c, int count) {
        char[] arr = new char[count];
        Arrays.fill(arr, c);
        return new String(arr);
    }

    private static String repeatStr(String s, int count) {
        StringBuilder sb = new StringBuilder(s.length() * count);
        for (int i = 0; i < count; i++) sb.append(s);
        return sb.toString();
    }

    private static void deleteKeystoreAliasQuiet(String alias) {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(alias)) ks.deleteEntry(alias);
        } catch (Exception ignored) {}
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }
}
