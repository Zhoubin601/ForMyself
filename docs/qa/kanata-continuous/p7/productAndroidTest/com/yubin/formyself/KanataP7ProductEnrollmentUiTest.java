package com.yubin.formyself;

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
}
