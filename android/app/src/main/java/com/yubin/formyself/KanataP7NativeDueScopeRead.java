package com.yubin.formyself;

import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;

/** Signed rehearsal read-only cursor page, exactly the shared due-scope SQL.
 * No renderer time, owner, task, body or authorization token. */
final class KanataP7NativeDueScopeRead {
    static final String DUE_SCOPE_CATALOG="83ed5e02f5dfc4372ab557cf16f919245b2a9796e9584777d7e03477b6572023";
    private static final long MAX=9007199254740991L;
    private KanataP7NativeDueScopeRead(){}
    private static void need(boolean ok){if(!ok)throw new IllegalStateException("P7_NATIVE_DUE_SCOPE_REFUSED");}
    private static boolean id(String text,int max){
        return text!=null&&text.length()<=max&&text.matches("[A-Za-z0-9][A-Za-z0-9._:-]*");
    }
    record Scope(String worldId,String conversationId){
        Map<String,Object> wire(){return Map.of("worldId",worldId,"conversationId",conversationId);}
        @Override public String toString(){return "DueScope[redacted]";}
    }
    record Page(List<Scope> entries,Scope cursor){
        Map<String,Object> wire(){
            var data=new java.util.LinkedHashMap<String,Object>();
            var rows=new ArrayList<Map<String,Object>>();for(Scope scope:entries)rows.add(scope.wire());data.put("entries",List.copyOf(rows));
            if(cursor!=null)data.put("cursor",cursor.wire());
            return Map.copyOf(data);
        }
        @Override public String toString(){return "DueScopePage[redacted]";}
    }
    static Page list(SQLiteDatabase db,JSONObject catalog,KanataP7NativeTurnWrite.Guard guard,
                     KanataP7NativeChatCommand.Request request)throws Exception{
        need(db!=null&&db.isOpen()&&catalog!=null&&guard!=null&&request.kind()==KanataP7NativeChatCommand.Kind.LIST_DUE_DEFERRED_SCOPES);
        String world=request.worldId(),conversation=request.conversationId();long now=System.currentTimeMillis();
        need(now>=0&&now<=MAX&&(world==null&&conversation==null||id(world,128)&&id(conversation,128)));
        var entry=catalog.getJSONObject("statements").getJSONObject(DUE_SCOPE_CATALOG);
        String sql=entry.getString("sql");
        need("query".equals(entry.getString("mode"))&&"business".equals(entry.getString("phase"))&&entry.getInt("arity")==5
            &&DUE_SCOPE_CATALOG.equals(KanataDurableTxControl.sha256Hex(sql.getBytes(StandardCharsets.UTF_8))));
        var found=new ArrayList<Scope>();
        guard.check();
        String afterWorld=world==null?"":world,afterConversation=conversation==null?"":conversation;
        try(var rows=db.rawQuery(sql,new Object[]{now,now,afterWorld,afterWorld,afterConversation})){
            String previousWorld=afterWorld,previousConversation=afterConversation;
            while(rows.moveToNext()){
                guard.check();String w=rows.getString(0),c=rows.getString(1);
                need(id(w,128)&&id(c,128)&&found.size()<3
                    &&(w.compareTo(previousWorld)>0||w.equals(previousWorld)&&c.compareTo(previousConversation)>0));
                found.add(new Scope(w,c));previousWorld=w;previousConversation=c;
            }
        }
        guard.check();return new Page(List.copyOf(found.subList(0,Math.min(2,found.size()))),found.size()==3?found.get(1):null);
    }
}
