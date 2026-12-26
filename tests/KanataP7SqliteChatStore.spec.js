import { describe, expect, it, vi } from 'vitest'
import { reactive, shallowRef } from 'vue'
import { createKanataP7SqliteChatStore } from '../src/application/kanataP7SqliteChatStore.js'

const id = { status: 'p7-unavailable', platform: 'android', packageId: 'com.yubin.formyself.p7qa', isP7Qa: true }
function setup({ identity = id, ready = true, firstInstall } = {}) {
  const auth = reactive({ isLocked: false, sessionRevision: 17 })
  const world = { dispose: vi.fn() }
  const chat = { dispose: vi.fn(async () => {}) }
  const generation = shallowRef(1)
  const life = { request: vi.fn(async()=>({status:'succeeded',text:'synthetic',sessionRevision:auth.sessionRevision})),
    cancel:vi.fn(),dispose:vi.fn(),isCurrent:vi.fn(r=>r===auth.sessionRevision) }
  const candidate = {
    createLifeCompanion:vi.fn(()=>life),
    generation, isAvailable: () => !auth.isLocked, loadSession: vi.fn(async () => true),
    createWorldRuntime: vi.fn(() => world), release: vi.fn(async () => { generation.value++ }),
    dispose: vi.fn(async () => {}),
  }
  const makeCandidate = vi.fn(() => candidate)
  const makeChat = vi.fn(() => chat)
  const probe = vi.fn(async () => ready)
  const runtime = createKanataP7SqliteChatStore({
    auth, access: {}, completion: vi.fn(), resolveIdentity: async () => identity, probe, makeCandidate, makeChat, firstInstall,
  })
  return { ...runtime, auth, world, chat, life, candidate, makeCandidate, makeChat, probe }
}

describe('P7 SQLite chat adapter', () => {
  it.each([
    [{ ...id, packageId: 'com.yubin.formyself' }, true],
    [{ ...id, platform: 'web' }, true],
    [null, true],
    [id, false],
  ])('rejects outside the verified live P7 route (%j, %j)', async (identity, ready) => {
    const ctx = setup({ identity, ready })
    await expect(ctx.adapter.resolve()).rejects.toThrow('P7_SQLITE_AUTHORITY_UNAVAILABLE')
    expect(ctx.makeCandidate).not.toHaveBeenCalled()
    if (identity !== id) expect(ctx.probe).not.toHaveBeenCalled()
  })

  it('publishes only the authenticated runtimes and invalidates them on generation change', async () => {
    const ctx = setup()
    const store = await ctx.adapter.resolve()
    expect(store.isDataLoaded).toBe(false)
    expect(store.bindings).toBe(null)
    expect(ctx.makeCandidate).not.toHaveBeenCalled()
    await expect(ctx.adapter.load(store, 'synthetic-only')).resolves.toBe(true)
    expect(ctx.makeCandidate).toHaveBeenCalledWith(expect.objectContaining({ syntheticOnly: true, p7ProtectedModuleLoad: true }))
    expect(ctx.candidate.loadSession).toHaveBeenCalledWith('synthetic-only', 17)
    expect(store.bindings).toMatchObject({ world: ctx.world, chat: ctx.chat, readRecent: expect.any(Function) })
    expect(store).not.toHaveProperty('password')
    expect(store).not.toHaveProperty('candidate')
    ctx.candidate.generation.value++
    expect(store.isDataLoaded).toBe(false)
    expect(ctx.world.dispose).toHaveBeenCalledOnce()
    expect(ctx.chat.dispose).toHaveBeenCalledOnce()
    await ctx.dispose()
  })

  it('only a published session creates life consumers; unpublish disposes them and refuses stale calls',async()=>{
    const ctx=setup(),store=await ctx.adapter.resolve()
    await ctx.adapter.load(store,'synthetic-only')
    const factory=store.bindings.createLifeCompanion
    const onRelease=vi.fn(),life=factory({onRelease})
    expect(ctx.candidate.createLifeCompanion).toHaveBeenCalledWith(expect.objectContaining({auth:ctx.auth,onRelease}))
    expect((await life.request('mood','synthetic',{allowPrompt:true})).status).toBe('succeeded')
    expect(ctx.life.request).toHaveBeenCalledWith('mood','synthetic',{allowPrompt:false})
    expect(life.isCurrent(17)).toBe(true)
    ctx.candidate.generation.value++
    expect(ctx.life.dispose).toHaveBeenCalledOnce()
    expect(life.isCurrent(17)).toBe(false);expect(()=>factory()).toThrow('KANATA_SQLITE_SESSION_CHANGED')
    await expect(life.request('mood','stale')).rejects.toThrow('KANATA_SQLITE_SESSION_CHANGED')
    life.dispose();expect(ctx.life.dispose).toHaveBeenCalledOnce()
    await ctx.dispose()
  })
  it.each(['lock', 'release', 'generation'])('does not publish after late unlock result (%s)', async reason => {
    const ctx = setup()
    const store = await ctx.adapter.resolve()
    let finish
    let opened
    const started = new Promise(resolve => { opened = resolve })
    ctx.candidate.loadSession.mockImplementationOnce(() => new Promise(resolve => { finish = resolve; opened() }))
    const task = ctx.adapter.load(store, 'synthetic-only')
    const rejected = expect(task).rejects.toThrow('KANATA_SQLITE_SESSION_CHANGED')
    await started
    if (reason === 'lock') ctx.auth.isLocked = true
    if (reason === 'release') await store.release()
    if (reason === 'generation') ctx.candidate.generation.value++
    finish(true)
    await rejected
    expect(store.isDataLoaded).toBe(false)
    expect(ctx.makeChat).not.toHaveBeenCalled()
    await ctx.dispose()
  })

  it('does not reopen after native authority disappears and fails explicitly for unsupported operations', async () => {
    const ctx = setup()
    const store = await ctx.adapter.resolve()
    ctx.probe.mockResolvedValueOnce(false)
    await expect(ctx.adapter.load(store, 'synthetic-only')).rejects.toThrow('P7_SQLITE_AUTHORITY_UNAVAILABLE')
    await expect(store.reencrypt()).rejects.toThrow('P7_SQLITE_ROTATION_UNAVAILABLE')
    await expect(store.flush()).rejects.toThrow('P7_SQLITE_FLUSH_UNAVAILABLE')
    expect(ctx.makeCandidate).not.toHaveBeenCalled()
    await ctx.dispose()
  })
})

it('resolves through the protected registry and never loads the legacy store', async () => {
  const { createDefaultProtectedModules } = await import('../src/application/protectedModules.js')
  const ctx = setup()
  const legacy = vi.fn()
  const registry = createDefaultProtectedModules({ resolveEntryIdentity: async () => id, p7ChatRuntime: ctx.adapter, loadLegacyChatStore: legacy })
  const chat = await registry.resolve('chat')
  expect(chat.isDataLoaded).toBe(false)
  await chat.load('synthetic-only')
  expect(chat.isDataLoaded).toBe(true)
  await chat.release()
  expect(chat.isDataLoaded).toBe(false)
  expect(legacy).not.toHaveBeenCalled()
  await ctx.dispose()
})

it('opens the candidate only after a verified fresh install becomes authoritative', async () => {
  const firstInstall = { eligible: vi.fn(async () => true), initialize: vi.fn(async (_password, guard) => guard()) }
  const ctx = setup({ ready: false, firstInstall })
  const store = await ctx.adapter.resolve()
  expect(firstInstall.initialize).not.toHaveBeenCalled()
  expect(ctx.makeCandidate).not.toHaveBeenCalled()
  ctx.probe.mockResolvedValueOnce(false).mockResolvedValueOnce(true)
  await expect(ctx.adapter.load(store, 'synthetic-only')).resolves.toBe(true)
  expect(firstInstall.initialize).toHaveBeenCalledWith('synthetic-only', expect.any(Function), expect.any(AbortSignal))
  expect(ctx.candidate.loadSession).toHaveBeenCalledWith('synthetic-only', 17)
  await ctx.dispose()
})

it('aborts fresh installation on session revocation and never opens the candidate', async () => {
  let started
  const start = new Promise(resolve => { started = resolve })
  const firstInstall = { eligible: vi.fn(async () => true), initialize: vi.fn(async (_password, _guard, signal) => {
    started(signal)
    await new Promise((_, reject) => signal.addEventListener('abort', () => reject(new Error('BOOTSTRAP_CANCELLED')), { once: true }))
  }) }
  const ctx = setup({ ready: false, firstInstall })
  const store = await ctx.adapter.resolve()
  const pending = ctx.adapter.load(store, 'synthetic-only')
  const rejected = expect(pending).rejects.toThrow('BOOTSTRAP_CANCELLED')
  const signal = await start
  ctx.auth.sessionRevision++
  await rejected
  expect(signal.aborted).toBe(true)
  expect(ctx.makeCandidate).not.toHaveBeenCalled()
  expect(store.isDataLoaded).toBe(false)
  await ctx.dispose()
})

it('summary binding pins the authenticated candidate, aborts on unpublish, and never adopts a stale consumer',async()=>{
  const ctx=setup(),store=await ctx.adapter.resolve()
  let finish,request
  ctx.candidate.organizeSummary=vi.fn(input=>{request=input;return new Promise(resolve=>{finish=resolve})})
  ctx.candidate.readSummaryOutcome=vi.fn(async()=>({status:'succeeded',taskId:'task-one',summary:'合成摘要',sourceCount:12}))
  ctx.candidate.readConversationMembers=vi.fn(async()=>({entries:[{id:'role-one',name:'合成角色'}],cursor:null}))
  await ctx.adapter.load(store,'synthetic-only')
  const binding=store.bindings,scope={worldId:'world-one',conversationId:'conversation-one',instanceId:'role-one'},controller=new AbortController()
  const guard=vi.fn()
  await binding.readSummaryMembers({worldId:scope.worldId,conversationId:scope.conversationId},-1,guard)
  expect(ctx.candidate.readConversationMembers).toHaveBeenCalledWith(expect.objectContaining({worldId:scope.worldId,conversationId:scope.conversationId,assertOwner:expect.any(Function)}),-1)
  const pending=binding.organizeSummary(scope,{automatic:false,force:true,signal:controller.signal},guard)
  const rejected=expect(pending).rejects.toThrow('KANATA_SQLITE_SESSION_CHANGED')
  expect(request.scope).toEqual(scope);expect(request.signal.aborted).toBe(false)
  ctx.candidate.generation.value++
  expect(request.signal.aborted).toBe(true)
  finish({status:'succeeded',taskId:'task-one',summary:'late'})
  await rejected
  await expect(async()=>binding.readSummaryOutcome(scope,'task-one',guard)).rejects.toThrow()
  expect(ctx.candidate.readSummaryOutcome).toHaveBeenCalledTimes(0)
  await ctx.dispose()
})

it('automatic activity is bound to the already-authenticated SQLite generation and disposed with it',async()=>{
  const ctx=setup(),store=await ctx.adapter.resolve()
  let finish,entered
  const pendingPage=new Promise(resolve=>{entered=resolve})
  const runtime={select:vi.fn(),dispose:vi.fn()}
  ctx.candidate.createAutonomyRuntime=vi.fn(()=>runtime)
  ctx.candidate.withDomains=vi.fn((opts)=>{opts.assertOwner();entered();return new Promise(resolve=>{finish=resolve})})
  await ctx.adapter.load(store,'synthetic-only')
  const factory=store.bindings.createActivityConsumer
  const inner=factory(vi.fn())
  expect(ctx.candidate.createAutonomyRuntime).toHaveBeenCalledWith(expect.objectContaining({auth:ctx.auth}))
  const tick=inner.tick()
  const rejected=expect(tick).rejects.toThrow('KANATA_ACTIVITY_SESSION_RELEASED')
  await pendingPage
  ctx.candidate.generation.value++
  expect(runtime.dispose).toHaveBeenCalledOnce()
  finish({entries:[{id:'world-one'}],cursor:null})
  await rejected
  expect(runtime.select).not.toHaveBeenCalled()
  expect(()=>factory(()=>{})).toThrow('KANATA_SQLITE_SESSION_CHANGED')
  await inner.tick();inner.dispose()
  expect(runtime.dispose).toHaveBeenCalledOnce()
  expect(ctx.candidate.loadSession).toHaveBeenCalledTimes(1)
  await ctx.dispose()
})
