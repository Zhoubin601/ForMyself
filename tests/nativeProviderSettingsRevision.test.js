import test from 'node:test'
import assert from 'node:assert/strict'
import { readNativeProviderRevision,nextNativeProviderSettings } from '../src/platform/ai/providerSettingsRevision.js'

test('installation-local provider revision accepts existing unversioned config and advances exact ABA',()=>{
  assert.equal(readNativeProviderRevision({url:'https://fixture.invalid',model:'fixture'}),0)
  const a=nextNativeProviderSettings(0,'https://fixture.invalid','A')
  const b=nextNativeProviderSettings(readNativeProviderRevision(a),'https://fixture.invalid','B')
  const c=nextNativeProviderSettings(readNativeProviderRevision(b),'https://fixture.invalid','A')
  assert.deepEqual(c,{url:a.url,model:a.model,revision:3})
  assert.equal(Object.hasOwn(c,'key'),false)
})

test('native provider revision refuses corrupted, coercible, or exhausted values without resetting',()=>{
  for(const value of [null,[],{revision:0},{revision:-1},{revision:1.5},{revision:'1'},{revision:NaN},{revision:Infinity}]){
    assert.throws(()=>readNativeProviderRevision(value),/AI_PROVIDER_REVISION_INVALID/)
  }
  assert.throws(()=>nextNativeProviderSettings(Number.MAX_SAFE_INTEGER,'https://fixture.invalid','A'),/AI_PROVIDER_REVISION_INVALID/)
})
