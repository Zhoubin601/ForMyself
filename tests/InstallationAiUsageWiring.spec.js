import {beforeEach,afterEach,expect,it,vi} from 'vitest'
import {createPinia,setActivePinia} from 'pinia'
import {webcrypto} from 'node:crypto'
import {useSettingsStore} from '../src/stores/settings.js'
import {askAI,streamAIChat,completeChat} from '../src/application/aiClient.js'
import {installationAiUsageRepository} from '../src/application/installationAiUsage.js'
import {STORAGE_KEYS} from '../src/platform/storage/keys.js'
import {restoreState} from '../src/platform/storage/restoreState.js'
const storage=vi.hoisted(()=>({values:new Map(),get:vi.fn(),set:vi.fn(),remove:vi.fn()}))
vi.mock('../src/platform/storage/preferences.js',()=>({preferenceStorage:{
  get:storage.get,set:storage.set,remove:storage.remove,
}}))
beforeEach(()=>{
  setActivePinia(createPinia());vi.stubGlobal('crypto',webcrypto)
  storage.values.clear();storage.get.mockReset();storage.set.mockReset();storage.remove.mockReset()
  storage.get.mockImplementation(async({key})=>({value:storage.values.get(key)??null}))
  storage.set.mockImplementation(async({key,value})=>{storage.values.set(key,value)})
  restoreState.blocked=false;restoreState.busy=false
  const settings=useSettingsStore()
  settings.aiProviderUrl='https://api.deepseek.com'
  settings.aiModel='deepseek-flash';settings.aiApiKey='synthetic-test-key'
})
afterEach(()=>{vi.unstubAllGlobals();restoreState.blocked=false;restoreState.busy=false})
it('actual application singleton records connection and legacy HTTP attempts but not already scoped completeChat',async()=>{
  const fetch=vi.fn(async()=>new Response(JSON.stringify({
    choices:[{message:{content:'synthetic private reply'}}],usage:{prompt_tokens:15,completion_tokens:2},
  })))
  vi.stubGlobal('fetch',fetch)
  expect(await askAI('synthetic private prompt',{source:'connection'})).toBe('synthetic private reply')
  expect(await streamAIChat({messages:[{role:'user',content:'synthetic'}]})).toBe('synthetic private reply')
  const original=storage.values.get(STORAGE_KEYS.installationAiUsage)
  const usage=await installationAiUsageRepository.summary()
  expect(usage.total.count).toBe(2);expect(usage.total.actualInput).toBe(30)
  expect(usage.sources.find(row=>row.source==='connection').totals.count).toBe(1)
  expect(usage.sources.find(row=>row.source==='legacy').totals.count).toBe(1)
  expect(original).not.toContain('synthetic private prompt')
  expect(original).not.toContain('synthetic private reply')
  expect(original).not.toContain('synthetic-test-key')
  const scoped=vi.fn(async()=>{})
  await completeChat({messages:[{role:'user',content:'scoped'}],stream:false,onAttempt:scoped})
  expect(scoped).toHaveBeenCalledTimes(2)
  expect(storage.values.get(STORAGE_KEYS.installationAiUsage)).toBe(original)
  expect(fetch).toHaveBeenCalledTimes(3)
})
it('actual ledger blocks chargeable calls while restore is unverified and leaves the existing journal alone',async()=>{
  const fetch=vi.fn();vi.stubGlobal('fetch',fetch)
  restoreState.blocked=true
  await expect(askAI('synthetic',{source:'connection'})).rejects.toThrow('AI_USAGE_LEDGER_UNAVAILABLE')
  expect(fetch).not.toHaveBeenCalled()
  expect(storage.values.has(STORAGE_KEYS.installationAiUsage)).toBe(false)
})
