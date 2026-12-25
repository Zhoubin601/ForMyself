import test from 'node:test'
import assert from 'node:assert/strict'
import {readFileSync} from 'node:fs'
import {createKanataP7NativeChatSession} from '../src/application/kanataP7NativeChatSession.js'
import {runKanataP7NativeRoleReminder} from '../src/application/kanataP7NativeRoleReminder.js'
import {createDetailedCompletion} from '../src/platform/ai/completion.js'
import {ROLE_REMINDER_TEMPLATES} from '../src/services/kanataRoleReminderTemplates.js'

const ticket='12345678-1234-4234-8234-123456789abc',moduleId='weight'
const ok=data=>({state:'OK',data})
const messages=[
  {role:'system',content:'根据角色语言风格选择最合适的普通提醒。仅输出一个选项数字 1、2 或 3，不生成额外文案。'},
  {role:'user',content:JSON.stringify({style:'合成角色风格',choices:ROLE_REMINDER_TEMPLATES.weight.map((text,index)=>({number:index+1,text}))})}
]
function fixture({denied=false,badPrompt=false,refusePending=false,invalidOutput=false,retry=false,staleAt=0,forgedDispatch=false}={}){
  const timeline=[],attempts=[]
  let requests=0,dispatchChecks=0
  const adapter=createKanataP7NativeChatSession({adopt:async()=>({state:'READY',lease:'fixture-role',revision:1}),
    execute:async({command})=>{
      timeline.push(command.type)
      if(command.type==='prepareLifeReminder')return denied?ok({moduleId,status:'unselected'}):
        ok({moduleId,status:'ready',ticket,messages:badPrompt?[messages[0],{role:'user',content:'forged personal data'}]:messages})
      if(command.type==='recordLifeReminderAttempt'){
        assert.equal(command.ticket,ticket)
        const attempt=JSON.parse(command.attemptJson);attempts.push(attempt)
        if(refusePending&&attempt.status==='pending')return {state:'REFUSED'}
        return ok({moduleId,attemptId:attempt.id,status:attempt.status})
      }
      if(command.type==='verifyLifeReminderDispatch'){
        assert.equal(command.ticket,ticket);assert.equal(command.attemptId,attempts.at(-1).id)
        assert.equal(attempts.at(-1).status,'pending')
        dispatchChecks++
        return ok({moduleId,attemptId:forgedDispatch?'attempt-11111111-1111-1111-1111-111111111111':command.attemptId,status:staleAt===dispatchChecks?'stale':'ready'})
      }
      if(command.type==='finishLifeReminder'){
        assert.equal(command.ticket,ticket);assert.equal(command.selection,'2')
        return ok({moduleId,status:'succeeded',body:ROLE_REMINDER_TEMPLATES.weight[1]})
      }
      assert.fail('unexpected command '+command.type)
    }})
  const complete=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',model:'p7-offline-rehearsal',apiKey:'fixture'}),async(url,options)=>{
    requests++;timeline.push('HTTP')
    const body=JSON.parse(options.body)
    assert.equal(body.max_tokens,retry&&requests===2?128:64)
    assert.equal(attempts.at(-1).status,'pending')
    assert.equal(url,'https://p7-provider.invalid/v1/chat/completions')
    if(retry&&requests===1)return new Response(JSON.stringify({choices:[{message:{content:'partial'},finish_reason:'length'}],usage:{prompt_tokens:9,completion_tokens:7}}),{headers:{'content-type':'application/json'}})
    const content=invalidOutput?'未经允许的自由文案':'2'
    if(body.stream)return new Response('data: '+JSON.stringify({choices:[{delta:{content},finish_reason:'stop'}],usage:{prompt_tokens:9,completion_tokens:1}})+'\n\ndata: [DONE]\n\n',{headers:{'content-type':'text/event-stream'}})
    return new Response(JSON.stringify({choices:[{message:{content},finish_reason:'stop'}],usage:{prompt_tokens:9,completion_tokens:1}}),{headers:{'content-type':'application/json'}})
  })
  return {adapter,timeline,attempts,requests:()=>requests,async run(){
    adapter.resume();assert(await adapter.adopt('chat'))
    return runKanataP7NativeRoleReminder({execute:adapter.execute,complete,moduleId,signal:new AbortController().signal,current:()=>true})
  }}
}

test('actual detailed transport sends only two authorized prompt messages after the durable pending receipt',async()=>{
  const f=fixture()
  assert.deepEqual(await f.run(),{status:'succeeded',body:ROLE_REMINDER_TEMPLATES.weight[1],recorded:true})
  assert.deepEqual(f.timeline,['prepareLifeReminder','recordLifeReminderAttempt','verifyLifeReminderDispatch','HTTP','recordLifeReminderAttempt','finishLifeReminder'])
  assert.equal(f.attempts[1].usage.promptTokens,9)
  assert.equal(f.attempts[1].id,f.attempts[0].id)
})
test('explicitly unselected module never calls provider, while malformed prompt and refused pending fail closed',async()=>{
  const denied=fixture({denied:true})
  assert.deepEqual(await denied.run(),{status:'unselected',body:'',recorded:false})
  assert.equal(denied.requests(),0)
  for(const settings of [{badPrompt:true},{refusePending:true}]){
    const f=fixture(settings);await assert.rejects(f.run(),/UNAVAILABLE|REFUSED/);assert.equal(f.requests(),0)
    assert(!f.timeline.includes('finishLifeReminder'))
  }
})
test('untrusted free-text output is never shown or finalized as a reminder; bounded truncation retry separately recorded',async()=>{
  const invalid=fixture({invalidOutput:true})
  await assert.rejects(invalid.run(),/REFUSED/)
  assert.equal(invalid.requests(),1);assert(!invalid.timeline.includes('finishLifeReminder'))
  const retry=fixture({retry:true});assert.equal((await retry.run()).recorded,true)
  assert.deepEqual(retry.attempts.map(a=>a.status),['pending','failed','pending','succeeded'])
  assert.notEqual(retry.attempts[0].id,retry.attempts[2].id)
})
test('native safe templates exactly match the JS notification choices and no generic SQL capability',()=>{
  const source=readFileSync(new URL('../android/app/src/main/java/com/yubin/formyself/KanataP7NativeRoleReminder.java',import.meta.url),'utf8')
  for(const [module,choices] of Object.entries(ROLE_REMINDER_TEMPLATES)){
    const m=new RegExp('"'+module+'",List\\.of\\(([^)]+)\\)').exec(source)
    assert(m);assert.deepEqual(JSON.parse('['+m[1]+']'),choices)
  }
})

test('revocation after durable pending and before transport settles zero usage and never dispatches',async()=>{
  const f=fixture({staleAt:1})
  await assert.rejects(f.run(),/LIFE_PERMISSION_REVISED/)
  assert.equal(f.requests(),0)
  assert.deepEqual(f.attempts.map(a=>a.status),['pending','failed'])
  assert.equal(f.attempts[1].usage,null)
  assert.equal(f.attempts[1].errorCode,'LIFE_PERMISSION_REVISED')
  assert(!f.timeline.includes('finishLifeReminder'))
})
test('a forged dispatch receipt cannot authorize a transport',async()=>{
  const f=fixture({forgedDispatch:true})
  await assert.rejects(f.run(),/UNAVAILABLE|REFUSED/)
  assert.equal(f.requests(),0)
  assert(!f.timeline.includes('finishLifeReminder'))
})
test('revocation before a retry prohibits the second physical dispatch',async()=>{
  const f=fixture({retry:true,staleAt:2})
  await assert.rejects(f.run(),/LIFE_PERMISSION_REVISED/)
  assert.equal(f.requests(),1)
  assert.deepEqual(f.attempts.map(a=>a.status),['pending','failed','pending','failed'])
  assert.equal(f.attempts.at(-1).usage,null)
  assert(!f.timeline.includes('finishLifeReminder'))
})
