#!/usr/bin/env bash
set -euo pipefail
# Actual pinned OkHttp + loopback ephemeral TLS; deliberately no provider URL.
# Only Maven Central dependency retrieval is external. Never install APK/key.
cd "$(dirname "$0")/.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
fetch() {
    local path="$1" name="$2" sha="$3"
    curl --proto '=https' --proto-redir '=https' -fsS --max-time 60 \
        "https://repo.maven.apache.org/maven2/$path/$name.jar" -o "$work/$name.jar"
    printf '%s  %s\n' "$sha" "$work/$name.jar" | sha256sum -c -
}
fetch com/squareup/okhttp3/okhttp/4.12.0 okhttp-4.12.0 b1050081b14bb7a3a7e55a4d3ef01b5dcfabc453b4573a4fc019767191d5f4e0
fetch com/squareup/okio/okio-jvm/3.6.0 okio-jvm-3.6.0 67543f0736fc422ae927ed0e504b98bc5e269fda0d3500579337cb713da28412
fetch org/jetbrains/kotlin/kotlin-stdlib/1.9.10 kotlin-stdlib-1.9.10 55e989c512b80907799f854309f3bc7782c5b3d13932442d0379d5c472711504
fetch org/jetbrains/kotlin/kotlin-stdlib-jdk8/1.9.10 kotlin-stdlib-jdk8-1.9.10 a4c74d94d64ce1abe53760fe0389dd941f6fc558d0dab35e47c085a11ec80f28
fetch org/jetbrains/kotlin/kotlin-stdlib-jdk7/1.9.10 kotlin-stdlib-jdk7-1.9.10 ac6361bf9ad1ed382c2103d9712c47cdec166232b4903ed596e8876b0681c9b7
fetch org/jetbrains/annotations/13.0 annotations-13.0 ace2a10dc8e2d5fd34925ecac03e4988b2c0f851650c94b8cef49ba1bd111478
mkdir -p "$work/classes"
cp="$work/classes:$(printf '%s:' "$work"/*.jar)"
java -m jdk.compiler/com.sun.tools.javac.Main --add-modules jdk.httpserver -cp "$cp" -d "$work/classes" \
    android/app/src/main/java/com/yubin/formyself/KanataP7NativeProviderRequestPlan.java \
    android/app/src/main/java/com/yubin/formyself/KanataP7NativeProviderCredentialFrame.java \
    android/app/src/main/java/com/yubin/formyself/KanataP7NativeProviderExchange.java \
    android/app/src/main/java/com/yubin/formyself/KanataP7NativeOkHttpTransport.java \
    docs/qa/kanata-continuous/p7/host-native-provider/NativeOkHttpLoopbackProbe.java
keytool -genkeypair -alias loopback -keyalg RSA -keysize 2048 -dname CN=localhost \
    -ext SAN=DNS:localhost,IP:127.0.0.1 -validity 1 -storetype PKCS12 \
    -keystore "$work/fixture.p12" -storepass fixture-only -keypass fixture-only -noprompt
java --add-modules jdk.httpserver -cp "$cp" com.yubin.formyself.NativeOkHttpLoopbackProbe "$work/fixture.p12"
