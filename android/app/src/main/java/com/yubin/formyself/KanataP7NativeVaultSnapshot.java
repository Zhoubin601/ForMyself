package com.yubin.formyself;

import android.util.Base64;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Separate native vault snapshot codec. No file I/O or authorization here.
 * The durable caller binds the immutable ciphertext revision to a verified
 * installation, Auth revision and slot, and must wipe borrowed plaintext.
 * The bounded rehearsal frame is not a production vault capacity assertion. */
final class KanataP7NativeVaultSnapshot {
    private static final byte[] MAGIC="P7VAULT1".getBytes(StandardCharsets.US_ASCII);
    private static final int SALT=16,NONCE=12,TAG=16,HEADER=MAGIC.length+SALT+NONCE;
    static final int MAX_PLAINTEXT_BYTES=64*1024;
    static final int MAX_FRAME_BYTES=HEADER+MAX_PLAINTEXT_BYTES+TAG;
    private KanataP7NativeVaultSnapshot(){}

    record Scope(String installation,String authRevision,String slot){
        Scope{
            KanataP7CredentialEpochRef.requireContext(installation,1,slot);
            if(authRevision==null||!authRevision.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("P7_VAULT_SCOPE");
        }
        byte[] aad(){
            return ("ForMyself/P7/NativeVaultSnapshot/v1\n"+installation+"\n"+authRevision+"\n"+slot)
                    .getBytes(StandardCharsets.US_ASCII);
        }
    }

    // Canonical native editing model aligned with passwordVaultRecords.js.
    // No legacy field guessing or ID regeneration: conversion of existing
    // legacy archives is a separate migration and must preserve their data.
    static final String DEFAULT_CATEGORY="未分类";
    enum EditKind { ADD_RECORD, UPDATE_RECORD, DELETE_RECORD, TOGGLE_FAVORITE, ADD_CATEGORY, DELETE_CATEGORY }
    record Edit(EditKind kind,String subject,JSONObject record) {}

    private static String string(JSONObject object,String key)throws Exception{
        if(!(object.opt(key) instanceof String value))throw invalid();
        return value;
    }

    private static boolean edgeWhitespace(char c){
        return Character.isWhitespace(c)||Character.isSpaceChar(c)||c=='\ufeff';
    }

    private static boolean trimmedNonempty(String value){
        return !value.isEmpty()&&!edgeWhitespace(value.charAt(0))&&!edgeWhitespace(value.charAt(value.length()-1));
    }

    private static String category(Object value)throws Exception{
        if(!(value instanceof String name)||!trimmedNonempty(name)||name.length()>20)throw invalid();
        return name;
    }

    private static String validateRecord(JSONObject record,Set<String> categories)throws Exception{
        if(record.length()!=7)throw invalid();
        String id=string(record,"id"),name=string(record,"appName");
        if(id.isEmpty()||!trimmedNonempty(name))throw invalid();
        string(record,"account");string(record,"password");
        if(!categories.contains(category(record.opt("category")))||!(record.opt("favorite") instanceof Boolean)
                ||!(record.opt("extraFields") instanceof JSONArray fields))throw invalid();
        for(int i=0;i<fields.length();i++){
            if(!(fields.get(i) instanceof JSONObject field)||field.length()!=2)throw invalid();
            string(field,"fieldName");string(field,"fieldValue");
        }
        return id;
    }

    private static JSONObject parsePlain(byte[] plain)throws Exception{
        if(plain==null||plain.length==0||plain.length>MAX_PLAINTEXT_BYTES)throw invalid();
        var tokener=new JSONTokener(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(plain)).toString());
        if(!(tokener.nextValue() instanceof JSONObject body)||tokener.nextClean()!=0)throw invalid();
        validateDocument(body);
        return body;
    }

    private static void validateDocument(JSONObject body)throws Exception{
        if(body.length()!=2||!(body.opt("records") instanceof JSONArray records)
                ||!(body.opt("categories") instanceof JSONArray categories)||categories.length()==0
                ||!DEFAULT_CATEGORY.equals(categories.get(categories.length()-1)))throw invalid();
        var names=new HashSet<String>();
        for(int i=0;i<categories.length();i++)if(!names.add(category(categories.get(i))))throw invalid();
        var ids=new HashSet<String>();
        for(int i=0;i<records.length();i++){
            if(!(records.get(i) instanceof JSONObject record)||!ids.add(validateRecord(record,names)))throw invalid();
        }
    }

    static void validatePlain(byte[] plain)throws Exception{parsePlain(plain);}

    private static int recordIndex(JSONArray records,String id)throws Exception{
        for(int i=0;i<records.length();i++)if(id.equals(string(records.getJSONObject(i),"id")))return i;
        return -1;
    }

    private static int categoryIndex(JSONArray categories,String name)throws Exception{
        for(int i=0;i<categories.length();i++)if(name.equals(categories.get(i)))return i;
        return -1;
    }

    // No storage or permission here. The durable native caller must decrypt
    // the exact CAS base under its lock, apply the full batch, seal and publish.
    // Invalid changes throw before any state is written and don't expose secrets.
    static byte[] applyEdits(byte[] prior,List<Edit> edits)throws Exception{
        if(edits==null||edits.isEmpty()||edits.size()>32)throw invalid();
        var body=parsePlain(prior);
        var records=body.getJSONArray("records");
        var categories=body.getJSONArray("categories");
        for(var edit:edits){
            if(edit==null||edit.kind==null||edit.subject==null||edit.subject.isEmpty())throw invalid();
            int index=recordIndex(records,edit.subject);
            switch(edit.kind){
                case ADD_RECORD,UPDATE_RECORD -> {
                    if(edit.record==null||(edit.kind==EditKind.ADD_RECORD?index!=-1:index<0))throw invalid();
                    var copy=new JSONObject(edit.record.toString());
                    if(!edit.subject.equals(string(copy,"id")))throw invalid();
                    if(index<0)records.put(copy);else records.put(index,copy);
                }
                case DELETE_RECORD -> {
                    if(edit.record!=null||index<0)throw invalid();
                    records.remove(index);
                }
                case TOGGLE_FAVORITE -> {
                    if(edit.record!=null||index<0)throw invalid();
                    var record=records.getJSONObject(index);
                    record.put("favorite",!record.getBoolean("favorite"));
                }
                case ADD_CATEGORY -> {
                    String name=category(edit.subject);
                    if(edit.record!=null||categoryIndex(categories,name)>=0)throw invalid();
                    categories.put(categories.length()-1,name).put(DEFAULT_CATEGORY);
                }
                case DELETE_CATEGORY -> {
                    String name=category(edit.subject);
                    int found=categoryIndex(categories,name);
                    if(edit.record!=null||found<0||DEFAULT_CATEGORY.equals(name))throw invalid();
                    for(int i=0;i<records.length();i++)
                        if(name.equals(string(records.getJSONObject(i),"category")))throw invalid();
                    categories.remove(found);
                }
            }
            validateDocument(body);
        }
        byte[] result=body.toString().getBytes(StandardCharsets.UTF_8);
        boolean accepted=false;
        try{validatePlain(result);accepted=true;return result;}
        finally{if(!accepted)wipe(result);}
    }

    static byte[] seal(Scope scope,char[] password,byte[] plain)throws Exception{
        validatePlain(plain);
        if(password==null||password.length<4||password.length>1024)throw invalid();
        byte[] salt=new byte[SALT],nonce=new byte[NONCE],key=null,ciphertext=null;
        var random=new SecureRandom();random.nextBytes(salt);random.nextBytes(nonce);
        try{
            key=KanataP7NativeCredentialKdf.deriveVault(password,Base64.encodeToString(salt,Base64.NO_WRAP));
            var cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
            cipher.updateAAD(scope.aad());
            ciphertext=cipher.doFinal(plain);
            return ByteBuffer.allocate(HEADER+ciphertext.length).put(MAGIC).put(salt).put(nonce).put(ciphertext).array();
        }finally{wipe(key);wipe(ciphertext);wipe(salt);wipe(nonce);}
    }

    static byte[] open(Scope scope,char[] password,byte[] frame)throws Exception{
        if(password==null||password.length<4||password.length>1024||frame==null
                ||frame.length<=HEADER+TAG||frame.length>MAX_FRAME_BYTES)throw invalid();
        for(int i=0;i<MAGIC.length;i++)if(frame[i]!=MAGIC[i])throw invalid();
        byte[] salt=Arrays.copyOfRange(frame,MAGIC.length,MAGIC.length+SALT),
                nonce=Arrays.copyOfRange(frame,MAGIC.length+SALT,HEADER),key=null,plain=null;
        boolean transferred=false;
        try{
            key=KanataP7NativeCredentialKdf.deriveVault(password,Base64.encodeToString(salt,Base64.NO_WRAP));
            var cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
            cipher.updateAAD(scope.aad());
            plain=cipher.doFinal(frame,HEADER,frame.length-HEADER);
            validatePlain(plain);transferred=true;return plain;
        }finally{wipe(key);wipe(salt);wipe(nonce);if(!transferred)wipe(plain);}
    }

    private static IOException invalid(){return new IOException("P7_VAULT_SNAPSHOT_INVALID");}
    static void wipe(byte[] value){if(value!=null)Arrays.fill(value,(byte)0);}
}
