import {describe,it,expect,vi,afterEach} from 'vitest'
import {reactive} from 'vue'
import {createKanataActivityLifecycle} from '../src/application/kanataActivityLifecycle.js'
const pending=[]
afterEach(()=>{pending.splice(0).forEach(l=>l.dispose());vi.useRealTimers()})
function fixture(){
  const auth=reactive({sessionRevision:0,isLocked:false}),access=reactive({status:{chat:'ready'}}),settings=reactive({warmHomeEnabled:true})
  const world={advance:vi.fn(async()=>{}),dispose:vi.fn()},social={run:vi.fn(async()=>{}),dispose:vi.fn()},contact={run:vi.fn(async()=>{}),dispose:vi.fn()}
  const runtime={snapshot:{worlds:[{id:'a',autonomyEnabled:true},{id:'b',proactiveEnabled:true},{id:'c',autonomyEnabled:true}]},world,social,contact}
  const load=vi.fn(async()=>runtime),onError=vi.fn(),lifecycle=createKanataActivityLifecycle({auth,access,settings,load,onError,visible:()=>true});pending.push(lifecycle)
  return{auth,access,settings,world,social,contact,runtime,load,onError,lifecycle}
}
describe('P6 lazy foreground lifecycle participant',()=>{
  it('never resolves protected data while chat is locked or unloaded',async()=>{
    const f=fixture();f.access.status.chat='idle';await f.lifecycle.initialize();expect(f.load).not.toHaveBeenCalled()
    f.access.status.chat='ready';f.auth.isLocked=true;await f.lifecycle.resume();expect(f.load).not.toHaveBeenCalled()
  })
  it('processes two worlds at most and rotates fairly across later resumes',async()=>{
    const f=fixture();await f.lifecycle.initialize()
    expect(f.world.advance.mock.calls.map(c=>c[0])).toEqual(['a']);expect(f.contact.run.mock.calls.map(c=>c[0])).toEqual(['a','b'])
    await f.lifecycle.resume();expect(f.world.advance.mock.calls.map(c=>c[0])).toEqual(['a','c','a'])
  })
  it('background flush disposes AI owners and suppresses timer work until resume',async()=>{
    vi.useFakeTimers();const f=fixture();await f.lifecycle.initialize();const cleanup=f.lifecycle.subscribe();f.lifecycle.flush()
    expect(f.social.dispose).toHaveBeenCalled();await vi.advanceTimersByTimeAsync(90000);expect(f.load).toHaveBeenCalledTimes(1)
    await f.lifecycle.resume();expect(f.load).toHaveBeenCalledTimes(2);cleanup()
  })
  it('a failing world does not starve an independent world',async()=>{
    const f=fixture();f.world.advance.mockRejectedValueOnce(Error('synthetic'))
    await f.lifecycle.initialize();expect(f.onError).toHaveBeenCalledWith('KANATA_ACTIVITY_FAILED');expect(f.contact.run).toHaveBeenCalledWith('b')
  })
  it('late lazy imports are released after a background transition',async()=>{
    const f=fixture();let finish
    f.load.mockImplementationOnce(()=>new Promise(resolve=>{finish=resolve}))
    const task=f.lifecycle.initialize();f.lifecycle.flush();finish(f.runtime);await task
    expect(f.world.advance).not.toHaveBeenCalled();expect(f.world.dispose).toHaveBeenCalled()
  })
})

describe('P7 exact protected SQLite foreground scheduling',()=>{
  it('uses current loaded binding only, never prompts or falls back, disposes on lock and restore',async()=>{
    vi.useFakeTimers()
    const {KANATA_P7_QA_PACKAGE_ID}=await import('../src/platform/runtime/kanataEntryIdentity.js')
    const {restoreState}=await import('../src/platform/storage/restoreState.js')
    const auth=reactive({sessionRevision:1,isLocked:false})
    const tick=vi.fn(async()=>{}),dispose=vi.fn(),createActivityConsumer=vi.fn(()=>({tick,dispose}))
    const store={isDataLoaded:true,bindings:{createActivityConsumer}}
    const getRuntimeStore=vi.fn(async()=>store)
    const access=reactive({status:{chat:'ready'},authenticated:true,getRuntimeStore})
    const identity={status:'p7-unavailable',platform:'android',packageId:KANATA_P7_QA_PACKAGE_ID,isP7Qa:true}
    const resolveIdentity=vi.fn(async()=>identity)
    const l=createKanataActivityLifecycle({auth,access,settings:{},resolveIdentity,visible:()=>true})
    pending.push(l);l.subscribe()
    await l.initialize();expect(tick).toHaveBeenCalledTimes(1)
    await l.resume();expect(tick).toHaveBeenCalledTimes(2);expect(createActivityConsumer).toHaveBeenCalledTimes(1)
    auth.isLocked=true
    expect(dispose).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(30000);expect(tick).toHaveBeenCalledTimes(2)
    auth.isLocked=false
    await vi.advanceTimersByTimeAsync(30000)
    expect(createActivityConsumer).toHaveBeenCalledTimes(2)
    restoreState.busy=true
    try{
      expect(dispose).toHaveBeenCalledTimes(2)
      const n=tick.mock.calls.length
      await vi.advanceTimersByTimeAsync(30000);expect(tick).toHaveBeenCalledTimes(n)
    }finally{restoreState.busy=false;l.dispose()}
  })
  it('cannot dispatch an unresolved or stale binding after identity resolves',async()=>{
    const {KANATA_P7_QA_PACKAGE_ID}=await import('../src/platform/runtime/kanataEntryIdentity.js')
    const auth=reactive({sessionRevision:1,isLocked:false})
    let done
    const getRuntimeStore=vi.fn(()=>new Promise(resolve=>{done=resolve}))
    const createActivityConsumer=vi.fn()
    const l=createKanataActivityLifecycle({auth,access:{status:{chat:'ready'},authenticated:true,getRuntimeStore},settings:{},
      resolveIdentity:async()=>({status:'p7-unavailable',platform:'android',packageId:KANATA_P7_QA_PACKAGE_ID,isP7Qa:true}),visible:()=>true})
    pending.push(l)
    const task=l.initialize();await Promise.resolve()
    l.flush();done({isDataLoaded:true,bindings:{createActivityConsumer}})
    await task;expect(createActivityConsumer).not.toHaveBeenCalled()
  })
})
