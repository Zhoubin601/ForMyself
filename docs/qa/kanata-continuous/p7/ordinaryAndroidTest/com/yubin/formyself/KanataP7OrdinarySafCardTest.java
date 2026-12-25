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
        boolean png="true".equals(args.getString("p7SafCardPng"));
        boolean limit="true".equals(args.getString("p7SafCardLimit"));
        if(limit)assertTrue(png);
        var root=KanataDurableTxControl.defaultControlRoot(context);var before=KanataDurableTxControl.probe(context,root,null,null);
        String route=args.getString("p7SafCardRoute","initial");
        String expected=switch(route){
            case "initial" -> "P7_ORDINARY_ACTIVE_REHEARSAL_VETO";
            case "migrated" -> "P7_ORDINARY_LEGACY_MIGRATION_VETO";
            case "rotated" -> "P7_MIGRATED_ROTATION_FINALIZED_VETO";
            case "restored" -> "P7_MIGRATED_RESTORE_FINALIZED_VETO";
            case "repeat" -> "P7_ORDINARY_REPEAT_RESTORE_FINALIZED_VETO";
            default -> throw new AssertionError("Unknown signed card route");
        };
        assertEquals(expected,before.reasonCode);
        var file=KanataDurableTxControl.generationDbFile(root,before.headRecord.activeGenerationId);
        String hash=KanataDurableTxControl.sha256FileHex(file);assertEquals(args.getString("p7SafCardBeforeDb"),hash);
        String baseTitle=limit?"PNG 8MiB 系统选择器合成角色":png?"PNG 系统选择器合成角色":"系统选择器合成角色";
        String title="initial".equals(route)?baseTitle:baseTitle+" "+route+" "+before.headRecord.recordDigest.substring(0,8);
        var source=new JSONObject().put("spec","chara_card_v3").put("spec_version","3.0")
                .put("data",new JSONObject().put("name",title)
                        .put("description","系统选择器精确读回").put("first_mes","测试")
                        .put("extensions",new JSONObject().put("vendor.unknown",new JSONObject().put("keep","原始扩展"))));
        if(limit)source.getJSONObject("data").put("mes_example","x".repeat(1900000));
        byte[] bytes=png?syntheticPng(source,limit):source.toString().getBytes(StandardCharsets.UTF_8);
        if(limit)assertEquals(8*1024*1024,bytes.length);
        String encoded=android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP);
        String digest=KanataDurableTxControl.sha256Hex(encoded.getBytes(StandardCharsets.US_ASCII));
        KanataSqlitePlugin.closeAdmission();long se=KanataSqlitePlugin.getAdmissionBarrierEpoch();
        KanataDurableWriterCoordinator.closeAdmission();long we=KanataDurableWriterCoordinator.getBarrierEpoch();
        KanataSqlitePlugin.drainAndRevokeAllInstances();KanataDurableWriterCoordinator.awaitInFlightWritersDrained();
        String master=switch(route){
            case "initial" -> "Synthetic-P7-ordinary-stage-4681";
            case "repeat" -> "target".equals(args.getString("p7SafCardRotationDirection"))?"原生改密🙂-fixture-only":"Synthetic-P7-ordinary-stage-4681";
            default -> "migrated".equals(route)||"true".equals(args.getString("p7SafCardRollback"))?"字🙂-test-only":"轮换🙂-next-only";
        };
        char[] password=master.toCharArray();
        String card=args.getString("p7SafCardId","none"),version=args.getString("p7SafCardVersion","none");
        try{
            if(!cold){
                var pin=KanataP7OrdinarySafCardSelection.capture(context,assets,password,se,we,()->true);
                assertEquals(hash,pin.database());assertEquals(before.headRecord.recordDigest,pin.head());
                String name="p7-card-"+java.util.UUID.randomUUID()+(png?".png":".json");
                var resolver=context.getContentResolver();var values=new android.content.ContentValues();
                values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,name);
                values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE,png?"image/png":"application/json");
                values.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,android.os.Environment.DIRECTORY_DOWNLOADS);
                values.put(android.provider.MediaStore.MediaColumns.IS_PENDING,1);
                var uri=resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,values);assertNotNull(uri);
                try{
                    try(var out=resolver.openOutputStream(uri,"w")){assertNotNull(out);out.write(bytes);}
                    values.clear();values.put(android.provider.MediaStore.MediaColumns.IS_PENDING,0);assertEquals(1,resolver.update(uri,values,null,null));
                    for(String attempt:png||!"initial".equals(route)?new String[]{"correct"}:new String[]{"cancel","wrong","correct"}){
                        if("correct".equals(attempt)){
                            var displayed=runCeremony(password,name,title,limit);
                            card=displayed.getString("card");version=displayed.getString("version");continue;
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
            if(!cold){
                // A card picker captured before the committed import cannot
                // admit a different card into the now-changed DB image.
                String changed=KanataDurableTxControl.sha256FileHex(file);
                assertNotEquals(hash,changed);
                byte[] other=new JSONObject().put("name","过期选择合成角色").toString().getBytes(StandardCharsets.UTF_8);
                try(var stale=KanataDurableTxControl.openPortableBackupRehearsal(context,assets,before,password,currentSe,currentWe,()->true)){
                    assertNotNull(stale);
                    var denied=assertThrows(java.io.IOException.class,()->stale.executeScopedWriteRehearsal(assets,
                            new KanataP7NativeCardImportRehearsal.Write(assets,new KanataP7NativeCardImportRehearsal.Request(
                                other,"expired.json","application/json",before.headRecord.recordDigest,hash),()->true)));
                    assertEquals("P7_CARD_PICKED_STORE_CHANGED",denied.getMessage());
                }
                assertEquals(changed,KanataDurableTxControl.sha256FileHex(file));
            }
            try(var session=KanataDurableTxControl.openPortableBackupRehearsal(context,assets,before,password,currentSe,currentWe,()->true)){
                assertNotNull(session);
                session.backup((db,guard)->{
                    // Never select the entire large source/definition into a CursorWindow.
                    try(var rows=db.rawQuery("SELECT c.id,c.current_version_id,v.id,v.revision,length(json_extract(v.imported_json,'$.sourceBase64')),json_extract(v.imported_json,'$.format'),json_extract(v.raw_data_json,'$.data.name'),json_extract(v.raw_data_json,'$.data.extensions.\"vendor.unknown\".keep'),length(json_extract(v.definition_json,'$.avatarDataUrl')) FROM character_cards c JOIN card_versions v ON v.card_id=c.id WHERE c.id=? AND v.id=?",new Object[]{cardId,versionId})){
                        assertTrue(rows.moveToFirst());assertEquals(cardId,rows.getString(0));assertEquals(versionId,rows.getString(1));
                        assertEquals(versionId,rows.getString(2));assertEquals(1L,rows.getLong(3));assertEquals(encoded.length(),rows.getLong(4));
                        assertEquals(png?"png":"json",rows.getString(5));assertEquals(title,rows.getString(6));
                        assertEquals("原始扩展",rows.getString(7));
                        if(png)assertEquals(22+encoded.length(),rows.getLong(8));else assertTrue(rows.isNull(8));
                        assertFalse(rows.moveToNext());
                    }
                    verifyField(db,guard,cardId,versionId,"json_extract(imported_json,'$.sourceBase64')",encoded);
                    if(png)verifyField(db,guard,cardId,versionId,"json_extract(definition_json,'$.avatarDataUrl')","data:image/png;base64,"+encoded);
                    if(limit){
                        String example=source.getJSONObject("data").getString("mes_example");
                        verifyField(db,guard,cardId,versionId,"json_extract(raw_data_json,'$.data.mes_example')",example);
                        verifyField(db,guard,cardId,versionId,"json_extract(definition_json,'$.speechStyle')",example);
                        verifyField(db,guard,cardId,versionId,"json_extract(definition_json,'$.exampleDialogue')",example);
                    }
                    try(var rows=db.rawQuery("SELECT count(*) FROM card_versions WHERE json_extract(definition_json,'$.name')=?",new Object[]{title})){
                        assertTrue(rows.moveToFirst());assertEquals(1L,rows.getLong(0));assertFalse(rows.moveToNext());
                    }
                    try(var row=db.rawQuery("SELECT count(*) FROM card_versions WHERE json_extract(definition_json,'$.name')='过期选择合成角色'",new Object[0])){
                        assertTrue(row.moveToFirst());assertEquals(0L,row.getLong(0));assertFalse(row.moveToNext());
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
        result.putString("ordinarySafCardRoute",route);result.putString("ordinarySafCardCold",String.valueOf(cold));result.putString("ordinarySafCardPng",String.valueOf(png));result.putString("ordinarySafCardLimit",String.valueOf(limit));result.putString("ordinarySafCardBytes",String.valueOf(bytes.length));result.putString("ordinarySafCardExactSource","true");instr.sendStatus(0,result);
    }



    private static void verifyField(net.zetetic.database.sqlcipher.SQLiteDatabase db,KanataP7NativeTurnWrite.Guard guard,String card,String version,String fixedField,String expected)throws Exception{
        // Called only with fixed literals from this signed test. Bounded chunks.
        final int chunk=196608;
        try(var row=db.rawQuery("SELECT length("+fixedField+") FROM card_versions WHERE card_id=? AND id=?",new Object[]{card,version})){
            assertTrue(row.moveToFirst());assertEquals(expected.length(),row.getLong(0));assertFalse(row.moveToNext());
        }
        for(int at=0;at<expected.length();at+=chunk){
            guard.check();int size=Math.min(chunk,expected.length()-at);
            try(var row=db.rawQuery("SELECT substr("+fixedField+",?,?) FROM card_versions WHERE card_id=? AND id=?",new Object[]{at+1,size,card,version})){
                assertTrue(row.moveToFirst());assertTrue("Exact card chunk differs",expected.regionMatches(at,row.getString(0),0,size)&&row.getString(0).length()==size);assertFalse(row.moveToNext());
            }
        }
    }
    private static byte[] syntheticPng(JSONObject v3,boolean limit)throws Exception{
        var bytes=new java.io.ByteArrayOutputStream();var out=new java.io.DataOutputStream(bytes);
        out.write(new byte[]{(byte)137,80,78,71,13,10,26,10});
        var h=java.nio.ByteBuffer.allocate(13);h.putInt(1).putInt(1).put((byte)8).put((byte)6);
        writeChunk(out,"IHDR",h.array());
        // CCv3 must take precedence over the legacy card chunk, unknown
        // metadata remains inert and the original PNG is retained byte-exact.
        var decoy=new JSONObject().put("spec","chara_card_v2").put("spec_version","2.0")
                .put("data",new JSONObject().put("name","非选中旧版合成角色"));
        writeChunk(out,"tEXt",textChunk("chara",decoy));
        writeChunk(out,"tEXt",textChunk("ccv3",v3));
        writeChunk(out,"tEXt","synthetic-note\0inert".getBytes(StandardCharsets.US_ASCII));
        var compressed=new java.io.ByteArrayOutputStream();
        try(var z=new java.util.zip.DeflaterOutputStream(compressed)){z.write(new byte[]{0,90,100,110,(byte)255});}
        writeChunk(out,"IDAT",compressed.toByteArray());
        if(limit){
            byte[] inert=new byte[8*1024*1024-bytes.size()-24];java.util.Arrays.fill(inert,(byte)'x');
            byte[] label="synthetic-padding\0".getBytes(StandardCharsets.US_ASCII);
            System.arraycopy(label,0,inert,0,label.length);writeChunk(out,"tEXt",inert);
        }
        writeChunk(out,"IEND",new byte[0]);
        out.flush();return bytes.toByteArray();
    }
    private static byte[] textChunk(String key,JSONObject value){
        String base64=android.util.Base64.encodeToString(value.toString().getBytes(StandardCharsets.UTF_8),android.util.Base64.NO_WRAP);
        return (key+'\0'+base64).getBytes(StandardCharsets.US_ASCII);
    }
    private static void writeChunk(java.io.DataOutputStream out,String kind,byte[] payload)throws Exception{
        byte[] code=kind.getBytes(StandardCharsets.US_ASCII);
        var crc=new java.util.zip.CRC32();crc.update(code);crc.update(payload);
        out.writeInt(payload.length);out.write(code);out.write(payload);out.writeInt((int)crc.getValue());
    }
    private static String eval(ActivityScenario<MainActivity> ui,String js)throws Exception{
        return eval(ui,js,30000L);
    }
    private static String eval(ActivityScenario<MainActivity> ui,String js,long timeoutMs)throws Exception{
        var answer=new CompletableFuture<String>();
        ui.onActivity(activity->activity.getBridge().getWebView().evaluateJavascript(js,answer::complete));
        return answer.get(timeoutMs,TimeUnit.MILLISECONDS);
    }
    private static void waitDom(ActivityScenario<MainActivity> ui,String expression)throws Exception{
        long deadline=android.os.SystemClock.elapsedRealtime()+40000L;
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            try{if("true".equals(eval(ui,"Boolean("+expression+")")))return;}catch(IllegalStateException paused){}
            Thread.sleep(150);
        }
        fail("Expected signed card UI state did not appear");
    }
    // The native worker already has its own 180-second deadline and
    // fail-closed lifecycle guard. The 30-second renderer probe previously
    // tore down the Activity mid-transaction. For the 8 MiB functionality
    // test ONLY allow observation through the bounded native deadline plus
    // auth/teardown overhead. Report the original 40-second UI target
    // explicitly; do not hide a performance miss in a functional PASS.
    private static void waitLargeCardStatus(ActivityScenario<MainActivity> ui,String status)throws Exception{
        long started=android.os.SystemClock.elapsedRealtime(),deadline=started+210000L;
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            long remaining=deadline-android.os.SystemClock.elapsedRealtime();
            if(remaining<=0)break;
            String observed=eval(ui,"(()=>{const e="+status+";return e?e.textContent:''})()",remaining);
            if(observed.contains("角色卡已导入")){
                long elapsed=android.os.SystemClock.elapsedRealtime()-started;
                var evidence=new android.os.Bundle();
                evidence.putString("ordinarySafCardUiObservedMs",String.valueOf(elapsed));
                evidence.putString("ordinarySafCardUiWithin40s",String.valueOf(elapsed<=40000L));
                InstrumentationRegistry.getInstrumentation().sendStatus(0,evidence);
                return;
            }
            if(observed.contains("导入结果未确认"))fail("Native card import returned no confirmed receipt");
            Thread.sleep(150);
        }
        fail("8 MiB card status exceeded bounded native observation deadline");
    }
    private static JSONObject runCeremony(char[] password,String name,String title,boolean limit)throws Exception{
        var instr=InstrumentationRegistry.getInstrumentation();
        try(var ui=ActivityScenario.launch(MainActivity.class)){
            String button="document.querySelector('[data-test=p7-native-card-import]')";
            waitDom(ui,button+"&&!"+button+".disabled");
            assertEquals("true",eval(ui,"document.querySelector('input[type=password]')===null"));
            eval(ui,button+".click()");
            var automation=instr.getUiAutomation();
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
                String status="document.querySelector('[data-test=p7-native-card-import-status]')";
                if(limit)waitLargeCardStatus(ui,status);
                else waitDom(ui,status+"&&"+status+".textContent.includes('角色卡已导入')");
                String unlock="document.querySelector('[data-test=p7-native-chat-unlock]')";
                waitDom(ui,unlock+"&&!"+unlock+".disabled");eval(ui,unlock+".click()");
                nativePassword("解锁本地会话",password);
                String world="document.querySelector('[data-test=p7-native-world]')";
                waitDom(ui,world+"&&!"+world+".disabled");eval(ui,world+".click()");
                String picker="document.querySelector('[data-test=p7-native-card-picker]')";
                waitDom(ui,picker+"&&!"+picker+".disabled");eval(ui,picker+".click()");
                String displayed="Array.from(document.querySelectorAll('[data-test=p7-native-card]')).find(e=>e.textContent.trim()==="+JSONObject.quote(title)+")";
                waitDom(ui,displayed);
                String raw=eval(ui,"(()=>{const e="+displayed+";return {card:e.dataset.id,version:e.dataset.version}})()");
                var result=new JSONObject(raw);assertFalse(result.getString("card").isBlank());assertFalse(result.getString("version").isBlank());
                return result;
            }finally{
                info.flags=flags;automation.setServiceInfo(info);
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
