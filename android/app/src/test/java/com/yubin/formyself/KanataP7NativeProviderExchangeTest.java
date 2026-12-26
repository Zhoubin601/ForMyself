package com.yubin.formyself;
import static org.junit.Assert.*;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

public final class KanataP7NativeProviderExchangeTest {
    static final String ID="attempt-00000000-0000-4000-8000-000000000001";
    static final byte[] SYNTHETIC="fixture-credential".getBytes(StandardCharsets.US_ASCII);
    static final List<Map<String,String>> MESSAGES=List.of(Map.of("role","user","content","fixture"));
    static class Fixture implements KanataP7NativeProviderExchange.Current,KanataP7NativeProviderExchange.KeyAccess{
        final KanataP7NativeProviderRequestPlan.Binding binding;
        final KanataP7NativeProviderRequestPlan.Pending pending=new KanataP7NativeProviderRequestPlan.Pending(ID,"fixture",false,"stream",7);
        final KanataP7NativeProviderRequestPlan.Permit permit;
        final AtomicBoolean live=new AtomicBoolean(true);
        byte[] borrowed;
        Fixture(String endpoint){
            binding=new KanataP7NativeProviderRequestPlan.Binding("fixture-session","fixture-scope",1,1,"fixture-ref",endpoint,"fixture");
            permit=new KanataP7NativeProviderRequestPlan.Gate(binding).prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,binding,pending,null,ID,MESSAGES,()->true);
        }
        @Override public KanataP7NativeProviderRequestPlan.Binding binding(){return binding;}
        @Override public KanataP7NativeProviderRequestPlan.Pending pending(){return pending;}
        @Override public boolean live(){return live.get();}
        @Override public <T>T use(KanataP7NativeProviderRequestPlan.Binding current,KanataP7NativeProviderCredentialFrame.NativeKeyUse<T> work)throws Exception{
            assertEquals(binding,current);borrowed=SYNTHETIC.clone();
            try{return work.use(borrowed);}finally{java.util.Arrays.fill(borrowed,(byte)0);}
        }
    }
    static class Sink implements KanataP7NativeProviderExchange.Sink{
        int status,total;String type;
        @Override public void headers(int status,String type){this.status=status;this.type=type;}
        @Override public void chunk(byte[] bytes){total+=bytes.length;}
    }
    static final class Body implements KanataP7NativeProviderExchange.Response{
        final int status;final byte[] data;boolean closed,read;Body(int status,byte[] data){this.status=status;this.data=data;}
        public int status(){return status;}public String contentType(){return "text/event-stream; charset=utf-8";}
        public InputStream body(){read=true;return new ByteArrayInputStream(data);}
        public void close(){closed=true;}
    }
    static Fixture fixture(){return new Fixture("https://provider.invalid/v1/chat/completions");}

    @Test public void boundedSingleExchangeWipesKeyBeforeResponseAndRejectsReplay()throws Exception{
        var f=fixture();var cancel=new KanataP7NativeProviderExchange.Cancellation();var count=new AtomicInteger();
        var body=new Body(200,"fixture".getBytes(StandardCharsets.UTF_8));
        var sink=new Sink(){@Override public void headers(int code,String type){for(byte b:f.borrowed)assertEquals((byte)0,b);super.headers(code,type);}};
        KanataP7NativeProviderExchange.Transport transport=(plan,key,payload,timeout,c)->{
            assertEquals(ID,plan.attemptId());assertTrue(java.util.Arrays.equals(SYNTHETIC,key));
            assertTrue(new String(payload,StandardCharsets.UTF_8).contains("fixture"));count.incrementAndGet();
            c.attach(()->{});return body;
        };
        KanataP7NativeProviderExchange.execute(f.permit,f.binding,f.pending,f,f,transport,cancel,sink,1000);
        assertEquals(200,sink.status);assertEquals("text/event-stream",sink.type);assertEquals(7,sink.total);
        assertEquals(1,count.get());assertTrue(body.closed);assertFalse(cancel.cancelled());
        assertThrows(IllegalStateException.class,()->KanataP7NativeProviderExchange.execute(f.permit,f.binding,f.pending,f,f,transport,new KanataP7NativeProviderExchange.Cancellation(),new Sink(),1000));
        assertEquals(1,count.get());
    }

    @Test public void errorBodyNeverReadAndOversizeOrRevocationCloses()throws Exception{
        for(int status:new int[]{302,403,503,200}){
            var f=fixture();var c=new KanataP7NativeProviderExchange.Cancellation();var sink=new Sink();var opened=new Body(status,new byte[2*1024*1024+1]);
            KanataP7NativeProviderExchange.Transport transport=(p,k,payload,timeout,cancel)->{cancel.attach(()->{});return opened;};
            if(status==200){
                var error=assertThrows(IllegalStateException.class,()->KanataP7NativeProviderExchange.execute(f.permit,f.binding,f.pending,f,f,transport,c,sink,1000));
                assertEquals("OUTPUT_TOO_LARGE",error.getMessage());assertEquals(2*1024*1024,sink.total);assertTrue(c.cancelled());
            }else{
                KanataP7NativeProviderExchange.execute(f.permit,f.binding,f.pending,f,f,transport,c,sink,1000);
                assertFalse(opened.read);assertEquals(0,sink.total);assertEquals(status,sink.status);
            }
            assertTrue(opened.closed);
        }
        var f=fixture();var c=new KanataP7NativeProviderExchange.Cancellation();var opened=new Body(200,new byte[10]);
        var sink=new Sink(){@Override public void headers(int status,String type){f.live.set(false);super.headers(status,type);}};
        assertEquals("ABORTED",assertThrows(IllegalStateException.class,()->KanataP7NativeProviderExchange.execute(f.permit,f.binding,f.pending,f,f,
                (p,k,b,t,token)->{token.attach(()->{});return opened;},c,sink,1000)).getMessage());
        assertEquals(0,sink.total);assertTrue(opened.closed);assertTrue(c.cancelled());
    }

    @Test public void cancellationBeforeDispatchNoKeyOrPhysicalRequestAndSticky()throws Exception{
        var f=fixture();var c=new KanataP7NativeProviderExchange.Cancellation();c.cancel();
        assertEquals("ABORTED",assertThrows(IllegalStateException.class,()->KanataP7NativeProviderExchange.execute(f.permit,f.binding,f.pending,f,f,
                (p,k,b,t,token)->{fail("transport started");return null;},c,new Sink(),1000)).getMessage());
        assertTrue(f.borrowed==null);assertTrue(c.cancelled());
    }
}
