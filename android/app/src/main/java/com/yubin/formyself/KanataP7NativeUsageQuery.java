package com.yubin.formyself;

import android.database.Cursor;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import org.json.JSONObject;
import java.util.Map;
import java.util.ArrayList;
import java.util.LinkedHashMap;

/** Signed native session read-only accounting over the exact owner's
 * existing SQLite records, including archived worlds. No per-attempt
 * identities, model names, timestamps, error strings or prompts cross the
 * bridge. The shared JS reducer owns the frozen monetary estimate. */
final class KanataP7NativeUsageQuery {
    static final String PRICE_VERSION = "deepseek-cny-20261028-range-v1";
    static final String OWNER = "SELECT user_id FROM dataset_metadata WHERE singleton=1";
    static final String OWNER_MISMATCH = "SELECT 1 FROM usage_events u\n  LEFT JOIN worlds w ON w.id=u.world_id LEFT JOIN world_identities i ON i.world_id=w.id AND i.id=w.identity_id\n  WHERE i.user_id IS NULL OR i.user_id<>? LIMIT 1";
    static final String GROUPS = "WITH scoped AS (\n  SELECT coalesce(purpose,'legacy') AS purpose,status,\n    CASE WHEN official_provider=1 AND model IN ('deepseek-flash','deepseek-v4-flash','deepseek-v4-flash-vision-exp') THEN 'flash' WHEN official_provider=1 AND model IN ('deepseek-v4-pro') THEN 'pro' ELSE 'unpriced' END AS tier,\n    prompt_tokens IS NOT NULL AS measured,cache_hit_tokens IS NOT NULL AS cache_known,\n    coalesce(prompt_tokens,estimated_input_tokens) AS input_count,\n    coalesce(completion_tokens,estimated_output_tokens) AS output_count,cache_hit_tokens\n  FROM usage_events\n)\nSELECT purpose,status,tier,measured,cache_known,count(*) AS count,\n  sum(input_count) AS input_count,sum(output_count) AS output_count,sum(cache_hit_tokens) AS cache_hits\nFROM scoped GROUP BY purpose,status,tier,measured,cache_known\nORDER BY purpose,status,tier,measured,cache_known LIMIT ? OFFSET ?";
    private static final int MAX_GROUPS=7*3*3*2*2;
    private static final long MAX_INTEGER=9_007_199_254_740_991L;
    private static final java.util.Set<String> PURPOSES=java.util.Set.of("chat","memory","summary","world","proactive","life","legacy");
    private static final java.util.Set<String> STATUSES=java.util.Set.of("pending","succeeded","failed");
    private static final java.util.Set<String> TIERS=java.util.Set.of("flash","pro","unpriced");
    private KanataP7NativeUsageQuery(){}
    private static IllegalStateException refused(){return new IllegalStateException("P7_NATIVE_USAGE_QUERY_REFUSED");}
    private static void requireQuery(JSONObject catalog,String sql,int arity)throws Exception{
        byte[] bytes=java.security.MessageDigest.getInstance("SHA-256").digest(sql.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var hex=new StringBuilder();for(byte b:bytes)hex.append(Character.forDigit((b>>>4)&15,16)).append(Character.forDigit(b&15,16));
        var item=catalog.getJSONObject("statements").getJSONObject(hex.toString());
        if(!"business".equals(item.getString("phase"))||!"query".equals(item.getString("mode"))
                ||!sql.equals(item.getString("sql"))||item.getInt("arity")!=arity)throw refused();
    }
    private static long number(Cursor rows,String column,long minimum){
        int at=rows.getColumnIndexOrThrow(column);
        if(rows.isNull(at)||rows.getType(at)!=Cursor.FIELD_TYPE_INTEGER)throw refused();
        long n=rows.getLong(at);if(n<minimum||n>MAX_INTEGER)throw refused();return n;
    }
    private static boolean flag(Cursor rows,String column){
        long n=number(rows,column,0);if(n>1)throw refused();return n==1;
    }
    private static String member(Cursor rows,String column,java.util.Set<String> choices){
        String item=rows.getString(rows.getColumnIndexOrThrow(column));
        if(item==null||!choices.contains(item))throw refused();return item;
    }
    static Map<String,Object> read(SQLiteDatabase db,JSONObject catalog,KanataP7NativeChatCommand.Request request)throws Exception{
        if(db==null||!db.isOpen()||!db.isReadOnly()||db.inTransaction()||request==null
            ||request.kind()!=KanataP7NativeChatCommand.Kind.INSPECT_USAGE_TOTALS)throw refused();
        requireQuery(catalog,OWNER,0);requireQuery(catalog,OWNER_MISMATCH,1);requireQuery(catalog,GROUPS,2);
        String owner;
        try(var rows=db.rawQuery(OWNER,new Object[0])){
            if(!rows.moveToFirst())throw refused();owner=rows.getString(0);
            if(owner==null||!owner.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,199}")||rows.moveToNext())throw refused();
        }
        try(var rows=db.rawQuery(OWNER_MISMATCH,new Object[]{owner})){if(rows.moveToFirst())throw refused();}
        var groups=new ArrayList<Map<String,Object>>();var seen=new java.util.HashSet<String>();
        try(var rows=db.rawQuery(GROUPS,new Object[]{MAX_GROUPS+1,0})){
            while(rows.moveToNext()){
                if(groups.size()>=MAX_GROUPS)throw refused();
                String purpose=member(rows,"purpose",PURPOSES),status=member(rows,"status",STATUSES),tier=member(rows,"tier",TIERS);
                boolean measured=flag(rows,"measured"),cacheKnown=flag(rows,"cache_known");
                long count=number(rows,"count",1),input=number(rows,"input_count",0),output=number(rows,"output_count",0);
                Long cacheHits=cacheKnown?number(rows,"cache_hits",0):null;
                if(cacheKnown&&(!measured||cacheHits>input)||!cacheKnown&&!rows.isNull(rows.getColumnIndexOrThrow("cache_hits"))
                        ||!seen.add(purpose+":"+status+":"+tier+":"+measured+":"+cacheKnown))throw refused();
                var group=new LinkedHashMap<String,Object>();
                group.put("purpose",purpose);group.put("status",status);group.put("tier",tier);group.put("measured",measured);
                group.put("count",count);group.put("input",input);group.put("output",output);group.put("cacheHits",cacheHits);
                groups.add(java.util.Collections.unmodifiableMap(group));
            }
        }
        return Map.of("state","OK","data",Map.of("priceVersion",PRICE_VERSION,"groups",java.util.List.copyOf(groups)));
    }
}
