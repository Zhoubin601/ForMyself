import {afterEach,beforeEach,describe,expect,it,vi} from 'vitest'
import {reactive,shallowReactive,nextTick} from 'vue'
import {createPinia,setActivePinia} from 'pinia'
import {createRoutedKanataLifeCompanion} from '../src/application/kanataRoutedLifeCompanion.js'
import {createKanataLifeCompanion} from '../src/application/kanataLifeCompanion.js'
import {restoreState} from '../src/platform/storage/restoreState.js'
import {experienceFixture} from './helpers/kanataExperienceFixture.js'

const runtime=(auth)=>({
  request:vi.fn(async()=>({status:'succeeded',text:'绑定角色合成回复',speakerName:'角色',sessionRevision:auth.sessionRevision})),
  cancel:vi.fn(),dispose:vi.fn(),isCurrent:vi.fn(revision=>revision===auth.sessionRevision),
})
function setup({sqlite=true,ready=true}={}){
  const auth=reactive({isLocked:!ready,sessionRevision:1})
  const consumer=runtime(auth)
  const binding={createLifeCompanion:vi.fn(()=>consumer)}
  const store=shallowReactive(sqlite?{isDataLoaded:ready,bindings:binding}:{isDataLoaded:ready,snapshot:{},update:vi.fn()})
  const access=reactive({authenticated:ready,status:{chat:ready?'ready':'idle'},
    ensureModule:vi.fn(async()=>{
      auth.isLocked=false;access.authenticated=true;access.status.chat='ready';store.isDataLoaded=true;return true
    }),
    getRuntimeStore:vi.fn(async()=>store),runOperation:vi.fn(),
  })
  const makeLegacy=vi.fn(async()=>consumer),confirmLegacy=vi.fn(async()=>true)
  const resolveIdentity=vi.fn(async()=>({platform:'android',status:'legacy',packageId:'com.yubin.formyself',isP7Qa:false}))
  const onRelease=vi.fn()
  const routed=createRoutedKanataLifeCompanion({auth,access,makeLegacy,resolveIdentity,confirmLegacy,onRelease})
  return {auth,consumer,binding,store,access,makeLegacy,confirmLegacy,resolveIdentity,onRelease,routed}
}
beforeEach(()=>{setActivePinia(createPinia());Object.assign(restoreState,{blocked:false,busy:false})})
afterEach(()=>{Object.assign(restoreState,{blocked:false,busy:false})})

describe('P7 life consumer actual protected routing',()=>{
  it('uses only the currently published SQLite factory, not legacy or a second authentication',async()=>{
    const t=setup()
    const result=await t.routed.request('mood','合成请求')
    expect(result.status).toBe('succeeded')
    expect(t.binding.createLifeCompanion).toHaveBeenCalledTimes(1)
    expect(t.consumer.request).toHaveBeenCalledWith('mood','合成请求',{allowPrompt:false})
    expect(t.makeLegacy).not.toHaveBeenCalled()
    expect(t.resolveIdentity).not.toHaveBeenCalled()
    expect(t.access.ensureModule).not.toHaveBeenCalled()
    expect(t.routed.isCurrent(1)).toBe(true)
    t.routed.dispose()
    expect(t.consumer.dispose).toHaveBeenCalledOnce()
  })
  it('passive ordinary page never resolves or prompts; explicit action authenticates exactly once',async()=>{
    const t=setup({ready:false})
    expect((await t.routed.request('todo','passive')).status).toBe('requires-unlock')
    expect(t.access.ensureModule).not.toHaveBeenCalled()
    expect(t.access.getRuntimeStore).not.toHaveBeenCalled()
    expect(t.binding.createLifeCompanion).not.toHaveBeenCalled()
    expect((await t.routed.request('todo','explicit',{allowPrompt:true})).status).toBe('succeeded')
    expect(t.access.ensureModule).toHaveBeenCalledTimes(1)
    expect(t.consumer.request.mock.calls[0][2]).toEqual({allowPrompt:false})
    t.routed.dispose()
  })
  it.each([null,{}, {createLifeCompanion:null}])('unavailable SQLite marker %j cannot fall back',async missing=>{
    const t=setup();t.store.bindings=missing
    await expect(t.routed.request('reports','blocked',{allowPrompt:true})).rejects.toThrow('LIFE_ROUTE_UNAVAILABLE')
    expect(t.makeLegacy).not.toHaveBeenCalled();expect(t.consumer.request).not.toHaveBeenCalled()
    t.routed.dispose()
  })
  it('fails closed for unknown/unattested legacy store before constructing life reader',async()=>{
    const t=setup({sqlite:false});t.confirmLegacy.mockResolvedValue(false)
    await expect(t.routed.request('mood','blocked',{allowPrompt:true})).rejects.toThrow('LIFE_ROUTE_UNAVAILABLE')
    expect(t.confirmLegacy).toHaveBeenCalledTimes(1)
    expect(t.makeLegacy).not.toHaveBeenCalled()
    t.routed.dispose()
  })
  it('legacy uses only the exact protected store with a repeated strict authority assertion',async()=>{
    const t=setup({sqlite:false})
    t.consumer.request.mockImplementationOnce(async()=>{
      await t.makeLegacy.mock.calls[0][0].assertAuthority()
      return {status:'succeeded',text:'synthetic',sessionRevision:1}
    })
    expect((await t.routed.request('home','legacy')).status).toBe('succeeded')
    expect(t.makeLegacy.mock.calls[0][0].store).toBe(t.store)
    expect(t.confirmLegacy.mock.calls.length).toBeGreaterThanOrEqual(3)
    t.routed.dispose()
  })
  it('rejects late result from replaced binding even if the old consumer reports success',async()=>{
    const t=setup()
    let finish,start
    const started=new Promise(resolve=>{start=resolve})
    t.consumer.request.mockImplementationOnce(()=>{start();return new Promise(resolve=>{finish=resolve})})
    const work=t.routed.request('mood','late');const rejection=expect(work).rejects.toThrow('LIFE_ROUTE_UNAVAILABLE')
    await started
    t.store.bindings={createLifeCompanion:vi.fn()}
    finish({status:'succeeded',text:'stale',sessionRevision:1})
    await rejection
    expect(t.routed.isCurrent(1)).toBe(false);expect(t.consumer.dispose).toHaveBeenCalledOnce()
    expect(t.makeLegacy).not.toHaveBeenCalled()
    t.routed.dispose()
  })
  it('lock and native grant invalidation release a still-visible consumer',async()=>{
    const t=setup()
    await t.routed.request('mood','first')
    t.auth.sessionRevision++;t.auth.isLocked=true;await nextTick()
    expect(t.consumer.dispose).toHaveBeenCalledOnce();expect(t.onRelease).toHaveBeenCalled()
    expect(t.routed.isCurrent(1)).toBe(false)
    t.routed.dispose()
    const g=setup();await g.routed.request('mood','grant')
    g.binding.createLifeCompanion.mock.calls[0][0].onRelease()
    expect(g.consumer.dispose).toHaveBeenCalledOnce();expect(g.routed.isCurrent(1)).toBe(false)
    g.routed.dispose()
  })
  it('deactivation during route resolution never constructs or invokes a late consumer',async()=>{
    const t=setup()
    let finish,start
    const started=new Promise(resolve=>{start=resolve})
    t.access.getRuntimeStore.mockImplementationOnce(()=>{start();return new Promise(resolve=>{finish=resolve})})
    const work=t.routed.request('mood','late route');const rejection=expect(work).rejects.toThrow('LIFE_ROUTE_UNAVAILABLE')
    await started;t.routed.dispose();finish(t.store);await rejection
    expect(t.binding.createLifeCompanion).not.toHaveBeenCalled()
    expect(t.makeLegacy).not.toHaveBeenCalled()
  })
  it('real aggregate life consumer never invokes a second module after a grant changes in the first reader',async()=>{
    const m=await experienceFixture()
    await m.runtime.setBinding('global',m.binding);await m.grant('home');await m.grant('mood');await m.grant('todo')
    let finish,start
    const started=new Promise(resolve=>{start=resolve})
    m.readers.mood.mockImplementationOnce(()=>{start();return new Promise(r=>{finish=r})})
    const task=m.life.request('home','synthetic',{allowPrompt:true})
    const rejection=expect(task).rejects.toThrow('LIFE_PERMISSION_REVISED')
    try{
      await started
      await m.grant('todo',{read:false,remember:false,share:false})
      finish([{id:'synthetic',note:'first'}])
      await rejection
      expect(m.readers.todo).not.toHaveBeenCalled()
      expect(m.completion).not.toHaveBeenCalled()
    }finally{m.dispose()}
  })
  it('real legacy consumer refuses a route flip during authorized source read before any provider call',async()=>{
    const m=await experienceFixture()
    await m.runtime.setBinding('global',m.binding);await m.grant()
    const auth=reactive({sessionRevision:0,isLocked:false})
    const access={...m.access,getRuntimeStore:vi.fn(async()=>m.store)}
    const confirmLegacy=vi.fn(async()=>true)
    let finish,start
    const started=new Promise(resolve=>{start=resolve})
    m.readers.mood.mockImplementationOnce(()=>{start();return new Promise(resolve=>{finish=resolve})})
    const routed=createRoutedKanataLifeCompanion({auth,access,resolveIdentity:async()=>({}),confirmLegacy,
      makeLegacy:async options=>createKanataLifeCompanion({...m.adapters,...options,readers:m.readers,completion:m.completion,settings:m.settings})})
    try{
      const task=routed.request('mood','synthetic');const rejection=expect(task).rejects.toThrow('LIFE_ROUTE_UNAVAILABLE')
      await started;confirmLegacy.mockResolvedValue(false);finish([{id:'synthetic',note:'old route'}])
      await rejection
      expect(m.completion).not.toHaveBeenCalled()
      expect(m.disk().usageEvents??[]).toHaveLength(0)
    }finally{routed.dispose();m.dispose()}
  })
})

describe('bound reminder in real legacy route',()=>{
  it('selects a fixed template without reading life records or writing memory, and rejects revoked grants',async()=>{
    const m=await experienceFixture()
    try{
      await m.runtime.setBinding('global',m.binding);await m.grant('mood',{read:true,remember:true,share:false})
      const probe=await m.life.request('mood','普通提醒',{mode:'reminder-probe'})
      expect(probe.status).toBe('ready')
      expect(m.completion).not.toHaveBeenCalled()
      const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
      const transport=vi.fn(async(_url,options)=>{
        const request=JSON.parse(options.body)
        expect(request.max_tokens).toBe(64)
        expect(request.messages).toHaveLength(2)
        const pending=m.disk().usageEvents.filter(row=>row.purpose==='life'&&row.status==='pending')
        expect(pending).toHaveLength(1)
        return new Response(JSON.stringify({choices:[{message:{content:'2'},finish_reason:'stop'}],usage:{prompt_tokens:100,completion_tokens:1,prompt_cache_hit_tokens:0}}),{headers:{'content-type':'application/json'}})
      })
      m.completion.mockImplementation(createDetailedCompletion(()=>({endpoint:'https://api.deepseek.com/chat/completions',apiKey:'synthetic',model:'deepseek-v4-flash'}),transport))
      const result=await m.life.request('mood','普通提醒',{mode:'reminder-generate',expectedFingerprint:probe.bindingFingerprint})
      expect(result.status).toBe('succeeded')
      expect(result.text).toBe('今天辛苦了，记得照顾自己的心情。')
      expect(m.readers.mood).not.toHaveBeenCalled()
      expect(m.completion.mock.calls[0][0].messages).toHaveLength(2)
      expect(JSON.stringify(m.completion.mock.calls[0][0].messages)).not.toContain('synthetic-diary')
      expect(m.disk().memories).toHaveLength(0)
      expect(m.disk().usageEvents).toHaveLength(1)
      expect(transport).toHaveBeenCalledOnce()
      await m.grant('mood',{read:false,remember:false,share:false})
      expect((await m.life.request('mood','普通提醒',{mode:'reminder-probe'})).status).toBe('permission-required')
      expect(m.completion).toHaveBeenCalledTimes(1)
      await m.grant('mood',{read:true,remember:false,share:false})
      const newProbe=await m.life.request('mood','普通提醒',{mode:'reminder-probe'})
      await m.runtime.setBinding('mood',null)
      await m.runtime.setBinding('mood','inherit')
      await expect(m.life.request('mood','普通提醒',{mode:'reminder-generate',expectedFingerprint:newProbe.bindingFingerprint})).rejects.toThrow('LIFE_PERMISSION_REVISED')
      expect(m.completion).toHaveBeenCalledTimes(1)
    }finally{m.dispose()}
  })
})

describe('P7 legacy role life final transport admission',()=>{
  it('rejects binding ABA before pending and deleted source after pending without transport',async()=>{
    const m=await experienceFixture()
    try{
      await m.runtime.setBinding('global',m.binding);await m.grant()
      const {createDetailedCompletion}=await import('../src/platform/ai/completion.js')
      const transport=vi.fn(async()=>new Response(JSON.stringify({choices:[{message:{content:'旧资料回复'},finish_reason:'stop'}],usage:{prompt_tokens:12,completion_tokens:1}}),{headers:{'content-type':'application/json'}}))
      const actual=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',model:'fixture',apiKey:'synthetic'}),transport)
      m.completion.mockImplementationOnce(async options=>{
        await m.runtime.setBinding('global',null)
        await m.runtime.setBinding('global',m.binding)
        return actual(options)
      })
      await expect(m.life.request('mood','合成 ABA')).rejects.toThrow('LIFE_PERMISSION_REVISED')
      expect(transport).not.toHaveBeenCalled()
      expect(m.disk().usageEvents??[]).toHaveLength(0)
      m.completion.mockImplementation(async options=>actual({...options,onAttempt:async attempt=>{
        await options.onAttempt(attempt)
        if(attempt.status==='pending')m.readers.mood.mockResolvedValue([])
      }}))
      await expect(m.life.request('mood','合成持久后删除')).rejects.toThrow('LIFE_PERMISSION_REVISED')
      expect(transport).not.toHaveBeenCalled()
      expect(m.disk().usageEvents).toHaveLength(1)
      expect(m.disk().usageEvents[0].status).toBe('failed')
    }finally{m.dispose()}
  })
})
