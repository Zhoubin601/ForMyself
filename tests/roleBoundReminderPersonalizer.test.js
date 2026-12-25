import test from 'node:test'
import assert from 'node:assert/strict'
import {refreshRoleBoundReminderContent} from '../src/services/roleBoundReminderPersonalizer.js'
import {getRoleBoundReminderBodies} from '../src/services/reminderSchedule.js'
import {ROLE_REMINDER_TEMPLATES} from '../src/services/kanataRoleReminderTemplates.js'
const fingerprint='a'.repeat(64),date=new Date(2026,11,26,12)
const settings={mood:{enabled:true,useAI:true}}
const old={mood:{body:'历史私密记录不能显示',fingerprint:'old',generatedAt:'old'}}
const safe=ROLE_REMINDER_TEMPLATES.mood[1]
function fixture({probeStatus='ready',change=false,text=safe}={}){
  const calls=[];let disposed=0,current=true
  return {calls,get disposed(){return disposed},createRuntime:async()=>({
    async request(module,task,options){
      calls.push({module,task,options})
      if(options.mode==='reminder-probe')return {status:probeStatus,bindingFingerprint:fingerprint,sessionRevision:7}
      if(change)current=false
      return {status:'succeeded',bindingFingerprint:fingerprint,sessionRevision:7,text}
    },isCurrent:()=>current,dispose:()=>{disposed++}
  })}
}
test('role-bound reminder uses no raw life data and cached result needs a new authenticated probe',async()=>{
  const f=fixture()
  const args={settings,cache:old,hasApiKey:true,referenceDate:date,createRuntime:f.createRuntime,data:{private:'NEVER'}}
  const first=await refreshRoleBoundReminderContent(args)
  assert.equal(first.generated,1);assert.equal(first.bodies.mood,safe)
  assert.equal(f.calls.length,2);assert.equal(f.disposed,1)
  assert.deepEqual(f.calls[1].options,{allowPrompt:false,mode:'reminder-generate',expectedFingerprint:fingerprint})
  assert(!JSON.stringify(f.calls).includes('NEVER'))
  assert.deepEqual(getRoleBoundReminderBodies(first.cache),{mood:safe})
  const second=await refreshRoleBoundReminderContent({...args,cache:first.cache})
  assert.equal(second.generated,0);assert.equal(second.bodies.mood,safe);assert.equal(f.calls.length,3)
  const locked=fixture({probeStatus:'requires-unlock'})
  const third=await refreshRoleBoundReminderContent({...args,cache:first.cache,createRuntime:locked.createRuntime})
  assert.deepEqual(third.bodies,{});assert.equal(third.cache.mood.body,'');assert.equal(locked.calls.length,1)
})
test('legacy arbitrary text, forged unsafe cache, stale session, and arbitrary provider output fail closed',async()=>{
  assert.deepEqual(getRoleBoundReminderBodies(old),{})
  assert.deepEqual(getRoleBoundReminderBodies({mood:{body:'私密内容',fingerprint:'p7-role-v1:2026-12-26:'+fingerprint}}),{})
  for(const options of [{text:'private'}, {change:true}, {probeStatus:'permission-required'}]){
    const f=fixture(options)
    const result=await refreshRoleBoundReminderContent({settings,cache:old,hasApiKey:true,referenceDate:date,createRuntime:f.createRuntime})
    assert.deepEqual(result.bodies,{});assert.equal(result.cache.mood.body,'');assert.equal(f.disposed,1)
  }
})
test('disabled or missing key never constructs a runtime and clears legacy cache',async()=>{
  const f=fixture()
  for(const options of [{settings:{},hasApiKey:true},{settings,hasApiKey:false}]){
    const result=await refreshRoleBoundReminderContent({...options,cache:old,createRuntime:f.createRuntime})
    assert.deepEqual(result.bodies,{});assert.equal(result.cache.mood.body,'')
  }
  assert.equal(f.calls.length,0);assert.equal(f.disposed,0)
})
