import test from 'node:test'
import assert from 'node:assert/strict'
import { runKanataP7NativeFullReply,runKanataP7NativeGroupReply } from '../src/application/kanataP7NativeFullReply.js'
import { createDetailedCompletion } from '../src/platform/ai/completion.js'

const scope={worldId:'w',conversationId:'c',sourceId:'s'}
const bound={worldId:'w',conversationId:'c'}
const prompt=[{role:'system',content:'test context'},{role:'user',content:'test source'}]
const ticket='00000000-0000-4000-8000-000000000000'
const response=(content='complete',finish_reason='stop')=>new Response(JSON.stringify({choices:[{message:{content},finish_reason}],usage:{prompt_tokens:3,completion_tokens:2}}),{headers:{'content-type':'application/json'}})
function fixture({refuse='',revoke='',stored='complete',content='complete',firstTruncated=false}={}){
  const log=[],controller=new AbortController()
  let requests=0
  const complete=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',apiKey:'synthetic',model:'test'}),async()=>{
    log.push('provider');requests++
    return firstTruncated&&requests===1?response('partial','length'):response(content)
  })
  const execute=async(module,command)=>{
    assert.equal(module,'chat')
    assert.equal(command.worldId,'w');assert.equal(command.conversationId,'c')
    if(command.type==='prepareFullReply'){log.push('prepare');return {...bound,sourceId:'s',ticket,messages:prompt}}
    if(command.type==='recordFullReplyAttempt'){
      assert.equal(command.ticket,ticket)
      const attempt=JSON.parse(command.attemptJson)
      log.push(attempt.status)
      if(refuse===attempt.status)throw Error('no usage acknowledgement')
      if(revoke===attempt.status)controller.abort()
      return {...bound,attemptId:attempt.id,status:attempt.status}
    }
    if(command.type==='commitFullReply'){
      assert.equal(command.ticket,ticket);assert.equal(command.responseContent,content.trim())
      log.push('commit')
      if(revoke==='commit')controller.abort()
      return {...bound,sourceId:'s',messageId:'a'}
    }
    if(command.type==='readConversation'){log.push('readback');return {...bound,messages:[{id:'a',role:'assistant',text:stored}]}}
    throw Error('unexpected '+command.type)
  }
  return {log,controller,get requests(){return requests},options:{execute,complete,scope,signal:controller.signal,current:()=>!controller.signal.aborted,
    beforeCommit:()=>log.push('uncertain'),onReceipt:id=>{assert.equal(id,'a');log.push('receipt')}}}
}
test('actual detailed provider records both usage receipts before native commit and exact readback',async()=>{
  const f=fixture()
  const result=await runKanataP7NativeFullReply(f.options)
  assert.equal(result.verified,true)
  assert.deepEqual(f.log,['prepare','pending','provider','succeeded','uncertain','commit','receipt','readback'])
})
test('one explicitly authorized truncation retry retains separate accounting, no duplicate commit',async()=>{
  const f=fixture({firstTruncated:true})
  assert.equal((await runKanataP7NativeFullReply(f.options)).verified,true)
  assert.deepEqual(f.log,['prepare','pending','provider','failed','pending','provider','succeeded','uncertain','commit','receipt','readback'])
})
test('lost pending receipt prevents the provider request',async()=>{
  const f=fixture({refuse:'pending'})
  await assert.rejects(runKanataP7NativeFullReply(f.options),/no usage acknowledgement/)
  assert.equal(f.requests,0);assert.deepEqual(f.log,['prepare','pending'])
})
test('missing final usage receipt prevents commit without a second provider request',async()=>{
  const f=fixture({refuse:'succeeded'})
  await assert.rejects(runKanataP7NativeFullReply(f.options),/no usage acknowledgement/)
  assert.equal(f.requests,1);assert.deepEqual(f.log,['prepare','pending','provider','succeeded'])
})
test('lifecycle revocation at usage or commit cannot continue to further operations',async()=>{
  for(const phase of ['pending','succeeded','commit']){
    const f=fixture({revoke:phase})
    await assert.rejects(runKanataP7NativeFullReply(f.options),/ABORTED/)
    assert.equal(f.log.at(-1),phase)
    assert.equal(f.log.includes('uncertain'),phase==='commit')
    assert.ok(f.requests<=1)
  }
})
test('same assistant ID with mismatched content is not verified',async()=>{
  const f=fixture({stored:'wrong'})
  assert.equal((await runKanataP7NativeFullReply(f.options)).verified,false)
  assert.deepEqual(f.log.slice(-4),['uncertain','commit','receipt','readback'])
})
test('a bypassed, forged or out-of-order provider completion cannot reach commit',async()=>{
  for(const mode of ['skip','wrong','out-of-order','swallow']){
    const f=fixture()
    const complete=async({onAttempt})=>{
      if(mode==='wrong'){await onAttempt({id:'1',status:'pending'});await onAttempt({id:'1',status:'succeeded'})}
      if(mode==='out-of-order')await onAttempt({id:'1',status:'succeeded'})
      if(mode==='swallow'){try{await onAttempt({id:'1',status:'failed'})}catch{}}
      return {content:'complete',attemptId:'other'}
    }
    await assert.rejects(runKanataP7NativeFullReply({...f.options,complete}),/P7_PROVIDER_USAGE_REFUSED/)
    assert.equal(f.log.includes('commit'),false)
  }
})

test('known M5 one-bubble normalization permits both exact daily and roleplay text, not altered content',async()=>{
  const content='First paragraph\n  \nSecond paragraph'
  for(const stored of [content,'First paragraph\n\nSecond paragraph']){
    const f=fixture({content,stored})
    assert.equal((await runKanataP7NativeFullReply(f.options)).verified,true)
  }
  const wrong=fixture({content,stored:'First paragraph'})
  assert.equal((await runKanataP7NativeFullReply(wrong.options)).verified,false)
})

test('group provider handoff serializes two roles and stops before duplicate or revoked work',async()=>{
  for(const mode of ['ok','duplicate','missing-final']){
    const controller=new AbortController(),log=[],saved=[]
    let i=0
    const complete=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',apiKey:'synthetic',model:'test'}),async()=>{
      log.push('provider-'+i);return response('role '+i)
    })
    const execute=async(module,c)=>{
      assert.equal(module,'chat')
      if(c.type==='prepareGroupReply'){
        log.push('prepare-'+i)
        return {...bound,sourceId:'s',ticket,speakerId:mode==='duplicate'?'role0':'role'+i,index:i,count:2,messages:prompt}
      }
      if(c.type==='recordGroupReplyAttempt'){
        const a=JSON.parse(c.attemptJson);log.push(a.status+'-'+i)
        if(mode==='missing-final'&&i===1&&a.status==='succeeded')throw Error('lost usage')
        return {...bound,attemptId:a.id,status:a.status}
      }
      if(c.type==='commitGroupReply'){
        log.push('commit-'+i);const id='r'+i
        saved.push({id,role:'assistant',text:c.responseContent})
        const result={...bound,sourceId:'s',messageId:id,speakerId:'role'+i,remaining:1-i};i++;return result
      }
      if(c.type==='readConversation'){log.push('readback');return {...bound,messages:[...saved]}}
      throw Error('unexpected command')
    }
    const opts={execute,complete,scope,signal:controller.signal,current:()=>true,beforeCommit:()=>{},onReceipt:()=>{}}
    if(mode==='ok'){
      assert.equal((await runKanataP7NativeGroupReply(opts)).verified,true)
      assert.deepEqual(log,['prepare-0','pending-0','provider-0','succeeded-0','commit-0','readback','prepare-1','pending-1','provider-1','succeeded-1','commit-1','readback'])
    }else{
      await assert.rejects(runKanataP7NativeGroupReply(opts));assert.equal(saved.length,1)
      assert.ok(!log.includes('commit-1'));if(mode==='duplicate')assert.ok(!log.includes('provider-1'))
    }
  }
})
