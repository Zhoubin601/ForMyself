package com.yubin.formyself;

import android.content.Context;
import android.os.Process;
import android.os.SystemClock;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import static org.junit.Assert.*;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static androidx.test.espresso.action.ViewActions.*;

/** One real ordinary app-owned first install, canonical preset, source send and
 * independent cold process readback. No real provider configured or contacted. */
@RunWith(AndroidJUnit4.class)
public class KanataP7ProductEnrollmentUiTest {
    private static final String PASSWORD="Synthetic-product-native-4681";
    private static final String TEXT="真实产品接入专项合成源消息";
    private static String ctl(String name){return "document.querySelector('[data-test="+name+"]')";}
    private static String eval(ActivityScenario<MainActivity> ui,String js)throws Exception{
        var result=new CompletableFuture<String>();
        ui.onActivity(a->a.getBridge().getWebView().evaluateJavascript(js,result::complete));
        return result.get(30,TimeUnit.SECONDS);
    }
    private static void waitDom(ActivityScenario<MainActivity> ui,String js)throws Exception{
        long deadline=SystemClock.elapsedRealtime()+150_000;
        while(SystemClock.elapsedRealtime()<deadline){
            if("true".equals(eval(ui,"Boolean("+js+")")))return;
            Thread.sleep(100);
        }
        throw new AssertionError("PRODUCT_UI_TIMEOUT:"+js);
    }
    private static void clickUi(ActivityScenario<MainActivity> ui,String name)throws Exception{
        String sel=ctl(name);waitDom(ui,sel+"&&!"+sel+".disabled");eval(ui,sel+".click()");
    }
    private static void password(String value)throws Exception{
        long deadline=SystemClock.elapsedRealtime()+45_000;
        for(;;){
            try{onView(isAssignableFrom(android.widget.EditText.class)).inRoot(isDialog()).perform(replaceText(value));break;}
            catch(RuntimeException|AssertionError waiting){if(SystemClock.elapsedRealtime()>=deadline)throw waiting;Thread.sleep(100);}
        }
        onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click());
    }
    private static String openConversation(ActivityScenario<MainActivity> ui)throws Exception{
        String world=ctl("p7-shared-world");waitDom(ui,world);eval(ui,world+".click()");
        String conv=ctl("p7-shared-conversation");waitDom(ui,conv);eval(ui,conv+".click()");
        return (String)new org.json.JSONTokener(eval(ui,conv+".dataset.conversationId")).nextValue();
    }
    @Test public void productFreshAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var context=instr.getTargetContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));
        assertTrue(BuildConfig.KANATA_PRODUCT_INTEGRATION);assertFalse(BuildConfig.KANATA_ORDINARY_ENROLLMENT_REHEARSAL);
        assertTrue(KanataP7NativeChatPlugin.productBuild(context));assertEquals("com.yubin.formyself",context.getPackageName());
        assertEquals(34,android.os.Build.VERSION.SDK_INT);assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        boolean cold="true".equals(args.getString("p7ProductCold"));
        if(cold)assertNotEquals(Integer.parseInt(args.getString("p7ProductPriorPid")),Process.myPid());
        String messageId;
        var root=KanataDurableTxControl.defaultControlRoot(context);
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            waitDom(ui,ctl("p7-native-shared-read-view"));
            if(!cold){
                clickUi(ui,"p7-product-enroll-fresh");password(PASSWORD);password(PASSWORD);
                waitDom(ui,ctl("p7-shared-native-unlock")+"&&!"+ctl("p7-shared-native-unlock")+".disabled");
                assertTrue(KanataDurableTxControl.isAppOwnedProductReady(context,KanataDurableTxControl.probe(context,root,null,null)));
                clickUi(ui,"p7-shared-native-unlock");password("wrong-product-password");
                waitDom(ui,ctl("p7-shared-native-unlock")+"&&!"+ctl("p7-shared-native-unlock")+".disabled");
                assertEquals("false",eval(ui,"Boolean("+ctl("kanata-p7-sqlite-view")+")"));
            }
            clickUi(ui,"p7-shared-native-unlock");password(PASSWORD);
            if(!cold){clickUi(ui,"p7-product-preset-request");clickUi(ui,"p7-product-preset-confirm");}
            String conversation=openConversation(ui);
            if(cold)assertEquals(args.getString("p7ProductConversation"),conversation);
            String rows="Array.from(document.querySelectorAll('[data-test=p7-shared-message]')).filter(e=>e.innerText.includes("+JSONObject.quote(TEXT)+"))";
            if(!cold){
                assertEquals("0",eval(ui,rows+".length"));
                String input=ctl("kanata-p7-send-textarea");waitDom(ui,input+"&&!"+input+".disabled");
                eval(ui,"(()=>{const e="+input+";e.value="+JSONObject.quote(TEXT)+";e.dispatchEvent(new Event('input',{bubbles:true}));})()");
                eval(ui,ctl("kanata-p7-send-form")+".requestSubmit()");
                // Missing provider configuration is expected. The real source
                // was committed; no fabricated assistant and no automatic replay.
                waitDom(ui,ctl("p7-shared-native-unlock")+"&&!"+ctl("p7-shared-native-unlock")+".disabled");
                clickUi(ui,"p7-shared-native-unlock");password(PASSWORD);
                assertEquals(conversation,openConversation(ui));
            }
            waitDom(ui,rows+".length===1");
            messageId=(String)new org.json.JSONTokener(eval(ui,rows+"[0].dataset.messageId")).nextValue();
            if(cold)assertEquals(args.getString("p7ProductMessageId"),messageId);
            assertEquals("1",eval(ui,rows+".length"));
            if(cold){
                // Save only synthetic configuration on the disposable product
                // test app. No send after this point, hence no HTTPS request.
                clickUi(ui,"p7-product-provider-settings");
                onView(withHint("HTTPS API 地址")).inRoot(isDialog()).perform(replaceText("https://example.test/v1"));
                onView(withHint("模型 ID")).inRoot(isDialog()).perform(replaceText("product-config-test"));
                onView(withHint("API Key")).inRoot(isDialog()).perform(replaceText("synthetic-product-config-key"));
                onView(withText("保存")).inRoot(isDialog()).perform(click());
                waitDom(ui,"document.body.textContent.includes('模型配置已保存')");
                var configured=KanataP7ProductProviderSettings.snapshot(context);
                assertTrue(KanataP7ProductProviderSettings.verifyNext(configured));
                assertEquals("product-config-test",new JSONObject(configured.config()).getString("model"));
                assertFalse(KanataDurableTxControl.productProviderIntentPresent(context));
                clickUi(ui,"p7-shared-native-unlock");password(PASSWORD);assertEquals(conversation,openConversation(ui));
                waitDom(ui,rows+".length===1");
            }
            clickUi(ui,"p7-shared-native-lock");
            var state=KanataDurableTxControl.probe(context,root,null,null);
            assertTrue(KanataDurableTxControl.isAppOwnedProductReady(context,state));
            assertFalse(KanataP7SettingsStorageRoute.hasUnfinishedEnrollment(context.getNoBackupFilesDir()));
            var report=new android.os.Bundle();report.putString("productPid",String.valueOf(Process.myPid()));
            report.putString("productConversation",conversation);report.putString("productMessageId",messageId);
            report.putString("productExactSourceReadback","true");report.putString("productCold",String.valueOf(cold));
            instr.sendStatus(0,report);
        }
    }
    @Test public void productLegacyMigrationAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var context=instr.getTargetContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));
        assertTrue(KanataP7NativeChatPlugin.productBuild(context));
        assertEquals(34,android.os.Build.VERSION.SDK_INT);assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        boolean cold="true".equals(args.getString("p7ProductCold"));
        if(cold)assertNotEquals(Integer.parseInt(args.getString("p7ProductPriorPid")),Process.myPid());
        JSONObject fixture;
        try(var in=instr.getContext().getAssets().open("kanata-p7-legacy-migration-v1-105.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
        assertEquals("kanata-p7-legacy-migration-v1",fixture.getString("format"));
        String legacyPassword="字🙂-test-only";
        var root=KanataDurableTxControl.defaultControlRoot(context);
        var dir=context.getFilesDir().toPath().resolve("formyself");var primary=dir.resolve("kanata-v1.enc");
        var pages=dir.resolve("kanata-pages-v1");var archives=fixture.getJSONArray("archivePages");
        var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
        if(!cold){
            assertFalse(root.exists());assertFalse(java.nio.file.Files.exists(primary));
            java.nio.file.Files.createDirectories(pages);
            java.nio.file.Files.write(primary,fixture.getString("primary").getBytes(java.nio.charset.StandardCharsets.US_ASCII),java.nio.file.StandardOpenOption.CREATE_NEW);
            for(int i=0;i<archives.length();i++){
                var page=archives.getJSONObject(i);String name=page.getString("key");
                assertTrue(name.matches("[a-f0-9]{64}"));
                java.nio.file.Files.write(pages.resolve(name+".enc"),page.getString("wire").getBytes(java.nio.charset.StandardCharsets.US_ASCII),java.nio.file.StandardOpenOption.CREATE_NEW);
            }
            assertTrue(prefs.getAll().isEmpty());
            char[] chars=legacyPassword.toCharArray();String verifier;
            try{verifier=KanataP7PersistedAuthProbe.buildNativeCandidateVerifier(chars);}finally{java.util.Arrays.fill(chars,'\0');}
            assertTrue(prefs.edit().putString("my_master_password_verifier_v1",verifier)
                    .putString("my_password_vault_encrypted",fixture.getString("rotationVaultRecords"))
                    .putString("my_password_vault_categories_encrypted",fixture.getString("rotationVaultCategories")).commit());
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                clickUi(ui,"p7-product-enroll-fresh");password(legacyPassword);
                waitDom(ui,ctl("p7-product-enroll-fresh")+"&&"+ctl("p7-product-enroll-fresh")+".textContent.includes('验证并发布迁移')&&!"+ctl("p7-product-enroll-fresh")+".disabled");
                clickUi(ui,"p7-product-enroll-fresh");password(legacyPassword);
                waitDom(ui,ctl("p7-product-enroll-fresh")+"&&"+ctl("p7-product-enroll-fresh")+".textContent.includes('确认启用已迁移库')&&!"+ctl("p7-product-enroll-fresh")+".disabled");
                clickUi(ui,"p7-product-enroll-fresh");password(legacyPassword);
                waitDom(ui,ctl("p7-shared-native-unlock")+"&&!"+ctl("p7-shared-native-unlock")+".disabled");
                clickUi(ui,"p7-shared-native-unlock");password(legacyPassword);
                waitDom(ui,ctl("p7-shared-world"));clickUi(ui,"p7-shared-native-lock");
            }
        }else{
            try(var ui=ActivityScenario.launch(MainActivity.class)){
                clickUi(ui,"p7-shared-native-unlock");password(legacyPassword);waitDom(ui,ctl("p7-shared-world"));clickUi(ui,"p7-shared-native-lock");
            }
        }
        assertTrue(KanataDurableTxControl.isAppOwnedProductReady(context,KanataDurableTxControl.probe(context,root,null,null)));
        assertEquals(fixture.getString("primaryHash"),KanataDurableTxControl.sha256FileHex(primary.toFile()));
        for(int i=0;i<archives.length();i++){
            var page=archives.getJSONObject(i);assertEquals(page.getString("wire"),new String(java.nio.file.Files.readAllBytes(pages.resolve(page.getString("key")+".enc")),java.nio.charset.StandardCharsets.US_ASCII));
        }
        assertEquals(fixture.getString("rotationVaultRecords"),prefs.getString("my_password_vault_encrypted",null));
        assertEquals(fixture.getString("rotationVaultCategories"),prefs.getString("my_password_vault_categories_encrypted",null));
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            assertEquals(Boolean.TRUE,worker.submit(()->{
                KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                char[] chars=legacyPassword.toCharArray();
                try(var session=KanataDurableTxControl.openAppOwnedProductSession(context,chars,se,we,()->true)){
                    assertNotNull(session);
                    return session.backup((db,guard)->{
                        guard.check();
                        try(var row=db.rawQuery("SELECT count(*) FROM messages",new Object[0])){assertTrue(row.moveToFirst());assertEquals(105,row.getInt(0));}
                        try(var row=db.rawQuery("SELECT user_id,data_version FROM dataset_metadata WHERE singleton=1",new Object[0])){
                            assertTrue(row.moveToFirst());assertEquals(fixture.getString("dataset"),row.getString(0));assertEquals(fixture.getLong("version"),row.getLong(1));assertFalse(row.moveToNext());
                        }
                        return Boolean.TRUE;
                    });
                }finally{java.util.Arrays.fill(chars,'\0');}
            }).get(90,TimeUnit.SECONDS));
        }finally{worker.shutdownNow();}
        var report=new android.os.Bundle();report.putString("productMigrationPid",String.valueOf(Process.myPid()));
        report.putString("productMigrationCold",String.valueOf(cold));report.putString("productMigrationExact105Preserved","true");instr.sendStatus(0,report);
    }

    @Test public void productRotationAfterMigration()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var context=instr.getTargetContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));
        assertTrue(KanataP7NativeChatPlugin.productBuild(context));assertEquals(34,android.os.Build.VERSION.SDK_INT);
        assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        boolean cold="true".equals(args.getString("p7ProductCold"));
        if(cold)assertNotEquals(Integer.parseInt(args.getString("p7ProductPriorPid")),Process.myPid());
        String old="字🙂-test-only",next="字🙂-product-rotated-only";
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            if(!cold){
                clickUi(ui,"p7-shared-native-settings");clickUi(ui,"p7-native-rotation");
                onView(withHint("当前主密码")).inRoot(isDialog()).perform(replaceText(old));
                onView(withHint("新主密码")).inRoot(isDialog()).perform(replaceText(next));
                onView(withHint("确认新主密码")).inRoot(isDialog()).perform(replaceText(next));
                onView(withText("继续")).inRoot(isDialog()).perform(click());
                waitDom(ui,"document.body.textContent.includes('主密码更新与 Auth/Vault/SQLite 核验完成')");
                clickUi(ui,"p7-shared-settings-back");
            }
            clickUi(ui,"p7-shared-native-unlock");password(old);
            waitDom(ui,ctl("p7-shared-native-unlock")+"&&!"+ctl("p7-shared-native-unlock")+".disabled");
            assertEquals("false",eval(ui,"Boolean("+ctl("kanata-p7-sqlite-view")+")"));
            clickUi(ui,"p7-shared-native-unlock");password(next);
            waitDom(ui,ctl("p7-shared-world"));clickUi(ui,"p7-shared-native-lock");
        }
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            assertEquals(Boolean.TRUE,worker.submit(()->{
                KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                char[] prior=old.toCharArray(),chosen=next.toCharArray();
                try{
                    assertFalse(KanataP7PersistedAuthProbe.verifyPersisted(context,prior));
                    assertTrue(KanataP7PersistedAuthProbe.verifyPersisted(context,chosen));
                    assertTrue(KanataP7PreviousVaultReplayProbe.decryptsExistingSlots(context,chosen));
                    assertFalse(KanataP7PreviousVaultReplayProbe.decryptsExistingSlots(context,prior));
                    try(var session=KanataDurableTxControl.openAppOwnedProductSession(context,chosen,se,we,()->true)){
                        assertNotNull(session);
                        return session.backup((db,guard)->{
                            guard.check();try(var row=db.rawQuery("SELECT count(*) FROM messages",new Object[0])){
                                assertTrue(row.moveToFirst());assertEquals(105,row.getLong(0));
                            }
                            return Boolean.TRUE;
                        });
                    }
                }finally{java.util.Arrays.fill(prior,'\0');java.util.Arrays.fill(chosen,'\0');}
            }).get(90,TimeUnit.SECONDS));
        }finally{worker.shutdownNow();}
        JSONObject fixture;
        try(var in=instr.getContext().getAssets().open("kanata-p7-legacy-migration-v1-105.json")){
            fixture=new JSONObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
        assertEquals(fixture.getString("primaryHash"),KanataDurableTxControl.sha256FileHex(new java.io.File(context.getFilesDir(),"formyself/kanata-v1.enc")));
        var report=new android.os.Bundle();report.putString("productRotationPid",String.valueOf(Process.myPid()));
        report.putString("productRotationCold",String.valueOf(cold));report.putString("productRotationAuthVaultSqliteVerified","true");instr.sendStatus(0,report);
    }

    @Test public void productDirectoryAfterRotation()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var c=instr.getTargetContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));
        assertTrue(KanataP7NativeChatPlugin.productBuild(c));assertEquals(34,android.os.Build.VERSION.SDK_INT);
        assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        boolean cold="true".equals(args.getString("p7ProductCold"));
        if(cold)assertNotEquals(Integer.parseInt(args.getString("p7ProductPriorPid")),Process.myPid());
        String initial="P7 产品目录合成世界",renamed="P7 产品目录改名后";
        String match="Array.from(document.querySelectorAll('[data-test=p7-shared-world]')).filter(e=>e.innerText.trim()==="+JSONObject.quote(renamed)+")";
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            clickUi(ui,"p7-shared-native-unlock");password("字🙂-product-rotated-only");
            waitDom(ui,ctl("kanata-p7-sqlite-view"));
            if(!cold){
                clickUi(ui,"p7-product-world-create");
                String field=ctl("p7-product-directory-title");waitDom(ui,field+"&&!"+field+".disabled");
                eval(ui,"(()=>{const e="+field+";e.value="+JSONObject.quote(initial)+";e.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickUi(ui,"p7-product-directory-save");
                String created="Array.from(document.querySelectorAll('[data-test=p7-shared-world]')).filter(e=>e.innerText.trim()==="+JSONObject.quote(initial)+")";
                waitDom(ui,created+".length===1");eval(ui,created+"[0].click()");
                clickUi(ui,"p7-product-world-rename");waitDom(ui,field+"&&"+field+".value==="+JSONObject.quote(initial));
                eval(ui,"(()=>{const e="+field+";e.value="+JSONObject.quote(renamed)+";e.dispatchEvent(new Event('input',{bubbles:true}));})()");
                clickUi(ui,"p7-product-directory-save");
            }
            waitDom(ui,match+".length===1");
            String world=(String)new org.json.JSONTokener(eval(ui,match+"[0].dataset.worldId")).nextValue();
            assertNotNull(world);
            if(cold)assertEquals(args.getString("p7ProductWorld"),world);
            else eval(ui,match+"[0].click()");
            var report=new android.os.Bundle();report.putString("productDirectoryPid",String.valueOf(Process.myPid()));
            report.putString("productDirectoryWorld",world);report.putString("productDirectoryCold",String.valueOf(cold));
            report.putString("productDirectoryExactRename","true");instr.sendStatus(0,report);
        }
    }

    @Test public void productNativeCardAfterDirectory()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var c=instr.getTargetContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));assertTrue(KanataP7NativeChatPlugin.productBuild(c));
        assertEquals(34,android.os.Build.VERSION.SDK_INT);assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        boolean cold="true".equals(args.getString("p7ProductCold"));
        if(cold)assertNotEquals(Integer.parseInt(args.getString("p7ProductPriorPid")),Process.myPid());
        String title="P7 正式角色卡合成用例",password="字🙂-product-rotated-only";
        var resolver=c.getContentResolver();android.net.Uri uri=null;
        try{
            if(!cold){
                String name="Product-Card-"+java.util.UUID.randomUUID()+".json";
                var card=new JSONObject().put("spec","chara_card_v3").put("spec_version","3.0")
                    .put("data",new JSONObject().put("name",title).put("description","合成角色").put("first_mes","测试"));
                var values=new android.content.ContentValues();
                values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,name);
                values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE,"application/json");
                values.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,android.os.Environment.DIRECTORY_DOWNLOADS);
                values.put(android.provider.MediaStore.MediaColumns.IS_PENDING,1);
                uri=resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);assertNotNull(uri);
                try(var out=resolver.openOutputStream(uri,"w")){assertNotNull(out);out.write(card.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));}
                values.clear();values.put(android.provider.MediaStore.MediaColumns.IS_PENDING,0);assertEquals(1,resolver.update(uri,values,null,null));
                try(var ui=ActivityScenario.launch(MainActivity.class)){
                    clickUi(ui,"p7-shared-native-unlock");password(password);
                    clickUi(ui,"p7-product-card-import");password(password);
                    var automation=instr.getUiAutomation();var info=automation.getServiceInfo();int flags=info.flags;
                    info.flags|=android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;automation.setServiceInfo(info);
                    try{
                        long deadline=SystemClock.elapsedRealtime()+60_000;boolean clicked=false;
                        while(!clicked&&SystemClock.elapsedRealtime()<deadline){
                            var root=automation.getRootInActiveWindow();
                            if(root!=null&&java.util.Set.of("com.android.documentsui","com.google.android.documentsui").contains(String.valueOf(root.getPackageName()))){
                                for(var node:root.findAccessibilityNodeInfosByText(name)){
                                    if(!name.equals(String.valueOf(node.getText())))continue;
                                    var candidate=node;
                                    for(int i=0;i<5&&candidate!=null;i++,candidate=candidate.getParent()){
                                        if(candidate.isClickable()&&candidate.isEnabled()){
                                            clicked=candidate.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK);break;
                                        }
                                    }
                                    if(clicked)break;
                                }
                            }
                            if(!clicked)Thread.sleep(100);
                        }
                        assertTrue("PRODUCT_CARD_REAL_PICKER_NOT_SELECTED",clicked);
                    }finally{info.flags=flags;automation.setServiceInfo(info);}
                    password(password);
                    waitDom(ui,"document.body.textContent.includes('角色卡已导入')");
                }
            }
            var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
            try{
                assertEquals(Boolean.TRUE,worker.submit(()->{
                    KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                    KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                    KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                    char[] secret=password.toCharArray();
                    try(var session=KanataDurableTxControl.openAppOwnedProductSession(c,secret,se,we,()->true)){
                        assertNotNull(session);
                        var response=(java.util.Map<?,?>)session.readCommand(KanataP7NativeChatCommand.parse(java.util.Map.of("type","listCards")));
                        var data=(java.util.Map<?,?>)response.get("data");
                        var rows=(java.util.List<?>)data.get("entries");
                        assertEquals(1L,rows.stream().map(row->(java.util.Map<?,?>)row).filter(row->title.equals(row.get("title"))).count());
                        return Boolean.TRUE;
                    }finally{java.util.Arrays.fill(secret,'\0');}
                }).get(90,TimeUnit.SECONDS));
            }finally{worker.shutdownNow();}
            var report=new android.os.Bundle();report.putString("productCardPid",String.valueOf(Process.myPid()));
            report.putString("productCardCold",String.valueOf(cold));report.putString("productCardExactReadback","true");instr.sendStatus(0,report);
        }finally{if(uri!=null)resolver.delete(uri,null,null);}
    }

    @Test public void productMessageAndGroupControls()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var c=instr.getTargetContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));assertTrue(KanataP7NativeChatPlugin.productBuild(c));
        assertEquals(34,android.os.Build.VERSION.SDK_INT);assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        boolean cold="true".equals(args.getString("p7ProductCold"));
        if(cold)assertNotEquals(Integer.parseInt(args.getString("p7ProductPriorPid")),Process.myPid());
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            var proof=worker.submit(()->{
                KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                char[] secret="字🙂-product-rotated-only".toCharArray();
                try(var session=KanataDurableTxControl.openAppOwnedProductSession(c,secret,se,we,()->true)){
                    assertNotNull(session);
                    String[] ids=(String[])session.backup((db,guard)->{
                        String[] out=new String[5];guard.check();
                        try(var row=db.rawQuery("SELECT world_id,conversation_id,id FROM messages WHERE role='user' AND coalesce(deleted,0)=0 AND length(content) BETWEEN 1 AND 1000 ORDER BY id LIMIT 1",new Object[0])){
                            assertTrue(row.moveToFirst());for(int i=0;i<3;i++)out[i]=row.getString(i);
                        }
                        try(var row=db.rawQuery("SELECT world_id,id FROM conversations WHERE type='group' ORDER BY id LIMIT 1",new Object[0])){
                            assertTrue(row.moveToFirst());out[3]=row.getString(0);out[4]=row.getString(1);
                        }
                        guard.check();return out;
                    });
                    var message=java.util.Map.<String,Object>of("type","inspectMessageRevision","worldId",ids[0],"conversationId",ids[1],"messageId",ids[2]);
                    var group=java.util.Map.<String,Object>of("type","inspectGroupLimits","worldId",ids[3],"conversationId",ids[4]);
                    var m=(java.util.Map<?,?>)((java.util.Map<?,?>)session.readCommand(KanataP7NativeChatCommand.parse(message))).get("data");
                    var g=(java.util.Map<?,?>)((java.util.Map<?,?>)session.readCommand(KanataP7NativeChatCommand.parse(group))).get("data");
                    String changed="P7 正式消息修改合成验证";
                    if(!cold){
                        long rev=((Number)m.get("revision")).longValue();
                        var update=java.util.Map.<String,Object>of("type","reviseMessage","worldId",ids[0],"conversationId",ids[1],
                                "messageId",ids[2],"expectedRevision",rev,"content",changed);
                        session.readCommand(KanataP7NativeChatCommand.parse(update));
                        int current=((Number)g.get("maxSpeakers")).intValue(),next=current==2?3:2;
                        var limits=java.util.Map.<String,Object>of("type","setGroupLimits","worldId",ids[3],"conversationId",ids[4],
                                "expectedRevision",((Number)g.get("revision")).longValue(),"maxSpeakers",next,"maxMessages",8);
                        session.readCommand(KanataP7NativeChatCommand.parse(limits));
                    }
                    m=(java.util.Map<?,?>)((java.util.Map<?,?>)session.readCommand(KanataP7NativeChatCommand.parse(message))).get("data");
                    g=(java.util.Map<?,?>)((java.util.Map<?,?>)session.readCommand(KanataP7NativeChatCommand.parse(group))).get("data");
                    assertEquals(changed,m.get("content"));assertEquals(8,((Number)g.get("maxMessages")).intValue());
                    return new String[]{ids[2],ids[4],String.valueOf(m.get("revision")),String.valueOf(g.get("revision"))};
                }finally{java.util.Arrays.fill(secret,'\0');}
            }).get(120,TimeUnit.SECONDS);
            if(cold){
                assertEquals(args.getString("p7ProductMessage"),proof[0]);assertEquals(args.getString("p7ProductGroup"),proof[1]);
                assertEquals(args.getString("p7ProductMessageRevision"),proof[2]);assertEquals(args.getString("p7ProductGroupRevision"),proof[3]);
            }
            var report=new android.os.Bundle();report.putString("productControlsPid",String.valueOf(Process.myPid()));
            report.putString("productControlsCold",String.valueOf(cold));report.putString("productControlsExactReadback","true");
            report.putString("productControlsMessage",proof[0]);report.putString("productControlsGroup",proof[1]);
            report.putString("productControlsMessageRevision",proof[2]);report.putString("productControlsGroupRevision",proof[3]);instr.sendStatus(0,report);
        }finally{worker.shutdownNow();}
    }

    @Test public void productLifeAndActivityPolicy()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var c=instr.getTargetContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));assertTrue(KanataP7NativeChatPlugin.productBuild(c));
        assertEquals(34,android.os.Build.VERSION.SDK_INT);assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        boolean cold="true".equals(args.getString("p7ProductCold"));
        if(cold)assertNotEquals(Integer.parseInt(args.getString("p7ProductPriorPid")),Process.myPid());
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            assertEquals(Boolean.TRUE,worker.submit(()->{
                KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                char[] secret="字🙂-product-rotated-only".toCharArray();
                try(var session=KanataDurableTxControl.openAppOwnedProductSession(c,secret,se,we,()->true)){
                    assertNotNull(session);
                    String[] ids=(String[])session.backup((db,guard)->{
                        guard.check();
                        try(var row=db.rawQuery("SELECT i.world_id,i.id FROM character_instances i JOIN conversations c ON c.world_id=i.world_id AND c.type='private' JOIN conversation_participants m ON m.world_id=c.world_id AND m.conversation_id=c.id AND m.participant_id=i.id AND m.kind='character' ORDER BY i.id LIMIT 1",new Object[0])){
                            assertTrue(row.moveToFirst());return new String[]{row.getString(0),row.getString(1)};
                        }
                    });
                    var roleQuery=java.util.Map.<String,Object>of("type","inspectLifeBinding","moduleId","weight");
                    var activityQuery=java.util.Map.<String,Object>of("type","inspectWorldActivity","worldId",ids[0]);
                    var policyQuery=java.util.Map.<String,Object>of("type","inspectWorldPolicy","worldId",ids[0]);
                    var role=(java.util.Map<?,?>)((java.util.Map<?,?>)session.readCommand(KanataP7NativeChatCommand.parse(roleQuery))).get("data");
                    if(!cold){
                        var update=java.util.Map.<String,Object>of("type","setLifeBinding","moduleId","weight","bindingRevision",((Number)role.get("bindingRevision")).longValue(),
                                "selection","actor","worldId",ids[0],"instanceId",ids[1]);
                        session.readCommand(KanataP7NativeChatCommand.parse(update));
                        role=(java.util.Map<?,?>)((java.util.Map<?,?>)session.readCommand(KanataP7NativeChatCommand.parse(roleQuery))).get("data");
                        var grant=java.util.Map.<String,Object>of("type","setLifeGrant","moduleId","weight","bindingRevision",((Number)role.get("bindingRevision")).longValue(),
                                "grantRevision",((Number)role.get("grantRevision")).longValue(),"read",true,"remember",false,"share",false);
                        session.readCommand(KanataP7NativeChatCommand.parse(grant));
                        var activity=(java.util.Map<?,?>)((java.util.Map<?,?>)((java.util.Map<?,?>)session.readCommand(KanataP7NativeChatCommand.parse(activityQuery))).get("data")).get("projection");
                        var world=(java.util.Map<?,?>)activity.get("world");
                        var switches=java.util.Map.<String,Object>of("type","setWorldActivity","worldId",ids[0],"worldRevision",((Number)world.get("worldRevision")).longValue(),
                                "autonomyEnabled",false,"proactiveEnabled",false,"notificationsEnabled",false);
                        session.readCommand(KanataP7NativeChatCommand.parse(switches));
                        var policy=(java.util.Map<?,?>)((java.util.Map<?,?>)((java.util.Map<?,?>)session.readCommand(KanataP7NativeChatCommand.parse(policyQuery))).get("data")).get("projection");
                        var fields=(java.util.Map<?,?>)policy.get("fields");world=(java.util.Map<?,?>)policy.get("world");
                        var changed=new java.util.LinkedHashMap<String,Object>();changed.put("type","setWorldPolicy");changed.put("worldId",ids[0]);
                        changed.put("worldRevision",((Number)world.get("worldRevision")).longValue());changed.put("policyRevision",((Number)policy.get("policyRevision")).longValue());
                        for(var entry:fields.entrySet())changed.put(String.valueOf(entry.getKey()),entry.getValue());
                        changed.put("dailyDialogueLimit",0);session.readCommand(KanataP7NativeChatCommand.parse(changed));
                    }
                    role=(java.util.Map<?,?>)((java.util.Map<?,?>)session.readCommand(KanataP7NativeChatCommand.parse(roleQuery))).get("data");
                    var bound=(java.util.Map<?,?>)role.get("role");
                    assertNotNull(bound);assertEquals(ids[0],bound.get("worldId"));assertEquals(ids[1],bound.get("instanceId"));
                    assertEquals(Boolean.TRUE,role.get("read"));assertEquals(Boolean.FALSE,role.get("remember"));assertEquals(Boolean.FALSE,role.get("share"));
                    var policy=(java.util.Map<?,?>)((java.util.Map<?,?>)((java.util.Map<?,?>)session.readCommand(KanataP7NativeChatCommand.parse(policyQuery))).get("data")).get("projection");
                    assertEquals(0,((Number)((java.util.Map<?,?>)policy.get("fields")).get("dailyDialogueLimit")).intValue());
                    var world=(java.util.Map<?,?>)policy.get("world");assertEquals(Boolean.FALSE,world.get("autonomyEnabled"));assertEquals(Boolean.FALSE,world.get("proactiveEnabled"));assertEquals(Boolean.FALSE,world.get("notificationsEnabled"));
                    return Boolean.TRUE;
                }finally{java.util.Arrays.fill(secret,'\0');}
            }).get(120,TimeUnit.SECONDS));
        }finally{worker.shutdownNow();}
        var report=new android.os.Bundle();report.putString("productPolicyPid",String.valueOf(Process.myPid()));
        report.putString("productPolicyCold",String.valueOf(cold));report.putString("productPolicyExactReadback","true");instr.sendStatus(0,report);
    }

    @Test public void productLifeInsightWithoutProviderRefusesBeforeDispatch()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var c=instr.getTargetContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));assertTrue(KanataP7NativeChatPlugin.productBuild(c));
        assertEquals(34,android.os.Build.VERSION.SDK_INT);assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            assertEquals(Boolean.TRUE,worker.submit(()->{
                KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                char[] secret="字🙂-product-rotated-only".toCharArray();
                try(var session=KanataDurableTxControl.openAppOwnedProductSession(c,secret,se,we,()->true)){
                    assertNotNull(session);
                    var prefs=c.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
                    assertFalse("Disposable migrated fixture must have no provider",prefs.contains("my_ai_provider_settings_v1"));
                    var before=(Long)session.backup((db,g)->{g.check();try(var rows=db.rawQuery("SELECT count(*) FROM usage_events",new Object[0])){assertTrue(rows.moveToFirst());return rows.getLong(0);}});
                    var result=KanataP7ProductLifeInsight.run(c,c.getApplicationContext(),session,"weight","synthetic-product-insight",1,()->true,SystemClock.elapsedRealtime()+20_000);
                    assertEquals("provider-unavailable",result.get("status"));
                    var after=(Long)session.backup((db,g)->{g.check();try(var rows=db.rawQuery("SELECT count(*) FROM usage_events",new Object[0])){assertTrue(rows.moveToFirst());return rows.getLong(0);}});
                    assertEquals(before,after);return Boolean.TRUE;
                }finally{java.util.Arrays.fill(secret,'\0');}
            }).get(90,TimeUnit.SECONDS));
        }finally{worker.shutdownNow();}
        var report=new android.os.Bundle();report.putString("productLifeNoProviderNoAttempt","true");instr.sendStatus(0,report);
    }

    @Test public void productRuleWorldNeverDispatchesModel()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var c=instr.getTargetContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));assertTrue(KanataP7NativeChatPlugin.productBuild(c));
        assertEquals(34,android.os.Build.VERSION.SDK_INT);assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            assertEquals(Boolean.TRUE,worker.submit(()->{
                KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                char[] secret="字🙂-product-rotated-only".toCharArray();
                try(var session=KanataDurableTxControl.openAppOwnedProductSession(c,secret,se,we,()->true)){
                    assertNotNull(session);
                    String world=(String)session.backup((db,g)->{g.check();try(var row=db.rawQuery("SELECT id FROM worlds WHERE autonomy_enabled=0 AND coalesce(archived,0)=0 ORDER BY id LIMIT 1",new Object[0])){assertTrue(row.moveToFirst());return row.getString(0);}});
                    Long usage=(Long)session.backup((db,g)->{g.check();try(var row=db.rawQuery("SELECT count(*) FROM usage_events",new Object[0])){assertTrue(row.moveToFirst());return row.getLong(0);}});
                    var command=java.util.Map.<String,Object>of("type","runProductRuleWorld","worldId",world);
                    var result=(java.util.Map<?,?>)((java.util.Map<?,?>)session.readCommand(KanataP7NativeChatCommand.parse(command))).get("data");
                    assertEquals("not-needed",result.get("status"));assertEquals(0,((Number)result.get("windows")).intValue());
                    Long after=(Long)session.backup((db,g)->{g.check();try(var row=db.rawQuery("SELECT count(*) FROM usage_events",new Object[0])){assertTrue(row.moveToFirst());return row.getLong(0);}});
                    assertEquals(usage,after);return Boolean.TRUE;
                }finally{java.util.Arrays.fill(secret,'\0');}
            }).get(90,TimeUnit.SECONDS));
        }finally{worker.shutdownNow();}
        var report=new android.os.Bundle();report.putString("productRuleDisabledNoAttempt","true");instr.sendStatus(0,report);
    }

    @Test public void productOrganizerMissingProviderKeepsOriginals()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var c=instr.getTargetContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));assertTrue(KanataP7NativeChatPlugin.productBuild(c));
        assertEquals(34,android.os.Build.VERSION.SDK_INT);assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            assertEquals(Boolean.TRUE,worker.submit(()->{
                KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                char[] secret="字🙂-product-rotated-only".toCharArray();
                try(var session=KanataDurableTxControl.openAppOwnedProductSession(c,secret,se,we,()->true)){
                    assertNotNull(session);
                    var prefs=c.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
                    assertFalse(prefs.contains("my_ai_provider_settings_v1"));
                    String[] scope=(String[])session.backup((db,g)->{
                        g.check();try(var row=db.rawQuery("SELECT c.world_id,c.id,p.participant_id FROM conversations c JOIN conversation_participants p ON p.world_id=c.world_id AND p.conversation_id=c.id AND p.kind='character' WHERE c.type='private' ORDER BY c.id LIMIT 1",new Object[0])){
                            assertTrue(row.moveToFirst());return new String[]{row.getString(0),row.getString(1),row.getString(2)};
                        }
                    });
                    long[] before=(long[])session.backup((db,g)->{
                        g.check();try(var row=db.rawQuery("SELECT (SELECT count(*) FROM messages),(SELECT count(*) FROM usage_events)",new Object[0])){assertTrue(row.moveToFirst());return new long[]{row.getLong(0),row.getLong(1)};}
                    });
                    var driver=KanataP7NativeActualOrganizerDriver.product(c,c.getApplicationContext(),session,KanataP7NativeActualOrganizerDriver.Kind.SUMMARY,
                            "product-summary-test",1,()->true,SystemClock.elapsedRealtime()+90_000);
                    var receipt=driver.run(scope[0],scope[1],scope[2]);
                    assertTrue(java.util.Set.of("failed","not-needed").contains(receipt.status()));assertEquals(0,receipt.resultCount());
                    long[] after=(long[])session.backup((db,g)->{
                        g.check();try(var row=db.rawQuery("SELECT (SELECT count(*) FROM messages),(SELECT count(*) FROM usage_events)",new Object[0])){assertTrue(row.moveToFirst());return new long[]{row.getLong(0),row.getLong(1)};}
                    });
                    assertArrayEquals(before,after);return Boolean.TRUE;
                }finally{java.util.Arrays.fill(secret,'\0');}
            }).get(120,TimeUnit.SECONDS));
        }finally{worker.shutdownNow();}
        var report=new android.os.Bundle();report.putString("productOrganizerOriginalsAndUsagePreserved","true");instr.sendStatus(0,report);
    }

    @Test public void productHistoryCorrectionAndCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var c=instr.getTargetContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));assertTrue(KanataP7NativeChatPlugin.productBuild(c));
        assertEquals(34,android.os.Build.VERSION.SDK_INT);assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        boolean cold="true".equals(args.getString("p7ProductCold"));if(cold)assertNotEquals(Integer.parseInt(args.getString("p7ProductPriorPid")),Process.myPid());
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            var proof=worker.submit(()->{
                KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                char[] secret="字🙂-product-rotated-only".toCharArray();
                try(var session=KanataDurableTxControl.openAppOwnedProductSession(c,secret,se,we,()->true)){
                    assertNotNull(session);
                    String[] ids=cold?new String[]{args.getString("p7ProductEventWorld"),args.getString("p7ProductEventId")}:
                        (String[])session.backup((db,g)->{
                            g.check();try(var row=db.rawQuery("SELECT world_id,id FROM world_events WHERE status='committed' ORDER BY id LIMIT 1",new Object[0])){
                                assertTrue(row.moveToFirst());return new String[]{row.getString(0),row.getString(1)};
                            }
                        });
                    long originalRevision=cold?Long.parseLong(args.getString("p7ProductEventRevision")):
                        (Long)session.backup((db,g)->{g.check();try(var row=db.rawQuery("SELECT revision FROM world_events WHERE world_id=? AND id=?",ids)){assertTrue(row.moveToFirst());return row.getLong(0);}});
                    if(!cold){
                        var preview=new KanataP7NativeEventManagement.Write(new KanataP7NativeEventManagement.Action(ids[0],ids[1],true,null,null,null),()->true);
                        session.executeScopedWriteRehearsal(c.getApplicationContext(),preview);
                        var state=KanataP7NativeEventReview.first(preview.result().page(),java.util.UUID.randomUUID().toString(),SystemClock.elapsedRealtime()+120000);
                        while(!state.complete()){
                            var more=new KanataP7NativeEventManagement.Write(new KanataP7NativeEventManagement.Action(ids[0],ids[1],true,state,null,null),()->true);
                            session.executeScopedWriteRehearsal(c.getApplicationContext(),more);state=KanataP7NativeEventReview.next(state,more.result().page());
                        }
                        assertEquals(originalRevision,state.plan().rootRevision());
                        String decision=state.plan().uncertainCount()>0?"mark-needs-review":null;
                        var confirm=new KanataP7NativeEventManagement.Write(new KanataP7NativeEventManagement.Action(ids[0],ids[1],false,state,decision,"P7 产品历史更正合成"),()->true);
                        session.executeScopedWriteRehearsal(c.getApplicationContext(),confirm);
                        assertNotNull(confirm.result().commit().replacementId());
                    }
                    boolean verified=(Boolean)session.backup((db,g)->{g.check();try(var row=db.rawQuery("SELECT status,revision FROM world_events WHERE world_id=? AND id=?",ids)){
                        assertTrue(row.moveToFirst());assertEquals("revoked",row.getString(0));assertEquals(originalRevision+1,row.getLong(1));return Boolean.TRUE;
                    }});
                    assertTrue(verified);return new String[]{ids[0],ids[1],String.valueOf(originalRevision)};
                }finally{java.util.Arrays.fill(secret,'\0');}
            }).get(120,TimeUnit.SECONDS);
            var report=new android.os.Bundle();report.putString("productHistoryPid",String.valueOf(Process.myPid()));
            report.putString("productHistoryCold",String.valueOf(cold));report.putString("productHistoryVerified","true");
            report.putString("productEventWorld",proof[0]);report.putString("productEventId",proof[1]);report.putString("productEventRevision",proof[2]);instr.sendStatus(0,report);
        }finally{worker.shutdownNow();}
    }

    @Test public void productDisabledAutonomyAndContactNoDispatch()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var c=instr.getTargetContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));assertTrue(KanataP7NativeChatPlugin.productBuild(c));
        assertEquals(34,android.os.Build.VERSION.SDK_INT);assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            assertEquals(Boolean.TRUE,worker.submit(()->{
                KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                char[] secret="字🙂-product-rotated-only".toCharArray();
                try(var session=KanataDurableTxControl.openAppOwnedProductSession(c,secret,se,we,()->true)){
                    assertNotNull(session);
                    String world=(String)session.backup((db,g)->{g.check();try(var row=db.rawQuery(
                        "SELECT id FROM worlds WHERE autonomy_enabled=0 AND proactive_enabled=0 AND notifications_enabled=0 AND coalesce(archived,0)=0 ORDER BY id LIMIT 1",new Object[0])){assertTrue(row.moveToFirst());return row.getString(0);}});
                    long[] before=(long[])session.backup((db,g)->{g.check();try(var row=db.rawQuery(
                        "SELECT (SELECT count(*) FROM messages),(SELECT count(*) FROM usage_events),(SELECT count(*) FROM world_events)",new Object[0])){assertTrue(row.moveToFirst());return new long[]{row.getLong(0),row.getLong(1),row.getLong(2)};}});
                    var social=KanataP7NativeSocialDriver.product(c,c.getApplicationContext(),session,"product-social-noop",1,()->true,SystemClock.elapsedRealtime()+60_000).run(world);
                    assertEquals("not-needed",social.status());assertEquals(0,social.windows());assertEquals(0,social.socialScenes());
                    var contact=KanataP7NativeActualOrganizerDriver.product(c,c.getApplicationContext(),session,KanataP7NativeActualOrganizerDriver.Kind.CONTACT,
                            "product-contact-noop",1,()->true,SystemClock.elapsedRealtime()+60_000).run(world,null,null);
                    assertEquals("not-needed",contact.status());assertEquals(0,contact.resultCount());
                    long[] after=(long[])session.backup((db,g)->{g.check();try(var row=db.rawQuery(
                        "SELECT (SELECT count(*) FROM messages),(SELECT count(*) FROM usage_events),(SELECT count(*) FROM world_events)",new Object[0])){assertTrue(row.moveToFirst());return new long[]{row.getLong(0),row.getLong(1),row.getLong(2)};}});
                    assertArrayEquals(before,after);return Boolean.TRUE;
                }finally{java.util.Arrays.fill(secret,'\0');}
            }).get(120,TimeUnit.SECONDS));
        }finally{worker.shutdownNow();}
        var report=new android.os.Bundle();report.putString("productAutonomyContactDisabledNoDispatch","true");instr.sendStatus(0,report);
    }

    @Test public void productVaultActualSlotsAndColdReadback()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();var c=instr.getTargetContext().getApplicationContext();
        assertTrue("true".equals(args.getString("p7DisposableProductEmulator")));assertTrue(KanataP7NativeChatPlugin.productBuild(c));
        assertEquals(34,android.os.Build.VERSION.SDK_INT);assertTrue(android.os.Build.PRODUCT.startsWith("sdk_gphone"));
        boolean cold="true".equals(args.getString("p7ProductCold"));
        if(cold)assertNotEquals(Integer.parseInt(args.getString("p7ProductPriorPid")),Process.myPid());
        var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        String id="p7-product-vault-actual-record";
        try{
            assertEquals(Boolean.TRUE,worker.submit(()->{
                KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
                KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
                KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
                char[] secret="字🙂-product-rotated-only".toCharArray(),wrong="product-wrong-only".toCharArray();
                try{
                    var binding=KanataDurableTxControl.productVaultEditBinding(c,se,we,()->true);
                    assertNull(KanataDurableTxControl.openAppOwnedProductSession(c,wrong,se,we,()->true));
                    assertEquals(binding,KanataDurableTxControl.productVaultEditBinding(c,se,we,()->true));
                    if(!cold){
                        try(var session=KanataDurableTxControl.openAppOwnedProductSession(c,secret,se,we,()->true)){
                            assertNotNull(session);
                            var record=new org.json.JSONObject().put("id",id).put("appName","Product synthetic only")
                                .put("account","synthetic-account").put("password","synthetic-vault-fixture")
                                .put("category","未分类").put("favorite",true).put("extraFields",new org.json.JSONArray());
                            session.editProductVault(secret,binding.head(),binding.revision(),java.util.List.of(
                                new KanataP7NativeVaultSnapshot.Edit(KanataP7NativeVaultSnapshot.EditKind.ADD_RECORD,id,record)));
                        }
                    }
                    var observed=KanataDurableTxControl.productVaultEditBinding(c,se,we,()->true);
                    if(!cold)assertNotEquals(binding.revision(),observed.revision());
                    try(var session=KanataDurableTxControl.openAppOwnedProductSession(c,secret,se,we,()->true)){
                        assertNotNull(session);
                        session.readProductVault(secret,observed.head(),observed.revision(),plain->{
                            var records=new org.json.JSONObject(new String(plain,java.nio.charset.StandardCharsets.UTF_8)).getJSONArray("records");
                            int found=0,original=0;
                            for(int j=0;j<records.length();j++){var r=records.getJSONObject(j);
                                if("rotation-fixture-only".equals(r.getString("id"))){assertEquals("not-a-real-secret",r.getString("password"));original++;}
                                if(id.equals(r.getString("id"))){
                                assertEquals("synthetic-vault-fixture",r.getString("password"));
                                assertTrue(r.getBoolean("favorite"));found++;
                            }}
                            assertEquals(1,found);assertEquals(1,original);
                        });
                        assertEquals(Boolean.TRUE,session.backup((db,g)->{g.check();return Boolean.TRUE;}));
                    }
                    return Boolean.TRUE;
                }finally{java.util.Arrays.fill(secret,'\0');java.util.Arrays.fill(wrong,'\0');}
            }).get(180,TimeUnit.SECONDS));
        }finally{worker.shutdownNow();}
        var report=new android.os.Bundle();report.putString("productVaultPid",String.valueOf(Process.myPid()));
        report.putString("productVaultCold",String.valueOf(cold));report.putString("productVaultExactReadback","true");instr.sendStatus(0,report);
    }

}
