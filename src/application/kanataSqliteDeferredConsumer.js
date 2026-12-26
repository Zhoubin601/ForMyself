// @ts-check
/** @typedef {ReturnType<typeof import('./kanataSqliteCandidate.js').createKanataSqliteCandidate>} Candidate */
/** @typedef {ReturnType<typeof import('./kanataSqliteChatRuntime.js').createKanataSqliteChatRuntime>} Chat */
/** @param {{candidate:Pick<Candidate,'withRepositories'>,chat:Pick<Chat,'runDueFor'>,assertCurrent:()=>void,onError?:()=>void,clock?:()=>number}} options */
export function createKanataSqliteDeferredConsumer({candidate,chat,assertCurrent,onError,clock=Date.now}){
  /** @type {import('../features/chat/storage/sqlite/kanataRepositoryTypes').KanataMessageScope|null} */
  let cursor=null
  let closed=false,busy=false
  const abort=new AbortController()
  const guard=()=>{
    if(closed)throw Error('KANATA_ACTIVITY_SESSION_RELEASED')
    assertCurrent()
  }
  return {
    async run(){
      if(closed||busy)return
      busy=true
      try{
        guard()
        const page=await candidate.withRepositories({assertOwner:guard},(_messages,_conversations,deferred)=>deferred.dueScopesPage(clock(),cursor))
        guard();cursor=page.cursor
        for(const scope of page.entries){
          guard()
          try{await chat.runDueFor(scope,guard,abort.signal)}catch{guard();onError?.()}
          guard()
        }
      }finally{busy=false}
    },
    dispose(){closed=true;abort.abort()},
  }
}
