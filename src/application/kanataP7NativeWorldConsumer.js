// @ts-check
// Shared signed foreground-only world cursor. Owns no native authorization or
// scheduling time; processes at most one world per invocation, cancels on
// owner/foreground generation loss, and never retries an uncertain mutation.
/** @param {{execute:(moduleId:string,command:any)=>Promise<any>,command:(worldId:string)=>any,verify:(worldId:string,receipt:any)=>boolean,code:string}} options */
export function createKanataP7NativeWorldConsumer({execute,command,verify,code}){
  /** @type {string|null} */
  let cursor=null
  /** @type {string[]} */
  let remaining=[]
  let generation=0,running=false
  const denied=()=>Error(code+'_SCOPE_REFUSED')
  return{
    reset(){generation++;cursor=null;remaining=[]},
    /** @param {{current:()=>boolean}} owner */
    async run({current}){
      if(running||!current())return null
      running=true
      const own=generation
      const live=()=>{if(own!==generation||!current())throw Error(code+'_OWNER_CHANGED')}
      try{
        live()
        if(!remaining.length){
          const page=await execute('chat',{type:'listWorlds',...(cursor&&{cursor})})
          live()
          if(!Array.isArray(page.entries)||page.entries.length>50)throw denied()
          const ids=page.entries.map((/** @type {{id:string}} */ row)=>row.id)
          if(ids.some((/** @type {string} */ id)=>!/^[A-Za-z0-9][A-Za-z0-9._:-]{0,127}$/.test(id))||new Set(ids).size!==ids.length
            ||cursor!==null&&ids.includes(cursor)||page.cursor!==undefined&&(ids.length!==50||page.cursor!==ids.at(-1)))throw denied()
          cursor=page.cursor??null
          remaining=ids
        }
        const worldId=remaining.shift()
        if(!worldId)return null
        live()
        const receipt=await execute('chat',command(worldId))
        live()
        if(!verify(worldId,receipt))throw denied()
        return receipt
      }catch(error){
        if(own===generation){cursor=null;remaining=[]}
        throw error
      }finally{running=false}
    },
  }
}
