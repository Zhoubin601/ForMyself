package com.yubin.formyself;

import android.os.Process;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static androidx.test.espresso.action.ViewActions.*;

@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinaryCapacitorChatTest {
    private static final String SOURCE = "真实 WebView 命令写入";
    private static final String PLUGIN = "window.Capacitor.Plugins.KanataP7NativeChat";
    private static final String SLOT = "window.__p7OrdinaryBridgeResult";

    private static String eval(ActivityScenario<MainActivity> ui, String js) throws Exception {
        var answer = new CompletableFuture<String>();
        ui.onActivity(a -> a.getBridge().getWebView().evaluateJavascript(js, answer::complete));
        return answer.get(30, TimeUnit.SECONDS);
    }

    private static void ready(ActivityScenario<MainActivity> ui) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 45_000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if ("true".equals(eval(ui, "Boolean(window.Capacitor && window.Capacitor.Plugins && " + PLUGIN
                    + " && typeof " + PLUGIN + ".adopt==='function')"))) return;
            Thread.sleep(200);
        }
        throw new AssertionError("P7_CAPACITOR_CHAT_PLUGIN_NOT_REGISTERED");
    }

    private static void launch(ActivityScenario<MainActivity> ui, String method, JSONObject data) throws Exception {
        eval(ui, "(function(){" + SLOT + "=null; Promise.resolve(" + PLUGIN + "." + method + "(" + data.toString()
                + ")).then(v=>" + SLOT + "={ok:true,value:v??null},()=>" + SLOT + "={ok:false});return true})()");
    }

    private static JSONObject result(ActivityScenario<MainActivity> ui) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 60_000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            String raw = eval(ui, SLOT + "===undefined||" + SLOT + "===null?null:JSON.stringify(" + SLOT + ")");
            if (!"null".equals(raw)) {
                Object decoded = new org.json.JSONTokener(raw).nextValue();
                if (decoded instanceof String json) return new JSONObject(json);
            }
            Thread.sleep(100);
        }
        throw new AssertionError("P7_CAPACITOR_CHAT_CALLBACK_TIMEOUT");
    }

    private static JSONObject command(ActivityScenario<MainActivity> ui, JSONObject session, JSONObject command) throws Exception {
        launch(ui, "execute", new JSONObject().put("session", session).put("command", command));
        return result(ui);
    }

    private static void awaitFocusedActivity(ActivityScenario<MainActivity> ui)throws Exception{
        // Raw Capacitor calls must not launch the password window while an
        // emulator Activity is still acquiring focus. Observe the actual
        // precondition; do not force focus, bypass Espresso or replay adopt.
        long deadline=android.os.SystemClock.elapsedRealtime()+20_000L;
        int consecutive=0;
        do{
            var focused=new java.util.concurrent.atomic.AtomicBoolean(false);
            ui.onActivity(a->focused.set(a.hasWindowFocus()
                    &&a.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                    &&!a.getWindow().getDecorView().isLayoutRequested()));
            if(focused.get()){
                if(++consecutive==2)return;
            }else consecutive=0;
            Thread.sleep(100);
        }while(android.os.SystemClock.elapsedRealtime()<deadline);
        throw new AssertionError("P7_NATIVE_AUTH_HOST_NOT_FOCUSED");
    }

    private static JSONObject adopt(ActivityScenario<MainActivity> ui, String password) throws Exception {
        awaitFocusedActivity(ui);
        launch(ui, "adopt", new JSONObject());
        enterDialog(password);
        return result(ui);
    }

    private static void enterDialog(String password) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 30_000;
        for (;;) {
            try {
                onView(isAssignableFrom(android.widget.EditText.class)).inRoot(isDialog()).perform(replaceText(password));
                break;
            } catch (RuntimeException | AssertionError notYet) {
                if (android.os.SystemClock.elapsedRealtime() >= deadline) throw notYet;
                Thread.sleep(150);
            }
        }
        onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click());
    }

    private static JSONObject read(String world, String conversation) throws Exception {
        return new JSONObject().put("type", "readConversation").put("worldId", world).put("conversationId", conversation);
    }

    private static JSONObject send(String world, String conversation, String message) throws Exception {
        return new JSONObject().put("type", "sendMessage").put("worldId", world)
                .put("conversationId", conversation).put("text", message);
    }

    private static String findSource(JSONObject reply) throws Exception {
        assertTrue(reply.getBoolean("ok"));
        var page = reply.getJSONObject("value").getJSONObject("data").getJSONArray("messages");
        String id = null;
        for (int i = 0; i < page.length(); i++) {
            var row = page.getJSONObject(i);
            if (SOURCE.equals(row.getString("text"))) {
                assertNull("Only one source message may be present", id);
                assertEquals("user", row.getString("role"));
                id = row.getString("id");
            }
        }
        return id;
    }

    // The ordinary matrix is not permitted to expose the rehearsal bridge.
    @Test public void rehearsalBridgeAbsentFromNormalBuild() {
        org.junit.Assume.assumeFalse(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL);
        try (var ui = ActivityScenario.launch(MainActivity.class)) {
            ui.onActivity(a -> {
                assertNull(a.getBridge().getPlugin("KanataP7NativeChat"));
                assertNull(a.getBridge().getPlugin("KanataP7NativePortableSettings"));
            });
        }
    }

    @Test public void ordinaryUnverifiedAuthorityMountsNoLegacyAuth()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();
        org.junit.Assume.assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("p7DisposableOrdinaryEmulator")));
        org.junit.Assume.assumeFalse(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL);
        var context=instr.getTargetContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,instr.getContext());
        var root=KanataDurableTxControl.defaultControlRoot(context);
        assertFalse(new java.io.File(root,"head.json").exists());
        var marker=new java.io.File(context.getNoBackupFilesDir(),KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        assertFalse(marker.exists());
        byte[] sentinel="synthetic-authority-blocked-ui".getBytes(StandardCharsets.US_ASCII);
        java.nio.file.Files.write(marker.toPath(),sentinel,java.nio.file.StandardOpenOption.CREATE_NEW);
        var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,android.content.Context.MODE_PRIVATE);
        String oldFixture="synthetic-old-password-do-not-load";
        assertTrue(prefs.edit().putString("my_master_password",oldFixture).commit());
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            ui.onActivity(a->assertNull(a.getBridge().getPlugin("KanataP7NativeChat")));
            waitDom(ui,"document.querySelector('[data-test=p7-storage-authority-blocked]')");
            assertEquals("0",eval(ui,"performance.getEntriesByName('app:appearance-ready').length"));
            assertFalse("true".equals(eval(ui,"document.body.innerText.includes("+JSONObject.quote(oldFixture)+")")));
        }
        assertArrayEquals(sentinel,java.nio.file.Files.readAllBytes(marker.toPath()));
        assertEquals(oldFixture,prefs.getString("my_master_password",null));
        assertFalse(new java.io.File(root,"head.json").exists());
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var proof=new android.os.Bundle();proof.putString("ordinaryAuthorityBlockedUiNativePid",String.valueOf(Process.myPid()));
        proof.putString("ordinaryAuthorityBlockedUiNoLegacyMount","true");instr.sendStatus(0,proof);
    }

    private static final String UI_SOURCE = "实际应用界面保存消息";

    private static void waitDom(ActivityScenario<MainActivity> ui, String predicate) throws Exception {
        long deadline = android.os.SystemClock.elapsedRealtime() + 60_000;
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if ("true".equals(eval(ui, "Boolean(" + predicate + ")"))) return;
            Thread.sleep(100);
        }
        throw new AssertionError("P7_NATIVE_CHAT_UI_STATE_TIMEOUT: " + predicate);
    }

    // Observe the exact terminal state rather than report an arbitrary
    // 60s timeout as a functional failure. No retry, no relaxed result or
    // native authorization deadline. Record fixed counts only.
    private static void waitGroupReplyFinished(ActivityScenario<MainActivity> ui,String rows) throws Exception {
        waitGroupReplyFinished(ui,rows,2);
    }
    private static void waitGroupReplyFinished(ActivityScenario<MainActivity> ui,String rows,int expectedCount) throws Exception {
        assertTrue(expectedCount==2||expectedCount==3);
        long started=android.os.SystemClock.elapsedRealtime(), deadline=started+180_000;
        String sample="UNKNOWN";
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            sample=eval(ui,"(function(){let r="+control("p7-native-chat-rehearsal")+
                    ",b="+control("p7-native-group-full-reply")+
                    ",n="+rows+".length;let status=r?.querySelector('[role=status]')?.textContent;"+
                    "if(n==="+expectedCount+"&&b?.disabled&&r?.getAttribute('aria-busy')==='false'&&status==='群聊离线模型回复及用量已保存并读回。')return 'PASS';"+
                    "if(r?.getAttribute('aria-busy')==='true')return 'BUSY_'+n;"+
                    "if(!b)return 'LOCKED_'+n;"+
                    "return 'TERMINAL_'+n;})()");
            if("\"PASS\"".equals(sample)){
                var marker=new android.os.Bundle();marker.putString("ordinaryGroupUiReplyElapsedMs",String.valueOf(android.os.SystemClock.elapsedRealtime()-started));
                InstrumentationRegistry.getInstrumentation().sendStatus(0,marker);return;
            }
            if(sample.matches("\"(LOCKED|TERMINAL)_[0-9]+\""))
                throw new AssertionError("P7_GROUP_UI_TERMINAL: "+sample);
            Thread.sleep(100);
        }
        throw new AssertionError("P7_GROUP_UI_WAIT_EXPIRED: "+(sample.matches("\"BUSY_[0-9]+\"")?sample:"UNKNOWN"));
    }

    private static String control(String name) {
        return "document.querySelector('[data-test=" + name + "]')";
    }

    private static void clickControl(ActivityScenario<MainActivity> ui, String name) throws Exception {
        String el = control(name);
        waitDom(ui, el + "&&!" + el + ".disabled");
        eval(ui, el + ".click()");
    }

    private static void choose(ActivityScenario<MainActivity> ui, String name, String id) throws Exception {
        String el = "Array.from(document.querySelectorAll('[data-test=" + name + "]')).find(e=>e.dataset.id==="
                + JSONObject.quote(id) + ")";
        waitDom(ui, el + "&&!" + el + ".disabled");
        eval(ui, el + ".click()");
    }

    private static String messageMatch() {
        return "Array.from(document.querySelectorAll('[data-test=p7-native-messages] li')).filter(e=>e.textContent==="
                + JSONObject.quote(UI_SOURCE) + ")";
    }

    @Test public void ordinaryNativeChatUiRoundTrip() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var args = InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context = instr.getTargetContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(args.getString("p7MigratedRotationRollback"));
        boolean writing = "true".equals(args.getString("p7NativeChatUiWrite"));
        String password = rollback ? "字🙂-test-only" : "轮换🙂-next-only";
        String wrong = rollback ? "轮换🙂-next-only" : "字🙂-test-only";
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", before.reasonCode);
        var unchosen = rollback ? before.headRecord.targetGeneration : before.headRecord.previousGeneration;
        var db = KanataDurableTxControl.generationDbFile(root, unchosen.generationId);
        String hash = KanataDurableTxControl.sha256FileHex(db);
        JSONObject fixture;
        try (var in = instr.getContext().getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
            fixture = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        String world = fixture.getString("worldId"), conversation = fixture.getString("conversationId");
        try (var ui = ActivityScenario.launch(MainActivity.class)) {
            waitDom(ui, control("p7-native-chat-rehearsal"));
            assertEquals("true", eval(ui, "document.querySelector('input[type=password]')===null"));
            clickControl(ui, "p7-native-chat-unlock");
            enterDialog(wrong);
            waitDom(ui, control("p7-native-chat-unlock") + "&&!" + control("p7-native-chat-unlock") + ".disabled");
            assertEquals("false", eval(ui, "Boolean(" + control("p7-native-world") + ")"));
            clickControl(ui, "p7-native-chat-unlock");
            enterDialog(password);
            choose(ui, "p7-native-world", world);
            choose(ui, "p7-native-conversation", conversation);
            waitDom(ui, control("p7-native-draft") + "&&!" + control("p7-native-draft") + ".disabled");
            String match = messageMatch();
            if (writing) {
                assertEquals("0", eval(ui, match + ".length"));
                eval(ui, "(function(){const el=" + control("p7-native-draft") + ";el.value="
                        + JSONObject.quote(UI_SOURCE) + ";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui, "p7-native-save");
            }
            waitDom(ui, match + ".length===1");
            assertEquals("1", eval(ui, match + ".length"));
            clickControl(ui, "p7-native-chat-lock");
            waitDom(ui, "!" + control("p7-native-messages"));
            clickControl(ui, "p7-native-chat-unlock");
            enterDialog(password);
            choose(ui, "p7-native-world", world);
            choose(ui, "p7-native-conversation", conversation);
            waitDom(ui, match + ".length===1");
            ui.moveToState(Lifecycle.State.STARTED);
            ui.moveToState(Lifecycle.State.RESUMED);
            waitDom(ui, "!" + control("p7-native-messages"));
            waitDom(ui, control("p7-native-chat-unlock"));
            assertEquals("true", eval(ui, "document.querySelector('input[type=password]')===null"));
        }
        var after = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", after.reasonCode);
        assertEquals(hash, KanataDurableTxControl.sha256FileHex(db));
        var status = new android.os.Bundle();
        status.putString(writing ? "ordinaryNativeChatUiWritePid" : "ordinaryNativeChatUiColdPid", String.valueOf(Process.myPid()));
        instr.sendStatus(0, status);
    }

    private static final String FRESH_UI_SOURCE = "首次建库原生界面保存消息";

    @Test public void ordinaryFreshRestoredUiColdRoundTrip() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7FreshRestoredUiCold"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO",before.reasonCode);
        assertEquals(args.getString("p7FreshRestoreExpectedHead"),before.headRecord.recordDigest);
        assertEquals(args.getString("p7FreshRestoreSelected"),before.headRecord.activeGenerationId);
        assertEquals(args.getString("p7FreshRestoreDirection"),before.headRecord.decisionDirection);
        boolean target=KanataDurableTxControl.DIR_TARGET.equals(before.headRecord.decisionDirection);
        var source=KanataDurableTxControl.generationDbFile(root,args.getString("p7FreshRestoreOriginalGen"));
        var other=KanataDurableTxControl.generationDbFile(root,target?before.headRecord.previousGeneration.generationId:before.headRecord.targetGeneration.generationId);
        String originalHash=KanataDurableTxControl.sha256FileHex(source),otherHash=KanataDurableTxControl.sha256FileHex(other);
        assertEquals(args.getString("p7FreshRestoreOriginalHash"),originalHash);
        JSONObject fixture;
        try(var in=instr.getContext().getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String text="Fresh restored native UI message",master="Synthetic-P7-ordinary-stage-4681",id;
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock"));
            assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null"));
            assertEquals("true",eval(ui,"Boolean("+control("p7-native-backup-export")+")"));
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog("wrong-fixture-password");
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            assertEquals("false",eval(ui,"Boolean("+control("p7-native-world")+")"));
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog(master);
            choose(ui,"p7-native-world",world);
            choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
            waitDom(ui,uiRowsWith("Fresh restored selected native write")+".length===1");
            assertEquals(args.getString("p7FreshRestoreMessageId"),uiRowId(ui,uiRowsWith("Fresh restored selected native write")+"[0]"));
            assertEquals("true",eval(ui,"Boolean("+control("p7-native-full-reply")+")"));
            assertEquals("true",eval(ui,"Boolean("+control("p7-native-synthetic-reply")+")"));
            String post=args.getString("p7FreshFullSourceId");
            assertEquals(target?"false":"true",eval(ui,"Array.from(document.querySelectorAll('[data-test=p7-native-messages] [data-id]')).some(el=>el.dataset.id==="+JSONObject.quote(post)+")"));
            String rows=uiRowsWith(text);
            if(!cold){
                assertEquals("0",eval(ui,rows+".length"));
                eval(ui,"(function(){const el="+control("p7-native-draft")+";el.value="+JSONObject.quote(text)
                        +";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");
            }
            waitDom(ui,rows+".length===1");
            id=uiRowId(ui,rows+"[0]");
            assertTrue(id.matches("[0-9a-f-]{36}"));
            if(cold)assertEquals(args.getString("p7FreshRestoredUiMessageId"),id);
            ui.moveToState(Lifecycle.State.STARTED);
            ui.moveToState(Lifecycle.State.RESUMED);
            waitDom(ui,"!"+control("p7-native-messages"));
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog(master);
            choose(ui,"p7-native-world",world);
            choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,rows+".length===1");
            assertEquals(id,uiRowId(ui,rows+"[0]"));
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals(originalHash,KanataDurableTxControl.sha256FileHex(source));
        assertEquals(otherHash,KanataDurableTxControl.sha256FileHex(other));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();
        marker.putString("ordinaryFreshRestoredUiPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshRestoredUiMessage",id);
        marker.putString("ordinaryFreshRestoredUiCold",String.valueOf(cold));
        marker.putString("ordinaryFreshRestoredUiDirection",before.headRecord.decisionDirection);
        instr.sendStatus(0,marker);
    }

    private static void enterVaultField(String hint,String value)throws Exception{
        long deadline=android.os.SystemClock.elapsedRealtime()+30_000;
        for(;;){
            try{onView(withHint(hint)).inRoot(isDialog()).perform(scrollTo(),replaceText(value));return;}
            catch(RuntimeException|AssertionError notYet){
                if(android.os.SystemClock.elapsedRealtime()>=deadline)throw notYet;
                Thread.sleep(150);
            }
        }
    }

    private static void enterNewVaultRecord(boolean rotated)throws Exception{
        enterVaultField("软件或网站名称",rotated?"改密后原生新增条目":"原生界面新增条目");
        enterVaultField("账号",rotated?"rotated-ui-fixture-account":"ui-fixture-account");
        enterVaultField("新记录密码",rotated?"rotated-ui-fixture-secret-not-real":"ui-fixture-secret-not-real");
        enterVaultField("扩展字段名称","原生备注");
        enterVaultField("扩展字段内容",rotated?"rotated-ui-fixture-extra":"ui-fixture-extra");
        onView(withText("收藏")).inRoot(isDialog()).perform(scrollTo(),click());
        onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click());
    }

    // Real signed ordinary WebView action, but all sensitive form fields and
    // master password stay in the native secure dialogs; the renderer receives
    // only the result state. Distinct processes verify actual durable ciphertext.
    @Test public void ordinaryFreshVaultUiAddAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7VaultUiCold"));
        boolean rotated="true".equals(args.getString("p7VaultUiRotated"));
        boolean target="target".equals(args.getString("p7FreshRotationDirection"));
        String prior=args.getString("p7NativeVaultDigest");
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(rotated?"P7_ORDINARY_FIRSTGEN_ROTATION_FINALIZED_VETO":"P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        if(rotated)assertEquals(args.getString("p7FreshRotationExpectedHead"),before.headRecord.recordDigest);
        var db=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String dbHash=KanataDurableTxControl.sha256FileHex(db),head=before.headRecord.recordDigest;
        var original=new java.io.File(root,"ordinary-native-vault-source.v1");
        String originalHash=KanataDurableTxControl.sha256FileHex(original);
        var lane=rotated?new java.io.File(root,"ordinary-native-vault-selected-"+head):root;
        var priorFile=new java.io.File(lane,"ordinary-native-vault-revision-"+prior+".v1");
        var selectedBase=rotated?new java.io.File(db.getParentFile(),"ordinary-native-vault.v1"):original;
        String baseHash=KanataDurableTxControl.sha256FileHex(selectedBase);
        assertEquals(prior,KanataDurableTxControl.sha256FileHex(priorFile));
        String oldRevisionHead=KanataDurableTxControl.sha256FileHex(new java.io.File(lane,"ordinary-native-vault-revision-head.v1"));
        String control="p7-native-vault-editor";
        String master=rotated&&target?"原生改密🙂-fixture-only":"Synthetic-P7-ordinary-stage-4681";
        String rejected=rotated?(target?"Synthetic-P7-ordinary-stage-4681":"原生改密🙂-fixture-only"):"wrong-fixture-password";
        if(!cold){
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                waitDom(ui,control(control)+"&&!"+control(control)+".disabled");
                assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null"));
                launch(ui,"vaultEditor",new JSONObject().put("password","renderer-must-not-supply"));
                assertFalse(result(ui).getBoolean("ok"));
                clickControl(ui,control);
                enterVaultField("软件或网站名称","cancelled-fixture");
                onView(withId(android.R.id.button2)).inRoot(isDialog()).perform(click());
                waitDom(ui,control(control)+"&&!"+control(control)+".disabled");
                assertEquals(oldRevisionHead,KanataDurableTxControl.sha256FileHex(new java.io.File(lane,"ordinary-native-vault-revision-head.v1")));
                clickControl(ui,control);enterNewVaultRecord(rotated);enterDialog(rejected);
                waitDom(ui,control(control)+"&&!"+control(control)+".disabled");
                assertEquals(oldRevisionHead,KanataDurableTxControl.sha256FileHex(new java.io.File(lane,"ordinary-native-vault-revision-head.v1")));
                assertFalse(new java.io.File(lane,"ordinary-native-vault-append-intent.v1").exists());
                clickControl(ui,control);enterNewVaultRecord(rotated);enterDialog(master);
                waitDom(ui,"document.querySelector('[data-test=p7-native-vault-status]')?.textContent.includes('原生密码记录已保存')");
                assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null&&!document.body.innerText.includes('ui-fixture-secret-not-real')&&!document.body.innerText.includes('ui-fixture-account')"));
            }
        }
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        var binding=KanataDurableTxControl.freshNativeVaultEditBinding(context,assets,se,we,()->true);
        assertEquals(head,binding.head());assertEquals(rotated,binding.canEdit());
        if(cold)assertEquals(args.getString("p7VaultUiDigest"),binding.revision());else assertNotEquals(prior,binding.revision());
        char[] password=master.toCharArray();
        try{
            assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,password,se,we,()->true,head,plain->{
                var doc=new JSONObject(new String(plain,StandardCharsets.UTF_8));
                var records=doc.getJSONArray("records");assertEquals(rotated?3:2,records.length());
                assertEquals("p7-vault-test-1",records.getJSONObject(0).getString("id"));
                assertEquals(rotated?"selected-epoch-fixture-password":"fixture-recovered-not-a-real-password",records.getJSONObject(0).getString("password"));
                if(rotated){
                    assertFalse(records.getJSONObject(0).getBoolean("favorite"));
                    assertEquals("ui-fixture-secret-not-real",records.getJSONObject(1).getString("password"));
                }
                var added=records.getJSONObject(rotated?2:1);
                assertTrue(added.getString("id").matches("[a-f0-9-]{36}"));
                assertEquals(rotated?"改密后原生新增条目":"原生界面新增条目",added.getString("appName"));assertEquals(rotated?"rotated-ui-fixture-account":"ui-fixture-account",added.getString("account"));
                assertEquals(rotated?"rotated-ui-fixture-secret-not-real":"ui-fixture-secret-not-real",added.getString("password"));assertEquals("未分类",added.getString("category"));
                assertTrue(added.getBoolean("favorite"));assertEquals(1,added.getJSONArray("extraFields").length());
                assertEquals("原生备注",added.getJSONArray("extraFields").getJSONObject(0).getString("fieldName"));
                assertEquals(rotated?"rotated-ui-fixture-extra":"ui-fixture-extra",added.getJSONArray("extraFields").getJSONObject(0).getString("fieldValue"));
            }));
        }finally{java.util.Arrays.fill(password,'\0');}
        assertEquals(dbHash,KanataDurableTxControl.sha256FileHex(db));assertEquals(originalHash,KanataDurableTxControl.sha256FileHex(original));
        assertEquals(prior,KanataDurableTxControl.sha256FileHex(priorFile));
        assertEquals(baseHash,KanataDurableTxControl.sha256FileHex(selectedBase));
        assertEquals(head,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryFreshVaultUiPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshVaultUiRotated",String.valueOf(rotated));
        marker.putString("ordinaryFreshVaultUiCold",String.valueOf(cold));marker.putString("ordinaryFreshVaultUiDigest",binding.revision());
        instr.sendStatus(0,marker);
    }

    // Exercise the actual native password prompts and native direction buttons.
    // Every phase is started from an independent process by the disposable runner.
    @Test public void ordinaryFreshInitialRotationNativeCeremony() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        assertEquals("true",args.getString("p7FreshInitialRotation"));
        String phase=args.getString("p7FreshRotationPhase","STAGE");
        boolean target="target".equals(args.getString("p7FreshRotationDirection","target"));
        String old="Synthetic-P7-ordinary-stage-4681",next="原生改密🙂-fixture-only";
        var root=KanataDurableTxControl.defaultControlRoot(context);assertRotatedOrigin(root,true);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        String expectedBefore=switch(phase){
            case "STAGE" -> "P7_ORDINARY_ACTIVE_REHEARSAL_VETO";
            case "PREPARE" -> "P7_ORDINARY_FIRSTGEN_ROTATION_STAGED_VETO";
            case "DECIDE_TARGET","DECIDE_PREVIOUS" -> "P7_ORDINARY_FIRSTGEN_ROTATION_PREPARED_VETO";
            case "FINALIZE" -> "P7_ORDINARY_FIRSTGEN_ROTATION_DECIDED_VETO";
            default -> throw new AssertionError(phase);
        };
        assertEquals(expectedBefore,before.reasonCode);
        String original="STAGE".equals(phase)?before.headRecord.activeGenerationId:args.getString("p7FreshRotationOriginal");
        var originalFile=KanataDurableTxControl.generationDbFile(root,original);
        String originalHash=KanataDurableTxControl.sha256FileHex(originalFile);
        if(!"STAGE".equals(phase))assertEquals(args.getString("p7FreshRotationExpectedHead"),before.headRecord.recordDigest);
        // Native accepts no renderer credentials, decisions or HEAD pins.
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            eval(ui,"(()=>{const u=new URL(location.href);u.searchParams.set('p7NativeSharedRead','1');u.searchParams.set('p7NativeSharedWrite','1');location.replace(u.href)})()");
            waitDom(ui,control("p7-shared-native-settings")+"&&!"+control("p7-shared-native-settings")+".disabled");
            clickControl(ui,"p7-shared-native-settings");
            waitDom(ui,control("p7-active-native-settings"));
            waitDom(ui,control("p7-native-rotation")+"&&!"+control("p7-native-rotation")+".disabled");
            assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null"));
            launch(ui,"rotationCeremony",new JSONObject().put("direction","target"));
            assertFalse(result(ui).getBoolean("ok"));
            clickControl(ui,"p7-native-rotation");
            if("STAGE".equals(phase)){
                enterDialog(old);enterDialog(next);enterDialog("mismatched-confirmation");
            }else if("PREPARE".equals(phase)){
                enterDialog(old);enterDialog("wrong-fixture-password");
            }else if(phase.startsWith("DECIDE_")){
                clickRotationChoice("稍后");
            }else enterDialog(target?old:next);
            waitDom(ui,control("p7-native-rotation")+"&&!"+control("p7-native-rotation")+".disabled");
            var refused=KanataDurableTxControl.probe(context,root,null,null);
            assertEquals(before.headRecord.recordDigest,refused.headRecord.recordDigest);
            assertEquals(expectedBefore,refused.reasonCode);
            assertEquals(originalHash,KanataDurableTxControl.sha256FileHex(originalFile));

            clickControl(ui,"p7-native-rotation");
            switch(phase){
                case "STAGE" -> {enterDialog(old);enterDialog(next);enterDialog(next);}
                case "PREPARE" -> {enterDialog(old);enterDialog(next);}
                case "DECIDE_TARGET" -> {assertTrue(target);clickRotationChoice("启用新密码");enterDialog(old);enterDialog(next);}
                case "DECIDE_PREVIOUS" -> {assertFalse(target);clickRotationChoice("保留旧密码");enterDialog(old);}
                case "FINALIZE" -> enterDialog(target?next:old);
                default -> throw new AssertionError(phase);
            }
            String expectedText=switch(phase){
                case "STAGE" -> "新密码候选已封存";
                case "PREPARE" -> "改密准备完成";
                case "DECIDE_TARGET","DECIDE_PREVIOUS" -> "改密方向已保存";
                case "FINALIZE" -> "改密后的原生会话";
                default -> throw new AssertionError(phase);
            };
            try{waitDom(ui,"Array.from(document.querySelectorAll('[role=status]')).some(el=>el.textContent.includes("+JSONObject.quote(expectedText)+"))");}
            catch(AssertionError timeout){
                // Preserve the failure, but distinguish a durable stage from
                // an unperformed write or an asynchronous UI re-probe.
                var observed=KanataDurableTxControl.probe(context,root,null,null);
                var evidence=new android.os.Bundle();
                evidence.putString("ordinaryRotationFailureReason",observed.reasonCode);
                evidence.putString("ordinaryRotationFailureSameHead",String.valueOf(observed.headRecord!=null&&before.headRecord.recordDigest.equals(observed.headRecord.recordDigest)));
                evidence.putString("ordinaryRotationFailureSameDb",String.valueOf(originalHash.equals(KanataDurableTxControl.sha256FileHex(originalFile))));
                evidence.putString("ordinaryRotationFailureUi",eval(ui,"(()=>{const e=document.querySelector('[data-test=p7-native-rotation]');return {present:!!e,enabled:!!e&&!e.disabled,checking:document.body.innerText.includes('正在确认本地数据库'),refused:document.body.innerText.includes('本地数据库暂不可用')}})()"));
                instr.sendStatus(0,evidence);throw timeout;
            }
            assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null"));
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);assertRotatedOrigin(root,true);
        assertEquals(originalHash,KanataDurableTxControl.sha256FileHex(originalFile));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();
        marker.putString("ordinaryFreshRotationInitial","true");
        marker.putString("ordinaryFreshRotationNativeCeremony",phase);
        if("STAGE".equals(phase)){
            assertEquals("P7_ORDINARY_FIRSTGEN_ROTATION_STAGED_VETO",after.reasonCode);
            assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
            marker.putString("ordinaryFreshRotationPid",String.valueOf(Process.myPid()));
            marker.putString("ordinaryFreshRotationCold","false");
            marker.putString("ordinaryFreshRotationDigest",KanataDurableTxControl.freshRotationStageDigest(context,assets,after.headRecord.recordDigest));
            marker.putString("ordinaryFreshRotationHead",after.headRecord.recordDigest);
            marker.putString("ordinaryFreshRotationOriginal",original);
        }else{
            switch(phase){
                case "PREPARE" -> {assertEquals("PREPARED",after.headRecord.state);assertEquals(original,after.headRecord.activeGenerationId);}
                case "DECIDE_TARGET","DECIDE_PREVIOUS" -> assertEquals("DECISION",after.headRecord.state);
                case "FINALIZE" -> assertEquals("FINALIZED",after.headRecord.state);
                default -> throw new AssertionError(phase);
            }
            if(!"PREPARE".equals(phase))assertEquals(target?KanataDurableTxControl.DIR_TARGET:KanataDurableTxControl.DIR_PREVIOUS,after.headRecord.decisionDirection);
            marker.putString("ordinaryFreshRotationPhasePid",String.valueOf(Process.myPid()));
            marker.putString("ordinaryFreshRotationPhase",phase);
            marker.putString("ordinaryFreshRotationPhaseHead",after.headRecord.recordDigest);
            marker.putString("ordinaryFreshRotationPhaseActive",after.headRecord.activeGenerationId);
        }
        instr.sendStatus(0,marker);
    }

    private static void clickRotationChoice(String label)throws Exception{
        long deadline=android.os.SystemClock.elapsedRealtime()+30_000;
        for(;;){
            try{onView(withText(label)).inRoot(isDialog()).perform(click());return;}
            catch(RuntimeException|AssertionError notYet){
                if(android.os.SystemClock.elapsedRealtime()>=deadline)throw notYet;
                Thread.sleep(150);
            }
        }
    }

    @Test public void ordinaryFreshRotatedUiColdRoundTrip() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7FreshRotatedUiCold"));
        boolean initial="true".equals(args.getString("p7FreshInitialRotation"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        assertRotatedOrigin(root,initial);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_FIRSTGEN_ROTATION_FINALIZED_VETO",before.reasonCode);
        assertEquals(args.getString("p7FreshRotationExpectedHead"),before.headRecord.recordDigest);
        assertEquals(args.getString("p7FreshRotationSelected"),before.headRecord.activeGenerationId);
        assertEquals(args.getString("p7FreshRotationDirection"),before.headRecord.decisionDirection);
        boolean target=KanataDurableTxControl.DIR_TARGET.equals(before.headRecord.decisionDirection);
        var source=KanataDurableTxControl.generationDbFile(root,args.getString("p7FreshRotationOriginal"));
        var other=KanataDurableTxControl.generationDbFile(root,target?before.headRecord.previousGeneration.generationId:before.headRecord.targetGeneration.generationId);
        String originalHash=KanataDurableTxControl.sha256FileHex(source),otherHash=KanataDurableTxControl.sha256FileHex(other);
        JSONObject fixture;
        try(var in=instr.getContext().getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String text="Fresh rotated native UI message",master=target?"原生改密🙂-fixture-only":"Synthetic-P7-ordinary-stage-4681",id;
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock"));
            assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null"));
            assertEquals("true",eval(ui,"Boolean("+control("p7-native-backup-export")+")"));
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog(target?"Synthetic-P7-ordinary-stage-4681":"原生改密🙂-fixture-only");
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            assertEquals("false",eval(ui,"Boolean("+control("p7-native-world")+")"));
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog(master);
            choose(ui,"p7-native-world",world);
            choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
            waitDom(ui,uiRowsWith("Fresh rotated native write")+".length===1");
            assertEquals(args.getString("p7FreshRotationResumeMessage"),uiRowId(ui,uiRowsWith("Fresh rotated native write")+"[0]"));
            assertEquals("true",eval(ui,"Boolean("+control("p7-native-full-reply")+")"));
            assertEquals("true",eval(ui,"Boolean("+control("p7-native-synthetic-reply")+")"));
            for(String prior:new String[]{args.getString("p7FreshRotationResumeReply"),args.getString("p7FreshRotatedPriorSource"),
                    args.getString("p7FreshRotatedPriorReply")}){
                assertNotNull(prior);
                waitDom(ui,"Array.from(document.querySelectorAll('[data-test=p7-native-messages] [data-id]')).filter(el=>el.dataset.id==="+JSONObject.quote(prior)+").length===1");
            }
            String rows=uiRowsWith(text);
            if(!cold){
                assertEquals("0",eval(ui,rows+".length"));
                eval(ui,"(function(){const el="+control("p7-native-draft")+";el.value="+JSONObject.quote(text)
                        +";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");
            }
            waitDom(ui,rows+".length===1");
            id=uiRowId(ui,rows+"[0]");
            assertTrue(id.matches("[0-9a-f-]{36}"));
            if(cold)assertEquals(args.getString("p7FreshRotatedUiMessageId"),id);
            ui.moveToState(Lifecycle.State.STARTED);
            ui.moveToState(Lifecycle.State.RESUMED);
            waitDom(ui,"!"+control("p7-native-messages"));
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog(master);
            choose(ui,"p7-native-world",world);
            choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,rows+".length===1");
            assertEquals(id,uiRowId(ui,rows+"[0]"));
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals(originalHash,KanataDurableTxControl.sha256FileHex(source));
        assertEquals(otherHash,KanataDurableTxControl.sha256FileHex(other));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();
        marker.putString("ordinaryFreshRotatedUiPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshRotatedUiMessage",id);
        marker.putString("ordinaryFreshRotatedUiCold",String.valueOf(cold));
        assertRotatedOrigin(root,initial);
        marker.putString("ordinaryFreshRotatedInitial",String.valueOf(initial));
        marker.putString("ordinaryFreshRotatedUiDirection",before.headRecord.decisionDirection);
        instr.sendStatus(0,marker);
    }

    @Test public void ordinaryRepeatRestoredChatAndVaultUiCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7RepeatUiCold"));
        boolean rotatedTarget="target".equals(args.getString("p7FreshRotationDirection"));
        String head=args.getString("p7RepeatRestoreHead"),priorVault=args.getString("p7RepeatVaultRevision"),
                rotationHead=args.getString("p7FreshRotationExpectedHead"),historicalVault=args.getString("p7RepeatRestoreVaultDigest");
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO",before.reasonCode);
        assertEquals(head,before.headRecord.recordDigest);
        assertEquals(args.getString("p7RepeatRestoreSelected"),before.headRecord.activeGenerationId);
        var source=KanataDurableTxControl.generationDbFile(root,args.getString("p7FreshRotationSelected"));
        var other=KanataDurableTxControl.generationDbFile(root,"target".equals(args.getString("p7RepeatRestoreDirection"))?
                before.headRecord.previousGeneration.generationId:before.headRecord.targetGeneration.generationId);
        String sourceHash=KanataDurableTxControl.sha256FileHex(source),otherHash=KanataDurableTxControl.sha256FileHex(other);
        assertEquals(args.getString("p7RepeatRestoreSourceHash"),sourceHash);
        var journal=new java.io.File(root,"ordinary-native-vault-repeat-"+head);
        var priorFile=new java.io.File(journal,"ordinary-native-vault-revision-"+priorVault+".v1");
        var oldFile=new java.io.File(new java.io.File(root,"ordinary-native-vault-selected-"+rotationHead),
                "ordinary-native-vault-revision-"+historicalVault+".v1");
        assertEquals(priorVault,KanataDurableTxControl.sha256FileHex(priorFile));assertEquals(historicalVault,KanataDurableTxControl.sha256FileHex(oldFile));
        JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String master=rotatedTarget?"原生改密🙂-fixture-only":"Synthetic-P7-ordinary-stage-4681",
                wrong=rotatedTarget?"Synthetic-P7-ordinary-stage-4681":"原生改密🙂-fixture-only";
        String text="再次恢复选中库后原生界面消息",id;
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null"));
            assertEquals("true",eval(ui,"Boolean("+control("p7-native-vault-editor")+")&&Boolean("+control("p7-native-backup-export")+")"));
            if(!cold){
                launch(ui,"vaultEditor",new JSONObject().put("password","renderer-must-not-supply"));
                assertFalse(result(ui).getBoolean("ok"));
                clickControl(ui,"p7-native-vault-editor");
                enterVaultField("软件或网站名称","再次恢复后原生新增条目");enterVaultField("账号","repeat-ui-fixture-account");
                enterVaultField("新记录密码","repeat-ui-fixture-secret-not-real");enterVaultField("扩展字段名称","原生备注");
                enterVaultField("扩展字段内容","repeat-ui-fixture-extra");
                onView(withText("收藏")).inRoot(isDialog()).perform(scrollTo(),click());
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click());
                enterDialog(master);
                waitDom(ui,"document.querySelector('[data-test=p7-native-vault-status]')?.textContent.includes('原生密码记录已保存')");
                assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null&&!document.body.innerText.includes('repeat-ui-fixture-secret-not-real')&&!document.body.innerText.includes('repeat-ui-fixture-account')"));
            }
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog(wrong);
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            assertEquals("false",eval(ui,"Boolean("+control("p7-native-world")+")"));
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
            choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
            for(String prior:new String[]{args.getString("p7RepeatResumeMessage"),args.getString("p7RepeatResumeReply"),args.getString("p7FreshRotatedUiMessageId")}){
                waitDom(ui,"Array.from(document.querySelectorAll('[data-test=p7-native-messages] [data-id]')).filter(el=>el.dataset.id==="+JSONObject.quote(prior)+").length===1");
            }
            String rows=uiRowsWith(text);
            if(!cold){
                assertEquals("0",eval(ui,rows+".length"));
                eval(ui,"(function(){const el="+control("p7-native-draft")+";el.value="+JSONObject.quote(text)
                        +";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");
            }
            waitDom(ui,rows+".length===1");id=uiRowId(ui,rows+"[0]");
            assertTrue(id.matches("[0-9a-f-]{36}"));
            if(cold)assertEquals(args.getString("p7RepeatUiMessage"),id);
            ui.moveToState(Lifecycle.State.STARTED);ui.moveToState(Lifecycle.State.RESUMED);
            waitDom(ui,"!"+control("p7-native-messages"));
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
            choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,rows+".length===1");assertEquals(id,uiRowId(ui,rows+"[0]"));
        }
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        var binding=KanataDurableTxControl.freshNativeVaultEditBinding(context,assets,se,we,()->true);
        assertEquals(head,binding.head());assertTrue(binding.canEdit());assertNotEquals(priorVault,binding.revision());
        if(cold)assertEquals(args.getString("p7RepeatUiVaultRevision"),binding.revision());
        char[] password=master.toCharArray();
        try{
            assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,password,se,we,()->true,head,plain->{
                var records=new JSONObject(new String(plain,StandardCharsets.UTF_8)).getJSONArray("records");
                assertEquals(4,records.length());assertEquals("repeat-epoch-fixture-password",records.getJSONObject(0).getString("password"));
                assertEquals("ui-fixture-secret-not-real",records.getJSONObject(1).getString("password"));
                assertEquals("rotated-ui-fixture-secret-not-real",records.getJSONObject(2).getString("password"));
                var added=records.getJSONObject(3);assertTrue(added.getString("id").matches("[0-9a-f-]{36}"));
                assertEquals("再次恢复后原生新增条目",added.getString("appName"));assertEquals("repeat-ui-fixture-account",added.getString("account"));
                assertEquals("repeat-ui-fixture-secret-not-real",added.getString("password"));assertTrue(added.getBoolean("favorite"));
                assertEquals("repeat-ui-fixture-extra",added.getJSONArray("extraFields").getJSONObject(0).getString("fieldValue"));
            }));
        }finally{java.util.Arrays.fill(password,'\0');}
        assertEquals(head,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        assertEquals(sourceHash,KanataDurableTxControl.sha256FileHex(source));assertEquals(otherHash,KanataDurableTxControl.sha256FileHex(other));
        assertEquals(priorVault,KanataDurableTxControl.sha256FileHex(priorFile));assertEquals(historicalVault,KanataDurableTxControl.sha256FileHex(oldFile));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryRepeatUiPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryRepeatUiCold",String.valueOf(cold));marker.putString("ordinaryRepeatUiMessage",id);
        marker.putString("ordinaryRepeatUiVaultRevision",binding.revision());instr.sendStatus(0,marker);
    }

    @Test public void ordinaryRepeatVaultManageExistingAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String phase=args.getString("p7VaultManagePhase"),head=args.getString("p7RepeatRestoreHead"),
                prior=args.getString("p7VaultManagePrior"),rotationHead=args.getString("p7FreshRotationExpectedHead"),
                historical=args.getString("p7RepeatRestoreVaultDigest");
        boolean rotatedTarget="target".equals(args.getString("p7FreshRotationDirection"));
        String master=rotatedTarget?"原生改密🙂-fixture-only":"Synthetic-P7-ordinary-stage-4681",
                wrong=rotatedTarget?"Synthetic-P7-ordinary-stage-4681":"原生改密🙂-fixture-only";
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO",before.reasonCode);assertEquals(head,before.headRecord.recordDigest);
        var selected=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String dbHash=KanataDurableTxControl.sha256FileHex(selected);
        assertEquals(args.getString("p7RepeatExportSelectedHash"),dbHash);
        var oldFile=new java.io.File(new java.io.File(root,"ordinary-native-vault-selected-"+rotationHead),
                "ordinary-native-vault-revision-"+historical+".v1");
        assertEquals(historical,KanataDurableTxControl.sha256FileHex(oldFile));
        var journal=new java.io.File(root,"ordinary-native-vault-repeat-"+head);
        var priorFile=new java.io.File(journal,"ordinary-native-vault-revision-"+prior+".v1");
        assertEquals(prior,KanataDurableTxControl.sha256FileHex(priorFile));
        var revisionHead=new java.io.File(journal,"ordinary-native-vault-revision-head.v1");
        String priorHead=KanataDurableTxControl.sha256FileHex(revisionHead);
        String control="p7-native-vault-manage";
        if(!"cold".equals(phase)){
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                waitDom(ui,control(control)+"&&!"+control(control)+".disabled");
                launch(ui,"vaultManage",new JSONObject().put("id","renderer-must-not-select"));
                assertFalse(result(ui).getBoolean("ok"));
                clickControl(ui,control);enterDialog(wrong);
                waitDom(ui,control(control)+"&&!"+control(control)+".disabled");
                assertEquals(priorHead,KanataDurableTxControl.sha256FileHex(revisionHead));
                clickControl(ui,control);enterDialog(master);
                if("edit".equals(phase)){
                    onView(withText(org.hamcrest.Matchers.startsWith("1. "))).inRoot(isDialog()).perform(click());
                    onView(withText("修改密码")).inRoot(isDialog()).perform(click());
                    enterVaultField("替换密码（不会显示旧密码）","managed-fixture-password");
                    onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click());
                    enterDialog(wrong);
                    waitDom(ui,control(control)+"&&!"+control(control)+".disabled");
                    assertEquals(priorHead,KanataDurableTxControl.sha256FileHex(revisionHead));
                    clickControl(ui,control);enterDialog(master);
                    onView(withText(org.hamcrest.Matchers.startsWith("1. "))).inRoot(isDialog()).perform(click());
                    onView(withText("修改密码")).inRoot(isDialog()).perform(click());
                    enterVaultField("替换密码（不会显示旧密码）","managed-fixture-password");
                    onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click());
                }else{
                    assertEquals("delete",phase);
                    onView(withText(org.hamcrest.Matchers.startsWith("4. "))).inRoot(isDialog()).perform(click());
                    onView(withText("删除记录")).inRoot(isDialog()).perform(click());
                    onView(withId(android.R.id.button2)).inRoot(isDialog()).perform(click());
                    waitDom(ui,control(control)+"&&!"+control(control)+".disabled");
                    assertEquals(priorHead,KanataDurableTxControl.sha256FileHex(revisionHead));
                    clickControl(ui,control);enterDialog(master);
                    onView(withText(org.hamcrest.Matchers.startsWith("4. "))).inRoot(isDialog()).perform(click());
                    onView(withText("删除记录")).inRoot(isDialog()).perform(click());
                    onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click());
                }
                enterDialog(master);
                waitDom(ui,"document.querySelector('[data-test=p7-native-vault-status]')?.textContent.includes('原生密码记录修改已保存')");
                assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null&&!document.body.innerText.includes('managed-fixture-password')&&!document.body.innerText.includes('repeat-ui-fixture-account')"));
            }
        }
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        var binding=KanataDurableTxControl.freshNativeVaultEditBinding(context,assets,se,we,()->true);
        assertEquals(head,binding.head());assertEquals("edit".equals(phase),binding.canEdit());
        if("cold".equals(phase))assertEquals(prior,binding.revision());else assertNotEquals(prior,binding.revision());
        char[] password=master.toCharArray();
        try{
            assertTrue(KanataDurableTxControl.readFreshNativeVaultRehearsal(context,assets,password,se,we,()->true,head,plain->{
                var records=new JSONObject(new String(plain,StandardCharsets.UTF_8)).getJSONArray("records");
                assertEquals("edit".equals(phase)?4:3,records.length());
                var first=records.getJSONObject(0);
                assertEquals("p7-vault-test-1",first.getString("id"));assertEquals("managed-fixture-password",first.getString("password"));
                assertEquals("synthetic-recovered-account",first.getString("account"));assertTrue(first.getBoolean("favorite"));
                assertEquals("保留合成中文",first.getJSONArray("extraFields").getJSONObject(0).getString("fieldValue"));
                assertEquals("ui-fixture-secret-not-real",records.getJSONObject(1).getString("password"));
                assertEquals("rotated-ui-fixture-secret-not-real",records.getJSONObject(2).getString("password"));
                if("edit".equals(phase))assertEquals("repeat-ui-fixture-secret-not-real",records.getJSONObject(3).getString("password"));
            }));
        }finally{java.util.Arrays.fill(password,'\0');}
        assertEquals(dbHash,KanataDurableTxControl.sha256FileHex(selected));assertEquals(prior,KanataDurableTxControl.sha256FileHex(priorFile));
        assertEquals(historical,KanataDurableTxControl.sha256FileHex(oldFile));assertEquals(head,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryVaultManagePid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryVaultManagePhase",phase);marker.putString("ordinaryVaultManageRevision",binding.revision());
        instr.sendStatus(0,marker);
    }

    @Test public void ordinaryRepeatDirectoryRenameAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7DirectoryCold"));
        String head=args.getString("p7RepeatRestoreHead"),vaultRevision=args.getString("p7VaultManagePrior");
        String master="target".equals(args.getString("p7FreshRotationDirection"))?
                "原生改密🙂-fixture-only":"Synthetic-P7-ordinary-stage-4681";
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO",before.reasonCode);assertEquals(head,before.headRecord.recordDigest);
        var db=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String dbHash=KanataDurableTxControl.sha256FileHex(db);assertEquals(args.getString("p7DirectoryPriorDb"),dbHash);
        var vault=new java.io.File(new java.io.File(root,"ordinary-native-vault-repeat-"+head),
                "ordinary-native-vault-revision-"+vaultRevision+".v1");
        assertEquals(vaultRevision,KanataDurableTxControl.sha256FileHex(vault));
        JSONObject fixture;try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        var inspectWorld=new JSONObject().put("type","inspectWorldTitle").put("worldId",world);
        var inspectConv=new JSONObject().put("type","inspectConversationTitle").put("worldId",world).put("conversationId",conversation);
        String worldTitle="再次恢复世界名称",convTitle="再次恢复会话名称";
        long wr,cr;
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            var admission=adopt(ui,master);assertTrue(admission.getBoolean("ok"));var lease=admission.getJSONObject("value");
            var w=command(ui,lease,inspectWorld).getJSONObject("value").getJSONObject("data");
            var c=command(ui,lease,inspectConv).getJSONObject("value").getJSONObject("data");
            wr=w.getLong("revision");cr=c.getLong("revision");
            if(cold){
                assertEquals(Long.parseLong(args.getString("p7DirectoryWorldRevision")),wr);
                assertEquals(Long.parseLong(args.getString("p7DirectoryConvRevision")),cr);
                assertEquals(worldTitle,w.getString("title"));assertEquals(convTitle,c.getString("title"));
            }else{
                var stale=new JSONObject().put("type","renameWorld").put("worldId",world)
                        .put("expectedRevision",wr+1).put("title","不可写入的过期名称");
                assertFalse(command(ui,lease,stale).getBoolean("ok"));
                assertEquals(dbHash,KanataDurableTxControl.sha256FileHex(db));
            }
            launch(ui,"revoke",new JSONObject());assertTrue(result(ui).getBoolean("ok"));
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
            choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",conversation);
            String rows=uiRowsWith("再次恢复选中库后原生界面消息");
            waitDom(ui,rows+".length===1");String messageId=uiRowId(ui,rows+"[0]");
            if(!cold){
                clickControl(ui,"p7-native-world-rename");
                waitDom(ui,control("p7-native-title-input"));
                eval(ui,"(function(){let el="+control("p7-native-title-input")+";el.value="+JSONObject.quote(worldTitle)+";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-title-save");
                waitDom(ui,"!"+control("p7-native-title-input"));
                clickControl(ui,"p7-native-conversation-rename");
                waitDom(ui,control("p7-native-title-input"));
                eval(ui,"(function(){let el="+control("p7-native-title-input")+";el.value="+JSONObject.quote(convTitle)+";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-title-save");
                waitDom(ui,"!"+control("p7-native-title-input"));
                wr++;cr++;
            }
            String wb="Array.from(document.querySelectorAll('[data-test=p7-native-world]')).find(e=>e.dataset.id==="+JSONObject.quote(world)+")";
            String cb="Array.from(document.querySelectorAll('[data-test=p7-native-conversation]')).find(e=>e.dataset.id==="+JSONObject.quote(conversation)+")";
            waitDom(ui,wb+"?.textContent==="+JSONObject.quote(worldTitle)+"&&"+cb+"?.textContent==="+JSONObject.quote(convTitle));
            assertEquals(messageId,uiRowId(ui,rows+"[0]"));
            if(cold)assertEquals(args.getString("p7DirectoryMessage"),messageId);
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            var next=adopt(ui,master);assertTrue(next.getBoolean("ok"));var nextLease=next.getJSONObject("value");
            var finalW=command(ui,nextLease,inspectWorld).getJSONObject("value").getJSONObject("data");
            var finalC=command(ui,nextLease,inspectConv).getJSONObject("value").getJSONObject("data");
            assertEquals(wr,finalW.getLong("revision"));assertEquals(cr,finalC.getLong("revision"));
            assertEquals(worldTitle,finalW.getString("title"));assertEquals(convTitle,finalC.getString("title"));
            launch(ui,"revoke",new JSONObject());assertTrue(result(ui).getBoolean("ok"));
            var marker=new android.os.Bundle();marker.putString("ordinaryDirectoryPid",String.valueOf(Process.myPid()));
            marker.putString("ordinaryDirectoryCold",String.valueOf(cold));marker.putString("ordinaryDirectoryWorldRevision",String.valueOf(wr));
            marker.putString("ordinaryDirectoryConvRevision",String.valueOf(cr));marker.putString("ordinaryDirectoryMessage",messageId);
            String finalDb=KanataDurableTxControl.sha256FileHex(db);
            if(cold)assertEquals(dbHash,finalDb);else assertNotEquals(dbHash,finalDb);
            assertEquals(vaultRevision,KanataDurableTxControl.sha256FileHex(vault));
            assertEquals(head,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
            assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
            marker.putString("ordinaryDirectoryDb",finalDb);instr.sendStatus(0,marker);
        }
    }

    static void assertRotatedOrigin(java.io.File root,boolean initial){
        for(String name:new String[]{"ordinary-firstgen-restore-stage.v1","ordinary-firstgen-restore-verified.v1",
                "ordinary-firstgen-restore-resumed.v1"})assertEquals(!initial,new java.io.File(root,name).isFile());
    }

    @Test public void ordinaryFreshRestoredReplyUiRoundTrip() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7FreshRestoredReplyCold"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_FIRSTGEN_RESTORE_FINALIZED_VETO",before.reasonCode);
        assertEquals(args.getString("p7FreshRestoreExpectedHead"),before.headRecord.recordDigest);
        boolean target=KanataDurableTxControl.DIR_TARGET.equals(before.headRecord.decisionDirection);
        var original=KanataDurableTxControl.generationDbFile(root,args.getString("p7FreshRestoreOriginalGen"));
        var other=KanataDurableTxControl.generationDbFile(root,target?before.headRecord.previousGeneration.generationId:before.headRecord.targetGeneration.generationId);
        String originalHash=KanataDurableTxControl.sha256FileHex(original),otherHash=KanataDurableTxControl.sha256FileHex(other);
        assertEquals(args.getString("p7FreshRestoreOriginalHash"),originalHash);
        JSONObject fixture;
        try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String syntheticSource=args.getString("p7FreshRestoredUiMessageId"),fullText="恢复后完整上下文专项来源";
        String master="Synthetic-P7-ordinary-stage-4681",syntheticId,fullSource,fullReply;
        String syntheticRows=uiRowsWith(KanataP7NativePrivateReply.SYNTHETIC_RESPONSE),fullRows=uiRowsWith(FULL_UI_RESPONSE),sources=uiRowsWith(fullText);
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock"));
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
            choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
            waitDom(ui,uiRowsWith("Fresh restored native UI message")+".length===1");
            assertEquals(syntheticSource,uiRowId(ui,uiRowsWith("Fresh restored native UI message")+"[0]"));
            if(!cold){
                int n=Integer.parseInt(eval(ui,syntheticRows+".length"));
                waitDom(ui,control("p7-native-synthetic-reply")+"&&!"+control("p7-native-synthetic-reply")+".disabled");
                clickControl(ui,"p7-native-synthetic-reply");waitDom(ui,syntheticRows+".length==="+(n+1));
                syntheticId=uiRowId(ui,syntheticRows+"["+n+"]");
                assertEquals("0",eval(ui,sources+".length"));
                eval(ui,"(function(){const el="+control("p7-native-draft")+";el.value="+JSONObject.quote(fullText)
                        +";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");waitDom(ui,sources+".length===1");
                fullSource=uiRowId(ui,sources+"[0]");
                int nf=Integer.parseInt(eval(ui,fullRows+".length"));
                // No usage-success receipt: forged reply is refused at the native host.
                clickControl(ui,"p7-native-chat-lock");
                waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
                var admission=adopt(ui,master);assertTrue(admission.getBoolean("ok"));
                var lease=admission.getJSONObject("value");
                var prepared=command(ui,lease,new JSONObject().put("type","prepareFullReply").put("worldId",world)
                        .put("conversationId",conversation).put("sourceId",fullSource));
                assertTrue(prepared.getBoolean("ok"));
                var data=prepared.getJSONObject("value").getJSONObject("data");
                assertEquals(fullSource,data.getString("sourceId"));
                boolean seen=false;
                for(int i=0;i<data.getJSONArray("messages").length();i++){
                    var row=data.getJSONArray("messages").getJSONObject(i);
                    if("user".equals(row.getString("role"))&&row.getString("content").contains(fullText))seen=true;
                }
                assertTrue(seen);
                assertFalse(command(ui,lease,new JSONObject().put("type","commitFullReply").put("worldId",world)
                        .put("conversationId",conversation).put("ticket",data.getString("ticket"))
                        .put("responseContent","未记录用量的伪造恢复回复")).getBoolean("ok"));
                clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
                choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",conversation);
                waitDom(ui,sources+".length===1");
                assertEquals("0",eval(ui,uiRowsWith("未记录用量的伪造恢复回复")+".length"));
                assertEquals(String.valueOf(nf),eval(ui,fullRows+".length"));
                clickControl(ui,"p7-native-full-reply");waitDom(ui,fullRows+".length==="+(nf+1));
                fullReply=uiRowId(ui,fullRows+"["+nf+"]");
            }else{
                syntheticId=args.getString("p7FreshRestoredSyntheticId");fullSource=args.getString("p7FreshRestoredFullSource");
                fullReply=args.getString("p7FreshRestoredFullReply");
                waitDom(ui,sources+".length===1");
                assertEquals(fullSource,uiRowId(ui,sources+"[0]"));
                for(String id:new String[]{syntheticId,fullReply})
                    assertEquals("true",eval(ui,"Array.from(document.querySelectorAll('[data-test=p7-native-messages] [data-id]')).some(el=>el.dataset.id==="+JSONObject.quote(id)+")"));
            }
            assertEquals("true",eval(ui,control("p7-native-full-reply")+".disabled"));
        }
        // Native scope check, exact reply provenance and durable token usage.
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] pwd=master.toCharArray();
        try(var session=KanataDurableTxControl.openFreshRestoredConversationSession(context,assets,pwd,se,we,()->true)){
            session.backup((db,guard)->{
                guard.check();
                String turn;
                try(var row=db.rawQuery("SELECT turn_id FROM messages WHERE world_id=? AND conversation_id=? AND id=? AND content=?",
                        new Object[]{world,conversation,fullSource,fullText})){
                    assertTrue(row.moveToFirst());turn=row.getString(0);assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT id,turn_id,reply_to_revision FROM messages WHERE world_id=? AND conversation_id=? AND role='assistant' AND reply_to_message_id=? AND content=?",
                        new Object[]{world,conversation,fullSource,FULL_UI_RESPONSE})){
                    assertTrue(row.moveToFirst());assertEquals(fullReply,row.getString(0));assertEquals(turn,row.getString(1));assertEquals(1,row.getInt(2));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT id FROM messages WHERE world_id=? AND conversation_id=? AND role='assistant' AND reply_to_message_id=? AND content=?",
                        new Object[]{world,conversation,syntheticSource,KanataP7NativePrivateReply.SYNTHETIC_RESPONSE})){
                    assertTrue(row.moveToFirst());assertEquals(syntheticId,row.getString(0));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT status,model,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",
                        new Object[]{world,conversation,turn})){
                    assertTrue(row.moveToFirst());assertEquals("succeeded",row.getString(0));assertEquals("p7-offline-rehearsal",row.getString(1));
                    assertEquals(12,row.getInt(2));assertEquals(4,row.getInt(3));assertFalse(row.moveToNext());
                }
                guard.check();return null;
            });
        }finally{java.util.Arrays.fill(pwd,'\0');}
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        assertEquals(originalHash,KanataDurableTxControl.sha256FileHex(original));
        assertEquals(otherHash,KanataDurableTxControl.sha256FileHex(other));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();
        marker.putString("ordinaryFreshRestoredReplyPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshRestoredReplyCold",String.valueOf(cold));
        marker.putString("ordinaryFreshRestoredSyntheticId",syntheticId);
        marker.putString("ordinaryFreshRestoredFullSource",fullSource);
        marker.putString("ordinaryFreshRestoredFullReply",fullReply);
        instr.sendStatus(0,marker);
    }

    @Test public void ordinaryFreshGenerationChatUiRoundTrip() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();
        var args=InstrumentationRegistry.getArguments();
        // The normal debug/release regression has no disposable fixture.
        // The selected rehearsal runner supplies this argument explicitly;
        // identity validation below still fails closed on the wrong package.
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7FreshUiCold"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        assertTrue(KanataDurableTxControl.isActiveOrdinaryConversationRehearsal(context,instr.getContext()));
        JSONObject fixture;
        try(var in=instr.getContext().getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String master="Synthetic-P7-ordinary-stage-4681", id;
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-rehearsal"));
            waitDom(ui,control("p7-native-chat-unlock"));
            assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null"));
            assertEquals("true",eval(ui,"Boolean("+control("p7-native-backup-export")+")"));
            waitDom(ui,control("p7-native-backup-import"));
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog("wrong-fixture-password");
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            assertEquals("false",eval(ui,"Boolean("+control("p7-native-world")+")"));
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog(master);
            choose(ui,"p7-native-world",world);
            choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
            waitDom(ui,uiRowsWith("First generation native command session")+".length===1");
            assertEquals("true",eval(ui,"Boolean("+control("p7-native-full-reply")+")"));
            assertEquals("true",eval(ui,"Boolean("+control("p7-native-synthetic-reply")+")"));
            String rows=uiRowsWith(FRESH_UI_SOURCE);
            if(!cold){
                assertEquals("0",eval(ui,rows+".length"));
                eval(ui,"(function(){const el="+control("p7-native-draft")+";el.value="+JSONObject.quote(FRESH_UI_SOURCE)
                        +";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");
            }
            waitDom(ui,rows+".length===1");
            id=uiRowId(ui,rows+"[0]");
            assertTrue(id.matches("[0-9a-f-]{36}"));
            if(cold)assertEquals(args.getString("p7FreshUiMessageId"),id);
            clickControl(ui,"p7-native-chat-lock");
            waitDom(ui,"!"+control("p7-native-messages"));
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog(master);
            choose(ui,"p7-native-world",world);
            choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,rows+".length===1");
            assertEquals(id,uiRowId(ui,rows+"[0]"));
            if(cold){
                ui.moveToState(Lifecycle.State.STARTED);
                ui.moveToState(Lifecycle.State.RESUMED);
                waitDom(ui,"!"+control("p7-native-messages"));
                waitDom(ui,control("p7-native-chat-unlock"));
            }else{
                // A direct forged source outside the authenticated conversation
                // must fail natively and revoke the old lease.
                clickControl(ui,"p7-native-chat-lock");
                waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
                var admitted=adopt(ui,master);
                assertTrue(admitted.getBoolean("ok"));
                var lease=admitted.getJSONObject("value");
                assertFalse(command(ui,lease,new JSONObject().put("type","prepareFullReply")
                        .put("worldId",world).put("conversationId",conversation).put("sourceId","00000000-0000-4000-8000-000000000000")).getBoolean("ok"));
                assertFalse(command(ui,lease,read(world,conversation)).getBoolean("ok"));
            }
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();
        marker.putString("ordinaryFreshUiPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryFreshUiMessageId",id);
        marker.putString("ordinaryFreshUiCold",String.valueOf(cold));
        instr.sendStatus(0,marker);
    }

    @Test public void ordinaryDefaultPresetSeedUi() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file),master="Synthetic-P7-ordinary-stage-4681",seeded;
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog("wrong-fixture-password");
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            assertEquals("false",eval(ui,"Boolean("+control("p7-native-preset-start")+")"));
            assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
            waitDom(ui,control("p7-native-preset-start")+"&&!"+control("p7-native-preset-start")+".disabled");
            assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-world]').length"));
            clickControl(ui,"p7-native-preset-start");clickControl(ui,"p7-native-preset-cancel");
            waitDom(ui,"!"+control("p7-native-preset-confirmation"));
            assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
            clickControl(ui,"p7-native-preset-start");clickControl(ui,"p7-native-preset-confirm");
            // Actual renderer command commits on the native authenticated
            // worker, then reconciles the real directory before success.
            waitDom(ui,"document.querySelectorAll('[data-test=p7-native-world]').length===1"
                    +"&&document.querySelectorAll('[data-test=p7-native-conversation]').length===6"
                    +"&&"+control("p7-native-chat-rehearsal")+".getAttribute('aria-busy')==='false'"
                    +"&&"+control("p7-native-chat-rehearsal")+".textContent.includes('五人预设已初始化并完成原生读回。')");
            assertEquals("false",eval(ui,"Boolean("+control("p7-native-preset-start")+")"));
            seeded=KanataDurableTxControl.sha256FileHex(file);assertNotEquals(original,seeded);
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            var adopted=adopt(ui,master);assertTrue(adopted.getBoolean("ok"));
            // Even a newly authenticated caller that bypasses the hidden
            // UI button must not duplicate or overwrite the populated store.
            assertFalse(command(ui,adopted.getJSONObject("value"),new JSONObject().put("type","initializeDefaultPreset")).getBoolean("ok"));
            assertEquals(seeded,KanataDurableTxControl.sha256FileHex(file));
        }
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password=master.toCharArray();KanataP7DefaultPresetRehearsal.Receipt receipt;
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(worker);
            receipt=(KanataP7DefaultPresetRehearsal.Receipt)worker.backup((db,guard)->KanataP7DefaultPresetRehearsal.verifyCold(context,assets,db,guard));
        }finally{java.util.Arrays.fill(password,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals(seeded,KanataDurableTxControl.sha256FileHex(file));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryPresetSeedPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryPresetSeedDigest",receipt.digest());marker.putString("ordinaryPresetSeedWorld",receipt.worldId());
        marker.putString("ordinaryPresetDb",seeded);marker.putString("ordinaryPresetUiSeed","true");instr.sendStatus(0,marker);
    }

    private record PresetDirectory(KanataP7DefaultPresetRehearsal.Receipt receipt,String title,
                                   java.util.List<String[]> conversations) {}

    @Test public void ordinaryDefaultPresetColdDirectory() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);
        assertEquals(args.getString("p7PresetDb"),original);
        String master="Synthetic-P7-ordinary-stage-4681";
        // A new native authenticated worker independently proves every preset
        // row and derived link before any ordinary UI sees the directory.
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password=master.toCharArray();PresetDirectory directory;
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(worker);
            directory=(PresetDirectory)worker.backup((db,guard)->{
                var receipt=KanataP7DefaultPresetRehearsal.verifyCold(context,assets,db,guard);
                assertEquals(args.getString("p7PresetSeedDigest"),receipt.digest());
                assertEquals(args.getString("p7PresetSeedWorld"),receipt.worldId());
                String title;
                try(var row=db.rawQuery("SELECT name FROM worlds WHERE id=?",new Object[]{receipt.worldId()})){
                    assertTrue(row.moveToFirst());title=row.getString(0);assertFalse(row.moveToNext());
                }
                var entries=new java.util.ArrayList<String[]>();
                try(var rows=db.rawQuery("SELECT id,title,type FROM conversations WHERE world_id=? ORDER BY id",new Object[]{receipt.worldId()})){
                    while(rows.moveToNext())entries.add(new String[]{rows.getString(0),rows.getString(1),rows.getString(2)});
                }
                assertEquals(6,entries.size());guard.check();
                return new PresetDirectory(receipt,title,entries);
            });
        }finally{java.util.Arrays.fill(password,'\0');}
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog("wrong-fixture-password");
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            assertEquals("false",eval(ui,"Boolean("+control("p7-native-world")+")"));
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
            choose(ui,"p7-native-world",directory.receipt().worldId());
            waitDom(ui,"document.querySelectorAll('[data-test=p7-native-conversation]').length===6");
            assertEquals("1",eval(ui,"document.querySelectorAll('[data-test=p7-native-world]').length"));
            assertEquals(JSONObject.quote(directory.title()),eval(ui,control("p7-native-world")+".textContent.trim()"));
            int privateCount=0,groupCount=0;
            for(var entry:directory.conversations()){
                choose(ui,"p7-native-conversation",entry[0]);
                waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
                String selected="Array.from(document.querySelectorAll('[data-test=p7-native-conversation]')).find(e=>e.dataset.id==="+JSONObject.quote(entry[0])+")";
                assertEquals(JSONObject.quote(entry[1]),eval(ui,selected+".textContent.trim()"));
                assertEquals("\"true\"",eval(ui,selected+".getAttribute('aria-pressed')"));
                assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-messages] li').length"));
                if(entry[2].equals("private")){
                    privateCount++;
                    waitDom(ui,control("p7-native-full-reply")+"&&"+control("p7-native-full-reply")+".disabled");
                }else{
                    assertEquals("group",entry[2]);groupCount++;
                    waitDom(ui,control("p7-native-group-full-reply")+"&&"+control("p7-native-group-full-reply")+".disabled");
                }
            }
            assertEquals(5,privateCount);assertEquals(1,groupCount);
            clickControl(ui,"p7-native-usage-inspect");
            waitDom(ui,control("p7-native-usage-summary")+"&&"+control("p7-native-usage-summary")+".getAttribute('data-count')==='0'");
            clickControl(ui,"p7-native-chat-lock");
            waitDom(ui,"!"+control("p7-native-world")+"&&!"+control("p7-native-messages"));
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryPresetColdPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryPresetColdDigest",directory.receipt().digest());marker.putString("ordinaryPresetDb",original);
        marker.putString("ordinaryPresetExactUi","true");
        instr.sendStatus(0,marker);
    }

    @Test public void ordinaryPresetActivityControlsUiAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7ActivityControlCold"));
        String world=args.getString("p7PresetSeedWorld"),actor=args.getString("p7ActivityControlActor"),master="Synthetic-P7-ordinary-stage-4681";
        assertNotNull(world);if(cold)assertNotNull(actor);
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7ActivityControlDb"),original);
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog("wrong-fixture-password");
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
            choose(ui,"p7-native-world",world);
            waitDom(ui,control("p7-native-activity-controls")+"&&!"+control("p7-native-activity-controls")+".disabled");
            clickControl(ui,"p7-native-activity-controls");
            waitDom(ui,"document.querySelectorAll('[data-test=p7-native-activity-actor]').length===5&&"+control("p7-native-activity-save")+".disabled");
            String auto=control("p7-native-activity-autonomy"),proactive=control("p7-native-activity-proactive"),notification=control("p7-native-activity-notifications");
            assertEquals(cold?"true":"false",eval(ui,auto+".checked"));
            assertEquals("false",eval(ui,proactive+".checked"));
            assertEquals(cold?"true":"false",eval(ui,notification+".checked"));
            if(!cold){
                clickControl(ui,"p7-native-activity-autonomy");clickControl(ui,"p7-native-activity-close");
                waitDom(ui,"!"+control("p7-native-activity-editor"));
                assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
                clickControl(ui,"p7-native-activity-controls");
                waitDom(ui,auto+"&&!"+auto+".checked&&"+notification+"&&!"+notification+".checked");
                clickControl(ui,"p7-native-activity-autonomy");clickControl(ui,"p7-native-activity-notifications");
                clickControl(ui,"p7-native-activity-save");
                waitDom(ui,control("p7-native-activity-editor")+".getAttribute('data-world-revision')==='2'&&"+control("p7-native-activity-save")+".disabled");
                assertEquals("true",eval(ui,auto+".checked&&"+notification+".checked&&!"+proactive+".checked"));
                actor=uiRowId(ui,"document.querySelectorAll('[data-test=p7-native-activity-actor]')[0]");
            }
            choose(ui,"p7-native-activity-actor",actor);
            waitDom(ui,control("p7-native-activity-editor")+".getAttribute('data-actor-id')==="+JSONObject.quote(actor)
                    +"&&!"+notification+"&&"+control("p7-native-activity-save")+".disabled");
            assertEquals(cold?"true":"false",eval(ui,auto+".checked"));
            assertEquals(cold?"true":"false",eval(ui,proactive+".checked"));
            if(!cold){
                clickControl(ui,"p7-native-activity-autonomy");clickControl(ui,"p7-native-activity-proactive");clickControl(ui,"p7-native-activity-save");
                waitDom(ui,control("p7-native-activity-editor")+".getAttribute('data-world-revision')==='3'&&"+control("p7-native-activity-save")+".disabled");
                assertEquals("true",eval(ui,auto+".checked&&"+proactive+".checked"));
            }
            clickControl(ui,"p7-native-activity-world");
            waitDom(ui,notification+"&&"+notification+".checked&&"+auto+".checked&&!"+proactive+".checked");
            clickControl(ui,"p7-native-usage-inspect");
            waitDom(ui,control("p7-native-usage-summary")+"&&"+control("p7-native-usage-summary")+".getAttribute('data-count')==='0'");
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            if(!cold){
                String changed=KanataDurableTxControl.sha256FileHex(file);assertNotEquals(original,changed);
                var adopted=adopt(ui,master);assertTrue(adopted.getBoolean("ok"));
                // Even a correctly authenticated direct caller cannot replay a stale world/actor revision.
                assertFalse(command(ui,adopted.getJSONObject("value"),new JSONObject().put("type","setActorActivity")
                        .put("worldId",world).put("actorId",actor).put("worldRevision",2).put("actorRevision",1)
                        .put("autonomyEnabled",false).put("proactiveEnabled",false)).getBoolean("ok"));
                assertEquals(changed,KanataDurableTxControl.sha256FileHex(file));
            }
        }
        String selected=actor;assertNotNull(selected);
        String committed=KanataDurableTxControl.sha256FileHex(file);
        if(cold)assertEquals(original,committed);else assertNotEquals(original,committed);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(worker);
            assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                try(var row=db.rawQuery("SELECT revision,autonomy_enabled,proactive_enabled,notifications_enabled FROM worlds WHERE id=?",new Object[]{world})){
                    assertTrue(row.moveToFirst());assertEquals(3,row.getLong(0));assertEquals(1,row.getLong(1));assertEquals(0,row.getLong(2));assertEquals(1,row.getLong(3));assertFalse(row.moveToNext());
                }
                int n=0;
                try(var rows=db.rawQuery("SELECT id,revision,autonomy_enabled,proactive_enabled FROM character_instances WHERE world_id=? ORDER BY id",new Object[]{world})){
                    while(rows.moveToNext()){
                        boolean chosen=selected.equals(rows.getString(0));n++;
                        assertEquals(chosen?2:1,rows.getLong(1));assertEquals(chosen?1:0,rows.getLong(2));assertEquals(chosen?1:0,rows.getLong(3));
                    }
                }
                assertEquals(5,n);
                for(String table:java.util.List.of("messages","background_tasks","usage_events","life_grants")){
                    try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                }
                guard.check();return true;
            }));
        }finally{java.util.Arrays.fill(password,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertEquals(committed,KanataDurableTxControl.sha256FileHex(file));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryActivityControlPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryActivityControlCold",String.valueOf(cold));marker.putString("ordinaryActivityControlActor",selected);
        marker.putString("ordinaryActivityControlDb",committed);marker.putString("ordinaryActivityControlVerified","true");instr.sendStatus(0,marker);
    }

    private static void scheduleField(ActivityScenario<MainActivity> ui,String name,String value)throws Exception{
        String el=control(name);waitDom(ui,el+"&&!"+el+".disabled");
        eval(ui,"(function(){let e="+el+";e.value="+JSONObject.quote(value)+";e.dispatchEvent(new Event('input',{bubbles:true}));})()");
    }
    private static String scheduleRow(String id){
        return "Array.from(document.querySelectorAll('[data-test=p7-native-schedule-row]')).find(e=>e.dataset.id==="+JSONObject.quote(id)+")";
    }
    private static void scheduleRowClick(ActivityScenario<MainActivity> ui,String id,String action)throws Exception{
        String element="("+scheduleRow(id)+")?.querySelector('[data-test="+action+"]')";
        waitDom(ui,element+"&&!"+element+".disabled");eval(ui,element+".click()");
    }
    @Test public void ordinaryPresetVirtualScheduleUiAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7VirtualScheduleCold"));
        String world=args.getString("p7PresetSeedWorld"),actor=args.getString("p7ActivityControlActor"),schedule=args.getString("p7VirtualScheduleId");
        assertNotNull(world);assertNotNull(actor);if(cold)assertNotNull(schedule);
        String master="Synthetic-P7-ordinary-stage-4681",location="合成虚拟地点",activity="合成虚拟活动",edited="合成已编辑活动";
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7VirtualScheduleDb"),original);
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);choose(ui,"p7-native-world",world);
            clickControl(ui,"p7-native-activity-controls");choose(ui,"p7-native-activity-actor",actor);clickControl(ui,"p7-native-schedule-list");
            String editor=control("p7-native-schedule-editor"),count="document.querySelectorAll('[data-test=p7-native-schedule-row]').length";
            waitDom(ui,editor+"&&"+editor+".getAttribute('data-world-revision')==='"+(cold?7:3)+"'&&"+count+"==="+(cold?1:0));
            if(!cold){
                clickControl(ui,"p7-native-schedule-new");scheduleField(ui,"p7-native-schedule-location",location);scheduleField(ui,"p7-native-schedule-activity",activity);
                clickControl(ui,"p7-native-schedule-cancel");waitDom(ui,"!"+control("p7-native-schedule-save"));
                assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
                clickControl(ui,"p7-native-schedule-new");scheduleField(ui,"p7-native-schedule-location",location);scheduleField(ui,"p7-native-schedule-activity",activity);
                clickControl(ui,"p7-native-schedule-save");
                waitDom(ui,editor+".getAttribute('data-world-revision')==='4'&&"+count+"===1");
                schedule=uiRowId(ui,"document.querySelectorAll('[data-test=p7-native-schedule-row]')[0]");
                scheduleRowClick(ui,schedule,"p7-native-schedule-edit");
                scheduleField(ui,"p7-native-schedule-activity",edited);
                String day="document.querySelector('[data-test=p7-native-schedule-day][data-day=\"2\"]')";
                waitDom(ui,day+"&&!"+day+".disabled");eval(ui,day+".click()");
                clickControl(ui,"p7-native-schedule-resting");clickControl(ui,"p7-native-schedule-save");
                waitDom(ui,editor+".getAttribute('data-world-revision')==='5'&&"+scheduleRow(schedule)+".dataset.revision==='2'");
                // A second same-time draft is blocked before dispatch; move it to a nonoverlap interval.
                clickControl(ui,"p7-native-schedule-new");scheduleField(ui,"p7-native-schedule-location",location);scheduleField(ui,"p7-native-schedule-activity","合成第二活动");
                assertEquals("true",eval(ui,control("p7-native-schedule-save")+".disabled"));
                scheduleField(ui,"p7-native-schedule-start","700");scheduleField(ui,"p7-native-schedule-end","760");
                clickControl(ui,"p7-native-schedule-save");
                waitDom(ui,editor+".getAttribute('data-world-revision')==='6'&&"+count+"===2");
                String second=uiRowId(ui,"Array.from(document.querySelectorAll('[data-test=p7-native-schedule-row]')).find(e=>e.dataset.id!=="+JSONObject.quote(schedule)+")");
                scheduleRowClick(ui,second,"p7-native-schedule-remove");clickControl(ui,"p7-native-schedule-delete-cancel");
                assertEquals("2",eval(ui,count));
                scheduleRowClick(ui,second,"p7-native-schedule-remove");clickControl(ui,"p7-native-schedule-delete-confirm");
                waitDom(ui,editor+".getAttribute('data-world-revision')==='7'&&"+count+"===1");
            }
            assertNotNull(schedule);
            assertEquals("2",eval(ui,"Number("+scheduleRow(schedule)+".dataset.revision)"));
            assertEquals("true",eval(ui,scheduleRow(schedule)+".textContent.includes("+JSONObject.quote(edited)+")"));
            clickControl(ui,"p7-native-usage-inspect");
            waitDom(ui,control("p7-native-usage-summary")+"&&"+control("p7-native-usage-summary")+".getAttribute('data-count')==='0'");
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            if(!cold){
                String committed=KanataDurableTxControl.sha256FileHex(file);assertNotEquals(original,committed);
                var adopted=adopt(ui,master);assertTrue(adopted.getBoolean("ok"));
                // Real native overlap refusal despite bypassing the renderer validation.
                var overlap=new JSONObject().put("type","createActorSchedule").put("worldId",world).put("actorId",actor)
                        .put("worldRevision",7).put("daysMask",1).put("startMinute",600).put("endMinute",630)
                        .put("location",location).put("activity","合成重叠拒绝").put("resting",false);
                assertFalse(command(ui,adopted.getJSONObject("value"),overlap).getBoolean("ok"));
                assertEquals(committed,KanataDurableTxControl.sha256FileHex(file));
            }
        }
        String selected=schedule;assertNotNull(selected);String committed=KanataDurableTxControl.sha256FileHex(file);
        if(cold)assertEquals(original,committed);else assertNotEquals(original,committed);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(worker);assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                try(var row=db.rawQuery("SELECT revision,autonomy_enabled,proactive_enabled,notifications_enabled FROM worlds WHERE id=?",new Object[]{world})){
                    assertTrue(row.moveToFirst());assertEquals(7,row.getLong(0));assertEquals(1,row.getLong(1));assertEquals(0,row.getLong(2));assertEquals(1,row.getLong(3));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT id,instance_id,revision,start_minute,end_minute,location,activity,resting FROM virtual_schedules WHERE world_id=?",new Object[]{world})){
                    assertTrue(row.moveToFirst());assertEquals(selected,row.getString(0));assertEquals(actor,row.getString(1));assertEquals(2,row.getLong(2));
                    assertEquals(600,row.getLong(3));assertEquals(660,row.getLong(4));assertEquals(location,row.getString(5));assertEquals(edited,row.getString(6));assertEquals(1,row.getLong(7));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT day FROM virtual_schedule_days WHERE world_id=? AND schedule_id=? ORDER BY day",new Object[]{world,selected})){
                    assertTrue(row.moveToFirst());assertEquals(1,row.getLong(0));assertTrue(row.moveToNext());assertEquals(2,row.getLong(0));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT count(*) FROM virtual_schedule_days WHERE world_id=?",new Object[]{world})){
                    assertTrue(row.moveToFirst());assertEquals(2,row.getLong(0));
                }
                try(var row=db.rawQuery("SELECT revision,autonomy_enabled,proactive_enabled FROM character_instances WHERE world_id=? AND id=?",new Object[]{world,actor})){
                    assertTrue(row.moveToFirst());assertEquals(2,row.getLong(0));assertEquals(1,row.getLong(1));assertEquals(1,row.getLong(2));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery(KanataP7NativeReplyTiming.BUSY,new Object[]{world,actor,2L,610L,610L})){assertTrue(row.moveToFirst());assertEquals(1,row.getLong(0));assertFalse(row.moveToNext());}
                try(var row=db.rawQuery(KanataP7NativeReplyTiming.BUSY,new Object[]{world,actor,3L,610L,610L})){assertFalse(row.moveToFirst());}
                for(String table:java.util.List.of("messages","background_tasks","usage_events","life_grants")){
                    try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                }
                guard.check();return true;
            }));
        }finally{java.util.Arrays.fill(password,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertEquals(committed,KanataDurableTxControl.sha256FileHex(file));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryVirtualSchedulePid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryVirtualScheduleCold",String.valueOf(cold));marker.putString("ordinaryVirtualScheduleId",selected);
        marker.putString("ordinaryVirtualScheduleDb",committed);marker.putString("ordinaryVirtualScheduleVerified","true");instr.sendStatus(0,marker);
    }

    @Test public void ordinaryPresetWorldPolicyUiAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7WorldPolicyCold"));
        String world=args.getString("p7PresetSeedWorld"),actor=args.getString("p7ActivityControlActor"),schedule=args.getString("p7VirtualScheduleId");
        assertNotNull(world);assertNotNull(actor);assertNotNull(schedule);
        String master="Synthetic-P7-ordinary-stage-4681";
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7WorldPolicyDb"),original);
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);choose(ui,"p7-native-world",world);
            clickControl(ui,"p7-native-activity-controls");clickControl(ui,"p7-native-policy-open");
            String editor=control("p7-native-policy-editor");
            waitDom(ui,editor+"&&"+editor+".getAttribute('data-world-revision')==='"+(cold?8:7)+"'&&"+editor+".getAttribute('data-policy-revision')==='"+(cold?2:1)+"'");
            assertEquals(cold?"2":"0",eval(ui,"Number("+control("p7-native-policy-daily")+".value)"));
            if(!cold){
                scheduleField(ui,"p7-native-policy-daily","2");clickControl(ui,"p7-native-policy-cancel");
                waitDom(ui,"!"+editor);assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
                clickControl(ui,"p7-native-policy-open");
                scheduleField(ui,"p7-native-policy-daily","2");scheduleField(ui,"p7-native-policy-catchup","6");
                scheduleField(ui,"p7-native-policy-quiet-start","1300");scheduleField(ui,"p7-native-policy-quiet-end","420");
                for(String[] entry:new String[][]{{"p7-native-policy-freedom","standard"},{"p7-native-policy-channel","group"}}){
                    String el="Array.from(document.querySelectorAll('[data-test="+entry[0]+"]')).find(e=>e.dataset.value==="+JSONObject.quote(entry[1])+")";waitDom(ui,el+"&&!"+el+".disabled");eval(ui,el+".click()");
                }
                clickControl(ui,"p7-native-policy-save");
                waitDom(ui,editor+".getAttribute('data-world-revision')==='8'&&"+editor+".getAttribute('data-policy-revision')==='2'");
            }
            assertEquals("2",eval(ui,"Number("+control("p7-native-policy-daily")+".value)"));
            assertEquals("6",eval(ui,"Number("+control("p7-native-policy-catchup")+".value)"));
            assertEquals("\"true\"",eval(ui,"document.querySelector('[data-test=p7-native-policy-freedom][data-value=standard]').getAttribute('aria-pressed')"));
            assertEquals("\"true\"",eval(ui,"document.querySelector('[data-test=p7-native-policy-channel][data-value=group]').getAttribute('aria-pressed')"));
            clickControl(ui,"p7-native-usage-inspect");
            waitDom(ui,control("p7-native-usage-summary")+"&&"+control("p7-native-usage-summary")+".getAttribute('data-count')==='0'");
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            if(!cold){
                String committed=KanataDurableTxControl.sha256FileHex(file);assertNotEquals(original,committed);
                var adopted=adopt(ui,master);assertTrue(adopted.getBoolean("ok"));
                var stale=new JSONObject().put("type","setWorldPolicy").put("worldId",world).put("worldRevision",7).put("policyRevision",1)
                        .put("dailyDialogueLimit",0).put("maxCatchUpHours",3).put("freedom","strict").put("quietStartMinute",1320).put("quietEndMinute",480).put("socialChannel","private");
                assertFalse(command(ui,adopted.getJSONObject("value"),stale).getBoolean("ok"));assertEquals(committed,KanataDurableTxControl.sha256FileHex(file));
            }
        }
        String committed=KanataDurableTxControl.sha256FileHex(file);if(cold)assertEquals(original,committed);else assertNotEquals(original,committed);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(worker);assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                try(var row=db.rawQuery("SELECT revision,daily_dialogue_limit,max_catch_up_hours,freedom,quiet_start_minute,quiet_end_minute,social_channel FROM autonomy_policies WHERE world_id=?",new Object[]{world})){
                    assertTrue(row.moveToFirst());assertEquals(2,row.getLong(0));assertEquals(2,row.getLong(1));assertEquals(6,row.getLong(2));
                    assertEquals("standard",row.getString(3));assertEquals(1300,row.getLong(4));assertEquals(420,row.getLong(5));assertEquals("group",row.getString(6));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT revision,autonomy_enabled,proactive_enabled,notifications_enabled FROM worlds WHERE id=?",new Object[]{world})){
                    assertTrue(row.moveToFirst());assertEquals(8,row.getLong(0));assertEquals(1,row.getLong(1));assertEquals(0,row.getLong(2));assertEquals(1,row.getLong(3));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT id,instance_id,revision,start_minute,end_minute,activity FROM virtual_schedules WHERE world_id=?",new Object[]{world})){
                    assertTrue(row.moveToFirst());assertEquals(schedule,row.getString(0));assertEquals(actor,row.getString(1));assertEquals(2,row.getLong(2));
                    assertEquals(600,row.getLong(3));assertEquals(660,row.getLong(4));assertEquals("合成已编辑活动",row.getString(5));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT revision,autonomy_enabled,proactive_enabled FROM character_instances WHERE world_id=? AND id=?",new Object[]{world,actor})){
                    assertTrue(row.moveToFirst());assertEquals(2,row.getLong(0));assertEquals(1,row.getLong(1));assertEquals(1,row.getLong(2));assertFalse(row.moveToNext());
                }
                for(String table:java.util.List.of("messages","background_tasks","usage_events","life_grants")){
                    try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                }
                guard.check();return true;
            }));
        }finally{java.util.Arrays.fill(password,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertEquals(committed,KanataDurableTxControl.sha256FileHex(file));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryWorldPolicyPid",String.valueOf(Process.myPid()));marker.putString("ordinaryWorldPolicyCold",String.valueOf(cold));
        marker.putString("ordinaryWorldPolicyDb",committed);marker.putString("ordinaryWorldPolicyVerified","true");instr.sendStatus(0,marker);
    }

    private static void waitManualWindowFinished(ActivityScenario<MainActivity> ui)throws Exception{
        long deadline=android.os.SystemClock.elapsedRealtime()+180_000L;
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            String state=eval(ui,"(function(){let r="+control("p7-native-chat-rehearsal")+",v="+control("p7-native-manual-window-result")+";"+
                "if(v&&v.dataset.windows==='6'&&r?.getAttribute('aria-busy')==='false')return 'PASS';"+
                "if(r?.getAttribute('aria-busy')==='true')return 'BUSY';if("+control("p7-native-chat-unlock")+")return 'LOCKED';return 'TERMINAL'})()");
            if("\"PASS\"".equals(state))return;
            if("\"LOCKED\"".equals(state)||"\"TERMINAL\"".equals(state))throw new AssertionError("P7_MANUAL_WINDOW_TERMINAL_"+state);
            Thread.sleep(100);
        }
        throw new AssertionError("P7_MANUAL_WINDOW_UI_TIMEOUT");
    }
    @Test public void ordinaryPresetManualWindowUiAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7ManualWindowCold"));
        String world=args.getString("p7PresetSeedWorld"),actor=args.getString("p7ActivityControlActor"),schedule=args.getString("p7VirtualScheduleId");
        assertNotNull(world);assertNotNull(actor);assertNotNull(schedule);
        String master="Synthetic-P7-ordinary-stage-4681";
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7ManualWindowDb"),original);
        long anchor,watermark,events,skipped;
        if(!cold){
            // Only signed disposable instrumentation can provide historical
            // setup. The normal UI gets no synthetic clock or rewind command.
            KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            char[] pwd=master.toCharArray();
            try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
                assertNotNull(worker);
                var fields=new java.util.LinkedHashMap<String,Object>();
                fields.put("type","editActorSchedule");fields.put("worldId",world);fields.put("actorId",actor);fields.put("worldRevision",8L);
                fields.put("scheduleId",schedule);fields.put("scheduleRevision",2L);fields.put("daysMask",127);fields.put("startMinute",0);fields.put("endMinute",1440);
                fields.put("location","合成补算地点");fields.put("activity","合成补算活动");fields.put("resting",true);
                var edit=new KanataP7NativeVirtualScheduleSql.Write(KanataP7NativeChatCommand.parse(fields),()->true);
                worker.executeScopedWriteRehearsal(assets,edit);assertTrue(edit.receipt().changed());
                var seed=new KanataP7NativeManualWindow.FixtureSeed(world,actor,schedule);
                worker.executeScopedWriteRehearsal(assets,seed);anchor=seed.anchor();
            }finally{java.util.Arrays.fill(pwd,'\0');}
        }else anchor=Long.parseLong(args.getString("p7ManualWindowAnchor"));
        String seeded=KanataDurableTxControl.sha256FileHex(file);
        if(!cold)assertNotEquals(original,seeded);
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);choose(ui,"p7-native-world",world);
            clickControl(ui,"p7-native-activity-controls");String editor=control("p7-native-activity-editor");
            waitDom(ui,editor+"&&"+editor+".getAttribute('data-world-revision')==='9'");
            if(!cold){
                assertEquals(Long.toString(anchor),eval(ui,"Number("+editor+".getAttribute('data-watermark'))"));
                clickControl(ui,"p7-native-manual-window-start");clickControl(ui,"p7-native-manual-window-cancel");
                waitDom(ui,"!"+control("p7-native-manual-window-confirm"));assertEquals(seeded,KanataDurableTxControl.sha256FileHex(file));
                clickControl(ui,"p7-native-manual-window-start");clickControl(ui,"p7-native-manual-window-confirm");waitManualWindowFinished(ui);
                String result=control("p7-native-manual-window-result");
                watermark=Long.parseLong(eval(ui,"Number("+result+".dataset.watermark)"));
                events=Long.parseLong(eval(ui,"Number("+result+".dataset.events)"));
                skipped=Long.parseLong(eval(ui,"Number("+result+".dataset.skippedMs)"));
                assertTrue(events>=6&&events<=12);assertTrue(skipped>0);assertEquals(Long.toString(watermark),eval(ui,"Number("+editor+".getAttribute('data-watermark'))"));
            }else{
                watermark=Long.parseLong(args.getString("p7ManualWindowWatermark"));events=Long.parseLong(args.getString("p7ManualWindowEvents"));
                skipped=Long.parseLong(args.getString("p7ManualWindowSkipped"));
                assertEquals(Long.toString(watermark),eval(ui,"Number("+editor+".getAttribute('data-watermark'))"));
                assertEquals("false",eval(ui,"Boolean("+control("p7-native-manual-window-result")+")"));
                assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
            }
            // Signed real WebView route: no role event is visible in ordinary mode,
            // explicit management reveals exactly the rule events without writing.
            String beforeView=KanataDurableTxControl.sha256FileHex(file);
            String panel=control("p7-native-world-events-panel"),rowSelector="[data-test=p7-native-world-event]";
            clickControl(ui,"p7-native-world-events");waitDom(ui,panel+"&&"+panel+".dataset.mode==='ordinary'");
            assertEquals("0",eval(ui,"document.querySelectorAll('"+rowSelector+"').length"));
            clickControl(ui,"p7-native-world-events-god");
            assertEquals("0",eval(ui,"document.querySelectorAll('"+rowSelector+"').length"));
            clickControl(ui,"p7-native-world-events-god-confirm");
            waitDom(ui,panel+"&&"+panel+".dataset.mode==='god'");
            assertEquals(Long.toString(events),eval(ui,"document.querySelectorAll('"+rowSelector+"').length"));
            assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-activity-private-scene],[data-test=p7-native-activity-group-link]').length"));
            clickControl(ui,"p7-native-world-events-ordinary");waitDom(ui,panel+"&&"+panel+".dataset.mode==='ordinary'");
            assertEquals("0",eval(ui,"document.querySelectorAll('"+rowSelector+"').length"));
            assertEquals(beforeView,KanataDurableTxControl.sha256FileHex(file));
            clickControl(ui,"p7-native-usage-inspect");waitDom(ui,control("p7-native-usage-summary")+"&&"+control("p7-native-usage-summary")+".getAttribute('data-count')==='0'");
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            if(!cold){
                String committed=KanataDurableTxControl.sha256FileHex(file);assertNotEquals(seeded,committed);
                var adopted=adopt(ui,master);assertTrue(adopted.getBoolean("ok"));
                // Stale original command cannot replay a committed deterministic window.
                assertFalse(command(ui,adopted.getJSONObject("value"),new JSONObject().put("type","advanceManualWindow").put("worldId",world)
                    .put("worldRevision",9).put("watermark",anchor)).getBoolean("ok"));
                assertEquals(committed,KanataDurableTxControl.sha256FileHex(file));
            }
        }
        String committed=KanataDurableTxControl.sha256FileHex(file);if(cold)assertEquals(original,committed);else assertNotEquals(seeded,committed);
        long expectedWatermark=watermark,expectedEvents=events,expectedSkipped=skipped,expectedAnchor=anchor;
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] pwd=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
            assertNotNull(worker);assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                try(var row=db.rawQuery("SELECT revision,last_simulated_at,autonomy_enabled,proactive_enabled,notifications_enabled FROM worlds WHERE id=?",new Object[]{world})){
                    assertTrue(row.moveToFirst());assertEquals(9,row.getLong(0));assertEquals(expectedWatermark,row.getLong(1));assertEquals(1,row.getLong(2));assertEquals(0,row.getLong(3));assertEquals(1,row.getLong(4));assertFalse(row.moveToNext());
                }
                long count=0,linked=0,last=expectedAnchor,skippedSum=0;
                try(var rows=db.rawQuery("SELECT idempotency_key,state,source_revision,attempt,not_before,lease_until,json_extract(metadata_json,'$.simulationWindow.start'),json_extract(metadata_json,'$.simulationWindow.end'),json_extract(metadata_json,'$.simulationWindow.skippedMs'),(SELECT count(*) FROM task_result_events r WHERE r.world_id=t.world_id AND r.task_id=t.id) FROM background_tasks t WHERE world_id=? AND kind='world' ORDER BY not_before,id",
                        new Object[]{world})){
                    while(rows.moveToNext()){
                        long start=rows.getLong(6),end=rows.getLong(7),gap=rows.getLong(8);
                        assertEquals("world-window-v1:"+(start/1800000L)+":"+end,rows.getString(0));
                        assertEquals("succeeded",rows.getString(1));assertEquals(9,rows.getLong(2));assertEquals(1,rows.getLong(3));
                        assertEquals(start,rows.getLong(4));assertEquals(0,rows.getLong(5));assertEquals(1800000L,end-start);
                        assertEquals(start-last,gap);assertTrue(gap>=0);if(count>0)assertEquals(0,gap);
                        skippedSum+=gap;last=end;linked+=rows.getLong(9);count++;
                    }
                }
                assertEquals(6,count);assertEquals(expectedWatermark,last);assertEquals(expectedEvents,linked);assertEquals(expectedSkipped,skippedSum);
                try(var row=db.rawQuery("SELECT count(*) FROM world_events WHERE world_id=? AND status='committed' AND kind IN ('move','rest') AND visibility='private' AND causality='explicit'",new Object[]{world})){
                    assertTrue(row.moveToFirst());assertEquals(expectedEvents,row.getLong(0));
                }
                try(var row=db.rawQuery("SELECT location FROM character_instances WHERE world_id=? AND id=?",new Object[]{world,actor})){
                    assertTrue(row.moveToFirst());assertEquals("合成补算地点",row.getString(0));assertFalse(row.moveToNext());
                }
                for(String table:java.util.List.of("messages","usage_events","life_grants")){
                    try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                }
                guard.check();return true;
            }));
        }finally{java.util.Arrays.fill(pwd,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);assertEquals(committed,KanataDurableTxControl.sha256FileHex(file));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryManualWindowPid",String.valueOf(Process.myPid()));marker.putString("ordinaryManualWindowCold",String.valueOf(cold));
        marker.putString("ordinaryManualWindowAnchor",String.valueOf(anchor));marker.putString("ordinaryManualWindowWatermark",String.valueOf(watermark));
        marker.putString("ordinaryManualWindowEvents",String.valueOf(events));marker.putString("ordinaryManualWindowSkipped",String.valueOf(skipped));marker.putString("ordinaryManualWindowDb",committed);
        marker.putString("ordinaryManualWindowVerified","true");marker.putString("ordinaryWorldActivityUiVerified","true");instr.sendStatus(0,marker);
    }

    private static String eventReviewOtherDigest(net.zetetic.database.sqlcipher.SQLiteDatabase db,String world,String event,String replacement)throws Exception{
        var rows=new org.json.JSONArray();
        try(var cursor=db.rawQuery("SELECT id,revision,status,summary,visibility FROM world_events WHERE world_id=? AND id<>? AND id<>? ORDER BY id",
            new Object[]{world,event,replacement==null?"":replacement})){
            while(cursor.moveToNext())rows.put(new org.json.JSONArray().put(cursor.getString(0)).put(cursor.getLong(1)).put(cursor.getString(2)).put(cursor.getString(3)).put(cursor.getString(4)));
        }
        try(var cursor=db.rawQuery("SELECT task_id,event_id FROM task_result_events WHERE world_id=? ORDER BY task_id,event_id",new Object[]{world})){
            while(cursor.moveToNext())rows.put(new org.json.JSONArray().put(cursor.getString(0)).put(cursor.getString(1)));
        }
        try(var cursor=db.rawQuery("SELECT id,revision,trust,intimacy,understanding FROM relationships WHERE world_id=? ORDER BY id",new Object[]{world})){
            while(cursor.moveToNext())rows.put(new org.json.JSONArray().put(cursor.getString(0)).put(cursor.getLong(1)).put(cursor.getDouble(2)).put(cursor.getDouble(3)).put(cursor.getDouble(4)));
        }
        return KanataDurableTxControl.sha256Hex(rows.toString().getBytes(StandardCharsets.UTF_8));
    }
    private static String reviewEventButton(String event,String name){
        return "Array.from(document.querySelectorAll('[data-test=p7-native-world-event]')).find(e=>e.dataset.id==="+JSONObject.quote(event)+").querySelector('[data-test="+name+"]')";
    }
    @Test public void ordinaryPresetEventReviewUiAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7EventReviewCold"));
        String world=args.getString("p7PresetSeedWorld"),master="Synthetic-P7-ordinary-stage-4681",summary="合成修正后的候选";
        assertNotNull(world);
        long originalEvents=Long.parseLong(args.getString("p7EventReviewOriginalEvents"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7EventReviewDb"),original);
        // Read the isolated actual deterministic event fixture, not a new event model.
        String[] selected=new String[3];
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] pwd=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
            assertNotNull(worker);assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                if(cold){selected[0]=args.getString("p7EventReviewEvent");selected[1]=args.getString("p7EventReviewRevision");selected[2]=args.getString("p7EventReviewOthers");}
                else{
                    try(var row=db.rawQuery("SELECT e.id,e.revision FROM world_events e WHERE e.world_id=? AND e.status='committed' AND e.kind IN ('move','rest') AND NOT EXISTS(SELECT 1 FROM event_causes c WHERE c.world_id=e.world_id AND c.cause_event_id=e.id) ORDER BY e.effective_at DESC,e.id DESC LIMIT 1",new Object[]{world})){
                        assertTrue(row.moveToFirst());selected[0]=row.getString(0);selected[1]=String.valueOf(row.getLong(1));assertFalse(row.moveToNext());
                    }
                    selected[2]=eventReviewOtherDigest(db,world,selected[0],null);
                }
                guard.check();return true;
            }));
        }finally{java.util.Arrays.fill(pwd,'\0');}
        String event=selected[0],otherDigest=selected[2];long revision=Long.parseLong(selected[1]);
        assertNotNull(event);assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);choose(ui,"p7-native-world",world);
            String panel=control("p7-native-world-events-panel"),review=control("p7-native-event-review-panel");
            clickControl(ui,"p7-native-world-events");waitDom(ui,panel+"&&"+panel+".dataset.mode==='ordinary'");
            assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-event-review-start]').length"));
            clickControl(ui,"p7-native-world-events-god");clickControl(ui,"p7-native-world-events-god-confirm");waitDom(ui,panel+"&&"+panel+".dataset.mode==='god'");
            if(!cold){
                String edit=reviewEventButton(event,"p7-native-event-correct-start");
                waitDom(ui,edit+"&&!"+edit+".disabled");eval(ui,edit+".click()");
                waitDom(ui,review+"&&"+review+".dataset.reviewed==='1'&&"+review+".dataset.more==='false'");
                clickControl(ui,"p7-native-event-review-cancel");waitDom(ui,"!"+review);
                assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
                waitDom(ui,edit+"&&!"+edit+".disabled");eval(ui,edit+".click()");
                waitDom(ui,review+"&&"+review+".dataset.reviewed==='1'&&"+review+".dataset.more==='false'");
                String input=control("p7-native-event-review-summary");
                eval(ui,input+".value="+JSONObject.quote(summary)+";"+input+".dispatchEvent(new Event('input',{bubbles:true}))");
                clickControl(ui,"p7-native-event-review-confirm-start");
                assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
                clickControl(ui,"p7-native-event-review-submit");
                String result=control("p7-native-event-review-result");
                waitDom(ui,result+"&&"+result+".dataset.status==='confirmed'&&"+panel);
                assertEquals("true",eval(ui,"Boolean(Array.from(document.querySelectorAll('[data-test=p7-native-world-event]')).find(e=>e.textContent.includes("+JSONObject.quote(summary)+")))"));
                assertNotEquals(original,KanataDurableTxControl.sha256FileHex(file));
            }else{
                assertEquals("true",eval(ui,"Boolean(Array.from(document.querySelectorAll('[data-test=p7-native-world-event]')).find(e=>e.dataset.id==="+JSONObject.quote(args.getString("p7EventReviewReplacement"))+"&&e.textContent.includes("+JSONObject.quote(summary)+")))"));
                assertEquals("false",eval(ui,"Boolean("+reviewEventButton(event,"p7-native-event-review-start")+")"));
                assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
            }
            clickControl(ui,"p7-native-world-events-ordinary");waitDom(ui,panel+"&&"+panel+".dataset.mode==='ordinary'");
            assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-event-review-start]').length"));
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
        }
        String committed=KanataDurableTxControl.sha256FileHex(file);if(cold)assertEquals(original,committed);else assertNotEquals(original,committed);
        String[] proofIds=new String[2];
        KanataSqlitePlugin.closeAdmission();se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        pwd=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
            assertNotNull(worker);assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                try(var row=db.rawQuery("SELECT command_key,result_id FROM domain_command_receipts WHERE json_extract(command_key,'$[0]')='event:correct-confirmed' AND json_extract(command_key,'$[1]')=? AND json_extract(command_key,'$[2]')=?",new Object[]{world,event})){
                    assertTrue(row.moveToFirst());var key=new org.json.JSONArray(row.getString(0));assertEquals(4,key.length());
                    String opaque=key.getString(3);assertTrue(opaque.startsWith("event-management-"));proofIds[0]=opaque.substring("event-management-".length());
                    proofIds[1]=row.getString(1);assertFalse(row.moveToNext());
                }
                if(cold)assertEquals(args.getString("p7EventReviewReplacement"),proofIds[1]);
                try(var row=db.rawQuery("SELECT status,revision FROM world_events WHERE world_id=? AND id=?",new Object[]{world,event})){
                    assertTrue(row.moveToFirst());assertEquals("revoked",row.getString(0));assertEquals(revision+1,row.getLong(1));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT status,revision,replaces_event_id,summary FROM world_events WHERE world_id=? AND id=?",new Object[]{world,proofIds[1]})){
                    assertTrue(row.moveToFirst());assertEquals("candidate",row.getString(0));assertEquals(1,row.getLong(1));assertEquals(event,row.getString(2));assertEquals(summary,row.getString(3));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT count(*) FROM world_events WHERE world_id=?",new Object[]{world})){
                    assertTrue(row.moveToFirst());assertEquals(originalEvents+1,row.getLong(0));
                }
                assertEquals(otherDigest,eventReviewOtherDigest(db,world,event,proofIds[1]));
                for(String table:java.util.List.of("messages","usage_events","life_grants")){
                    try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                }
                // Native independent durable receipt proof (ticket is never logged).
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                    var request=KanataP7NativeChatCommand.parse(java.util.Map.of("type","inspectWorldEventReviewOutcome","mode","god","worldId",world,"eventId",event,
                        "ticket",proofIds[0],"rootRevision",revision,"correction",true));
                    var receipt=KanataP7NativeEventManagement.inspectOutcome(db,catalog,guard,request);
                    assertEquals("confirmed",receipt.get("status"));assertEquals(proofIds[1],receipt.get("replacementId"));
                }
                guard.check();return true;
            }));
        }finally{java.util.Arrays.fill(pwd,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);assertEquals(committed,KanataDurableTxControl.sha256FileHex(file));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryEventReviewPid",String.valueOf(Process.myPid()));marker.putString("ordinaryEventReviewCold",String.valueOf(cold));
        marker.putString("ordinaryEventReviewDb",committed);marker.putString("ordinaryEventReviewEvent",event);marker.putString("ordinaryEventReviewRevision",String.valueOf(revision));
        marker.putString("ordinaryEventReviewReplacement",proofIds[1]);marker.putString("ordinaryEventReviewOthers",otherDigest);
        marker.putString("ordinaryEventReviewVerified","true");instr.sendStatus(0,marker);
    }

    private static KanataP7NativeSocialStage.Result socialStage(KanataDurableTxControl.OrdinaryActiveConversationSession worker,
        android.content.Context assets,org.json.JSONObject request,java.util.function.BooleanSupplier current)throws Exception{
        var write=new KanataP7NativeSocialStage.Write(request,current);
        worker.executeScopedWriteRehearsal(assets,write);return write.result();
    }
    private static org.json.JSONObject socialAttempt(String id,long started,int estimated)throws Exception{
        return new org.json.JSONObject().put("id",id).put("model","p7-native-social-fixture").put("officialProvider",false)
            .put("startedAt",started).put("finishedAt",org.json.JSONObject.NULL).put("transport","json").put("status","pending")
            .put("errorCode","").put("finishReason","").put("usage",org.json.JSONObject.NULL).put("estimatedInputTokens",estimated).put("estimatedOutputTokens",0);
    }
    /** Dedicated fresh signed preset only; no credentials or provider traffic
     * from the product renderer. Every stage is an independently durable
     * authenticated native transaction; fixture completion is outside them. */
    @Test public void ordinaryPresetNativeSocialStagesAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7SocialStageCold")),stale="true".equals(args.getString("p7SocialStageStale"));
        String world=args.getString("p7PresetSeedWorld"),master="Synthetic-P7-ordinary-stage-4681";
        assertNotNull(world);var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7SocialStageDb"),original);
        String[] owner={null},task={args.getString("p7SocialStageTask")},conversation={args.getString("p7SocialStageConversation")},event={args.getString("p7SocialStageEvent")};
        String[] speakers={args.getString("p7SocialStageFirst"),args.getString("p7SocialStageSecond")};
        final String one="合成离线原生交流第一句",two="合成离线原生交流第二句";
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] pwd=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
            assertNotNull(worker);
            if(!cold){
                final long[] versions={0,1};var actorIds=new java.util.ArrayList<String>();var actorRevs=new java.util.ArrayList<Long>();
                assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT revision FROM worlds WHERE id=?",new Object[]{world})){assertTrue(row.moveToFirst());versions[0]=row.getLong(0);assertFalse(row.moveToNext());}
                    try(var row=db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1",new Object[]{})){assertTrue(row.moveToFirst());owner[0]=row.getString(0);assertFalse(row.moveToNext());}
                    try(var row=db.rawQuery("SELECT revision FROM autonomy_policies WHERE world_id=?",new Object[]{world})){if(row.moveToFirst()){versions[1]=row.getLong(0);assertFalse(row.moveToNext());}}
                    try(var row=db.rawQuery("SELECT id,revision FROM character_instances WHERE world_id=? ORDER BY id",new Object[]{world})){while(row.moveToNext()){actorIds.add(row.getString(0));actorRevs.add(row.getLong(1));}}
                    assertEquals(5,actorIds.size());guard.check();return true;
                }));
                long rev=versions[0];
                var act=new KanataP7NativeActivitySql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","setWorldActivity","worldId",world,"worldRevision",rev,
                    "autonomyEnabled",true,"proactiveEnabled",false,"notificationsEnabled",false)),()->true);
                worker.executeScopedWriteRehearsal(assets,act);rev=act.receipt().projection().world().revision();
                for(int index=0;index<actorIds.size();index++){
                    var actor=new KanataP7NativeActivitySql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","setActorActivity","worldId",world,"worldRevision",rev,
                        "actorId",actorIds.get(index),"actorRevision",actorRevs.get(index),"autonomyEnabled",index<2,"proactiveEnabled",false)),()->true);
                    worker.executeScopedWriteRehearsal(assets,actor);rev=actor.receipt().projection().world().revision();
                }
                var policy=new KanataP7NativeWorldPolicySql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","setWorldPolicy","worldId",world,"worldRevision",rev,
                    "policyRevision",versions[1],"dailyDialogueLimit",2,"maxCatchUpHours",6,"freedom","standard","quietStartMinute",0,"quietEndMinute",0,"socialChannel","private")),()->true);
                worker.executeScopedWriteRehearsal(assets,policy);rev=policy.receipt().projection().world().revision();
                for(int index=0;index<2;index++){
                    var schedule=new KanataP7NativeVirtualScheduleSql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","createActorSchedule","worldId",world,"actorId",actorIds.get(index),
                        "worldRevision",rev,"daysMask",127,"startMinute",0,"endMinute",1440,"location","合成社交地点","activity","合成社交活动","resting",false)),()->true);
                    worker.executeScopedWriteRehearsal(assets,schedule);rev=schedule.receipt().worldRevision();
                }
                var seed=new KanataP7NativeSocialStage.FixtureSeed(world,actorIds.get(0),actorIds.get(1),rev);
                worker.executeScopedWriteRehearsal(assets,seed);
                var window=new KanataP7NativeManualWindow.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","advanceManualWindow","worldId",world,
                    "worldRevision",rev,"watermark",seed.anchor())),()->true);
                worker.executeScopedWriteRehearsal(assets,window);assertEquals(1,window.receipt().windows());
                var begin=socialStage(worker,assets,KanataP7NativeSocialSession.beginRequest(world,rev,window.receipt().watermark()),()->true);
                var session=KanataP7NativeSocialSession.begin(begin.receipt(),world,owner[0],begin.issuedWall(),begin.issuedMonotonic());
                java.util.function.BooleanSupplier current=()->session.current(android.os.SystemClock.elapsedRealtime());
                try{
                    for(int index=0;index<2;index++){
                        var staged=socialStage(worker,assets,session.prepare(android.os.SystemClock.elapsedRealtime()),current);
                        session.prepared(staged.receipt(),android.os.SystemClock.elapsedRealtime());
                        speakers[index]=staged.receipt().getString("speakerId");assertEquals(actorIds.get(index),speakers[index]);
                        task[0]=staged.receipt().getString("taskId");conversation[0]=staged.receipt().getString("conversationId");
                        var prepared=staged.receipt().getJSONArray("messages");var prompt=new StringBuilder();
                        for(int pos=0;pos<prepared.length();pos++){if(pos>0)prompt.append('\n');prompt.append(prepared.getJSONObject(pos).getString("content"));}
                        String digest=prompt.toString();
                        assertTrue(digest.contains("合成社交地点"));assertTrue(digest.contains("自己的角色："));assertEquals(index==1,digest.contains(one));
                        String attemptId="p7-social-attempt-"+java.util.UUID.randomUUID();
                        var pending=socialAttempt(attemptId,System.currentTimeMillis(),digest.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
                        session.pendingRecorded(socialStage(worker,assets,session.pending(pending,android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
                        if(stale){
                            assertEquals(0,index);
                            // Actual ordinary native world activity command
                            // revokes the scene between durable pending and
                            // dispatch. The failed stage closes its worker.
                            var revoke=new KanataP7NativeActivitySql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","setWorldActivity","worldId",world,"worldRevision",rev,
                                "autonomyEnabled",false,"proactiveEnabled",false,"notificationsEnabled",false)),()->true);
                            worker.executeScopedWriteRehearsal(assets,revoke);assertTrue(revoke.receipt().changed());
                            var dispatchRequest=session.dispatch(android.os.SystemClock.elapsedRealtime());
                            assertThrows(Exception.class,()->socialStage(worker,assets,dispatchRequest,current));
                            assertThrows(IllegalStateException.class,()->session.consumeOfflineTransport(android.os.SystemClock.elapsedRealtime()));
                            assertThrows(Exception.class,()->worker.backup((db,guard)->true));
                            var terminal=new org.json.JSONObject(pending.toString()).put("status","failed").put("finishedAt",System.currentTimeMillis()).put("errorCode","SOCIAL_SCENE_EXPIRED");
                            // No transport took place; reauthenticate before
                            // recording the known pending failure and task CAS.
                            char[] recovery=master.toCharArray();
                            try(var replacement=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,recovery,se,we,()->true)){
                                assertNotNull(replacement);
                                session.failureSettled(socialStage(replacement,assets,session.settleFailure(terminal),()->true).receipt());
                                session.failureRecorded(socialStage(replacement,assets,session.fail(),()->true).receipt());
                                assertThrows(IllegalStateException.class,()->session.complete(android.os.SystemClock.elapsedRealtime()));
                            }finally{java.util.Arrays.fill(recovery,'\0');}
                            speakers[1]="none";event[0]="none";break;
                        }
                        session.dispatchRecorded(socialStage(worker,assets,session.dispatch(android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
                        var messages=session.consumeOfflineTransport(android.os.SystemClock.elapsedRealtime());assertTrue(messages.length()>=2);
                        assertThrows(IllegalStateException.class,()->session.consumeOfflineTransport(android.os.SystemClock.elapsedRealtime()));
                        // Deterministic offline fixture transport after the
                        // prior stage returned. No network, model key or SQL.
                        String response=index==0?one:two;
                        var terminal=new org.json.JSONObject(pending.toString()).put("status","succeeded").put("finishedAt",System.currentTimeMillis())
                            .put("finishReason","stop").put("estimatedOutputTokens",response.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                            .put("usage",new org.json.JSONObject().put("promptTokens",12).put("completionTokens",3).put("cacheHitTokens",org.json.JSONObject.NULL));
                        session.settled(socialStage(worker,assets,session.settleSuccess(terminal,response,android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
                        session.accepted(socialStage(worker,assets,session.accept(android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
                    }
                    if(!stale){
                    assertNotEquals(speakers[0],speakers[1]);
                    var saved=socialStage(worker,assets,session.complete(android.os.SystemClock.elapsedRealtime()),current);
                    session.completed(saved.receipt(),android.os.SystemClock.elapsedRealtime());event[0]=saved.receipt().getString("eventId");
                    assertThrows(IllegalStateException.class,()->session.complete(android.os.SystemClock.elapsedRealtime()));
                    var proof=(KanataP7NativeSocialStage.Result)worker.backup((db,guard)->{
                        try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                            var catalog=new org.json.JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                            return KanataP7NativeSocialStage.outcome(context,db,catalog,guard,session,owner[0]);
                        }
                    });
                    assertEquals(event[0],session.outcomeRecorded(proof.receipt(),owner[0]));
                    }
                }finally{session.close();}
            }
        }finally{java.util.Arrays.fill(pwd,'\0');}
        // Independent authenticated worker proof; the cold invocation additionally
        // has no retained stage memory and a distinct PID. Reopen even after
        // a refused dispatch closed the prior worker.
        char[] verification=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,verification,se,we,()->true)){
            assertNotNull(worker);
            assertNotNull(task[0]);assertNotNull(conversation[0]);assertNotNull(event[0]);assertNotNull(speakers[0]);assertNotNull(speakers[1]);
            assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                if(stale){
                    assertEquals("none",event[0]);assertEquals("none",speakers[1]);
                    try(var row=db.rawQuery("SELECT state,kind,conversation_id,error_code,lease_until FROM background_tasks WHERE world_id=? AND id=?",new Object[]{world,task[0]})){
                        assertTrue(row.moveToFirst());assertEquals("failed",row.getString(0));assertEquals("world",row.getString(1));assertEquals(conversation[0],row.getString(2));assertEquals("SOCIAL_GENERATION_FAILED",row.getString(3));assertEquals(0,row.getLong(4));assertFalse(row.moveToNext());
                    }
                    for(String table:new String[]{"task_sources","task_result_events"})try(var row=db.rawQuery("SELECT count(*) FROM "+table+" WHERE world_id=? AND task_id=?",new Object[]{world,task[0]})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                    try(var row=db.rawQuery("SELECT instance_id,status,model,prompt_tokens,completion_tokens,purpose,error_code FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",new Object[]{world,conversation[0],task[0]})){
                        assertTrue(row.moveToFirst());assertEquals(speakers[0],row.getString(0));assertEquals("failed",row.getString(1));assertEquals("p7-native-social-fixture",row.getString(2));assertTrue(row.isNull(3));assertTrue(row.isNull(4));assertEquals("world",row.getString(5));assertEquals("SOCIAL_SCENE_EXPIRED",row.getString(6));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT count(*) FROM messages",new Object[]{})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                    try(var row=db.rawQuery("SELECT count(*) FROM usage_events",new Object[]{})){assertTrue(row.moveToFirst());assertEquals(1,row.getLong(0));}
                    guard.check();return true;
                }
                try(var row=db.rawQuery("SELECT t.state,t.kind,t.conversation_id,e.id,e.status,e.visibility,e.revision FROM background_tasks t JOIN task_result_events r ON r.world_id=t.world_id AND r.task_id=t.id JOIN world_events e ON e.world_id=r.world_id AND e.id=r.event_id WHERE t.world_id=? AND t.id=?",new Object[]{world,task[0]})){
                    assertTrue(row.moveToFirst());assertEquals("succeeded",row.getString(0));assertEquals("world",row.getString(1));assertEquals(conversation[0],row.getString(2));
                    assertEquals(event[0],row.getString(3));assertEquals("committed",row.getString(4));assertEquals("participants",row.getString(5));assertEquals(2,row.getLong(6));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT m.sender_id,m.content,m.revision,m.status FROM task_sources s JOIN event_sources es ON es.world_id=s.world_id AND es.message_id=s.message_id AND es.message_revision=s.message_revision JOIN messages m ON m.world_id=s.world_id AND m.id=s.message_id AND m.revision=s.message_revision WHERE s.world_id=? AND s.task_id=? AND es.event_id=? AND m.conversation_id=? AND m.turn_id=s.task_id AND m.batch_id=s.task_id ORDER BY m.created_at,m.rowid",new Object[]{world,task[0],event[0],conversation[0]})){
                    assertTrue(row.moveToFirst());assertEquals(speakers[0],row.getString(0));assertEquals(one,row.getString(1));assertEquals(1,row.getLong(2));assertEquals("complete",row.getString(3));
                    assertTrue(row.moveToNext());assertEquals(speakers[1],row.getString(0));assertEquals(two,row.getString(1));assertEquals(1,row.getLong(2));assertEquals("complete",row.getString(3));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT instance_id,status,model,prompt_tokens,completion_tokens,purpose FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? ORDER BY rowid",new Object[]{world,conversation[0],task[0]})){
                    for(String actor:speakers){assertTrue(row.moveToNext());assertEquals(actor,row.getString(0));assertEquals("succeeded",row.getString(1));assertEquals("p7-native-social-fixture",row.getString(2));assertEquals(12,row.getLong(3));assertEquals(3,row.getLong(4));assertEquals("world",row.getString(5));}assertFalse(row.moveToNext());
                }
                for(String table:new String[]{"messages","usage_events"})try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){assertTrue(row.moveToFirst());assertEquals(2,row.getLong(0));}
                guard.check();return true;
            }));
        }finally{java.util.Arrays.fill(verification,'\0');}
        String committed=KanataDurableTxControl.sha256FileHex(file);if(cold)assertEquals(original,committed);else assertNotEquals(original,committed);
        var after=KanataDurableTxControl.probe(context,root,null,null);assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinarySocialStagePid",String.valueOf(Process.myPid()));marker.putString("ordinarySocialStageCold",String.valueOf(cold));
        marker.putString("ordinarySocialStageDb",committed);marker.putString("ordinarySocialStageTask",task[0]);marker.putString("ordinarySocialStageConversation",conversation[0]);
        marker.putString("ordinarySocialStageEvent",event[0]);marker.putString("ordinarySocialStageFirst",speakers[0]);marker.putString("ordinarySocialStageSecond",speakers[1]);
        marker.putString("ordinarySocialStageStale",String.valueOf(stale));marker.putString("ordinarySocialStageVerified","true");instr.sendStatus(0,marker);
    }

    @Test public void ordinaryPresetCandidateConfirmationUiAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7CandidateEventCold"));
        String world=args.getString("p7PresetSeedWorld"),event=args.getString("p7CandidateEventId"),oldEvent=args.getString("p7CandidateOldEvent");
        String others=args.getString("p7CandidateEventOthers"),master="Synthetic-P7-ordinary-stage-4681";
        long originalEvents=Long.parseLong(args.getString("p7CandidateOriginalEvents"));
        assertNotNull(world);assertNotNull(event);assertNotNull(oldEvent);assertNotNull(others);
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7CandidateEventDb"),original);
        String[] kind={null};
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] pwd=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
            assertNotNull(worker);assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                try(var row=db.rawQuery("SELECT status,revision,kind,replaces_event_id FROM world_events WHERE world_id=? AND id=?",new Object[]{world,event})){
                    assertTrue(row.moveToFirst());assertEquals(cold?"committed":"candidate",row.getString(0));assertEquals(cold?2:1,row.getLong(1));
                    kind[0]=row.getString(2);assertTrue(java.util.Set.of("move","rest").contains(kind[0]));assertEquals(oldEvent,row.getString(3));assertFalse(row.moveToNext());
                }
                assertEquals(others,eventReviewOtherDigest(db,world,oldEvent,event));
                guard.check();return true;
            }));
        }finally{java.util.Arrays.fill(pwd,'\0');}
        int expectedEffects="move".equals(kind[0])?1:2;
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);choose(ui,"p7-native-world",world);
            String panel=control("p7-native-world-events-panel"),review=control("p7-native-candidate-review-panel");
            clickControl(ui,"p7-native-world-events");waitDom(ui,panel+"&&"+panel+".dataset.mode==='ordinary'");
            assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-candidate-review-start]').length"));
            clickControl(ui,"p7-native-world-events-god");clickControl(ui,"p7-native-world-events-god-confirm");waitDom(ui,panel+"&&"+panel+".dataset.mode==='god'");
            String button=reviewEventButton(event,"p7-native-candidate-review-start");
            if(!cold){
                waitDom(ui,button+"&&!"+button+".disabled");eval(ui,button+".click()");
                waitDom(ui,review+"&&"+review+".querySelectorAll('li').length==="+expectedEffects);
                clickControl(ui,"p7-native-candidate-review-cancel");waitDom(ui,"!"+review);
                assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
                waitDom(ui,button+"&&!"+button+".disabled");eval(ui,button+".click()");
                waitDom(ui,review+"&&"+review+".querySelectorAll('li').length==="+expectedEffects);
                clickControl(ui,"p7-native-candidate-review-confirm-start");
                assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
                clickControl(ui,"p7-native-candidate-review-submit");
                String result=control("p7-native-candidate-review-result");waitDom(ui,result+"&&"+result+".dataset.status==='confirmed'&&"+panel);
                assertEquals("false",eval(ui,"Boolean("+button+")"));assertNotEquals(original,KanataDurableTxControl.sha256FileHex(file));
            }else{
                assertEquals("false",eval(ui,"Boolean("+button+")"));assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
            }
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
        }
        String committed=KanataDurableTxControl.sha256FileHex(file);if(cold)assertEquals(original,committed);else assertNotEquals(original,committed);
        KanataSqlitePlugin.closeAdmission();se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        pwd=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
            assertNotNull(worker);assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                try(var row=db.rawQuery("SELECT status,revision,replaces_event_id FROM world_events WHERE world_id=? AND id=?",new Object[]{world,event})){
                    assertTrue(row.moveToFirst());assertEquals("committed",row.getString(0));assertEquals(2,row.getLong(1));assertEquals(oldEvent,row.getString(2));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT count(*) FROM world_effects WHERE world_id=? AND event_id=?",new Object[]{world,event})){
                    assertTrue(row.moveToFirst());assertEquals(expectedEffects,row.getLong(0));
                }
                try(var row=db.rawQuery("SELECT count(*) FROM world_events WHERE world_id=?",new Object[]{world})){
                    assertTrue(row.moveToFirst());assertEquals(originalEvents+1,row.getLong(0));
                }
                assertEquals(others,eventReviewOtherDigest(db,world,oldEvent,event));
                for(String table:java.util.List.of("messages","usage_events","life_grants")){
                    try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                }
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                    var request=KanataP7NativeChatCommand.parse(java.util.Map.of("type","inspectCandidateEventOutcome","mode","god","worldId",world,"eventId",event,"revision",1));
                    var outcome=KanataP7NativeCandidateEvent.outcome(context,db,catalog,guard,request);
                    assertEquals("confirmed",outcome.get("status"));assertEquals(2L,outcome.get("currentRevision"));
                }
                guard.check();return true;
            }));
        }finally{java.util.Arrays.fill(pwd,'\0');}
        var after=KanataDurableTxControl.probe(context,root,null,null);assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);assertEquals(committed,KanataDurableTxControl.sha256FileHex(file));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryCandidateEventPid",String.valueOf(Process.myPid()));marker.putString("ordinaryCandidateEventCold",String.valueOf(cold));
        marker.putString("ordinaryCandidateEventDb",committed);marker.putString("ordinaryCandidateEventId",event);marker.putString("ordinaryCandidateEventEffects",String.valueOf(expectedEffects));
        marker.putString("ordinaryCandidateEventOthers",others);marker.putString("ordinaryCandidateEventVerified","true");instr.sendStatus(0,marker);
    }

    @Test public void ordinaryFreshCreateWorldAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7CreateWorldCold"));
        String master="Synthetic-P7-ordinary-stage-4681",title="原生创建专用空白世界";
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var db=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String beforeHash=KanataDurableTxControl.sha256FileHex(db),created;
        if(cold)assertEquals(args.getString("p7CreateWorldDb"),beforeHash);
        JSONObject fixture;try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String existingWorld=fixture.getString("worldId"),existingConversation=fixture.getString("conversationId");
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            if(!cold){
                var auth=adopt(ui,master);assertTrue(auth.getBoolean("ok"));
                // Renderer cannot manufacture a dataset owner or an ID.
                assertFalse(command(ui,auth.getJSONObject("value"),new JSONObject().put("type","createWorld")
                        .put("title",title).put("userId","foreign-owner")).getBoolean("ok"));
                assertEquals(beforeHash,KanataDurableTxControl.sha256FileHex(db));
                launch(ui,"revoke",new JSONObject());assertTrue(result(ui).getBoolean("ok"));
            }
            clickControl(ui,"p7-native-chat-unlock");enterDialog("wrong-fixture-password");
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            assertEquals("false",eval(ui,"Boolean("+control("p7-native-world-create")+")"));
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
            choose(ui,"p7-native-world",existingWorld);choose(ui,"p7-native-conversation",existingConversation);
            String rows=uiRowsWith(FRESH_UI_SOURCE);waitDom(ui,rows+".length===1");
            assertEquals(args.getString("p7FreshUiMessageId"),uiRowId(ui,rows+"[0]"));
            String matches="Array.from(document.querySelectorAll('[data-test=p7-native-world]')).filter(e=>e.textContent==="+JSONObject.quote(title)+")";
            if(!cold){
                assertEquals("0",eval(ui,matches+".length"));
                clickControl(ui,"p7-native-world-create");waitDom(ui,control("p7-native-title-input"));
                eval(ui,"(function(){let el="+control("p7-native-title-input")+";el.value="+JSONObject.quote(title)+";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-title-save");
                waitDom(ui,"!"+control("p7-native-title-input")+"&&"+matches+".length===1");
            }
            waitDom(ui,matches+".length===1");created=uiRowId(ui,matches+"[0]");
            assertTrue(created.matches("[0-9a-f-]{36}"));assertNotEquals(existingWorld,created);
            if(cold)assertEquals(args.getString("p7CreateWorldId"),created);
            choose(ui,"p7-native-world",created);
            waitDom(ui,matches+"[0]?.getAttribute('aria-pressed')==='true'&&!"+control("p7-native-world-create")+".disabled");
            assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-conversation]').length"));
            assertEquals("false",eval(ui,"Boolean("+control("p7-native-draft")+")"));
            choose(ui,"p7-native-world",existingWorld);choose(ui,"p7-native-conversation",existingConversation);
            waitDom(ui,rows+".length===1");assertEquals(args.getString("p7FreshUiMessageId"),uiRowId(ui,rows+"[0]"));
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            var admitted=adopt(ui,master);assertTrue(admitted.getBoolean("ok"));var lease=admitted.getJSONObject("value");
            var item=command(ui,lease,new JSONObject().put("type","inspectWorldTitle").put("worldId",created)).getJSONObject("value").getJSONObject("data");
            assertEquals(1L,item.getLong("revision"));assertEquals(title,item.getString("title"));
            var list=command(ui,lease,new JSONObject().put("type","listConversations").put("worldId",created)).getJSONObject("value").getJSONObject("data");
            assertEquals(0,list.getJSONArray("entries").length());
            launch(ui,"revoke",new JSONObject());assertTrue(result(ui).getBoolean("ok"));
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        String hash=KanataDurableTxControl.sha256FileHex(db);
        if(cold)assertEquals(beforeHash,hash);else assertNotEquals(beforeHash,hash);
        var marker=new android.os.Bundle();marker.putString("ordinaryCreateWorldPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryCreateWorldCold",String.valueOf(cold));marker.putString("ordinaryCreateWorldId",created);
        marker.putString("ordinaryCreateWorldDb",hash);marker.putString("ordinaryCreateWorldExistingMessage",args.getString("p7FreshUiMessageId"));
        instr.sendStatus(0,marker);
    }

    // The synthetic seed provides only one old private conversation. Choose
    // the actual character's card, not the first alphabetically listed card.
    private static String seededPrivateCard(JSONObject fixture)throws Exception{
        var commands=fixture.getJSONArray("commands");
        String actor=null,card=null;
        for(int i=0;i<commands.length();i++){
            var cmd=commands.getJSONObject(i);String sql=cmd.getString("sql");
            if(!sql.startsWith("INSERT INTO conversation_participants("))continue;
            var columns=java.util.Arrays.asList(sql.substring(sql.indexOf('(')+1,sql.indexOf(')')).split(","));
            var args=cmd.getJSONArray("params");
            if(!fixture.getString("worldId").equals(args.getString(columns.indexOf("world_id")))
                    ||!fixture.getString("conversationId").equals(args.getString(columns.indexOf("conversation_id")))
                    ||!"character".equals(args.getString(columns.indexOf("kind"))))continue;
            assertNull(actor);actor=args.getString(columns.indexOf("participant_id"));
        }
        assertNotNull(actor);
        for(int i=0;i<commands.length();i++){
            var cmd=commands.getJSONObject(i);String sql=cmd.getString("sql");
            if(!sql.startsWith("INSERT INTO character_instances("))continue;
            var columns=java.util.Arrays.asList(sql.substring(sql.indexOf('(')+1,sql.indexOf(')')).split(","));
            var args=cmd.getJSONArray("params");
            if(!fixture.getString("worldId").equals(args.getString(columns.indexOf("world_id")))
                    ||!actor.equals(args.getString(columns.indexOf("id"))))continue;
            assertNull(card);card=args.getString(columns.indexOf("card_id"));
        }
        assertNotNull(card);return card;
    }
    @Test public void ordinaryFreshAttachCardAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7AttachCold"));
        String master="Synthetic-P7-ordinary-stage-4681",world=args.getString("p7AttachWorldId");
        String source="新世界独立私聊的第一条消息",conversation,message,reply;
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var db=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String oldHash=KanataDurableTxControl.sha256FileHex(db);assertEquals(args.getString("p7AttachBeforeDb"),oldHash);
        JSONObject fixture;try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String previousWorld=fixture.getString("worldId"),previousConv=fixture.getString("conversationId");
        assertNotEquals(previousWorld,world);
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            String selectedCard=null,selectedTitle=null;
            if(!cold){
                var admitted=adopt(ui,master);assertTrue(admitted.getBoolean("ok"));var lease=admitted.getJSONObject("value");
                var cards=command(ui,lease,new JSONObject().put("type","listCards")).getJSONObject("value").getJSONObject("data").getJSONArray("entries");
                assertTrue(cards.length()>0);
                String oldCard=seededPrivateCard(fixture);
                for(int i=0;i<cards.length();i++){var row=cards.getJSONObject(i);if(oldCard.equals(row.getString("id"))){
                    assertNull(selectedCard);selectedCard=row.getString("id");selectedTitle=row.getString("title");
                }}
                assertNotNull(selectedCard);assertNotNull(selectedTitle);
                // A version not currently selected by that card cannot create anything.
                assertFalse(command(ui,lease,new JSONObject().put("type","attachCard").put("worldId",world)
                    .put("cardId",selectedCard).put("versionId","missing-current-version")).getBoolean("ok"));
                assertEquals(oldHash,KanataDurableTxControl.sha256FileHex(db));
                launch(ui,"revoke",new JSONObject());assertTrue(result(ui).getBoolean("ok"));
            }
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
            choose(ui,"p7-native-world",world);
            if(!cold){
                waitDom(ui,control("p7-native-card-picker")+"&&!"+control("p7-native-card-picker")+".disabled");
                assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-conversation]').length"));
                clickControl(ui,"p7-native-card-picker");choose(ui,"p7-native-card",selectedCard);
                clickControl(ui,"p7-native-card-confirm");
                String selected="document.querySelector('[data-test=p7-native-conversation][aria-pressed=true]')";
                waitDom(ui,selected+"&&"+control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
                conversation=uiRowId(ui,selected);
                assertEquals(selectedTitle,new org.json.JSONTokener(eval(ui,selected+".textContent")).nextValue());
                assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-messages] li').length"));
                eval(ui,"(function(){let el="+control("p7-native-draft")+";el.value="+JSONObject.quote(source)+";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");waitDom(ui,uiRowsWith(source)+".length===1");
                clickControl(ui,"p7-native-synthetic-reply");
            }else{
                conversation=args.getString("p7AttachConversation");choose(ui,"p7-native-conversation",conversation);
            }
            assertTrue(conversation.matches("[0-9a-f-]{36}"));assertNotEquals(previousConv,conversation);
            String userRows=uiRowsWith(source),assistantRows=uiRowsWith(KanataP7NativePrivateReply.SYNTHETIC_RESPONSE);
            waitDom(ui,userRows+".length===1&&"+assistantRows+".length===1");
            message=uiRowId(ui,userRows+"[0]");reply=uiRowId(ui,assistantRows+"[0]");
            assertTrue(message.matches("[0-9a-f-]{36}"));assertTrue(reply.matches("[0-9a-f-]{36}"));assertNotEquals(message,reply);
            if(cold){assertEquals(args.getString("p7AttachMessage"),message);assertEquals(args.getString("p7AttachReply"),reply);}
            choose(ui,"p7-native-world",previousWorld);choose(ui,"p7-native-conversation",previousConv);
            var oldRows=uiRowsWith(FRESH_UI_SOURCE);waitDom(ui,oldRows+".length===1");
            assertEquals(args.getString("p7FreshUiMessageId"),uiRowId(ui,oldRows+"[0]"));
            assertEquals("0",eval(ui,userRows+".length"));assertEquals("0",eval(ui,"Array.from(document.querySelectorAll('[data-test=p7-native-conversation]')).filter(e=>e.dataset.id==="+JSONObject.quote(conversation)+").length"));
            choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,userRows+".length===1&&"+assistantRows+".length===1");
            assertEquals(message,uiRowId(ui,userRows+"[0]"));assertEquals(reply,uiRowId(ui,assistantRows+"[0]"));
            assertEquals("0",eval(ui,oldRows+".length"));
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        String hash=KanataDurableTxControl.sha256FileHex(db);if(cold)assertEquals(oldHash,hash);else assertNotEquals(oldHash,hash);
        var marker=new android.os.Bundle();marker.putString("ordinaryAttachPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryAttachCold",String.valueOf(cold));marker.putString("ordinaryAttachWorld",world);
        marker.putString("ordinaryAttachConversation",conversation);marker.putString("ordinaryAttachMessage",message);
        marker.putString("ordinaryAttachReply",reply);marker.putString("ordinaryAttachDb",hash);marker.putString("ordinaryAttachOldMessage",args.getString("p7FreshUiMessageId"));instr.sendStatus(0,marker);
    }

    @Test public void ordinaryFreshGroupAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7GroupCold"));
        String master="Synthetic-P7-ordinary-stage-4681",world=args.getString("p7AttachWorldId");
        String title="新世界同伴群聊",source="新群聊第一条独立消息",group,message;
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var db=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String oldHash=KanataDurableTxControl.sha256FileHex(db);assertEquals(args.getString("p7GroupBeforeDb"),oldHash);
        JSONObject fixture;try(var in=assets.getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String previousWorld=fixture.getString("worldId"),previousConv=fixture.getString("conversationId");
        String privateConv=args.getString("p7AttachConversation");
        assertNotEquals(previousWorld,world);
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            String card2=null;
            if(!cold){
                var admitted=adopt(ui,master);assertTrue(admitted.getBoolean("ok"));var lease=admitted.getJSONObject("value");
                var cards=command(ui,lease,new JSONObject().put("type","listCards")).getJSONObject("value").getJSONObject("data").getJSONArray("entries");
                assertTrue(cards.length()>=2);String oldCard=seededPrivateCard(fixture);
                for(int i=0;i<cards.length();i++){String id=cards.getJSONObject(i).getString("id");if(!oldCard.equals(id)){card2=id;break;}}
                assertNotNull(card2);
                var current=command(ui,lease,new JSONObject().put("type","listActors").put("worldId",world)).getJSONObject("value").getJSONObject("data").getJSONArray("entries");
                var other=command(ui,lease,new JSONObject().put("type","listActors").put("worldId",previousWorld)).getJSONObject("value").getJSONObject("data").getJSONArray("entries");
                assertEquals(1,current.length());assertTrue(other.length()>0);
                String mixed=current.getJSONObject(0).getString("id")+","+other.getJSONObject(0).getString("id");
                assertFalse(command(ui,lease,new JSONObject().put("type","createGroup").put("worldId",world).put("title","拒绝跨世界").put("actorIds",mixed)).getBoolean("ok"));
                assertEquals(oldHash,KanataDurableTxControl.sha256FileHex(db));
                launch(ui,"revoke",new JSONObject());assertTrue(result(ui).getBoolean("ok"));
            }
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);choose(ui,"p7-native-world",world);
            if(!cold){
                clickControl(ui,"p7-native-card-picker");choose(ui,"p7-native-card",card2);
                clickControl(ui,"p7-native-card-confirm");
                waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
                clickControl(ui,"p7-native-group-picker");
                String actorButtons="document.querySelectorAll('[data-test=p7-native-group-actor]')";
                waitDom(ui,actorButtons+".length===2");
                eval(ui,actorButtons+"[0].click()");eval(ui,actorButtons+"[1].click()");
                eval(ui,"(function(){let el="+control("p7-native-group-title")+";el.value="+JSONObject.quote(title)+";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-group-confirm");
                String selected="document.querySelector('[data-test=p7-native-conversation][aria-pressed=true]')";
                waitDom(ui,selected+"&&"+control("p7-native-group-reply-note")+"&&"+control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
                group=uiRowId(ui,selected);assertEquals(title,new org.json.JSONTokener(eval(ui,selected+".textContent")).nextValue());
                assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-messages] li').length"));
                eval(ui,"(function(){let el="+control("p7-native-draft")+";el.value="+JSONObject.quote(source)+";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");
            }else{group=args.getString("p7GroupConversation");choose(ui,"p7-native-conversation",group);}
            assertTrue(group.matches("[0-9a-f-]{36}"));assertNotEquals(privateConv,group);assertNotEquals(previousConv,group);
            waitDom(ui,uiRowsWith(source)+".length===1&&"+control("p7-native-group-reply-note"));
            message=uiRowId(ui,uiRowsWith(source)+"[0]");assertTrue(message.matches("[0-9a-f-]{36}"));
            if(cold)assertEquals(args.getString("p7GroupMessage"),message);
            assertEquals("false",eval(ui,"Boolean("+control("p7-native-synthetic-reply")+")||Boolean("+control("p7-native-full-reply")+")"));
            choose(ui,"p7-native-conversation",privateConv);
            String privateRows=uiRowsWith("新世界独立私聊的第一条消息"),replyRows=uiRowsWith(KanataP7NativePrivateReply.SYNTHETIC_RESPONSE);
            waitDom(ui,privateRows+".length===1&&"+replyRows+".length===1");
            assertEquals(args.getString("p7AttachMessage"),uiRowId(ui,privateRows+"[0]"));
            assertEquals(args.getString("p7AttachReply"),uiRowId(ui,replyRows+"[0]"));
            assertEquals("0",eval(ui,uiRowsWith(source)+".length"));
            choose(ui,"p7-native-world",previousWorld);choose(ui,"p7-native-conversation",previousConv);
            String oldRows=uiRowsWith(FRESH_UI_SOURCE);waitDom(ui,oldRows+".length===1");
            assertEquals(args.getString("p7FreshUiMessageId"),uiRowId(ui,oldRows+"[0]"));
            assertEquals("0",eval(ui,uiRowsWith(source)+".length"));
            clickControl(ui,"p7-native-chat-lock");
            waitDom(ui,"!"+control("p7-native-messages"));
        }
        String beforePlan=KanataDurableTxControl.sha256FileHex(db);
        KanataSqlitePlugin.closeAdmission();
        long sqliteEpoch=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long writerEpoch=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password=master.toCharArray();
        KanataP7NativeReplyContextRehearsal.GroupProof groupProof;
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,sqliteEpoch,writerEpoch,()->true)){
            final String pinnedGroup=group,pinnedMessage=message;
            groupProof=KanataP7NativeReplyContextRehearsal.readGroupPlan(context,assets,session,world,pinnedGroup,pinnedMessage);
            assertTrue(groupProof.fingerprint().matches("[0-9a-f]{64}"));assertTrue(groupProof.queries()>0);
            assertFalse(groupProof.speakers().isEmpty());assertTrue(groupProof.speakers().size()<=2);
        }
        try {
            for(var bad:java.util.List.of(java.util.List.of(previousWorld,group,message),java.util.List.of(world,privateConv,args.getString("p7AttachMessage")),java.util.List.of(world,group,args.getString("p7AttachMessage")))){
                try(var rejected=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,sqliteEpoch,writerEpoch,()->true)){
                    assertNotNull(rejected);
                    assertThrows(Exception.class,()->KanataP7NativeReplyContextRehearsal.readGroupPlan(context,assets,rejected,bad.get(0),bad.get(1),bad.get(2)));
                }
            }
        }finally{java.util.Arrays.fill(password,'\0');}
        assertEquals(beforePlan,KanataDurableTxControl.sha256FileHex(db));
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        String hash=KanataDurableTxControl.sha256FileHex(db);if(cold)assertEquals(oldHash,hash);else assertNotEquals(oldHash,hash);
        var marker=new android.os.Bundle();marker.putString("ordinaryGroupPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryGroupCold",String.valueOf(cold));marker.putString("ordinaryGroupWorld",world);
        marker.putString("ordinaryGroupConversation",group);marker.putString("ordinaryGroupMessage",message);
        marker.putString("ordinaryGroupDb",hash);marker.putString("ordinaryGroupPlan",groupProof.fingerprint());marker.putString("ordinaryGroupPrivateMessage",args.getString("p7AttachMessage"));
        marker.putString("ordinaryGroupOldMessage",args.getString("p7FreshUiMessageId"));instr.sendStatus(0,marker);
    }

    @Test public void ordinaryGroupBatchCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String world=args.getString("p7GroupWorld"),group=args.getString("p7GroupConversation");
        boolean cold="true".equals(args.getString("p7GroupBatchCold"));
        boolean roleMode="true".equals(args.getString("p7GroupRoleMode"));
        boolean providerMode="provider".equals(args.getString("p7GroupRoleMode"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String oldHash=KanataDurableTxControl.sha256FileHex(file);
        assertEquals(args.getString("p7GroupBeforeDb"),oldHash);
        String uiSource=null;java.util.List<String> uiReplies=null;
        if(providerMode&&!cold){
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
                var adopted=adopt(ui,"Synthetic-P7-ordinary-stage-4681");assertTrue(adopted.getBoolean("ok"));
                var actors=command(ui,adopted.getJSONObject("value"),new JSONObject().put("type","listActors").put("worldId",world))
                        .getJSONObject("value").getJSONObject("data").getJSONArray("entries");
                assertEquals(2,actors.length());
                String text="@"+actors.getJSONObject(0).getString("title")+" @"+actors.getJSONObject(1).getString("title")+" 模型用量专项";
                launch(ui,"revoke",new JSONObject());assertTrue(result(ui).getBoolean("ok"));
                clickControl(ui,"p7-native-chat-unlock");enterDialog("Synthetic-P7-ordinary-stage-4681");
                choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",group);
                waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
                eval(ui,"(function(){let el="+control("p7-native-draft")+";el.value="+JSONObject.quote(text)+";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");String sourceRows=uiRowsWith(text);
                waitDom(ui,sourceRows+".length===1&&"+control("p7-native-group-full-reply")+"&&!"+control("p7-native-group-full-reply")+".disabled");
                uiSource=uiRowId(ui,sourceRows+"[0]");
                clickControl(ui,"p7-native-group-full-reply");
                String replyRows=uiRowsWith("完整上下文离线模型回复");
                waitGroupReplyFinished(ui,replyRows);
                uiReplies=java.util.List.of(uiRowId(ui,replyRows+"[0]"),uiRowId(ui,replyRows+"[1]"));
                clickControl(ui,"p7-native-chat-lock");waitDom(ui,"!"+control("p7-native-messages"));
            }
        }
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        String source;java.util.List<String> replies;
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            if(providerMode&&!cold){source=uiSource;replies=uiReplies;}
            else if(!cold){
                var actors=new JSONObject((java.util.Map)session.execute(KanataP7NativeChatCommand.parse(java.util.Map.of("type","listActors","worldId",world)))).getJSONObject("data").getJSONArray("entries");
                assertEquals(2,actors.length());
                String a=actors.getJSONObject(0).getString("title"),b=actors.getJSONObject(1).getString("title");
                assertNotEquals(a,b);
                String text="@"+a+" @"+b+" 请发言";
                var receipt=new JSONObject((java.util.Map)session.execute(KanataP7NativeChatCommand.parse(java.util.Map.of("type","sendMessage","worldId",world,"conversationId",group,"text",text))));
                source=receipt.getJSONObject("data").getString("messageId");
                var plan=KanataP7NativeReplyContextRehearsal.readGroupPlan(context,assets,session,world,group,source);
                assertEquals(java.util.List.of(actors.getJSONObject(0).getString("id"),actors.getJSONObject(1).getString("id")),plan.speakers());
                var selected=new KanataP7NativeReplyContextRehearsal.GroupFixtureWrite(world,group,source,plan);
                if(roleMode){
                    var prefix=new java.util.ArrayList<String>();
                    for(int i=0;i<2;i++){
                        var prepared=KanataP7NativeReplyContextRehearsal.prepareGroupRole(context,assets,session,
                                new KanataP7NativeReplyContextRehearsal.GroupRoleRequest(selected,java.util.List.copyOf(prefix)));
                        assertEquals(plan.speakers().get(i),prepared.speaker());
                        if(i==1)assertTrue(prepared.messages().stream().anyMatch(m->m.get("content").contains("群聊原生专项合成回复 1")));
                        var result=session.commitGroupRole(new KanataP7NativeReplyContextRehearsal.GroupRoleWrite(prepared,"群聊原生专项合成回复 "+(i+1)));
                        assertEquals(prepared.speaker(),result.speaker());prefix.add(result.messageId());
                    }
                    replies=java.util.List.copyOf(prefix);
                }else replies=session.commitGroupFixture(selected).replies();
                assertEquals(2,replies.size());
            }else{
                source=args.getString("p7GroupBatchSource");replies=java.util.List.of(args.getString("p7GroupBatchReply1"),args.getString("p7GroupBatchReply2"));
            }
            final String pinnedSource=source;final var pinnedReplies=replies;
            session.backup((db,guard)->{
                JSONObject catalog;try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                }
                var tx=KanataP7NativeTurnSqlTransaction.observe(db,catalog);
                var sourceRow=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,world,group,pinnedSource);
                assertNotNull(sourceRow);assertEquals("user",sourceRow.get("role"));
                var speakers=new java.util.HashSet<String>();long last=-1;
                for(int i=0;i<2;i++){
                    var row=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,world,group,pinnedReplies.get(i));
                    assertNotNull(row);assertEquals("assistant",row.get("role"));assertEquals(pinnedSource,row.get("reply_to_message_id"));
                    assertEquals(sourceRow.get("revision"),row.get("reply_to_revision"));assertEquals(sourceRow.get("turn_id"),row.get("turn_id"));
                    assertEquals(providerMode?"完整上下文离线模型回复":"群聊原生专项合成回复 "+(i+1),row.get("content"));assertTrue(speakers.add((String)row.get("sender_id")));
                    if(providerMode)try(var usage=db.rawQuery("SELECT status,model,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? AND instance_id=?",
                            new Object[]{world,group,sourceRow.get("turn_id"),row.get("sender_id")})){
                        assertTrue(usage.moveToFirst());assertEquals("succeeded",usage.getString(0));assertEquals("p7-offline-rehearsal",usage.getString(1));
                        assertEquals(12,usage.getLong(2));assertEquals(4,usage.getLong(3));assertFalse(usage.moveToNext());
                    }
                    long at=((Number)row.get("created_at")).longValue();assertTrue(at>last);last=at;guard.check();
                }
                return Boolean.TRUE;
            });
        }finally{java.util.Arrays.fill(password,'\0');}
        String hash=KanataDurableTxControl.sha256FileHex(file);
        if(cold)assertEquals(oldHash,hash);else assertNotEquals(oldHash,hash);
        var after=KanataDurableTxControl.probe(context,root,null,null);assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        var marker=new android.os.Bundle();marker.putString("ordinaryBatchPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryBatchSource",source);marker.putString("ordinaryBatchReply1",replies.get(0));
        marker.putString("ordinaryBatchReply2",replies.get(1));marker.putString("ordinaryBatchDb",hash);instr.sendStatus(0,marker);
    }

    private static JSONObject groupPrepare(String world,String group,String source)throws Exception{
        return new JSONObject().put("type","prepareGroupReply").put("worldId",world).put("conversationId",group).put("sourceId",source);
    }

    private static JSONObject groupCommit(String world,String group,String ticket)throws Exception{
        return new JSONObject().put("type","commitGroupReply").put("worldId",world).put("conversationId",group)
                .put("ticket",ticket).put("responseContent","群聊中断专项第一角色回复");
    }

    private static JSONObject groupAttempt(String world,String group,String ticket,String id,long started,boolean done)throws Exception{
        var attempt=new JSONObject().put("id",id).put("model","p7-offline-rehearsal").put("officialProvider",false)
                .put("startedAt",started).put("finishedAt",done?Long.valueOf(started+1):JSONObject.NULL)
                .put("transport","stream").put("status",done?"succeeded":"pending").put("errorCode","")
                .put("finishReason",done?"stop":"").put("estimatedInputTokens",12).put("estimatedOutputTokens",done?4:0)
                .put("usage",done?new JSONObject().put("promptTokens",12).put("completionTokens",4).put("cacheHitTokens",JSONObject.NULL):JSONObject.NULL);
        return new JSONObject().put("type","recordGroupReplyAttempt").put("worldId",world).put("conversationId",group)
                .put("ticket",ticket).put("attemptJson",attempt.toString());
    }

    @Test public void ordinaryPartialGroupColdRefusesReplay()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String world=args.getString("p7GroupWorld"),group=args.getString("p7GroupConversation");
        boolean cold="true".equals(args.getString("p7PartialGroupCold"));
        String passwordText="Synthetic-P7-ordinary-stage-4681";
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String oldHash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7GroupBeforeDb"),oldHash);
        // Only expired synthetic tickets in an app-private disposable fixture.
        // Never print them or save a native authentication lease.
        var replayFile=new java.io.File(context.getCacheDir(),"p7-partial-group-fixture.json");
        JSONObject proof;
        if(!cold){
            assertFalse(replayFile.exists());
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                ready(ui);var adopted=adopt(ui,passwordText);assertTrue(adopted.getBoolean("ok"));
                var lease=adopted.getJSONObject("value");
                var actors=command(ui,lease,new JSONObject().put("type","listActors").put("worldId",world))
                        .getJSONObject("value").getJSONObject("data").getJSONArray("entries");
                assertEquals(2,actors.length());
                String a=actors.getJSONObject(0).getString("id"),b=actors.getJSONObject(1).getString("id");
                assertNotEquals(a,b);
                String text="@"+actors.getJSONObject(0).getString("title")+" @"+actors.getJSONObject(1).getString("title")+" 群聊中断专项";
                String source=command(ui,lease,send(world,group,text)).getJSONObject("value").getJSONObject("data").getString("messageId");
                var prepared=command(ui,lease,groupPrepare(world,group,source)).getJSONObject("value").getJSONObject("data");
                assertEquals(0,prepared.getInt("index"));assertEquals(2,prepared.getInt("count"));assertEquals(a,prepared.getString("speakerId"));
                String ticket=prepared.getString("ticket"),attempt="attempt-"+java.util.UUID.randomUUID();
                long started=System.currentTimeMillis();
                assertTrue(command(ui,lease,groupAttempt(world,group,ticket,attempt,started,false)).getBoolean("ok"));
                var dispatch=command(ui,lease,new JSONObject().put("type","verifyGroupReplyDispatch").put("worldId",world).put("conversationId",group)
                        .put("ticket",ticket).put("attemptId",attempt)).getJSONObject("value").getJSONObject("data");
                assertEquals("ready",dispatch.getString("status"));assertEquals(attempt,dispatch.getString("attemptId"));
                assertTrue(command(ui,lease,groupAttempt(world,group,ticket,attempt,started,true)).getBoolean("ok"));
                var committed=command(ui,lease,groupCommit(world,group,ticket)).getJSONObject("value").getJSONObject("data");
                assertEquals(a,committed.getString("speakerId"));assertEquals(source,committed.getString("sourceId"));
                assertEquals(1,committed.getInt("remaining"));String reply=committed.getString("messageId");
                var next=command(ui,lease,groupPrepare(world,group,source)).getJSONObject("value").getJSONObject("data");
                assertEquals(1,next.getInt("index"));assertEquals(2,next.getInt("count"));assertEquals(b,next.getString("speakerId"));
                String nextTicket=next.getString("ticket"),nextAttempt="attempt-"+java.util.UUID.randomUUID();
                assertTrue(command(ui,lease,groupAttempt(world,group,nextTicket,nextAttempt,System.currentTimeMillis(),false)).getBoolean("ok"));
                proof=new JSONObject().put("head",before.headRecord.recordDigest).put("world",world).put("group",group)
                        .put("source",source).put("reply",reply).put("actor1",a).put("actor2",b)
                        .put("firstTicket",ticket).put("secondTicket",nextTicket).put("attempt1",attempt).put("attempt2",nextAttempt);
                // End before the second provider callback or message commit.
                // The runner force-stops both disposable packages after this case.
                try(var out=new java.io.FileOutputStream(replayFile)){out.write(proof.toString().getBytes(StandardCharsets.UTF_8));out.getFD().sync();}
            }
        }else{
            assertTrue(replayFile.isFile());
            proof=new JSONObject(new String(java.nio.file.Files.readAllBytes(replayFile.toPath()),StandardCharsets.UTF_8));
            assertEquals(before.headRecord.recordDigest,proof.getString("head"));
            assertEquals(world,proof.getString("world"));assertEquals(group,proof.getString("group"));
            // Re-authenticate separately for each intentional refusal. An earlier
            // invalid command may close the host; that must not fake later refusal.
            for(String test:java.util.List.of("firstTicket","secondTicket","source")){
                try(var ui=ActivityScenario.launch(MainActivity.class)){
                    ready(ui);var adopted=adopt(ui,passwordText);assertTrue(adopted.getBoolean("ok"));var lease=adopted.getJSONObject("value");
                    assertTrue(command(ui,lease,read(world,group)).getBoolean("ok"));
                    var request="source".equals(test)?groupPrepare(world,group,proof.getString("source")):
                            groupCommit(world,group,proof.getString(test));
                    assertFalse("An interrupted group must not be selected or committed again",command(ui,lease,request).getBoolean("ok"));
                    assertEquals(oldHash,KanataDurableTxControl.sha256FileHex(file));
                }
            }
        }
        var p=proof;
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password=passwordText.toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            session.backup((db,guard)->{
                JSONObject catalog;try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
                var tx=KanataP7NativeTurnSqlTransaction.observe(db,catalog);
                var origin=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,world,group,p.getString("source"));
                assertNotNull(origin);assertEquals("user",origin.get("role"));
                var reply=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,world,group,p.getString("reply"));
                assertNotNull(reply);assertEquals(p.getString("source"),reply.get("reply_to_message_id"));
                assertEquals(p.getString("actor1"),reply.get("sender_id"));assertEquals(origin.get("turn_id"),reply.get("turn_id"));
                assertEquals(origin.get("revision"),reply.get("reply_to_revision"));assertEquals("群聊中断专项第一角色回复",reply.get("content"));
                try(var rows=db.rawQuery("SELECT id FROM messages WHERE world_id=? AND conversation_id=? AND reply_to_message_id=?",
                        new Object[]{world,group,p.getString("source")})){
                    assertTrue(rows.moveToFirst());assertEquals(p.getString("reply"),rows.getString(0));assertFalse(rows.moveToNext());
                }
                for(int i=1;i<=2;i++){
                    try(var usage=db.rawQuery("SELECT id,status,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? AND instance_id=?",
                            new Object[]{world,group,origin.get("turn_id"),p.getString("actor"+i)})){
                        assertTrue(usage.moveToFirst());assertEquals(p.getString("attempt"+i),usage.getString(0));
                        assertEquals(i==1?"succeeded":"pending",usage.getString(1));
                        if(i==1){assertEquals(12,usage.getLong(2));assertEquals(4,usage.getLong(3));}
                        else {assertTrue(usage.isNull(2));assertTrue(usage.isNull(3));}
                        assertFalse(usage.moveToNext());
                    }
                }guard.check();return true;
            });
        }finally{java.util.Arrays.fill(password,'\0');}
        String hash=KanataDurableTxControl.sha256FileHex(file);
        if(cold){assertEquals(oldHash,hash);assertTrue(replayFile.delete());}
        else assertNotEquals(oldHash,hash);
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var result=new android.os.Bundle();result.putString("ordinaryPartialGroupPid",String.valueOf(Process.myPid()));
        result.putString("ordinaryPartialGroupDb",hash);result.putString("ordinaryPartialGroupCold",String.valueOf(cold));
        result.putString("ordinaryPartialGroupOneReplyAndUsage","true");instr.sendStatus(0,result);
    }


    @Test public void ordinaryNativeCardImportCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7CardCold"));
        boolean large="true".equals(args.getString("p7CardLarge"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7CardBeforeDb"),hash);
        var source=new JSONObject().put("spec","chara_card_v3").put("spec_version","3.0")
                .put("data",new JSONObject().put("name","合成角色卡专项").put("description","合成描述")
                        .put("personality","沉稳").put("mes_example","").put("first_mes","测试问候")
                        .put("extensions",new JSONObject().put("vendor.unknown",new JSONObject().put("keep","扩展"))));
        if(large)source.getJSONObject("data").getJSONObject("extensions").getJSONObject("vendor.unknown")
                .put("blob","x".repeat(1400000));
        byte[] bytes=source.toString().getBytes(StandardCharsets.UTF_8);
        if(large)assertTrue(bytes.length>1400000&&bytes.length<2*1024*1024);
        var request=new KanataP7NativeCardImportRehearsal.Request(bytes,"synthetic-card.json","application/json");
        String encoded=android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP);
        String digest=KanataDurableTxControl.sha256Hex(encoded.getBytes(StandardCharsets.US_ASCII));
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        String card=args.getString("p7CardId","none"),version=args.getString("p7CardVersion","none");
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            if(!cold){
                var first=session.importCardRehearsal(request);
                assertEquals(1L,first.revision());assertEquals(digest,first.sourceDigest());
                assertEquals(first.versionId(),first.originalVersionId());assertFalse(first.archived());
                var again=session.importCardRehearsal(request);
                assertEquals(first,again);card=first.cardId();version=first.versionId();
            }
            final String cardId=card,versionId=version;
            session.backup((db,guard)->{
                int rawLength;
                try(var rows=db.rawQuery("SELECT c.current_version_id,v.id,v.revision,length(json_extract(v.imported_json,'$.sourceBase64')),length(v.raw_data_json) FROM character_cards c JOIN card_versions v ON v.card_id=c.id WHERE c.id=?",new Object[]{cardId})){
                    assertTrue(rows.moveToFirst());assertEquals(versionId,rows.getString(0));assertEquals(versionId,rows.getString(1));
                    assertEquals(1L,rows.getLong(2));assertEquals(encoded.length(),rows.getInt(3));rawLength=rows.getInt(4);
                    assertFalse(rows.moveToNext());
                }
                assertTrue(rawLength>0&&rawLength<=2*1024*1024);
                for(int at=0;at<encoded.length();at+=65536){
                    int count=Math.min(65536,encoded.length()-at);
                    try(var rows=db.rawQuery("SELECT substr(json_extract(imported_json,'$.sourceBase64'),?,?) FROM card_versions WHERE card_id=? AND id=?",new Object[]{at+1,count,cardId,versionId})){
                        assertTrue(rows.moveToFirst());assertEquals(encoded.substring(at,at+count),rows.getString(0));assertFalse(rows.moveToNext());
                    }
                }
                var rawText=new StringBuilder();
                for(int at=0;at<rawLength;at+=65536){
                    try(var rows=db.rawQuery("SELECT substr(raw_data_json,?,?) FROM card_versions WHERE card_id=? AND id=?",new Object[]{at+1,Math.min(65536,rawLength-at),cardId,versionId})){
                        assertTrue(rows.moveToFirst());rawText.append(rows.getString(0));assertFalse(rows.moveToNext());
                    }
                }
                var extension=new JSONObject(rawText.toString()).getJSONObject("data").getJSONObject("extensions").getJSONObject("vendor.unknown");
                assertEquals("扩展",extension.getString("keep"));
                if(large){String blob=extension.getString("blob");assertEquals(1400000,blob.length());assertTrue(blob.chars().allMatch(ch->ch=='x'));}
                try(var count=db.rawQuery("SELECT count(*) FROM card_versions WHERE json_extract(imported_json,'$.sourceBase64')=?",new Object[]{encoded})){
                    assertTrue(count.moveToFirst());assertEquals(1L,count.getLong(0));assertFalse(count.moveToNext());
                }
                try(var rows=db.rawQuery("SELECT id FROM character_cards WHERE current_version_id=?",new Object[]{versionId})){
                    assertTrue(rows.moveToFirst());assertEquals(cardId,rows.getString(0));assertFalse(rows.moveToNext());
                }
                guard.check();return true;
            });
            if(!cold){
                String prior=KanataDurableTxControl.sha256FileHex(file);
                try{
                    session.importCardRehearsal(new KanataP7NativeCardImportRehearsal.Request(
                            "{".getBytes(StandardCharsets.UTF_8),"invalid.json","application/json"));
                    fail("Malformed card must not be committed");
                }catch(IllegalStateException expected){assertEquals("P7_CARD_IMPORT_NATIVE_REFUSED",expected.getMessage());}
                assertEquals(prior,KanataDurableTxControl.sha256FileHex(file));
            }
        }finally{java.util.Arrays.fill(password,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if(cold)assertEquals(hash,after);else assertNotEquals(hash,after);
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var result=new android.os.Bundle();result.putString("ordinaryCardPid",String.valueOf(Process.myPid()));
        result.putString("ordinaryCardDb",after);result.putString("ordinaryCardId",card);result.putString("ordinaryCardVersion",version);
        result.putString("ordinaryCardCold",String.valueOf(cold));result.putString("ordinaryCardLarge",String.valueOf(large));result.putString("ordinaryCardExactSource","true");instr.sendStatus(0,result);
    }


    /** Actual mounted Vue + ordinary native Auth/worker. A cancelled task and
     * a pending 30-second task survive force-stop. After a fresh independent
     * authenticated process, only the due pending task may call the injected
     * offline transport and its reply+terminal task persist atomically. */
    @Test public void ordinaryNativeDeferredUiAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String phase=args.getString("p7DeferredUiPhase");
        assertTrue(java.util.Set.of("seed","resume","read").contains(phase));
        String world=args.getString("p7DeferredUiWorld"),conversation=args.getString("p7DeferredUiConversation");
        assertTrue(world.matches("[0-9a-f-]{36}")&&conversation.matches("[0-9a-f-]{36}"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String before=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7DeferredUiBeforeDb"),before);
        String master="Synthetic-P7-ordinary-stage-4681";
        String cancelText="界面取消等待任务",sourceText="界面冷启动继续等待任务",immediateText="界面立即回复原始等待消息",replyText=FULL_UI_RESPONSE;
        String cancelled,argsSource,reply,immediateSource,immediateReply;
        String cancelRows=uiRowsWith(cancelText),sourceRows=uiRowsWith(sourceText),immediateRows=uiRowsWith(immediateText),replyRows=uiRowsWith(replyText);
        String statusEl=control("p7-native-deferred-state");
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            ready(ui);clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
            choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",conversation);
            if("seed".equals(phase)){
                choose(ui,"p7-native-deferred-delay","30000");
                assertEquals("true",eval(ui,"document.querySelector('[data-test=p7-native-deferred-delay][data-id=\"30000\"]').getAttribute('aria-pressed')==='true'"));
                // Explicit user override before due must use the existing
                // original source, cancel its task and perform exactly one
                // actual offline provider reply. No new source is inserted.
                eval(ui,"(function(){let e="+control("p7-native-draft")+";e.value="+JSONObject.quote(immediateText)+";e.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-deferred-save");
                waitDom(ui,immediateRows+".length===1&&"+statusEl+"?.dataset.state==='pending'");
                immediateSource=uiRowId(ui,immediateRows+"[0]");
                clickControl(ui,"p7-native-deferred-now");
                long immediateDeadline=android.os.SystemClock.elapsedRealtime()+150000L;
                while(android.os.SystemClock.elapsedRealtime()<immediateDeadline){
                    if("true".equals(eval(ui,"Boolean("+replyRows+".length===1&&"+statusEl+"?.dataset.state==='cancelled'&&"+control("p7-native-chat-rehearsal")+".getAttribute('aria-busy')==='false')")))break;
                    if("true".equals(eval(ui,"Boolean("+control("p7-native-chat-unlock")+")")))throw new AssertionError("P7_DEFERRED_IMMEDIATE_UI_REVOKED");
                    Thread.sleep(150);
                }
                assertEquals("1",eval(ui,replyRows+".length"));assertEquals("1",eval(ui,immediateRows+".length"));
                assertEquals("true",eval(ui,statusEl+"?.dataset.state==='cancelled'"));
                immediateReply=uiRowId(ui,replyRows+"[0]");
                assertTrue(immediateReply.matches("message-batch-[0-9a-f-]{36}-0"));
                eval(ui,"(function(){let e="+control("p7-native-draft")+";e.value="+JSONObject.quote(cancelText)+";e.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-deferred-save");
                waitDom(ui,cancelRows+".length===1&&"+statusEl+"?.dataset.state==='pending'");
                cancelled=uiRowId(ui,cancelRows+"[0]");clickControl(ui,"p7-native-deferred-cancel");
                waitDom(ui,statusEl+"?.dataset.state==='cancelled'");
                assertEquals("1",eval(ui,replyRows+".length"));
                eval(ui,"(function(){let e="+control("p7-native-draft")+";e.value="+JSONObject.quote(sourceText)+";e.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-deferred-save");
                waitDom(ui,sourceRows+".length===1&&"+statusEl+"?.dataset.state==='pending'");
                argsSource=uiRowId(ui,sourceRows+"[0]");reply="none";
                assertEquals("1",eval(ui,replyRows+".length"));
                assertEquals("true",eval(ui,control("p7-native-full-reply")+".disabled"));
                // Explicitly revoke before closing the Activity; the shell
                // independently force-stops before starting resume phase.
                clickControl(ui,"p7-native-chat-lock");
            }else{
                cancelled=args.getString("p7DeferredUiCancelled");argsSource=args.getString("p7DeferredUiSource");
                immediateSource=args.getString("p7DeferredUiImmediateSource");immediateReply=args.getString("p7DeferredUiImmediateReply");
                waitDom(ui,sourceRows+".length===1&&"+cancelRows+".length===1&&"+immediateRows+".length===1");
                assertEquals(immediateSource,uiRowId(ui,immediateRows+"[0]"));
                assertEquals(cancelled,uiRowId(ui,cancelRows+"[0]"));assertEquals(argsSource,uiRowId(ui,sourceRows+"[0]"));
                // No click to generate reply; await the real foreground
                // timer/native due claim and exact UI terminal state.
                long deadline=android.os.SystemClock.elapsedRealtime()+150000L;
                while(android.os.SystemClock.elapsedRealtime()<deadline){
                    if("true".equals(eval(ui,"Boolean("+replyRows+".length===2&&"+statusEl+"?.dataset.state==='succeeded'&&"+control("p7-native-chat-rehearsal")+".getAttribute('aria-busy')==='false')")))break;
                    if("true".equals(eval(ui,"Boolean("+control("p7-native-chat-unlock")+")")))throw new AssertionError("P7_DEFERRED_UI_REVOKED");
                    Thread.sleep(150);
                }
                assertEquals("2",eval(ui,replyRows+".length"));assertEquals("true",eval(ui,statusEl+"?.dataset.state==='succeeded'"));
                assertEquals(immediateReply,uiRowId(ui,replyRows+"[0]"));reply=uiRowId(ui,replyRows+"[1]");
                if("read".equals(phase))assertEquals(args.getString("p7DeferredUiReply"),reply);
                assertTrue(reply.matches("message-batch-[0-9a-f-]{36}-0"));
            }
        }
        assertTrue(cancelled.matches("[0-9a-f-]{36}")&&argsSource.matches("[0-9a-f-]{36}"));
        assertNotEquals(cancelled,argsSource);assertTrue(immediateSource.matches("[0-9a-f-]{36}")&&immediateReply.matches("message-batch-[0-9a-f-]{36}-0"));
        assertNotEquals(immediateSource,cancelled);assertNotEquals(immediateSource,argsSource);assertNotEquals(immediateReply,reply);
        final String cancelId=cancelled,sourceId=argsSource,replyId=reply,nowSourceId=immediateSource,nowReplyId=immediateReply;
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] pwd=master.toCharArray();
        String digest;
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
            assertNotNull(session);
            digest=(String)session.backup((db,guard)->{
                var proof=new org.json.JSONArray();
                for(int i=0;i<3;i++){
                    String id=i==0?cancelId:i==1?sourceId:nowSourceId,text=i==0?cancelText:i==1?sourceText:immediateText,turn;
                    boolean answered=i==2||i==1&&!"seed".equals(phase);
                    String expectedReply=i==2?nowReplyId:replyId;
                    try(var row=db.rawQuery("SELECT turn_id,revision FROM messages WHERE world_id=? AND conversation_id=? AND id=? AND role='user' AND content=?",new Object[]{world,conversation,id,text})){
                        assertTrue(row.moveToFirst());turn=row.getString(0);assertEquals(1L,row.getLong(1));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT id,state,attempt,lease_until,not_before,deferred_expires_at,deferred_revision FROM background_tasks WHERE world_id=? AND conversation_id=? AND kind='reply' AND deferred_message_id=?",new Object[]{world,conversation,id})){
                        assertTrue(row.moveToFirst());assertEquals(i!=1?"cancelled":answered?"succeeded":"pending",row.getString(1));
                        assertEquals(answered?1L:0L,row.getLong(2));assertEquals(0L,row.getLong(3));assertTrue(row.getLong(5)>row.getLong(4));assertEquals(1L,row.getLong(6));
                        var part=new org.json.JSONArray();for(int c=0;c<row.getColumnCount();c++)part.put(row.getString(c));proof.put(part);assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT id,content,turn_id,reply_to_revision FROM messages WHERE world_id=? AND conversation_id=? AND role='assistant' AND reply_to_message_id=?",new Object[]{world,conversation,id})){
                        if(answered){assertTrue(row.moveToFirst());assertEquals(expectedReply,row.getString(0));assertEquals(replyText,row.getString(1));assertEquals(turn,row.getString(2));assertEquals(1L,row.getLong(3));proof.put(expectedReply);assertFalse(row.moveToNext());}
                        else assertFalse(row.moveToFirst());
                    }
                    try(var row=db.rawQuery("SELECT id,status,model,prompt_tokens,completion_tokens,official_provider FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",new Object[]{world,conversation,turn})){
                        if(answered){assertTrue(row.moveToFirst());assertEquals("succeeded",row.getString(1));assertEquals("p7-offline-rehearsal",row.getString(2));
                            assertEquals(12L,row.getLong(3));assertEquals(4L,row.getLong(4));assertEquals(0L,row.getLong(5));proof.put(row.getString(0));assertFalse(row.moveToNext());}
                        else assertFalse(row.moveToFirst());
                    }
                    guard.check();
                }
                return KanataDurableTxControl.sha256Hex(proof.toString().getBytes(StandardCharsets.UTF_8));
            });
        }finally{java.util.Arrays.fill(pwd,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if("read".equals(phase)){assertEquals(before,after);assertEquals(args.getString("p7DeferredUiDigest"),digest);}
        else assertNotEquals(before,after);
        assertEquals(head.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryDeferredUiPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryDeferredUiPhase",phase);marker.putString("ordinaryDeferredUiDb",after);marker.putString("ordinaryDeferredUiCancelled",cancelled);
        marker.putString("ordinaryDeferredUiSource",argsSource);marker.putString("ordinaryDeferredUiReply",reply);marker.putString("ordinaryDeferredUiDigest",digest);
        marker.putString("ordinaryDeferredUiImmediateSource",immediateSource);marker.putString("ordinaryDeferredUiImmediateReply",immediateReply);
        marker.putString("ordinaryDeferredUiExact","true");instr.sendStatus(0,marker);
    }

    private static JSONObject ordinaryDeferredNativeData(KanataDurableTxControl.OrdinaryActiveConversationSession session,
                                                       java.util.Map<String,?> command)throws Exception{
        Object value=session.execute(KanataP7NativeChatCommand.parse(command));assertTrue(value instanceof java.util.Map<?,?>);
        var response=new JSONObject((java.util.Map<?,?>)value);assertEquals("OK",response.getString("state"));return response.getJSONObject("data");
    }
    private static void waitGroupDeferredTask(ActivityScenario<MainActivity> ui,String replyRows,int count,String state)throws Exception{
        String statusEl=control("p7-native-deferred-state");
        long deadline=android.os.SystemClock.elapsedRealtime()+150000L;
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            if("true".equals(eval(ui,"Boolean("+replyRows+".length==="+count+"&&"+statusEl+"?.dataset.state==="+JSONObject.quote(state)
                    +"&&"+control("p7-native-chat-rehearsal")+".getAttribute('aria-busy')==='false')")))return;
            if("true".equals(eval(ui,"Boolean("+control("p7-native-chat-unlock")+")")))throw new AssertionError("P7_GROUP_DEFERRED_UI_REVOKED");
            Thread.sleep(150);
        }
        throw new AssertionError("P7_GROUP_DEFERRED_UI_WAIT_EXPIRED");
    }

    /** Real signed ordinary Vue/native Auth in three independent PIDs:
     * initial user source+waiting task, cold automatic two-role completion,
     * explicit immediate two-role override, and cold no-replay/readback. */
    @Test public void ordinaryNativeGroupDeferredUiAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String phase=args.getString("p7GroupDeferredPhase");
        assertTrue(java.util.Set.of("seed","resume","read").contains(phase));
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String before=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7GroupDeferredBeforeDb"),before);
        String master="Synthetic-P7-ordinary-stage-4681",dueSuffix=" 群聊延迟原消息",nowSuffix=" 群聊立即原消息";
        String[] refs=args.getString("p7GroupDeferredRefs","none").split(",",-1);
        String dueText;
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password=master.toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            if("seed".equals(phase)){
                String world=ordinaryDeferredNativeData(session,java.util.Map.of("type","createWorld","title","群聊延迟隔离世界")).getString("worldId");
                var cards=ordinaryDeferredNativeData(session,java.util.Map.of("type","listCards")).getJSONArray("entries");
                JSONObject first=null,second=null;
                for(int n=0;n<cards.length();n++){
                    var item=cards.getJSONObject(n);String title=item.getString("title");
                    if(title.isBlank()||title.contains("@"))continue;
                    if(first==null)first=item;
                    else if(!first.getString("title").equals(title)){second=item;break;}
                }
                assertNotNull(first);assertNotNull(second);
                var one=ordinaryDeferredNativeData(session,java.util.Map.of("type","attachCard","worldId",world,"cardId",first.getString("id"),"versionId",first.getString("versionId")));
                var two=ordinaryDeferredNativeData(session,java.util.Map.of("type","attachCard","worldId",world,"cardId",second.getString("id"),"versionId",second.getString("versionId")));
                String group=ordinaryDeferredNativeData(session,java.util.Map.of("type","createGroup","worldId",world,"title","延迟群聊","actorIds",one.getString("instanceId")+","+two.getString("instanceId"))).getString("conversationId");
                session.executeScopedWriteRehearsal(assets,new KanataP7NativeGroupLimits.Write(KanataP7NativeChatCommand.parse(java.util.Map.of(
                        "type","setGroupLimits","worldId",world,"conversationId",group,"expectedRevision",1,"maxSpeakers",2,"maxMessages",2)),()->true));
                dueText="@"+one.getString("title")+" @"+two.getString("title")+dueSuffix;
                refs=new String[]{world,group,"none","none","none","none","none","none"};
            }else{
                assertEquals(8,refs.length);final String[] fixed=refs;
                dueText=(String)session.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT content FROM messages WHERE world_id=? AND conversation_id=? AND id=? AND role='user' AND revision=1",
                            new Object[]{fixed[0],fixed[1],fixed[2]})){
                        assertTrue(row.moveToFirst());String text=row.getString(0);assertFalse(row.moveToNext());guard.check();return text;
                    }
                });
                assertTrue(dueText.endsWith(dueSuffix));
            }
        }finally{java.util.Arrays.fill(password,'\0');}
        String nowText=dueText.substring(0,dueText.length()-dueSuffix.length())+nowSuffix;
        String world=refs[0],group=refs[1],dueRows=uiRowsWith(dueText),nowRows=uiRowsWith(nowText),replyRows=uiRowsWith(FULL_UI_RESPONSE),statusEl=control("p7-native-deferred-state");
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            ready(ui);clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
            choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",group);
            if("seed".equals(phase)){
                choose(ui,"p7-native-deferred-delay","30000");
                eval(ui,"(function(){let e="+control("p7-native-draft")+";e.value="+JSONObject.quote(dueText)+";e.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-deferred-save");
                waitDom(ui,dueRows+".length===1&&"+statusEl+"?.dataset.state==='pending'");
                refs[2]=uiRowId(ui,dueRows+"[0]");
                assertEquals("0",eval(ui,replyRows+".length"));
                assertEquals("true",eval(ui,control("p7-native-group-full-reply")+".disabled"));
                clickControl(ui,"p7-native-chat-lock");
            }else if("resume".equals(phase)){
                waitDom(ui,dueRows+".length===1");assertEquals(refs[2],uiRowId(ui,dueRows+"[0]"));
                // Real foreground timer only; no manual triggering of the pending group.
                waitGroupDeferredTask(ui,replyRows,2,"succeeded");
                refs[3]=uiRowId(ui,replyRows+"[0]");refs[4]=uiRowId(ui,replyRows+"[1]");
                choose(ui,"p7-native-deferred-delay","30000");
                eval(ui,"(function(){let e="+control("p7-native-draft")+";e.value="+JSONObject.quote(nowText)+";e.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-deferred-save");
                waitDom(ui,nowRows+".length===1&&"+statusEl+"?.dataset.state==='pending'");
                refs[5]=uiRowId(ui,nowRows+"[0]");
                clickControl(ui,"p7-native-deferred-now");
                waitGroupDeferredTask(ui,replyRows,4,"cancelled");
                refs[6]=uiRowId(ui,replyRows+"[2]");refs[7]=uiRowId(ui,replyRows+"[3]");
                assertEquals("1",eval(ui,dueRows+".length"));assertEquals("1",eval(ui,nowRows+".length"));
            }else{
                waitDom(ui,dueRows+".length===1&&"+nowRows+".length===1&&"+statusEl+"?.dataset.state==='cancelled'");
                assertEquals(refs[2],uiRowId(ui,dueRows+"[0]"));assertEquals(refs[5],uiRowId(ui,nowRows+"[0]"));
                waitGroupDeferredTask(ui,replyRows,4,"cancelled");
                for(int n=0;n<4;n++)assertEquals(refs[n<2?n+3:n+4],uiRowId(ui,replyRows+"["+n+"]"));
            }
        }
        boolean seed="seed".equals(phase);
        assertTrue(refs[2].matches("[0-9a-f-]{36}"));if(!seed){assertTrue(refs[5].matches("[0-9a-f-]{36}"));assertNotEquals(refs[2],refs[5]);
            var unique=new java.util.HashSet<String>();
            for(int n:new int[]{3,4,6,7}){assertTrue(refs[n].matches("message-batch-[0-9a-f-]{36}-0"));assertTrue(unique.add(refs[n]));}
        }
        final String[] fixed=refs;
        KanataSqlitePlugin.closeAdmission();long se2=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we2=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] verifyPassword=master.toCharArray();String digest;
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,verifyPassword,se2,we2,()->true)){
            assertNotNull(session);
            digest=(String)session.backup((db,guard)->{
                var proof=new org.json.JSONArray();
                for(int n=0;n<(seed?1:2);n++){
                    String source=fixed[n==0?2:5],text=n==0?dueText:nowText,turn;
                    try(var row=db.rawQuery("SELECT turn_id,revision FROM messages WHERE world_id=? AND conversation_id=? AND id=? AND role='user' AND content=?",new Object[]{world,group,source,text})){
                        assertTrue(row.moveToFirst());turn=row.getString(0);assertEquals(1L,row.getLong(1));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT id,state,attempt,lease_until,deferred_revision FROM background_tasks WHERE world_id=? AND conversation_id=? AND deferred_message_id=?",new Object[]{world,group,source})){
                        assertTrue(row.moveToFirst());assertEquals(seed?"pending":n==0?"succeeded":"cancelled",row.getString(1));
                        assertEquals(seed?0L:1L,row.getLong(2));assertEquals(0L,row.getLong(3));assertEquals(1L,row.getLong(4));
                        var v=new org.json.JSONArray();for(int col=0;col<row.getColumnCount();col++)v.put(row.getString(col));proof.put(v);assertFalse(row.moveToNext());
                    }
                    java.util.Set<String> actors=new java.util.HashSet<>(),usageActors=new java.util.HashSet<>();
                    try(var row=db.rawQuery("SELECT id,sender_id,role,content,turn_id,reply_to_revision FROM messages WHERE world_id=? AND conversation_id=? AND role='assistant' AND reply_to_message_id=? ORDER BY created_at,id",new Object[]{world,group,source})){
                        if(seed)assertFalse(row.moveToFirst());
                        else{
                            for(int m=0;m<2;m++){
                                assertTrue(m==0?row.moveToFirst():row.moveToNext());assertEquals(fixed[(n==0?3:6)+m],row.getString(0));
                                assertTrue(actors.add(row.getString(1)));assertEquals("assistant",row.getString(2));assertEquals(FULL_UI_RESPONSE,row.getString(3));
                                assertEquals(turn,row.getString(4));assertEquals(1L,row.getLong(5));proof.put(row.getString(0));
                            }
                            assertFalse(row.moveToNext());
                        }
                    }
                    try(var row=db.rawQuery("SELECT id,instance_id,status,model,prompt_tokens,completion_tokens,official_provider FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? ORDER BY instance_id",new Object[]{world,group,turn})){
                        if(seed)assertFalse(row.moveToFirst());
                        else{
                            for(int m=0;m<2;m++){
                                assertTrue(m==0?row.moveToFirst():row.moveToNext());assertTrue(usageActors.add(row.getString(1)));assertEquals("succeeded",row.getString(2));assertEquals("p7-offline-rehearsal",row.getString(3));
                                assertEquals(12L,row.getLong(4));assertEquals(4L,row.getLong(5));assertEquals(0L,row.getLong(6));proof.put(row.getString(0));
                            }
                            assertFalse(row.moveToNext());assertEquals(actors,usageActors);
                        }
                    }
                    guard.check();
                }
                try(var count=db.rawQuery("SELECT count(*) FROM messages WHERE world_id=? AND conversation_id=?",new Object[]{world,group})){
                    assertTrue(count.moveToFirst());assertEquals(seed?1L:6L,count.getLong(0));assertFalse(count.moveToNext());
                }
                return KanataDurableTxControl.sha256Hex(proof.toString().getBytes(StandardCharsets.UTF_8));
            });
        }finally{java.util.Arrays.fill(verifyPassword,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if("read".equals(phase)){assertEquals(before,after);assertEquals(args.getString("p7GroupDeferredDigest"),digest);}else assertNotEquals(before,after);
        assertEquals(head.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryGroupDeferredPid",String.valueOf(Process.myPid()));marker.putString("ordinaryGroupDeferredPhase",phase);
        marker.putString("ordinaryGroupDeferredDb",after);marker.putString("ordinaryGroupDeferredRefs",String.join(",",refs));marker.putString("ordinaryGroupDeferredDigest",digest);
        marker.putString("ordinaryGroupDeferredExact","true");instr.sendStatus(0,marker);
    }

    @Test public void ordinaryNativeMessageRevisionCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String world=args.getString("p7RevisionWorld"),group=args.getString("p7RevisionConversation");
        String source=args.getString("p7RevisionSource"),unrelated=args.getString("p7FreshUiMessageId");
        var replies=java.util.List.of(args.getString("p7RevisionReply1"),args.getString("p7RevisionReply2"));
        boolean cold="true".equals(args.getString("p7RevisionCold")),deleted="true".equals(args.getString("p7RevisionDelete"));
        long revision=deleted?3:2;
        String changed="原生历史修订专项正文",redacted="（已删除的原始记录）";
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7RevisionBeforeDb"),hash);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try{
            if(!cold){
                // Wrong scope and stale CAS must independently reach the actual
                // native request fence, not be accidentally denied by a closed session.
                for(boolean wrongScope:new boolean[]{true,false}){
                    try(var refused=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                        assertNotNull(refused);
                        var request=new KanataP7NativeMessageRevisionRehearsal.Request(wrongScope?"wrong-world":world,
                                group,source,wrongScope?revision-1:revision,changed,false);
                        try{refused.reviseMessageRehearsal(request);fail("Stale or cross-world edit committed");}
                        catch(IllegalStateException expected){assertEquals("P7_MESSAGE_REVISION_NATIVE_REFUSED",expected.getMessage());}
                    }
                    assertEquals(hash,KanataDurableTxControl.sha256FileHex(file));
                }
            }
            // Exercise actual signed ordinary WebView controls, while the
            // preceding stale and cross-world mutations were independently denied.
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
                clickControl(ui,"p7-native-chat-unlock");enterDialog(new String(password));
                choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",group);
                String row="Array.from(document.querySelectorAll('[data-test=p7-native-messages] li')).find(e=>e.dataset.id==="+JSONObject.quote(source)+")";
                waitDom(ui,row);
                if(!cold){
                    choose(ui,"p7-native-message-edit",source);
                    waitDom(ui,control("p7-native-message-edit-text"));
                    if(deleted){
                        clickControl(ui,"p7-native-message-delete");
                    }else{
                        eval(ui,"(function(){let el="+control("p7-native-message-edit-text")+";el.value="+JSONObject.quote(changed)+";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                        clickControl(ui,"p7-native-message-edit-save");
                    }
                }
                waitDom(ui,row+"?.textContent==="+JSONObject.quote(deleted?redacted:changed)+"&&!"+control("p7-native-message-edit-text"));
                assertEquals(source,uiRowId(ui,row));
                clickControl(ui,"p7-native-chat-lock");
                waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            }
            KanataSqlitePlugin.closeAdmission();se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                assertNotNull(session);
                session.backup((db,guard)->{
                    String turn;
                    try(var row=db.rawQuery("SELECT revision,content,deleted,turn_id FROM messages WHERE world_id=? AND conversation_id=? AND id=?",
                            new Object[]{world,group,source})){
                        assertTrue(row.moveToFirst());assertEquals(revision,row.getLong(0));
                        assertEquals(deleted?redacted:changed,row.getString(1));assertEquals(deleted?1:0,row.getInt(2));
                        turn=row.getString(3);assertFalse(row.moveToNext());
                    }
                    try(var rows=db.rawQuery("SELECT previous_revision,next_revision,json_extract(previous_json,'$.content'),json_extract(next_json,'$.content'),json_extract(next_json,'$.deleted') FROM message_audits WHERE world_id=? AND message_id=? ORDER BY next_revision",
                            new Object[]{world,source})){
                        int count=0;boolean latest=false;
                        while(rows.moveToNext()){
                            count++;
                            if(deleted){assertEquals(redacted,rows.getString(2));assertEquals(redacted,rows.getString(3));assertEquals(1,rows.getInt(4));}
                            if(rows.getLong(1)==revision){
                                assertEquals(revision-1,rows.getLong(0));assertEquals(deleted?redacted:changed,rows.getString(3));
                                if(!deleted)assertNotEquals(changed,rows.getString(2));latest=true;
                            }
                        }
                        assertTrue(latest);assertTrue(count>=revision-1);
                    }
                    for(String reply:replies){
                        try(var row=db.rawQuery("SELECT revision,status,reply_to_message_id,reply_to_revision,content FROM messages WHERE world_id=? AND conversation_id=? AND id=?",
                                new Object[]{world,group,reply})){
                            assertTrue(row.moveToFirst());assertEquals(revision,row.getLong(0));assertEquals("stopped",row.getString(1));
                            assertEquals(source,row.getString(2));assertEquals(1L,row.getLong(3));assertEquals("完整上下文离线模型回复",row.getString(4));
                            assertFalse(row.moveToNext());
                        }
                        try(var row=db.rawQuery("SELECT json_extract(next_json,'$.status') FROM message_audits WHERE world_id=? AND message_id=? AND next_revision=?",
                                new Object[]{world,reply,revision})){
                            assertTrue(row.moveToFirst());assertEquals("stopped",row.getString(0));assertFalse(row.moveToNext());
                        }
                    }
                    try(var row=db.rawQuery("SELECT count(*),sum(prompt_tokens),sum(completion_tokens) FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? AND status='succeeded'",
                            new Object[]{world,group,turn})){
                        assertTrue(row.moveToFirst());assertEquals(2,row.getLong(0));assertEquals(24,row.getLong(1));assertEquals(8,row.getLong(2));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT world_id,content,revision,coalesce(deleted,0) FROM messages WHERE id=?",new Object[]{unrelated})){
                        assertTrue(row.moveToFirst());assertNotEquals(world,row.getString(0));assertEquals(FRESH_UI_SOURCE,row.getString(1));
                        assertEquals(1,row.getLong(2));assertEquals(0,row.getInt(3));assertFalse(row.moveToNext());
                    }
                    guard.check();return true;
                });
            }
        }finally{java.util.Arrays.fill(password,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if(cold)assertEquals(hash,after);else assertNotEquals(hash,after);
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryRevisionPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryRevisionDb",after);marker.putString("ordinaryRevisionCold",String.valueOf(cold));
        marker.putString("ordinaryRevisionDelete",String.valueOf(deleted));marker.putString("ordinaryRevisionVersion",String.valueOf(revision));
        marker.putString("ordinaryRevisionReplyAudit","true");marker.putString("ordinaryRevisionUi","true");instr.sendStatus(0,marker);
    }

    @Test public void ordinaryNativeWorldIsolationAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        var stage=KanataP7NativeWorldIsolationRehearsal.Stage.valueOf(args.getString("p7IsolationStage").toUpperCase(java.util.Locale.ROOT).replace('-','_'));
        String world=args.getString("p7IsolationWorld"),conversation=args.getString("p7IsolationConversation"),otherSource=args.getString("p7IsolationOtherSource");
        var proof=stage==KanataP7NativeWorldIsolationRehearsal.Stage.SEED?null:new KanataP7NativeWorldIsolationRehearsal.Proof(
                new KanataP7NativeWorldIsolationRehearsal.Side(args.getString("p7IsolationASource"),args.getString("p7IsolationAMemory"),args.getString("p7IsolationARelationship"),args.getString("p7IsolationAEvent")),
                new KanataP7NativeWorldIsolationRehearsal.Side(args.getString("p7IsolationBSource"),args.getString("p7IsolationBMemory"),args.getString("p7IsolationBRelationship"),args.getString("p7IsolationBEvent")));
        var request=new KanataP7NativeWorldIsolationRehearsal.Request(stage,world,conversation,otherSource,proof);
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7IsolationBeforeDb"),hash);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        KanataP7NativeWorldIsolationRehearsal.Receipt result;
        try{
            if(stage==KanataP7NativeWorldIsolationRehearsal.Stage.SEED){
                try(var denied=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                    assertNotNull(denied);
                    assertThrows(IllegalStateException.class,()->denied.worldIsolationRehearsal(
                        new KanataP7NativeWorldIsolationRehearsal.Request(stage,world,"wrong-conversation",otherSource,null)));
                }
                assertEquals(hash,KanataDurableTxControl.sha256FileHex(file));
            }
            try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                assertNotNull(session);
                var participants=(KanataP7NativeWorldIsolationRehearsal.Participants)session.backup((db,guard)->{
                    guard.check();return KanataP7NativeWorldIsolationRehearsal.participants(db,request);
                });
                var digest=(String)session.backup((db,guard)->{
                    guard.check();return KanataP7NativeWorldIsolationRehearsal.otherDigest(db,participants);
                });
                if(proof!=null)assertEquals(args.getString("p7IsolationOtherDigest"),digest);
                result=session.worldIsolationRehearsal(request);
                if(proof!=null){assertEquals(proof,result.proof());assertEquals(digest,result.otherDigest());}
                assertEquals(participants.a().card(),result.card());assertEquals(participants.b().version(),result.version());
                session.backup((db,guard)->{
                    guard.check();KanataP7NativeWorldIsolationRehearsal.verifyProof(db,participants,result.proof(),request.deleted());
                    assertEquals(result.otherDigest(),KanataP7NativeWorldIsolationRehearsal.otherDigest(db,participants));
                    guard.check();return true;
                });
            }
        }finally{java.util.Arrays.fill(password,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if(request.writing())assertNotEquals(hash,after);else assertEquals(hash,after);
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryIsolationPid",String.valueOf(Process.myPid()));marker.putString("ordinaryIsolationDb",after);
        marker.putString("ordinaryIsolationStage",request.stageName());marker.putString("ordinaryIsolationOtherDigest",result.otherDigest());
        marker.putString("ordinaryIsolationCard",result.card());marker.putString("ordinaryIsolationVersion",result.version());
        for(String side:new String[]{"A","B"}){
            var item=side.equals("A")?result.proof().a():result.proof().b();
            marker.putString("ordinaryIsolation"+side+"Source",item.source());marker.putString("ordinaryIsolation"+side+"Memory",item.memory());
            marker.putString("ordinaryIsolation"+side+"Relationship",item.relationship());marker.putString("ordinaryIsolation"+side+"Event",item.event());
        }
        marker.putString("ordinaryIsolationExact","true");instr.sendStatus(0,marker);
    }

    private record RoleReminderProof(String digest,long usageCount,String attempt,String turn,String weightDigest,int weightCount) {}
    private static RoleReminderProof roleReminderProof(android.content.Context context,android.content.Context assets,
            String expectedWorld)throws Exception{
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            return (RoleReminderProof)session.backup((db,guard)->{
                guard.check();org.json.JSONObject catalog;
                try(var input=context.getAssets().open("kanata-sqlite-catalog.json")){
                    catalog=new JSONObject(new String(input.readAllBytes(),StandardCharsets.UTF_8));
                }
                var weight=KanataP7NativeLifeBindingQuery.readScope(db,catalog,"weight");
                assertEquals("ready",weight.status());assertEquals(expectedWorld,weight.role().worldId());
                assertTrue(weight.read());assertFalse(weight.remember());assertFalse(weight.share());
                assertEquals("unselected",KanataP7NativeLifeBindingQuery.readScope(db,catalog,"savings").status());
                try(var bound=db.rawQuery("SELECT world_id,instance_id FROM role_bindings WHERE scope='weight'",new Object[0])){
                    assertTrue(bound.moveToFirst());assertEquals(expectedWorld,bound.getString(0));
                    assertEquals(weight.role().instanceId(),bound.getString(1));assertFalse(bound.moveToNext());
                }
                var md=java.security.MessageDigest.getInstance("SHA-256");int totalRows=0,totalBytes=0;
                // Synthetic fixture only: verify message and memory bytes and
                // exact role/grant/task rows. Large cards are not transferred.
                for(String sql:new String[]{
                    "SELECT world_id,id,conversation_id,revision,content,coalesce(deleted,0),status FROM messages ORDER BY world_id,id",
                    "SELECT world_id,id,revision,status,memory_key,content,owner_id FROM memories ORDER BY world_id,id",
                    "SELECT * FROM life_grants ORDER BY world_id,id",
                    "SELECT * FROM role_bindings ORDER BY scope",
                    "SELECT * FROM role_binding_state ORDER BY singleton",
                    "SELECT world_id,id,revision,card_version_id FROM character_instances ORDER BY world_id,id",
                    "SELECT id,revision FROM worlds ORDER BY id",
                    "SELECT world_id,id,state,attempt FROM background_tasks ORDER BY world_id,id"}){
                    md.update(sql.getBytes(StandardCharsets.UTF_8));
                    try(var rows=db.rawQuery(sql,new Object[0])){
                        while(rows.moveToNext()){
                            assertTrue(++totalRows<=10000);
                            var values=new org.json.JSONArray();for(int c=0;c<rows.getColumnCount();c++)
                                values.put(rows.isNull(c)?JSONObject.NULL:rows.getString(c));
                            byte[] bytes=values.toString().getBytes(StandardCharsets.UTF_8);
                            totalBytes+=bytes.length;assertTrue(totalBytes<=4*1024*1024);
                            md.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.length).array());md.update(bytes);
                        }
                    }
                }
                String digest=KanataDurableTxControl.sha256Hex(md.digest());
                long count;
                try(var rows=db.rawQuery("SELECT count(*) FROM usage_events",new Object[0])){
                    assertTrue(rows.moveToFirst());count=rows.getLong(0);assertFalse(rows.moveToNext());
                }
                String id="none",turn="none";
                try(var row=db.rawQuery("SELECT id,turn_id,world_id,instance_id,conversation_id,status,model,official_provider,prompt_tokens,completion_tokens,cache_hit_tokens,purpose FROM usage_events WHERE turn_id LIKE 'reminder-%' ORDER BY id",new Object[0])){
                    if(row.moveToFirst()){
                        id=row.getString(0);turn=row.getString(1);
                        assertTrue(id.matches("attempt-[0-9a-f-]{36}"));assertTrue(turn.matches("reminder-[0-9a-f-]{36}"));
                        assertEquals(expectedWorld,row.getString(2));assertEquals(weight.role().instanceId(),row.getString(3));
                        assertEquals(weight.conversationId(),row.getString(4));
                        assertEquals("p7-offline-rehearsal",row.getString(6));assertEquals(0,row.getInt(7));
                        assertEquals(9,row.getLong(8));assertEquals(1,row.getLong(9));assertTrue(row.isNull(10));
                        assertEquals("life",row.getString(11));assertFalse(row.moveToNext());
                    }
                }
                // The three weight turns must be uniquely scoped: one actual
                // offline transport (17/5) and one stale-final synthetic
                // receipt (19/7) retained without showing a result, and one
                // failed pre-dispatch attempt with no transmitted usage.
                var weightAttempts=new org.json.JSONArray();
                boolean valid=false,stale=false,refusedDispatch=false;
                try(var row=db.rawQuery("SELECT id,turn_id,world_id,instance_id,conversation_id,status,model,official_provider,prompt_tokens,completion_tokens,cache_hit_tokens,purpose,error_code,estimated_output_tokens FROM usage_events WHERE turn_id LIKE 'life-weight-%' ORDER BY id",new Object[0])){
                    while(row.moveToNext()){
                        assertTrue(weightAttempts.length()<3);
                        assertTrue(row.getString(0).matches("attempt-[0-9a-f-]{36}"));
                        assertTrue(row.getString(1).matches("life-weight-[0-9a-f-]{36}"));
                        assertEquals(expectedWorld,row.getString(2));assertEquals(weight.role().instanceId(),row.getString(3));
                        assertEquals(weight.conversationId(),row.getString(4));
                        assertEquals("p7-offline-rehearsal",row.getString(6));assertEquals(0,row.getInt(7));
                        assertTrue(row.isNull(10));assertEquals("life",row.getString(11));
                        if("failed".equals(row.getString(5))){
                            assertFalse(refusedDispatch);refusedDispatch=true;
                            assertEquals("LIFE_PERMISSION_REVISED",row.getString(12));
                            assertTrue(row.isNull(8));assertTrue(row.isNull(9));assertEquals(0L,row.getLong(13));
                        }else{
                            assertEquals("succeeded",row.getString(5));assertEquals("",row.getString(12));
                            if(row.getLong(8)==17&&row.getLong(9)==5){assertFalse(valid);valid=true;}
                            else{assertEquals(19,row.getLong(8));assertEquals(7,row.getLong(9));assertFalse(stale);stale=true;}
                        }
                        // No record or prompt content is stored as a usage event.
                        weightAttempts.put(new org.json.JSONArray().put(row.getString(0)).put(row.getString(1))
                            .put(row.getString(5)).put(row.getString(12))
                            .put(row.isNull(8)?JSONObject.NULL:row.getLong(8)).put(row.isNull(9)?JSONObject.NULL:row.getLong(9)));
                    }
                }
                assertTrue(weightAttempts.length()==0||weightAttempts.length()==3&&valid&&stale&&refusedDispatch);
                String weightDigest=KanataDurableTxControl.sha256Hex(weightAttempts.toString().getBytes(StandardCharsets.UTF_8));
                guard.check();return new RoleReminderProof(digest,count,id,turn,weightDigest,weightAttempts.length());
            });
        }finally{java.util.Arrays.fill(password,'\0');}
    }
    private static void assertStaleRoleReminderRefused(android.content.Context context,android.content.Context assets)throws Exception{
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            var admitted=(KanataP7NativeRoleReminder.Admission)session.backup((db,guard)->{
                org.json.JSONObject catalog;
                try(var input=context.getAssets().open("kanata-sqlite-catalog.json")){
                    catalog=new JSONObject(new String(input.readAllBytes(),StandardCharsets.UTF_8));
                }
                return KanataP7NativeRoleReminder.prepare(db,catalog,guard,"weight");
            });
            assertEquals("ready",admitted.status());assertNotNull(admitted.plan());
            var p=admitted.plan();var s=p.scope();
            // Instrumentation-private stale proof, not a renderer-supplied
            // grant: the current native transaction must reject the revision
            // mismatch before inserting a pending provider usage row.
            var staleScope=new KanataP7NativeLifeBindingQuery.Scope(s.module(),s.source(),s.bindingRevision()+1,s.status(),s.role(),
                    s.read(),s.remember(),s.share(),s.grantRevision(),s.grantId(),s.actorRevision(),s.cardVersionId(),
                    s.conversationId(),s.conversationRevision(),s.identityId(),s.speechStyle());
            var stale=new KanataP7NativeRoleReminder.Plan(staleScope,p.turnId());
            var pending=new KanataP7NativeProviderAttempt.Attempt("attempt-"+java.util.UUID.randomUUID(),"p7-offline-rehearsal",false,1L,null,
                    "json","pending","","",null,12L,0L);
            try{session.recordRoleReminderRehearsal(new KanataP7NativeRoleReminder.Write(stale,null,pending,()->true));fail("Stale role reminder admitted");}
            catch(IllegalStateException refused){assertEquals("P7_ROLE_REMINDER_REFUSED",refused.getMessage());}
        }finally{java.util.Arrays.fill(password,'\0');}
    }

    private static void assertStaleWeightSourceRefused(android.content.Context context,android.content.Context assets,
            String phase,String synthetic)throws Exception{
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        var prefs=context.getSharedPreferences("CapacitorStorage",android.content.Context.MODE_PRIVATE);
        String key="my_weight_records_data";assertTrue(synthetic.equals(prefs.getString(key,null)));
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            var admitted=(KanataP7NativeWeightInsight.Admission)session.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                    return KanataP7NativeWeightInsight.prepare(context,db,catalog,guard);
                }
            });
            assertEquals("ready",admitted.status());assertNotNull(admitted.plan());
            var plan=admitted.plan();assertEquals(14,plan.source().rows().size());
            var pending=new KanataP7NativeProviderAttempt.Attempt("attempt-"+java.util.UUID.randomUUID(),"p7-offline-rehearsal",false,1L,null,
                    "json","pending","","",null,12L,0L);
            assertTrue(java.util.Set.of("before-pending","before-dispatch","after-dispatch").contains(phase));
            if(!"before-pending".equals(phase))session.recordLifeCallRehearsal(new KanataP7NativeWeightInsight.Write(plan,null,pending,()->true));
            if("after-dispatch".equals(phase)){
                assertEquals(Boolean.TRUE,session.backup((db,guard)->{
                    try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                        var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                        return KanataP7NativeWeightInsight.verifyDispatch(context,db,catalog,guard,plan);
                    }
                }));
            }
            // Only this test-owned preference is changed. This deliberately
            // simulates an external source write between native operations.
            assertTrue(prefs.edit().putString(key,"[]").commit());
            try{
                if("before-pending".equals(phase)){
                    try{session.recordLifeCallRehearsal(new KanataP7NativeWeightInsight.Write(plan,null,pending,()->true));fail("Stale weight source admitted");}
                    catch(IllegalStateException refused){assertEquals("P7_WEIGHT_INSIGHT_REFUSED",refused.getMessage());}
                }else if("before-dispatch".equals(phase)){
                    assertEquals(Boolean.FALSE,session.backup((db,guard)->{
                        try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                            var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                            return KanataP7NativeWeightInsight.verifyDispatch(context,db,catalog,guard,plan);
                        }
                    }));
                    // The offline transport must not be invoked after the
                    // changed source was refused. Settle the pending attempt.
                    var terminal=new KanataP7NativeProviderAttempt.Attempt(pending.id(),pending.model(),false,1L,2L,
                            "json","failed","LIFE_PERMISSION_REVISED","",null,12L,0L);
                    session.recordLifeCallRehearsal(new KanataP7NativeWeightInsight.Write(plan,pending,terminal,()->true));
                }else{
                    var terminal=new KanataP7NativeProviderAttempt.Attempt(pending.id(),pending.model(),false,1L,2L,
                            "json","succeeded","","stop",new KanataP7NativeProviderAttempt.Usage(19L,7L,null),12L,8L);
                    // Simulated already-issued request: retain exact terminal
                    // usage after source mutation without permitting display.
                    session.recordLifeCallRehearsal(new KanataP7NativeWeightInsight.Write(plan,pending,terminal,()->true));
                    try{session.backup((db,guard)->{
                        try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                            var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                            return KanataP7NativeWeightInsight.finish(context,db,catalog,guard,plan,"STALE-SYNTHETIC-RESULT");
                        }
                    });fail("Stale weight response shown");}
                    catch(IllegalStateException refused){assertEquals("P7_WEIGHT_INSIGHT_REFUSED",refused.getMessage());}
                }
            }finally{assertTrue(prefs.edit().putString(key,synthetic).commit());}
        }finally{java.util.Arrays.fill(password,'\0');}
    }

    private static void selectReminderModule(ActivityScenario<MainActivity> ui,String module)throws Exception{
        String field="document.querySelector("+JSONObject.quote("[data-test=p7-native-life-module][data-id="+module+"]")+")";
        waitDom(ui,field+"&&!"+field+".disabled");
        eval(ui,field+".click()");waitDom(ui,field+".getAttribute('aria-pressed')==='true'");
    }

    @Test public void ordinaryNativeRoleReminderAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7ReminderCold"));String world=args.getString("p7ReminderWorld");
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String beforeHash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7ReminderPriorDb"),beforeHash);
        var before=roleReminderProof(context,assets,world);
        var prefs=context.getSharedPreferences("CapacitorStorage",android.content.Context.MODE_PRIVATE);
        String weightKey="my_weight_records_data",synthetic=syntheticWeightSource();
        if(cold){
            assertTrue(synthetic.equals(prefs.getString(weightKey,null)));
            assertEquals(3,before.weightCount());
            assertEquals(args.getString("p7WeightInsightDigest"),before.weightDigest());
            assertEquals(args.getString("p7ReminderAttempt"),before.attempt());assertEquals(args.getString("p7ReminderTurn"),before.turn());
            assertEquals(args.getString("p7ReminderDigest"),before.digest());
        }else{
            assertEquals("none",before.attempt());assertEquals(0,before.weightCount());
            assertFalse(prefs.contains(weightKey));
            assertTrue(prefs.edit().putString(weightKey,synthetic).commit());
            assertStaleRoleReminderRefused(context,assets);
            assertEquals(beforeHash,KanataDurableTxControl.sha256FileHex(file));
            assertStaleWeightSourceRefused(context,assets,"before-pending",synthetic);
            assertEquals(beforeHash,KanataDurableTxControl.sha256FileHex(file));
            assertStaleWeightSourceRefused(context,assets,"before-dispatch",synthetic);
            assertStaleWeightSourceRefused(context,assets,"after-dispatch",synthetic);
        }
        var prefsFile=new java.io.File(new java.io.File(context.getDataDir(),"shared_prefs"),"CapacitorStorage.xml");
        String prefsHash=KanataDurableTxControl.sha256FileHex(prefsFile);
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog("Synthetic-P7-ordinary-stage-4681");
            String el=control("p7-native-life-reminder-result"),insight=control("p7-native-weight-insight-result");
            waitDom(ui,control("p7-native-life-inspect")+"&&!"+control("p7-native-life-inspect")+".disabled");
            assertEquals("false",eval(ui,"Boolean("+el+"||"+insight+")"));
            if(!cold){
                // Explicitly absent binding must not make a chargeable attempt.
                selectReminderModule(ui,"savings");
                clickControl(ui,"p7-native-life-reminder");
                waitDom(ui,el+"&&"+el+".dataset.status==='unselected'&&"+el+".dataset.recorded==='false'");
                selectReminderModule(ui,"weight");
                clickControl(ui,"p7-native-life-reminder");
                waitDom(ui,el+"&&"+el+".dataset.status==='succeeded'&&"+el+".dataset.recorded==='true'");
                assertEquals("true",eval(ui,el+".textContent.includes("+JSONObject.quote("记得今天的记录，不必急于评价自己。")+")"));
                clickControl(ui,"p7-native-weight-insight");
                waitDom(ui,insight+"&&"+insight+".dataset.status==='succeeded'&&"+insight+".dataset.recorded==='true'");
                assertEquals("true",eval(ui,insight+".textContent.includes("+JSONObject.quote("离线体重分析：14 条授权记录，近期记录上升。")+")"));
            }else{
                selectReminderModule(ui,"weight");clickControl(ui,"p7-native-life-inspect");
                waitDom(ui,control("p7-native-life-binding")+"&&"+control("p7-native-life-binding")+".dataset.status==='ready'");
                // Cold restart never automatically replays a model request.
                assertEquals("false",eval(ui,"Boolean("+el+"||"+insight+")"));
            }
            clickControl(ui,"p7-native-usage-inspect");
            String usage=control("p7-native-usage-summary");
            waitDom(ui,usage+"&&"+usage+".dataset.count==="+JSONObject.quote(String.valueOf(before.usageCount()+(cold?0:4))));
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,"!"+el+"&&!"+insight+"&&!"+usage);
        }
        assertEquals(prefsHash,KanataDurableTxControl.sha256FileHex(prefsFile));
        if(cold)assertTrue(prefs.edit().remove(weightKey).commit());
        var after=roleReminderProof(context,assets,world);
        assertEquals(3,after.weightCount());
        assertEquals(before.digest(),after.digest());
        assertEquals(before.usageCount()+(cold?0:4),after.usageCount());
        assertNotEquals("none",after.attempt());
        String afterHash=KanataDurableTxControl.sha256FileHex(file);
        if(cold){assertEquals(before,after);assertEquals(beforeHash,afterHash);}else assertNotEquals(beforeHash,afterHash);
        assertEquals(head.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryReminderPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryReminderDb",afterHash);marker.putString("ordinaryReminderCold",String.valueOf(cold));
        marker.putString("ordinaryReminderDigest",after.digest());marker.putString("ordinaryReminderAttempt",after.attempt());marker.putString("ordinaryReminderTurn",after.turn());
        marker.putString("ordinaryReminderUsageCount",String.valueOf(after.usageCount()));
        marker.putString("ordinaryReminderStaleRefused",String.valueOf(!cold));marker.putString("ordinaryReminderExact","true");
        marker.putString("ordinaryWeightInsightDigest",after.weightDigest());
        marker.putString("ordinaryWeightInsightCount",String.valueOf(after.weightCount()));
        marker.putString("ordinaryWeightInsightStaleRefused",String.valueOf(!cold));
        marker.putString("ordinaryWeightInsightDispatchRefused",String.valueOf(!cold));
        marker.putString("ordinaryWeightInsightActualUi",String.valueOf(!cold));
        instr.sendStatus(0,marker);
    }

    private static String supplementalLifeSource(String module)throws Exception{
        var rows=new org.json.JSONArray();
        for(int n=1;n<=24;n++){
            var row=new JSONObject().put("id",module+"-"+n);
            String date=String.format(java.util.Locale.ROOT,"2026-12-%02d",n);
            if("mood".equals(module)){
                row.put("date",date).put("mood","good").put("note","synthetic note").put("createdAt",n)
                    .put("autoFilled",n>=21).put("ignored",new JSONObject().put("private","never-project"));
            }else{
                row.put("startDate",date).put("name","synthetic "+n).put("totalAmount",100)
                    .put("remainingAmount",n<=16?50:0).put("isCleared",n>16)
                    .put("records",new org.json.JSONArray().put(new JSONObject().put("private","never-project")));
            }
            rows.put(row);
        }
        if("mood".equals(module))rows.put(new JSONObject().put("id","mood-same-day-later").put("date","2026-12-20").put("mood","good").put("note","synthetic tie").put("createdAt",99).put("autoFilled",false));
        if("savings".equals(module))rows.put(new JSONObject().put("id","savings-00").put("startDate","2026-12-16").put("name","synthetic tie").put("totalAmount",100).put("remainingAmount",50).put("isCleared",false));
        return rows.toString();
    }
    private record AdditionalInsightProof(String protectedDigest,String usageDigest,long usageCount,int insightCount){}
    private static AdditionalInsightProof additionalInsightProof(android.content.Context context,android.content.Context assets,
            KanataP7NativeLifeGrantRehearsal.Request request,boolean sourceCheck)throws Exception{
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            return (AdditionalInsightProof)session.backup((db,guard)->{
                guard.check();
                var participants=KanataP7NativeLifeGrantRehearsal.participants(db,request);
                KanataP7NativeLifeGrantRehearsal.verifyProof(db,request,participants,request.copyId());
                JSONObject catalog;
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                }
                var scopes=new java.util.LinkedHashMap<String,KanataP7NativeLifeBindingQuery.Scope>();
                for(String module:java.util.List.of("mood","savings")){
                    var scope=KanataP7NativeLifeBindingQuery.readScope(db,catalog,module);
                    assertEquals("ready",scope.status());assertEquals(request.worldId(),scope.role().worldId());
                    assertEquals(participants.a(),scope.role().instanceId());assertTrue(scope.read());assertFalse(scope.remember());assertFalse(scope.share());
                    scopes.put(module,scope);
                    if(sourceCheck){
                        var source=KanataP7NativeAdditionalLifeSource.read(context,KanataP7NativeAdditionalLifeInsight.module(module),db,catalog,guard);
                        assertEquals(scope,source.scope());
                        assertEquals(KanataP7NativeAdditionalLifeSource.project(KanataP7NativeAdditionalLifeInsight.module(module),supplementalLifeSource(module)),source.projection());
                        assertEquals(14,source.projection().rows().size());
                        assertEquals("mood".equals(module)?"mood-same-day-later":"savings-00",source.projection().rows().get(0).id());
                        assertFalse(source.projection().projected().toString().contains("never-project"));
                        if("mood".equals(module))assertFalse(source.projection().projected().toString().contains("autoFilled"));
                    }
                }
                var digest=java.security.MessageDigest.getInstance("SHA-256");int rows=0,bytes=0;
                for(String sql:java.util.List.of(
                    "SELECT * FROM messages ORDER BY world_id,id","SELECT * FROM memories ORDER BY world_id,id",
                    "SELECT * FROM memory_life_sources ORDER BY world_id,memory_id,grant_id","SELECT * FROM memory_links ORDER BY world_id,memory_id,target_memory_id",
                    "SELECT * FROM life_grants ORDER BY world_id,id","SELECT * FROM role_bindings ORDER BY scope",
                    "SELECT * FROM role_binding_state ORDER BY singleton","SELECT * FROM background_tasks ORDER BY world_id,id",
                    "SELECT * FROM worlds ORDER BY id","SELECT * FROM character_instances ORDER BY world_id,id",
                    "SELECT * FROM usage_events WHERE turn_id NOT LIKE 'life-mood-%' AND turn_id NOT LIKE 'life-savings-%' ORDER BY world_id,id")){
                    digest.update(sql.getBytes(StandardCharsets.UTF_8));
                    try(var c=db.rawQuery(sql,new Object[0])){
                        while(c.moveToNext()){
                            assertTrue(++rows<=10000);
                            var values=new org.json.JSONArray();for(int col=0;col<c.getColumnCount();col++)values.put(c.isNull(col)?JSONObject.NULL:c.getString(col));
                            byte[] value=values.toString().getBytes(StandardCharsets.UTF_8);bytes+=value.length;assertTrue(bytes<=4*1024*1024);
                            digest.update(java.nio.ByteBuffer.allocate(4).putInt(value.length).array());digest.update(value);
                        }
                    }
                }
                long total;try(var count=db.rawQuery("SELECT count(*) FROM usage_events",new Object[0])){
                    assertTrue(count.moveToFirst());total=count.getLong(0);assertFalse(count.moveToNext());
                }
                var attempts=new org.json.JSONArray();boolean moodOk=false,savingsOk=false,staleMood=false;
                try(var c=db.rawQuery("SELECT id,turn_id,world_id,instance_id,conversation_id,status,model,official_provider,prompt_tokens,completion_tokens,cache_hit_tokens,purpose,error_code,estimated_output_tokens FROM usage_events WHERE turn_id LIKE 'life-mood-%' OR turn_id LIKE 'life-savings-%' ORDER BY id",new Object[0])){
                    while(c.moveToNext()){
                        assertTrue(attempts.length()<3);
                        String turn=c.getString(1);String module=turn.startsWith("life-mood-")?"mood":"savings";var scope=scopes.get(module);
                        assertTrue(turn.matches("life-"+module+"-[0-9a-f-]{36}"));assertTrue(c.getString(0).matches("attempt-[0-9a-f-]{36}"));
                        assertEquals(scope.role().worldId(),c.getString(2));assertEquals(scope.role().instanceId(),c.getString(3));assertEquals(scope.conversationId(),c.getString(4));
                        assertEquals("p7-offline-rehearsal",c.getString(6));assertEquals(0,c.getInt(7));assertTrue(c.isNull(10));assertEquals("life",c.getString(11));
                        if("failed".equals(c.getString(5))){
                            assertEquals("mood",module);assertFalse(staleMood);staleMood=true;
                            assertEquals("LIFE_PERMISSION_REVISED",c.getString(12));assertTrue(c.isNull(8));assertTrue(c.isNull(9));assertEquals(0L,c.getLong(13));
                        }else{
                            assertEquals("succeeded",c.getString(5));assertEquals("",c.getString(12));assertEquals(23L,c.getLong(8));assertEquals(6L,c.getLong(9));
                            if("mood".equals(module)){assertFalse(moodOk);moodOk=true;}else{assertFalse(savingsOk);savingsOk=true;}
                        }
                        var values=new org.json.JSONArray();for(int col=0;col<c.getColumnCount();col++)values.put(c.isNull(col)?JSONObject.NULL:c.getString(col));attempts.put(values);
                    }
                }
                assertTrue(attempts.length()==0||attempts.length()==3&&moodOk&&savingsOk&&staleMood);
                guard.check();return new AdditionalInsightProof(KanataDurableTxControl.sha256Hex(digest.digest()),
                    KanataDurableTxControl.sha256Hex(attempts.toString().getBytes(StandardCharsets.UTF_8)),total,attempts.length());
            });
        }finally{java.util.Arrays.fill(password,'\0');}
    }
    private static void assertStaleMoodDispatchRefused(android.content.Context context,android.content.Context assets,String synthetic)throws Exception{
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        var prefs=context.getSharedPreferences("CapacitorStorage",android.content.Context.MODE_PRIVATE);
        String key="my_mood_records_data";assertTrue(synthetic.equals(prefs.getString(key,null)));
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            var admitted=(KanataP7NativeAdditionalLifeInsight.Admission)session.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                    return KanataP7NativeAdditionalLifeInsight.prepare(context,db,catalog,guard,KanataP7NativeAdditionalLifeSource.Module.MOOD);
                }
            });
            assertEquals("ready",admitted.status());assertNotNull(admitted.plan());var plan=admitted.plan();
            var pending=new KanataP7NativeProviderAttempt.Attempt("attempt-"+java.util.UUID.randomUUID(),"p7-offline-rehearsal",false,1L,null,
                    "json","pending","","",null,12L,0L);
            session.recordLifeCallRehearsal(new KanataP7NativeAdditionalLifeInsight.Write(plan,null,pending,()->true));
            assertTrue(prefs.edit().putString(key,"[]").commit());
            try{
                assertEquals(Boolean.FALSE,session.backup((db,guard)->{
                    try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                        var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                        return KanataP7NativeAdditionalLifeInsight.verifyDispatch(context,db,catalog,guard,plan);
                    }
                }));
                var terminal=new KanataP7NativeProviderAttempt.Attempt(pending.id(),pending.model(),false,1L,2L,
                    "json","failed","LIFE_PERMISSION_REVISED","",null,12L,0L);
                session.recordLifeCallRehearsal(new KanataP7NativeAdditionalLifeInsight.Write(plan,pending,terminal,()->true));
            }finally{assertTrue(prefs.edit().putString(key,synthetic).commit());}
        }finally{java.util.Arrays.fill(password,'\0');}
    }
    @Test public void ordinaryNativeAdditionalLifeInsightAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7AdditionalCold"));
        String world=args.getString("p7LifeWorld");
        var request=new KanataP7NativeLifeGrantRehearsal.Request(KanataP7NativeLifeGrantRehearsal.Stage.ADDITIONAL,
            world,args.getString("p7LifeGroup"),args.getString("p7LifeOtherSource"),args.getString("p7LifeFirstMemory"),
            args.getString("p7LifeSecondMemory"),args.getString("p7LifeCopy"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String beforeHash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7AdditionalBeforeDb"),beforeHash);
        var prefs=context.getSharedPreferences("CapacitorStorage",android.content.Context.MODE_PRIVATE);
        String moodKey="my_mood_records_data",savingsKey="my_debt_manager_data";
        String mood= supplementalLifeSource("mood"),savings=supplementalLifeSource("savings");
        if(!cold){
            assertFalse(prefs.contains(moodKey));assertFalse(prefs.contains(savingsKey));
            KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
            try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                assertNotNull(session);
                session.backup((db,guard)->{
                    var participants=KanataP7NativeLifeGrantRehearsal.participants(db,request);
                    var previous=new KanataP7NativeLifeGrantRehearsal.Request(KanataP7NativeLifeGrantRehearsal.Stage.REVOKE,world,request.groupId(),
                        request.otherSource(),request.firstMemoryId(),request.secondMemoryId());
                    KanataP7NativeLifeGrantRehearsal.verifyProof(db,previous,participants,request.copyId());
                    try(var input=context.getAssets().open("kanata-sqlite-catalog.json")){
                        var catalog=new JSONObject(new String(input.readAllBytes(),StandardCharsets.UTF_8));
                        var denied=KanataP7NativeAdditionalLifeSource.read(null,KanataP7NativeAdditionalLifeSource.Module.SAVINGS,db,catalog,guard);
                        assertEquals("unselected",denied.status());assertNull(denied.projection());
                        var moodScope=KanataP7NativeLifeBindingQuery.readScope(db,catalog,"mood");
                        assertEquals(participants.otherWorld(),moodScope.role().worldId());
                        // The previous role is from another world and is not the
                        // subsequently elected actor. No source is opened here.
                    }
                    return true;
                });
                assertEquals(beforeHash,KanataDurableTxControl.sha256FileHex(file));
                var result=session.lifeGrantRehearsal(request);
                assertEquals(Long.parseLong(args.getString("p7LifeRoleRevision"))+2,result.roleRevision());
                assertEquals(request.copyId(),result.copyId());
            }finally{java.util.Arrays.fill(password,'\0');}
            assertTrue(prefs.edit().putString(moodKey,mood).putString(savingsKey,savings).commit());
        }else{
            assertTrue(mood.equals(prefs.getString(moodKey,null)));assertTrue(savings.equals(prefs.getString(savingsKey,null)));
        }
        var proof=additionalInsightProof(context,assets,request,true);
        if(cold){
            assertEquals(3,proof.insightCount());assertEquals(args.getString("p7AdditionalUsageDigest"),proof.usageDigest());
            assertEquals(args.getString("p7AdditionalProtectedDigest"),proof.protectedDigest());
        }else{
            assertEquals(0,proof.insightCount());assertStaleMoodDispatchRefused(context,assets,mood);
        }
        var prefsFile=new java.io.File(new java.io.File(context.getDataDir(),"shared_prefs"),"CapacitorStorage.xml");
        String prefsHash=KanataDurableTxControl.sha256FileHex(prefsFile);
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog("Synthetic-P7-ordinary-stage-4681");
            String insight=control("p7-native-additional-insight-result"),usage=control("p7-native-usage-summary");
            waitDom(ui,control("p7-native-life-inspect")+"&&!"+control("p7-native-life-inspect")+".disabled");
            assertEquals("false",eval(ui,"Boolean("+insight+")"));
            for(String module:java.util.List.of("mood","savings")){
                selectReminderModule(ui,module);
                if(!cold){
                    clickControl(ui,"p7-native-additional-insight");
                    waitDom(ui,insight+"&&"+insight+".dataset.status==='succeeded'&&"+insight+".dataset.recorded==='true'");
                    String body="mood".equals(module)?"离线心情分析：14 条授权记录。仅回顾主动记录。":"离线储蓄分析：14 条授权记录。14 项仍在进行。";
                    assertEquals("true",eval(ui,insight+".textContent.includes("+JSONObject.quote(body)+")"));
                    assertEquals("false",eval(ui,insight+".textContent.includes('never-project')"));
                }else{
                    clickControl(ui,"p7-native-life-inspect");
                    waitDom(ui,control("p7-native-life-binding")+"&&"+control("p7-native-life-binding")+".dataset.status==='ready'");
                    assertEquals("false",eval(ui,"Boolean("+insight+")"));
                }
            }
            clickControl(ui,"p7-native-usage-inspect");
            waitDom(ui,usage+"&&"+usage+".dataset.count==="+JSONObject.quote(String.valueOf(proof.usageCount()+(cold?0:3))));
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,"!"+insight+"&&!"+usage);
        }
        assertEquals(prefsHash,KanataDurableTxControl.sha256FileHex(prefsFile));
        if(cold)assertTrue(prefs.edit().remove(moodKey).remove(savingsKey).commit());
        var after=additionalInsightProof(context,assets,request,!cold);
        assertEquals(3,after.insightCount());assertEquals(proof.protectedDigest(),after.protectedDigest());
        assertEquals(proof.usageCount()+(cold?0:3),after.usageCount());
        String afterHash=KanataDurableTxControl.sha256FileHex(file);
        if(cold){assertEquals(proof,after);assertEquals(beforeHash,afterHash);}else assertNotEquals(beforeHash,afterHash);
        assertEquals(head.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryAdditionalPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryAdditionalDb",afterHash);marker.putString("ordinaryAdditionalCold",String.valueOf(cold));
        marker.putString("ordinaryAdditionalProtectedDigest",after.protectedDigest());marker.putString("ordinaryAdditionalUsageDigest",after.usageDigest());
        marker.putString("ordinaryAdditionalCount",String.valueOf(after.insightCount()));
        marker.putString("ordinaryAdditionalExact","true");marker.putString("ordinaryAdditionalDispatchRefused",String.valueOf(!cold));
        marker.putString("ordinaryAdditionalActualUi",String.valueOf(!cold));instr.sendStatus(0,marker);
    }

    private static String recurringLifeFixture(String module,String today)throws Exception{
        if("schedule".equals(module)){
            String tomorrow=TodoRepository.addDays(today,1);
            var series=new org.json.JSONArray();var occurrences=new org.json.JSONArray();
            for(String id:java.util.List.of("p7-normal","p7-cancelled","p7-completed","p7-moved")){
                series.put(new JSONObject().put("id",id).put("title",id).put("startDate",tomorrow).put("endDate",tomorrow)
                    .put("startTime","12:00").put("endTime","13:00").put("allDay",false).put("note","synthetic")
                    .put("recurrence",new JSONObject().put("type","none")).put("createdAt",1).put("updatedAt",1)
                    .put("private",new JSONObject().put("hidden","NEVER_RECURRING_PROJECT")));
                if(!"p7-normal".equals(id)){
                    String status="p7-moved".equals(id)?"override":id.substring(3);
                    var state=new JSONObject().put("seriesId",id).put("originalDate",tomorrow).put("key",id+"@"+tomorrow).put("status",status);
                    if("override".equals(status))state.put("override",new JSONObject().put("title","moved-title").put("startTime","14:00").put("endTime","15:00"));
                    occurrences.put(state);
                }
            }
            return new JSONObject().put("version",2).put("series",series).put("occurrences",occurrences).put("categories",new org.json.JSONArray()).toString();
        }
        var tasks=new org.json.JSONArray();var overrides=new org.json.JSONArray();var completions=new org.json.JSONArray();
        for(String id:java.util.List.of("p7-done","p7-cancelled","p7-edited","p7-archived","p7-future")){
            tasks.put(new JSONObject().put("id",id).put("title",id).put("startDate","p7-future".equals(id)?TodoRepository.addDays(today,1):today)
                .put("recurrence",new JSONObject().put("type","daily")).put("time","12:00").put("note","synthetic")
                .put("archived","p7-archived".equals(id)).put("createdAt",1).put("updatedAt",1).put("private","NEVER_RECURRING_PROJECT"));
            if("p7-done".equals(id))completions.put(new JSONObject().put("taskId",id).put("date",today).put("key",id+"@"+today).put("completedAt",1));
            if("p7-cancelled".equals(id)||"p7-edited".equals(id)){
                var state=new JSONObject().put("taskId",id).put("date",today).put("key",id+"@"+today).put("cancelled","p7-cancelled".equals(id));
                if("p7-edited".equals(id))state.put("changes",new JSONObject().put("title","edited-title").put("time","13:15"));
                overrides.put(state);
            }
        }
        return new JSONObject().put("version",1).put("revision",1).put("tasks",tasks).put("overrides",overrides).put("completions",completions).toString();
    }
    private record RecurringInsightProof(String protectedDigest,String attemptsDigest,long usageCount,int insightCount){}
    private static RecurringInsightProof recurringInsightProof(android.content.Context context,android.content.Context assets,
            KanataP7NativeLifeGrantRehearsal.Request request,String today,boolean sourceCheck)throws Exception{
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            return (RecurringInsightProof)session.backup((db,guard)->{
                guard.check();var parties=KanataP7NativeLifeGrantRehearsal.participants(db,request);
                KanataP7NativeLifeGrantRehearsal.verifyProof(db,request,parties,request.copyId());
                JSONObject catalog;try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
                var scopes=new java.util.LinkedHashMap<String,KanataP7NativeLifeBindingQuery.Scope>();
                for(String module:java.util.List.of("schedule","todo")){
                    var scope=KanataP7NativeLifeBindingQuery.readScope(db,catalog,module);
                    assertEquals("ready",scope.status());assertEquals(request.worldId(),scope.role().worldId());
                    assertEquals("schedule".equals(module)?parties.a():parties.b(),scope.role().instanceId());assertTrue(scope.read());
                    scopes.put(module,scope);
                    if(sourceCheck){
                        var source=KanataP7NativeRecurringLifeSource.read(context,KanataP7NativeRecurringLifeInsight.module(module),db,catalog,guard);
                        assertEquals(scope,source.scope());assertNotNull(source.projection());
                        assertEquals(KanataP7NativeLifeSource.digest(recurringLifeFixture(module,today)),source.projection().sourceDigest());
                        var result=new JSONObject(source.projection().json());assertEquals(today,result.getString("referenceDate"));
                        assertFalse(result.toString().contains("NEVER_RECURRING_PROJECT"));
                        if("schedule".equals(module)){
                            var upcoming=result.getJSONArray("upcoming");assertEquals(2,upcoming.length());
                            assertEquals("p7-normal",upcoming.getJSONObject(0).getString("title"));assertEquals("moved-title",upcoming.getJSONObject(1).getString("title"));
                        }else{
                            var items=result.getJSONArray("todayItems");assertEquals(2,items.length());
                            assertEquals("p7-done",items.getJSONObject(0).getString("title"));assertTrue(items.getJSONObject(0).getBoolean("completed"));
                            assertEquals("edited-title",items.getJSONObject(1).getString("title"));assertFalse(items.getJSONObject(1).getBoolean("completed"));
                        }
                    }
                }
                var digest=java.security.MessageDigest.getInstance("SHA-256");int count=0,bytes=0;
                for(String sql:java.util.List.of("SELECT * FROM messages ORDER BY world_id,id","SELECT * FROM memories ORDER BY world_id,id",
                    "SELECT * FROM memory_life_sources ORDER BY world_id,memory_id,grant_id","SELECT * FROM role_bindings ORDER BY scope",
                    "SELECT * FROM life_grants ORDER BY world_id,id","SELECT * FROM role_binding_state ORDER BY singleton",
                    "SELECT * FROM background_tasks ORDER BY world_id,id","SELECT * FROM worlds ORDER BY id",
                    "SELECT * FROM usage_events WHERE turn_id NOT LIKE 'life-schedule-%' AND turn_id NOT LIKE 'life-todo-%' ORDER BY world_id,id")){
                    digest.update(sql.getBytes(StandardCharsets.UTF_8));
                    try(var c=db.rawQuery(sql,new Object[0])){
                        while(c.moveToNext()){
                            assertTrue(++count<=10000);var row=new org.json.JSONArray();
                            for(int col=0;col<c.getColumnCount();col++)row.put(c.isNull(col)?JSONObject.NULL:c.getString(col));
                            byte[] value=row.toString().getBytes(StandardCharsets.UTF_8);bytes+=value.length;assertTrue(bytes<=4*1024*1024);
                            digest.update(java.nio.ByteBuffer.allocate(4).putInt(value.length).array());digest.update(value);
                        }
                    }
                }
                long total;try(var c=db.rawQuery("SELECT count(*) FROM usage_events",new Object[0])){assertTrue(c.moveToFirst());total=c.getLong(0);assertFalse(c.moveToNext());}
                var attempts=new org.json.JSONArray();var seen=new java.util.HashSet<String>();
                try(var c=db.rawQuery("SELECT id,turn_id,world_id,instance_id,conversation_id,status,model,official_provider,prompt_tokens,completion_tokens,cache_hit_tokens,purpose,error_code,estimated_output_tokens FROM usage_events WHERE turn_id LIKE 'life-schedule-%' OR turn_id LIKE 'life-todo-%' ORDER BY id",new Object[0])){
                    while(c.moveToNext()){
                        String turn=c.getString(1),module=turn.startsWith("life-schedule-")?"schedule":"todo";var scope=scopes.get(module);
                        assertTrue(seen.add(module+":"+c.getString(5)));assertTrue(turn.matches("life-"+module+"-[0-9a-f-]{36}"));assertTrue(c.getString(0).matches("attempt-[0-9a-f-]{36}"));
                        assertEquals(scope.role().worldId(),c.getString(2));assertEquals(scope.role().instanceId(),c.getString(3));assertEquals(scope.conversationId(),c.getString(4));
                        assertEquals("p7-offline-rehearsal",c.getString(6));assertEquals(0,c.getInt(7));assertTrue(c.isNull(10));assertEquals("life",c.getString(11));
                        if("failed".equals(c.getString(5))){
                            assertEquals("schedule",module);assertEquals("LIFE_PERMISSION_REVISED",c.getString(12));
                            assertTrue(c.isNull(8));assertTrue(c.isNull(9));assertEquals(0L,c.getLong(13));
                        }else{
                            assertEquals("succeeded",c.getString(5));assertEquals("",c.getString(12));assertEquals(29L,c.getLong(8));assertEquals(8L,c.getLong(9));
                        }
                        var row=new org.json.JSONArray();for(int col=0;col<c.getColumnCount();col++)row.put(c.isNull(col)?JSONObject.NULL:c.getString(col));attempts.put(row);
                    }
                }
                assertTrue(attempts.length()==0||attempts.length()==3&&seen.equals(java.util.Set.of("schedule:failed","schedule:succeeded","todo:succeeded")));
                guard.check();return new RecurringInsightProof(KanataDurableTxControl.sha256Hex(digest.digest()),KanataDurableTxControl.sha256Hex(attempts.toString().getBytes(StandardCharsets.UTF_8)),total,attempts.length());
            });
        }finally{java.util.Arrays.fill(password,'\0');}
    }
    private static void assertStaleScheduleDispatchRefused(android.content.Context context,android.content.Context assets,String synthetic)throws Exception{
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        var prefs=context.getSharedPreferences("CapacitorStorage",android.content.Context.MODE_PRIVATE);
        String key="my_schedule_data_v2";assertTrue(synthetic.equals(prefs.getString(key,null)));
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            var admitted=(KanataP7NativeRecurringLifeInsight.Admission)session.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                    return KanataP7NativeRecurringLifeInsight.prepare(context,db,catalog,guard,KanataP7NativeRecurringLifeSource.Module.SCHEDULE);
                }
            });
            assertEquals("ready",admitted.status());assertNotNull(admitted.plan());var plan=admitted.plan();
            var pending=new KanataP7NativeProviderAttempt.Attempt("attempt-"+java.util.UUID.randomUUID(),"p7-offline-rehearsal",false,1L,null,
                    "json","pending","","",null,12L,0L);
            session.recordLifeCallRehearsal(new KanataP7NativeRecurringLifeInsight.Write(plan,null,pending,()->true));
            assertTrue(prefs.edit().putString(key,"{}").commit());
            try{
                assertEquals(Boolean.FALSE,session.backup((db,guard)->{
                    try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                        var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                        return KanataP7NativeRecurringLifeInsight.verifyDispatch(context,db,catalog,guard,plan);
                    }
                }));
                var terminal=new KanataP7NativeProviderAttempt.Attempt(pending.id(),pending.model(),false,1L,2L,
                    "json","failed","LIFE_PERMISSION_REVISED","",null,12L,0L);
                session.recordLifeCallRehearsal(new KanataP7NativeRecurringLifeInsight.Write(plan,pending,terminal,()->true));
            }finally{assertTrue(prefs.edit().putString(key,synthetic).commit());}
        }finally{java.util.Arrays.fill(password,'\0');}
    }
    @Test public void ordinaryNativeRecurringLifeInsightAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7RecurringCold"));String today=TodoRepository.today();
        if(cold)assertEquals(args.getString("p7RecurringDate"),today);
        String world=args.getString("p7LifeWorld");
        var request=new KanataP7NativeLifeGrantRehearsal.Request(KanataP7NativeLifeGrantRehearsal.Stage.RECURRING,
            world,args.getString("p7LifeGroup"),args.getString("p7LifeOtherSource"),args.getString("p7LifeFirstMemory"),
            args.getString("p7LifeSecondMemory"),args.getString("p7LifeCopy"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String beforeHash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7RecurringBeforeDb"),beforeHash);
        var prefs=context.getSharedPreferences("CapacitorStorage",android.content.Context.MODE_PRIVATE);
        String scheduleKey="my_schedule_data_v2",todoKey="my_todo_data_v1",schedule=recurringLifeFixture("schedule",today),todo=recurringLifeFixture("todo",today);
        if(!cold){
            assertFalse(prefs.contains(scheduleKey));assertFalse(prefs.contains(todoKey));
            KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
            try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                assertNotNull(session);
                var receipt=session.lifeGrantRehearsal(request);
                assertEquals(Long.parseLong(args.getString("p7LifeRoleRevision"))+3,receipt.roleRevision());
            }finally{java.util.Arrays.fill(password,'\0');}
            assertTrue(prefs.edit().putString(scheduleKey,schedule).putString(todoKey,todo).commit());
        }else{assertTrue(schedule.equals(prefs.getString(scheduleKey,null)));assertTrue(todo.equals(prefs.getString(todoKey,null)));}
        var proof=recurringInsightProof(context,assets,request,today,true);
        if(cold){
            assertEquals(3,proof.insightCount());assertEquals(args.getString("p7RecurringUsageDigest"),proof.attemptsDigest());assertEquals(args.getString("p7RecurringProtectedDigest"),proof.protectedDigest());
        }else{assertEquals(0,proof.insightCount());assertStaleScheduleDispatchRefused(context,assets,schedule);}
        var prefsFile=new java.io.File(new java.io.File(context.getDataDir(),"shared_prefs"),"CapacitorStorage.xml");
        String prefsHash=KanataDurableTxControl.sha256FileHex(prefsFile);
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");clickControl(ui,"p7-native-chat-unlock");enterDialog("Synthetic-P7-ordinary-stage-4681");
            String insight=control("p7-native-recurring-insight-result"),usage=control("p7-native-usage-summary");
            waitDom(ui,control("p7-native-life-inspect")+"&&!"+control("p7-native-life-inspect")+".disabled");assertEquals("false",eval(ui,"Boolean("+insight+")"));
            for(String module:java.util.List.of("schedule","todo")){
                selectReminderModule(ui,module);
                if(!cold){
                    clickControl(ui,"p7-native-recurring-insight");
                    waitDom(ui,insight+"&&"+insight+".dataset.status==='succeeded'&&"+insight+".dataset.recorded==='true'");
                    String body="schedule".equals(module)?"离线日程分析：2 条近期实际日程。":"离线待办分析：今日2 项，已完成1 项。";
                    assertEquals("true",eval(ui,insight+".textContent.includes("+JSONObject.quote(body)+")"));
                }else{
                    clickControl(ui,"p7-native-life-inspect");
                    waitDom(ui,control("p7-native-life-binding")+"&&"+control("p7-native-life-binding")+".dataset.status==='ready'");
                    assertEquals("false",eval(ui,"Boolean("+insight+")"));
                }
            }
            clickControl(ui,"p7-native-usage-inspect");waitDom(ui,usage+"&&"+usage+".dataset.count==="+JSONObject.quote(String.valueOf(proof.usageCount()+(cold?0:3))));
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,"!"+insight+"&&!"+usage);
        }
        assertEquals(prefsHash,KanataDurableTxControl.sha256FileHex(prefsFile));
        if(cold)assertTrue(prefs.edit().remove(scheduleKey).remove(todoKey).commit());
        var after=recurringInsightProof(context,assets,request,today,!cold);
        assertEquals(3,after.insightCount());assertEquals(proof.protectedDigest(),after.protectedDigest());assertEquals(proof.usageCount()+(cold?0:3),after.usageCount());
        String afterHash=KanataDurableTxControl.sha256FileHex(file);if(cold){assertEquals(proof,after);assertEquals(beforeHash,afterHash);}else assertNotEquals(beforeHash,afterHash);
        assertEquals(head.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryRecurringPid",String.valueOf(Process.myPid()));marker.putString("ordinaryRecurringDb",afterHash);
        marker.putString("ordinaryRecurringCold",String.valueOf(cold));marker.putString("ordinaryRecurringDate",today);
        marker.putString("ordinaryRecurringProtectedDigest",after.protectedDigest());marker.putString("ordinaryRecurringUsageDigest",after.attemptsDigest());
        marker.putString("ordinaryRecurringCount",String.valueOf(after.insightCount()));marker.putString("ordinaryRecurringExact","true");
        marker.putString("ordinaryRecurringDispatchRefused",String.valueOf(!cold));
        marker.putString("ordinaryRecurringActualUi",String.valueOf(!cold));instr.sendStatus(0,marker);
    }

    private record AggregateInsightProof(String protectedDigest,String usageDigest,long usageCount,int insightCount){}
    private static AggregateInsightProof aggregateInsightProof(android.content.Context context,android.content.Context assets,
            KanataP7NativeLifeGrantRehearsal.Request request,String today,boolean sourceCheck)throws Exception{
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            return (AggregateInsightProof)session.backup((db,guard)->{
                guard.check();var party=KanataP7NativeLifeGrantRehearsal.participants(db,request);
                KanataP7NativeLifeGrantRehearsal.verifyProof(db,request,party,request.copyId());
                JSONObject catalog;
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
                var scopes=new java.util.LinkedHashMap<String,KanataP7NativeLifeBindingQuery.Scope>();
                for(String module:java.util.List.of("home","reports")){
                    var scope=KanataP7NativeLifeBindingQuery.readScope(db,catalog,module);scopes.put(module,scope);
                    assertEquals("ready",scope.status());assertTrue(scope.read());assertFalse(scope.remember());assertFalse(scope.share());
                    assertEquals("home".equals(module)?request.worldId():party.otherWorld(),scope.role().worldId());
                    assertEquals("home".equals(module)?party.a():party.otherActor(),scope.role().instanceId());
                    if(sourceCheck){
                        // Null context proves denied individual source branches
                        // do not open any file even though another role is granted.
                        if("home".equals(module)){
                            var no=KanataP7NativeRecurringLifeSource.readForAggregate(null,KanataP7NativeRecurringLifeSource.Module.TODO,db,catalog,guard,scope,false);
                            assertEquals("permission-required",no.status());assertNull(no.projection());assertEquals(scope.role(),no.scope().role());
                        }else{
                            var no=KanataP7NativeAdditionalLifeSource.readForAggregate(null,KanataP7NativeAdditionalLifeSource.Module.MOOD,db,catalog,guard,scope,false);
                            assertEquals("permission-required",no.status());assertNull(no.projection());assertEquals(scope.role(),no.scope().role());
                        }
                        var result=KanataP7NativeAggregateLifeInsight.prepare(context,db,catalog,guard,module);
                        assertEquals("ready",result.status());assertNotNull(result.plan());assertEquals(scope,result.plan().anchor());
                        var projected=result.plan().parts();
                        var wanted="home".equals(module)?java.util.List.of("mood","weight","savings","schedule"):java.util.List.of("todo");
                        assertEquals(wanted,projected.stream().map(KanataP7NativeAggregateLifeInsight.Part::module).collect(java.util.stream.Collectors.toList()));
                        for(var grant:result.plan().grants()){
                            assertEquals(scope.role(),grant.role());assertEquals(wanted.contains(grant.module()),grant.read());
                        }
                        for(var part:projected){
                            String raw=switch(part.module()){
                                case "mood","savings" -> supplementalLifeSource(part.module());
                                case "weight" -> syntheticWeightSource();
                                case "schedule","todo" -> recurringLifeFixture(part.module(),today);
                                default -> throw new IllegalStateException("P7_UNEXPECTED_MODULE");
                            };
                            assertEquals(KanataP7NativeLifeSource.digest(raw),part.rawDigest());assertTrue(part.boundedJson().length()<=5000);
                        }
                        var prompt=KanataP7NativeAggregateLifeInsight.prompt(result.plan());
                        var entries=new JSONObject((String)prompt.get(1).get("content")).getJSONArray("entries");
                        assertEquals(wanted.size(),entries.length());
                        for(int i=0;i<wanted.size();i++)assertEquals(wanted.get(i),entries.getJSONObject(i).getString("moduleId"));
                    }
                }
                var digest=java.security.MessageDigest.getInstance("SHA-256");int rows=0,bytes=0;
                for(String sql:java.util.List.of("SELECT * FROM messages ORDER BY world_id,id","SELECT * FROM memories ORDER BY world_id,id",
                    "SELECT * FROM memory_life_sources ORDER BY world_id,memory_id,grant_id","SELECT * FROM memory_links ORDER BY world_id,memory_id,target_memory_id",
                    "SELECT * FROM role_bindings ORDER BY scope","SELECT * FROM life_grants ORDER BY world_id,id","SELECT * FROM role_binding_state ORDER BY singleton",
                    "SELECT * FROM background_tasks ORDER BY world_id,id","SELECT * FROM worlds ORDER BY id","SELECT * FROM character_instances ORDER BY world_id,id",
                    "SELECT * FROM usage_events WHERE turn_id NOT LIKE 'life-home-%' AND turn_id NOT LIKE 'life-reports-%' ORDER BY world_id,id")){
                    digest.update(sql.getBytes(StandardCharsets.UTF_8));
                    try(var c=db.rawQuery(sql,new Object[0])){
                        while(c.moveToNext()){
                            assertTrue(++rows<=10000);var row=new org.json.JSONArray();for(int col=0;col<c.getColumnCount();col++)row.put(c.isNull(col)?JSONObject.NULL:c.getString(col));
                            byte[] value=row.toString().getBytes(StandardCharsets.UTF_8);bytes+=value.length;assertTrue(bytes<=4*1024*1024);
                            digest.update(java.nio.ByteBuffer.allocate(4).putInt(value.length).array());digest.update(value);
                        }
                    }
                }
                long total;try(var c=db.rawQuery("SELECT count(*) FROM usage_events",new Object[0])){assertTrue(c.moveToFirst());total=c.getLong(0);assertFalse(c.moveToNext());}
                var attempts=new org.json.JSONArray();var seen=new java.util.HashSet<String>();
                try(var c=db.rawQuery("SELECT id,turn_id,world_id,instance_id,conversation_id,status,model,official_provider,prompt_tokens,completion_tokens,cache_hit_tokens,purpose,error_code,estimated_output_tokens FROM usage_events WHERE turn_id LIKE 'life-home-%' OR turn_id LIKE 'life-reports-%' ORDER BY id",new Object[0])){
                    while(c.moveToNext()){
                        String turn=c.getString(1),module=turn.startsWith("life-home-")?"home":"reports";var scope=scopes.get(module);
                        assertTrue(seen.add(module+":"+c.getString(5)));assertTrue(turn.matches("life-"+module+"-[0-9a-f-]{36}"));assertTrue(c.getString(0).matches("attempt-[0-9a-f-]{36}"));
                        assertEquals(scope.role().worldId(),c.getString(2));assertEquals(scope.role().instanceId(),c.getString(3));assertEquals(scope.conversationId(),c.getString(4));
                        assertEquals("p7-offline-rehearsal",c.getString(6));assertEquals(0,c.getInt(7));assertTrue(c.isNull(10));assertEquals("life",c.getString(11));
                        if("failed".equals(c.getString(5))){
                            assertEquals("home",module);assertEquals("LIFE_PERMISSION_REVISED",c.getString(12));assertTrue(c.isNull(8));assertTrue(c.isNull(9));assertEquals(0L,c.getLong(13));
                        }else{
                            assertEquals("succeeded",c.getString(5));assertEquals("",c.getString(12));assertEquals(31L,c.getLong(8));assertEquals(9L,c.getLong(9));
                        }
                        var row=new org.json.JSONArray();for(int col=0;col<c.getColumnCount();col++)row.put(c.isNull(col)?JSONObject.NULL:c.getString(col));attempts.put(row);
                    }
                }
                assertTrue(attempts.length()==0||attempts.length()==3&&seen.equals(java.util.Set.of("home:failed","home:succeeded","reports:succeeded")));
                guard.check();return new AggregateInsightProof(KanataDurableTxControl.sha256Hex(digest.digest()),KanataDurableTxControl.sha256Hex(attempts.toString().getBytes(StandardCharsets.UTF_8)),total,attempts.length());
            });
        }finally{java.util.Arrays.fill(password,'\0');}
    }
    private static void assertStaleAggregateDispatchRefused(android.content.Context context,android.content.Context assets,String synthetic)throws Exception{
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        var prefs=context.getSharedPreferences("CapacitorStorage",android.content.Context.MODE_PRIVATE);
        String key="my_weight_records_data";assertTrue(synthetic.equals(prefs.getString(key,null)));
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            var admitted=(KanataP7NativeAggregateLifeInsight.Admission)session.backup((db,guard)->{
                try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    return KanataP7NativeAggregateLifeInsight.prepare(context,db,new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8)),guard,"home");
                }
            });
            assertEquals("ready",admitted.status());assertNotNull(admitted.plan());var plan=admitted.plan();
            var pending=new KanataP7NativeProviderAttempt.Attempt("attempt-"+java.util.UUID.randomUUID(),"p7-offline-rehearsal",false,1L,null,"json","pending","","",null,12L,0L);
            session.recordLifeCallRehearsal(new KanataP7NativeAggregateLifeInsight.Write(plan,null,pending,()->true));
            assertTrue(prefs.edit().putString(key,"[]").commit());
            try{
                assertEquals(Boolean.FALSE,session.backup((db,guard)->{
                    try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                        return KanataP7NativeAggregateLifeInsight.verifyDispatch(context,db,new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8)),guard,plan);
                    }
                }));
                var terminal=new KanataP7NativeProviderAttempt.Attempt(pending.id(),pending.model(),false,1L,2L,"json","failed","LIFE_PERMISSION_REVISED","",null,12L,0L);
                session.recordLifeCallRehearsal(new KanataP7NativeAggregateLifeInsight.Write(plan,pending,terminal,()->true));
            }finally{assertTrue(prefs.edit().putString(key,synthetic).commit());}
        }finally{java.util.Arrays.fill(password,'\0');}
    }
    @Test public void ordinaryNativeAggregateLifeInsightAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7AggregateCold"));String today=TodoRepository.today();
        if(cold)assertEquals(args.getString("p7AggregateDate"),today);
        var request=new KanataP7NativeLifeGrantRehearsal.Request(KanataP7NativeLifeGrantRehearsal.Stage.AGGREGATE,
            args.getString("p7LifeWorld"),args.getString("p7LifeGroup"),args.getString("p7LifeOtherSource"),args.getString("p7LifeFirstMemory"),
            args.getString("p7LifeSecondMemory"),args.getString("p7LifeCopy"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String beforeHash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7AggregateBeforeDb"),beforeHash);
        var prefs=context.getSharedPreferences("CapacitorStorage",android.content.Context.MODE_PRIVATE);
        var sources=java.util.Map.of("my_mood_records_data",supplementalLifeSource("mood"),"my_weight_records_data",syntheticWeightSource(),
            "my_debt_manager_data",supplementalLifeSource("savings"),"my_schedule_data_v2",recurringLifeFixture("schedule",today),"my_todo_data_v1",recurringLifeFixture("todo",today));
        if(!cold){
            for(String key:sources.keySet())assertFalse(prefs.contains(key));
            KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
            try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                assertNotNull(session);var result=session.lifeGrantRehearsal(request);
                assertEquals(Long.parseLong(args.getString("p7LifeRoleRevision"))+4,result.roleRevision());
            }finally{java.util.Arrays.fill(password,'\0');}
            var edit=prefs.edit();for(var source:sources.entrySet())edit.putString(source.getKey(),source.getValue());assertTrue(edit.commit());
        }else for(var source:sources.entrySet())assertTrue(source.getValue().equals(prefs.getString(source.getKey(),null)));
        var proof=aggregateInsightProof(context,assets,request,today,true);
        if(cold){assertEquals(3,proof.insightCount());assertEquals(args.getString("p7AggregateUsageDigest"),proof.usageDigest());assertEquals(args.getString("p7AggregateProtectedDigest"),proof.protectedDigest());}
        else{assertEquals(0,proof.insightCount());assertStaleAggregateDispatchRefused(context,assets,sources.get("my_weight_records_data"));}
        var prefsFile=new java.io.File(new java.io.File(context.getDataDir(),"shared_prefs"),"CapacitorStorage.xml");
        String prefsHash=KanataDurableTxControl.sha256FileHex(prefsFile);
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");clickControl(ui,"p7-native-chat-unlock");enterDialog("Synthetic-P7-ordinary-stage-4681");
            String insight=control("p7-native-aggregate-insight-result"),usage=control("p7-native-usage-summary");
            waitDom(ui,control("p7-native-life-inspect")+"&&!"+control("p7-native-life-inspect")+".disabled");assertEquals("false",eval(ui,"Boolean("+insight+")"));
            for(String module:java.util.List.of("home","reports")){
                selectReminderModule(ui,module);
                if(!cold){
                    clickControl(ui,"p7-native-aggregate-insight");waitDom(ui,insight+"&&"+insight+".dataset.status==='succeeded'&&"+insight+".dataset.recorded==='true'");
                    String body="home".equals(module)?"离线综合分析：4 个授权生活模块。仅回顾本次可见记录。":"离线综合分析：1 个授权生活模块。仅回顾本次可见记录。";
                    assertEquals("true",eval(ui,insight+".textContent.includes("+JSONObject.quote(body)+")"));
                }else{
                    clickControl(ui,"p7-native-life-inspect");waitDom(ui,control("p7-native-life-binding")+"&&"+control("p7-native-life-binding")+".dataset.status==='ready'");
                    assertEquals("false",eval(ui,"Boolean("+insight+")"));
                }
            }
            clickControl(ui,"p7-native-usage-inspect");waitDom(ui,usage+"&&"+usage+".dataset.count==="+JSONObject.quote(String.valueOf(proof.usageCount()+(cold?0:3))));
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,"!"+insight+"&&!"+usage);
        }
        assertEquals(prefsHash,KanataDurableTxControl.sha256FileHex(prefsFile));
        if(cold){var edit=prefs.edit();for(String key:sources.keySet())edit.remove(key);assertTrue(edit.commit());}
        var after=aggregateInsightProof(context,assets,request,today,!cold);
        assertEquals(3,after.insightCount());assertEquals(proof.protectedDigest(),after.protectedDigest());assertEquals(proof.usageCount()+(cold?0:3),after.usageCount());
        String afterHash=KanataDurableTxControl.sha256FileHex(file);
        if(cold){assertEquals(proof,after);assertEquals(beforeHash,afterHash);}else assertNotEquals(beforeHash,afterHash);
        assertEquals(head.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryAggregatePid",String.valueOf(Process.myPid()));marker.putString("ordinaryAggregateDb",afterHash);
        marker.putString("ordinaryAggregateCold",String.valueOf(cold));marker.putString("ordinaryAggregateDate",today);
        marker.putString("ordinaryAggregateProtectedDigest",after.protectedDigest());marker.putString("ordinaryAggregateUsageDigest",after.usageDigest());
        marker.putString("ordinaryAggregateCount",String.valueOf(after.insightCount()));marker.putString("ordinaryAggregateExact","true");
        marker.putString("ordinaryAggregateDispatchRefused",String.valueOf(!cold));marker.putString("ordinaryAggregateActualUi",String.valueOf(!cold));instr.sendStatus(0,marker);
    }

    private record RoleControlProof(String digest,String actorA,String actorB,long bindingRevision,long aGrantRevision,long bGrantRevision){}
    private static RoleControlProof roleControlProof(android.content.Context context,android.content.Context assets,
            KanataP7NativeLifeGrantRehearsal.Request request)throws Exception{
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            return (RoleControlProof)session.backup((db,guard)->{
                guard.check();
                var actors=KanataP7NativeLifeGrantRehearsal.participants(db,request);
                JSONObject catalog;try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                    catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                }
                var scope=KanataP7NativeLifeBindingQuery.readScope(db,catalog,"mood");
                assertEquals("ready",scope.status());assertEquals(request.worldId(),scope.role().worldId());assertEquals(actors.a(),scope.role().instanceId());
                assertTrue(scope.read());assertFalse(scope.remember());assertFalse(scope.share());
                long bRevision=0;try(var c=db.rawQuery("SELECT revision,can_read,can_remember,can_share FROM life_grants WHERE world_id=? AND instance_id=? AND module_id='mood'",
                        new Object[]{request.worldId(),actors.b()})){
                    if(c.moveToFirst()){bRevision=c.getLong(0);assertEquals(0,c.getInt(1));assertEquals(0,c.getInt(2));assertEquals(0,c.getInt(3));assertFalse(c.moveToNext());}
                }
                var digest=java.security.MessageDigest.getInstance("SHA-256");int rows=0,bytes=0;
                for(String sql:java.util.List.of("SELECT * FROM messages ORDER BY world_id,id","SELECT * FROM memories ORDER BY world_id,id",
                    "SELECT * FROM memory_life_sources ORDER BY world_id,memory_id,grant_id","SELECT * FROM memory_links ORDER BY world_id,memory_id,target_memory_id",
                    "SELECT * FROM role_bindings WHERE scope<>'mood' ORDER BY scope","SELECT * FROM life_grants WHERE NOT(world_id=? AND instance_id=? AND module_id='mood') ORDER BY world_id,id",
                    "SELECT * FROM worlds ORDER BY id","SELECT * FROM character_instances ORDER BY world_id,id","SELECT * FROM background_tasks ORDER BY world_id,id","SELECT * FROM usage_events ORDER BY world_id,id")){
                    digest.update(sql.getBytes(StandardCharsets.UTF_8));Object[] args=sql.contains("?")?new Object[]{request.worldId(),actors.b()}:new Object[0];
                    try(var c=db.rawQuery(sql,args)){
                        while(c.moveToNext()){
                            assertTrue(++rows<=10000);var row=new org.json.JSONArray();
                            for(int col=0;col<c.getColumnCount();col++)row.put(c.isNull(col)?JSONObject.NULL:c.getString(col));
                            byte[] value=row.toString().getBytes(StandardCharsets.UTF_8);bytes+=value.length;assertTrue(bytes<=4*1024*1024);
                            digest.update(java.nio.ByteBuffer.allocate(4).putInt(value.length).array());digest.update(value);
                        }
                    }
                }
                guard.check();return new RoleControlProof(KanataDurableTxControl.sha256Hex(digest.digest()),actors.a(),actors.b(),scope.bindingRevision(),scope.grantRevision(),bRevision);
            });
        }finally{java.util.Arrays.fill(password,'\0');}
    }
    private static void clickLifeRoleSelection(ActivityScenario<MainActivity> ui,String world,String actor)throws Exception{
        clickControl(ui,"p7-native-role-picker");
        String w="document.querySelector("+JSONObject.quote("[data-test=p7-native-life-role-world][data-id=\""+world+"\"]")+")";
        waitDom(ui,w+"&&!"+w+".disabled");eval(ui,w+".click()");
        String a="document.querySelector("+JSONObject.quote("[data-test=p7-native-life-role-actor][data-id=\""+actor+"\"]")+")";
        waitDom(ui,a+"&&!"+a+".disabled");eval(ui,a+".click()");
    }
    @Test public void ordinaryNativeRoleControlsUiAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7RoleControlsCold"));String world=args.getString("p7LifeWorld");
        var request=new KanataP7NativeLifeGrantRehearsal.Request(KanataP7NativeLifeGrantRehearsal.Stage.AGGREGATE,
            world,args.getString("p7LifeGroup"),args.getString("p7LifeOtherSource"),args.getString("p7LifeFirstMemory"),
            args.getString("p7LifeSecondMemory"),args.getString("p7LifeCopy"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String beforeHash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7RoleControlsBeforeDb"),beforeHash);
        var proof=roleControlProof(context,assets,request);
        if(cold){
            assertEquals(2L,proof.bGrantRevision());assertEquals(args.getString("p7RoleControlsDigest"),proof.digest());
            assertEquals(Long.parseLong(args.getString("p7RoleControlsRevision")),proof.bindingRevision());
        }else assertEquals(0L,proof.bGrantRevision());
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            clickControl(ui,"p7-native-chat-unlock");enterDialog("Synthetic-P7-ordinary-stage-4681");
            waitDom(ui,control("p7-native-life-inspect")+"&&!"+control("p7-native-life-inspect")+".disabled");
            selectReminderModule(ui,"mood");clickControl(ui,"p7-native-life-inspect");
            String binding=control("p7-native-life-binding"),read=control("p7-native-life-grant-read");
            waitDom(ui,binding+"&&"+binding+".dataset.status==='ready'&&"+binding+".dataset.instance==="+JSONObject.quote(proof.actorA()));
            if(!cold){
                clickControl(ui,"p7-native-role-none");waitDom(ui,binding+"&&"+binding+".dataset.status==='unselected'");
                clickLifeRoleSelection(ui,world,proof.actorB());
                waitDom(ui,binding+"&&"+binding+".dataset.status==='permission-required'&&"+binding+".dataset.instance==="+JSONObject.quote(proof.actorB()));
                waitDom(ui,read+"&&!"+read+".checked");clickControl(ui,"p7-native-life-grant-read");clickControl(ui,"p7-native-life-grant-save");
                waitDom(ui,binding+"&&"+binding+".dataset.status==='ready'&&"+binding+".dataset.instance==="+JSONObject.quote(proof.actorB()));
                waitDom(ui,read+"&&"+read+".checked");clickControl(ui,"p7-native-life-grant-read");clickControl(ui,"p7-native-life-grant-save");
                waitDom(ui,binding+"&&"+binding+".dataset.status==='permission-required'");
                clickLifeRoleSelection(ui,world,proof.actorA());
                waitDom(ui,binding+"&&"+binding+".dataset.status==='ready'&&"+binding+".dataset.instance==="+JSONObject.quote(proof.actorA()));
            }
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,"!"+binding+"&&!"+read);
        }
        var after=roleControlProof(context,assets,request);
        assertEquals(proof.digest(),after.digest());assertEquals(proof.aGrantRevision(),after.aGrantRevision());assertEquals(2L,after.bGrantRevision());
        assertEquals(proof.bindingRevision()+(cold?0:3),after.bindingRevision());
        String afterHash=KanataDurableTxControl.sha256FileHex(file);
        if(cold){assertEquals(proof,after);assertEquals(beforeHash,afterHash);}else assertNotEquals(beforeHash,afterHash);
        assertEquals(head.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryRoleControlsPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryRoleControlsDb",afterHash);marker.putString("ordinaryRoleControlsCold",String.valueOf(cold));
        marker.putString("ordinaryRoleControlsDigest",after.digest());marker.putString("ordinaryRoleControlsRevision",String.valueOf(after.bindingRevision()));
        marker.putString("ordinaryRoleControlsExact","true");marker.putString("ordinaryRoleControlsActualUi",String.valueOf(!cold));instr.sendStatus(0,marker);
    }

    // A real persisted pending receipt followed by a role-authorization ABA
    // change on the disposable signed native database. This directly exercises
    // the same worker operations as the renderer, not a live provider.
    @Test public void ordinaryNativeReminderDispatchRevocationAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7ReminderDispatchCold"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String beforeHash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7ReminderDispatchBeforeDb"),beforeHash);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        String attempt=args.getString("p7ReminderDispatchAttempt"),turn=args.getString("p7ReminderDispatchTurn");long bindingRevision;
        String digest;
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            final JSONObject catalog;
            try(var input=context.getAssets().open("kanata-sqlite-catalog.json")){
                catalog=new JSONObject(new String(input.readAllBytes(),StandardCharsets.UTF_8));
            }
            var admitted=(KanataP7NativeRoleReminder.Admission)session.backup((db,guard)->KanataP7NativeRoleReminder.prepare(db,catalog,guard,"mood"));
            assertEquals("ready",admitted.status());assertNotNull(admitted.plan());
            var plan=admitted.plan();var role=plan.scope().role();
            assertTrue(plan.scope().read());assertFalse(plan.scope().remember());assertFalse(plan.scope().share());
            if(!cold){
                var pending=new KanataP7NativeProviderAttempt.Attempt("attempt-"+java.util.UUID.randomUUID(),"p7-offline-rehearsal",false,1L,null,
                        "json","pending","","",null,12L,0L);
                attempt=pending.id();turn=plan.turnId();
                session.recordLifeCallRehearsal(new KanataP7NativeRoleReminder.Write(plan,null,pending,()->true));
                var revoke=KanataP7NativeChatCommand.parse(java.util.Map.of("type","setLifeBinding","moduleId","mood",
                    "bindingRevision",plan.scope().bindingRevision(),"selection","none"));
                session.executeScopedWriteRehearsal(assets,new KanataP7NativeRoleControls.Write(revoke,()->true));
                assertEquals(Boolean.FALSE,session.backup((db,guard)->KanataP7NativeRoleReminder.verifyDispatch(db,catalog,guard,plan)));
                var failed=new KanataP7NativeProviderAttempt.Attempt(pending.id(),pending.model(),false,1L,2L,
                    "json","failed","LIFE_PERMISSION_REVISED","",null,12L,0L);
                session.recordLifeCallRehearsal(new KanataP7NativeRoleReminder.Write(plan,pending,failed,()->true));
                try{session.backup((db,guard)->KanataP7NativeRoleReminder.finish(db,catalog,guard,plan,"2"));fail("Revoked reminder finalized");}
                catch(IllegalStateException expected){assertEquals("P7_ROLE_REMINDER_REFUSED",expected.getMessage());}
                var restore=KanataP7NativeChatCommand.parse(java.util.Map.of("type","setLifeBinding","moduleId","mood",
                    "bindingRevision",plan.scope().bindingRevision()+1,"selection","actor","worldId",role.worldId(),"instanceId",role.instanceId()));
                session.executeScopedWriteRehearsal(assets,new KanataP7NativeRoleControls.Write(restore,()->true));
                assertEquals(Boolean.FALSE,session.backup((db,guard)->KanataP7NativeRoleReminder.verifyDispatch(db,catalog,guard,plan)));
            }
            final String exactAttempt=attempt,exactTurn=turn;
            var restored=(KanataP7NativeLifeBindingQuery.Scope)session.backup((db,guard)->{
                var value=KanataP7NativeLifeBindingQuery.readScope(db,catalog,"mood");guard.check();return value;
            });
            assertEquals("ready",restored.status());assertEquals(role,restored.role());assertTrue(restored.read());
            assertEquals(plan.scope().grantRevision(),restored.grantRevision());
            bindingRevision=restored.bindingRevision();
            assertEquals(cold?Long.parseLong(args.getString("p7ReminderDispatchRevision")):plan.scope().bindingRevision()+2,bindingRevision);
            digest=(String)session.backup((db,guard)->{
                try(var row=db.rawQuery("SELECT id,turn_id,world_id,instance_id,conversation_id,status,model,official_provider,prompt_tokens,completion_tokens,cache_hit_tokens,purpose,error_code,finish_reason,estimated_output_tokens FROM usage_events WHERE id=? AND turn_id=?",
                        new Object[]{exactAttempt,exactTurn})){
                    assertTrue(row.moveToFirst());assertEquals(exactAttempt,row.getString(0));assertEquals(exactTurn,row.getString(1));
                    assertEquals(role.worldId(),row.getString(2));assertEquals(role.instanceId(),row.getString(3));assertEquals(restored.conversationId(),row.getString(4));
                    assertEquals("failed",row.getString(5));assertEquals("p7-offline-rehearsal",row.getString(6));assertEquals(0,row.getInt(7));
                    assertTrue(row.isNull(8));assertTrue(row.isNull(9));assertTrue(row.isNull(10));assertEquals("life",row.getString(11));
                    assertEquals("LIFE_PERMISSION_REVISED",row.getString(12));assertEquals("",row.getString(13));assertEquals(0L,row.getLong(14));
                    var values=new org.json.JSONArray();for(int col=0;col<row.getColumnCount();col++)values.put(row.isNull(col)?JSONObject.NULL:row.getString(col));
                    assertFalse(row.moveToNext());guard.check();return KanataDurableTxControl.sha256Hex(values.toString().getBytes(StandardCharsets.UTF_8));
                }
            });
        }finally{java.util.Arrays.fill(password,'\0');}
        String afterHash=KanataDurableTxControl.sha256FileHex(file);
        if(cold){assertEquals(beforeHash,afterHash);assertEquals(args.getString("p7ReminderDispatchDigest"),digest);}
        else assertNotEquals(beforeHash,afterHash);
        assertEquals(head.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryReminderDispatchPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryReminderDispatchDb",afterHash);marker.putString("ordinaryReminderDispatchCold",String.valueOf(cold));
        marker.putString("ordinaryReminderDispatchAttempt",attempt);marker.putString("ordinaryReminderDispatchTurn",turn);
        marker.putString("ordinaryReminderDispatchRevision",String.valueOf(bindingRevision));marker.putString("ordinaryReminderDispatchDigest",digest);
        marker.putString("ordinaryReminderDispatchExact","true");instr.sendStatus(0,marker);
    }

    @Test public void ordinaryNativeActivityProjectionAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        var stage=KanataP7NativeActivityRehearsal.Stage.valueOf(args.getString("p7ActivityStage").toUpperCase(java.util.Locale.ROOT).replace('-','_'));
        String world=args.getString("p7ActivityWorld"),group=args.getString("p7ActivityGroup"),otherSource=args.getString("p7ActivityOtherSource"),channel=args.getString("p7ActivityChannel");
        var proof=stage==KanataP7NativeActivityRehearsal.Stage.SEED?null:new KanataP7NativeActivityRehearsal.Proof(
                args.getString("p7ActivityPublic"),args.getString("p7ActivityMember"),args.getString("p7ActivityHidden"),
                args.getString("p7ActivityScene"),args.getString("p7ActivityMessage"),args.getString("p7ActivityConversation"));
        var request=new KanataP7NativeActivityRehearsal.Request(stage,world,group,otherSource,channel,proof);
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7ActivityBeforeDb"),hash);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        KanataP7NativeActivityRehearsal.Receipt result;
        try{
            if(stage==KanataP7NativeActivityRehearsal.Stage.SEED){
                try(var denied=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                    assertNotNull(denied);
                    try{
                        denied.activityRehearsal(new KanataP7NativeActivityRehearsal.Request(stage,world,"wrong-group",otherSource,channel,null));
                        fail("Unknown group was admitted");
                    }catch(IllegalStateException expected){assertEquals("P7_ACTIVITY_NATIVE_REFUSED",expected.getMessage());}
                }
                assertEquals(hash,KanataDurableTxControl.sha256FileHex(file));
            }
            try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                assertNotNull(session);
                var participants=(KanataP7NativeActivityRehearsal.Participants)session.backup((db,guard)->{
                    guard.check();return KanataP7NativeActivityRehearsal.participants(db,request);
                });
                var unchanged=(String)session.backup((db,guard)->{
                    guard.check();return KanataP7NativeActivityRehearsal.unchangedDigest(db,participants);
                });
                if(proof!=null)assertEquals(args.getString("p7ActivityUnchanged"),unchanged);
                result=session.activityRehearsal(request);
                if(proof!=null)assertEquals(proof,result.proof());
                assertEquals(unchanged,result.unchanged());
                session.backup((db,guard)->{
                    // Exercise the same signed native query adapter, not an additional
                    // duplicate event model. Each phase includes actual SQLite reads.
                    try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                        var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                        for(String mode:java.util.List.of("ordinary","god")){
                            var page=KanataP7NativeWorldActivityViewSql.execute(db,catalog,guard,
                                KanataP7NativeChatCommand.parse(java.util.Map.of("type","listWorldActivity","worldId",world,"mode",mode)));
                            var entries=(java.util.List<?>)page.get("entries");
                            var ids=new java.util.HashSet<String>();
                            for(Object raw:entries){
                                var row=(java.util.Map<?,?>)raw;ids.add((String)row.get("id"));
                                if(mode.equals("ordinary")){assertEquals(false,row.get("privateScene"));assertEquals(false,row.get("groupScene"));}
                            }
                            assertTrue(ids.contains(result.proof().publicId()));assertTrue(ids.contains(result.proof().memberId()));
                            assertEquals(mode.equals("god"),ids.contains(result.proof().hiddenId()));
                        }
                        String type=request.channel().equals("private")?"inspectPrivateActivityScene":"inspectGroupActivityLink";
                        var command=KanataP7NativeChatCommand.parse(java.util.Map.of("type",type,"worldId",world,"mode","god","eventId",result.proof().sceneId()));
                        if(request.deleted())assertThrows(IllegalStateException.class,()->KanataP7NativeWorldActivityViewSql.execute(db,catalog,guard,command));
                        else{
                            var data=KanataP7NativeWorldActivityViewSql.execute(db,catalog,guard,command);
                            assertEquals(result.proof().sceneId(),data.get("eventId"));
                            if(request.channel().equals("private"))assertEquals(2,((java.util.List<?>)data.get("entries")).size());
                            else assertEquals(result.proof().conversationId(),data.get("conversationId"));
                        }
                    }
                    guard.check();KanataP7NativeActivityRehearsal.verifyProof(db,request,participants,result.proof(),request.deleted());
                    assertEquals(unchanged,KanataP7NativeActivityRehearsal.unchangedDigest(db,participants));
                    guard.check();return true;
                });
            }
        }finally{java.util.Arrays.fill(password,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if(request.writing())assertNotEquals(hash,after);else assertEquals(hash,after);
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();
        marker.putString("ordinaryActivityPid",String.valueOf(Process.myPid()));marker.putString("ordinaryActivityDb",after);
        marker.putString("ordinaryActivityStage",request.stageName());marker.putString("ordinaryActivityChannel",request.channel());marker.putString("ordinaryActivityUnchanged",result.unchanged());
        marker.putString("ordinaryActivityPublic",result.proof().publicId());marker.putString("ordinaryActivityMember",result.proof().memberId());
        marker.putString("ordinaryActivityHidden",result.proof().hiddenId());marker.putString("ordinaryActivityScene",result.proof().sceneId());
        marker.putString("ordinaryActivityMessage",result.proof().messageId());marker.putString("ordinaryActivityConversation",result.proof().conversationId());
        marker.putString("ordinaryActivityProjectionAndDeletion","true");marker.putString("ordinaryWorldActivityNativeQueryVerified","true");
        marker.putString("ordinaryActivityUsageCount",String.valueOf(result.usageCount()));instr.sendStatus(0,marker);
    }

    private static void verifyInstallationUsageParser(android.content.Context context)throws Exception{
        var pending=new JSONObject().put("sequence",3).put("nonce","12345678-1234-1234-1234-123456789abc")
            .put("source","connection").put("model","deepseek-v4-flash").put("officialProvider",true)
            .put("startedAt",100).put("transport","json").put("estimatedInputTokens",7);
        var terminal=new JSONObject().put("source","legacy").put("status","succeeded").put("tier","flash")
            .put("measured",true).put("count",2).put("input",10).put("output",4).put("cacheHits",1);
        String raw=new JSONObject().put("version",1).put("priceVersion","deepseek-cny-20261028-range-v1")
            .put("sequence",3).put("pending",new org.json.JSONArray().put(pending))
            .put("groups",new org.json.JSONArray().put(terminal)).toString();
        String escaped=android.text.TextUtils.htmlEncode(raw);
        String xml="<map><string name=\"unrelated\">not-in-ledger</string>"+
            "<string name=\"my_ai_installation_usage_v1\">"+escaped+"</string></map>";
        var actual=KanataP7NativeInstallationUsage.extractLedger(new java.io.ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        assertEquals(raw,actual);
        var groups=KanataP7NativeInstallationUsage.decodeLedger(KanataP7NativeInstallationUsage.strictLedger(actual));
        // Real Android file descriptor and no-follow inventory exercise in
        // a disposable cache directory, never the live preference file.
        var dir=new java.io.File(context.getCacheDir(),"p7-installation-ledger-"+java.util.UUID.randomUUID());
        assertTrue(dir.mkdir());
        var file=new java.io.File(dir,"CapacitorStorage.xml");var backup=new java.io.File(dir,"CapacitorStorage.xml.bak");var next=new java.io.File(dir,"CapacitorStorage.xml.new");
        try{
            assertNull(KanataP7NativeInstallationUsage.readPinnedXml(dir));
            try(var out=new java.io.FileOutputStream(file)){out.write(xml.getBytes(StandardCharsets.UTF_8));out.getFD().sync();}
            assertEquals(raw,KanataP7NativeInstallationUsage.readPinnedXml(dir));
            String before=KanataDurableTxControl.sha256FileHex(file);
            assertTrue(backup.createNewFile());
            try{KanataP7NativeInstallationUsage.readPinnedXml(dir);fail("Ambiguous backup admitted");}
            catch(IllegalStateException expected){}
            assertTrue(backup.exists());assertEquals(before,KanataDurableTxControl.sha256FileHex(file));assertTrue(backup.delete());
            assertTrue(next.createNewFile());
            try{KanataP7NativeInstallationUsage.readPinnedXml(dir);fail("Ambiguous new file admitted");}
            catch(IllegalStateException expected){}
            assertTrue(next.exists());assertEquals(before,KanataDurableTxControl.sha256FileHex(file));
        }finally{
            if(next.exists())assertTrue(next.delete());if(backup.exists())assertTrue(backup.delete());
            if(file.exists())assertTrue(file.delete());assertTrue(dir.delete());
        }
        assertEquals(2,groups.size());
        assertEquals("legacy",groups.get(0).get("source"));assertEquals(2L,groups.get(0).get("count"));
        assertEquals("connection",groups.get(1).get("source"));assertEquals("pending",groups.get(1).get("status"));
        assertEquals(7L,groups.get(1).get("input"));assertFalse(groups.toString().contains("12345678"));
        assertFalse(groups.toString().contains("deepseek-v4-flash"));assertFalse(groups.toString().contains("not-in-ledger"));
        for(String malformed:java.util.List.of("{\"version\":1,\"version\":1}","{\"version\":1.0}","{} trailing")){
            try{KanataP7NativeInstallationUsage.strictLedger(malformed);fail("Malformed ledger JSON admitted");}
            catch(IllegalStateException|java.io.IOException expected){}
        }
        try{KanataP7NativeInstallationUsage.decodeLedger(KanataP7NativeInstallationUsage.strictLedger(raw.replace("\"sequence\":3","\"sequence\":4")));fail("Inconsistent ledger admitted");}
        catch(IllegalStateException expected){}
        String duplicate=xml.replace("</map>","<string name=\"my_ai_installation_usage_v1\">"+escaped+"</string></map>");
        try{KanataP7NativeInstallationUsage.extractLedger(new java.io.ByteArrayInputStream(duplicate.getBytes(StandardCharsets.UTF_8)));fail("Duplicate ledger admitted");}
        catch(IllegalStateException expected){}
    }

    private static String syntheticWeightSource()throws Exception{
        var array=new org.json.JSONArray();
        // Oldest to newest; source carries unrelated
        // fields and a bounded note, but only approved scalar values project.
        for(int i=1;i<=24;i++){
            array.put(new JSONObject().put("id","fixture-"+String.format(java.util.Locale.ROOT,"%02d",i))
                .put("date","2026-12-"+String.format(java.util.Locale.ROOT,"%02d",i)).put("time","08:00")
                .put("weight",70+i/10.0).put("note",i==24?"x".repeat(419)+"🙂":"synthetic")
                .put("unrelated",new JSONObject().put("secret","SYNTHETIC-NOT-A-PROJECTED-FIELD")));
        }
        return array.toString();
    }
    private static void verifyWeightSourceParser()throws Exception{
        String raw=syntheticWeightSource();
        var parsed=KanataP7NativeLifeSource.projectWeight(raw);
        assertEquals(14,parsed.rows().size());assertEquals("fixture-24",parsed.rows().get(0).id());
        assertEquals("fixture-11",parsed.rows().get(13).id());assertEquals(419,parsed.rows().get(0).note().length());
        assertFalse(parsed.projected().toString().contains("SYNTHETIC-NOT-A-PROJECTED-FIELD"));
        assertFalse(parsed.toString().contains("fixture-24"));
        assertNotEquals(KanataP7NativeLifeSource.projectWeight(null).sourceDigest(),KanataP7NativeLifeSource.projectWeight("[]").sourceDigest());
        String escaped=android.text.TextUtils.htmlEncode(raw);
        String xml="<map><string name=\"my_ai_installation_usage_v1\">not-a-weight-record</string>"
            +"<string name=\"my_weight_records_data\">"+escaped+"</string></map>";
        assertEquals(raw,KanataP7NativeInstallationUsage.extractWeight(new java.io.ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))));
        String duplicate=xml.replace("</map>","<string name=\"my_weight_records_data\">[]</string></map>");
        try{KanataP7NativeInstallationUsage.extractWeight(new java.io.ByteArrayInputStream(duplicate.getBytes(StandardCharsets.UTF_8)));fail("Duplicate source admitted");}
        catch(IllegalStateException expected){}
        for(String malformed:java.util.List.of(raw+" trailing",raw.replace("2026-12-24","2026-02-30"),
            raw.replace("fixture-24","fixture-23"),"[{\"id\":\"a\",\"date\":\"2026-12-01\",\"weight\":null}]",
            "[{\"id\":\"a\",\"id\":\"b\",\"date\":\"2026-12-01\",\"weight\":70}]")){
            try{KanataP7NativeLifeSource.projectWeight(malformed);fail("Malformed source admitted");}
            catch(IllegalStateException|java.io.IOException expected){}
        }
    }

    @Test public void ordinaryNativeLifeGrantAndBindingCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String world=args.getString("p7LifeWorld"),group=args.getString("p7LifeGroup"),otherSource=args.getString("p7LifeOtherSource");
        boolean cold="true".equals(args.getString("p7LifeCold")),revoke="true".equals(args.getString("p7LifeRevoke"));
        String first=!cold&&!revoke?"p7-life-first-"+java.util.UUID.randomUUID():args.getString("p7LifeFirstMemory");
        String second=!cold&&!revoke?"p7-life-second-"+java.util.UUID.randomUUID():args.getString("p7LifeSecondMemory");
        String copy=cold&&revoke?args.getString("p7LifeCopy"):null;
        var stage=revoke?KanataP7NativeLifeGrantRehearsal.Stage.REVOKE:KanataP7NativeLifeGrantRehearsal.Stage.GRANT;
        var request=new KanataP7NativeLifeGrantRehearsal.Request(stage,world,group,otherSource,first,second);
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7LifeBeforeDb"),hash);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        KanataP7NativeLifeGrantRehearsal.Receipt result;String unchanged;
        var inspected=new java.util.LinkedHashMap<String,java.util.Map<?,?>>();
        var observedUsage=new java.util.LinkedHashMap<String,Long>();
        // Bounded unrelated synthetic preference values and a complete local
        // ledger are parsed without returning the receipt nonce or model.
        String weightFingerprint="none";
        if(!cold&&!revoke){verifyInstallationUsageParser(context);verifyWeightSourceParser();}
        try{
            if(!cold&&!revoke){
                try(var denied=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                    assertNotNull(denied);
                    try{
                        denied.lifeGrantRehearsal(new KanataP7NativeLifeGrantRehearsal.Request(stage,world,"wrong-group",otherSource,first,second));
                        fail("Unknown group was admitted");
                    }catch(IllegalStateException expected){assertEquals("P7_LIFE_GRANT_NATIVE_REFUSED",expected.getMessage());}
                }
                assertEquals(hash,KanataDurableTxControl.sha256FileHex(file));
            }
            try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                assertNotNull(session);
                var participants=(KanataP7NativeLifeGrantRehearsal.Participants)session.backup((db,guard)->{
                    guard.check();return KanataP7NativeLifeGrantRehearsal.participants(db,request);
                });
                unchanged=(String)session.backup((db,guard)->{
                    guard.check();return KanataP7NativeLifeGrantRehearsal.unchangedDigest(db,request,participants);
                });
                if(cold||revoke)assertEquals(args.getString("p7LifeUnchanged"),unchanged);
                if(!cold){
                    if(!revoke){
                        // Unauthorized module must not even open the preference
                        // source (null Context is intentional for this negative).
                        var deniedWeight=(KanataP7NativeLifeSource.WeightAdmission)session.backup((db,guard)->{
                            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                                var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                                return KanataP7NativeLifeSource.readWeight(null,db,catalog,guard);
                            }
                        });
                        assertNotEquals("ready",deniedWeight.status());assertNull(deniedWeight.projection());
                    }
                    result=session.lifeGrantRehearsal(request);
                    copy=result.copyId();
                }else{
                    final String selectedCopy=copy;
                    result=(KanataP7NativeLifeGrantRehearsal.Receipt)session.backup((db,guard)->{
                        guard.check();return KanataP7NativeLifeGrantRehearsal.verifyProof(db,request,participants,selectedCopy);
                    });
                }
                final String expectedCopy=copy;final var expected=result;final String digest=unchanged;
                session.backup((db,guard)->{
                    assertEquals(expected,KanataP7NativeLifeGrantRehearsal.verifyProof(db,request,participants,expectedCopy));
                    assertEquals(digest,KanataP7NativeLifeGrantRehearsal.unchangedDigest(db,request,participants));
                    guard.check();return true;
                });
                // Exercise the same real read-only native command used by the
                // visible UI. Independently compare to the known fixture
                // selections, including inheritance and an explicit null.
                String inspectionHash=KanataDurableTxControl.sha256FileHex(file);
                for(String module:java.util.List.of("home","mood","reports","todo")){
                    var command=KanataP7NativeChatCommand.parse(java.util.Map.of("type","inspectLifeBinding","moduleId",module));
                    var answer=(java.util.Map<?,?>)session.execute(command);
                    assertEquals("OK",answer.get("state"));
                    var projection=(java.util.Map<?,?>)answer.get("data");
                    assertEquals(module,projection.get("moduleId"));
                    assertEquals(result.roleRevision(),((Number)projection.get("bindingRevision")).longValue());
                    assertEquals("home".equals(module)?"global":"module",projection.get("source"));
                    if("reports".equals(module)){
                        assertEquals("unselected",projection.get("status"));assertFalse(projection.containsKey("role"));
                    }else{
                        var actor=(java.util.Map<?,?>)projection.get("role");assertNotNull(actor);
                        assertEquals("mood".equals(module)?participants.otherWorld():world,actor.get("worldId"));
                        assertEquals("mood".equals(module)?participants.otherActor():"todo".equals(module)?participants.b():participants.a(),actor.get("instanceId"));
                        assertTrue(java.util.Set.of("ready","permission-required").contains(projection.get("status")));
                        if("todo".equals(module)){
                            assertEquals("ready",projection.get("status"));assertEquals(true,projection.get("read"));
                            assertEquals(true,projection.get("remember"));assertEquals(true,projection.get("share"));
                        }
                        assertEquals(java.util.Set.of("bindingRevision","grantRevision","moduleId","read","remember","role","share","source","status"),projection.keySet());
                    }
                    inspected.put(module,projection);
                }
                // The disposable ordinary App uses the exact CE preference
                // source, not an injected repository. Preserve the synthetic
                // source across two independent PIDs; only create an absent
                // test key, never replace an existing record.
                if(!revoke){
                    var prefs=context.getSharedPreferences("CapacitorStorage",android.content.Context.MODE_PRIVATE);
                    String weightKey="my_weight_records_data",synthetic=syntheticWeightSource();
                    if(!cold){
                        assertFalse(prefs.contains(weightKey));
                        assertTrue(prefs.edit().putString(weightKey,synthetic).commit());
                    }else assertTrue(synthetic.equals(prefs.getString(weightKey,null)));
                    var prefsFile=new java.io.File(new java.io.File(context.getDataDir(),"shared_prefs"),"CapacitorStorage.xml");
                    String prefsHash=KanataDurableTxControl.sha256FileHex(prefsFile);
                    try{
                        var weight=(KanataP7NativeLifeSource.WeightAdmission)session.backup((db,guard)->{
                            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                                var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                                return KanataP7NativeLifeSource.readWeight(context,db,catalog,guard);
                            }
                        });
                        assertEquals("ready",weight.status());assertEquals(world,weight.scope().role().worldId());
                        assertEquals(participants.a(),weight.scope().role().instanceId());assertTrue(weight.scope().read());
                        assertFalse(weight.scope().remember());assertFalse(weight.scope().share());
                        assertEquals(KanataP7NativeLifeSource.projectWeight(synthetic),weight.projection());
                        assertEquals(prefsHash,KanataDurableTxControl.sha256FileHex(prefsFile));
                        weightFingerprint=weight.projection().sourceDigest();
                        if(cold)assertEquals(args.getString("p7LifeWeightFingerprint"),weightFingerprint);
                    }finally{
                        if(cold)assertTrue(prefs.edit().remove(weightKey).commit());
                    }
                }
                // Same fixed native command/UI backing the recorded AI totals.
                // Compare compact grouped totals to an independent scalar query
                // over all actual attempt rows; no per-event data crosses the UI.
                var usageReply=(java.util.Map<?,?>)session.execute(KanataP7NativeChatCommand.parse(java.util.Map.of("type","inspectUsageTotals")));
                assertEquals("OK",usageReply.get("state"));
                var usageData=(java.util.Map<?,?>)usageReply.get("data");
                assertEquals("deepseek-cny-20261028-range-v1",usageData.get("priceVersion"));
                var groups=(java.util.List<?>)usageData.get("groups");assertTrue(groups.size()<=252);
                // No non-role requests were made by this disposable native
                // rehearsal fixture. An actual valid missing key is distinct
                // from an unreadable/ambiguous preference inventory.
                var install=(java.util.Map<?,?>)usageData.get("installation");
                assertEquals("AVAILABLE",install.get("state"));
                assertEquals("deepseek-cny-20261028-range-v1",install.get("priceVersion"));
                assertEquals(java.util.List.of(),install.get("groups"));
                long count=0,measured=0,estimated=0,pending=0,actualIn=0,actualOut=0,estimatedIn=0,estimatedOut=0;
                for(var item:groups){
                    var row=(java.util.Map<?,?>)item;
                    assertEquals(java.util.Set.of("purpose","status","tier","measured","count","input","output","cacheHits"),row.keySet());
                    long n=((Number)row.get("count")).longValue(),in=((Number)row.get("input")).longValue(),out=((Number)row.get("output")).longValue();
                    count+=n;if("pending".equals(row.get("status")))pending+=n;
                    if(Boolean.TRUE.equals(row.get("measured"))){measured+=n;actualIn+=in;actualOut+=out;}
                    else{estimated+=n;estimatedIn+=in;estimatedOut+=out;}
                }
                var actual=java.util.Map.of("count",count,"measured",measured,"estimated",estimated,"pending",pending,
                    "actualIn",actualIn,"actualOut",actualOut,"estimatedIn",estimatedIn,"estimatedOut",estimatedOut);
                var oracle=(java.util.Map<?,?>)session.backup((db,guard)->{
                    guard.check();
                    try(var row=db.rawQuery("SELECT count(*),count(prompt_tokens),count(*)-count(prompt_tokens),coalesce(sum(status='pending'),0),coalesce(sum(prompt_tokens),0),coalesce(sum(completion_tokens),0),coalesce(sum(CASE WHEN prompt_tokens IS NULL THEN estimated_input_tokens ELSE 0 END),0),coalesce(sum(CASE WHEN prompt_tokens IS NULL THEN estimated_output_tokens ELSE 0 END),0) FROM usage_events",new Object[0])){
                        assertTrue(row.moveToFirst());
                        var answer=java.util.Map.of("count",row.getLong(0),"measured",row.getLong(1),"estimated",row.getLong(2),"pending",row.getLong(3),
                            "actualIn",row.getLong(4),"actualOut",row.getLong(5),"estimatedIn",row.getLong(6),"estimatedOut",row.getLong(7));
                        assertFalse(row.moveToNext());guard.check();return answer;
                    }
                });
                assertEquals(oracle,actual);assertTrue(count>0);observedUsage.putAll(actual);
                assertEquals(inspectionHash,KanataDurableTxControl.sha256FileHex(file));
                if(cold||revoke){
                    assertEquals(args.getString("p7LifeGrantId"),result.grantId());
                    assertEquals(Long.parseLong(args.getString("p7LifeRoleRevision")),result.roleRevision());
                    assertEquals(Long.parseLong(args.getString("p7LifeGrantRevision"))+(revoke&&!cold?2:0),result.grantRevision());
                }
            }
        }finally{java.util.Arrays.fill(password,'\0');}
        String beforeUi=KanataDurableTxControl.sha256FileHex(file);
        if(cold){
            // A distinct authenticated WebView session in this already-cold
            // process proves the actual UI/Capacitor command and exact role
            // selection, not only an instrumentation-private reader.
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                waitDom(ui,control("p7-native-chat-unlock"));
                assertEquals("false",eval(ui,"Boolean("+control("p7-native-life-binding")+")"));
                clickControl(ui,"p7-native-chat-unlock");enterDialog("Synthetic-P7-ordinary-stage-4681");
                waitDom(ui,control("p7-native-life-inspect")+"&&!"+control("p7-native-life-inspect")+".disabled");
                for(var expected:inspected.entrySet()){
                    String proof=control("p7-native-life-binding");
                    selectReminderModule(ui,expected.getKey());
                    clickControl(ui,"p7-native-life-inspect");
                    var data=expected.getValue();
                    waitDom(ui,proof+"&&"+proof+".dataset.status==="+JSONObject.quote((String)data.get("status"))+
                        "&&"+proof+".dataset.source==="+JSONObject.quote((String)data.get("source"))+
                        "&&"+proof+".dataset.revision==="+JSONObject.quote(String.valueOf(data.get("bindingRevision"))));
                    if(data.containsKey("role")){
                        var role=(java.util.Map<?,?>)data.get("role");
                        assertEquals("true",eval(ui,proof+".dataset.world==="+JSONObject.quote((String)role.get("worldId"))+
                            "&&"+proof+".dataset.instance==="+JSONObject.quote((String)role.get("instanceId"))));
                    }else assertEquals("true",eval(ui,"!"+proof+".hasAttribute('data-world')&&!"+proof+".hasAttribute('data-instance')"));
                }
                clickControl(ui,"p7-native-usage-inspect");
                String usage=control("p7-native-usage-summary");
                waitDom(ui,usage+"&&"+usage+".dataset.count==="+JSONObject.quote(String.valueOf(observedUsage.get("count")))+
                    "&&"+usage+".dataset.measured==="+JSONObject.quote(String.valueOf(observedUsage.get("measured")))+
                    "&&"+usage+".dataset.estimated==="+JSONObject.quote(String.valueOf(observedUsage.get("estimated")))+
                    "&&"+usage+".dataset.pending==="+JSONObject.quote(String.valueOf(observedUsage.get("pending"))));
                String combined=control("p7-native-usage-combined");
                waitDom(ui,usage+".dataset.installationState==='available'&&"+combined+"&&"+combined+".dataset.count==="+
                    JSONObject.quote(String.valueOf(observedUsage.get("count"))));
                clickControl(ui,"p7-native-chat-lock");waitDom(ui,"!"+control("p7-native-life-binding")+"&&!"+usage+"&&!"+combined);
            }
        }
        String after=KanataDurableTxControl.sha256FileHex(file);
        assertEquals(beforeUi,after);
        if(cold)assertEquals(hash,after);else assertNotEquals(hash,after);
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();
        marker.putString("ordinaryLifePid",String.valueOf(Process.myPid()));marker.putString("ordinaryLifeDb",after);
        marker.putString("ordinaryLifeCold",String.valueOf(cold));marker.putString("ordinaryLifeRevoke",String.valueOf(revoke));
        marker.putString("ordinaryLifeFirstMemory",first);marker.putString("ordinaryLifeSecondMemory",second);
        marker.putString("ordinaryLifeCopy",copy==null?"none":copy);marker.putString("ordinaryLifeGrantId",result.grantId());
        marker.putString("ordinaryLifeGrantRevision",String.valueOf(result.grantRevision()));
        marker.putString("ordinaryLifeRoleRevision",String.valueOf(result.roleRevision()));marker.putString("ordinaryLifeUnchanged",unchanged);
        marker.putString("ordinaryLifeNativeInspection","true");
        marker.putString("ordinaryLifeNativeUsageRead","true");
        marker.putString("ordinaryLifeNativeInstallationRead","true");
        marker.putString("ordinaryLifeNativeWeightFingerprint",weightFingerprint);
        marker.putString("ordinaryLifeActualCombinedUi",String.valueOf(cold));
        marker.putString("ordinaryLifeActualUsageUi",String.valueOf(cold));
        marker.putString("ordinaryLifeNativeUsageCount",String.valueOf(observedUsage.get("count")));
        marker.putString("ordinaryLifeActualUi",String.valueOf(cold));
        marker.putString("ordinaryLifeExactBindingsAndRevocation","true");instr.sendStatus(0,marker);
    }

    @Test public void ordinaryNativeAutonomyRuleWindowsAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String world=args.getString("p7AutonomyWorld"),group=args.getString("p7AutonomyGroup");
        boolean cold="true".equals(args.getString("p7AutonomyCold")),resume="true".equals(args.getString("p7AutonomyResume"));
        final long window=1800000L;
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7AutonomyBeforeDb"),hash);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        long firstStart,watermark;String unchanged;
        try{
            if(!cold&&!resume){
                try(var denied=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                    assertNotNull(denied);
                    var state=(KanataP7NativeAutonomyRehearsal.State)denied.backup((db,guard)->{
                        guard.check();return KanataP7NativeAutonomyRehearsal.observe(db,world);
                    });
                    try{
                        denied.autonomyRehearsal(new KanataP7NativeAutonomyRehearsal.Request(
                                KanataP7NativeAutonomyRehearsal.Stage.START,world,"wrong-group",state.watermark()));
                        fail("Foreign group was admitted");
                    }catch(IllegalStateException expected){assertEquals("P7_AUTONOMY_NATIVE_REFUSED",expected.getMessage());}
                }
                assertEquals(hash,KanataDurableTxControl.sha256FileHex(file));
            }
            try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
                assertNotNull(session);
                var current=(KanataP7NativeAutonomyRehearsal.State)session.backup((db,guard)->{
                    guard.check();return KanataP7NativeAutonomyRehearsal.observe(db,world);
                });
                unchanged=(String)session.backup((db,guard)->{guard.check();return KanataP7NativeAutonomyRehearsal.nonRuleDigest(db,world);});
                if(!cold&&!resume)firstStart=((current.watermark()+window-1)/window)*window+18*window;
                else{
                    firstStart=Long.parseLong(args.getString("p7AutonomyFirstStart"));
                    assertEquals(args.getString("p7AutonomyNonRule"),unchanged);
                    assertEquals(Long.parseLong(args.getString("p7AutonomyWatermark")),current.watermark());
                }
                if(!cold){
                    var receipt=session.autonomyRehearsal(new KanataP7NativeAutonomyRehearsal.Request(resume?
                            KanataP7NativeAutonomyRehearsal.Stage.RESUME:KanataP7NativeAutonomyRehearsal.Stage.START,
                            world,group,current.watermark()));
                    assertEquals(resume?1:6,receipt.windows());assertEquals(resume?0:18*window,receipt.skippedMs());
                    assertEquals(resume?current.watermark()+8*window:firstStart,receipt.firstStart());
                    assertEquals(resume?0:2,receipt.events());watermark=receipt.watermark();
                }else watermark=current.watermark();
                final long expectedWatermark=watermark,expectedFirst=firstStart;final String expectedDigest=unchanged;
                session.backup((db,guard)->{
                    var state=KanataP7NativeAutonomyRehearsal.observe(db,world);
                    assertEquals(expectedWatermark,state.watermark());assertEquals(resume,state.autonomy());
                    assertEquals(!resume,state.proactive());assertEquals(resume,state.notifications());
                    assertEquals(expectedDigest,KanataP7NativeAutonomyRehearsal.nonRuleDigest(db,world));
                    assertEquals(2L,KanataP7NativeAutonomyRehearsal.verifyWindows(db,world,expectedFirst,expectedWatermark,resume?7:6));
                    try(var row=db.rawQuery("SELECT daily_dialogue_limit FROM autonomy_policies WHERE world_id=?",new Object[]{world})){
                        assertTrue(row.moveToFirst());assertEquals(0,row.getInt(0));assertFalse(row.moveToNext());
                    }
                    guard.check();return true;
                });
            }
        }finally{java.util.Arrays.fill(password,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if(cold)assertEquals(hash,after);else assertNotEquals(hash,after);
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();
        marker.putString("ordinaryAutonomyPid",String.valueOf(Process.myPid()));marker.putString("ordinaryAutonomyDb",after);
        marker.putString("ordinaryAutonomyCold",String.valueOf(cold));marker.putString("ordinaryAutonomyResume",String.valueOf(resume));
        marker.putString("ordinaryAutonomyWatermark",String.valueOf(watermark));marker.putString("ordinaryAutonomyFirstStart",String.valueOf(firstStart));
        marker.putString("ordinaryAutonomyNonRule",unchanged);marker.putString("ordinaryAutonomyWindows",resume?"7":"6");
        marker.putString("ordinaryAutonomyNoAiNoDisabledReplay","true");instr.sendStatus(0,marker);
    }

    private record ActualSummaryRound(String task,String memory,String changedSource){}
    private static KanataP7NativeActualSummaryStage.Result actualSummaryStage(KanataDurableTxControl.OrdinaryActiveConversationSession worker,
        android.content.Context assets,org.json.JSONObject request,java.util.function.BooleanSupplier current)throws Exception{
        var write=new KanataP7NativeActualSummaryStage.Write(request,current);worker.executeScopedWriteRehearsal(assets,write);return write.result();
    }
    private static void seedActualSummarySources(KanataDurableTxControl.OrdinaryActiveConversationSession worker,String world,String conversation,int from,int to)throws Exception{
        var ids=new java.util.HashSet<String>();
        for(int n=from;n<to;n++){
            var value=worker.execute(KanataP7NativeChatCommand.parse(java.util.Map.of("type","sendMessage","worldId",world,"conversationId",conversation,
                "text","原生实际摘要原文-"+String.format(java.util.Locale.ROOT,"%02d",n))));
            assertTrue(value instanceof java.util.Map<?,?>);
            var receipt=(java.util.Map<?,?>)value;assertEquals("OK",receipt.get("state"));
            var data=(java.util.Map<?,?>)receipt.get("data");assertTrue(ids.add((String)data.get("messageId")));
        }
    }
    private static ActualSummaryRound actualSummaryRound(KanataDurableTxControl.OrdinaryActiveConversationSession worker,
        android.content.Context context,android.content.Context assets,java.io.File file,String master,long se,long we,
        String world,String conversation,String actor,String owner,int count,String expectedSummary,boolean stale)throws Exception{
        var expected=new java.util.ArrayList<String[]>();
        assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
            try(var row=db.rawQuery("SELECT id,content,revision FROM messages WHERE world_id=? AND conversation_id=? AND status='complete' AND coalesce(deleted,0)=0 ORDER BY created_at,id",new Object[]{world,conversation})){
                while(row.moveToNext()){assertEquals(1,row.getLong(2));expected.add(new String[]{row.getString(0),row.getString(1)});}
            }
            assertEquals(count,expected.size());guard.check();return true;
        }));
        var begun=actualSummaryStage(worker,assets,KanataP7NativeActualSummarySession.beginRequest(world,conversation,actor),()->true);
        String task=begun.receipt().getJSONObject("state").getJSONObject("prepared").getJSONObject("pin").getString("taskId");
        var nativeSession=KanataP7NativeActualSummarySession.begin(begun.receipt(),owner,world,conversation,actor,begun.issuedWall(),begun.issuedMonotonic());
        java.util.function.BooleanSupplier current=()->nativeSession.current(android.os.SystemClock.elapsedRealtime());
        try{
            var prepared=actualSummaryStage(worker,assets,nativeSession.prepare(android.os.SystemClock.elapsedRealtime()),current);
            nativeSession.prepared(prepared.receipt(),android.os.SystemClock.elapsedRealtime());
            var prompts=prepared.receipt().getJSONArray("messages");
            var sources=new org.json.JSONArray(prompts.getJSONObject(1).getString("content"));
            assertEquals(count-12,sources.length());
            for(int n=0;n<sources.length();n++){
                var source=sources.getJSONObject(n);assertEquals(expected.get(n)[0],source.getString("id"));assertEquals(expected.get(n)[1],source.getString("content"));
                assertEquals(1,source.getLong("revision"));
            }
            String attemptId="p7-summary-attempt-"+java.util.UUID.randomUUID();long started=System.currentTimeMillis();
            int estimated=(prompts.getJSONObject(0).getString("content")+"\n"+prompts.getJSONObject(1).getString("content")).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            var pending=new org.json.JSONObject().put("id",attemptId).put("model","p7-native-summary-fixture").put("officialProvider",false)
                .put("startedAt",started).put("finishedAt",org.json.JSONObject.NULL).put("transport","json").put("status","pending").put("errorCode","")
                .put("finishReason","").put("usage",org.json.JSONObject.NULL).put("estimatedInputTokens",estimated).put("estimatedOutputTokens",0);
            nativeSession.pendingRecorded(actualSummaryStage(worker,assets,nativeSession.pending(pending,android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
            if(stale){
                // Deliberately change only a new selected source, outside the
                // earlier summary's 12-source coverage. Real revision cancels
                // the running task and preserves the prior summary and audit.
                assertEquals(30,count);String changed=sources.getJSONObject(sources.length()-1).getString("id");
                assertEquals(expected.get(17)[0],changed);
                var revise=new KanataP7NativeMessageRevisionRehearsal.Write(assets,new KanataP7NativeMessageRevisionRehearsal.Request(world,conversation,changed,1,"原生摘要来源真实修订",false),()->true);
                worker.executeScopedWriteRehearsal(assets,revise);assertEquals(2,revise.receipt().revision());
                var req=nativeSession.dispatch(android.os.SystemClock.elapsedRealtime());
                assertThrows(Exception.class,()->actualSummaryStage(worker,assets,req,current));
                assertThrows(IllegalStateException.class,()->nativeSession.consumeOfflineTransport(android.os.SystemClock.elapsedRealtime()));
                assertThrows(Exception.class,()->worker.backup((db,guard)->true));
                var terminal=new org.json.JSONObject(pending.toString()).put("status","failed").put("finishedAt",System.currentTimeMillis()).put("errorCode","MEMORY_SOURCE_STALE");
                char[] recovery=master.toCharArray();
                try(var replacement=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,recovery,se,we,()->true)){
                    assertNotNull(replacement);nativeSession.failureSettled(actualSummaryStage(replacement,assets,nativeSession.settleFailure(terminal),()->true).receipt());
                    var failure=actualSummaryStage(replacement,assets,nativeSession.fail(),()->true);assertEquals("cancelled",failure.receipt().getString("status"));
                    nativeSession.failureRecorded(failure.receipt());
                }finally{java.util.Arrays.fill(recovery,'\0');}
                return new ActualSummaryRound(task,"none",changed);
            }
            nativeSession.dispatchRecorded(actualSummaryStage(worker,assets,nativeSession.dispatch(android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
            var consumed=nativeSession.consumeOfflineTransport(android.os.SystemClock.elapsedRealtime());assertEquals(2,consumed.length());
            assertThrows(IllegalStateException.class,()->nativeSession.consumeOfflineTransport(android.os.SystemClock.elapsedRealtime()));
            // Actual signed native owner has completed the preceding stage;
            // this one offline fixture completion uses no provider/network.
            String response=new org.json.JSONObject().put("summary",expectedSummary).toString();
            var terminal=new org.json.JSONObject(pending.toString()).put("status","succeeded").put("finishedAt",System.currentTimeMillis())
                .put("finishReason","stop").put("estimatedOutputTokens",response.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .put("usage",new org.json.JSONObject().put("promptTokens",30).put("completionTokens",8).put("cacheHitTokens",org.json.JSONObject.NULL));
            nativeSession.settled(actualSummaryStage(worker,assets,nativeSession.settleSuccess(terminal,response,android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
            var complete=actualSummaryStage(worker,assets,nativeSession.complete(android.os.SystemClock.elapsedRealtime()),current);
            assertTrue(nativeSession.completed(complete.receipt(),android.os.SystemClock.elapsedRealtime()));
            assertThrows(IllegalStateException.class,()->nativeSession.complete(android.os.SystemClock.elapsedRealtime()));
            String beforeOutcome=KanataDurableTxControl.sha256FileHex(file);
            var outcome=actualSummaryStage(worker,assets,nativeSession.outcome(owner),()->true);
            assertEquals(beforeOutcome,KanataDurableTxControl.sha256FileHex(file));assertEquals(expectedSummary,nativeSession.outcomeRecorded(outcome.receipt(),owner));
            assertEquals(count-12,outcome.receipt().getLong("sourceCount"));
            var repeat=actualSummaryStage(worker,assets,KanataP7NativeActualSummarySession.beginRequest(world,conversation,actor),()->true);
            assertEquals("not-needed",repeat.receipt().getString("status"));
            assertEquals(beforeOutcome,KanataDurableTxControl.sha256FileHex(file));
            return new ActualSummaryRound(task,outcome.receipt().getString("memoryId"),"none");
        }finally{nativeSession.close();}
    }
    @Test public void ordinaryPresetActualSummaryStagesAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7ActualSummaryCold")),stale="true".equals(args.getString("p7ActualSummaryStale"));
        String world=args.getString("p7PresetSeedWorld"),master="Synthetic-P7-ordinary-stage-4681";
        String[] actor={args.getString("p7ActualSummaryActor")},conversation={args.getString("p7ActualSummaryConversation")},owner={null};
        ActualSummaryRound[] prior={new ActualSummaryRound(args.getString("p7ActualSummaryPriorTask"),args.getString("p7ActualSummaryPriorMemory"),"none")};
        ActualSummaryRound[] latest={new ActualSummaryRound(args.getString("p7ActualSummaryTask"),args.getString("p7ActualSummaryMemory"),args.getString("p7ActualSummaryChanged"))};
        String priorSummary="原生较早实际选源摘要",latestSummary="原生第二次实际选源摘要";
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7ActualSummaryDb"),original);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] pwd=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
            assertNotNull(worker);
            if(!cold){
                assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT c.id,p.participant_id FROM conversations c JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id WHERE c.world_id=? AND c.type='private' AND p.kind='character' ORDER BY c.id LIMIT 1",new Object[]{world})){
                        assertTrue(row.moveToFirst());conversation[0]=row.getString(0);actor[0]=row.getString(1);
                    }
                    try(var row=db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1",new Object[]{})){assertTrue(row.moveToFirst());owner[0]=row.getString(0);assertFalse(row.moveToNext());}
                    try(var row=db.rawQuery("SELECT recent_messages FROM memory_policies WHERE world_id=?",new Object[]{world})){if(row.moveToFirst())assertEquals(12,row.getLong(0));}
                    for(String table:new String[]{"messages","usage_events","background_tasks"})try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                    guard.check();return true;
                }));
                seedActualSummarySources(worker,world,conversation[0],0,24);
                prior[0]=actualSummaryRound(worker,context,assets,file,master,se,we,world,conversation[0],actor[0],owner[0],24,priorSummary,false);
                seedActualSummarySources(worker,world,conversation[0],24,30);
                latest[0]=actualSummaryRound(worker,context,assets,file,master,se,we,world,conversation[0],actor[0],owner[0],30,latestSummary,stale);
            }
        }finally{java.util.Arrays.fill(pwd,'\0');}
        char[] verification=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,verification,se,we,()->true)){
            assertNotNull(worker);assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                var chronologicalIds=new java.util.ArrayList<String>();
                try(var row=db.rawQuery("SELECT id FROM messages WHERE world_id=? AND conversation_id=? ORDER BY created_at,id",new Object[]{world,conversation[0]})){
                    while(row.moveToNext())chronologicalIds.add(row.getString(0));
                }
                assertEquals(30,chronologicalIds.size());
                var rounds=java.util.List.of(prior[0],latest[0]);
                for(int i=0;i<rounds.size();i++){
                    var round=rounds.get(i);boolean cancelled=stale&&i==1;
                    try(var row=db.rawQuery("SELECT state,kind,conversation_id,instance_id,lease_until,error_code FROM background_tasks WHERE world_id=? AND id=?",new Object[]{world,round.task()})){
                        assertTrue(row.moveToFirst());assertEquals(cancelled?"cancelled":"succeeded",row.getString(0));assertEquals("summary",row.getString(1));
                        assertEquals(conversation[0],row.getString(2));assertEquals(actor[0],row.getString(3));assertEquals(0,row.getLong(4));
                        if(cancelled)assertEquals("SOURCE_REVISED",row.getString(5));else assertTrue(row.isNull(5));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT m.id,m.content,m.status,m.layer,m.owner_id,m.conversation_id,(SELECT count(*) FROM memory_sources s WHERE s.world_id=m.world_id AND s.memory_id=m.id) FROM task_result_memories r JOIN memories m ON m.world_id=r.world_id AND m.id=r.memory_id WHERE r.world_id=? AND r.task_id=?",new Object[]{world,round.task()})){
                        if(cancelled)assertFalse(row.moveToFirst());else{
                            assertTrue(row.moveToFirst());assertEquals(round.memory(),row.getString(0));assertEquals(i==0?priorSummary:latestSummary,row.getString(1));
                            assertEquals("active",row.getString(2));assertEquals("L2",row.getString(3));assertEquals(actor[0],row.getString(4));assertEquals(conversation[0],row.getString(5));assertEquals(i==0?12:18,row.getLong(6));assertFalse(row.moveToNext());
                        }
                    }
                    int sourceIndex=0,sourceCount=i==0?12:18;
                    try(var row=db.rawQuery("SELECT s.message_id,s.message_revision,m.revision FROM task_sources s JOIN messages m ON m.world_id=s.world_id AND m.id=s.message_id WHERE s.world_id=? AND s.task_id=? ORDER BY m.created_at,m.id",new Object[]{world,round.task()})){
                        while(row.moveToNext()){
                            assertTrue(sourceIndex<sourceCount);String id=row.getString(0);assertEquals(chronologicalIds.get(sourceIndex++),id);assertEquals(1,row.getLong(1));
                            assertEquals(cancelled&&latest[0].changedSource().equals(id)?2:1,row.getLong(2));
                        }
                    }
                    assertEquals(sourceCount,sourceIndex);
                    if(!cancelled){
                        int matched=0;
                        try(var row=db.rawQuery("SELECT s.message_id,s.message_revision FROM task_sources s JOIN memory_sources ms ON ms.world_id=s.world_id AND ms.message_id=s.message_id AND ms.message_revision=s.message_revision JOIN messages m ON m.world_id=s.world_id AND m.id=s.message_id WHERE s.world_id=? AND s.task_id=? AND ms.memory_id=? ORDER BY m.created_at,m.id",new Object[]{world,round.task(),round.memory()})){
                            while(row.moveToNext()){assertTrue(matched<sourceCount);assertEquals(chronologicalIds.get(matched++),row.getString(0));assertEquals(1,row.getLong(1));}
                        }
                        assertEquals(sourceCount,matched);
                    }
                    try(var row=db.rawQuery("SELECT status,purpose,instance_id,model,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND turn_id=?",new Object[]{world,round.task()})){
                        assertTrue(row.moveToFirst());assertEquals(cancelled?"failed":"succeeded",row.getString(0));assertEquals("summary",row.getString(1));assertEquals(actor[0],row.getString(2));assertEquals("p7-native-summary-fixture",row.getString(3));
                        if(cancelled){assertTrue(row.isNull(4));assertTrue(row.isNull(5));}else{assertEquals(30,row.getLong(4));assertEquals(8,row.getLong(5));}assertFalse(row.moveToNext());
                    }
                }
                int count=0,edited=0;var originalTexts=new java.util.HashSet<String>();
                try(var row=db.rawQuery("SELECT id,content,revision,status,coalesce(deleted,0) FROM messages WHERE world_id=? AND conversation_id=?",new Object[]{world,conversation[0]})){
                    while(row.moveToNext()){count++;assertEquals("complete",row.getString(3));assertEquals(0,row.getLong(4));
                        if(stale&&latest[0].changedSource().equals(row.getString(0))){edited++;assertEquals(2,row.getLong(2));assertEquals("原生摘要来源真实修订",row.getString(1));}
                        else{assertEquals(1,row.getLong(2));assertTrue(originalTexts.add(row.getString(1)));}
                    }
                }
                assertEquals(30,count);assertEquals(stale?1:0,edited);
                if(stale)try(var row=db.rawQuery("SELECT previous_revision,next_revision,json_extract(previous_json,'$.content'),json_extract(next_json,'$.content') FROM message_audits WHERE world_id=? AND message_id=?",new Object[]{world,latest[0].changedSource()})){
                    assertTrue(row.moveToFirst());assertEquals(1,row.getLong(0));assertEquals(2,row.getLong(1));assertTrue(originalTexts.add(row.getString(2)));assertEquals("原生摘要来源真实修订",row.getString(3));assertFalse(row.moveToNext());
                }
                for(int n=0;n<30;n++)assertTrue(originalTexts.contains("原生实际摘要原文-"+String.format(java.util.Locale.ROOT,"%02d",n)));
                try(var row=db.rawQuery("SELECT count(*) FROM messages",new Object[]{})){assertTrue(row.moveToFirst());assertEquals(30,row.getLong(0));}
                try(var row=db.rawQuery("SELECT count(*) FROM usage_events",new Object[]{})){assertTrue(row.moveToFirst());assertEquals(2,row.getLong(0));}
                guard.check();return true;
            }));
        }finally{java.util.Arrays.fill(verification,'\0');}
        String committed=KanataDurableTxControl.sha256FileHex(file);if(cold)assertEquals(original,committed);else assertNotEquals(original,committed);
        var after=KanataDurableTxControl.probe(context,root,null,null);assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryActualSummaryPid",String.valueOf(Process.myPid()));marker.putString("ordinaryActualSummaryCold",String.valueOf(cold));
        marker.putString("ordinaryActualSummaryStale",String.valueOf(stale));marker.putString("ordinaryActualSummaryDb",committed);marker.putString("ordinaryActualSummaryActor",actor[0]);marker.putString("ordinaryActualSummaryConversation",conversation[0]);
        marker.putString("ordinaryActualSummaryPriorTask",prior[0].task());marker.putString("ordinaryActualSummaryPriorMemory",prior[0].memory());marker.putString("ordinaryActualSummaryTask",latest[0].task());
        marker.putString("ordinaryActualSummaryMemory",latest[0].memory());marker.putString("ordinaryActualSummaryChanged",latest[0].changedSource());marker.putString("ordinaryActualSummaryVerified","true");instr.sendStatus(0,marker);
    }

    private record ActualMemoryRound(String task,String memory,String changedSource){}
    private static KanataP7NativeActualMemoryStage.Result actualMemoryStage(KanataDurableTxControl.OrdinaryActiveConversationSession worker,
        android.content.Context assets,org.json.JSONObject request,java.util.function.BooleanSupplier current)throws Exception{
        var write=new KanataP7NativeActualMemoryStage.Write(request,current);worker.executeScopedWriteRehearsal(assets,write);return write.result();
    }
    private static void seedActualMemorySources(KanataDurableTxControl.OrdinaryActiveConversationSession worker,String world,String conversation,int from,int to)throws Exception{
        var ids=new java.util.HashSet<String>();
        for(int n=from;n<to;n++){
            var value=worker.execute(KanataP7NativeChatCommand.parse(java.util.Map.of("type","sendMessage","worldId",world,"conversationId",conversation,
                "text","原生实际记忆原文-"+String.format(java.util.Locale.ROOT,"%02d",n))));
            assertTrue(value instanceof java.util.Map<?,?>);
            var receipt=(java.util.Map<?,?>)value;assertEquals("OK",receipt.get("state"));
            var data=(java.util.Map<?,?>)receipt.get("data");assertTrue(ids.add((String)data.get("messageId")));
        }
    }
    private static ActualMemoryRound actualMemoryRound(KanataDurableTxControl.OrdinaryActiveConversationSession worker,
        android.content.Context context,android.content.Context assets,java.io.File file,String master,long se,long we,
        String world,String conversation,String actor,String owner,int count,String expectedMemory,boolean stale)throws Exception{
        var expected=new java.util.ArrayList<String[]>();
        assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
            try(var row=db.rawQuery("SELECT id,content,revision FROM messages WHERE world_id=? AND conversation_id=? AND status='complete' AND coalesce(deleted,0)=0 ORDER BY created_at,id",new Object[]{world,conversation})){
                while(row.moveToNext()){assertEquals(1,row.getLong(2));expected.add(new String[]{row.getString(0),row.getString(1)});}
            }
            assertEquals(count,expected.size());guard.check();return true;
        }));
        var begun=actualMemoryStage(worker,assets,KanataP7NativeActualSummarySession.beginRequest(world,conversation,actor),()->true);
        String task=begun.receipt().getJSONObject("state").getJSONObject("prepared").getJSONObject("pin").getString("taskId");
        var nativeSession=KanataP7NativeActualSummarySession.beginMemory(begun.receipt(),owner,world,conversation,actor,begun.issuedWall(),begun.issuedMonotonic());
        java.util.function.BooleanSupplier current=()->nativeSession.current(android.os.SystemClock.elapsedRealtime());
        try{
            var prepared=actualMemoryStage(worker,assets,nativeSession.prepare(android.os.SystemClock.elapsedRealtime()),current);
            nativeSession.prepared(prepared.receipt(),android.os.SystemClock.elapsedRealtime());
            var prompts=prepared.receipt().getJSONArray("messages");
            var sources=new org.json.JSONArray(prompts.getJSONObject(1).getString("content"));
            assertEquals(count,sources.length());
            for(int n=0;n<sources.length();n++){
                var source=sources.getJSONObject(n);assertEquals(expected.get(n)[0],source.getString("id"));assertEquals(expected.get(n)[1],source.getString("content"));
                assertEquals(1,source.getLong("revision"));
            }
            String attemptId="p7-memory-attempt-"+java.util.UUID.randomUUID();long started=System.currentTimeMillis();
            int estimated=(prompts.getJSONObject(0).getString("content")+"\n"+prompts.getJSONObject(1).getString("content")).getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            var pending=new org.json.JSONObject().put("id",attemptId).put("model","p7-native-memory-fixture").put("officialProvider",false)
                .put("startedAt",started).put("finishedAt",org.json.JSONObject.NULL).put("transport","json").put("status","pending").put("errorCode","")
                .put("finishReason","").put("usage",org.json.JSONObject.NULL).put("estimatedInputTokens",estimated).put("estimatedOutputTokens",0);
            nativeSession.pendingRecorded(actualMemoryStage(worker,assets,nativeSession.pending(pending,android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
            if(stale){
                // Deliberately change only a new selected source, outside the
                // earlier memory candidate's 24-source coverage. Real revision cancels
                // the running task and preserves the prior candidate and audit.
                assertEquals(32,count);String changed=sources.getJSONObject(sources.length()-1).getString("id");
                assertEquals(expected.get(31)[0],changed);
                var revise=new KanataP7NativeMessageRevisionRehearsal.Write(assets,new KanataP7NativeMessageRevisionRehearsal.Request(world,conversation,changed,1,"原生记忆来源真实修订",false),()->true);
                worker.executeScopedWriteRehearsal(assets,revise);assertEquals(2,revise.receipt().revision());
                var req=nativeSession.dispatch(android.os.SystemClock.elapsedRealtime());
                assertThrows(Exception.class,()->actualMemoryStage(worker,assets,req,current));
                assertThrows(IllegalStateException.class,()->nativeSession.consumeOfflineTransport(android.os.SystemClock.elapsedRealtime()));
                assertThrows(Exception.class,()->worker.backup((db,guard)->true));
                var terminal=new org.json.JSONObject(pending.toString()).put("status","failed").put("finishedAt",System.currentTimeMillis()).put("errorCode","MEMORY_SOURCE_STALE");
                char[] recovery=master.toCharArray();
                try(var replacement=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,recovery,se,we,()->true)){
                    assertNotNull(replacement);nativeSession.failureSettled(actualMemoryStage(replacement,assets,nativeSession.settleFailure(terminal),()->true).receipt());
                    var failure=actualMemoryStage(replacement,assets,nativeSession.fail(),()->true);assertEquals("cancelled",failure.receipt().getString("status"));
                    nativeSession.failureRecorded(failure.receipt());
                }finally{java.util.Arrays.fill(recovery,'\0');}
                return new ActualMemoryRound(task,"none",changed);
            }
            nativeSession.dispatchRecorded(actualMemoryStage(worker,assets,nativeSession.dispatch(android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
            var consumed=nativeSession.consumeOfflineTransport(android.os.SystemClock.elapsedRealtime());assertEquals(2,consumed.length());
            assertThrows(IllegalStateException.class,()->nativeSession.consumeOfflineTransport(android.os.SystemClock.elapsedRealtime()));
            // Actual signed native owner has completed the preceding stage;
            // this one offline fixture completion uses no provider/network.
            String response=new org.json.JSONObject().put("memories",new org.json.JSONArray().put(new org.json.JSONObject().put("key","实际候选-"+expectedMemory).put("content",expectedMemory).put("confidence","statement"))).toString();
            var terminal=new org.json.JSONObject(pending.toString()).put("status","succeeded").put("finishedAt",System.currentTimeMillis())
                .put("finishReason","stop").put("estimatedOutputTokens",response.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
                .put("usage",new org.json.JSONObject().put("promptTokens",30).put("completionTokens",8).put("cacheHitTokens",org.json.JSONObject.NULL));
            nativeSession.settled(actualMemoryStage(worker,assets,nativeSession.settleSuccess(terminal,response,android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
            var complete=actualMemoryStage(worker,assets,nativeSession.complete(android.os.SystemClock.elapsedRealtime()),current);
            assertTrue(nativeSession.completed(complete.receipt(),android.os.SystemClock.elapsedRealtime()));
            assertThrows(IllegalStateException.class,()->nativeSession.complete(android.os.SystemClock.elapsedRealtime()));
            String beforeOutcome=KanataDurableTxControl.sha256FileHex(file);
            var outcome=actualMemoryStage(worker,assets,nativeSession.outcome(owner),()->true);
            assertEquals(beforeOutcome,KanataDurableTxControl.sha256FileHex(file));assertEquals(1,nativeSession.memoryOutcomeRecorded(outcome.receipt(),owner));
            var repeat=actualMemoryStage(worker,assets,KanataP7NativeActualSummarySession.beginRequest(world,conversation,actor),()->true);
            assertEquals("not-needed",repeat.receipt().getString("status"));
            assertEquals(beforeOutcome,KanataDurableTxControl.sha256FileHex(file));
            String[] memoryId={null};
            assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                try(var row=db.rawQuery("SELECT memory_id FROM task_result_memories WHERE world_id=? AND task_id=?",new Object[]{world,task})){
                    assertTrue(row.moveToFirst());memoryId[0]=row.getString(0);assertFalse(row.moveToNext());
                }guard.check();return true;
            }));
            assertNotNull(memoryId[0]);return new ActualMemoryRound(task,memoryId[0],"none");
        }finally{nativeSession.close();}
    }
    @Test public void ordinaryPresetActualMemoryStagesAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7ActualMemoryCold")),stale="true".equals(args.getString("p7ActualMemoryStale"));
        String world=args.getString("p7PresetSeedWorld"),master="Synthetic-P7-ordinary-stage-4681";
        String[] actor={args.getString("p7ActualMemoryActor")},conversation={args.getString("p7ActualMemoryConversation")},owner={null};
        ActualMemoryRound[] prior={new ActualMemoryRound(args.getString("p7ActualMemoryPriorTask"),args.getString("p7ActualMemoryPriorMemory"),"none")};
        ActualMemoryRound[] latest={new ActualMemoryRound(args.getString("p7ActualMemoryTask"),args.getString("p7ActualMemoryMemory"),args.getString("p7ActualMemoryChanged"))};
        String priorMemoryText="原生较早实际候选记忆",latestMemoryText="原生第二次实际候选记忆";
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7ActualMemoryDb"),original);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] pwd=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
            assertNotNull(worker);
            if(!cold){
                assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT c.id,p.participant_id FROM conversations c JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id WHERE c.world_id=? AND c.type='private' AND p.kind='character' ORDER BY c.id LIMIT 1",new Object[]{world})){
                        assertTrue(row.moveToFirst());conversation[0]=row.getString(0);actor[0]=row.getString(1);
                    }
                    try(var row=db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1",new Object[]{})){assertTrue(row.moveToFirst());owner[0]=row.getString(0);assertFalse(row.moveToNext());}
                    try(var row=db.rawQuery("SELECT extract_after,enabled FROM memory_policies WHERE world_id=?",new Object[]{world})){if(row.moveToFirst()){assertEquals(8,row.getLong(0));assertEquals(1,row.getLong(1));}}
                    for(String table:new String[]{"messages","usage_events","background_tasks"})try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                    guard.check();return true;
                }));
                seedActualMemorySources(worker,world,conversation[0],0,24);
                prior[0]=actualMemoryRound(worker,context,assets,file,master,se,we,world,conversation[0],actor[0],owner[0],24,priorMemoryText,false);
                seedActualMemorySources(worker,world,conversation[0],24,32);
                latest[0]=actualMemoryRound(worker,context,assets,file,master,se,we,world,conversation[0],actor[0],owner[0],32,latestMemoryText,stale);
            }
        }finally{java.util.Arrays.fill(pwd,'\0');}
        char[] verification=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,verification,se,we,()->true)){
            assertNotNull(worker);assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                var chronologicalIds=new java.util.ArrayList<String>();
                try(var row=db.rawQuery("SELECT id FROM messages WHERE world_id=? AND conversation_id=? ORDER BY created_at,id",new Object[]{world,conversation[0]})){
                    while(row.moveToNext())chronologicalIds.add(row.getString(0));
                }
                assertEquals(32,chronologicalIds.size());
                var rounds=java.util.List.of(prior[0],latest[0]);
                for(int i=0;i<rounds.size();i++){
                    var round=rounds.get(i);boolean cancelled=stale&&i==1;
                    try(var row=db.rawQuery("SELECT state,kind,conversation_id,instance_id,lease_until,error_code FROM background_tasks WHERE world_id=? AND id=?",new Object[]{world,round.task()})){
                        assertTrue(row.moveToFirst());assertEquals(cancelled?"cancelled":"succeeded",row.getString(0));assertEquals("memory",row.getString(1));
                        assertEquals(conversation[0],row.getString(2));assertEquals(actor[0],row.getString(3));assertEquals(0,row.getLong(4));
                        if(cancelled)assertEquals("SOURCE_REVISED",row.getString(5));else assertTrue(row.isNull(5));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT m.id,m.content,m.status,m.layer,m.owner_id,m.conversation_id,(SELECT count(*) FROM memory_sources s WHERE s.world_id=m.world_id AND s.memory_id=m.id) FROM task_result_memories r JOIN memories m ON m.world_id=r.world_id AND m.id=r.memory_id WHERE r.world_id=? AND r.task_id=?",new Object[]{world,round.task()})){
                        if(cancelled)assertFalse(row.moveToFirst());else{
                            assertTrue(row.moveToFirst());assertEquals(round.memory(),row.getString(0));assertEquals(i==0?priorMemoryText:latestMemoryText,row.getString(1));
                            assertEquals("candidate",row.getString(2));assertEquals("L3",row.getString(3));assertEquals(actor[0],row.getString(4));assertEquals(conversation[0],row.getString(5));assertEquals(i==0?24:32,row.getLong(6));assertFalse(row.moveToNext());
                        }
                    }
                    int sourceIndex=0,sourceCount=i==0?24:32;
                    try(var row=db.rawQuery("SELECT s.message_id,s.message_revision,m.revision FROM task_sources s JOIN messages m ON m.world_id=s.world_id AND m.id=s.message_id WHERE s.world_id=? AND s.task_id=? ORDER BY m.created_at,m.id",new Object[]{world,round.task()})){
                        while(row.moveToNext()){
                            assertTrue(sourceIndex<sourceCount);String id=row.getString(0);assertEquals(chronologicalIds.get(sourceIndex++),id);assertEquals(1,row.getLong(1));
                            assertEquals(cancelled&&latest[0].changedSource().equals(id)?2:1,row.getLong(2));
                        }
                    }
                    assertEquals(sourceCount,sourceIndex);
                    if(!cancelled){
                        int matched=0;
                        try(var row=db.rawQuery("SELECT s.message_id,s.message_revision FROM task_sources s JOIN memory_sources ms ON ms.world_id=s.world_id AND ms.message_id=s.message_id AND ms.message_revision=s.message_revision JOIN messages m ON m.world_id=s.world_id AND m.id=s.message_id WHERE s.world_id=? AND s.task_id=? AND ms.memory_id=? ORDER BY m.created_at,m.id",new Object[]{world,round.task(),round.memory()})){
                            while(row.moveToNext()){assertTrue(matched<sourceCount);assertEquals(chronologicalIds.get(matched++),row.getString(0));assertEquals(1,row.getLong(1));}
                        }
                        assertEquals(sourceCount,matched);
                    }
                    try(var row=db.rawQuery("SELECT status,purpose,instance_id,model,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND turn_id=?",new Object[]{world,round.task()})){
                        assertTrue(row.moveToFirst());assertEquals(cancelled?"failed":"succeeded",row.getString(0));assertEquals("memory",row.getString(1));assertEquals(actor[0],row.getString(2));assertEquals("p7-native-memory-fixture",row.getString(3));
                        if(cancelled){assertTrue(row.isNull(4));assertTrue(row.isNull(5));}else{assertEquals(30,row.getLong(4));assertEquals(8,row.getLong(5));}assertFalse(row.moveToNext());
                    }
                }
                int count=0,edited=0;var originalTexts=new java.util.HashSet<String>();
                try(var row=db.rawQuery("SELECT id,content,revision,status,coalesce(deleted,0) FROM messages WHERE world_id=? AND conversation_id=?",new Object[]{world,conversation[0]})){
                    while(row.moveToNext()){count++;assertEquals("complete",row.getString(3));assertEquals(0,row.getLong(4));
                        if(stale&&latest[0].changedSource().equals(row.getString(0))){edited++;assertEquals(2,row.getLong(2));assertEquals("原生记忆来源真实修订",row.getString(1));}
                        else{assertEquals(1,row.getLong(2));assertTrue(originalTexts.add(row.getString(1)));}
                    }
                }
                assertEquals(32,count);assertEquals(stale?1:0,edited);
                if(stale)try(var row=db.rawQuery("SELECT previous_revision,next_revision,json_extract(previous_json,'$.content'),json_extract(next_json,'$.content') FROM message_audits WHERE world_id=? AND message_id=?",new Object[]{world,latest[0].changedSource()})){
                    assertTrue(row.moveToFirst());assertEquals(1,row.getLong(0));assertEquals(2,row.getLong(1));assertTrue(originalTexts.add(row.getString(2)));assertEquals("原生记忆来源真实修订",row.getString(3));assertFalse(row.moveToNext());
                }
                for(int n=0;n<32;n++)assertTrue(originalTexts.contains("原生实际记忆原文-"+String.format(java.util.Locale.ROOT,"%02d",n)));
                try(var row=db.rawQuery("SELECT count(*) FROM messages",new Object[]{})){assertTrue(row.moveToFirst());assertEquals(32,row.getLong(0));}
                try(var row=db.rawQuery("SELECT count(*) FROM usage_events",new Object[]{})){assertTrue(row.moveToFirst());assertEquals(2,row.getLong(0));}
                guard.check();return true;
            }));
        }finally{java.util.Arrays.fill(verification,'\0');}
        String committed=KanataDurableTxControl.sha256FileHex(file);if(cold)assertEquals(original,committed);else assertNotEquals(original,committed);
        var after=KanataDurableTxControl.probe(context,root,null,null);assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryActualMemoryPid",String.valueOf(Process.myPid()));marker.putString("ordinaryActualMemoryCold",String.valueOf(cold));
        marker.putString("ordinaryActualMemoryStale",String.valueOf(stale));marker.putString("ordinaryActualMemoryDb",committed);marker.putString("ordinaryActualMemoryActor",actor[0]);marker.putString("ordinaryActualMemoryConversation",conversation[0]);
        marker.putString("ordinaryActualMemoryPriorTask",prior[0].task());marker.putString("ordinaryActualMemoryPriorMemory",prior[0].memory());marker.putString("ordinaryActualMemoryTask",latest[0].task());
        marker.putString("ordinaryActualMemoryMemory",latest[0].memory());marker.putString("ordinaryActualMemoryChanged",latest[0].changedSource());marker.putString("ordinaryActualMemoryVerified","true");instr.sendStatus(0,marker);
    }

    /** Actual signed native due page and offscreen foreground UI across two
     * independent worlds. No manual reply click, real provider or production admission. */
    @Test public void ordinaryPresetOffscreenDeferredDueAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String phase=args.getString("p7DuePhase"),master="Synthetic-P7-ordinary-stage-4681";
        assertTrue(java.util.Set.of("seed","resume","read").contains(phase));
        String[] world={args.getString("p7PresetSeedWorld"),args.getString("p7DueOtherWorld")};
        String[] conv={args.getString("p7DueFirstConversation"),args.getString("p7DueOtherConversation")};
        String[] source={args.getString("p7DueFirstSource"),args.getString("p7DueOtherSource")};
        String[] reply={args.getString("p7DueFirstReply"),args.getString("p7DueOtherReply")};
        String[] text={"跨会话前台验收第一世界原文","跨会话前台验收第二世界原文"};
        long[] dueAt={"seed".equals(phase)?0:Long.parseLong(args.getString("p7DueAt"))};
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String before=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7DueDb"),before);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        if("seed".equals(phase)){
            char[] pwd=master.toCharArray();
            try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
                assertNotNull(worker);
                conv[0]=(String)worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT id FROM conversations WHERE world_id=? AND type='private' ORDER BY id LIMIT 1",new Object[]{world[0]})){assertTrue(row.moveToFirst());guard.check();return row.getString(0);}
                });
                world[1]=ordinaryDeferredNativeData(worker,java.util.Map.of("type","createWorld","title","跨会话另一隔离世界")).getString("worldId");
                var cards=ordinaryDeferredNativeData(worker,java.util.Map.of("type","listCards")).getJSONArray("entries");
                assertTrue(cards.length()>0);var card=cards.getJSONObject(0);
                conv[1]=ordinaryDeferredNativeData(worker,java.util.Map.of("type","attachCard","worldId",world[1],"cardId",card.getString("id"),"versionId",card.getString("versionId"))).getString("conversationId");
                assertNotEquals(world[0],world[1]);assertNotEquals(conv[0],conv[1]);
                for(int i=0;i<2;i++){
                    var write=new KanataP7NativeDeferredReply.SourceWrite(world[i],conv[i],text[i],30000,()->true);
                    worker.executeScopedWriteRehearsal(assets,write);source[i]=write.receipt().sourceId();reply[i]="none";
                }
            }finally{java.util.Arrays.fill(pwd,'\0');}
        }else if("resume".equals(phase)){
            // Test synchronization only; native SQL itself derives trusted current time.
            long wait=Math.max(0,dueAt[0]-System.currentTimeMillis()+100);
            assertTrue(wait<=35000);Thread.sleep(wait);
            char[] pwd=master.toCharArray();
            try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
                assertNotNull(worker);assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                    try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                        var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                        var page=KanataP7NativeDueScopeRead.list(db,catalog,guard,KanataP7NativeChatCommand.parse(java.util.Map.of("type","listDueDeferredScopes")));
                        assertEquals(2,page.entries().size());assertNull(page.cursor());
                        var ids=new java.util.HashSet<String>();for(var entry:page.entries())ids.add(entry.worldId()+"|"+entry.conversationId());
                        assertEquals(java.util.Set.of(world[0]+"|"+conv[0],world[1]+"|"+conv[1]),ids);
                        guard.check();return true;
                    }
                }));
            }finally{java.util.Arrays.fill(pwd,'\0');}
            assertEquals(before,KanataDurableTxControl.sha256FileHex(file));
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                ready(ui);clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
                waitDom(ui,control("p7-native-due-foreground")+"&&!"+control("p7-native-due-foreground")+".disabled");
                // No world or conversation choice, no reply-now or reply click.
                clickControl(ui,"p7-native-due-foreground");
                long deadline=android.os.SystemClock.elapsedRealtime()+150000L;
                while(android.os.SystemClock.elapsedRealtime()<deadline){
                    if("true".equals(eval(ui,"document.body.textContent.includes('其他会话延期回复已核对：完成 2，失败 0。')&&"+control("p7-native-chat-rehearsal")+".getAttribute('aria-busy')==='false'")))break;
                    if("true".equals(eval(ui,"Boolean("+control("p7-native-chat-unlock")+")")))throw new AssertionError("P7_DUE_FOREGROUND_UI_REVOKED");
                    Thread.sleep(150);
                }
                assertEquals("true",eval(ui,"document.body.textContent.includes('其他会话延期回复已核对：完成 2，失败 0。')"));
                clickControl(ui,"p7-native-chat-lock");
            }
            KanataSqlitePlugin.closeAdmission();se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        }
        char[] verify=master.toCharArray();String digest;
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,verify,se,we,()->true)){
            assertNotNull(worker);
            digest=(String)worker.backup((db,guard)->{
                var proof=new org.json.JSONArray();
                for(int i=0;i<2;i++){
                    String turn;
                    try(var row=db.rawQuery("SELECT turn_id,revision FROM messages WHERE world_id=? AND conversation_id=? AND id=? AND role='user' AND content=?",new Object[]{world[i],conv[i],source[i],text[i]})){
                        assertTrue(row.moveToFirst());turn=row.getString(0);assertEquals(1,row.getLong(1));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT id,state,attempt,lease_until,not_before FROM background_tasks WHERE world_id=? AND conversation_id=? AND kind='reply' AND deferred_message_id=?",new Object[]{world[i],conv[i],source[i]})){
                        assertTrue(row.moveToFirst());assertEquals("seed".equals(phase)?"pending":"succeeded",row.getString(1));
                        assertEquals("seed".equals(phase)?0:1,row.getLong(2));assertEquals(0,row.getLong(3));dueAt[0]=Math.max(dueAt[0],row.getLong(4));
                        proof.put(row.getString(0));proof.put(row.getString(1));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT id,content,turn_id,reply_to_revision FROM messages WHERE world_id=? AND conversation_id=? AND role='assistant' AND reply_to_message_id=?",new Object[]{world[i],conv[i],source[i]})){
                        if("seed".equals(phase)){assertFalse(row.moveToFirst());}else{
                            assertTrue(row.moveToFirst());String found=row.getString(0);if("read".equals(phase))assertEquals(reply[i],found);reply[i]=found;
                            assertEquals(FULL_UI_RESPONSE,row.getString(1));assertEquals(turn,row.getString(2));assertEquals(1,row.getLong(3));assertFalse(row.moveToNext());proof.put(found);
                        }
                    }
                    try(var row=db.rawQuery("SELECT id,status,model,prompt_tokens,completion_tokens,official_provider FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",new Object[]{world[i],conv[i],turn})){
                        if("seed".equals(phase))assertFalse(row.moveToFirst());else{
                            assertTrue(row.moveToFirst());assertEquals("succeeded",row.getString(1));assertEquals("p7-offline-rehearsal",row.getString(2));assertEquals(12,row.getLong(3));assertEquals(4,row.getLong(4));assertEquals(0,row.getLong(5));proof.put(row.getString(0));assertFalse(row.moveToNext());
                        }
                    }
                }
                if(!"seed".equals(phase)){
                    try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                        var catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
                        assertTrue(KanataP7NativeDueScopeRead.list(db,catalog,guard,KanataP7NativeChatCommand.parse(java.util.Map.of("type","listDueDeferredScopes"))).entries().isEmpty());
                    }
                }
                guard.check();return KanataDurableTxControl.sha256Hex(proof.toString().getBytes(StandardCharsets.UTF_8));
            });
        }finally{java.util.Arrays.fill(verify,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if("read".equals(phase)){assertEquals(before,after);assertEquals(args.getString("p7DueDigest"),digest);}else assertNotEquals(before,after);
        assertEquals(head.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryDuePid",String.valueOf(Process.myPid()));marker.putString("ordinaryDuePhase",phase);
        marker.putString("ordinaryDueDb",after);marker.putString("ordinaryDueDigest",digest);marker.putString("ordinaryDueAt",String.valueOf(dueAt[0]));
        marker.putString("ordinaryDueOtherWorld",world[1]);marker.putString("ordinaryDueFirstConversation",conv[0]);marker.putString("ordinaryDueOtherConversation",conv[1]);
        marker.putString("ordinaryDueFirstSource",source[0]);marker.putString("ordinaryDueOtherSource",source[1]);marker.putString("ordinaryDueFirstReply",reply[0]);marker.putString("ordinaryDueOtherReply",reply[1]);
        marker.putString("ordinaryDueVerified","true");instr.sendStatus(0,marker);
    }

    @Test public void ordinaryNativeSummaryFailureAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String world=args.getString("p7SummaryWorld"),conversation=args.getString("p7SummaryConversation"),source=args.getString("p7SummarySource");
        boolean cold="true".equals(args.getString("p7SummaryCold")),success="true".equals(args.getString("p7SummarySuccess"));
        String task=!cold&&!success?"p7-summary-task-"+java.util.UUID.randomUUID():args.getString("p7SummaryTask");
        String prior=!cold&&!success?"p7-summary-prior-"+java.util.UUID.randomUUID():args.getString("p7SummaryPrior");
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7SummaryBeforeDb"),hash);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,se,we,()->true)){
            assertNotNull(session);
            String actor=(String)session.backup((db,guard)->{
                try(var row=db.rawQuery("SELECT participant_id FROM conversation_participants WHERE world_id=? AND conversation_id=? AND kind='character'",
                        new Object[]{world,conversation})){
                    assertTrue(row.moveToFirst());String id=row.getString(0);assertFalse(row.moveToNext());guard.check();return id;
                }
            });
            if(!cold&&!success){
                var seed=session.summaryRehearsal(new KanataP7NativeSummaryRehearsal.Request(KanataP7NativeSummaryRehearsal.Stage.SEED,
                        world,conversation,actor,task,prior,source,1,0,0));
                assertEquals("running",seed.state());assertEquals(1,seed.attempt());
                var failed=session.summaryRehearsal(new KanataP7NativeSummaryRehearsal.Request(KanataP7NativeSummaryRehearsal.Stage.INVALID,
                        world,conversation,actor,task,prior,source,1,seed.attempt(),seed.leaseUntil()));
                assertEquals("failed",failed.state());assertEquals("INVALID_MEMORY_RESPONSE",failed.errorCode());
            }else if(!cold){
                var retried=session.summaryRehearsal(new KanataP7NativeSummaryRehearsal.Request(KanataP7NativeSummaryRehearsal.Stage.RETRY,
                        world,conversation,actor,task,prior,source,1,1,0));
                assertEquals(2,retried.attempt());
                var failed=session.summaryRehearsal(new KanataP7NativeSummaryRehearsal.Request(KanataP7NativeSummaryRehearsal.Stage.PROVIDER_FAILED,
                        world,conversation,actor,task,prior,source,1,retried.attempt(),retried.leaseUntil()));
                assertEquals("failed",failed.state());assertEquals("MEMORY_GENERATION_FAILED",failed.errorCode());
                var again=session.summaryRehearsal(new KanataP7NativeSummaryRehearsal.Request(KanataP7NativeSummaryRehearsal.Stage.RETRY,
                        world,conversation,actor,task,prior,source,1,2,0));
                assertEquals(3,again.attempt());
                var done=session.summaryRehearsal(new KanataP7NativeSummaryRehearsal.Request(KanataP7NativeSummaryRehearsal.Stage.SUCCESS,
                        world,conversation,actor,task,prior,source,1,again.attempt(),again.leaseUntil()));
                assertEquals("succeeded",done.state());assertNull(done.errorCode());
            }
            session.backup((db,guard)->{
                try(var row=db.rawQuery("SELECT content,revision,coalesce(deleted,0),status FROM messages WHERE world_id=? AND conversation_id=? AND id=?",
                        new Object[]{world,conversation,source})){
                    assertTrue(row.moveToFirst());assertEquals("新世界独立私聊的第一条消息",row.getString(0));assertEquals(1,row.getLong(1));
                    assertEquals(0,row.getInt(2));assertEquals("complete",row.getString(3));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT content,revision,status,owner_id,conversation_id FROM memories WHERE world_id=? AND id=?",
                        new Object[]{world,prior})){
                    assertTrue(row.moveToFirst());assertEquals("之前有效的摘要",row.getString(0));assertEquals(1,row.getLong(1));
                    assertEquals("active",row.getString(2));assertEquals(actor,row.getString(3));assertEquals(conversation,row.getString(4));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT state,attempt,lease_until,error_code FROM background_tasks WHERE world_id=? AND id=?",
                        new Object[]{world,task})){
                    assertTrue(row.moveToFirst());assertEquals(success?"succeeded":"failed",row.getString(0));assertEquals(success?3:1,row.getLong(1));
                    assertEquals(0,row.getLong(2));if(success)assertTrue(row.isNull(3));else assertEquals("INVALID_MEMORY_RESPONSE",row.getString(3));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT m.content,m.status,m.layer,m.owner_id,s.message_id,s.message_revision FROM task_result_memories t JOIN memories m ON m.world_id=t.world_id AND m.id=t.memory_id JOIN memory_sources s ON s.world_id=m.world_id AND s.memory_id=m.id WHERE t.world_id=? AND t.task_id=?",
                        new Object[]{world,task})){
                    if(!success)assertFalse(row.moveToFirst());
                    else{assertTrue(row.moveToFirst());assertEquals("保留原文的新摘要",row.getString(0));assertEquals("active",row.getString(1));
                        assertEquals("L2",row.getString(2));assertEquals(actor,row.getString(3));assertEquals(source,row.getString(4));assertEquals(1,row.getLong(5));assertFalse(row.moveToNext());}
                }
                guard.check();return true;
            });
        }finally{java.util.Arrays.fill(password,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);if(cold)assertEquals(hash,after);else assertNotEquals(hash,after);
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinarySummaryPid",String.valueOf(Process.myPid()));
        marker.putString("ordinarySummaryDb",after);marker.putString("ordinarySummaryCold",String.valueOf(cold));
        marker.putString("ordinarySummarySuccess",String.valueOf(success));marker.putString("ordinarySummaryTask",task);marker.putString("ordinarySummaryPrior",prior);
        marker.putString("ordinarySummaryOriginalAndPrior","true");instr.sendStatus(0,marker);
    }

    private record RestoredLifeProof(String actor,long bindingRevision,long grantRevision,String attempt,String turn,String digest,String revisionDigest,long policyRevision,String policyDigest){}
    @Test public void ordinaryRepeatGroupProviderAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String legacyRoute=args.getString("p7LegacyGroupRoute");
        boolean legacy=legacyRoute!=null;
        String master=legacy?("migrated".equals(legacyRoute)||"true".equals(args.getString("p7MigratedRotationRollback"))?"字🙂-test-only":"轮换🙂-next-only")
                :"target".equals(args.getString("p7FreshRotationDirection"))?"原生改密🙂-fixture-only":"Synthetic-P7-ordinary-stage-4681";
        boolean cold="true".equals(args.getString("p7RestoredGroupCold"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        String expectedReason=legacy?switch(legacyRoute){
            case "migrated" -> "P7_ORDINARY_LEGACY_MIGRATION_VETO";
            case "rotated" -> "P7_MIGRATED_ROTATION_FINALIZED_VETO";
            case "restored" -> "P7_MIGRATED_RESTORE_FINALIZED_VETO";
            default -> throw new AssertionError("unexpected group route");
        }:"P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO";
        assertEquals(expectedReason,before.reasonCode);
        if(!legacy||cold)assertEquals(args.getString("p7RepeatRestoreHead"),before.headRecord.recordDigest);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String oldHash=KanataDurableTxControl.sha256FileHex(file);
        if(!legacy||cold)assertEquals(args.getString("p7DirectoryPriorDb"),oldHash);
        String world=args.getString("p7RestoredGroupWorld"),group=args.getString("p7RestoredGroupConversation");
        String lifeActor=args.getString("p7RestoredLifeActor"),revisionMessage=args.getString("p7RestoredRevisionMessage");
        String policySource=args.getString("p7RestoredPolicySource"),policyReply=args.getString("p7RestoredPolicyReply");
        String source=args.getString("p7RestoredGroupSource");java.util.List<String> replies=java.util.List.of(args.getString("p7RestoredGroupReply1"),args.getString("p7RestoredGroupReply2"));
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
            String text=null;
            if(!cold){
                var admission=adopt(ui,master);assertTrue(admission.getBoolean("ok"));var lease=admission.getJSONObject("value");
                var cards=command(ui,lease,new JSONObject().put("type","listCards")).getJSONObject("value").getJSONObject("data").getJSONArray("entries");
                assertTrue(cards.length()>=2);
                var created=command(ui,lease,new JSONObject().put("type","createWorld").put("title",legacy?"迁移群聊专项世界-"+legacyRoute:"恢复群聊专项世界")).getJSONObject("value").getJSONObject("data");
                world=created.getString("worldId");
                for(int i=0;i<2;i++){
                    var card=cards.getJSONObject(i);
                    assertTrue(command(ui,lease,new JSONObject().put("type","attachCard").put("worldId",world).put("cardId",card.getString("id"))
                            .put("versionId",card.getString("versionId"))).getBoolean("ok"));
                }
                var actors=command(ui,lease,new JSONObject().put("type","listActors").put("worldId",world)).getJSONObject("value").getJSONObject("data").getJSONArray("entries");
                assertEquals(2,actors.length());
                lifeActor=actors.getJSONObject(0).getString("id");
                var groupReceipt=command(ui,lease,new JSONObject().put("type","createGroup").put("worldId",world).put("title","恢复组会话")
                        .put("actorIds",actors.getJSONObject(0).getString("id")+","+actors.getJSONObject(1).getString("id"))).getJSONObject("value").getJSONObject("data");
                group=groupReceipt.getString("conversationId");
                text="@"+actors.getJSONObject(0).getString("title")+" @"+actors.getJSONObject(1).getString("title")+" 恢复群聊模型用量专项";
                launch(ui,"revoke",new JSONObject());assertTrue(result(ui).getBoolean("ok"));
            }
            clickControl(ui,"p7-native-chat-unlock");enterDialog(master);choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",group);
            String replyRows=uiRowsWith("完整上下文离线模型回复");
            if(!cold){
                waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
                eval(ui,"(function(){let el="+control("p7-native-draft")+";el.value="+JSONObject.quote(text)+";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");String sourceRows=uiRowsWith(text);
                waitDom(ui,sourceRows+".length===1&&"+control("p7-native-group-full-reply")+"&&!"+control("p7-native-group-full-reply")+".disabled");
                source=uiRowId(ui,sourceRows+"[0]");clickControl(ui,"p7-native-group-full-reply");
                waitGroupReplyFinished(ui,replyRows);
                replies=java.util.List.of(uiRowId(ui,replyRows+"[0]"),uiRowId(ui,replyRows+"[1]"));
            }else{
                waitDom(ui,replyRows+".length===3");assertEquals(replies.get(0),uiRowId(ui,replyRows+"[0]"));assertEquals(replies.get(1),uiRowId(ui,replyRows+"[1]"));assertEquals(policyReply,uiRowId(ui,replyRows+"[2]"));
            }
            // The same native session routes exercised by the group reply now
            // perform the explicit role/grant UI and a safe offline LIFE call.
            // The new recipient was created in this fixture's own world, never
            // taken from another world or from a stale renderer owner.
            assertNotNull(lifeActor);assertTrue(lifeActor.matches("[A-Za-z0-9._:-]{1,120}"));
            selectReminderModule(ui,"weight");clickControl(ui,"p7-native-life-inspect");
            String binding=control("p7-native-life-binding"),read=control("p7-native-life-grant-read"),reminder=control("p7-native-life-reminder-result");
            waitDom(ui,binding);assertEquals("false",eval(ui,"Boolean("+reminder+")"));
            if(!cold){
                clickLifeRoleSelection(ui,world,lifeActor);
                waitDom(ui,binding+"&&"+binding+".dataset.status==='permission-required'&&"+binding+".dataset.instance==="+JSONObject.quote(lifeActor));
                waitDom(ui,read+"&&!"+read+".checked");clickControl(ui,"p7-native-life-grant-read");
                clickControl(ui,"p7-native-life-grant-save");
                waitDom(ui,binding+"&&"+binding+".dataset.status==='ready'&&"+binding+".dataset.instance==="+JSONObject.quote(lifeActor));
                clickControl(ui,"p7-native-life-reminder");
                waitDom(ui,reminder+"&&"+reminder+".dataset.status==='succeeded'&&"+reminder+".dataset.recorded==='true'");
            }else{
                waitDom(ui,binding+"&&"+binding+".dataset.status==='ready'&&"+binding+".dataset.instance==="+JSONObject.quote(lifeActor));
                assertEquals("false",eval(ui,"Boolean("+reminder+")"));
            }
            // A separate source is saved, edited and deleted (never touch
            // the two group provider replies or their original source).
            String original="恢复会话独立修订原文",changed="恢复会话独立修订正文",redacted="（已删除的原始记录）";
            if(!cold){
                waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
                eval(ui,"(function(){let el="+control("p7-native-draft")+";el.value="+JSONObject.quote(original)+";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");var rows=uiRowsWith(original);waitDom(ui,rows+".length===1");
                revisionMessage=uiRowId(ui,rows+"[0]");choose(ui,"p7-native-message-edit",revisionMessage);
                waitDom(ui,control("p7-native-message-edit-text"));
                eval(ui,"(function(){let el="+control("p7-native-message-edit-text")+";el.value="+JSONObject.quote(changed)+";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-message-edit-save");waitDom(ui,uiRowsWith(changed)+".length===1&&!"+control("p7-native-message-edit-text"));
                choose(ui,"p7-native-message-edit",revisionMessage);waitDom(ui,control("p7-native-message-edit-text"));
                clickControl(ui,"p7-native-message-delete");
            }
            String revisedRow="Array.from(document.querySelectorAll('[data-test=p7-native-messages] li')).find(e=>e.dataset.id==="+JSONObject.quote(revisionMessage)+")";
            waitDom(ui,revisedRow+"?.textContent==="+JSONObject.quote(redacted)+"&&!"+control("p7-native-message-edit-text"));
            assertEquals(revisionMessage,uiRowId(ui,revisedRow));
            assertEquals("false",eval(ui,"Array.from(document.querySelectorAll('[data-test=p7-native-message-edit]')).some(e=>e.dataset.id==="+JSONObject.quote(revisionMessage)+")"));
            // Exact policy DTO, actual saved CAS, then an actual third
            // offline reply: two mentioned actors but a one-role/one-message cap.
            clickControl(ui,"p7-native-group-limits");
            String policy=control("p7-native-group-limits-editor");
            waitDom(ui,policy+"&&"+policy+".dataset.speakers==="+JSONObject.quote(cold?"1":"2")+"&&"+policy+".dataset.messages==="+JSONObject.quote(cold?"1":"8"));
            if(!cold){
                for(String selector:new String[]{"p7-native-group-limits-speakers","p7-native-group-limits-messages"}){
                    eval(ui,"(function(){let el="+control(selector)+";el.value='1';el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                }
                clickControl(ui,"p7-native-group-limits-save");
                waitDom(ui,policy+"&&"+policy+".dataset.speakers==='1'&&"+policy+".dataset.messages==='1'&&"+control("p7-native-group-limits-save")+".disabled");
                String limitedSourceText=text+" 限额单角色";
                waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
                eval(ui,"(function(){let el="+control("p7-native-draft")+";el.value="+JSONObject.quote(limitedSourceText)+";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");String limitedRows=uiRowsWith(limitedSourceText);
                waitDom(ui,limitedRows+".length===1&&"+control("p7-native-group-full-reply")+"&&!"+control("p7-native-group-full-reply")+".disabled");
                policySource=uiRowId(ui,limitedRows+"[0]");clickControl(ui,"p7-native-group-full-reply");
                waitGroupReplyFinished(ui,replyRows,3);policyReply=uiRowId(ui,replyRows+"[2]");
            }
            clickControl(ui,"p7-native-chat-lock");waitDom(ui,"!"+control("p7-native-messages")+"&&!"+binding+"&&!"+reminder);
        }
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password=master.toCharArray();final String w=world,g=group,src=source,actor=lifeActor,revMessage=revisionMessage,limitSource=policySource,limitReply=policyReply;final var ids=replies;RestoredLifeProof proof;
        // Both rejected operations independently reach the actual pinned
        // native writer for each lifecycle route. Re-use neither revoked
        // session nor its receipt; the selected database must not change.
        String beforeRejected=KanataDurableTxControl.sha256FileHex(file);
        if(!cold)for(boolean wrongWorld:new boolean[]{true,false}){
            try(var refused=KanataDurableTxControl.openPortableBackupRehearsal(context,assets,before,password,se,we,()->true)){
                assertNotNull(refused);
                var invalid=new KanataP7NativeMessageRevisionRehearsal.Request(wrongWorld?"wrong-world":world,
                        group,source,wrongWorld?1L:9999L,"必须拒绝的正文",false);
                try{refused.executeScopedWriteRehearsal(assets,new KanataP7NativeMessageRevisionRehearsal.Write(assets,invalid,()->true));
                    fail("Wrong scope or stale revision committed");}
                catch(IllegalStateException expected){assertEquals("P7_MESSAGE_REVISION_NATIVE_REFUSED",expected.getMessage());}
            }
            assertEquals(beforeRejected,KanataDurableTxControl.sha256FileHex(file));
        }
        if(!cold)for(boolean wrongWorld:new boolean[]{true,false}){
            try(var refused=KanataDurableTxControl.openPortableBackupRehearsal(context,assets,before,password,se,we,()->true)){
                assertNotNull(refused);
                var invalid=KanataP7NativeChatCommand.parse(java.util.Map.of("type","setGroupLimits","worldId",wrongWorld?"wrong-world":world,
                        "conversationId",group,"expectedRevision",wrongWorld?1L:9999L,"maxSpeakers",2,"maxMessages",8));
                try{refused.executeScopedWriteRehearsal(assets,new KanataP7NativeGroupLimits.Write(invalid,()->true));fail("Invalid group policy accepted");}
                catch(IllegalStateException expected){assertEquals("P7_GROUP_LIMITS_REFUSED",expected.getMessage());}
            }
            assertEquals(beforeRejected,KanataDurableTxControl.sha256FileHex(file));
        }
        try(var session=KanataDurableTxControl.openPortableBackupRehearsal(context,assets,before,password,se,we,()->true)){
            assertNotNull(session);
            proof=(RestoredLifeProof)session.backup((db,guard)->{
                var catalog=new JSONObject(new String(context.getAssets().open("kanata-sqlite-catalog.json").readAllBytes(),StandardCharsets.UTF_8));
                var tx=KanataP7NativeTurnSqlTransaction.observe(db,catalog);var origin=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,w,g,src);
                assertNotNull(origin);var actors=new java.util.HashSet<String>();
                for(String id:ids){var row=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,w,g,id);assertNotNull(row);
                    assertEquals(src,row.get("reply_to_message_id"));assertEquals(origin.get("turn_id"),row.get("turn_id"));
                    assertEquals(origin.get("revision"),row.get("reply_to_revision"));assertEquals("完整上下文离线模型回复",row.get("content"));
                    assertTrue(actors.add((String)row.get("sender_id")));
                    try(var usage=db.rawQuery("SELECT status,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? AND instance_id=?",
                            new Object[]{w,g,origin.get("turn_id"),row.get("sender_id")})){
                        assertTrue(usage.moveToFirst());assertEquals("succeeded",usage.getString(0));assertEquals(12,usage.getLong(1));assertEquals(4,usage.getLong(2));assertFalse(usage.moveToNext());
                    }guard.check();
                }
                assertTrue(actors.contains(actor));
                var scope=KanataP7NativeLifeBindingQuery.readScope(db,catalog,"weight");
                assertEquals("ready",scope.status());assertEquals("module",scope.source());
                assertEquals(w,scope.role().worldId());assertEquals(actor,scope.role().instanceId());assertTrue(scope.read());
                assertFalse(scope.remember());assertFalse(scope.share());assertEquals(1L,scope.grantRevision());
                String attempt,turn,digest;
                try(var usage=db.rawQuery("SELECT id,turn_id,status,model,official_provider,prompt_tokens,completion_tokens,cache_hit_tokens,purpose FROM usage_events WHERE world_id=? AND instance_id=? AND conversation_id=? AND turn_id LIKE 'reminder-%'",
                        new Object[]{w,actor,scope.conversationId()})){
                    assertTrue(usage.moveToFirst());attempt=usage.getString(0);turn=usage.getString(1);
                    assertTrue(attempt.matches("attempt-[0-9a-f-]{36}"));assertTrue(turn.matches("reminder-[0-9a-f-]{36}"));
                    assertEquals("succeeded",usage.getString(2));assertEquals("p7-offline-rehearsal",usage.getString(3));assertEquals(0,usage.getInt(4));
                    assertEquals(9L,usage.getLong(5));assertEquals(1L,usage.getLong(6));assertTrue(usage.isNull(7));assertEquals("life",usage.getString(8));
                    var values=new org.json.JSONArray();for(int col=0;col<usage.getColumnCount();col++)values.put(usage.isNull(col)?JSONObject.NULL:usage.getString(col));
                    digest=KanataDurableTxControl.sha256Hex(values.toString().getBytes(StandardCharsets.UTF_8));assertFalse(usage.moveToNext());
                }
                String revisionDigest;
                try(var row=db.rawQuery("SELECT revision,content,deleted FROM messages WHERE world_id=? AND conversation_id=? AND id=?",new Object[]{w,g,revMessage})){
                    assertTrue(row.moveToFirst());assertEquals(3L,row.getLong(0));assertEquals("（已删除的原始记录）",row.getString(1));assertEquals(1,row.getInt(2));assertFalse(row.moveToNext());
                }
                try(var audit=db.rawQuery("SELECT previous_revision,next_revision,json_extract(previous_json,'$.content'),json_extract(next_json,'$.content'),json_extract(next_json,'$.deleted') FROM message_audits WHERE world_id=? AND message_id=? ORDER BY next_revision",new Object[]{w,revMessage})){
                    boolean edit=false,deleted=false;var rows=new org.json.JSONArray();
                    while(audit.moveToNext()){
                        if(audit.getLong(1)==2L){assertEquals(1L,audit.getLong(0));assertFalse(edit);edit=true;}
                        if(audit.getLong(1)==3L){assertEquals(2L,audit.getLong(0));assertFalse(deleted);deleted=true;}
                        assertEquals("（已删除的原始记录）",audit.getString(2));assertEquals("（已删除的原始记录）",audit.getString(3));assertEquals(1,audit.getInt(4));
                        var value=new org.json.JSONArray();for(int col=0;col<audit.getColumnCount();col++)value.put(audit.isNull(col)?JSONObject.NULL:audit.getString(col));rows.put(value);assertTrue(rows.length()<=3);
                    }
                    assertTrue(edit&&deleted);revisionDigest=KanataDurableTxControl.sha256Hex(rows.toString().getBytes(StandardCharsets.UTF_8));
                }
                var policy=KanataP7NativeGroupLimits.read(db,catalog,guard,w,g);
                assertEquals(1,policy.maxSpeakers());assertEquals(1,policy.maxMessages());
                var limited=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,w,g,limitSource);assertNotNull(limited);
                var limitedReply=tx.one(KanataP7NativeTurnWrite.Statement.REPLY_SOURCE,w,g,limitReply);assertNotNull(limitedReply);
                assertEquals(limitSource,limitedReply.get("reply_to_message_id"));assertEquals(limited.get("revision"),limitedReply.get("reply_to_revision"));
                assertEquals(limited.get("turn_id"),limitedReply.get("turn_id"));assertTrue(actors.contains((String)limitedReply.get("sender_id")));
                assertEquals("完整上下文离线模型回复",limitedReply.get("content"));
                try(var count=db.rawQuery("SELECT count(*) FROM messages WHERE world_id=? AND conversation_id=? AND reply_to_message_id=?",new Object[]{w,g,limitSource})){
                    assertTrue(count.moveToFirst());assertEquals(1L,count.getLong(0));assertFalse(count.moveToNext());
                }
                String policyDigest;
                try(var rows=db.rawQuery("SELECT id,instance_id,status,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",new Object[]{w,g,limited.get("turn_id")})){
                    assertTrue(rows.moveToFirst());assertEquals(limitedReply.get("sender_id"),rows.getString(1));
                    assertEquals("succeeded",rows.getString(2));assertEquals(12L,rows.getLong(3));assertEquals(4L,rows.getLong(4));
                    var value=new org.json.JSONArray().put(limitSource).put(limitReply).put(policy.revision()).put(policy.maxSpeakers()).put(policy.maxMessages());
                    for(int col=0;col<rows.getColumnCount();col++)value.put(rows.getString(col));
                    assertFalse(rows.moveToNext());policyDigest=KanataDurableTxControl.sha256Hex(value.toString().getBytes(StandardCharsets.UTF_8));
                }
                guard.check();return new RestoredLifeProof(actor,scope.bindingRevision(),scope.grantRevision(),attempt,turn,digest,revisionDigest,policy.revision(),policyDigest);
            });
        }finally{java.util.Arrays.fill(password,'\0');}
        if(cold){
            assertEquals(args.getString("p7RestoredLifeActor"),proof.actor());
            assertEquals(Long.parseLong(args.getString("p7RestoredLifeBindingRevision")),proof.bindingRevision());
            assertEquals(Long.parseLong(args.getString("p7RestoredLifeGrantRevision")),proof.grantRevision());
            assertEquals(args.getString("p7RestoredLifeAttempt"),proof.attempt());assertEquals(args.getString("p7RestoredLifeTurn"),proof.turn());
            assertEquals(args.getString("p7RestoredLifeDigest"),proof.digest());
            assertEquals(args.getString("p7RestoredRevisionDigest"),proof.revisionDigest());
            assertEquals(Long.parseLong(args.getString("p7RestoredPolicyRevision")),proof.policyRevision());
            assertEquals(args.getString("p7RestoredPolicyDigest"),proof.policyDigest());
        }
        String hash=KanataDurableTxControl.sha256FileHex(file);if(cold)assertEquals(oldHash,hash);else assertNotEquals(oldHash,hash);
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var marker=new android.os.Bundle();marker.putString("ordinaryRestoredGroupPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryRestoredGroupHead",before.headRecord.recordDigest);marker.putString("ordinaryRestoredGroupWorld",world);marker.putString("ordinaryRestoredGroupConversation",group);
        marker.putString("ordinaryRestoredGroupSource",source);marker.putString("ordinaryRestoredGroupReply1",replies.get(0));marker.putString("ordinaryRestoredGroupReply2",replies.get(1));marker.putString("ordinaryRestoredGroupDb",hash);
        marker.putString("ordinaryRestoredLifeActor",proof.actor());marker.putString("ordinaryRestoredLifeBindingRevision",String.valueOf(proof.bindingRevision()));
        marker.putString("ordinaryRestoredLifeGrantRevision",String.valueOf(proof.grantRevision()));marker.putString("ordinaryRestoredLifeAttempt",proof.attempt());
        marker.putString("ordinaryRestoredLifeTurn",proof.turn());marker.putString("ordinaryRestoredLifeDigest",proof.digest());
        marker.putString("ordinaryRestoredRevisionMessage",revisionMessage);marker.putString("ordinaryRestoredRevisionDigest",proof.revisionDigest());
        marker.putString("ordinaryRestoredPolicySource",policySource);marker.putString("ordinaryRestoredPolicyReply",policyReply);
        marker.putString("ordinaryRestoredPolicyRevision",String.valueOf(proof.policyRevision()));marker.putString("ordinaryRestoredPolicyDigest",proof.policyDigest());
        marker.putString("ordinaryRestoredLifeExact","true");marker.putString("ordinaryRestoredLifeCold",String.valueOf(cold));
        instr.sendStatus(0,marker);
    }

    private static final String UI_REPLY_SOURCE = "应用界面合成回复专项来源";

    private static String uiRowsWith(String text) {
        return "Array.from(document.querySelectorAll('[data-test=p7-native-messages] li')).filter(e=>e.textContent==="
                + JSONObject.quote(text) + ")";
    }

    private static String uiRowId(ActivityScenario<MainActivity> ui, String expression) throws Exception {
        Object id = new org.json.JSONTokener(eval(ui, expression + ".dataset.id")).nextValue();
        assertTrue(id instanceof String);
        return (String) id;
    }

    private static final String FRESH_SYNTHETIC_UI_SOURCE = "首次建库原生界面合成回复来源";

    @Test public void ordinaryFreshSyntheticReplyUiRoundTrip() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var args = InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context = instr.getTargetContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean cold = "true".equals(args.getString("p7FreshSyntheticUiCold"));
        String password = "Synthetic-P7-ordinary-stage-4681";
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        JSONObject fixture;
        try (var in = instr.getContext().getAssets().open("kanata-p7-send-fixture.json")) {
            fixture = new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world = fixture.getString("worldId"), conversation = fixture.getString("conversationId");
        String sourceId, replyId;
        String responses = uiRowsWith(KanataP7NativePrivateReply.SYNTHETIC_RESPONSE);
        String sources = uiRowsWith(FRESH_SYNTHETIC_UI_SOURCE);
        try (var ui = ActivityScenario.launch(MainActivity.class)) {
            waitDom(ui,control("p7-native-chat-rehearsal"));
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog(password);
            choose(ui,"p7-native-world",world);
            choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
            if (!cold) {
                assertEquals("1",eval(ui,responses+".length")); // native-only prior rehearsal
                assertEquals("0",eval(ui,sources+".length"));
                String previous = uiRowId(ui,responses+"[0]");
                assertEquals(args.getString("p7FreshPriorReplyId"),previous);
                eval(ui,"(function(){const el="+control("p7-native-draft")+";el.value="+JSONObject.quote(FRESH_SYNTHETIC_UI_SOURCE)
                        +";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");
                waitDom(ui,sources+".length===1");
                waitDom(ui,control("p7-native-synthetic-reply")+"&&!"+control("p7-native-synthetic-reply")+".disabled");
                sourceId = uiRowId(ui,sources+"[0]");

                // Prepare through the real Capacitor bridge, then background the
                // activity before attempting the old ticket. No assistant write.
                clickControl(ui,"p7-native-chat-lock");
                waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
                var adoption = adopt(ui,password);
                assertTrue(adoption.getBoolean("ok"));
                var oldSession = adoption.getJSONObject("value");
                var prepared = command(ui,oldSession,new JSONObject().put("type","prepareSyntheticReply")
                        .put("worldId",world).put("conversationId",conversation).put("sourceId",sourceId));
                assertTrue(prepared.getBoolean("ok"));
                var data = prepared.getJSONObject("value").getJSONObject("data");
                assertEquals(sourceId,data.getString("sourceId"));
                var oldCommit = new JSONObject().put("type","commitSyntheticReply").put("worldId",world)
                        .put("conversationId",conversation).put("ticket",data.getString("ticket"));
                ui.moveToState(Lifecycle.State.STARTED);
                ui.moveToState(Lifecycle.State.RESUMED);
                assertFalse(command(ui,oldSession,oldCommit).getBoolean("ok"));
                clickControl(ui,"p7-native-chat-unlock");
                enterDialog(password);
                choose(ui,"p7-native-world",world);
                choose(ui,"p7-native-conversation",conversation);
                waitDom(ui,sources+".length===1");
                assertEquals("1",eval(ui,responses+".length"));
                assertEquals(sourceId,uiRowId(ui,sources+"[0]"));

                // Actual app control drives a new prepare/commit and readback,
                // with no model or renderer-supplied assistant text.
                clickControl(ui,"p7-native-synthetic-reply");
                waitDom(ui,responses+".length===2");
                replyId = uiRowId(ui,responses+"[1]");
                assertNotEquals(previous,replyId);
                assertEquals("true",eval(ui,control("p7-native-synthetic-reply")+".disabled"));
                assertEquals("1",eval(ui,sources+".length"));
            } else {
                waitDom(ui,sources+".length===1&&"+responses+".length===2");
                sourceId = uiRowId(ui,sources+"[0]");
                replyId = uiRowId(ui,responses+"[1]");
                assertEquals(args.getString("p7FreshSyntheticUiSourceId"),sourceId);
                assertEquals(args.getString("p7FreshSyntheticUiReplyId"),replyId);
                assertEquals("true",eval(ui,control("p7-native-synthetic-reply")+".disabled"));
            }
            assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null"));
            clickControl(ui,"p7-native-chat-lock");
            waitDom(ui,"!"+control("p7-native-messages"));
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
        }
        // The visible exact assistant ID must be the native source-linked reply.
        KanataSqlitePlugin.closeAdmission();
        long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] nativePassword = password.toCharArray();
        try (var session = KanataDurableTxControl.openOrdinaryActiveConversationSession(context,instr.getContext(),
                nativePassword,sqliteEpoch,writerEpoch,()->true)) {
            assertNotNull(session);
            JSONObject catalog;
            try(var in=context.getAssets().open("kanata-sqlite-catalog.json")){
                catalog=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
            }
            var receipt=(KanataP7NativePrivateReply.Receipt)session.backup((db,guard)->
                KanataP7NativePrivateReply.verifyCold(KanataP7NativeTurnSqlTransaction.observe(db,catalog),
                    guard,world,conversation,sourceId));
            assertEquals(replyId,receipt.messageId());
        } finally { java.util.Arrays.fill(nativePassword,'\0'); }
        var after = KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var status = new android.os.Bundle();
        status.putString("ordinaryFreshSyntheticUiPid",String.valueOf(Process.myPid()));
        status.putString("ordinaryFreshSyntheticUiCold",String.valueOf(cold));
        status.putString("ordinaryFreshSyntheticUiSourceId",sourceId);
        status.putString("ordinaryFreshSyntheticUiReplyId",replyId);
        instr.sendStatus(0,status);
    }

    @Test public void ordinaryNativeSyntheticReplyUiRoundTrip() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var args = InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context = instr.getTargetContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(args.getString("p7MigratedRotationRollback"));
        boolean cold = "true".equals(args.getString("p7SyntheticReplyUiCold"));
        String password = rollback ? "字🙂-test-only" : "轮换🙂-next-only";
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO",before.reasonCode);
        var unchosen = rollback ? before.headRecord.targetGeneration : before.headRecord.previousGeneration;
        var unchosenDb = KanataDurableTxControl.generationDbFile(root,unchosen.generationId);
        String unchosenHash = KanataDurableTxControl.sha256FileHex(unchosenDb);
        JSONObject fixture;
        try (var in = instr.getContext().getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
            fixture = new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world = fixture.getString("worldId"), conversation = fixture.getString("conversationId");
        String sourceId, replyId;
        String responses = uiRowsWith(KanataP7NativePrivateReply.SYNTHETIC_RESPONSE);
        String sources = uiRowsWith(UI_REPLY_SOURCE);
        try (var ui = ActivityScenario.launch(MainActivity.class)) {
            waitDom(ui,control("p7-native-chat-rehearsal"));
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog(password);
            choose(ui,"p7-native-world",world);
            choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
            if (!cold) {
                assertEquals("1",eval(ui,responses+".length")); // native-only prior rehearsal
                assertEquals("0",eval(ui,sources+".length"));
                String previous = uiRowId(ui,responses+"[0]");
                eval(ui,"(function(){const el="+control("p7-native-draft")+";el.value="+JSONObject.quote(UI_REPLY_SOURCE)
                        +";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");
                waitDom(ui,sources+".length===1");
                waitDom(ui,control("p7-native-synthetic-reply")+"&&!"+control("p7-native-synthetic-reply")+".disabled");
                sourceId = uiRowId(ui,sources+"[0]");

                // Prepare through the real Capacitor bridge, then background the
                // activity before attempting the old ticket. No assistant write.
                clickControl(ui,"p7-native-chat-lock");
                waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
                var adoption = adopt(ui,password);
                assertTrue(adoption.getBoolean("ok"));
                var oldSession = adoption.getJSONObject("value");
                var prepared = command(ui,oldSession,new JSONObject().put("type","prepareSyntheticReply")
                        .put("worldId",world).put("conversationId",conversation).put("sourceId",sourceId));
                assertTrue(prepared.getBoolean("ok"));
                var data = prepared.getJSONObject("value").getJSONObject("data");
                assertEquals(sourceId,data.getString("sourceId"));
                var oldCommit = new JSONObject().put("type","commitSyntheticReply").put("worldId",world)
                        .put("conversationId",conversation).put("ticket",data.getString("ticket"));
                ui.moveToState(Lifecycle.State.STARTED);
                ui.moveToState(Lifecycle.State.RESUMED);
                assertFalse(command(ui,oldSession,oldCommit).getBoolean("ok"));
                clickControl(ui,"p7-native-chat-unlock");
                enterDialog(password);
                choose(ui,"p7-native-world",world);
                choose(ui,"p7-native-conversation",conversation);
                waitDom(ui,sources+".length===1");
                assertEquals("1",eval(ui,responses+".length"));
                assertEquals(sourceId,uiRowId(ui,sources+"[0]"));

                // Actual app control drives a new prepare/commit and readback,
                // with no model or renderer-supplied assistant text.
                clickControl(ui,"p7-native-synthetic-reply");
                waitDom(ui,responses+".length===2");
                replyId = uiRowId(ui,responses+"[1]");
                assertNotEquals(previous,replyId);
                assertEquals("true",eval(ui,control("p7-native-synthetic-reply")+".disabled"));
                assertEquals("1",eval(ui,sources+".length"));
            } else {
                waitDom(ui,sources+".length===1&&"+responses+".length===2");
                sourceId = uiRowId(ui,sources+"[0]");
                replyId = uiRowId(ui,responses+"[1]");
                assertEquals("true",eval(ui,control("p7-native-synthetic-reply")+".disabled"));
            }
            assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null"));
            clickControl(ui,"p7-native-chat-lock");
            waitDom(ui,"!"+control("p7-native-messages"));
            waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
        }
        // The visible exact assistant ID must be the native source-linked reply.
        KanataSqlitePlugin.closeAdmission();
        long sqliteEpoch = KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();
        long writerEpoch = KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();
        KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] nativePassword = password.toCharArray();
        try (var session = KanataDurableTxControl.openRestoredConversationSession(context,instr.getContext(),
                nativePassword,sqliteEpoch,writerEpoch,()->true)) {
            assertNotNull(session);
            assertEquals(replyId,session.verifyPrivateReplyCold(world,conversation,sourceId).messageId());
        } finally { java.util.Arrays.fill(nativePassword,'\0'); }
        var after = KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO",after.reasonCode);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertEquals(unchosenHash,KanataDurableTxControl.sha256FileHex(unchosenDb));
        var status = new android.os.Bundle();
        status.putString(cold ? "ordinaryNativeSyntheticReplyUiColdPid" : "ordinaryNativeSyntheticReplyUiCommitPid",String.valueOf(Process.myPid()));
        instr.sendStatus(0,status);
    }

    @Test public void ordinaryCapacitorChatRoundTrip() throws Exception {
        var instr = InstrumentationRegistry.getInstrumentation();
        var context = instr.getTargetContext();
        var args = InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")), Process.myPid());
        boolean rollback = "true".equals(args.getString("p7MigratedRotationRollback"));
        boolean writing = "true".equals(args.getString("p7CapacitorChatWrite"));
        String password = rollback ? "字🙂-test-only" : "轮换🙂-next-only";
        String wrong = rollback ? "轮换🙂-next-only" : "字🙂-test-only";
        var root = KanataDurableTxControl.defaultControlRoot(context);
        var before = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", before.reasonCode);
        var unchosen = rollback ? before.headRecord.targetGeneration : before.headRecord.previousGeneration;
        var unchosenDb = KanataDurableTxControl.generationDbFile(root, unchosen.generationId);
        String unchosenHash = KanataDurableTxControl.sha256FileHex(unchosenDb);
        JSONObject fixture;
        try (var in = instr.getContext().getAssets().open("kanata-p7-migrated-chat-fixture.json")) {
            fixture = new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
        String world = fixture.getString("worldId"), conversation = fixture.getString("conversationId");
        var read = read(world, conversation);
        var send = send(world, conversation, SOURCE);
        var fake = new JSONObject().put("state", "READY").put("lease", "forged").put("revision", 1);
        try (var ui = ActivityScenario.launch(MainActivity.class)) {
            ready(ui);
            assertFalse(command(ui, fake, send).getBoolean("ok"));
            // Password supplied as a JS field must be rejected without a native dialog.
            launch(ui, "adopt", new JSONObject().put("password", "forged"));
            assertFalse(result(ui).getBoolean("ok"));
            assertFalse(adopt(ui, wrong).getBoolean("ok"));
            var response = adopt(ui, password);
            assertTrue(response.getBoolean("ok"));
            var session = response.getJSONObject("value");
            assertEquals("READY", session.getString("state"));
            assertEquals(3, session.length());
            var worlds = command(ui, session, new JSONObject().put("type", "listWorlds"));
            assertTrue(worlds.getBoolean("ok"));
            var worldRows = worlds.getJSONObject("value").getJSONObject("data").getJSONArray("entries");
            boolean foundWorld = false;
            for (int i = 0; i < worldRows.length(); i++) {
                var row = worldRows.getJSONObject(i);
                assertEquals(2, row.length());
                if (world.equals(row.getString("id"))) foundWorld = true;
            }
            assertTrue(foundWorld);
            var conversations = command(ui, session, new JSONObject().put("type", "listConversations").put("worldId", world));
            assertTrue(conversations.getBoolean("ok"));
            var data = conversations.getJSONObject("value").getJSONObject("data");
            assertEquals(world, data.getString("worldId"));
            var entries = data.getJSONArray("entries");
            boolean foundConversation = false;
            for (int i = 0; i < entries.length(); i++) {
                var row = entries.getJSONObject(i);
                assertEquals(2, row.length());
                if (conversation.equals(row.getString("id"))) foundConversation = true;
            }
            assertTrue(foundConversation);
            var noWorld = command(ui, session, new JSONObject().put("type", "listConversations").put("worldId", "different-world"));
            assertTrue(noWorld.getBoolean("ok"));
            assertEquals(0, noWorld.getJSONObject("value").getJSONObject("data").getJSONArray("entries").length());
            String message = findSource(command(ui, session, read));
            if (writing) {
                assertNull(message);
                var actual = command(ui, session, send);
                assertTrue(actual.getBoolean("ok"));
                var receipt = actual.getJSONObject("value").getJSONObject("data");
                assertEquals(world, receipt.getString("worldId"));
                assertEquals(conversation, receipt.getString("conversationId"));
                message = receipt.getString("messageId");
            }
            assertNotNull(message);
            assertEquals(message, findSource(command(ui, session, read)));
            launch(ui, "revoke", new JSONObject());
            assertTrue(result(ui).getBoolean("ok"));
            assertFalse(command(ui, session, send).getBoolean("ok"));
            response = adopt(ui, password);
            assertTrue(response.getBoolean("ok"));
            var fresh = response.getJSONObject("value");
            assertNotEquals(session.getString("lease"), fresh.getString("lease"));
            assertEquals(message, findSource(command(ui, fresh, read)));
            ui.moveToState(Lifecycle.State.STARTED);
            ui.moveToState(Lifecycle.State.RESUMED);
            assertFalse(command(ui, fresh, send).getBoolean("ok"));
        }
        var after = KanataDurableTxControl.probe(context, root, null, null);
        assertEquals(before.headRecord.recordDigest, after.headRecord.recordDigest);
        assertEquals("P7_MIGRATED_RESTORE_FINALIZED_VETO", after.reasonCode);
        assertEquals(unchosenHash, KanataDurableTxControl.sha256FileHex(unchosenDb));
        assertThrows(KanataDurableTxControl.TxControlException.class,
                () -> KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var status = new android.os.Bundle();
        status.putString(writing ? "ordinaryCapacitorChatWritePid" : "ordinaryCapacitorChatColdPid", String.valueOf(Process.myPid()));
        instr.sendStatus(0, status);
    }
    private static final String FULL_UI_SOURCE="完整应用界面回复专项来源";
    private static final String FULL_UI_RESPONSE="完整上下文离线模型回复";

    @Test public void ordinaryNativeFullProviderUiRoundTrip() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();
        var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean rollback="true".equals(args.getString("p7MigratedRotationRollback"));
        boolean cold="true".equals(args.getString("p7FullProviderUiCold"));
        boolean migrated="true".equals(args.getString("p7BeforeRotation"));
        String password=migrated||rollback?"字🙂-test-only":"轮换🙂-next-only";
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(migrated?"P7_ORDINARY_LEGACY_MIGRATION_VETO":"P7_MIGRATED_RESTORE_FINALIZED_VETO",before.reasonCode);
        if(migrated)assertTrue(KanataDurableTxControl.isActiveMigratedConversationRehearsal(context,instr.getContext()));
        var unchosen=migrated?null:rollback?before.headRecord.targetGeneration:before.headRecord.previousGeneration;
        var unchosenDb=unchosen==null?null:KanataDurableTxControl.generationDbFile(root,unchosen.generationId);
        String unchosenHash=unchosenDb==null?null:KanataDurableTxControl.sha256FileHex(unchosenDb);
        JSONObject fixture;
        try(var in=instr.getContext().getAssets().open("kanata-p7-migrated-chat-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String coldId=null;
        if(cold){
            // Separate process and authenticated native read-only worker before
            // mounting the UI. Verify one scoped source, assistant and durable
            // actual-token usage row; no raw SQL exposed to the renderer.
            KanataSqlitePlugin.closeAdmission();
            long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            char[] pwd=password.toCharArray();
            try(KanataDurableTxControl.NativeReplySession session=migrated?
                    KanataDurableTxControl.openMigratedConversationSession(context,instr.getContext(),pwd,se,we,()->true):
                    KanataDurableTxControl.openRestoredConversationSession(context,instr.getContext(),pwd,se,we,()->true)){
                assertNotNull(session);
                coldId=(String)session.backup((db,guard)->{
                    guard.check();
                    assertTrue(db.isReadOnly());
                    String source,turn;
                    try(var row=db.rawQuery("SELECT id,turn_id FROM messages WHERE world_id=? AND conversation_id=? AND role='user' AND content=?",
                            new Object[]{world,conversation,FULL_UI_SOURCE})){
                        assertTrue(row.moveToFirst());source=row.getString(0);turn=row.getString(1);assertFalse(row.moveToNext());
                    }
                    String reply;
                    try(var row=db.rawQuery("SELECT id,turn_id,reply_to_revision FROM messages WHERE world_id=? AND conversation_id=? AND role='assistant' AND reply_to_message_id=? AND content=?",
                            new Object[]{world,conversation,source,FULL_UI_RESPONSE})){
                        assertTrue(row.moveToFirst());reply=row.getString(0);assertEquals(turn,row.getString(1));assertEquals(1,row.getInt(2));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT status,model,prompt_tokens,completion_tokens,instance_id,finished_at FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",
                            new Object[]{world,conversation,turn})){
                        assertTrue(row.moveToFirst());assertEquals("succeeded",row.getString(0));
                        assertEquals("p7-offline-rehearsal",row.getString(1));
                        assertEquals(12,row.getInt(2));assertEquals(4,row.getInt(3));
                        assertFalse(row.isNull(4));assertFalse(row.isNull(5));assertFalse(row.moveToNext());
                    }
                    guard.check();return reply;
                });
            }finally{java.util.Arrays.fill(pwd,'\0');}
        }
        String replyId;
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-rehearsal"));
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog(password);
            choose(ui,"p7-native-world",world);
            choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
            String sources=uiRowsWith(FULL_UI_SOURCE),responses=uiRowsWith(FULL_UI_RESPONSE);
            if(!cold){
                assertEquals("0",eval(ui,sources+".length"));
                assertEquals("0",eval(ui,responses+".length"));
                eval(ui,"(function(){const el="+control("p7-native-draft")+";el.value="+JSONObject.quote(FULL_UI_SOURCE)
                        +";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");
                waitDom(ui,sources+".length===1");
                var sourceId=uiRowId(ui,sources+"[0]");
                // An authenticated but uncompleted provider plan cannot accept
                // a renderer response; the native usage-success gate owns it.
                clickControl(ui,"p7-native-chat-lock");
                waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
                var adoption=adopt(ui,password);
                assertTrue(adoption.getBoolean("ok"));
                var oldSession=adoption.getJSONObject("value");
                var prepared=command(ui,oldSession,new JSONObject().put("type","prepareFullReply").put("worldId",world)
                        .put("conversationId",conversation).put("sourceId",sourceId));
                assertTrue(prepared.getBoolean("ok"));
                var preparedData=prepared.getJSONObject("value").getJSONObject("data");
                assertEquals(sourceId,preparedData.getString("sourceId"));
                assertTrue(preparedData.getJSONArray("messages").length()>1);
                assertFalse(command(ui,oldSession,new JSONObject().put("type","commitFullReply").put("worldId",world)
                        .put("conversationId",conversation).put("ticket",preparedData.getString("ticket"))
                        .put("responseContent","未记录用量的伪造回复")).getBoolean("ok"));
                clickControl(ui,"p7-native-chat-unlock");
                enterDialog(password);
                choose(ui,"p7-native-world",world);
                choose(ui,"p7-native-conversation",conversation);
                waitDom(ui,sources+".length===1");
                assertEquals("0",eval(ui,responses+".length"));
                assertEquals("0",eval(ui,uiRowsWith("未记录用量的伪造回复")+".length"));
                clickControl(ui,"p7-native-full-reply");
                waitDom(ui,responses+".length===1");
            }else waitDom(ui,sources+".length===1&&"+responses+".length===1");
            replyId=uiRowId(ui,responses+"[0]");
            if(cold)assertEquals(coldId,replyId);
            assertEquals("1",eval(ui,sources+".length"));
            waitDom(ui,control("p7-native-full-reply")+".disabled");
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        if(unchosenDb!=null)assertEquals(unchosenHash,KanataDurableTxControl.sha256FileHex(unchosenDb));
        if(migrated)assertTrue(KanataDurableTxControl.isActiveMigratedConversationRehearsal(context,instr.getContext()));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var status=new android.os.Bundle();
        status.putString(cold?"ordinaryNativeFullProviderUiColdPid":"ordinaryNativeFullProviderUiCommitPid",String.valueOf(Process.myPid()));
        status.putString("ordinaryNativeFullProviderUiReplyId",replyId);
        if(cold)status.putString("ordinaryNativeFullProviderUsageColdVerified","true");
        instr.sendStatus(0,status);
    }

    @Test public void ordinaryFreshFullProviderUiRoundTrip() throws Exception {
        var instr=InstrumentationRegistry.getInstrumentation();
        var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7FreshFullProviderUiCold"));
        String password="Synthetic-P7-ordinary-stage-4681";
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        assertTrue(KanataDurableTxControl.isActiveOrdinaryConversationRehearsal(context,instr.getContext()));
        JSONObject fixture;
        try(var in=instr.getContext().getAssets().open("kanata-p7-send-fixture.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        String world=fixture.getString("worldId"),conversation=fixture.getString("conversationId");
        String coldId=null;
        if(cold){
            // Separate process and authenticated native read-only worker before
            // mounting the UI. Verify one scoped source, assistant and durable
            // actual-token usage row; no raw SQL exposed to the renderer.
            KanataSqlitePlugin.closeAdmission();
            long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();
            long we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();
            KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            char[] pwd=password.toCharArray();
            try(KanataDurableTxControl.NativeReplySession session=
                    KanataDurableTxControl.openOrdinaryActiveConversationSession(context,instr.getContext(),pwd,se,we,()->true)){
                assertNotNull(session);
                coldId=(String)session.backup((db,guard)->{
                    guard.check();
                    assertTrue(db.isReadOnly());
                    String source,turn;
                    try(var row=db.rawQuery("SELECT id,turn_id FROM messages WHERE world_id=? AND conversation_id=? AND role='user' AND content=?",
                            new Object[]{world,conversation,FULL_UI_SOURCE})){
                        assertTrue(row.moveToFirst());source=row.getString(0);turn=row.getString(1);assertFalse(row.moveToNext());
                        assertEquals(args.getString("p7FreshFullSourceId"),source);
                    }
                    String reply;
                    try(var row=db.rawQuery("SELECT id,turn_id,reply_to_revision FROM messages WHERE world_id=? AND conversation_id=? AND role='assistant' AND reply_to_message_id=? AND content=?",
                            new Object[]{world,conversation,source,FULL_UI_RESPONSE})){
                        assertTrue(row.moveToFirst());reply=row.getString(0);assertEquals(turn,row.getString(1));assertEquals(1,row.getInt(2));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT status,model,prompt_tokens,completion_tokens,instance_id,finished_at FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",
                            new Object[]{world,conversation,turn})){
                        assertTrue(row.moveToFirst());assertEquals("succeeded",row.getString(0));
                        assertEquals("p7-offline-rehearsal",row.getString(1));
                        assertEquals(12,row.getInt(2));assertEquals(4,row.getInt(3));
                        assertFalse(row.isNull(4));assertFalse(row.isNull(5));assertFalse(row.moveToNext());
                    }
                    guard.check();return reply;
                });
            }finally{java.util.Arrays.fill(pwd,'\0');}
        }
        String replyId, sourceId;
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,control("p7-native-chat-rehearsal"));
            clickControl(ui,"p7-native-chat-unlock");
            enterDialog(password);
            choose(ui,"p7-native-world",world);
            choose(ui,"p7-native-conversation",conversation);
            waitDom(ui,control("p7-native-draft")+"&&!"+control("p7-native-draft")+".disabled");
            String sources=uiRowsWith(FULL_UI_SOURCE),responses=uiRowsWith(FULL_UI_RESPONSE);
            if(!cold){
                assertEquals("0",eval(ui,sources+".length"));
                assertEquals("0",eval(ui,responses+".length"));
                eval(ui,"(function(){const el="+control("p7-native-draft")+";el.value="+JSONObject.quote(FULL_UI_SOURCE)
                        +";el.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickControl(ui,"p7-native-save");
                waitDom(ui,sources+".length===1");
                sourceId=uiRowId(ui,sources+"[0]");
                // An authenticated but uncompleted provider plan cannot accept
                // a renderer response; the native usage-success gate owns it.
                clickControl(ui,"p7-native-chat-lock");
                waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
                var adoption=adopt(ui,password);
                assertTrue(adoption.getBoolean("ok"));
                var oldSession=adoption.getJSONObject("value");
                var prepared=command(ui,oldSession,new JSONObject().put("type","prepareFullReply").put("worldId",world)
                        .put("conversationId",conversation).put("sourceId",sourceId));
                assertTrue(prepared.getBoolean("ok"));
                var preparedData=prepared.getJSONObject("value").getJSONObject("data");
                assertEquals(sourceId,preparedData.getString("sourceId"));
                var prompt=preparedData.getJSONArray("messages");
                assertTrue(prompt.length()>1);
                boolean sourceSeen=false;
                for(int i=0;i<prompt.length();i++){
                    var row=prompt.getJSONObject(i);
                    if("user".equals(row.getString("role")) && row.getString("content").contains(FULL_UI_SOURCE))
                        sourceSeen=true;
                }
                assertTrue(sourceSeen);
                assertFalse(command(ui,oldSession,new JSONObject().put("type","commitFullReply").put("worldId",world)
                        .put("conversationId",conversation).put("ticket",preparedData.getString("ticket"))
                        .put("responseContent","未记录用量的伪造回复")).getBoolean("ok"));
                clickControl(ui,"p7-native-chat-unlock");
                enterDialog(password);
                choose(ui,"p7-native-world",world);
                choose(ui,"p7-native-conversation",conversation);
                waitDom(ui,sources+".length===1");
                assertEquals("0",eval(ui,responses+".length"));
                assertEquals("0",eval(ui,uiRowsWith("未记录用量的伪造回复")+".length"));
                clickControl(ui,"p7-native-full-reply");
                waitDom(ui,responses+".length===1");
            }else {
                waitDom(ui,sources+".length===1&&"+responses+".length===1");
                sourceId=uiRowId(ui,sources+"[0]");
                assertEquals(args.getString("p7FreshFullSourceId"),sourceId);
            }
            replyId=uiRowId(ui,responses+"[0]");
            if(cold){
                assertEquals(coldId,replyId);
                assertEquals(args.getString("p7FreshFullReplyId"),replyId);
            }
            assertEquals("1",eval(ui,sources+".length"));
            waitDom(ui,control("p7-native-full-reply")+".disabled");
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        assertTrue(KanataDurableTxControl.isActiveOrdinaryConversationRehearsal(context,instr.getContext()));
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var status=new android.os.Bundle();
        status.putString("ordinaryFreshFullUiPid",String.valueOf(Process.myPid()));
        status.putString("ordinaryFreshFullUiCold",String.valueOf(cold));
        status.putString("ordinaryFreshFullUiSourceId",sourceId);
        status.putString("ordinaryFreshFullUiReplyId",replyId);
        if(cold)status.putString("ordinaryFreshFullUsageColdVerified","true");
        instr.sendStatus(0,status);
    }

    private static void waitNativeEnrollmentSealed(ActivityScenario<MainActivity> ui)throws Exception{
        long deadline=android.os.SystemClock.elapsedRealtime()+180_000;
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            String status=eval(ui,"document.body.innerText.includes('首次建库已安全封存')?'SEALED':"+control("p7-native-fresh-enroll")+"?'FRESH':"+control("p7-native-chat-probe")+"&&!"+control("p7-native-chat-probe")+".disabled?'BLOCKED':'WAITING'");
            if("\"SEALED\"".equals(status))return;
            if("\"BLOCKED\"".equals(status)||"\"FRESH\"".equals(status))throw new AssertionError("P7_NATIVE_ENROLLMENT_TERMINAL_REFUSED");
            Thread.sleep(200);
        }
        throw new AssertionError("P7_NATIVE_ENROLLMENT_RUNTIME_WATCHDOG_NO_RESULT");
    }

    @Test public void ordinaryAppNativeEnrollmentDoubleConfirmationAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var companion=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,companion);
        final boolean cold="true".equals(args.getString("p7AppEnrollmentCold"));
        final String password="Synthetic-P7-ordinary-ui-enrollment";
        final var root=KanataDurableTxControl.defaultControlRoot(context);
        final var marker=new java.io.File(context.getNoBackupFilesDir(),KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        if(!cold){
            assertTrue(KanataP7OrdinaryEnrollmentHost.advisoryFresh(context,companion));
            assertFalse(marker.exists());
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                waitDom(ui,control("p7-native-chat-rehearsal"));
                clickControl(ui,"p7-native-fresh-enroll");
                onView(withId(android.R.id.button2)).inRoot(isDialog()).perform(click());
                waitDom(ui,control("p7-native-fresh-enroll")+"&&!"+control("p7-native-fresh-enroll")+".disabled");
                assertFalse(marker.exists());assertFalse(new java.io.File(root,"head.json").exists());
                clickControl(ui,"p7-native-fresh-enroll");
                ui.moveToState(androidx.lifecycle.Lifecycle.State.STARTED);
                ui.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
                waitDom(ui,control("p7-native-fresh-enroll")+"&&!"+control("p7-native-fresh-enroll")+".disabled");
                assertFalse(marker.exists());assertFalse(new java.io.File(root,"head.json").exists());
                clickControl(ui,"p7-native-fresh-enroll");enterDialog(password);enterDialog("different-native-fixture");
                waitDom(ui,control("p7-native-fresh-enroll")+"&&!"+control("p7-native-fresh-enroll")+".disabled");
                assertFalse(marker.exists());assertFalse(new java.io.File(root,"head.json").exists());
                assertFalse(new java.io.File(root,"installation.json").exists());
                assertFalse(new java.io.File(root,"generations").exists());
                clickControl(ui,"p7-native-fresh-enroll");enterDialog(password);enterDialog(password);
                waitNativeEnrollmentSealed(ui);
                assertFalse("true".equals(eval(ui,"Boolean("+control("p7-native-chat-unlock")+")")));
            }
        }else{
            assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        }
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertTrue(before.blocked);assertEquals("P7_ORDINARY_REHEARSAL_VETO",before.reasonCode);
        assertNotNull(before.headRecord);assertTrue(marker.isFile());
        var db=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(db),digest=before.headRecord.recordDigest;
        if(cold){
            assertEquals(args.getString("p7AppEnrollmentDb"),hash);assertEquals(args.getString("p7AppEnrollmentHead"),digest);
            char[] correct=password.toCharArray(),wrong="wrong-synthetic-fixture".toCharArray();
            try{
                assertFalse(KanataDurableTxControl.verifyOrdinaryEnrollmentRehearsal(context,companion,wrong));
                assertTrue(KanataDurableTxControl.verifyOrdinaryEnrollmentRehearsal(context,companion,correct));
            }finally{java.util.Arrays.fill(correct,'\0');java.util.Arrays.fill(wrong,'\0');}
            assertEquals(hash,KanataDurableTxControl.sha256FileHex(db));
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                waitDom(ui,"document.body.innerText.includes('首次建库已安全封存')");
                assertFalse("true".equals(eval(ui,"Boolean("+control("p7-native-fresh-enroll")+")")));
            }
        }
        assertEquals(digest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var proof=new android.os.Bundle();proof.putString("ordinaryAppEnrollmentUiPid",String.valueOf(Process.myPid()));
        proof.putString("ordinaryAppEnrollmentCold",String.valueOf(cold));proof.putString("ordinaryAppEnrollmentHead",digest);
        proof.putString("ordinaryAppEnrollmentDb",hash);proof.putString("ordinaryAppEnrollmentVeto","true");instr.sendStatus(0,proof);
    }

    private static void waitNativeEmptyActivation(ActivityScenario<MainActivity> ui)throws Exception{
        long deadline=android.os.SystemClock.elapsedRealtime()+180_000;
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            if("true".equals(eval(ui,"Boolean("+control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled)")))return;
            if("true".equals(eval(ui,"Boolean("+control("p7-native-fresh-activate")+"&&!"+control("p7-native-fresh-activate")+".disabled)")))throw new AssertionError("P7_NATIVE_ACTIVATION_REFUSED");
            Thread.sleep(200);
        }
        throw new AssertionError("P7_NATIVE_ACTIVATION_RUNTIME_WATCHDOG_NO_RESULT");
    }

    @Test public void ordinaryAppNativeEmptyActivationAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var companion=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,companion);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        final boolean cold="true".equals(args.getString("p7AppActivationCold"));
        final String password="Synthetic-P7-ordinary-ui-enrollment";
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertTrue(before.blocked);
        assertEquals(cold?"P7_ORDINARY_ACTIVE_REHEARSAL_VETO":"P7_ORDINARY_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String oldHash=KanataDurableTxControl.sha256FileHex(file),head=before.headRecord.recordDigest;
        assertEquals(args.getString("p7AppActivationHead"),head);assertEquals(args.getString("p7AppActivationDb"),oldHash);
        if(!cold){
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                clickControl(ui,"p7-native-fresh-activate");enterDialog("wrong-native-synthetic-activation");
                waitDom(ui,control("p7-native-fresh-activate")+"&&!"+control("p7-native-fresh-activate")+".disabled");
                assertFalse(new java.io.File(root,"ordinary-writer-preparation.v1").exists());
                assertFalse(new java.io.File(root,"ordinary-writer-active.v1").exists());
                assertEquals(oldHash,KanataDurableTxControl.sha256FileHex(file));
                assertEquals(head,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
                clickControl(ui,"p7-native-fresh-activate");enterDialog(password);waitNativeEmptyActivation(ui);
            }
        }else{
            KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            char[] correct=password.toCharArray(),wrong="wrong-synthetic-activation".toCharArray();
            try{
                assertNull(KanataDurableTxControl.openOrdinaryActiveConversationSession(context,companion,wrong,se,we,()->true));
                try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,companion,correct,se,we,()->true)){
                    assertNotNull(session);
                    assertEquals(Boolean.TRUE,session.backup((db,guard)->{
                        guard.check();assertTrue(db.isReadOnly());
                        try(var row=db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1",new Object[0])){
                            assertTrue(row.moveToFirst());assertEquals(before.headRecord.previousGeneration.datasetIdentity,row.getString(0));assertFalse(row.moveToNext());
                        }
                        for(String table:new String[]{"worlds","conversations","messages"})try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[0])){
                            assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));assertFalse(row.moveToNext());
                        }
                        guard.check();return Boolean.TRUE;
                    }));
                }
            }finally{java.util.Arrays.fill(correct,'\0');java.util.Arrays.fill(wrong,'\0');}
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                clickControl(ui,"p7-native-chat-unlock");enterDialog(password);
                waitDom(ui,control("p7-native-preset-start")+"&&!"+control("p7-native-preset-start")+".disabled");
                assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-world]').length"));
            }
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);assertTrue(after.blocked);
        assertEquals(head,after.headRecord.recordDigest);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        String hash=KanataDurableTxControl.sha256FileHex(file);if(cold)assertEquals(oldHash,hash);
        var proof=new android.os.Bundle();proof.putString("ordinaryAppActivationPid",String.valueOf(Process.myPid()));
        proof.putString("ordinaryAppActivationCold",String.valueOf(cold));proof.putString("ordinaryAppActivationHead",head);proof.putString("ordinaryAppActivationDb",hash);
        proof.putString("ordinaryAppActivationVeto","true");instr.sendStatus(0,proof);
    }

    private static String legacyUiSourceDigest(android.content.Context context)throws Exception{
        var folder=new java.io.File(context.getFilesDir(),"formyself");
        var material=new StringBuilder(KanataDurableTxControl.sha256FileHex(new java.io.File(folder,"kanata-v1.enc")));
        var pages=new java.io.File(folder,"kanata-pages-v1").listFiles();
        assertNotNull(pages);java.util.Arrays.sort(pages,java.util.Comparator.comparing(java.io.File::getName));
        for(var entry:pages){assertTrue(entry.getName().matches("[a-f0-9]{64}\\.enc"));material.append(':').append(entry.getName()).append(':').append(KanataDurableTxControl.sha256FileHex(entry));}
        var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,android.content.Context.MODE_PRIVATE);
        for(String key:new String[]{"my_master_password_verifier_v1","my_password_vault_encrypted","my_password_vault_categories_encrypted"}){
            String value=prefs.getString(key,null);assertNotNull(value);material.append(':').append(value.length()).append(':').append(value);
        }
        var digest=java.security.MessageDigest.getInstance("SHA-256").digest(material.toString().getBytes(StandardCharsets.UTF_8));
        StringBuilder output=new StringBuilder(64);for(byte value:digest)output.append(String.format(java.util.Locale.ROOT,"%02x",value&255));
        return output.toString();
    }

    private static void waitLegacyUiStage(ActivityScenario<MainActivity> ui,boolean publish)throws Exception{
        long deadline=android.os.SystemClock.elapsedRealtime()+420_000;
        String target=publish?"document.body.innerText.includes('旧库迁移已发布验收 HEAD')":"Boolean("+control("p7-native-legacy-publish")+"&&!"+control("p7-native-legacy-publish")+".disabled)";
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            if("true".equals(eval(ui,"Boolean("+target+")")))return;
            Thread.sleep(250);
        }
        throw new AssertionError("P7_NATIVE_LEGACY_UI_WATCHDOG_NO_CONFIRMED_RESULT");
    }

    @Test public void ordinaryAppLegacyMigrationUiStagePublishCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var test=instr.getContext();KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,test);
        final String phase=args.getString("p7LegacyUiPhase"),password="字🙂-test-only";
        assertTrue(java.util.Set.of("stage","publish","cold").contains(phase));
        final boolean large="true".equals(args.getString("p7LegacyUiLargeQuery"));
        final boolean largeWrite="true".equals(args.getString("p7LegacyUiLargeWrite"));
        assertFalse(large&&largeWrite);
        final int expectedMessages=large?52:largeWrite?3:105;
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var candidate=KanataP7LegacyMigrationCandidate.root(context);
        var receipt=new java.io.File(candidate,"candidate-receipt.json");
        var marker=new java.io.File(context.getNoBackupFilesDir(),KanataP7SettingsStorageRoute.ORDINARY_ENROLLMENT_INTENT);
        if("stage".equals(phase))KanataP7LegacyMigrationRehearsal.seedInputsOnly(context,expectedMessages);
        else assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String sourceHash=legacyUiSourceDigest(context),receiptHash=null,head="none",dbHash="none";
        if(!"stage".equals(phase)){
            assertEquals(args.getString("p7LegacyUiSource"),sourceHash);
            receiptHash=KanataDurableTxControl.sha256FileHex(receipt);assertEquals(args.getString("p7LegacyUiReceipt"),receiptHash);
        }
        if("stage".equals(phase)){
            assertTrue(KanataP7OrdinaryLegacyMigrationHost.available(context,test,false));
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                clickControl(ui,"p7-native-legacy-stage");enterDialog("wrong-synthetic-legacy-password");
                waitDom(ui,control("p7-native-legacy-stage")+"&&!"+control("p7-native-legacy-stage")+".disabled");
                assertFalse(candidate.exists());assertFalse(marker.exists());assertEquals(sourceHash,legacyUiSourceDigest(context));
                clickControl(ui,"p7-native-legacy-stage");enterDialog(password);waitLegacyUiStage(ui,false);
            }
            assertTrue(receipt.isFile());receiptHash=KanataDurableTxControl.sha256FileHex(receipt);
            assertFalse(new java.io.File(root,"head.json").exists());assertFalse(new java.io.File(root,"installation.json").exists());
            assertFalse(new java.io.File(root,"generations").exists());assertFalse(marker.exists());
        }else if("publish".equals(phase)){
            assertTrue(KanataP7OrdinaryLegacyMigrationHost.available(context,test,true));
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                clickControl(ui,"p7-native-legacy-publish");enterDialog("wrong-synthetic-legacy-password");
                waitDom(ui,control("p7-native-legacy-publish")+"&&!"+control("p7-native-legacy-publish")+".disabled");
                assertFalse(marker.exists());assertFalse(new java.io.File(root,"head.json").exists());
                assertEquals(receiptHash,KanataDurableTxControl.sha256FileHex(receipt));
                clickControl(ui,"p7-native-legacy-publish");enterDialog(password);waitLegacyUiStage(ui,true);
            }
        }else{
            var before=KanataDurableTxControl.probe(context,root,null,null);
            assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO",before.reasonCode);
            assertEquals(args.getString("p7LegacyUiHead"),before.headRecord.recordDigest);
            var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,android.content.Context.MODE_PRIVATE);
            String verifier=KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll());
            char[] nativePassword=password.toCharArray(),wrong="wrong-synthetic-legacy-password".toCharArray();
            String salt=KanataP7LegacyMigrationCandidate.readSaltForKdf(context,test);
            byte[] kek=KanataP7NativeCredentialKdf.derive(nativePassword,salt);
            try{
                KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                try(var lock=KanataDurableTxControl.acquireExistingControlLock(root)){
                    Runnable guard=()->{
                        assertTrue(KanataSqlitePlugin.isSqliteAdmissionClosedAndDrainedAt(se));
                        assertTrue(KanataDurableWriterCoordinator.isClosedAndDrainedAt(we));
                        assertEquals(verifier,KanataP7PersistedAuthProbe.stableSlotFromSnapshot(prefs.getAll()));
                        try{var stat=android.system.Os.lstat(lock.lockFile.getPath());assertEquals(lock.dev,stat.st_dev);assertEquals(lock.ino,stat.st_ino);}
                        catch(Exception denied){throw new AssertionError("P7_LEGACY_UI_LOCK_REFUSED");}
                    };
                    var snapshot=KanataP7LegacyMigrationSnapshot.open(new KanataP7LegacyMigrationSource(context,guard,2*1024*1024),nativePassword,10,200);
                    assertEquals(expectedMessages,snapshot.activeCount()+snapshot.archivedCount());
                    var claim=KanataP7LegacyMigrationCandidate.reopenAfterPublication(context,test,lock,snapshot,
                            KanataP7LegacyMigrationCandidate.authDigest(verifier),salt,kek,guard);
                    assertThrows(Exception.class,()->KanataDurableTxControl.verifyPublishedOrdinaryLegacyMigrationRehearsal(context,test,lock,se,we,claim,verifier,wrong,kek,guard));
                    KanataDurableTxControl.verifyPublishedOrdinaryLegacyMigrationRehearsal(context,test,lock,se,we,claim,verifier,nativePassword,kek,guard);
                }
            }finally{java.util.Arrays.fill(nativePassword,'\0');java.util.Arrays.fill(wrong,'\0');java.util.Arrays.fill(kek,(byte)0);}
        }
        if(!"stage".equals(phase)){
            var state=KanataDurableTxControl.probe(context,root,null,null);
            assertTrue(state.blocked);assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO",state.reasonCode);
            assertTrue(marker.isFile());head=state.headRecord.recordDigest;
            dbHash=KanataDurableTxControl.sha256FileHex(KanataDurableTxControl.generationDbFile(root,state.headRecord.activeGenerationId));
            if("cold".equals(phase)){assertEquals(args.getString("p7LegacyUiHead"),head);assertEquals(args.getString("p7LegacyUiDb"),dbHash);}
            assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        }
        assertEquals(sourceHash,legacyUiSourceDigest(context));assertEquals(receiptHash,KanataDurableTxControl.sha256FileHex(receipt));
        var proof=new android.os.Bundle();proof.putString("ordinaryAppLegacyUiPid",String.valueOf(Process.myPid()));
        proof.putString("ordinaryAppLegacyUiPhase",phase);proof.putString("ordinaryAppLegacyUiLargeQuery",String.valueOf(large));proof.putString("ordinaryAppLegacyUiLargeWrite",String.valueOf(largeWrite));proof.putString("ordinaryAppLegacyUiSource",sourceHash);
        proof.putString("ordinaryAppLegacyUiReceipt",receiptHash);proof.putString("ordinaryAppLegacyUiHead",head);proof.putString("ordinaryAppLegacyUiDb",dbHash);
        proof.putString("ordinaryAppLegacyUiSourcePreserved","true");instr.sendStatus(0,proof);
    }

    @Test public void ordinaryAppLegacyMigrationNativeActivateAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var test=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,test);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        final boolean cold="true".equals(args.getString("p7LegacyActivationCold"));final String password="字🙂-test-only";
        var root=KanataDurableTxControl.defaultControlRoot(context);var candidate=KanataP7LegacyMigrationCandidate.root(context);
        var receipt=new java.io.File(candidate,"candidate-receipt.json");
        String sourceDigest=legacyUiSourceDigest(context),receiptDigest=KanataDurableTxControl.sha256FileHex(receipt);
        assertEquals(args.getString("p7LegacyUiSource"),sourceDigest);assertEquals(args.getString("p7LegacyUiReceipt"),receiptDigest);
        var state=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO",state.reasonCode);assertTrue(state.blocked);
        String head=state.headRecord.recordDigest;
        var dbFile=KanataDurableTxControl.generationDbFile(root,state.headRecord.activeGenerationId);
        String oldDb=KanataDurableTxControl.sha256FileHex(dbFile);
        assertEquals(args.getString("p7LegacyUiHead"),head);assertEquals(args.getString("p7LegacyUiDb"),oldDb);
        if(!cold){
            assertTrue(KanataP7OrdinaryLegacyMigrationHost.activationAvailable(context,test));
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                clickControl(ui,"p7-native-legacy-activate");enterDialog("wrong-synthetic-legacy-password");
                waitDom(ui,control("p7-native-legacy-activate")+"&&!"+control("p7-native-legacy-activate")+".disabled");
                assertFalse(new java.io.File(root,"ordinary-legacy-migration-active.v1").exists());
                assertEquals(oldDb,KanataDurableTxControl.sha256FileHex(dbFile));
                clickControl(ui,"p7-native-legacy-activate");enterDialog(password);
                long deadline=android.os.SystemClock.elapsedRealtime()+180_000;
                boolean ready=false;
                while(android.os.SystemClock.elapsedRealtime()<deadline){
                    if("true".equals(eval(ui,"Boolean("+control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled)"))){ready=true;break;}
                    Thread.sleep(200);
                }
                assertTrue("P7_MIGRATED_NATIVE_ACTIVATION_NO_RUNTIME_RESULT",ready);
            }
        }else{
            assertTrue(KanataDurableTxControl.isActiveMigratedConversationRehearsal(context,test));
            final JSONObject scope;
            try(var in=test.getAssets().open("kanata-p7-migrated-chat-fixture.json")){
                scope=new JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
            }
            String sharedWorld=scope.getString("worldId"),sharedConversation=scope.getString("conversationId");
            var expectedId=new java.util.concurrent.atomic.AtomicReference<String>();
            var expectedText=new java.util.concurrent.atomic.AtomicReference<String>();

            KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            char[] correct=password.toCharArray(),wrong="wrong-synthetic-legacy-password".toCharArray();
            try{
                assertNull(KanataDurableTxControl.openMigratedConversationSession(context,test,wrong,se,we,()->true));
                try(var session=KanataDurableTxControl.openMigratedConversationSession(context,test,correct,se,we,()->true)){
                    assertNotNull("105-message signed migration must remain readable after activation",session);
                    assertEquals(Boolean.TRUE,session.backup((db,guard)->{
                        guard.check();assertTrue(db.isReadOnly());
                        try(var row=db.rawQuery("SELECT count(*) FROM messages",new Object[0])){
                            assertTrue(row.moveToFirst());assertEquals(105,row.getLong(0));assertFalse(row.moveToNext());
                        }
                        try(var row=db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1",new Object[0])){
                            assertTrue(row.moveToFirst());assertEquals(state.headRecord.previousGeneration.datasetIdentity,row.getString(0));assertFalse(row.moveToNext());
                        }
                        try(var row=db.rawQuery("SELECT id,content FROM messages WHERE world_id=? AND conversation_id=? ORDER BY created_at DESC,id DESC LIMIT 1",new Object[]{sharedWorld,sharedConversation})){
                            assertTrue(row.moveToFirst());expectedId.set(row.getString(0));expectedText.set(row.getString(1));assertFalse(row.moveToNext());
                        }
                        guard.check();return Boolean.TRUE;
                    }));
                }
            }finally{java.util.Arrays.fill(correct,'\0');java.util.Arrays.fill(wrong,'\0');}
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                clickControl(ui,"p7-native-chat-unlock");enterDialog(password);
                waitDom(ui,"document.querySelectorAll('[data-test=p7-native-world]').length>0");
                assertFalse("true".equals(eval(ui,"Boolean("+control("p7-native-preset-start")+")")));
                // Revoke the rehearsal renderer, then exercise the existing
                // shared product read view with a fresh native adoption.
                clickControl(ui,"p7-native-chat-lock");
                waitDom(ui,control("p7-native-chat-unlock")+"&&!"+control("p7-native-chat-unlock")+".disabled");
                eval(ui,"(()=>{const u=new URL(location.href);u.searchParams.set('p7NativeSharedRead','1');location.replace(u.href)})()");
                waitDom(ui,control("p7-native-shared-read-view")+"&&"+control("p7-shared-native-unlock")+"&&!"+control("p7-shared-native-unlock")+".disabled");
                clickControl(ui,"p7-shared-native-unlock");enterDialog(password);
                String worldButton="Array.from(document.querySelectorAll('[data-test=p7-shared-world]')).find(e=>e.dataset.worldId==="+JSONObject.quote(sharedWorld)+")";
                waitDom(ui,worldButton);eval(ui,worldButton+".click()");
                String conversationButton="Array.from(document.querySelectorAll('[data-test=p7-shared-conversation]')).find(e=>e.dataset.conversationId==="+JSONObject.quote(sharedConversation)+")";
                waitDom(ui,conversationButton);eval(ui,conversationButton+".click()");
                String message="Array.from(document.querySelectorAll('[data-test=p7-shared-message]')).find(e=>e.dataset.messageId==="+JSONObject.quote(expectedId.get())+")";
                waitDom(ui,message);
                assertEquals("true",eval(ui,"Boolean("+message+".innerText.includes("+JSONObject.quote(expectedText.get())+"))"));
                assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=kanata-p7-send-form]').length"));
                clickControl(ui,"p7-shared-native-lock");
                waitDom(ui,control("p7-shared-native-unlock")+"&&!"+control("kanata-p7-sqlite-view"));

            }
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO",after.reasonCode);assertTrue(after.blocked);
        assertEquals(head,after.headRecord.recordDigest);
        assertTrue(KanataDurableTxControl.isActiveMigratedConversationRehearsal(context,test));
        assertEquals(sourceDigest,legacyUiSourceDigest(context));assertEquals(receiptDigest,KanataDurableTxControl.sha256FileHex(receipt));
        String hash=KanataDurableTxControl.sha256FileHex(dbFile);if(cold)assertEquals(oldDb,hash);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var proof=new android.os.Bundle();proof.putString("ordinaryAppLegacyActivationPid",String.valueOf(Process.myPid()));
        proof.putString("ordinaryAppLegacyActivationCold",String.valueOf(cold));proof.putString("ordinaryAppLegacyActivationHead",head);
        proof.putString("ordinaryAppLegacyActivationDb",hash);proof.putString("ordinaryAppLegacyActivationSource",sourceDigest);
        proof.putString("ordinaryAppLegacyActivationReceipt",receiptDigest);if(cold){proof.putString("ordinaryAppLegacyActivationRead105","true");proof.putString("ordinaryAppLegacyActivationSharedRead","true");}
        instr.sendStatus(0,proof);
    }

    private static String signedProviderUiFrame(javax.crypto.SecretKey key,byte[] value)throws Exception{
        var cipher=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE,key);
        byte[] iv=cipher.getIV(),encrypted=cipher.doFinal(value),frame=java.util.Arrays.copyOf(iv,iv.length+encrypted.length);
        assertEquals(12,iv.length);System.arraycopy(encrypted,0,frame,iv.length,encrypted.length);
        return android.util.Base64.encodeToString(frame,android.util.Base64.DEFAULT);
    }

    private static AutoCloseable signedProviderUiCredential(android.content.Context context)throws Exception{
        final String alias="com.yubin.formyself.ai-api-key.v1",configName="my_ai_provider_settings_v1";
        var secure=context.getSharedPreferences("NativeBiometricSharedPreferences",android.content.Context.MODE_PRIVATE);
        var settings=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,android.content.Context.MODE_PRIVATE);
        var keys=java.security.KeyStore.getInstance("AndroidKeyStore");keys.load(null);
        assertFalse(keys.containsAlias(alias));assertFalse(secure.contains(alias+"-username"));assertFalse(secure.contains(alias+"-password"));
        String original=settings.getString(configName,null);boolean existed=settings.contains(configName);
        AutoCloseable cleanup=()->{
            assertTrue(secure.edit().remove(alias+"-username").remove(alias+"-password").commit());
            if(keys.containsAlias(alias))keys.deleteEntry(alias);
            var edit=settings.edit();if(existed)edit.putString(configName,original);else edit.remove(configName);
            assertTrue(edit.commit());
        };
        try{
            var generator=javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            generator.init(new android.security.keystore.KeyGenParameterSpec.Builder(alias,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT|android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE).build());
            var key=generator.generateKey();
            assertTrue(secure.edit().putString(alias+"-username",signedProviderUiFrame(key,"formyself".getBytes(StandardCharsets.US_ASCII)))
                .putString(alias+"-password",signedProviderUiFrame(key,"synthetic-provider-ui-only".getBytes(StandardCharsets.US_ASCII))).commit());
            long revision=(original==null?0:KanataP7ProviderSettingsBinding.revision(new JSONObject(original)))+1;
            var config=new JSONObject().put("url","https://p7-provider.invalid/v1/").put("model","p7-offline-rehearsal")
                .put("revision",revision).put("credentialRef",KanataP7ProviderSettingsBinding.credentialReference(context)).toString();
            assertTrue(settings.edit().putString(configName,KanataP7ProviderSettingsBinding.checkWrite(context,configName,config)).commit());
            return cleanup;
        }catch(Exception|AssertionError failed){cleanup.close();throw failed;}
    }

    @Test public void ordinarySharedNativePreparedSourceSendAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var companion=instr.getContext();
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,companion);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7SharedSourceCold"));
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_LEGACY_MIGRATION_VETO",before.reasonCode);
        assertTrue(KanataDurableTxControl.isActiveMigratedConversationRehearsal(context,companion));
        String head=before.headRecord.recordDigest;
        var dbFile=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String sourceDigest=legacyUiSourceDigest(context),oldDb=KanataDurableTxControl.sha256FileHex(dbFile);
        assertEquals(args.getString("p7LegacyUiHead"),head);assertEquals(args.getString("p7LegacyUiDb"),oldDb);
        assertEquals(args.getString("p7LegacyUiSource"),sourceDigest);
        final String password="字🙂-test-only",text="synthetic prepared source lost receipt";
        final JSONObject scope;
        try(var in=companion.getAssets().open("kanata-p7-migrated-chat-fixture.json")){
            scope=new JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
        String world=scope.getString("worldId"),conversation=scope.getString("conversationId");
        final String messageId;
        if(!cold){
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                eval(ui,"(()=>{const u=new URL(location.href);u.searchParams.set('p7NativeSharedRead','1');u.searchParams.set('p7NativeSharedWrite','1');u.searchParams.set('p7DropSourceCommitReceipt','1');location.replace(u.href)})()");
                waitDom(ui,control("p7-shared-native-unlock")+"&&!"+control("p7-shared-native-unlock")+".disabled");
                clickControl(ui,"p7-shared-native-unlock");enterDialog(password);
                String worldButton="Array.from(document.querySelectorAll('[data-test=p7-shared-world]')).find(e=>e.dataset.worldId==="+JSONObject.quote(world)+")";
                waitDom(ui,worldButton);eval(ui,worldButton+".click()");
                String conversationButton="Array.from(document.querySelectorAll('[data-test=p7-shared-conversation]')).find(e=>e.dataset.conversationId==="+JSONObject.quote(conversation)+")";
                waitDom(ui,conversationButton);eval(ui,conversationButton+".click()");
                String input=control("kanata-p7-send-textarea");
                waitDom(ui,input+"&&!"+input+".disabled");
                eval(ui,"(()=>{const e="+input+";e.value="+JSONObject.quote(text)+";e.dispatchEvent(new Event('input',{bubbles:true}));})()");
                eval(ui,control("kanata-p7-send-form")+".requestSubmit()");
                // The signed fault mode discards only the renderer receipt
                // after the actual native transaction; an opaque hint survives.
                waitDom(ui,control("p7-shared-source-pending")+"&&"+control("p7-shared-native-unlock"));
                String encoded=eval(ui,control("p7-shared-source-pending")+".dataset.pendingMessageId");
                messageId=(String)new org.json.JSONTokener(encoded).nextValue();
                assertTrue(messageId.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"));
                assertEquals("null",eval(ui,"localStorage.getItem('kanata_p7_signed_pending_source_hint_v1')"));
                // Renderer has no persisted hint; a new document begins
                // with no pending display, then native authenticated journal
                // readback restores exactly the original opaque source ID.
                eval(ui,"location.reload()");
                waitDom(ui,control("p7-shared-native-unlock")+"&&!"+control("p7-shared-native-unlock")+".disabled");
                assertEquals("false",eval(ui,"Boolean("+control("p7-shared-source-pending")+")"));
                clickControl(ui,"p7-shared-native-unlock");enterDialog(password);
                waitDom(ui,control("p7-shared-native-reconcile")+"&&!"+control("p7-shared-native-reconcile")+".disabled");
                assertEquals(JSONObject.quote(messageId),eval(ui,control("p7-shared-source-pending")+".dataset.pendingMessageId"));
                clickControl(ui,"p7-shared-native-reconcile");
                waitDom(ui,"!"+control("p7-shared-source-pending")+"&&document.body.innerText.includes('已在同一原生会话找到源消息，不需要重复发送。')");
                waitDom(ui,worldButton);eval(ui,worldButton+".click()");waitDom(ui,conversationButton);eval(ui,conversationButton+".click()");
                String message="Array.from(document.querySelectorAll('[data-test=p7-shared-message]')).find(e=>e.dataset.messageId==="+JSONObject.quote(messageId)+")";
                waitDom(ui,message);assertEquals("true",eval(ui,"Boolean("+message+".innerText.includes("+JSONObject.quote(text)+"))"));
                clickControl(ui,"p7-shared-native-lock");
            }
        }else{
            messageId=args.getString("p7SharedSourceId");assertNotNull(messageId);
        }
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] correct=password.toCharArray();
        try(var session=KanataDurableTxControl.openMigratedConversationSession(context,companion,correct,se,we,()->true)){
            assertNotNull(session);
            assertEquals(Boolean.TRUE,session.backup((db,guard)->{
                guard.check();assertTrue(db.isReadOnly());
                try(var row=db.rawQuery("SELECT count(*) FROM messages",new Object[0])){assertTrue(row.moveToFirst());assertEquals(106,row.getLong(0));}
                try(var row=db.rawQuery("SELECT content,role FROM messages WHERE world_id=? AND conversation_id=? AND id=?",new Object[]{world,conversation,messageId})){
                    assertTrue(row.moveToFirst());assertEquals(text,row.getString(0));assertEquals("user",row.getString(1));assertFalse(row.moveToNext());
                }
                try(var row=db.rawQuery("SELECT count(*) FROM messages WHERE world_id=? AND conversation_id=? AND content=?",new Object[]{world,conversation,text})){
                    assertTrue(row.moveToFirst());assertEquals(1,row.getInt(0));
                }
                guard.check();return Boolean.TRUE;
            }));
        }finally{java.util.Arrays.fill(correct,'\0');}
        assertEquals(head,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        assertEquals(sourceDigest,legacyUiSourceDigest(context));
        String hash=KanataDurableTxControl.sha256FileHex(dbFile);if(cold)assertEquals(oldDb,hash);else assertNotEquals(oldDb,hash);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var proof=new android.os.Bundle();proof.putString("ordinarySharedSourcePid",String.valueOf(Process.myPid()));
        proof.putString("ordinarySharedSourceCold",String.valueOf(cold));proof.putString("ordinarySharedSourceId",messageId);
        proof.putString("ordinarySharedSourceHead",head);proof.putString("ordinarySharedSourceDb",hash);
        proof.putString("ordinarySharedSourcePreserved",sourceDigest);proof.putString("ordinarySharedSourceExactlyOnce","true");if(!cold)proof.putString("ordinarySharedSourceNativeHintRecovered","true");
        instr.sendStatus(0,proof);
    }

    @Test public void ordinarySignedNativeProviderUiAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,instr.getContext());
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        final boolean cold="true".equals(args.getString("p7NativeProviderUiCold"));
        final String world=args.getString("p7PresetSeedWorld"),conversation=args.getString("p7ProviderConversation");
        final String password="Synthetic-P7-ordinary-stage-4681",sourceText="原生传输 UI 专项合成输入",replyText=KanataP7SignedProviderUiFixture.REPLY;
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var dbFile=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String oldHash=KanataDurableTxControl.sha256FileHex(dbFile);assertEquals(args.getString("p7NativeProviderUiBeforeDb"),oldHash);
        String sourceId,replyId,coldReply=null;
        if(cold){
            KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
            char[] pwd=password.toCharArray();
            try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,instr.getContext(),pwd,se,we,()->true)){
                coldReply=(String)session.backup((db,guard)->{
                    guard.check();assertTrue(db.isReadOnly());String source,turn,reply;
                    try(var row=db.rawQuery("SELECT id,turn_id FROM messages WHERE world_id=? AND conversation_id=? AND role='user' AND content=?",
                            new Object[]{world,conversation,sourceText})){
                        assertTrue(row.moveToFirst());source=row.getString(0);turn=row.getString(1);assertFalse(row.moveToNext());
                        assertEquals(args.getString("p7NativeProviderUiSource"),source);
                    }
                    try(var row=db.rawQuery("SELECT id,turn_id,reply_to_revision FROM messages WHERE world_id=? AND conversation_id=? AND role='assistant' AND reply_to_message_id=? AND content=?",
                            new Object[]{world,conversation,source,replyText})){
                        assertTrue(row.moveToFirst());reply=row.getString(0);assertEquals(turn,row.getString(1));
                        assertEquals(1,row.getInt(2));assertFalse(row.moveToNext());assertEquals(args.getString("p7NativeProviderUiReply"),reply);
                    }
                    try(var row=db.rawQuery("SELECT status,model,prompt_tokens,completion_tokens,instance_id,finished_at FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=?",
                            new Object[]{world,conversation,turn})){
                        assertTrue(row.moveToFirst());assertEquals("succeeded",row.getString(0));assertEquals("p7-offline-rehearsal",row.getString(1));
                        assertEquals(12,row.getInt(2));assertEquals(4,row.getInt(3));assertFalse(row.isNull(4));assertFalse(row.isNull(5));assertFalse(row.moveToNext());
                    }
                    guard.check();return reply;
                });
            }finally{java.util.Arrays.fill(pwd,'\0');}
        }
        try(var credential=cold?(AutoCloseable)()->{}:signedProviderUiCredential(context);
            var ui=ActivityScenario.launch(MainActivity.class)){
            eval(ui,"(()=>{const u=new URL(location.href);u.searchParams.set('p7NativeSharedRead','1');u.searchParams.set('p7NativeSharedWrite','1');u.searchParams.set('p7NativeSharedReply','1');location.replace(u.href)})()");
            waitDom(ui,control("p7-shared-native-unlock")+"&&!"+control("p7-shared-native-unlock")+".disabled");
            clickControl(ui,"p7-shared-native-unlock");enterDialog(password);
            String worldButton="Array.from(document.querySelectorAll('[data-test=p7-shared-world]')).find(e=>e.dataset.worldId==="+JSONObject.quote(world)+")";
            waitDom(ui,worldButton);eval(ui,worldButton+".click()");
            String conversationButton="Array.from(document.querySelectorAll('[data-test=p7-shared-conversation]')).find(e=>e.dataset.conversationId==="+JSONObject.quote(conversation)+")";
            waitDom(ui,conversationButton);eval(ui,conversationButton+".click()");
            String input=control("kanata-p7-send-textarea");
            waitDom(ui,input+"&&!"+input+".disabled");
            String sources="Array.from(document.querySelectorAll('[data-test=p7-shared-message]')).filter(e=>e.innerText.includes("+JSONObject.quote(sourceText)+"))";
            String responses="Array.from(document.querySelectorAll('[data-test=p7-shared-message]')).filter(e=>e.innerText.includes("+JSONObject.quote(replyText)+"))";
            if(!cold){
                assertEquals("0",eval(ui,sources+".length"));assertEquals("0",eval(ui,responses+".length"));
                eval(ui,"(()=>{const e="+input+";e.value="+JSONObject.quote(sourceText)+";e.dispatchEvent(new Event('input',{bubbles:true}));})()");
                eval(ui,control("kanata-p7-send-form")+".requestSubmit()");
            }
            waitDom(ui,sources+".length===1&&"+responses+".length===1");
            sourceId=(String)new org.json.JSONTokener(eval(ui,sources+"[0].dataset.messageId")).nextValue();
            replyId=(String)new org.json.JSONTokener(eval(ui,responses+"[0].dataset.messageId")).nextValue();
            assertNotEquals(sourceId,replyId);
            if(cold){assertEquals(args.getString("p7NativeProviderUiSource"),sourceId);assertEquals(coldReply,replyId);}
            clickControl(ui,"p7-shared-native-lock");
        }
        var after=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals(before.headRecord.recordDigest,after.headRecord.recordDigest);
        String hash=KanataDurableTxControl.sha256FileHex(dbFile);
        if(cold)assertEquals(oldHash,hash);else assertNotEquals(oldHash,hash);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryNativeProviderUiPid",String.valueOf(Process.myPid()));
        marker.putString("ordinaryNativeProviderUiCold",String.valueOf(cold));marker.putString("ordinaryNativeProviderUiDb",hash);
        marker.putString("ordinaryNativeProviderUiSource",sourceId);marker.putString("ordinaryNativeProviderUiReply",replyId);
        if(cold)marker.putString("ordinaryNativeProviderUiUsageVerified","true");instr.sendStatus(0,marker);
    }

    private static KanataP7NativeActualContactStage.Result actualContactStage(KanataDurableTxControl.OrdinaryActiveConversationSession worker,
        android.content.Context assets,JSONObject request,java.util.function.BooleanSupplier current)throws Exception{
        var write=new KanataP7NativeActualContactStage.Write(request,current);worker.executeScopedWriteRehearsal(assets,write);return write.result();
    }

    /** Real native contact planner against an aged synthetic world; prior wait,
     * offline completion or permission cancellation, then independent cold proof. */
    @Test public void ordinaryPresetActualContactAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String phase=args.getString("p7ContactPhase"),master="Synthetic-P7-ordinary-stage-4681",expected="原生真实主动联系合成问候";
        boolean revoked="true".equals(args.getString("p7ContactRevoked")),viaUi="true".equals(args.getString("p7ContactViaUi")),granted="true".equals(args.getString("p7ContactGranted"));
        assertFalse(revoked&&viaUi);
        assertTrue(java.util.Set.of("plan","complete","read").contains(phase));
        String[] world={args.getString("p7ContactWorld")},conv={args.getString("p7ContactConversation")},actor={args.getString("p7ContactActor")},
            owner={args.getString("p7ContactOwner")},task={args.getString("p7ContactTask")},message={args.getString("p7ContactMessage")};
        long[] due={"plan".equals(phase)?0:Long.parseLong(args.getString("p7ContactDue"))};
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7ContactDb"),original);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        if("complete".equals(phase)){long wait=Math.max(0,due[0]-System.currentTimeMillis()+100);assertTrue(wait<=125000);Thread.sleep(wait);}
        if(viaUi&&"complete".equals(phase)){
            assertEquals(granted,context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==android.content.pm.PackageManager.PERMISSION_GRANTED);
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                ready(ui);clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
                waitDom(ui,control("p7-native-contact-foreground")+"&&!"+control("p7-native-contact-foreground")+".disabled");
                clickControl(ui,"p7-native-contact-foreground");
                long deadline=android.os.SystemClock.elapsedRealtime()+150000;
                while(android.os.SystemClock.elapsedRealtime()<deadline){
                    if("true".equals(eval(ui,"document.body.textContent.includes('主动联系已由原生保存并核对')&&"+control("p7-native-chat-rehearsal")+".getAttribute('aria-busy')==='false'")))break;
                    if("true".equals(eval(ui,"Boolean("+control("p7-native-chat-unlock")+")")))throw new AssertionError("P7_CONTACT_FOREGROUND_UI_REVOKED");
                    Thread.sleep(150);
                }
                assertEquals("true",eval(ui,"document.body.textContent.includes('主动联系已由原生保存并核对')"));
                assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-world][aria-pressed=true]').length"));
                clickControl(ui,"p7-native-chat-lock");
            }
            KanataSqlitePlugin.closeAdmission();se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        }
        final long scopedSe=se,scopedWe=we;
        char[] pwd=master.toCharArray();
        try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,scopedSe,scopedWe,()->true)){
            assertNotNull(worker);
            if("plan".equals(phase)){
                var seed=new KanataP7NativeActualContactStage.HistoricalWorldSeed();worker.executeScopedWriteRehearsal(assets,seed);world[0]=seed.world();
                assertNotEquals(args.getString("p7PresetSeedWorld"),world[0]);
                var card=ordinaryDeferredNativeData(worker,java.util.Map.of("type","listCards")).getJSONArray("entries").getJSONObject(0);
                var attached=ordinaryDeferredNativeData(worker,java.util.Map.of("type","attachCard","worldId",world[0],"cardId",card.getString("id"),"versionId",card.getString("versionId")));
                conv[0]=attached.getString("conversationId");actor[0]=attached.getString("instanceId");
                final long[] revision={0,0,1};assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT revision FROM worlds WHERE id=?",new Object[]{world[0]})){assertTrue(row.moveToFirst());revision[0]=row.getLong(0);}
                    try(var row=db.rawQuery("SELECT revision FROM character_instances WHERE world_id=? AND id=?",new Object[]{world[0],actor[0]})){assertTrue(row.moveToFirst());revision[1]=row.getLong(0);}
                    try(var row=db.rawQuery("SELECT revision FROM autonomy_policies WHERE world_id=?",new Object[]{world[0]})){if(row.moveToFirst())revision[2]=row.getLong(0);}
                    try(var row=db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1",new Object[]{})){assertTrue(row.moveToFirst());owner[0]=row.getString(0);}
                    guard.check();return true;
                }));
                var act=new KanataP7NativeActivitySql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","setWorldActivity","worldId",world[0],"worldRevision",revision[0],"autonomyEnabled",false,"proactiveEnabled",true,"notificationsEnabled",viaUi)),()->true);
                worker.executeScopedWriteRehearsal(assets,act);revision[0]=act.receipt().projection().world().revision();
                var flag=new KanataP7NativeActivitySql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","setActorActivity","worldId",world[0],"worldRevision",revision[0],"actorId",actor[0],"actorRevision",revision[1],"autonomyEnabled",false,"proactiveEnabled",true)),()->true);
                worker.executeScopedWriteRehearsal(assets,flag);revision[0]=flag.receipt().projection().world().revision();
                var policy=new KanataP7NativeWorldPolicySql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","setWorldPolicy","worldId",world[0],"worldRevision",revision[0],"policyRevision",revision[2],"dailyDialogueLimit",0,"maxCatchUpHours",6,"freedom","standard","quietStartMinute",0,"quietEndMinute",0,"socialChannel","private")),()->true);
                worker.executeScopedWriteRehearsal(assets,policy);
                var planned=actualContactStage(worker,assets,new JSONObject().put("stage","plan").put("worldId",world[0]),()->true);
                assertEquals("waiting",planned.receipt().getString("status"));var waiting=planned.receipt().getJSONObject("waiting");
                assertEquals(owner[0],waiting.getString("ownerId"));assertEquals(world[0],waiting.getString("worldId"));assertEquals(conv[0],waiting.getString("conversationId"));assertEquals(actor[0],waiting.getString("instanceId"));
                task[0]=waiting.getString("taskId");due[0]=waiting.getLong("checkAt");assertEquals(planned.issuedWall()+120000,due[0]);message[0]="none";
                assertEquals("not-ready",actualContactStage(worker,assets,new JSONObject().put("stage","begin").put("waiting",waiting),()->true).receipt().getString("status"));
            }else if("complete".equals(phase)&&viaUi){
                int notificationId=(Integer)worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT id,content,turn_id FROM messages WHERE world_id=? AND conversation_id=?",new Object[]{world[0],conv[0]})){
                        assertTrue(row.moveToFirst());message[0]=row.getString(0);assertEquals(expected,row.getString(1));assertEquals(task[0],row.getString(2));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT notification_id,state,json_extract(metadata_json,'$.contact.notificationState') FROM background_tasks WHERE world_id=? AND id=?",new Object[]{world[0],task[0]})){
                        assertTrue(row.moveToFirst());assertEquals("succeeded",row.getString(1));assertEquals(granted?"sent":"denied",row.getString(2));int id=Math.toIntExact(row.getLong(0));assertFalse(row.moveToNext());guard.check();return id;
                    }
                });
                var manager=context.getSystemService(android.app.NotificationManager.class);assertNotNull(manager);
                boolean found=false;for(var notice:manager.getActiveNotifications())if(notice.getId()==notificationId){found=true;assertEquals(android.app.Notification.VISIBILITY_PRIVATE,notice.getNotification().visibility);}
                assertEquals(granted,found);if(found)manager.cancel(notificationId);
            }else if("complete".equals(phase)){
                var waiting=new JSONObject().put("ownerId",owner[0]).put("worldId",world[0]).put("conversationId",conv[0]).put("instanceId",actor[0]).put("taskId",task[0]).put("checkAt",due[0]);
                var begun=actualContactStage(worker,assets,new JSONObject().put("stage","begin").put("waiting",waiting),()->true);
                var session=KanataP7NativeActualSummarySession.beginContact(begun.receipt(),owner[0],world[0],conv[0],actor[0],begun.issuedWall(),begun.issuedMonotonic());
                java.util.function.BooleanSupplier current=()->session.current(android.os.SystemClock.elapsedRealtime());
                try{
                    var prepared=actualContactStage(worker,assets,session.prepare(android.os.SystemClock.elapsedRealtime()),current);
                    session.prepared(prepared.receipt(),android.os.SystemClock.elapsedRealtime());
                    var prompt=prepared.receipt().getJSONArray("messages");assertTrue(prompt.toString().contains("系统主动联系任务"));
                    String attemptId="p7-actual-contact-"+java.util.UUID.randomUUID();
                    var pending=new JSONObject().put("id",attemptId).put("model","p7-native-contact-fixture").put("officialProvider",false)
                        .put("startedAt",System.currentTimeMillis()).put("finishedAt",JSONObject.NULL).put("transport","json").put("status","pending")
                        .put("errorCode","").put("finishReason","").put("usage",JSONObject.NULL).put("estimatedInputTokens",prompt.toString().getBytes(StandardCharsets.UTF_8).length).put("estimatedOutputTokens",0);
                    session.pendingRecorded(actualContactStage(worker,assets,session.pending(pending,android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
                    if(revoked){
                        long rev=(Long)worker.backup((db,guard)->{try(var row=db.rawQuery("SELECT revision FROM worlds WHERE id=?",new Object[]{world[0]})){assertTrue(row.moveToFirst());guard.check();return row.getLong(0);}});
                        var stop=new KanataP7NativeActivitySql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","setWorldActivity","worldId",world[0],"worldRevision",rev,"autonomyEnabled",false,"proactiveEnabled",false,"notificationsEnabled",false)),()->true);
                        worker.executeScopedWriteRehearsal(assets,stop);
                        var request=session.dispatch(android.os.SystemClock.elapsedRealtime());assertThrows(Exception.class,()->actualContactStage(worker,assets,request,current));
                        assertThrows(IllegalStateException.class,()->session.consumeOfflineTransport(android.os.SystemClock.elapsedRealtime()));
                        var terminal=new JSONObject(pending.toString()).put("status","failed").put("finishedAt",System.currentTimeMillis()).put("errorCode","CONTACT_EXPIRED");
                        char[] recovery=master.toCharArray();try(var replacement=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,recovery,scopedSe,scopedWe,()->true)){
                            assertNotNull(replacement);session.failureSettled(actualContactStage(replacement,assets,session.settleFailure(terminal),()->true).receipt());
                            var failed=actualContactStage(replacement,assets,session.fail(),()->true);assertEquals("cancelled",failed.receipt().getString("status"));session.failureRecorded(failed.receipt());
                        }finally{java.util.Arrays.fill(recovery,'\0');}
                        message[0]="none";
                    }else{
                        session.dispatchRecorded(actualContactStage(worker,assets,session.dispatch(android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
                        assertEquals(2,session.consumeOfflineTransport(android.os.SystemClock.elapsedRealtime()).length());assertThrows(IllegalStateException.class,()->session.consumeOfflineTransport(android.os.SystemClock.elapsedRealtime()));
                        var terminal=new JSONObject(pending.toString()).put("status","succeeded").put("finishedAt",System.currentTimeMillis()).put("finishReason","stop")
                            .put("estimatedOutputTokens",expected.getBytes(StandardCharsets.UTF_8).length).put("usage",new JSONObject().put("promptTokens",25).put("completionTokens",5).put("cacheHitTokens",JSONObject.NULL));
                        session.settled(actualContactStage(worker,assets,session.settleSuccess(terminal,expected,android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime());
                        assertTrue(session.completed(actualContactStage(worker,assets,session.complete(android.os.SystemClock.elapsedRealtime()),current).receipt(),android.os.SystemClock.elapsedRealtime()));
                        message[0]=session.contactOutcomeRecorded(actualContactStage(worker,assets,session.outcome(owner[0]),()->true).receipt(),owner[0],expected);
                        assertFalse(session.notificationClaimRecorded(actualContactStage(worker,assets,session.notificationClaim(),()->true).receipt(),owner[0]));
                        assertThrows(IllegalStateException.class,()->session.consumeNotificationDispatch(owner[0]));
                        assertEquals("not-needed",actualContactStage(worker,assets,new JSONObject().put("stage","plan").put("worldId",world[0]),()->true).receipt().getString("status"));
                    }
                }finally{session.close();}
            }else{
                assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT user_id FROM dataset_metadata WHERE singleton=1",new Object[]{})){assertTrue(row.moveToFirst());assertEquals(owner[0],row.getString(0));assertFalse(row.moveToNext());}
                    try(var row=db.rawQuery("SELECT state,kind,conversation_id,instance_id,lease_until,json_extract(metadata_json,'$.contact.notificationState') FROM background_tasks WHERE world_id=? AND id=?",new Object[]{world[0],task[0]})){
                        assertTrue(row.moveToFirst());assertEquals(revoked?"cancelled":"succeeded",row.getString(0));assertEquals("proactive",row.getString(1));assertEquals(conv[0],row.getString(2));assertEquals(actor[0],row.getString(3));assertEquals(0,row.getLong(4));assertEquals(viaUi?(granted?"sent":"denied"):"none",row.getString(5));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT id,content,role,sender_id,turn_id,batch_id FROM messages WHERE world_id=?",new Object[]{world[0]})){
                        if(revoked)assertFalse(row.moveToFirst());else{assertTrue(row.moveToFirst());assertEquals(message[0],row.getString(0));assertEquals(expected,row.getString(1));assertEquals("assistant",row.getString(2));assertEquals(actor[0],row.getString(3));assertEquals(task[0],row.getString(4));assertEquals(task[0],row.getString(5));assertFalse(row.moveToNext());}
                    }
                    try(var row=db.rawQuery("SELECT status,purpose,instance_id,model,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND turn_id=?",new Object[]{world[0],task[0]})){
                        assertTrue(row.moveToFirst());assertEquals(revoked?"failed":"succeeded",row.getString(0));assertEquals("proactive",row.getString(1));assertEquals(actor[0],row.getString(2));assertEquals("p7-native-contact-fixture",row.getString(3));if(revoked||viaUi){assertTrue(row.isNull(4));assertTrue(row.isNull(5));}else{assertEquals(25,row.getLong(4));assertEquals(5,row.getLong(5));}assertFalse(row.moveToNext());
                    }guard.check();return true;
                }));
            }
        }finally{java.util.Arrays.fill(pwd,'\0');}
        String committed=KanataDurableTxControl.sha256FileHex(file);if("read".equals(phase))assertEquals(original,committed);else assertNotEquals(original,committed);
        var after=KanataDurableTxControl.probe(context,root,null,null);assertEquals(head.headRecord.recordDigest,after.headRecord.recordDigest);assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryContactActualPid",String.valueOf(Process.myPid()));marker.putString("ordinaryContactActualDb",committed);
        marker.putString("ordinaryContactActualPhase",phase);marker.putString("ordinaryContactActualRevoked",String.valueOf(revoked));marker.putString("ordinaryContactActualWorld",world[0]);
        marker.putString("ordinaryContactActualConversation",conv[0]);marker.putString("ordinaryContactActualActor",actor[0]);marker.putString("ordinaryContactActualOwner",owner[0]);marker.putString("ordinaryContactActualTask",task[0]);marker.putString("ordinaryContactActualMessage",message[0]);marker.putString("ordinaryContactActualDue",String.valueOf(due[0]));marker.putString("ordinaryContactActualViaUi",String.valueOf(viaUi));marker.putString("ordinaryContactActualGranted",String.valueOf(granted));marker.putString("ordinaryContactActualVerified","true");instr.sendStatus(0,marker);
    }

    /** Actual native reply via signed UI with explicit automatic organizer
     * opt-in. Seed/commit/read use independent processes and real SQLite. */
    @Test public void ordinaryPresetPostReplyOrganizersAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String phase=args.getString("p7PostReplyPhase"),world=args.getString("p7PresetSeedWorld"),master="Synthetic-P7-ordinary-stage-4681";
        assertTrue(java.util.Set.of("seed","reply","read").contains(phase));
        String[] conv={args.getString("p7PostReplyConversation")},actor={args.getString("p7PostReplyActor")},source={args.getString("p7PostReplySource")},reply={args.getString("p7PostReplyReply")};
        String[] summary={args.getString("p7PostReplySummary")},memory={args.getString("p7PostReplyMemory")};
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7PostReplyDb"),original);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        if("reply".equals(phase)){
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                ready(ui);clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
                choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",conv[0]);
                clickControl(ui,"p7-native-post-reply-organizer");
                waitDom(ui,control("p7-native-full-reply")+"&&!"+control("p7-native-full-reply")+".disabled");
                clickControl(ui,"p7-native-full-reply");
                long deadline=android.os.SystemClock.elapsedRealtime()+150000;
                String predicate="document.body.textContent.includes('自动整理已核对：摘要 1，候选记忆 1，未完成 0')&&"+control("p7-native-chat-rehearsal")+".getAttribute('aria-busy')==='false'";
                while(android.os.SystemClock.elapsedRealtime()<deadline){
                    if("true".equals(eval(ui,predicate)))break;
                    if("true".equals(eval(ui,"Boolean("+control("p7-native-chat-unlock")+")")))throw new AssertionError("P7_POST_REPLY_UI_REVOKED");
                    Thread.sleep(150);
                }
                assertEquals("true",eval(ui,predicate));
                assertEquals("true",eval(ui,control("p7-native-messages")+".textContent.includes('完整上下文离线模型回复')"));
                clickControl(ui,"p7-native-chat-lock");
            }
            KanataSqlitePlugin.closeAdmission();se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        }
        char[] pwd=master.toCharArray();try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
            assertNotNull(worker);
            if("seed".equals(phase)){
                assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT c.id,p.participant_id FROM conversations c JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id WHERE c.world_id=? AND c.type='private' AND p.kind='character' ORDER BY c.id LIMIT 1",new Object[]{world})){
                        assertTrue(row.moveToFirst());conv[0]=row.getString(0);actor[0]=row.getString(1);}
                    guard.check();return true;
                }));
                seedActualMemorySources(worker,world,conv[0],0,24);
                source[0]=(String)worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT id FROM messages WHERE world_id=? AND conversation_id=? AND role='user' ORDER BY created_at DESC,id DESC LIMIT 1",new Object[]{world,conv[0]})){
                        assertTrue(row.moveToFirst());guard.check();return row.getString(0);}
                });reply[0]="none";summary[0]="none";memory[0]="none";
            }else{
                assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                    var ids=new java.util.ArrayList<String>();int userCount=0,replyCount=0;var originalTexts=new java.util.HashSet<String>();
                    try(var row=db.rawQuery("SELECT id,content,role,revision,coalesce(deleted,0),sender_id FROM messages WHERE world_id=? AND conversation_id=? ORDER BY created_at,id",new Object[]{world,conv[0]})){
                        while(row.moveToNext()){String id=row.getString(0);ids.add(id);assertEquals(1,row.getLong(3));assertEquals(0,row.getLong(4));
                            if("user".equals(row.getString(2))){userCount++;assertTrue(originalTexts.add(row.getString(1)));}
                            else{replyCount++;assertEquals("assistant",row.getString(2));assertEquals("完整上下文离线模型回复",row.getString(1));assertEquals(actor[0],row.getString(5));
                                if("read".equals(phase))assertEquals(reply[0],id);else reply[0]=id;}
                        }
                    }
                    assertEquals(24,userCount);assertEquals(1,replyCount);assertEquals(25,ids.size());assertTrue(ids.contains(source[0]));
                    for(int n=0;n<24;n++)assertTrue(originalTexts.contains("原生实际记忆原文-"+String.format(java.util.Locale.ROOT,"%02d",n)));
                    for(String kind:java.util.List.of("summary","memory")){
                        boolean isSummary="summary".equals(kind);String[] expectedId=isSummary?summary:memory;
                        String task;int sourceCount=isSummary?13:25;
                        try(var row=db.rawQuery("SELECT id,state,lease_until,instance_id FROM background_tasks WHERE world_id=? AND conversation_id=? AND kind=?",new Object[]{world,conv[0],kind})){
                            assertTrue(row.moveToFirst());task=row.getString(0);if("read".equals(phase))assertEquals(expectedId[0],task);else expectedId[0]=task;
                            assertEquals("succeeded",row.getString(1));assertEquals(0,row.getLong(2));assertEquals(actor[0],row.getString(3));assertFalse(row.moveToNext());
                        }
                        try(var row=db.rawQuery("SELECT m.content,m.layer,m.status,(SELECT count(*) FROM memory_sources s WHERE s.world_id=m.world_id AND s.memory_id=m.id) FROM task_result_memories r JOIN memories m ON m.world_id=r.world_id AND m.id=r.memory_id WHERE r.world_id=? AND r.task_id=?",new Object[]{world,task})){
                            assertTrue(row.moveToFirst());assertEquals(isSummary?"原生真实摘要封闭验收":"原生封闭候选记忆",row.getString(0));assertEquals(isSummary?"L2":"L3",row.getString(1));if(!isSummary)assertEquals("candidate",row.getString(2));assertEquals(sourceCount,row.getLong(3));assertFalse(row.moveToNext());
                        }
                        int n=0;try(var row=db.rawQuery("SELECT t.message_id,t.message_revision FROM task_sources t JOIN messages m ON m.world_id=t.world_id AND m.id=t.message_id WHERE t.world_id=? AND t.task_id=? ORDER BY m.created_at,m.id",new Object[]{world,task})){
                            while(row.moveToNext()){assertTrue(n<sourceCount);assertEquals(ids.get(n++),row.getString(0));assertEquals(1,row.getLong(1));}
                        }assertEquals(sourceCount,n);
                        try(var row=db.rawQuery("SELECT status,purpose,instance_id,model,prompt_tokens,completion_tokens FROM usage_events WHERE world_id=? AND turn_id=?",new Object[]{world,task})){
                            assertTrue(row.moveToFirst());assertEquals("succeeded",row.getString(0));assertEquals(kind,row.getString(1));assertEquals(actor[0],row.getString(2));assertEquals(isSummary?"p7-native-summary-fixture":"p7-native-memory-fixture",row.getString(3));assertTrue(row.isNull(4));assertTrue(row.isNull(5));assertFalse(row.moveToNext());
                        }
                    }
                    try(var row=db.rawQuery("SELECT count(*) FROM usage_events WHERE world_id=? AND conversation_id=?",new Object[]{world,conv[0]})){assertTrue(row.moveToFirst());assertEquals(3,row.getLong(0));}
                    guard.check();return true;
                }));
            }
        }finally{java.util.Arrays.fill(pwd,'\0');}
        String committed=KanataDurableTxControl.sha256FileHex(file);if("read".equals(phase))assertEquals(original,committed);else assertNotEquals(original,committed);
        var after=KanataDurableTxControl.probe(context,root,null,null);assertEquals(head.headRecord.recordDigest,after.headRecord.recordDigest);assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryPostReplyPhase",phase);marker.putString("ordinaryPostReplyPid",String.valueOf(Process.myPid()));marker.putString("ordinaryPostReplyDb",committed);
        marker.putString("ordinaryPostReplyConversation",conv[0]);marker.putString("ordinaryPostReplyActor",actor[0]);marker.putString("ordinaryPostReplySource",source[0]);marker.putString("ordinaryPostReplyReply",reply[0]);marker.putString("ordinaryPostReplySummary",summary[0]);marker.putString("ordinaryPostReplyMemory",memory[0]);marker.putString("ordinaryPostReplyVerified","true");instr.sendStatus(0,marker);
    }

    /** Actual signed autonomous foreground UI: one trusted rule window,
     * and exactly one two-role interaction or zero-provider daily-zero case. */
    @Test public void ordinaryPresetSocialForegroundAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        String phase=args.getString("p7SocialFrontPhase"),world=args.getString("p7PresetSeedWorld"),master="Synthetic-P7-ordinary-stage-4681";
        boolean zero="true".equals(args.getString("p7SocialFrontZero"));int limit=zero?0:2;
        assertTrue(java.util.Set.of("setup","run","read").contains(phase));
        String[] speakers={args.getString("p7SocialFrontFirst"),args.getString("p7SocialFrontSecond")},window={args.getString("p7SocialFrontWindow")},
            task={args.getString("p7SocialFrontTask")},conv={args.getString("p7SocialFrontConversation")},event={args.getString("p7SocialFrontEvent")};
        long[] anchor={"setup".equals(phase)?0:Long.parseLong(args.getString("p7SocialFrontAnchor"))},rules={"setup".equals(phase)?0:Long.parseLong(args.getString("p7SocialFrontRules"))};
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7SocialFrontDb"),original);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        if("run".equals(phase)){
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                ready(ui);clickControl(ui,"p7-native-chat-unlock");enterDialog(master);
                waitDom(ui,control("p7-native-social-foreground")+"&&!"+control("p7-native-social-foreground")+".disabled");
                clickControl(ui,"p7-native-social-foreground");
                String predicate="document.body.textContent.includes('自主活动已由原生核对：规则窗口 1')&&document.body.textContent.includes('自主交流 "+(zero?0:1)+" 场')&&"+control("p7-native-chat-rehearsal")+".getAttribute('aria-busy')==='false'";
                long deadline=android.os.SystemClock.elapsedRealtime()+150000;
                while(android.os.SystemClock.elapsedRealtime()<deadline){
                    if("true".equals(eval(ui,predicate)))break;
                    if("true".equals(eval(ui,"Boolean("+control("p7-native-chat-unlock")+")")))throw new AssertionError("P7_SOCIAL_FOREGROUND_UI_REVOKED");
                    Thread.sleep(150);
                }
                assertEquals("true",eval(ui,predicate));
                assertEquals("0",eval(ui,"document.querySelectorAll('[data-test=p7-native-world][aria-pressed=true]').length"));
                clickControl(ui,"p7-native-chat-lock");
            }
            KanataSqlitePlugin.closeAdmission();se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        }
        char[] pwd=master.toCharArray();try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
            assertNotNull(worker);
            if("setup".equals(phase)){
                String beforeDisabled=KanataDurableTxControl.sha256FileHex(file);
                var disabled=KanataP7NativeSocialDriver.signed(context,assets,worker,()->true).run(world);
                assertEquals("not-needed",disabled.status());assertEquals(0,disabled.windows());assertEquals(0,disabled.socialScenes());
                assertEquals(beforeDisabled,KanataDurableTxControl.sha256FileHex(file));
                final long[] versions={0,1};var actorIds=new java.util.ArrayList<String>();var actorRevs=new java.util.ArrayList<Long>();
                assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT revision FROM worlds WHERE id=?",new Object[]{world})){assertTrue(row.moveToFirst());versions[0]=row.getLong(0);assertFalse(row.moveToNext());}
                    try(var row=db.rawQuery("SELECT revision FROM autonomy_policies WHERE world_id=?",new Object[]{world})){if(row.moveToFirst()){versions[1]=row.getLong(0);assertFalse(row.moveToNext());}}
                    try(var row=db.rawQuery("SELECT id,revision FROM character_instances WHERE world_id=? ORDER BY id",new Object[]{world})){while(row.moveToNext()){actorIds.add(row.getString(0));actorRevs.add(row.getLong(1));}}
                    assertEquals(5,actorIds.size());guard.check();return true;
                }));
                long rev=versions[0];
                // Test synchronization only; ensure a completed half-hour
                // cannot appear between enabling and the immediate check.
                long untilBoundary=1800000L-System.currentTimeMillis()%1800000L;
                if(untilBoundary<10000)Thread.sleep(untilBoundary+100);
                var act=new KanataP7NativeActivitySql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","setWorldActivity","worldId",world,"worldRevision",rev,"autonomyEnabled",true,"proactiveEnabled",false,"notificationsEnabled",false)),()->true);
                worker.executeScopedWriteRehearsal(assets,act);rev=act.receipt().projection().world().revision();
                long resumedWatermark=act.receipt().projection().world().watermark();
                var resumed=KanataP7NativeSocialDriver.signed(context,assets,worker,()->true).run(world);
                assertEquals("not-needed",resumed.status());assertEquals(0,resumed.windows());assertEquals(0,resumed.socialScenes());
                assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT last_simulated_at FROM worlds WHERE id=?",new Object[]{world})){assertTrue(row.moveToFirst());assertEquals(resumedWatermark,row.getLong(0));}
                    for(String table:new String[]{"background_tasks","messages","usage_events"})try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                    guard.check();return true;
                }));
                for(int index=0;index<actorIds.size();index++){
                    var flag=new KanataP7NativeActivitySql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","setActorActivity","worldId",world,"worldRevision",rev,"actorId",actorIds.get(index),"actorRevision",actorRevs.get(index),"autonomyEnabled",index<2,"proactiveEnabled",false)),()->true);
                    worker.executeScopedWriteRehearsal(assets,flag);rev=flag.receipt().projection().world().revision();
                }
                var policy=new KanataP7NativeWorldPolicySql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","setWorldPolicy","worldId",world,"worldRevision",rev,"policyRevision",versions[1],"dailyDialogueLimit",limit,"maxCatchUpHours",6,"freedom","standard","quietStartMinute",0,"quietEndMinute",0,"socialChannel","private")),()->true);
                worker.executeScopedWriteRehearsal(assets,policy);rev=policy.receipt().projection().world().revision();
                for(int index=0;index<2;index++){
                    var schedule=new KanataP7NativeVirtualScheduleSql.Write(KanataP7NativeChatCommand.parse(java.util.Map.of("type","createActorSchedule","worldId",world,"actorId",actorIds.get(index),"worldRevision",rev,"daysMask",127,"startMinute",0,"endMinute",1440,"location","合成社交地点","activity","合成社交活动","resting",false)),()->true);
                    worker.executeScopedWriteRehearsal(assets,schedule);rev=schedule.receipt().worldRevision();
                }
                speakers[0]=actorIds.get(0);speakers[1]=actorIds.get(1);
                var seed=new KanataP7NativeSocialStage.FixtureSeed(world,speakers[0],speakers[1],rev,limit);
                worker.executeScopedWriteRehearsal(assets,seed);anchor[0]=seed.anchor();window[0]="none";task[0]="none";conv[0]="none";event[0]="none";
            }else{
                assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT last_simulated_at,autonomy_enabled,proactive_enabled,notifications_enabled FROM worlds WHERE id=?",new Object[]{world})){
                        assertTrue(row.moveToFirst());assertEquals(anchor[0]+1800000L,row.getLong(0));assertEquals(1,row.getLong(1));assertEquals(0,row.getLong(2));assertEquals(0,row.getLong(3));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT daily_dialogue_limit FROM autonomy_policies WHERE world_id=?",new Object[]{world})){assertTrue(row.moveToFirst());assertEquals(limit,row.getLong(0));}
                    try(var row=db.rawQuery("SELECT id,state,lease_until,json_extract(metadata_json,'$.simulationWindow.start'),json_extract(metadata_json,'$.simulationWindow.end') FROM background_tasks WHERE world_id=? AND kind='world' AND window_task_id IS NULL",new Object[]{world})){
                        assertTrue(row.moveToFirst());if("read".equals(phase))assertEquals(window[0],row.getString(0));else window[0]=row.getString(0);
                        assertEquals("succeeded",row.getString(1));assertEquals(0,row.getLong(2));assertEquals(anchor[0],row.getLong(3));assertEquals(anchor[0]+1800000L,row.getLong(4));assertFalse(row.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT count(*) FROM task_result_events WHERE world_id=? AND task_id=?",new Object[]{world,window[0]})){
                        assertTrue(row.moveToFirst());long count=row.getLong(0);assertTrue(count>0&&count<=16);if("read".equals(phase))assertEquals(rules[0],count);else rules[0]=count;
                    }
                    if(zero){
                        try(var row=db.rawQuery("SELECT count(*) FROM background_tasks WHERE world_id=? AND window_task_id IS NOT NULL",new Object[]{world})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                        for(String table:new String[]{"messages","usage_events"})try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){assertTrue(row.moveToFirst());assertEquals(0,row.getLong(0));}
                    }else{
                        try(var row=db.rawQuery("SELECT t.id,t.state,t.conversation_id,e.id,e.status,e.visibility,t.lease_until,t.window_task_id FROM background_tasks t JOIN task_result_events r ON r.world_id=t.world_id AND r.task_id=t.id JOIN world_events e ON e.world_id=r.world_id AND e.id=r.event_id WHERE t.world_id=? AND t.window_task_id=?",new Object[]{world,window[0]})){
                            assertTrue(row.moveToFirst());if("read".equals(phase)){assertEquals(task[0],row.getString(0));assertEquals(conv[0],row.getString(2));assertEquals(event[0],row.getString(3));}else{task[0]=row.getString(0);conv[0]=row.getString(2);event[0]=row.getString(3);}
                            assertEquals("succeeded",row.getString(1));assertEquals("committed",row.getString(4));assertEquals("participants",row.getString(5));assertEquals(0,row.getLong(6));assertEquals(window[0],row.getString(7));assertFalse(row.moveToNext());
                        }
                        try(var row=db.rawQuery("SELECT m.sender_id,m.content,m.revision,m.status FROM task_sources s JOIN event_sources es ON es.world_id=s.world_id AND es.message_id=s.message_id AND es.message_revision=s.message_revision JOIN messages m ON m.world_id=s.world_id AND m.id=s.message_id AND m.revision=s.message_revision WHERE s.world_id=? AND s.task_id=? AND es.event_id=? AND m.conversation_id=? AND m.turn_id=s.task_id AND m.batch_id=s.task_id ORDER BY m.created_at,m.rowid",new Object[]{world,task[0],event[0],conv[0]})){
                            for(int i=0;i<2;i++){assertTrue(row.moveToNext());assertEquals(speakers[i],row.getString(0));assertEquals(i==0?"原生角色交流封闭验收第一段":"原生角色交流封闭验收第二段",row.getString(1));assertEquals(1,row.getLong(2));assertEquals("complete",row.getString(3));}assertFalse(row.moveToNext());
                        }
                        try(var row=db.rawQuery("SELECT instance_id,status,model,prompt_tokens,completion_tokens,purpose FROM usage_events WHERE world_id=? AND conversation_id=? AND turn_id=? ORDER BY rowid",new Object[]{world,conv[0],task[0]})){
                            for(String actor:speakers){assertTrue(row.moveToNext());assertEquals(actor,row.getString(0));assertEquals("succeeded",row.getString(1));assertEquals("p7-native-social-fixture",row.getString(2));assertTrue(row.isNull(3));assertTrue(row.isNull(4));assertEquals("world",row.getString(5));}assertFalse(row.moveToNext());
                        }
                        for(String table:new String[]{"messages","usage_events"})try(var row=db.rawQuery("SELECT count(*) FROM "+table,new Object[]{})){assertTrue(row.moveToFirst());assertEquals(2,row.getLong(0));}
                    }
                    guard.check();return true;
                }));
            }
        }finally{java.util.Arrays.fill(pwd,'\0');}
        String committed=KanataDurableTxControl.sha256FileHex(file);if("read".equals(phase))assertEquals(original,committed);else assertNotEquals(original,committed);
        var after=KanataDurableTxControl.probe(context,root,null,null);assertEquals(head.headRecord.recordDigest,after.headRecord.recordDigest);assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinarySocialFrontPhase",phase);marker.putString("ordinarySocialFrontZero",String.valueOf(zero));marker.putString("ordinarySocialFrontPid",String.valueOf(Process.myPid()));marker.putString("ordinarySocialFrontDb",committed);marker.putString("ordinarySocialFrontAnchor",String.valueOf(anchor[0]));marker.putString("ordinarySocialFrontRules",String.valueOf(rules[0]));
        marker.putString("ordinarySocialFrontFirst",speakers[0]);marker.putString("ordinarySocialFrontSecond",speakers[1]);marker.putString("ordinarySocialFrontWindow",window[0]);marker.putString("ordinarySocialFrontTask",task[0]);marker.putString("ordinarySocialFrontConversation",conv[0]);marker.putString("ordinarySocialFrontEvent",event[0]);marker.putString("ordinarySocialFrontVerified","true");instr.sendStatus(0,marker);
    }

    /** Reuse the actual post-reply L3 candidate, then explicit signed
     * management UI and separate cold readback. No new provider request. */
    @Test public void ordinaryPresetMemoryReviewAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        var context=instr.getTargetContext();var assets=instr.getContext();KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7MemoryReviewCold")),dismiss="true".equals(args.getString("p7MemoryReviewDismiss"));
        String world=args.getString("p7PresetSeedWorld"),conv=args.getString("p7PostReplyConversation"),actor=args.getString("p7PostReplyActor"),
            memoryTask=args.getString("p7PostReplyMemory"),master="Synthetic-P7-ordinary-stage-4681";
        String[] memory={args.getString("p7MemoryReviewId")};
        var root=KanataDurableTxControl.defaultControlRoot(context);var head=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",head.reasonCode);var file=KanataDurableTxControl.generationDbFile(root,head.headRecord.activeGenerationId);
        String original=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7MemoryReviewDb"),original);
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        if(!cold){
            char[] pwd=master.toCharArray();try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,pwd,se,we,()->true)){
                assertNotNull(worker);memory[0]=(String)worker.backup((db,guard)->{
                    try(var row=db.rawQuery("SELECT m.id,m.status,m.revision,m.content,(SELECT count(*) FROM memory_sources s WHERE s.world_id=m.world_id AND s.memory_id=m.id) FROM task_result_memories r JOIN memories m ON m.world_id=r.world_id AND m.id=r.memory_id WHERE r.world_id=? AND r.task_id=? AND m.owner_id=? AND m.conversation_id=? AND m.layer='L3'",new Object[]{world,memoryTask,actor,conv})){
                        assertTrue(row.moveToFirst());String id=row.getString(0);assertEquals("candidate",row.getString(1));assertEquals(1,row.getLong(2));assertEquals("原生封闭候选记忆",row.getString(3));assertEquals(25,row.getLong(4));assertFalse(row.moveToNext());guard.check();return id;
                    }
                });
            }finally{java.util.Arrays.fill(pwd,'\0');}
            assertEquals(original,KanataDurableTxControl.sha256FileHex(file));
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                ready(ui);clickControl(ui,"p7-native-chat-unlock");enterDialog(master);choose(ui,"p7-native-world",world);choose(ui,"p7-native-conversation",conv);
                clickControl(ui,"p7-native-activity-controls");choose(ui,"p7-native-activity-actor",actor);
                clickControl(ui,"p7-native-memory-candidates");choose(ui,"p7-native-memory-candidate",memory[0]);
                waitDom(ui,control("p7-native-memory-review-content")+"&&"+control("p7-native-memory-review-content")+".textContent.includes('原生封闭候选记忆')");
                assertEquals("true",eval(ui,control("p7-native-memory-review")+".textContent.includes('未解决关联 0 条')"));
                clickControl(ui,dismiss?"p7-native-memory-dismiss":"p7-native-memory-adopt");
                clickControl(ui,"p7-native-memory-review-confirm");
                String status=dismiss?"候选记忆已舍弃并独立读回":"候选记忆已采用并独立读回";
                waitDom(ui,"document.body.textContent.includes('"+status+"')&&"+control("p7-native-chat-rehearsal")+".getAttribute('aria-busy')==='false'");
                clickControl(ui,"p7-native-chat-lock");
            }
            KanataSqlitePlugin.closeAdmission();se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
            KanataDurableWriterCoordinator.closeAdmission();we=KanataDurableWriterCoordinator.getBarrierEpoch();
            KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        }
        char[] verify=master.toCharArray();try(var worker=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,verify,se,we,()->true)){
            assertNotNull(worker);
            var reviewScope=new KanataP7NativeMemoryReviewState.Scope(world,conv,actor);
            var read=KanataP7NativeMemoryReviewStage.read(context,assets,worker,KanataP7NativeMemoryReviewState.inspectRequest(reviewScope,memory[0]),()->true);
            var inspected=KanataP7NativeMemoryReviewState.inspected(read.receipt(),reviewScope,memory[0]);
            assertEquals(dismiss?"deleted":"active",inspected.get("status"));assertEquals(2L,inspected.get("revision"));assertEquals(25L,inspected.get("sourceCount"));assertEquals(!dismiss,inspected.get("confirmed"));assertEquals(dismiss,inspected.get("redacted"));
            assertEquals(Boolean.TRUE,worker.backup((db,guard)->{
                try(var row=db.rawQuery("SELECT m.status,m.revision,m.content,(SELECT count(*) FROM memory_sources s WHERE s.world_id=m.world_id AND s.memory_id=m.id),m.confidence FROM task_result_memories r JOIN memories m ON m.world_id=r.world_id AND m.id=r.memory_id WHERE r.world_id=? AND r.task_id=? AND m.id=? AND m.owner_id=? AND m.conversation_id=? AND m.layer='L3'",new Object[]{world,memoryTask,memory[0],actor,conv})){
                    assertTrue(row.moveToFirst());assertEquals(dismiss?"deleted":"active",row.getString(0));assertEquals(2,row.getLong(1));assertEquals(dismiss?"（已删除的记忆内容）":"原生封闭候选记忆",row.getString(2));assertEquals(25,row.getLong(3));if(!dismiss)assertEquals("confirmed",row.getString(4));assertFalse(row.moveToNext());
                }
                int originals=0,responses=0;var texts=new java.util.HashSet<String>();
                try(var row=db.rawQuery("SELECT role,content,revision,coalesce(deleted,0) FROM messages WHERE world_id=? AND conversation_id=?",new Object[]{world,conv})){
                    while(row.moveToNext()){assertEquals(1,row.getLong(2));assertEquals(0,row.getLong(3));if("user".equals(row.getString(0))){originals++;assertTrue(texts.add(row.getString(1)));}else{responses++;assertEquals("完整上下文离线模型回复",row.getString(1));}}
                }assertEquals(24,originals);assertEquals(1,responses);
                for(int n=0;n<24;n++)assertTrue(texts.contains("原生实际记忆原文-"+String.format(java.util.Locale.ROOT,"%02d",n)));
                try(var row=db.rawQuery("SELECT count(*) FROM usage_events WHERE world_id=? AND conversation_id=?",new Object[]{world,conv})){assertTrue(row.moveToFirst());assertEquals(3,row.getLong(0));}
                try(var row=db.rawQuery("SELECT state,lease_until FROM background_tasks WHERE world_id=? AND id=?",new Object[]{world,memoryTask})){assertTrue(row.moveToFirst());assertEquals("succeeded",row.getString(0));assertEquals(0,row.getLong(1));}
                guard.check();return true;
            }));
        }finally{java.util.Arrays.fill(verify,'\0');}
        String committed=KanataDurableTxControl.sha256FileHex(file);if(cold)assertEquals(original,committed);else assertNotEquals(original,committed);
        var after=KanataDurableTxControl.probe(context,root,null,null);assertEquals(head.headRecord.recordDigest,after.headRecord.recordDigest);assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",after.reasonCode);
        assertThrows(KanataDurableTxControl.TxControlException.class,()->KanataDurableTxControl.assertOrdinaryWriteAllowed(context));
        var marker=new android.os.Bundle();marker.putString("ordinaryMemoryReviewPid",String.valueOf(Process.myPid()));marker.putString("ordinaryMemoryReviewCold",String.valueOf(cold));marker.putString("ordinaryMemoryReviewDismiss",String.valueOf(dismiss));marker.putString("ordinaryMemoryReviewDb",committed);marker.putString("ordinaryMemoryReviewId",memory[0]);marker.putString("ordinaryMemoryReviewVerified","true");instr.sendStatus(0,marker);
    }

}
