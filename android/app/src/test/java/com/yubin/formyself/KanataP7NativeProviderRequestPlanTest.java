package com.yubin.formyself;

import static org.junit.Assert.*;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import org.junit.Test;

public final class KanataP7NativeProviderRequestPlanTest {
    private static final String A="attempt-00000000-0000-4000-8000-000000000001";
    private static final String B="attempt-00000000-0000-4000-8000-000000000002";
    private static final String TEXT="合成 \"quoted\" \\ line\n🙂";
    private static final List<Map<String,String>> MESSAGES=List.of(Map.of("role","system","content","fixture"),Map.of("role","user","content",TEXT));
    private static final long BYTES=("fixture\n"+TEXT).getBytes(StandardCharsets.UTF_8).length;
    private static KanataP7NativeProviderRequestPlan.Binding binding(String endpoint,String scope,long revision) {
        return new KanataP7NativeProviderRequestPlan.Binding("session",scope,1,revision,"credential-ref",endpoint,"fixture-model");
    }
    private static KanataP7NativeProviderRequestPlan.Binding binding() {
        return binding("https://p7-provider.invalid/v1/chat/completions","scope",1);
    }
    private static KanataP7NativeProviderRequestPlan.Pending pending(String id,String transport,long bytes) {
        return new KanataP7NativeProviderRequestPlan.Pending(id,"fixture-model",false,transport,bytes);
    }

    @Test public void nativePromptAndPendingConstructOneExactRequest() {
        var b=binding(); var a=pending(A,"stream",BYTES);
        var permit=new KanataP7NativeProviderRequestPlan.Gate(b).prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,a,null,A,MESSAGES,()->true);
        var result=permit.consume(b,a,()->true);
        assertEquals(A,result.attemptId());
        assertEquals("{\"model\":\"fixture-model\",\"messages\":[{\"role\":\"system\",\"content\":\"fixture\"},{\"role\":\"user\",\"content\":\"合成 \\\"quoted\\\" \\\\ line\\n🙂\"}],\"max_tokens\":1024,\"temperature\":0.8,\"stream\":true,\"stream_options\":{\"include_usage\":true}}",result.payload());
        assertFalse(result.toString().contains("合成"));
        assertThrows(IllegalStateException.class,()->permit.consume(b,a,()->true));
    }

    @Test public void refusedConsumeIsStickyAndScopesAreDistinct() {
        var b=binding(); var a=pending(A,"stream",BYTES);
        var permit=new KanataP7NativeProviderRequestPlan.Gate(b).prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,a,null,A,MESSAGES,()->true);
        assertThrows(IllegalStateException.class,()->permit.consume(binding(b.endpoint(),"other",2),a,()->true));
        assertThrows(IllegalStateException.class,()->permit.consume(b,a,()->true));
        var revoked=new KanataP7NativeProviderRequestPlan.Gate(b);
        var revokedPermit=revoked.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,a,null,A,MESSAGES,()->true);
        revoked.retire();
        assertThrows(IllegalStateException.class,()->revokedPermit.consume(b,a,()->true));
        assertThrows(IllegalStateException.class,()->revoked.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,a,null,A,MESSAGES,()->true));
        var guardFailure=new KanataP7NativeProviderRequestPlan.Gate(b);
        var guardPermit=guardFailure.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,a,null,A,MESSAGES,()->true);
        assertEquals("P7_PROVIDER_NATIVE_REQUEST_REFUSED",assertThrows(IllegalStateException.class,
                ()->guardPermit.consume(b,a,()->{throw new IllegalStateException("fixture private authority detail");})).getMessage());
        assertThrows(IllegalStateException.class,()->guardPermit.consume(b,a,()->true));
        assertNotEquals(KanataP7NativeProviderRequestPlan.scopeId("private","a","bc"),KanataP7NativeProviderRequestPlan.scopeId("private","ab","c"));
        assertNotEquals(KanataP7NativeProviderRequestPlan.scopeId("private","a","b"),KanataP7NativeProviderRequestPlan.scopeId("group","a","b"));
    }

    @Test public void durableAttemptAndPolicyAreExact() {
        var b=binding(); var a=pending(A,"stream",BYTES);
        assertThrows(IllegalStateException.class,()->new KanataP7NativeProviderRequestPlan.Gate(b).prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,a,null,B,MESSAGES,()->true));
        assertThrows(IllegalStateException.class,()->new KanataP7NativeProviderRequestPlan.Gate(b).prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,pending(A,"stream",BYTES+1),null,A,MESSAGES,()->true));
        assertThrows(IllegalStateException.class,()->new KanataP7NativeProviderRequestPlan.Gate(b).prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,a,null,A,MESSAGES,()->false));
        var gate=new KanataP7NativeProviderRequestPlan.Gate(b);
        var first=gate.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,a,null,A,MESSAGES,()->true);
        assertThrows(IllegalStateException.class,()->gate.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,a,null,A,MESSAGES,()->true));
        first.consume(b,a,()->true);
        assertThrows(IllegalStateException.class,()->gate.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,a,null,A,MESSAGES,()->true));
        var fallback=pending(B,"json",BYTES);
        var p=gate.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,fallback,
                new KanataP7NativeProviderRequestPlan.Failed(A,"stream","HTTP_415",0),B,MESSAGES,()->true);
        assertTrue(p.consume(b,fallback,()->true).payload().endsWith("\"stream\":false}"));
        assertThrows(IllegalStateException.class,()->gate.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,fallback,
                new KanataP7NativeProviderRequestPlan.Failed(A,"stream","HTTP_415",0),B,MESSAGES,()->true));
        var invalidGate=new KanataP7NativeProviderRequestPlan.Gate(b);
        invalidGate.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,a,null,A,MESSAGES,()->true).consume(b,a,()->true);
        assertThrows(IllegalStateException.class,()->invalidGate.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,fallback,
                new KanataP7NativeProviderRequestPlan.Failed(A,"stream","HTTP_415",1),B,MESSAGES,()->true));
        var truncationGate=new KanataP7NativeProviderRequestPlan.Gate(b);
        truncationGate.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,a,null,A,MESSAGES,()->true).consume(b,a,()->true);
        var truncated=pending(B,"stream",BYTES);
        var q=truncationGate.prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,truncated,
                new KanataP7NativeProviderRequestPlan.Failed(A,"stream","OUTPUT_TRUNCATED",5),B,MESSAGES,()->true);
        assertTrue(q.consume(b,truncated,()->true).payload().contains("\"max_tokens\":2048"));
    }

    @Test public void malformedInputsAndUnsafeEndpointsRefuse() {
        for(String endpoint:List.of("http://p7-provider.invalid/v1/chat/completions","https://user@p7-provider.invalid/v1/chat/completions",
                "https://p7-provider.invalid/v1/chat/completions?q=1","https://p7-provider.invalid:99999/v1/chat/completions",
                "https://p7-provider.invalid/other"))assertThrows(IllegalStateException.class,()->binding(endpoint,"scope",1));
        var b=binding();
        var forged=new KanataP7NativeProviderRequestPlan.Pending(A,"fixture-model",true,"stream",BYTES);
        assertThrows(IllegalStateException.class,()->new KanataP7NativeProviderRequestPlan.Gate(b).prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,forged,null,A,MESSAGES,()->true));
        var bad=List.of(Map.of("role","tool","content","fixture"));
        assertThrows(IllegalStateException.class,()->new KanataP7NativeProviderRequestPlan.Gate(b).prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,b,pending(A,"stream",7),null,A,bad,()->true));
    }
}
