package com.yubin.formyself;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** QA-only read of the normal credential-encrypted Auth slot, not a grant or transaction authority. */
final class KanataP7PersistedAuthProbe {
    private static final Pattern CANONICAL = Pattern.compile(
            "\\{\"version\":1,\"algorithm\":\"PBKDF2-HMAC-SHA256\",\"iterations\":210000,"
            + "\"salt\":\"([a-f0-9]{32})\",\"verifier\":\"([a-f0-9]{64})\"\\}");
    private static final String ACTIVE = "my_master_password_verifier_v1";

    private KanataP7PersistedAuthProbe() {}

    /** Read-only observation. A future write must revalidate with its own durable fence. */
    static boolean verifyPersisted(Context context, char[] password) {
        return observeVerifiedSlot(context, password) != null;
    }

    /**
     * Short-lived local observation for a read-only proof, not a grant.
     * Cannot detect a cross-process change that was reverted between observations.
     */
    static final class VerifiedSlotObservation {
        private final SharedPreferences preferences;
        private final KanataP7AuthSlotIdentity.Domain domain;
        private final KanataP7AuthSlotIdentity slot;
        private final ProductAuthDiskPin productDisk;private final Context productContext;

        private VerifiedSlotObservation(SharedPreferences preferences, KanataP7AuthSlotIdentity.Domain domain,
                byte[] fingerprint) {this(preferences,domain,fingerprint,null,null);}
        private VerifiedSlotObservation(SharedPreferences preferences,KanataP7AuthSlotIdentity.Domain domain,byte[] fingerprint,ProductAuthDiskPin productDisk,Context productContext){
            this.productDisk=productDisk;this.productContext=productContext;
            this.preferences = preferences;
            this.domain = domain;
            this.slot = new KanataP7AuthSlotIdentity(domain, fingerprint);
        }

        boolean stillCurrent() { return (productDisk==null||productDisk.current(productContext))&&stillCurrentIn(domain); }

        boolean stillCurrentFor(Context host) {
            try { return (productDisk==null||productDisk.current(host))&&stillCurrentIn(slotDomain(host)); }
            catch (Exception refused) { return false; }
        }

        boolean sameCurrentSlotFor(Context host, VerifiedSlotObservation independentlyVerified) {
            if (independentlyVerified == null || independentlyVerified == this) return false;
            try {
                var actual = slotDomain(host);
                return slot.sameVerifiedSlot(actual, independentlyVerified.slot)
                        && stillCurrentIn(actual) && independentlyVerified.stillCurrentIn(actual);
            } catch (Exception refused) {
                return false;
            }
        }

        // Allows the fenced native caller to verify Auth and Vault from the same preference snapshot.
        boolean matchesSnapshotFor(Context host, java.util.Map<String, ?> snapshot) {
            if (Looper.myLooper() == Looper.getMainLooper()) return false;
            try {
                String current = stableSlotFromSnapshot(snapshot);
                return isCanonicalNativeVerifier(current) && slot.matches(slotDomain(host), fingerprint(current));
            } catch (Exception refused) {
                return false;
            }
        }

        private boolean stillCurrentIn(KanataP7AuthSlotIdentity.Domain actual) {
            if (Looper.myLooper() == Looper.getMainLooper()) return false;
            try {
                String current = stableSlot(preferences);
                return current != null && current.length() <= 256 && CANONICAL.matcher(current).matches()
                        && slot.matches(actual, fingerprint(current));
            } catch (Exception refused) {
                return false;
            }
        }
    }

    static VerifiedSlotObservation observeVerifiedSlot(Context context, char[] password) {
        if(KanataP7NativeChatPlugin.productBuild(context))return observeProductIntegration(context,password);
        if (context == null || Looper.myLooper() == Looper.getMainLooper()
                || context.isDeviceProtectedStorage()
                || !KanataSqliteActivationPolicy.isP7SyntheticIdentityAllowed(BuildConfig.DEBUG,
                        BuildConfig.KANATA_P7_SYNTHETIC, BuildConfig.KANATA_M2_SYNTHETIC, context.getPackageName())) return null;
        return observeVerifiedSlotNative(context, password);
    }

    static VerifiedSlotObservation observeOrdinaryRehearsal(Context context, Context testAssets, char[] password) throws Exception {
        KanataP7FirstGenerationStage.requireOrdinaryRehearsalIdentity(context, testAssets);
        if (Looper.myLooper() == Looper.getMainLooper() || context.isDeviceProtectedStorage()
                || !KanataP7PreviousReplayDatabaseVerifier.writersFenced()) return null;
        return observeVerifiedSlotNative(context, password);
    }

    // Ordinary app-owned integration only: no signed test companion, no legacy
    // fallback, no renderer-supplied Auth slot. The active HEAD and writer epoch
    // are bound separately by the product session under the stable lock.
    static VerifiedSlotObservation observeProductIntegration(Context context,char[] password){
        if(!KanataP7NativeChatPlugin.productBuild(context)||Looper.myLooper()==Looper.getMainLooper()
                ||context.isDeviceProtectedStorage()||!KanataP7PreviousReplayDatabaseVerifier.writersFenced())return null;
        try{
            var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
            String value=stableSlot(prefs);
            if(!verifyValue(value,password))return null;
            var pin=ProductAuthDiskPin.read(context,value);
            if(!value.equals(stableSlot(prefs))||!pin.current(context))return null;
            return new VerifiedSlotObservation(prefs,slotDomain(context),fingerprint(value),pin,context);
        }catch(Exception denied){return null;}
    }

    // A user-approved provider setting edit changes the preference file inode.
    // Revalidate the same Auth slot semantically AND on disk before returning;
    // the old session will then be revoked and a new native password required.
    static boolean unchangedProductAuthAfterSettings(Context context,VerifiedSlotObservation auth){
        try{
            var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
            var snapshot=prefs.getAll();String verifier=stableSlotFromSnapshot(snapshot);
            return auth!=null&&auth.matchesSnapshotFor(context,snapshot)&&isCanonicalNativeVerifier(verifier)
                    &&ProductAuthDiskPin.read(context,verifier).current(context)&&auth.matchesSnapshotFor(context,prefs.getAll());
        }catch(Exception refused){return false;}
    }
    static boolean productVaultMatchesDisk(Context context,KanataP7PreviousVaultReplayProbe.ProductSlots slots){
        try{
            var prefs=context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,Context.MODE_PRIVATE);
            var all=prefs.getAll();String verifier=stableSlotFromSnapshot(all);
            return slots.matches(all)&&isCanonicalNativeVerifier(verifier)
                    &&ProductAuthDiskPin.read(context,verifier,slots).current(context)&&slots.matches(prefs.getAll());
        }catch(Exception refused){return false;}
    }
    private record ProductAuthDiskPin(long device,long inode,long size,long modified,long changed){
        private static java.io.File file(Context context)throws Exception{
            return new java.io.File(new java.io.File(context.getDataDir().getCanonicalFile(),"shared_prefs"),"CapacitorStorage.xml");
        }
        private static void absent(java.io.File f)throws Exception{
            try{android.system.Os.lstat(f.getPath());throw new java.io.IOException("P7_PRODUCT_AUTH_SIDEFILE");}
            catch(android.system.ErrnoException e){if(e.errno!=android.system.OsConstants.ENOENT)throw e;}
        }
        private static ProductAuthDiskPin capture(Context context)throws Exception{
            var f=file(context);absent(new java.io.File(f.getPath()+".bak"));absent(new java.io.File(f.getPath()+".new"));
            var stat=android.system.Os.lstat(f.getPath());
            if(!android.system.OsConstants.S_ISREG(stat.st_mode)||stat.st_nlink!=1||stat.st_size<=0)throw new java.io.IOException("P7_PRODUCT_AUTH_DISK_REFUSED");
            return new ProductAuthDiskPin(stat.st_dev,stat.st_ino,stat.st_size,stat.st_mtime,stat.st_ctime);
        }
        boolean current(Context context){
            try{return equals(capture(context));}catch(Exception refused){return false;}
        }
        static ProductAuthDiskPin read(Context context,String expected)throws Exception{return read(context,expected,null);}
        static ProductAuthDiskPin read(Context context,String expected,KanataP7PreviousVaultReplayProbe.ProductSlots vault)throws Exception{
            var pin=capture(context);var path=file(context);
            var fd=android.system.Os.open(path.getPath(),android.system.OsConstants.O_RDONLY|android.system.OsConstants.O_NOFOLLOW|android.system.OsConstants.O_CLOEXEC,0);
            try(var stream=new java.io.FileInputStream(fd)){
                var stat=android.system.Os.fstat(fd);
                if(pin.device!=stat.st_dev||pin.inode!=stat.st_ino||pin.size!=stat.st_size)
                    throw new java.io.IOException("P7_PRODUCT_AUTH_DISK_REFUSED");
                var parser=android.util.Xml.newPullParser();parser.setInput(stream,"UTF-8");
                if(parser.nextTag()!=org.xmlpull.v1.XmlPullParser.START_TAG||!"map".equals(parser.getName()))
                    throw new java.io.IOException("P7_PRODUCT_AUTH_DISK_REFUSED");
                boolean found=false,records=false,categories=false;
                for(int event=parser.next();event!=org.xmlpull.v1.XmlPullParser.END_DOCUMENT;event=parser.next()){
                    if(event!=org.xmlpull.v1.XmlPullParser.START_TAG||parser.getDepth()!=2)continue;
                    String key=parser.getAttributeValue(null,"name");
                    if(java.util.Set.of("my_master_password","my_master_password_verifier_target_v1","my_master_password_rotation_tx_v1").contains(key))
                        throw new java.io.IOException("P7_PRODUCT_AUTH_TRANSITION");
                    if(ACTIVE.equals(key)){
                        if(found||!"string".equals(parser.getName())||!expected.equals(parser.nextText()))throw new java.io.IOException("P7_PRODUCT_AUTH_DISK_REFUSED");
                        found=true;
                    }else if(vault!=null&&"my_password_vault_encrypted".equals(key)){
                        if(records||vault.records()==null||!"string".equals(parser.getName())||!vault.records().equals(parser.nextText()))throw new java.io.IOException("P7_PRODUCT_VAULT_DISK_REFUSED");
                        records=true;
                    }else if(vault!=null&&"my_password_vault_categories_encrypted".equals(key)){
                        if(categories||vault.categories()==null||!"string".equals(parser.getName())||!vault.categories().equals(parser.nextText()))throw new java.io.IOException("P7_PRODUCT_VAULT_DISK_REFUSED");
                        categories=true;
                    }
                }
                if(!found||!pin.current(context)||vault!=null&&(records!=(vault.records()!=null)||categories!=(vault.categories()!=null)))throw new java.io.IOException("P7_PRODUCT_AUTH_DISK_REFUSED");
            }finally{if(fd.valid())android.system.Os.close(fd);}
            return pin;
        }
    }

    private static VerifiedSlotObservation observeVerifiedSlotNative(Context context, char[] password) {
        try {
            var prefs = context.getSharedPreferences(KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP,
                    Context.MODE_PRIVATE);
            String before = stableSlot(prefs);
            if (!verifyValue(before, password) || !before.equals(stableSlot(prefs))) return null;
            return new VerifiedSlotObservation(prefs, slotDomain(context), fingerprint(before));
        } catch (Exception refused) {
            return null;
        }
    }

    private static KanataP7AuthSlotIdentity.Domain slotDomain(Context context) throws java.io.IOException {
        if (context == null || context.isDeviceProtectedStorage()) throw new java.io.IOException("P7_AUTH_SLOT_DOMAIN_INVALID");
        return new KanataP7AuthSlotIdentity.Domain(context.getPackageName(), context.getDataDir().getCanonicalPath(),
                KanataDurableWriterPlugin.CAPACITOR_STORAGE_GROUP, ACTIVE);
    }

    private static byte[] fingerprint(String value) throws java.security.NoSuchAlgorithmException {
        return MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }

    private static String stableSlot(SharedPreferences prefs) {
        // Read the active slot and the transition flags from the same in-process snapshot.
        return stableSlotFromSnapshot(prefs.getAll());
    }

    static String stableSlotFromSnapshot(java.util.Map<String, ?> snapshot) {
        if (snapshot == null || snapshot.containsKey("my_master_password")
                || snapshot.containsKey("my_master_password_verifier_target_v1")
                || snapshot.containsKey("my_master_password_rotation_tx_v1")) return null;
        Object active = snapshot.get(ACTIVE);
        return active instanceof String ? (String) active : null;
    }

    /** QA probe is deliberately bounded to 1024 UTF-16 units; this is not a product password limit. */
    static boolean isCanonicalNativeVerifier(String raw) {
        return raw != null && raw.length() <= 256 && CANONICAL.matcher(raw).matches();
    }

    static boolean verifyValue(String raw, char[] password) {
        if (raw == null || raw.length() > 256 || password == null || password.length < 4 || password.length > 1024) return false;
        var match = CANONICAL.matcher(raw);
        if (!match.matches()) return false;
        byte[] actual = null;
        byte[] expected = hex(match.group(2));
        try {
            actual = derive(password, hex(match.group(1)));
            return actual != null && MessageDigest.isEqual(expected, actual);
        } catch (Exception refused) {
            return false;
        } finally {
            Arrays.fill(expected, (byte) 0);
            if (actual != null) Arrays.fill(actual, (byte) 0);
        }
    }

    /** Generate the existing canonical verifier format for native AEAD candidate sealing only. */
    static String buildNativeCandidateVerifier(char[] password) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper() || password == null
                || password.length < 4 || password.length > 1024) {
            throw new java.io.IOException("P7_CANDIDATE_PASSWORD_INVALID");
        }
        byte[] salt = new byte[16];
        byte[] verifier = null;
        try {
            new java.security.SecureRandom().nextBytes(salt);
            verifier = derive(password, salt.clone());
            if (verifier == null || verifier.length != 32) throw new java.io.IOException("P7_CANDIDATE_VERIFIER_INVALID");
            return "{\"version\":1,\"algorithm\":\"PBKDF2-HMAC-SHA256\",\"iterations\":210000,\"salt\":\""
                    + lowerHex(salt) + "\",\"verifier\":\"" + lowerHex(verifier) + "\"}";
        } finally {
            Arrays.fill(salt, (byte) 0);
            if (verifier != null) Arrays.fill(verifier, (byte) 0);
        }
    }

    private static byte[] derive(char[] password, byte[] salt) throws Exception {
        char[] input = password.clone();
        for (int i = 0; i < input.length; i++) {
            if (Character.isHighSurrogate(input[i]) && i + 1 < input.length
                    && Character.isLowSurrogate(input[i + 1])) { i++; continue; }
            if (Character.isSurrogate(input[i])) input[i] = '\uFFFD';
        }
        PBEKeySpec spec = null;
        try {
            spec = new PBEKeySpec(input, salt, 210_000, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } finally {
            if (spec != null) spec.clearPassword();
            Arrays.fill(input, '\0');
            Arrays.fill(salt, (byte) 0);
        }
    }

    private static String lowerHex(byte[] value) {
        StringBuilder out = new StringBuilder(value.length * 2);
        for (byte b : value) {
            out.append(Character.forDigit((b >>> 4) & 15, 16));
            out.append(Character.forDigit(b & 15, 16));
        }
        return out.toString();
    }

    private static byte[] hex(String value) {
        byte[] result = new byte[value.length() / 2];
        for (int i = 0; i < result.length; i++) {
            result[i] = (byte) ((Character.digit(value.charAt(i * 2), 16) << 4)
                    | Character.digit(value.charAt(i * 2 + 1), 16));
        }
        return result;
    }
}
