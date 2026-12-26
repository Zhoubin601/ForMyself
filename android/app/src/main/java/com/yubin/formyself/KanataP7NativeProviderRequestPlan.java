package com.yubin.formyself;

import java.net.URI;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

/**
 * Native-only request construction from the retained prompt and durable attempt.
 * No caller JSON, credentials, socket, or release registration. The owner of
 * the native Auth/SQLite lease must independently obtain and verify these inputs.
 */
final class KanataP7NativeProviderRequestPlan {
    enum Purpose {
        CHAT(true, 1024), REMINDER(false, 64), LIFE_INSIGHT(false, 512), ORGANIZER(false, 1024);
        final boolean stream;
        final int maxTokens;
        Purpose(boolean stream, int maxTokens) { this.stream = stream; this.maxTokens = maxTokens; }
    }

    record Binding(String sessionId, String scopeId, long authEpoch, long configurationRevision,
                   String credentialRef, String endpoint, String model) {
        Binding {
            need(opaque(sessionId) && opaque(scopeId) && opaque(credentialRef)
                    && authEpoch > 0 && configurationRevision > 0
                    && model != null && model.matches("[A-Za-z0-9._:/-]{1,100}"));
            uri(endpoint);
        }
        @Override public String toString() { return "P7ProviderBinding[redacted]"; }
    }

    record Pending(String id, String model, boolean official, String transport, long inputBytes) {
        Pending {
            need(attemptId(id) && model != null && model.matches("[A-Za-z0-9._:/-]{1,100}")
                    && transport != null && Set.of("stream", "json").contains(transport) && inputBytes >= 0 && inputBytes <= 128_000);
        }
        @Override public String toString() { return "P7ProviderPending[redacted]"; }
    }

    /** Only the previous independently settled FAILED attempt may enable a retry. */
    record Failed(String id, String transport, String errorCode, long outputBytes) {
        Failed {
            need(attemptId(id) && transport != null && Set.of("stream", "json").contains(transport)
                    && errorCode != null && errorCode.matches("[A-Z0-9_]{1,96}") && outputBytes >= 0);
        }
        @Override public String toString() { return "P7ProviderFailed[redacted]"; }
    }

    record Request(Binding binding, String attemptId, String payload) {
        @Override public String toString() { return "P7NativeProviderRequest[redacted]"; }
    }

    /** The native owner must consume this permit immediately before native transport. */
    static final class Permit {
        private Request request;
        private final Pending pending;
        private Permit(Request request, Pending pending) { this.request = request; this.pending = pending; }

        synchronized Request consume(Binding currentBinding, Pending currentPending, BooleanSupplier current) {
            need(request != null);
            Request value = request;
            request = null; // Sticky even on refusal: do not replay an ambiguous attempt.
            need(safeCurrent(current) && value.binding().equals(currentBinding)
                    && pending.equals(currentPending));
            return value;
        }

        synchronized void retire() { request = null; }
        private synchronized boolean available() { return request != null; }
    }

    /** The native owner retains ONE gate for the full reply scope and turns it
     * off on revocation. A second permit using a previous ID is never issued. */
    static final class Gate {
        private final Binding binding;
        private String firstAttempt;
        private Permit outstanding;
        private boolean retired;
        private int count;

        Gate(Binding binding) { need(binding != null); this.binding = binding; }

        synchronized Permit prepare(Purpose purpose, Binding currentBinding, Pending pending, Failed previous,
                                    String verifiedDispatchId, List<Map<String,String>> nativeMessages,
                                    BooleanSupplier current) {
            need(!retired && binding.equals(currentBinding) && pending != null && count < 2
                    && (outstanding == null || !outstanding.available()));
            if (count == 0) {
                need(previous == null);
                firstAttempt = pending.id();
            } else {
                need(previous != null && firstAttempt.equals(previous.id()) && !firstAttempt.equals(pending.id()));
            }
            count++; // An ambiguous construction is not retried under the same ID.
            try {
                outstanding = build(purpose,binding,pending,previous,verifiedDispatchId,nativeMessages,current);
                return outstanding;
            } catch (RuntimeException refused) {
                retire();
                throw new IllegalStateException("P7_PROVIDER_NATIVE_REQUEST_REFUSED");
            }
        }

        synchronized void retire() {
            retired = true;
            if (outstanding != null) outstanding.retire();
        }
    }

    private KanataP7NativeProviderRequestPlan() {}

    private static void need(boolean ok) {
        if (!ok) throw new IllegalStateException("P7_PROVIDER_NATIVE_REQUEST_REFUSED");
    }

    private static boolean safeCurrent(BooleanSupplier current) {
        try { return current != null && current.getAsBoolean(); }
        catch (RuntimeException refused) { return false; }
    }

    private static boolean opaque(String value) {
        return value != null && value.matches("[A-Za-z0-9_-]{1,128}");
    }

    private static boolean attemptId(String value) {
        return value != null && value.matches("attempt-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    }

    private static URI uri(String endpoint) {
        try {
            need(endpoint != null && endpoint.length() <= 2048);
            URI uri = URI.create(endpoint);
            need("https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null
                    && (uri.getPort() == -1 || uri.getPort() > 0 && uri.getPort() <= 65535)
                    && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && uri.getRawPath() != null && uri.getRawPath().endsWith("/chat/completions"));
            return uri;
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("P7_PROVIDER_NATIVE_REQUEST_REFUSED");
        }
    }

    private static boolean official(URI endpoint) {
        return "api.deepseek.com".equalsIgnoreCase(endpoint.getHost())
                && (endpoint.getPort() == -1 || endpoint.getPort() == 443);
    }

    /** Scope identity is derived from native plan IDs, not supplied by the renderer. */
    static String scopeId(String purpose, String... ids) {
        need(opaque(purpose) && ids != null && ids.length > 0 && ids.length <= 8);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update("ForMyself/P7/provider-scope/v1".getBytes(StandardCharsets.UTF_8));
            byte[] purposeBytes = purpose.getBytes(StandardCharsets.UTF_8);
            digest.update(ByteBuffer.allocate(4).putInt(purposeBytes.length).array());
            digest.update(purposeBytes);
            for (String id : ids) {
                need(id != null && !id.isEmpty() && id.length() <= 128);
                quote(id); // Reject malformed UTF-16 before UTF-8 hashing.
                byte[] bytes = id.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                digest.update(bytes);
            }
            StringBuilder result = new StringBuilder(64);
            for (byte value : digest.digest()) {
                result.append(Character.forDigit((value >>> 4) & 15, 16));
                result.append(Character.forDigit(value & 15, 16));
            }
            return result.toString();
        } catch (java.security.GeneralSecurityException impossible) {
            throw new IllegalStateException("P7_PROVIDER_NATIVE_REQUEST_REFUSED");
        }
    }

    /** Build only from an immutable native plan, exact post-pending dispatch ID,
     * and native scoped runtime, never a renderer-provided request. */
    private static Permit build(Purpose purpose, Binding binding, Pending pending, Failed previous,
                          String verifiedDispatchId, List<Map<String,String>> nativeMessages,
                          BooleanSupplier current) {
        need(purpose != null && binding != null && pending != null && safeCurrent(current)
                && pending.id().equals(verifiedDispatchId) && binding.model().equals(pending.model())
                && official(uri(binding.endpoint())) == pending.official());
        boolean stream = purpose.stream;
        int maxTokens = purpose.maxTokens;
        if (previous != null) {
            need(!previous.id().equals(pending.id()) && previous.transport().equals(stream ? "stream" : "json"));
            if ("OUTPUT_TRUNCATED".equals(previous.errorCode())) {
                maxTokens = Math.min(4096, maxTokens * 2);
            } else {
                need(stream && previous.outputBytes() == 0 && Set.of("STREAM_UNSUPPORTED", "INVALID_RESPONSE", "HTTP_400",
                        "HTTP_415").contains(previous.errorCode()));
                stream = false;
            }
        }
        need(pending.transport().equals(stream ? "stream" : "json"));
        need(nativeMessages != null && !nativeMessages.isEmpty() && nativeMessages.size() <= 51);
        StringBuilder joined = new StringBuilder();
        StringBuilder json = new StringBuilder("{\"model\":").append(quote(binding.model())).append(",\"messages\":[");
        int count = 0;
        for (Map<String,String> row : nativeMessages) {
            need(row != null && row.keySet().equals(Set.of("role","content")));
            String role = row.get("role"), content = row.get("content");
            need(role != null && Set.of("system","user","assistant").contains(role) && content != null
                    && content.length() <= 128_000);
            if (count++ > 0) { joined.append('\n'); json.append(','); }
            joined.append(content);
            // Per-message and aggregate bounds before any transport.
            need(joined.length() <= 128_000);
            json.append("{\"role\":").append(quote(role)).append(",\"content\":").append(quote(content)).append('}');
        }
        need(joined.toString().getBytes(StandardCharsets.UTF_8).length == pending.inputBytes());
        json.append("],\"max_tokens\":").append(maxTokens).append(",\"temperature\":0.8,\"stream\":").append(stream);
        if (stream) json.append(",\"stream_options\":{\"include_usage\":true}");
        json.append('}');
        need(safeCurrent(current));
        return new Permit(new Request(binding, pending.id(), json.toString()), pending);
    }

    private static String quote(String value) {
        Objects.requireNonNull(value);
        StringBuilder result = new StringBuilder("\"");
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isHighSurrogate(ch)) {
                need(i + 1 < value.length() && Character.isLowSurrogate(value.charAt(i + 1)));
                result.append(ch).append(value.charAt(++i));
            } else {
                need(!Character.isLowSurrogate(ch));
                switch (ch) {
                    case '\"' -> result.append("\\\"");
                    case '\\' -> result.append("\\\\");
                    case '\b' -> result.append("\\b");
                    case '\f' -> result.append("\\f");
                    case '\n' -> result.append("\\n");
                    case '\r' -> result.append("\\r");
                    case '\t' -> result.append("\\t");
                    default -> {
                        if (ch < 32) result.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) ch));
                        else result.append(ch);
                    }
                }
            }
        }
        return result.append('\"').toString();
    }
}
