package com.yubin.formyself;

import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Binds the native-only directory mutation to the fixed packaged SQL catalog.
 * Caller opens, fences, and commits the actual encrypted transaction. */
final class KanataP7NativeDirectorySqlTransaction {
    private KanataP7NativeDirectorySqlTransaction(){}
    static KanataP7NativeDirectoryEdit.Transaction bind(SQLiteDatabase db,JSONObject catalog){
        if(db==null||catalog==null||!db.isOpen()||db.isReadOnly()||!db.inTransaction())throw denied();
        Thread owner=Thread.currentThread();
        return new KanataP7NativeDirectoryEdit.Transaction(){
            private String checked(KanataP7NativeDirectoryEdit.Statement s,boolean write,Object[] args)throws Exception{
                if(Thread.currentThread()!=owner||!db.isOpen()||db.isReadOnly()||!db.inTransaction()
                        ||s==null||s.write!=write||s.arity!=args.length)throw denied();
                var digest=MessageDigest.getInstance("SHA-256").digest(s.sql.getBytes(StandardCharsets.UTF_8));
                var hex=new StringBuilder();
                for(byte b:digest)hex.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
                String hash=hex.toString();
                var entry=catalog.getJSONObject("statements").getJSONObject(hash);
                if(!"business".equals(entry.getString("phase"))||!(write?"write":"query").equals(entry.getString("mode"))
                        ||!s.sql.equals(entry.getString("sql"))||s.arity!=entry.getInt("arity"))throw denied();
                return s.sql;
            }
            @Override public Map<String,Object> one(KanataP7NativeDirectoryEdit.Statement s,Object... args)throws Exception{
                try(var rows=db.rawQuery(checked(s,false,args),args)){
                    if(!rows.moveToFirst())return null;
                    var entry=Map.<String,Object>of("id",rows.getString(0),"title",rows.getString(1),"revision",rows.getLong(2));
                    if(rows.moveToNext())throw denied();
                    return entry;
                }
            }
            @Override public int execute(KanataP7NativeDirectoryEdit.Statement s,Object... args)throws Exception{
                try(var stmt=db.compileStatement(checked(s,true,args))){
                    for(int i=0;i<args.length;i++){
                        if(args[i] instanceof String value)stmt.bindString(i+1,value);
                        else if(args[i] instanceof Long value)stmt.bindLong(i+1,value);
                        else throw denied();
                    }
                    return stmt.executeUpdateDelete();
                }
            }
        };
    }
    private static IllegalStateException denied(){return new IllegalStateException("P7_NATIVE_DIRECTORY_CATALOG_REFUSED");}
}
