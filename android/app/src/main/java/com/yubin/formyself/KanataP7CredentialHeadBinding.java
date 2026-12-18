package com.yubin.formyself;

import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/** Paired v3 credential binding embedded inside authenticated HEAD and record bodies. */
final class KanataP7CredentialHeadBinding {
    static final int VERSION = 3;
    private static final String REF = "nativeCredentialEpochRef";
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private static final int MAX_REFERENCE_CHARS = 400;

    private KanataP7CredentialHeadBinding() {}

    // Call only after the named frame has been durably staged. This does not write HEAD.
    // Call first for the record, then compute its authenticated digest and bind the HEAD.
    static void bindBody(JSONObject body, byte[] reference, String install, long epoch,
            String activeGeneration, long sequence) throws JSONException {
        if (body == null || body.has(REF)
                || KanataDurableProtocolVersion.readExact(body.opt("protocolVersion")) != 1) throw invalid();
        checkCommon(body, install, activeGeneration, sequence);
        KanataP7CredentialEpochRef.decodeBound(reference, install, epoch, activeGeneration);
        body.put(REF, new String(reference, StandardCharsets.US_ASCII));
        body.put("protocolVersion", VERSION);
    }

    // Inputs are bodies after distinct MAC verification and exact immutable record digest
    // verification under the stable lock. The selected epoch must not originate in REF.
    static byte[] requirePair(JSONObject head, JSONObject record, String install, long epoch,
            String activeGeneration, long sequence, String authenticatedRecordDigest) {
        if (head == null || record == null || authenticatedRecordDigest == null || !DIGEST.matcher(authenticatedRecordDigest).matches()
                || !authenticatedRecordDigest.equals(head.opt("recordDigest"))
                || KanataDurableProtocolVersion.readExact(head.opt("protocolVersion")) != VERSION
                || KanataDurableProtocolVersion.readExact(record.opt("protocolVersion")) != VERSION) {
            throw invalid();
        }
        checkCommon(head, install, activeGeneration, sequence);
        checkCommon(record, install, activeGeneration, sequence);
        Object headRef = head.opt(REF);
        if (!(headRef instanceof String) || !headRef.equals(record.opt(REF))) throw invalid();
        String encoded = (String) headRef;
        if (encoded.length() > MAX_REFERENCE_CHARS) throw invalid();
        for (int index = 0; index < encoded.length(); index++) {
            if (encoded.charAt(index) > 0x7f) throw invalid();
        }
        byte[] reference = encoded.getBytes(StandardCharsets.US_ASCII);
        KanataP7CredentialEpochRef.decodeBound(reference, install, epoch, activeGeneration);
        return reference;
    }

    private static void checkCommon(JSONObject body, String install, String generation, long sequence) {
        Object raw = body.opt("sequence");
        if (install == null || generation == null || sequence <= 0 || !(raw instanceof Integer || raw instanceof Long)
                || ((Number) raw).longValue() != sequence
                || !install.equals(body.opt("installationId"))
                || !generation.equals(body.opt("activeGenerationId"))) throw invalid();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("P7_CREDENTIAL_HEAD_BINDING_INVALID");
    }
}
