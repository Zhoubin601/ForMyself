import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {mountVerifiedStorageUi} from '../src/application/kanataStorageUiBoot.js'

test('unknown or blocked Android authority cannot instantiate legacy Auth/controller',async()=>{
  for(const observed of ['blocked','unknown',null,undefined,false,Error('probe refused')]){
    const calls=[]
    const result=await mountVerifiedStorageUi({
      probe:async()=>{if(observed instanceof Error)throw observed;return observed},
      loadAdmitted:async()=>calls.push('auth-and-controller'),
      loadBlocked:async()=>calls.push('independent-blocked-page'),
    })
    assert.equal(result,'blocked')
    assert.deepEqual(calls,['independent-blocked-page'])
  }
})

test('confirmed legacy recovery and exact isolated synthetic P7 routes retain admitted loader',async()=>{
  for(const route of ['legacy','p7-ready','p7-fresh']){
    const calls=[]
    assert.equal(await mountVerifiedStorageUi({
      probe:async()=>route,
      loadAdmitted:async actual=>calls.push(actual),
      loadBlocked:async()=>calls.push('blocked'),
    }),route)
    assert.deepEqual(calls,[route])
  }
})

test('failed admitted loader closes UI without retrying authentication',async()=>{
  const calls=[]
  assert.equal(await mountVerifiedStorageUi({
    probe:async()=>'legacy',
    async loadAdmitted(){calls.push('legacy');throw Error('loader failed')},
    loadBlocked:async()=>calls.push('blocked'),
  }),'blocked')
  assert.deepEqual(calls,['legacy','blocked'])
})

test('entry point delays legacy controller/Auth imports until route admission',()=>{
  const source=readFileSync('src/main.js','utf8')
  const page=readFileSync('src/components/StorageAuthorityBlockedView.vue','utf8')
  assert.doesNotMatch(source,/^import.*(?:App\.vue|stores\/auth\.js|stores\/settings\.js|storage\/restoreJournal\.js)/m)
  assert.match(source,/async loadAdmitted\(\)\{[\s\S]*?import\('\.\/stores\/auth\.js'\)[\s\S]*?auth\.loadAuthData/)
  assert.match(source,/async function loadBlockedStorageUi\(\)\{[\s\S]*?writerAdmission\.markClosed[\s\S]*?StorageAuthorityBlockedView/)
  assert.doesNotMatch(page,/useAuthStore|useAppController|preferenceStorage|restoreJournal/)
  assert.match(page,/data-test="p7-storage-authority-blocked"/)
})

test('shared native read candidate route remains behind signed plugin availability',()=>{
  const source=readFileSync('src/main.js','utf8')
  const view=readFileSync('src/features/chat/KanataP7NativeSharedReadView.vue','utf8')
  assert.match(source,/const nativeChatRehearsal = Capacitor\.getPlatform\(\) === 'android'\s*&& Capacitor\.isPluginAvailable\('KanataP7NativeChat'\)/)
  assert.match(source,/if \(nativeChatRehearsal\) \{[\s\S]*?p7NativeSharedRead[\s\S]*?import\('\.\/features\/chat\/KanataP7NativeSharedReadView\.vue'\)[\s\S]*?\} else \{/)
  assert.doesNotMatch(view,/useAuthStore|useSettingsStore|preferenceStorage|useAppController/)
  assert.match(view,/KanataP7SqliteView/)
})
