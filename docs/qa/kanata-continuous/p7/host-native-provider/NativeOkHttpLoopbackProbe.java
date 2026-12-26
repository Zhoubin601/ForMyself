package com.yubin.formyself;

import com.sun.net.httpserver.HttpsServer;
import com.sun.net.httpserver.HttpsConfigurator;
import java.io.IOException;
import java.net.CookieHandler;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** Real pinned OkHttp + ephemeral local TLS, never an external model provider. */
public final class NativeOkHttpLoopbackProbe {
    private static final byte[] KEY="fixture-credential".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SSE="data: {\"choices\":[{\"delta\":{\"content\":\"fixture\"}}]}\n\ndata: [DONE]\n\n".getBytes(StandardCharsets.UTF_8);
    private static final String ID="attempt-00000000-0000-4000-8000-000000000001";
    private static void require(boolean yes){if(!yes)throw new AssertionError("fixture assertion failed");}

    private static final class Fixture implements KanataP7NativeProviderExchange.Current,KanataP7NativeProviderExchange.KeyAccess {
        final KanataP7NativeProviderRequestPlan.Binding binding;
        final KanataP7NativeProviderRequestPlan.Pending pending=new KanataP7NativeProviderRequestPlan.Pending(ID,"fixture",false,"stream",7);
        final KanataP7NativeProviderRequestPlan.Permit permit;
        byte[] borrowed;
        Fixture(String endpoint){
            binding=new KanataP7NativeProviderRequestPlan.Binding("fixture-session","fixture-scope",1,1,"fixture-ref",endpoint,"fixture");
            permit=new KanataP7NativeProviderRequestPlan.Gate(binding).prepare(KanataP7NativeProviderRequestPlan.Purpose.CHAT,binding,pending,null,ID,
                    List.of(Map.of("role","user","content","fixture")),()->true);
        }
        @Override public KanataP7NativeProviderRequestPlan.Binding binding(){return binding;}
        @Override public KanataP7NativeProviderRequestPlan.Pending pending(){return pending;}
        @Override public boolean live(){return true;}
        @Override public <T>T use(KanataP7NativeProviderRequestPlan.Binding expected,KanataP7NativeProviderCredentialFrame.NativeKeyUse<T> work)throws Exception{
            require(binding.equals(expected));borrowed=KEY.clone();
            try{return work.use(borrowed);}finally{Arrays.fill(borrowed,(byte)0);}
        }
    }
    private static final class Sink implements KanataP7NativeProviderExchange.Sink{
        int status,total;String type;final Fixture fixture;
        Sink(Fixture fixture){this.fixture=fixture;}
        public void headers(int status,String type){for(byte b:fixture.borrowed)require(b==0);this.status=status;this.type=type;}
        public void chunk(byte[] bytes){total+=bytes.length;}
    }

    public static void main(String[] args)throws Exception{
        require(args.length==1);
        // Only this local JDK process trusts the ephemeral loopback test CA.
        char[] pass="fixture-only".toCharArray();
        System.setProperty("javax.net.ssl.trustStore",args[0]);System.setProperty("javax.net.ssl.trustStorePassword","fixture-only");
        System.setProperty("javax.net.ssl.trustStoreType","PKCS12");
        KeyStore store=KeyStore.getInstance("PKCS12");
        try(var input=Files.newInputStream(Path.of(args[0]))){store.load(input,pass);}
        var km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());km.init(store,pass);Arrays.fill(pass,'\0');
        var tls=SSLContext.getInstance("TLS");tls.init(km.getKeyManagers(),null,null);
        HttpsServer server=HttpsServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0),0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        var serverThreads=Executors.newCachedThreadPool();server.setExecutor(serverThreads);
        var mode=new AtomicReference<>("success");var requestCount=new AtomicInteger();var targetCount=new AtomicInteger();
        var problem=new AtomicReference<Throwable>();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        server.createContext("/wrong",exchange->{targetCount.incrementAndGet();exchange.sendResponseHeaders(200,0);exchange.close();});
        server.createContext("/v1/chat/completions",exchange->{
            requestCount.incrementAndGet();
            try{
                require("POST".equals(exchange.getRequestMethod()));
                require(exchange.getRequestHeaders().getFirst("Cookie")==null&&exchange.getRequestHeaders().getFirst("Referer")==null);
                require(("Bearer "+new String(KEY,StandardCharsets.US_ASCII)).equals(exchange.getRequestHeaders().getFirst("Authorization")));
                String payload=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
                require(payload.contains("\"model\":\"fixture\"")&&payload.contains("\"content\":\"fixture\""));
                switch(mode.get()){
                    case "redirect" -> {exchange.getResponseHeaders().set("Location","/wrong");exchange.sendResponseHeaders(302,0);}
                    case "retry" -> {exchange.getResponseHeaders().set("Retry-After","0");exchange.sendResponseHeaders(503,8);exchange.getResponseBody().write("no body!".getBytes(StandardCharsets.US_ASCII));}
                    case "oversize" -> {exchange.sendResponseHeaders(200,2*1024*1024+1);exchange.getResponseBody().write(new byte[2*1024*1024+1]);}
                    case "cancel" -> {entered.countDown();release.await(10,TimeUnit.SECONDS);exchange.sendResponseHeaders(200,0);}
                    default -> {exchange.getResponseHeaders().set("Content-Type","text/event-stream; charset=utf-8");exchange.sendResponseHeaders(200,SSE.length);exchange.getResponseBody().write(SSE);}
                }
            }catch(IOException possibleCancellation){
                if(!mode.get().equals("cancel")&&!mode.get().equals("oversize"))problem.set(possibleCancellation);
            }catch(Throwable failure){problem.set(failure);}
            finally{exchange.close();}
        });
        var previousCookie=CookieHandler.getDefault();
        CookieHandler.setDefault(new CookieHandler(){
            @Override public Map<String,List<String>> get(URI uri,Map<String,List<String>> headers){return Map.of("Cookie",List.of("ambient=fixture"));}
            @Override public void put(URI uri,Map<String,List<String>> headers){}
        });
        server.start();
        try{
            String endpoint="https://127.0.0.1:"+server.getAddress().getPort()+"/v1/chat/completions";
            var transport=new KanataP7NativeOkHttpTransport();
            for(String test:List.of("success","redirect","retry","oversize")){
                mode.set(test);int before=requestCount.get();var f=new Fixture(endpoint);var sink=new Sink(f);var cancellation=new KanataP7NativeProviderExchange.Cancellation();
                if(test.equals("oversize")){
                    try{KanataP7NativeProviderExchange.execute(f.permit,f.binding,f.pending,f,f,transport,cancellation,sink,10000);throw new AssertionError("oversize admitted");}
                    catch(IllegalStateException refused){
                        // TLS chunk boundaries are not guaranteed to align with 2 MiB.
                        // Refuse the whole overflowing chunk, never deliver any bytes past the cap.
                        if(!"OUTPUT_TOO_LARGE".equals(refused.getMessage())||sink.total>2*1024*1024
                                ||sink.total<2*1024*1024-8191||!cancellation.cancelled())
                            throw new AssertionError("oversize refusal "+refused.getMessage()+" bytes="+sink.total+" cancelled="+cancellation.cancelled());
                    }
                }else{
                    KanataP7NativeProviderExchange.execute(f.permit,f.binding,f.pending,f,f,transport,cancellation,sink,10000);
                    require(sink.status==(test.equals("success")?200:test.equals("redirect")?302:503));
                    require(sink.total==(test.equals("success")?SSE.length:0));
                    if(test.equals("success"))require("text/event-stream".equals(sink.type));
                }
                require(requestCount.get()==before+1&&targetCount.get()==0&&problem.get()==null);
                System.out.println("PASS native TLS loopback "+test);
            }
            mode.set("cancel");var f=new Fixture(endpoint);var sink=new Sink(f);var cancellation=new KanataP7NativeProviderExchange.Cancellation();
            int before=requestCount.get();
            var future=CompletableFuture.runAsync(()->{
                try{KanataP7NativeProviderExchange.execute(f.permit,f.binding,f.pending,f,f,transport,cancellation,sink,10000);throw new AssertionError("cancel admitted");}
                catch(IllegalStateException denied){require("ABORTED".equals(denied.getMessage()));}
                catch(Exception denied){throw new AssertionError(denied);}
            });
            require(entered.await(5,TimeUnit.SECONDS));cancellation.cancel();future.get(4,TimeUnit.SECONDS);
            require(requestCount.get()==before+1&&sink.total==0&&cancellation.cancelled());
            System.out.println("PASS native TLS loopback cancel");
        }finally{release.countDown();server.stop(0);serverThreads.shutdownNow();CookieHandler.setDefault(previousCookie);}
    }
}
