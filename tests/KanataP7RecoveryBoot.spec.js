import { describe, expect, it, vi } from 'vitest'
import { resolveAndroidRecoveryBootRoute, settleAndroidRecoveryBootRoute } from '../src/application/kanataP7RecoveryBoot.js'

const p7 = { platform: 'android', status: 'p7-unavailable', packageId: 'com.yubin.formyself.p7qa', isP7Qa: true }
const probe = (identity, ready = false, fresh = false) => ({
  resolveIdentity: vi.fn(async () => identity),
  ready: vi.fn(async () => ready), fresh: vi.fn(async () => fresh),
  readNativeRoute: vi.fn(async () => ({packageId: identity?.packageId, state:'LEGACY'})),
})

describe('P7 boot storage routing', () => {
  it.each(['com.yubin.formyself', 'com.yubin.formyself.m2qa'])('preserves the old route only for positively identified Android %s', async packageId => {
    const deps = probe({ platform: 'android', status: 'legacy', packageId, isP7Qa: false })
    expect(await resolveAndroidRecoveryBootRoute(deps)).toBe('legacy')
    expect(deps.ready).not.toHaveBeenCalled()
    expect(deps.fresh).not.toHaveBeenCalled()
    expect(deps.readNativeRoute).toHaveBeenCalledTimes(packageId==='com.yubin.formyself'?1:0)
  })

  it.each([[null], [undefined], [{ ...p7, status: 'legacy', isP7Qa: false }], [{ ...p7, packageId: '' }]])(
    'blocks inconsistent or missing Android identity', async identity => {
      const deps = probe(identity, true, true)
      expect(await resolveAndroidRecoveryBootRoute(deps)).toBe('blocked')
      expect(deps.ready).not.toHaveBeenCalled()
      expect(deps.fresh).not.toHaveBeenCalled()
    }
  )

  it.each([
    {packageId:'com.yubin.formyself',state:'SQLITE_CONFIGURED'},
    {packageId:'com.yubin.formyself',state:'UNKNOWN'},
    {packageId:'com.yubin.formyself.m2qa',state:'LEGACY'},
    {packageId:'com.yubin.formyself',state:'LEGACY',extra:true},null,
  ])('ordinary identity cannot start legacy recovery without exact native route %j',async route=>{
    const deps=probe({platform:'android',status:'legacy',packageId:'com.yubin.formyself',isP7Qa:false},true,true)
    deps.readNativeRoute.mockResolvedValueOnce(route)
    expect(await resolveAndroidRecoveryBootRoute(deps)).toBe('blocked')
    expect(deps.ready).not.toHaveBeenCalled();expect(deps.fresh).not.toHaveBeenCalled()
  })
  it('rejects a late legacy route and does not run fallback probes',async()=>{
    vi.useFakeTimers()
    try{
      const deps=probe({platform:'android',status:'legacy',packageId:'com.yubin.formyself',isP7Qa:false},true,true)
      let finish;deps.readNativeRoute.mockReturnValueOnce(new Promise(resolve=>{finish=resolve}))
      const result=resolveAndroidRecoveryBootRoute({...deps,timeoutMs:10})
      await vi.advanceTimersByTimeAsync(10);expect(await result).toBe('blocked')
      finish({packageId:'com.yubin.formyself',state:'LEGACY'})
      await vi.advanceTimersByTimeAsync(0)
      expect(deps.ready).not.toHaveBeenCalled();expect(deps.fresh).not.toHaveBeenCalled()
    }finally{vi.useRealTimers()}
  })
  it('accepts only native proven fresh and ready P7, never falls back for P7', async () => {
    const deps = probe(p7, true, false)
    expect(await resolveAndroidRecoveryBootRoute(deps)).toBe('p7-ready')
    expect(deps.fresh).not.toHaveBeenCalled()
    expect(await resolveAndroidRecoveryBootRoute(probe(p7, false, true))).toBe('p7-fresh')
    expect(await resolveAndroidRecoveryBootRoute(probe(p7, false, false))).toBe('blocked')
    expect(await resolveAndroidRecoveryBootRoute(probe(p7, {}, 'true'))).toBe('blocked')
  })

  it('keeps the gate closed on native errors and timeouts', async () => {
    const deps = probe(p7, false, true)
    deps.ready.mockRejectedValueOnce(new Error('Transient bridge failure'))
    expect(await resolveAndroidRecoveryBootRoute(deps)).toBe('blocked')
    expect(deps.fresh).not.toHaveBeenCalled()
    expect(await resolveAndroidRecoveryBootRoute({
      ...deps, ready: () => new Promise(() => {}), timeoutMs: 10
    })).toBe('blocked')
  })

  it.each(['identity', 'ready'])('does not start another native check after %s times out', async stage => {
    vi.useFakeTimers()
    try {
      const deps = probe(p7, false, true)
      let complete
      const delayed = new Promise(resolve => { complete = resolve })
      if (stage === 'identity') deps.resolveIdentity.mockReturnValueOnce(delayed)
      else deps.ready.mockReturnValueOnce(delayed)

      const result = resolveAndroidRecoveryBootRoute({ ...deps, timeoutMs: 10 })
      await vi.advanceTimersByTimeAsync(10)
      expect(await result).toBe('blocked')

      complete(stage === 'identity' ? p7 : false)
      await vi.advanceTimersByTimeAsync(0)
      expect(deps.ready).toHaveBeenCalledTimes(stage === 'identity' ? 0 : 1)
      expect(deps.fresh).not.toHaveBeenCalled()
    } finally {
      vi.useRealTimers()
    }
  })
})

describe('P7 boot waits for the writer barrier', () => {
  it.each(['legacy', 'blocked'])('does not reopen for %s', async route => {
    const admission = { reopenAfterVerifiedReady: vi.fn() }
    expect(await settleAndroidRecoveryBootRoute(admission, async () => route)).toBe(route)
    expect(admission.reopenAfterVerifiedReady).not.toHaveBeenCalled()
  })

  it('does not request writer admission for unknown or failed boot results', async () => {
    const admission = { reopenAfterVerifiedReady: vi.fn() }
    for (const unexpected of [undefined, null, 'ready']) {
      expect(await settleAndroidRecoveryBootRoute(admission, async () => unexpected)).toBe('blocked')
    }
    const fails = vi.fn().mockRejectedValue(new Error('Native probe unavailable'))
    expect(await settleAndroidRecoveryBootRoute(admission, fails)).toBe('blocked')
    expect(admission.reopenAfterVerifiedReady).not.toHaveBeenCalled()
  })

  it('returns blocked without retrying a rejected writer admission', async () => {
    const admission = { reopenAfterVerifiedReady: vi.fn().mockRejectedValue(new Error('Writer not available')) }
    expect(await settleAndroidRecoveryBootRoute(admission, async () => 'p7-ready')).toBe('blocked')
    expect(admission.reopenAfterVerifiedReady).toHaveBeenCalledTimes(1)
  })

  it.each(['p7-ready', 'p7-fresh'])('holds %s until writer admission responds', async route => {
    let finish
    const held = new Promise(resolve => { finish = resolve })
    const admission = { reopenAfterVerifiedReady: vi.fn(() => held) }
    let settled = false
    const result = settleAndroidRecoveryBootRoute(admission, async () => route)
      .then(value => { settled = true; return value })
    await Promise.resolve()
    expect(settled).toBe(false)
    expect(admission.reopenAfterVerifiedReady.mock.calls[0][0]()).toEqual({
      allowed: true, reason: route === 'p7-ready' ? 'P7_BOOT_READY' : 'P7_BOOT_FRESH',
    })
    finish({ reopened: true })
    expect(await result).toBe(route)
  })

  it.each([{ reopened: false, reason: 'EPOCH_CHANGED_DURING_VERIFY' }, undefined, { reopened: 'true' }])(
    'keeps P7 blocked without explicit reopen success', async reply => {
      const admission = { reopenAfterVerifiedReady: vi.fn(async () => reply) }
      expect(await settleAndroidRecoveryBootRoute(admission, async () => 'p7-ready')).toBe('blocked')
    },
  )
})
