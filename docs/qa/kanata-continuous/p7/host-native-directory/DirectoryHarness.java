package com.yubin.formyself;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
final class DirectoryHarness {
    private static final BufferedReader in=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
    private static String enc(Object value){return value==null?"n":value instanceof Number?"i"+value:"s"+Base64.getEncoder().encodeToString(value.toString().getBytes(StandardCharsets.UTF_8));}
    private static Object dec(String value){return value.equals("n")?null:value.startsWith("i")?Long.parseLong(value.substring(1)):new String(Base64.getDecoder().decode(value.substring(1)),StandardCharsets.UTF_8);}
    private static String call(String mode,KanataP7NativeDirectoryEdit.Statement s,Object...args)throws Exception{
        var line=new StringJoiner("\t");line.add(mode).add(s.name());
        for(Object arg:args)line.add(enc(arg));
        System.out.println(line);System.out.flush();
        String answer=in.readLine();if(answer==null||answer.equals("E"))throw new IOException("store refused");return answer;
    }
    public static void main(String[] args){
        try{
            var tx=new KanataP7NativeDirectoryEdit.Transaction(){
                public Map<String,Object> one(KanataP7NativeDirectoryEdit.Statement s,Object...p)throws Exception{
                    String answer=call("Q",s,p);if(answer.equals("N"))return null;
                    String[] parts=answer.split("\t",-1);var row=new HashMap<String,Object>();
                    for(int i=1;i<parts.length;i+=2)row.put(parts[i],dec(parts[i+1]));return row;
                }
                public int execute(KanataP7NativeDirectoryEdit.Statement s,Object...p)throws Exception{return Integer.parseInt(call("W",s,p));}
            };
            KanataP7NativeDirectoryEdit.Guard guard=()->{System.out.println("G");System.out.flush();if(!"Y".equals(in.readLine()))throw new IOException("revoked");};
            var result=args[0].equals("GROUP")?KanataP7NativeDirectoryEdit.createGroup(tx,guard,args[1],args[4],java.util.Arrays.asList(args).subList(5,args.length),args[2]):args[0].equals("ATTACH")?KanataP7NativeDirectoryEdit.attachCard(tx,guard,args[1],args[2],args[4],args[5],args[6]):args[0].equals("CREATE")?KanataP7NativeDirectoryEdit.createWorld(tx,guard,args[1],args[2],args[4],"UTC",Long.parseLong(args[3])):
                KanataP7NativeDirectoryEdit.rename(tx,guard,new KanataP7NativeDirectoryEdit.Request(KanataP7NativeDirectoryEdit.Kind.valueOf(args[0]),args[1],
                    args[2].equals("-")?null:args[2],Long.parseLong(args[3]),args[4]));
            System.out.println("OK\t"+result.revision());
        }catch(Exception refused){System.out.println("REFUSED");}
    }
}
