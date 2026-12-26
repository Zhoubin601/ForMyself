// @ts-check
/** @typedef {ReturnType<typeof import('./kanataSqliteCandidate.js').createKanataSqliteCandidate>} Candidate */
/** An automatic foreground consumer is owned by a single already-open session.
 * It never unlocks a module or uses a second database/provider.
 * @param {{candidate:Pick<Candidate,'withDomains'>,runtime:ReturnType<Candidate['createAutonomyRuntime']>,deferred?:{run:()=>Promise<void>,dispose:()=>void},assertCurrent:()=>void,onError?:()=>void}} options */
export function createKanataSqliteActivityConsumer({candidate,runtime,deferred,assertCurrent,onError}) {
  let cursor='',closed=false,busy=false
  const guard=()=>{
    if(closed)throw Error('KANATA_ACTIVITY_SESSION_RELEASED')
    assertCurrent()
  }
  return {
    async tick() {
      if(closed||busy)return
      busy=true
      try{
        guard()
        try{await deferred?.run()}catch{guard();onError?.()}
        guard()
        const page=await candidate.withDomains({assertOwner:guard},domains=>domains.autonomy.activeWorldsPage(cursor))
        guard()
        cursor=page.cursor??''
        for(const entry of page.entries){
          guard()
          try{
            const world=runtime.select(entry.id)
            const config=await world.readConfig(guard)
            guard()
            if(config.world.archived)continue
            if(config.world.autonomyEnabled){
              try {
                await world.advance(guard)
                guard()
                // The authoritative plan repeats policy/resource validation.
                await world.runSocial(guard)
              }catch{
                guard()
                onError?.()
              }
              guard()
            }
            if(config.world.proactiveEnabled)await world.runContact(guard)
            guard()
          }catch{
            guard()
            onError?.()
          }
        }
      }finally{busy=false}
    },
    dispose(){
      if(closed)return
      closed=true
      deferred?.dispose()
      runtime.dispose()
    },
  }
}
