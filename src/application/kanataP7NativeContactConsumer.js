// @ts-check
// Signed foreground-only consumer. Native owns actual due time, authorization,
// attempt and notification admission. One world per tick, no renderer clock
// or cached owner, no auto-auth and no automatic ambiguous write replay.
/** @param {{execute:(moduleId:string,command:any)=>Promise<any>}} options */
export function createKanataP7NativeContactConsumer({execute}){
  /** @type {string|null} */
  let cursor=null
  /** @type {string[]} */
  let remaining=[]
  let generation=0,running=false
  return{
    reset(){generation++;cursor=null;remaining=[]},
    /** @param {{current:()=>boolean}} owner */
    async run({current}){
      if(running||!current())return null
      running=true
      const own=generation
      const live=()=>{if(own!==generation||!current())throw Error('P7_NATIVE_CONTACT_OWNER_CHANGED')}
      try{
        live()
        if(!remaining.length){
          const page=await execute('chat',{type:'listWorlds',...(cursor&&{cursor})})
          live()
          if(!Array.isArray(page.entries)||page.entries.length>50)throw Error('P7_NATIVE_CONTACT_SCOPE_REFUSED')
          const ids=page.entries.map((/** @type {{id:string}} */ row)=>row.id)
          if(ids.some((/** @type {string} */ id)=>!/^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$/.test(id))||new Set(ids).size!==ids.length
            ||cursor!==null&&ids.includes(cursor)||page.cursor!==undefined&&(ids.length!==50||page.cursor!==ids.at(-1)))throw Error('P7_NATIVE_CONTACT_SCOPE_REFUSED')
          cursor=page.cursor??null
          remaining=ids
        }
        const worldId=remaining.shift()
        if(!worldId)return null
        live()
        const receipt=await execute('chat',{type:'runActualOrganizer',kind:'contact',worldId})
        live()
        if(receipt.worldId!==worldId||!['waiting','not-needed','completed','failed'].includes(receipt.status)
          ||receipt.resultCount!==(receipt.status==='completed'?1:0))throw Error('P7_NATIVE_CONTACT_SCOPE_REFUSED')
        return receipt
      }catch(error){
        // Caller locks native session after ambiguous outcome; reset the
        // read cursor, never retry this world within the failed operation.
        if(own===generation){cursor=null;remaining=[]}
        throw error
      }finally{running=false}
    },
  }
}
