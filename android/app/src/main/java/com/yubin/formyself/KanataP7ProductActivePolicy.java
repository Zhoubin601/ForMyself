package com.yubin.formyself;

/** Application-owned P7 integration identity. Deliberately distinct from
 * signed fixture authorization and from the public release switch. */
final class KanataP7ProductActivePolicy {
    private KanataP7ProductActivePolicy(){}
    static boolean candidate(boolean debug,boolean integration,boolean m2,boolean p7,boolean rehearsal,String pkg){
        return debug&&integration&&!m2&&!p7&&!rehearsal&&"com.yubin.formyself".equals(pkg);
    }
    static boolean ready(boolean initialized,boolean blocked,String action,String reason,String headState){
        return initialized&&!blocked&&"READY".equals(action)&&"FINALIZED".equals(reason)&&"FINALIZED".equals(headState);
    }
}
