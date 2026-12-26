package com.yubin.formyself;

import android.content.Context;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** App-owned canonical command catalog, independently compared to the signed
 * companion. Does not authorize legacy data access, restore, or a writer. */
final class KanataP7LegacyMigrationCatalogAsset {
    private static final String ASSET = "kanata-p7-legacy-migration-catalog.json";
    private static final int MAX = 512 * 1024;
    private KanataP7LegacyMigrationCatalogAsset() {}

    private static void need(boolean value) {
        if (!value) throw new IllegalStateException("P7_MIGRATION_CATALOG_ASSET_REFUSED");
    }

    private static byte[] read(Context context) throws Exception {
        try (InputStream in=context.getAssets().open(ASSET); ByteArrayOutputStream bytes=new ByteArrayOutputStream()) {
            byte[] buffer=new byte[8192];
            for(int n;(n=in.read(buffer))!=-1;){
                need(bytes.size()+n<=MAX);
                bytes.write(buffer,0,n);
            }
            need(bytes.size()>0);
            return bytes.toByteArray();
        }
    }

    static JSONObject ordinary(Context host,Context companion) throws Exception {
        KanataP7LegacyMigrationCandidate.requireAppOwnedMigration(host,companion);
        byte[] own=read(host);
        if(!KanataP7NativeChatPlugin.productBuild(host))need(java.security.MessageDigest.isEqual(own,read(companion)));
        var catalog=new JSONObject(new String(own,StandardCharsets.UTF_8));
        need(catalog.length()==3&&"p7-legacy-migration-catalog-v1".equals(catalog.getString("format")));
        var entries=catalog.getJSONObject("entries");var counts=catalog.getJSONObject("expectedCounts");
        need(entries.length()>0&&entries.length()<=4096&&counts.length()>0&&counts.length()<=128);
        for(var names=counts.keys();names.hasNext();){
            String name=names.next();
            Object value=counts.get(name);
            need(name.matches("[a-z_]{1,64}")&&value instanceof Number&&((Number)value).doubleValue()==0.0d);
        }
        return catalog;
    }
}
