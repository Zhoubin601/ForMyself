package com.yubin.formyself;

import java.util.Arrays;

/** One-use confirmation of native borrowed characters. No storage authority. */
final class KanataP7NativeEnrollmentConsent implements AutoCloseable {
    private char[] first;
    private boolean closed;
    private static boolean valid(char[] value){return value!=null&&value.length>=4&&value.length<=1024;}
    synchronized boolean begin(char[] borrowed){
        if(closed||first!=null||!valid(borrowed)){close();return false;}
        first=borrowed.clone();return true;
    }
    synchronized char[] confirm(char[] borrowed){
        if(closed||first==null||!valid(borrowed)){close();return null;}
        int difference=first.length^borrowed.length;
        for(int i=0;i<Math.max(first.length,borrowed.length);i++){
            char a=i<first.length?first[i]:0,b=i<borrowed.length?borrowed[i]:0;difference|=a^b;
        }
        char[] result=difference==0?first.clone():null;
        close();return result;
    }
    @Override public synchronized void close(){
        closed=true;if(first!=null){Arrays.fill(first,'\0');first=null;}
    }
}
