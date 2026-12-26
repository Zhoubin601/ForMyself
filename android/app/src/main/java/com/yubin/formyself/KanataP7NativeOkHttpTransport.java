package com.yubin.formyself;

import java.io.IOException;
import java.io.InputStream;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.CookieJar;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSink;

/** Dedicated isolated HTTPS transport; no global cookies, proxy or redirects.
 * Never registered or invoked on a real provider during candidate verification. */
final class KanataP7NativeOkHttpTransport implements KanataP7NativeProviderExchange.Transport {
    private static final MediaType JSON=MediaType.get("application/json; charset=utf-8");
    private final OkHttpClient client=new OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES).cache(null)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE).proxy(Proxy.NO_PROXY)
            .connectTimeout(30,TimeUnit.SECONDS).readTimeout(60,TimeUnit.SECONDS).writeTimeout(30,TimeUnit.SECONDS)
            .build();

    @Override public KanataP7NativeProviderExchange.Response open(KanataP7NativeProviderRequestPlan.Request plan,
            byte[] key,byte[] payload,long timeoutMs,KanataP7NativeProviderExchange.Cancellation cancellation)throws IOException{
        if(plan==null||key==null||key.length==0||payload==null||timeoutMs<1||timeoutMs>120_000||cancellation.cancelled())
            throw new IOException("P7_PROVIDER_NATIVE_TRANSPORT_REFUSED");
        for(byte b:key)if((b&255)<33||(b&255)>126)throw new IOException("P7_PROVIDER_NATIVE_TRANSPORT_REFUSED");
        AtomicBoolean bodyWritten=new AtomicBoolean(),networkSent=new AtomicBoolean();
        RequestBody once=new RequestBody(){
            @Override public MediaType contentType(){return JSON;}
            @Override public long contentLength(){return payload.length;}
            @Override public boolean isOneShot(){return true;}
            @Override public void writeTo(BufferedSink sink)throws IOException{
                if(cancellation.cancelled()||!bodyWritten.compareAndSet(false,true))throw new IOException("P7_PROVIDER_NATIVE_TRANSPORT_REFUSED");
                sink.write(payload);
            }
        };
        var isolated=client.newBuilder().callTimeout(timeoutMs,TimeUnit.MILLISECONDS)
                .addNetworkInterceptor(chain->{
                    if(cancellation.cancelled()||!networkSent.compareAndSet(false,true))throw new IOException("P7_PROVIDER_NATIVE_TRANSPORT_REFUSED");
                    return chain.proceed(chain.request());
                }).build();
        // Immutable Authorization header lifetime is scoped to this call. Do
        // not retain request/headers in logs, callbacks, caches or the renderer.
        Request request=new Request.Builder().url(plan.binding().endpoint())
                .header("Authorization","Bearer "+new String(key,StandardCharsets.US_ASCII))
                .header("Accept","application/json, text/event-stream")
                .header("Cache-Control","no-store").post(once).build();
        if(!request.url().isHttps())throw new IOException("P7_PROVIDER_NATIVE_TRANSPORT_REFUSED");
        Call call=isolated.newCall(request);
        cancellation.attach(call::cancel);
        Response response=call.execute();
        return new KanataP7NativeProviderExchange.Response(){
            @Override public int status(){return response.code();}
            @Override public String contentType(){return response.header("Content-Type");}
            @Override public InputStream body()throws IOException{
                ResponseBody body=response.body();if(body==null)throw new IOException("NETWORK_ERROR");return body.byteStream();
            }
            @Override public void close(){response.close();}
        };
    }
}
