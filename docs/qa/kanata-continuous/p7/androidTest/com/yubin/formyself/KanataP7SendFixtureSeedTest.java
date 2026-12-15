package com.yubin.formyself;

import android.content.Context;
import android.database.Cursor;
import android.util.AtomicFile;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.*;

/** Seeds an empty already initialized P7 QA database; never used to certify send/edit or ship in the app. */
@RunWith(AndroidJUnit4.class)
public final class KanataP7SendFixtureSeedTest {
    @Test public void seedPreviouslyOpenedEmptyAppDatabase() throws Exception {
        Context ctx = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String password = InstrumentationRegistry.getArguments().getString("p7QaPassword");
        // Hosted UI fixture invokes this after observing real enrollment and stopping the app.
        // Reuse its existing synthetic-only argument, before this fixture writes anything.
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals("com.yubin.formyself.p7qa", ctx.getPackageName());
        assertTrue("Missing or invalid synthetic credential", password != null && password.matches("Synthetic-P7-[a-f0-9]{16}"));
        char[] candidate = password.toCharArray();
        try {
            assertTrue("App-enrolled Auth verifier not verified by native probe",
                    KanataP7PersistedAuthProbe.verifyPersisted(ctx, candidate));
        } finally {
            Arrays.fill(candidate, '\0');
        }
        seedPreviouslyOpenedEmptyAppDatabase(ctx, password,
                InstrumentationRegistry.getArguments().getString("p7QaReadScale"));
    }

    static File seedPreviouslyOpenedEmptyAppDatabase(Context ctx, String password, String readScale) throws Exception {
        assertTrue(BuildConfig.DEBUG && BuildConfig.KANATA_P7_SYNTHETIC && !BuildConfig.KANATA_M2_SYNTHETIC);
        assertEquals("com.yubin.formyself.p7qa", ctx.getPackageName());
        assertNotNull(password);
        assertTrue(password.matches("Synthetic-P7-[a-f0-9]{16}"));
        assertTrue(readScale == null || "100000".equals(readScale));
        File root = KanataDurableTxControl.defaultControlRoot(ctx);
        KanataDurableTxControl.AuthoritativeState state = KanataDurableTxControl.probe(ctx, root,
                KanataDurableTxControl.AndroidKeyStoreBackend.INSTANCE, KanataDurableTxControl.FaultInjector.NONE);
        assertTrue(state.initialized && !state.blocked && "READY".equals(state.recoveryAction));
        assertNotNull(state.headRecord);
        assertEquals(KanataDurableTxControl.STATE_FINALIZED, state.headRecord.state);
        assertTrue(state.headRecord.activeGenerationId.startsWith("gen-"));
        File file = KanataDurableTxControl.generationDbFile(root, state.headRecord.activeGenerationId);
        JSONObject header = KanataKeyEnvelope.readHeader(new AtomicFile(
                KanataDurableTxControl.generationEnvelopeFile(root, state.headRecord.activeGenerationId)));
        System.loadLibrary("sqlcipher");
        byte[] bytes = password.getBytes(StandardCharsets.UTF_8);
        byte[] kek = null, dek = null, raw = null;
        try {
            kek = KanataP7IsolatedBootstrap.deriveLocalKek(bytes, header.getString("salt"));
            dek = KanataKeyEnvelope.unwrap(kek, header);
            raw = KanataKeyEnvelope.rawSqlCipherKey(dek);
            JSONObject fixture = readFixture();
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), raw, null,
                    SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS, (unused, failure) -> {}, null)) {
                db.setForeignKeyConstraintsEnabled(true);
                String owner = scalar(db, "SELECT user_id FROM dataset_metadata WHERE singleton=1");
                assertTrue(owner.startsWith("p7-"));
                assertEquals("0", scalar(db, "SELECT count(*) FROM worlds"));
                assertEquals("0", scalar(db, "SELECT count(*) FROM messages"));
                db.beginTransactionNonExclusive();
                try {
                    JSONArray commands = fixture.getJSONArray("commands");
                    assertTrue(commands.length() > 0 && commands.length() < 200);
                    for (int i = 0; i < commands.length(); i++) {
                        JSONObject cmd = commands.getJSONObject(i);
                        String sql = cmd.getString("sql");
                        assertTrue(sql.matches("^INSERT INTO (worlds|character_cards|card_versions|world_identities|character_instances|conversations|conversation_participants)\\([a-z_,]+\\) VALUES\\([?,]+\\)$"));
                        JSONArray args = cmd.getJSONArray("params");
                        Object[] bind = new Object[args.length()];
                        for (int j = 0; j < bind.length; j++) {
                            Object entry = args.get(j);
                            bind[j] = entry == JSONObject.NULL ? null : "__P7_ACTIVE_DATASET_OWNER__".equals(entry) ? owner : entry;
                        }
                        db.execSQL(sql, bind);
                    }
                    if (readScale != null) seedReadDiagnostic(db, fixture);
                    try (Cursor row = db.rawQuery("PRAGMA foreign_key_check", new Object[0])) { assertFalse(row.moveToFirst()); }
                    assertEquals(readScale == null ? "0" : "100000", scalar(db, "SELECT count(*) FROM messages"));
                    assertEquals("1", scalar(db, "SELECT count(*) FROM conversations"));
                    db.setTransactionSuccessful();
                } finally { db.endTransaction(); }
            }
        } finally {
            Arrays.fill(bytes, (byte)0);
            if (kek != null) Arrays.fill(kek, (byte)0);
            if (dek != null) Arrays.fill(dek, (byte)0);
            if (raw != null) Arrays.fill(raw, (byte)0);
        }
        return file;
    }

    private static void seedReadDiagnostic(SQLiteDatabase db, JSONObject fixture) throws Exception {
        JSONObject growth = fixture.getJSONObject("readQuery100k");
        String sql = growth.getString("sql");
        JSONArray args = growth.getJSONArray("seedArgs");
        assertEquals(5, args.length());
        assertEquals(100000, args.getInt(0));
        String world = fixture.getString("worldId");
        String conversation = fixture.getString("conversationId");
        assertEquals(conversation, args.getString(1));
        assertEquals(world, args.getString(2));
        assertEquals(conversation, args.getString(3));
        db.execSQL(sql, new Object[] { 100000, conversation, world, conversation, args.getString(4) });
        String update = "UPDATE messages SET content=?, revision=revision+1 WHERE world_id=? AND conversation_id=? AND id=?";
        db.execSQL(update, new Object[] { "P7_READ_QUERY_OLDEST", world, conversation, conversation + "-history-1" });
        db.execSQL(update, new Object[] { "P7_READ_QUERY_LATEST", world, conversation, conversation + "-history-100000" });
        assertEquals("2", scalar(db, "SELECT count(*) FROM messages WHERE content IN ('P7_READ_QUERY_OLDEST','P7_READ_QUERY_LATEST')"));
    }

    private static JSONObject readFixture() throws Exception {
        try (InputStream input = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("kanata-p7-send-fixture.json");
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] b = new byte[4096];
            for (int n; (n = input.read(b)) != -1;) {
                assertTrue(out.size() + n < 256 * 1024);
                out.write(b, 0, n);
            }
            return new JSONObject(out.toString("UTF-8"));
        }
    }

    private static String scalar(SQLiteDatabase db, String query) {
        try (Cursor row = db.rawQuery(query, new Object[0])) {
            assertTrue(row.moveToFirst());
            String result = row.getString(0);
            assertFalse(row.moveToNext());
            return result;
        }
    }
}
