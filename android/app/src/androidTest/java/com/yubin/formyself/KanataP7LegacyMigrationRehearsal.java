package com.yubin.formyself;

import android.content.Context;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import androidx.test.platform.app.InstrumentationRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;
import static org.junit.Assert.*;

/** Signed disposable test APK only. An offline WebView runs the actual M5 JS
 * importer; the worker holds the authenticated native source fence and private
 * SQLCipher stage. No app plugin, network, arbitrary SQL, password or path API. */
public final class KanataP7LegacyMigrationRehearsal {
    private KanataP7LegacyMigrationRehearsal() {}

    static void run(Context host) throws Exception { run(host, 55); }

    static void run(Context host, int count) throws Exception { run(host,count,false); }

    static void runAppDriver(Context host,int count)throws Exception { run(host,count,true); }

    private static void run(Context host, int count,boolean appDriver) throws Exception {
        if (count != 55 && count != 105) throw new IllegalArgumentException("P7_FIXTURE_COUNT");
        var instrument = InstrumentationRegistry.getInstrumentation();
        Context test = instrument.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host, test);
        verifyCanonicalExtensions();
        String fixture; final String script;
        try (var in = test.getAssets().open(count == 55
                ? "kanata-p7-legacy-migration-v1.json" : "kanata-p7-legacy-migration-v1-105.json")) {
            fixture = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        if(appDriver)script="";
        else try (var in = test.getAssets().open("kanata-p7-legacy-migration-device.js")) {
            script = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        var worker = Executors.newSingleThreadExecutor();
        var bridge = new Bridge(host, test, worker);
        AtomicReference<WebView> view = new AtomicReference<>();
        try {
            worker.submit(() -> { bridge.setup(new JSONObject(fixture), count); return null; }).get(60, TimeUnit.SECONDS);
            if(appDriver){
                KanataP7AppLegacyMigrationDriver.runSigned(host,test,worker,bridge.snapshot,bridge.stage,bridge.password,bridge.guard,()->bridge.active.set(false));
                worker.submit(() -> { bridge.verifyUnpublished(); return null; }).get(30, TimeUnit.SECONDS);
                return;
            }
            instrument.runOnMainSync(() -> {
                WebView web = new WebView(host);
                view.set(web);
                var settings = web.getSettings();
                settings.setJavaScriptEnabled(true);
                settings.setBlockNetworkLoads(true);
                settings.setAllowFileAccess(false);
                settings.setAllowContentAccess(false);
                settings.setJavaScriptCanOpenWindowsAutomatically(false);
                web.setWebViewClient(new WebViewClient() {
                    @Override public boolean shouldOverrideUrlLoading(WebView ignored, WebResourceRequest request) { return true; }
                });
                web.addJavascriptInterface(bridge, "P7MigrationFixture");
                String html = "<!doctype html><meta http-equiv=\"Content-Security-Policy\" "
                        + "content=\"default-src 'none'; script-src 'unsafe-inline'\"><script>"
                        + script.replace("</script", "<\\/script") + "</script>";
                web.loadDataWithBaseURL("https://p7-migration.invalid/", html, "text/html", "UTF-8", null);
            });
            assertTrue("P7 dynamic migration did not finish", bridge.done.await(180, TimeUnit.SECONDS));
            assertEquals("P7_DYNAMIC_MIGRATION_OK", bridge.outcome.get());
            worker.submit(() -> { bridge.verifyUnpublished(); return null; }).get(30, TimeUnit.SECONDS);
        } finally {
            bridge.active.set(false);
            instrument.runOnMainSync(() -> {
                WebView web = view.getAndSet(null);
                if (web != null) {
                    web.removeJavascriptInterface("P7MigrationFixture");
                    web.stopLoading();
                    web.destroy();
                }
            });
            try { worker.submit(() -> { bridge.close(); return null; }).get(30, TimeUnit.SECONDS); }
            finally { worker.shutdownNow(); }
        }
    }

    static void seedInputsOnly(Context host,int count)throws Exception{
        if(count!=55&&count!=105&&count!=52&&count!=3)throw new IllegalArgumentException("P7_FIXTURE_COUNT");
        Context test=InstrumentationRegistry.getInstrumentation().getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(host,test);
        String fixture;
        try(var in=test.getAssets().open(count==55?"kanata-p7-legacy-migration-v1.json":count==52?"kanata-p7-legacy-migration-v1-52-large.json":count==3?"kanata-p7-legacy-migration-v1-3-large-write.json":"kanata-p7-legacy-migration-v1-105.json")){
            fixture=new String(in.readAllBytes(),StandardCharsets.UTF_8);
        }
        var bridge=new Bridge(host,test,null);
        try{bridge.seed(new JSONObject(fixture));}
        finally{if(bridge.password!=null)Arrays.fill(bridge.password,'\0');}
    }

    private static void verifyCanonicalExtensions() throws Exception {
        var row = new JSONObject("{\"id\":\"m\",\"content\":\"hello\",\"lifeSources\":[],\"unknown\":{\"b\":[null,false,1.0],\"a\":\"🚀\"}}");
        String expected = KanataP7MigrationJsonFingerprint.legacyMessageExtensions(row);
        assertEquals(expected, KanataP7MigrationJsonFingerprint.storedMessageExtensions(
                "{\"unknown\":{\"a\":\"🚀\",\"b\":[null,false,1]}}"));
        assertNotEquals(expected, KanataP7MigrationJsonFingerprint.storedMessageExtensions(
                "{\"unknown\":{\"a\":\"🚀\",\"b\":[null,0,1]}}"));
        assertNotEquals(expected, KanataP7MigrationJsonFingerprint.storedMessageExtensions("{}"));
    }

    public static final class Bridge {
        private final Context host, test;
        private final ExecutorService worker;
        private final CountDownLatch done = new CountDownLatch(1);
        private final AtomicBoolean active = new AtomicBoolean(true);
        private final AtomicReference<String> outcome = new AtomicReference<>();
        private KanataDurableTxControl.StableControlLock lock;
        private KanataP7LegacyMigrationSnapshot snapshot;
        private KanataP7LegacyMigrationStage stage;
        private Runnable guard;
        private char[] password;
        private java.nio.file.Path primary;
        private byte[] originalWire;
        private boolean interruptArmed;
        private int fixtureInserts;

        Bridge(Context host, Context test, ExecutorService worker) {
            this.host = host; this.test = test; this.worker = worker;
        }
        void seed(JSONObject fixture)throws Exception{
            assertEquals("kanata-p7-legacy-migration-v1", fixture.getString("format"));
            var root = KanataDurableTxControl.defaultControlRoot(host);
            var dir = host.getFilesDir().toPath().resolve("formyself");
            assertFalse(root.exists());
            assertFalse(Files.exists(dir));
            Files.createDirectory(dir);
            var pages = Files.createDirectory(dir.resolve("kanata-pages-v1"));
            primary = dir.resolve("kanata-v1.enc");
            originalWire = fixture.getString("primary").getBytes(StandardCharsets.US_ASCII);
            Files.write(primary, originalWire, StandardOpenOption.CREATE_NEW);
            var archives = fixture.getJSONArray("archivePages");
            for (int i = 0; i < archives.length(); i++) {
                var page = archives.getJSONObject(i);
                String key = page.getString("key");
                assertTrue(key.matches("[a-f0-9]{64}"));
                Files.write(pages.resolve(key + ".enc"), page.getString("wire").getBytes(StandardCharsets.US_ASCII),
                        StandardOpenOption.CREATE_NEW);
            }
            password = "字🙂-test-only".toCharArray();
            var prefs = host.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, Context.MODE_PRIVATE);
            assertTrue(prefs.getAll().isEmpty());
            String verifier = KanataP7PersistedAuthProbe.buildNativeCandidateVerifier(password);
            assertTrue(prefs.edit().putString("my_master_password_verifier_v1", verifier)
                    .putString("my_password_vault_encrypted", fixture.getString("rotationVaultRecords"))
                    .putString("my_password_vault_categories_encrypted", fixture.getString("rotationVaultCategories")).commit());
            assertTrue(KanataP7PersistedAuthProbe.verifyValue(
                    KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()), password));
        }
        void setup(JSONObject fixture,int count)throws Exception{
            seed(fixture);
            var root=KanataDurableTxControl.defaultControlRoot(host);
            var prefs=host.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
            String verifier=KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
            KanataSqlitePlugin.closeAdmission();
            long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            JSONObject header = KanataKeyEnvelope.newHeader();
            byte[] kek = KanataP7NativeCredentialKdf.derive(password, header.getString("salt"));
            try {
            lock = KanataDurableTxControl.acquireControlLock(root.getCanonicalFile());
            guard = () -> {
                if (!active.get() || !KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(sqliteEpoch)
                        || !KanataDurableWriterCoordinator.isClosedAndDrainedAt(writerEpoch)
                        || !verifier.equals(KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()))) throw new IllegalStateException();
                try {
                    var live = android.system.Os.lstat(lock.lockFile.getPath());
                    if (live.st_dev != lock.dev || live.st_ino != lock.ino) throw new IllegalStateException();
                } catch (Exception refused) { throw new IllegalStateException(); }
            };
            var source = new KanataP7LegacyMigrationSource(host, guard, 2 * 1024 * 1024);
            snapshot = KanataP7LegacyMigrationSnapshot.open(source, password, 10, 200);
            assertEquals(fixture.getString("primaryHash"), snapshot.primaryFingerprint());
            assertEquals(count, snapshot.activeCount() + snapshot.archivedCount());
            stage = KanataP7LegacyMigrationStage.openRehearsal(host, test, snapshot, guard, lock, header, kek,
                    KanataP7LegacyMigrationCandidate.authDigest(verifier));
            } finally { Arrays.fill(kek, (byte) 0); }
        }

        @JavascriptInterface public String invoke(String request) {
            if (request == null || request.length() > 2 * 1024 * 1024 || !active.get()) return refusal("P7_MIGRATION_DRIVER_REFUSED");
            try {
                return worker.submit(() -> dispatch(new JSONObject(request))).get(30, TimeUnit.SECONDS);
            } catch (Exception refused) {
                return refusal("P7_MIGRATION_DRIVER_REFUSED");
            }
        }

        private String dispatch(JSONObject request) throws Exception {
            String op = request.getString("op");
            if ("rollback".equals(op)) { stage.rollback(); return ok(JSONObject.NULL); }
            if ("fail".equals(op)) {
                String code = request.optString("code");
                signal(code.matches("[A-Z0-9_]{1,96}") ? code : "P7_MIGRATION_DEVICE_FAILED");
                return ok(JSONObject.NULL);
            }
            guard.run();
            if (outcome.get() != null) return refusal("P7_MIGRATION_DRIVER_REFUSED");
            switch (op) {
                case "current": return ok(JSONObject.NULL);
                case "header": {
                    byte[] bytes = snapshot.readHeader(password);
                    try {
                        return ok(new JSONObject().put("primaryFingerprint", snapshot.primaryFingerprint())
                                .put("dataset", snapshot.dataset()).put("version", snapshot.version())
                                .put("archiveCount", snapshot.archiveKeys().size())
                                .put("json", new String(bytes, StandardCharsets.UTF_8)));
                    } finally { Arrays.fill(bytes, (byte) 0); }
                }
                case "archive": {
                    String key = request.getString("key");
                    byte[] bytes = snapshot.readArchive(key, password);
                    try {
                        return ok(new JSONObject().put("primaryFingerprint", snapshot.primaryFingerprint())
                                .put("key", key).put("json", new String(bytes, StandardCharsets.UTF_8)));
                    } finally { Arrays.fill(bytes, (byte) 0); }
                }
                case "verify-source":
                    snapshot.verifyAll();
                    return ok(new JSONObject().put("primaryFingerprint", snapshot.primaryFingerprint())
                            .put("archiveCount", snapshot.archiveKeys().size()));
                case "begin": stage.begin(); return ok(JSONObject.NULL);
                case "commit": stage.commit(); return ok(JSONObject.NULL);
                case "query": return ok(stage.query(request.getString("id"), request.getJSONArray("args")));
                case "execute": {
                    String id = request.getString("id");
                    if (interruptArmed && stage.isMessageInsert(id) && ++fixtureInserts == 3) {
                        interruptArmed = false;
                        return refusal("P7_MIGRATION_TEST_INTERRUPTION");
                    }
                    return ok(stage.execute(id, request.getJSONArray("args")));
                }
                case "arm-test-interruption":
                    interruptArmed = true; fixtureInserts = 0; return ok(JSONObject.NULL);
                case "rollback-proof": return ok(stage.rollbackProof());
                case "write-count": return ok(stage.writeCount());
                case "finish":
                    stage.verifyMessageProvenanceMutationRehearsal();
                    stage.finish(request.getString("sourceFingerprint"), request.getJSONObject("counts"), request.getInt("verifiedTableCount"));
                    verifyUnpublished();
                    signal("P7_DYNAMIC_MIGRATION_OK");
                    return ok(JSONObject.NULL);
                default: return refusal("P7_MIGRATION_DRIVER_REFUSED");
            }
        }

        void verifyUnpublished() throws Exception {
            guard.run();
            snapshot.verifyAll();
            assertArrayEquals(originalWire, Files.readAllBytes(primary));
            var root = KanataDurableTxControl.defaultControlRoot(host);
            assertFalse(new java.io.File(root, "head.json").exists());
            assertFalse(new java.io.File(root, "generations").exists());
            assertFalse(new java.io.File(root, "installation.json").exists());
        }
        void signal(String code) { if (outcome.compareAndSet(null, code)) done.countDown(); }
        private static String ok(Object value) throws Exception {
            return new JSONObject().put("ok", true).put("value", value).toString();
        }
        private static String refusal(String code) {
            return "{\"ok\":false,\"code\":\"" + code + "\"}";
        }
        void close() throws Exception {
            active.set(false);
            try { if (stage != null) stage.close(); }
            finally {
                try { if (lock != null) lock.close(); }
                finally { if (password != null) Arrays.fill(password, '\0'); }
            }
        }
    }
}
