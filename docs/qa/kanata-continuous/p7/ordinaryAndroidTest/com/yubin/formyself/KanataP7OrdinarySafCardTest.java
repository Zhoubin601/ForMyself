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

// The real DocumentsUI fixture driver belongs to the signed ordinary-only
// Gradle source set. Keep this test in that same source set, never in general
// Android tests or other synthetic APK builds.
@RunWith(AndroidJUnit4.class)
public final class KanataP7OrdinarySafCardTest {
    @Test public void ordinaryNativeSafCardCold()throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();var args=InstrumentationRegistry.getArguments();
        var context=instr.getTargetContext();var assets=instr.getContext();
        org.junit.Assume.assumeTrue("true".equals(args.getString("p7DisposableOrdinaryEmulator")));
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context,assets);
        assertNotEquals(Integer.parseInt(args.getString("p7PriorFixturePid")),Process.myPid());
        boolean cold="true".equals(args.getString("p7SafCardCold"));
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        assertEquals("P7_ORDINARY_ACTIVE_REHEARSAL_VETO",before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7SafCardBeforeDb"),hash);
        byte[] bytes=new JSONObject().put("spec","chara_card_v3").put("spec_version","3.0")
                .put("data",new JSONObject().put("name","系统选择器合成角色")
                        .put("description","系统选择器精确读回").put("first_mes","测试")).toString().getBytes(StandardCharsets.UTF_8);
        String encoded=android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP);
        String digest=KanataDurableTxControl.sha256Hex(encoded.getBytes(StandardCharsets.US_ASCII));
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        char[] password="Synthetic-P7-ordinary-stage-4681".toCharArray();
        String card=args.getString("p7SafCardId","none"),version=args.getString("p7SafCardVersion","none");
        try{
            if(!cold){
                var pin=KanataP7OrdinarySafCardSelection.capture(context,assets,password,se,we,()->true);
                assertEquals(hash,pin.database());assertEquals(before.headRecord.recordDigest,pin.head());
                String name="p7-card-"+java.util.UUID.randomUUID()+".json";
                var resolver=context.getContentResolver();var values=new android.content.ContentValues();
                values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,name);
                values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE,"application/json");
                values.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,android.os.Environment.DIRECTORY_DOWNLOADS);
                values.put(android.provider.MediaStore.MediaColumns.IS_PENDING,1);
                var uri=resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);assertNotNull(uri);
                try{
                    try(var out=resolver.openOutputStream(uri,"w")){assertNotNull(out);out.write(bytes);}
                    values.clear();values.put(android.provider.MediaStore.MediaColumns.IS_PENDING,0);assertEquals(1,resolver.update(uri,values,null,null));
                    for(String attempt:new String[]{"cancel","wrong","correct"}){
                        if("correct".equals(attempt)){
                            var receipt=runCeremony(assets,password,name);
                            assertEquals(digest,receipt.sourceDigest());assertEquals(1L,receipt.revision());
                            assertEquals(receipt.versionId(),receipt.originalVersionId());
                            card=receipt.cardId();version=receipt.versionId();continue;
                        }
                        try(var ui=ActivityScenario.launch(MainActivity.class)){
                            var selection=new CompletableFuture<KanataP7OrdinarySafCardSelection>();
                            ui.onActivity(host->{try{selection.complete(KanataP7OrdinarySafCardSelection.launch(host,assets,pin));}
                                catch(Throwable e){selection.completeExceptionally(e);}});
                            var picker=selection.get(30,TimeUnit.SECONDS);var automation=instr.getUiAutomation();
                            var info=automation.getServiceInfo();int flags=info.flags;
                            info.flags|=android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;automation.setServiceInfo(info);
                            try{
                                long deadline=android.os.SystemClock.elapsedRealtime()+30000L;
                                boolean shown=false;
                                while(android.os.SystemClock.elapsedRealtime()<deadline){
                                    var active=automation.getRootInActiveWindow();
                                    if(active!=null&&picker.pickerPackage().equals(String.valueOf(active.getPackageName()))){shown=true;break;}
                                    Thread.sleep(100);
                                }
                                assertTrue("Actual system card picker absent",shown);
                                if("cancel".equals(attempt)){
                                    instr.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                                    assertFalse(picker.selectedNativeDocument().get(30,TimeUnit.SECONDS));
                                    assertEquals(hash,KanataDurableTxControl.sha256FileHex(file));
                                }else{
                                    KanataP7OrdinarySafFixtureDriver.activateExactDocumentOnce(automation,picker.pickerPackage(),"Downloads",name);
                                    assertTrue(picker.selectedNativeDocument().get(30,TimeUnit.SECONDS));
                                    deadline=android.os.SystemClock.elapsedRealtime()+20000L;
                                    while(android.os.SystemClock.elapsedRealtime()<deadline){
                                        try{if(ui.getState()==Lifecycle.State.RESUMED)break;}catch(IllegalStateException pending){}
                                        Thread.sleep(100);
                                    }
                                    assertEquals(Lifecycle.State.RESUMED,ui.getState());
                                    char[] wrong="Wrong-Synthetic-P7-card-password".toCharArray();
                                    try{assertThrows(java.io.IOException.class,()->picker.complete(wrong,se,we));}
                                    finally{java.util.Arrays.fill(wrong,'\0');}
                                    assertEquals(hash,KanataDurableTxControl.sha256FileHex(file));
                                    assertThrows(java.io.IOException.class,()->picker.complete(password,se,we));
                                }
                            }finally{
                                info.flags=flags;automation.setServiceInfo(info);
                                ui.onActivity(host->picker.close());
                            }
                        }
                    }
                }finally{resolver.delete(uri,null,null);}
            }
            final String cardId=card,versionId=version;
            long currentSe=KanataSqlitePlugin.getAdmissionBarrierEpoch(),currentWe=KanataDurableWriterCoordinator.getBarrierEpoch();
            try(var session=KanataDurableTxControl.openOrdinaryActiveConversationSession(context,assets,password,currentSe,currentWe,()->true)){
                assertNotNull(session);
                session.backup((db,guard)->{
                    try(var rows=db.rawQuery("SELECT c.id,c.current_version_id,v.id,v.revision,json_extract(v.imported_json,'$.sourceBase64') FROM character_cards c JOIN card_versions v ON v.card_id=c.id WHERE json_extract(v.imported_json,'$.sourceBase64')=?",new Object[]{encoded})){
                        assertTrue(rows.moveToFirst());assertEquals(cardId,rows.getString(0));assertEquals(versionId,rows.getString(1));
                        assertEquals(versionId,rows.getString(2));assertEquals(1L,rows.getLong(3));assertEquals(encoded,rows.getString(4));assertFalse(rows.moveToNext());
                    }
                    guard.check();return true;
                });
            }
        }finally{java.util.Arrays.fill(password,'\0');}
        String after=KanataDurableTxControl.sha256FileHex(file);
        if(cold)assertEquals(hash,after);else assertNotEquals(hash,after);
        assertEquals(before.headRecord.recordDigest,KanataDurableTxControl.probe(context,root,null,null).headRecord.recordDigest);
        var result=new android.os.Bundle();result.putString("ordinarySafCardPid",String.valueOf(Process.myPid()));
        result.putString("ordinarySafCardDb",after);result.putString("ordinarySafCardId",card);result.putString("ordinarySafCardVersion",version);
        result.putString("ordinarySafCardCold",String.valueOf(cold));result.putString("ordinarySafCardExactSource","true");instr.sendStatus(0,result);
    }


    private static KanataP7NativeCardImportRehearsal.Receipt runCeremony(android.content.Context assets,char[] password,String name)throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            var host=new CompletableFuture<KanataP7OrdinaryCardCeremonyHost>();
            ui.onActivity(activity->{try{host.complete(KanataP7OrdinaryCardCeremonyHost.start(activity,assets));}
                catch(Throwable e){host.completeExceptionally(e);}});
            var ceremony=host.get(30,TimeUnit.SECONDS);var automation=instr.getUiAutomation();
            var info=automation.getServiceInfo();int flags=info.flags;
            info.flags|=android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;automation.setServiceInfo(info);
            try{
                nativePassword("验证主密码以选择角色卡",password);
                long deadline=android.os.SystemClock.elapsedRealtime()+30000L;String pkg=null;
                while(android.os.SystemClock.elapsedRealtime()<deadline){
                    var active=automation.getRootInActiveWindow();String p=active==null?"":String.valueOf(active.getPackageName());
                    if("com.android.documentsui".equals(p)||"com.google.android.documentsui".equals(p)){pkg=p;break;}
                    Thread.sleep(100);
                }
                assertNotNull("Actual ceremony picker absent",pkg);
                KanataP7OrdinarySafFixtureDriver.activateExactDocumentOnce(automation,pkg,"Downloads",name);
                nativePassword("再次验证主密码以导入选中角色卡",password);
                var receipt=ceremony.result().get(180,TimeUnit.SECONDS);assertNotNull(receipt);
                ceremony.awaitDrained();return receipt;
            }finally{
                info.flags=flags;automation.setServiceInfo(info);
                ui.onActivity(activity->ceremony.close());
            }
        }
    }
    private static void nativePassword(String title,char[] password)throws Exception{
        long deadline=android.os.SystemClock.elapsedRealtime()+30000L;
        for(;;){
            try{
                androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText(title))
                        .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                        .check(androidx.test.espresso.assertion.ViewAssertions.matches(androidx.test.espresso.matcher.ViewMatchers.isDisplayed()));
                androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom(android.widget.EditText.class))
                        .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                        .perform(androidx.test.espresso.action.ViewActions.replaceText(new String(password)));
                break;
            }catch(RuntimeException|AssertionError pending){if(android.os.SystemClock.elapsedRealtime()>=deadline)throw pending;Thread.sleep(150);}
        }
        androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withId(android.R.id.button1))
                .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                .perform(androidx.test.espresso.action.ViewActions.click());
    }
}
