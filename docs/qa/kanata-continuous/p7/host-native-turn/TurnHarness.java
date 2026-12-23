package com.yubin.formyself;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class TurnHarness {
    private static final BufferedReader in=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
    static String enc(Object value) {
        if(value==null)return "n";
        if(value instanceof Number)return "i"+value;
        return "s"+Base64.getEncoder().encodeToString(value.toString().getBytes(StandardCharsets.UTF_8));
    }
    static Object dec(String value) {
        return switch(value.charAt(0)) {
            case 'n' -> null;
            case 'i' -> Long.parseLong(value.substring(1));
            case 's' -> new String(Base64.getDecoder().decode(value.substring(1)),StandardCharsets.UTF_8);
            default -> throw new IllegalArgumentException();
        };
    }
    static String reply(String mode, KanataP7NativeTurnWrite.Statement statement, Object[] params) throws Exception {
        StringJoiner line=new StringJoiner("\t");
        line.add(mode).add(statement.name());
        for(Object value:params)line.add(enc(value));
        System.out.println(line);System.out.flush();
        String response=in.readLine();
        if(response==null || response.equals("E"))throw new IOException("store refused");
        return response;
    }
    public static void main(String[] args) throws Exception {
        var t = new KanataP7NativeTurnWrite.Turn(args[0], args[1], Long.parseLong(args[2]),args[3],args[4],args[5],
            Long.parseLong(args[6]),Boolean.parseBoolean(args[7]),args[7].equals("true")?null:"合成消息",
            args[7].equals("true")?null:"turn-"+args[5],args[7].equals("true")?0:Long.parseLong(args[8]),null,null,
            args[9].equals("-")?null:new KanataP7NativeTurnWrite.Deferred(args[9],3000,4000,false));
        try {
            var receipt=KanataP7NativeTurnWrite.save(new KanataP7NativeTurnWrite.Transaction() {
                public Map<String,Object> one(KanataP7NativeTurnWrite.Statement s,Object...params)throws Exception {
                    String response=reply("Q",s,params);
                    if(response.equals("N"))return null;
                    String[] data=response.split("\t",-1);
                    Map<String,Object> row=new HashMap<>();
                    for(int i=1;i<data.length;i+=2)row.put(data[i],dec(data[i+1]));
                    return row;
                }
                public int execute(KanataP7NativeTurnWrite.Statement s,Object...params)throws Exception {
                    return Integer.parseInt(reply("W",s,params));
                }
            },()->{System.out.println("G");System.out.flush();if(!"Y".equals(in.readLine()))throw new IOException("guard refused");},t);
            System.out.println("OK\t"+receipt.sourceId()+"\t"+receipt.pendingId());
        } catch(Exception refused) {
            System.out.println("REFUSED");
        }
    }
}
