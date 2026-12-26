package com.yubin.formyself;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Native-only physical-request boundary, with bounded streaming and cancellation.
 * No bridge registration. The native owner supplies the already verified scope,
 * exact pending receipt, one-use gate permit and existing credential borrower. */
final class KanataP7NativeProviderExchange {
    private static final int MAX_RESPONSE=2*1024*1024,CHUNK=8192;

    interface Current {
        KanataP7NativeProviderRequestPlan.Binding binding()throws Exception;
        KanataP7NativeProviderRequestPlan.Pending pending()throws Exception;
        boolean live()throws Exception;
    }
    interface KeyAccess {
        <T>T use(KanataP7NativeProviderRequestPlan.Binding binding,KanataP7NativeProviderCredentialFrame.NativeKeyUse<T> work)throws Exception;
    }
    interface Transport{
        Response open(KanataP7NativeProviderRequestPlan.Request request,byte[] key,byte[] payload,long timeoutMs,Cancellation cancellation)throws Exception;
    }
    interface Response extends AutoCloseable{
        int status();String contentType();InputStream body()throws Exception;
        @Override void close()throws Exception;
    }
    interface Sink{
        void headers(int status,String canonicalType)throws Exception;
        void chunk(byte[] bytes)throws Exception;
    }

    static final class Cancellation {
        private final AtomicBoolean cancelled=new AtomicBoolean(),claimed=new AtomicBoolean(),attached=new AtomicBoolean();
        private final AtomicReference<Runnable> action=new AtomicReference<>();
        boolean claim(){return claimed.compareAndSet(false,true);}
        void attach(Runnable cancel){
            if(cancel==null||!claimed.get()||!attached.compareAndSet(false,true)||!action.compareAndSet(null,cancel))throw refused();
            if(cancelled.get())runCancellation();
        }
        void cancel(){cancelled.set(true);runCancellation();}
        boolean cancelled(){return cancelled.get();}
        void finish(){action.set(null);}
        private void runCancellation(){
            Runnable next=action.getAndSet(null);
            if(next!=null)try{next.run();}catch(RuntimeException ignored){/* cancellation stays sticky */}
        }
    }

    private KanataP7NativeProviderExchange(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_PROVIDER_NATIVE_TRANSPORT_REFUSED");}
    private static IllegalStateException aborted(){return new IllegalStateException("ABORTED");}
    private static IllegalStateException failure(String code){return new IllegalStateException(code);}
    private static void need(boolean ok){if(!ok)throw refused();}

    private static void check(Current current,KanataP7NativeProviderRequestPlan.Binding binding,
            KanataP7NativeProviderRequestPlan.Pending pending,Cancellation cancellation){
        if(cancellation.cancelled())throw aborted();
        boolean valid;
        try{valid=current.live()&&binding.equals(current.binding())&&pending.equals(current.pending());}
        catch(Exception denied){throw refused();}
        if(!valid)throw aborted();
    }

    static void execute(KanataP7NativeProviderRequestPlan.Permit permit,
            KanataP7NativeProviderRequestPlan.Binding binding,KanataP7NativeProviderRequestPlan.Pending pending,
            Current current,KeyAccess keys,Transport transport,Cancellation cancellation,Sink sink,long timeoutMs)throws Exception{
        need(permit!=null&&binding!=null&&pending!=null&&current!=null&&keys!=null&&transport!=null
                &&cancellation!=null&&sink!=null&&timeoutMs>=1&&timeoutMs<=120_000);
        need(cancellation.claim());
        boolean finished=false;
        try{
            check(current,binding,pending,cancellation);
            Response opened=keys.use(binding,key->{
                check(current,binding,pending,cancellation);
                var request=permit.consume(binding,pending,()->{
                    try{check(current,binding,pending,cancellation);return true;}catch(Exception denied){return false;}
                });
                byte[] payload=request.payload().getBytes(StandardCharsets.UTF_8);
                try{
                    check(current,binding,pending,cancellation);
                    return transport.open(request,key,payload,timeoutMs,cancellation);
                }finally{Arrays.fill(payload,(byte)0);}
            });
            need(opened!=null);
            // KeyAccess has wiped its borrowed key before any response contents leave.
            try(Response response=opened){
                check(current,binding,pending,cancellation);
                int status=response.status();
                need(status>=100&&status<=599);
                String supplied=response.contentType();
                String type=supplied!=null&&supplied.toLowerCase(java.util.Locale.ROOT).startsWith("text/event-stream")
                        ?"text/event-stream":"application/json";
                sink.headers(status,type);
                if(status>=200&&status<300){
                    try(InputStream input=response.body()){
                        need(input!=null);byte[] chunk=new byte[CHUNK];long total=0;
                        try{
                            for(;;){
                                check(current,binding,pending,cancellation);
                                int size=input.read(chunk);
                                if(size==-1)break;
                                if(size==0)throw failure("NETWORK_ERROR");
                                total+=size;if(total>MAX_RESPONSE)throw failure("OUTPUT_TOO_LARGE");
                                check(current,binding,pending,cancellation);
                                sink.chunk(Arrays.copyOf(chunk,size));
                            }
                            check(current,binding,pending,cancellation);
                        }finally{Arrays.fill(chunk,(byte)0);}
                    }
                }
                else check(current,binding,pending,cancellation); // Never release provider error text.
            }
            finished=true;
        }catch(InterruptedIOException timeout){
            throw cancellation.cancelled()?aborted():failure("TIMEOUT");
        }catch(IOException network){
            throw cancellation.cancelled()?aborted():failure("NETWORK_ERROR");
        }catch(IllegalStateException rejected){
            String code=rejected.getMessage();
            if("ABORTED".equals(code)||"TIMEOUT".equals(code)||"NETWORK_ERROR".equals(code)||"OUTPUT_TOO_LARGE".equals(code)
                    ||"P7_PROVIDER_CREDENTIAL_REFUSED".equals(code)||"P7_PROVIDER_NATIVE_REQUEST_REFUSED".equals(code))throw failure(code);
            throw refused();
        }catch(Exception failure){throw refused();}
        finally{
            permit.retire();
            if(!finished)cancellation.cancel();
            else cancellation.finish();
        }
    }
}
