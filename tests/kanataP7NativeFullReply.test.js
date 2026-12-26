import test from 'node:test'
import assert from 'node:assert/strict'
import { runKanataP7NativeFullReply,runKanataP7NativeGroupReply,runKanataP7NativeDeferredReply,runKanataP7NativeDeferredGroupReply } from '../src/application/kanataP7NativeFullReply.js'
import { createDetailedCompletion } from '../src/platform/ai/completion.js'
import { createNativeConfiguredCompletion } from '../src/platform/ai/nativeConfiguredCompletion.js'

const scope={worldId:'w',conversationId:'c',sourceId:'s'}
const bound={worldId:'w',conversationId:'c'}
const prompt=[{role:'system',content:'test context'},{role:'user',content:'test source'}]
const ticket='00000000-0000-4000-8000-000000000000'
const response=(content='complete',finish_reason='stop')=>new Response(JSON.stringify({choices:[{message:{content},finish_reason}],usage:{prompt_tokens:3,completion_tokens:2}}),{headers:{'content-type':'application/json'}})
function fixture({refuse='',revoke='',stored='complete',content='complete',firstTruncated=false,staleAt=0,forgedDispatch=false}={}){
  const log=[],controller=new AbortController()
  let requests=0,checks=0,pendingId=null,terminalAttempts=[]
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
      if(attempt.status==='pending')pendingId=attempt.id
      else terminalAttempts.push(attempt)
      if(refuse===attempt.status)throw Error('no usage acknowledgement')
      if(revoke===attempt.status)controller.abort()
      return {...bound,attemptId:attempt.id,status:attempt.status}
    }
    if(command.type==='verifyFullReplyDispatch'){
      assert.equal(command.ticket,ticket);assert.equal(command.attemptId,pendingId);log.push('dispatch');checks++
      return {...bound,attemptId:forgedDispatch?'forged':command.attemptId,status:checks===staleAt?'stale':'ready'}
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
  return {log,controller,terminalAttempts,get requests(){return requests},options:{execute,complete,scope,signal:controller.signal,current:()=>!controller.signal.aborted,
    beforeCommit:()=>log.push('uncertain'),onReceipt:id=>{assert.equal(id,'a');log.push('receipt')}}}
}
test('actual detailed provider records both usage receipts before native commit and exact readback',async()=>{
  const f=fixture()
  const result=await runKanataP7NativeFullReply(f.options)
  assert.equal(result.verified,true)
  assert.deepEqual(f.log,['prepare','pending','dispatch','provider','succeeded','uncertain','commit','receipt','readback'])
})
test('one explicitly authorized truncation retry retains separate accounting, no duplicate commit',async()=>{
  const f=fixture({firstTruncated:true})
  assert.equal((await runKanataP7NativeFullReply(f.options)).verified,true)
  assert.deepEqual(f.log,['prepare','pending','dispatch','provider','failed','pending','dispatch','provider','succeeded','uncertain','commit','receipt','readback'])
})
test('lost pending receipt prevents the provider request',async()=>{
  const f=fixture({refuse:'pending'})
  await assert.rejects(runKanataP7NativeFullReply(f.options),/no usage acknowledgement/)
  assert.equal(f.requests,0);assert.deepEqual(f.log,['prepare','pending'])
})
test('missing final usage receipt prevents commit without a second provider request',async()=>{
  const f=fixture({refuse:'succeeded'})
  await assert.rejects(runKanataP7NativeFullReply(f.options),/no usage acknowledgement/)
  assert.equal(f.requests,1);assert.deepEqual(f.log,['prepare','pending','dispatch','provider','succeeded'])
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
  for(const mode of ['ok','duplicate','missing-final','stale-second']){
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
      if(c.type==='verifyGroupReplyDispatch'){
        log.push('dispatch-'+i)
        return {...bound,attemptId:c.attemptId,status:mode==='stale-second'&&i===1?'stale':'ready'}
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
      assert.deepEqual(log,['prepare-0','pending-0','dispatch-0','provider-0','succeeded-0','commit-0','readback','prepare-1','pending-1','dispatch-1','provider-1','succeeded-1','commit-1','readback'])
    }else{
      await assert.rejects(runKanataP7NativeGroupReply(opts));assert.equal(saved.length,1)
      assert.ok(!log.includes('commit-1'));if(mode==='duplicate'||mode==='stale-second')assert.ok(!log.includes('provider-1'))
    }
  }
})

test('post-pending private reply revocation refuses the physical transport and retains failed zero-measured terminal usage',async()=>{
  const f=fixture({staleAt:1})
  await assert.rejects(runKanataP7NativeFullReply(f.options),/CHAT_CONTEXT_REVISED/)
  assert.equal(f.requests,0)
  assert.deepEqual(f.log,['prepare','pending','dispatch','failed'])
  const terminal=f.terminalAttempts[0]
  assert.equal(terminal.errorCode,'CHAT_CONTEXT_REVISED');assert.equal(terminal.usage,null);assert.equal(terminal.estimatedOutputTokens,0)
})
test('private dispatch rechecks after a truncation, never sends a revoked second physical request',async()=>{
  const f=fixture({firstTruncated:true,staleAt:2})
  await assert.rejects(runKanataP7NativeFullReply(f.options),/CHAT_CONTEXT_REVISED/)
  assert.equal(f.requests,1)
  assert.deepEqual(f.log,['prepare','pending','dispatch','provider','failed','pending','dispatch','failed'])
  assert.equal(f.terminalAttempts[1].usage,null)
})
test('a forged dispatch receipt cannot authorize any reply request',async()=>{
  const f=fixture({forgedDispatch:true})
  await assert.rejects(runKanataP7NativeFullReply(f.options), /P7_PROVIDER_USAGE_REFUSED/)
  assert.equal(f.requests,0);assert.ok(!f.log.includes('commit'))
})


test('deferred full reply performs the actual detailed provider flow only after native due claim',async()=>{
  for(const mode of ['ready','not-ready','stale','lost-pending','lost-commit']){
    const f=fixture({staleAt:mode==='stale'?1:0,refuse:mode==='lost-pending'?'pending':''})
    const original=f.options.execute
    let terminal=0
    const execute=async(module,command)=>{
      if(command.type==='prepareDeferredFullReply'){
        f.log.push('due-claim')
        if(mode==='not-ready')return {...bound,sourceId:'s',status:'not-ready'}
        return original(module,{...command,type:'prepareFullReply'})
      }
      if(command.type==='finishDeferredFailure'){
        assert.equal(command.ticket,ticket);terminal++;f.log.push('task-failed')
        return {...bound,sourceId:'s',status:'failed'}
      }
      if(command.type==='commitFullReply'&&mode==='lost-commit'){
        await original(module,command);throw Error('lost commit acknowledgement')
      }
      return original(module,command)
    }
    if(mode.startsWith('lost')){
      await assert.rejects(runKanataP7NativeDeferredReply({...f.options,execute}),/acknowledgement/)
      assert.equal(terminal,0)
      assert.equal(f.requests,mode==='lost-commit'?1:0)
    }else{
      const result=await runKanataP7NativeDeferredReply({...f.options,execute})
      assert.equal(result.state,mode==='ready'?'complete':mode==='stale'?'failed':'not-ready')
      assert.equal(f.requests,mode==='ready'?1:0)
      assert.equal(terminal,mode==='stale'?1:0)
      if(mode==='ready')assert.equal(result.verified,true)
    }
    assert.equal(f.log.filter(x=>x==='due-claim').length,1)
    assert.ok(f.log.filter(x=>x==='commit').length<=1)
  }
})

test('explicit immediate override asks only its native authorizer, retaining cancelled task on failure',async()=>{
  for(const stale of [false,true]){
    const f=fixture({staleAt:stale?1:0}),original=f.options.execute
    let claimed=0,finished=0
    const execute=async(module,command)=>{
      if(command.type==='prepareImmediateDeferredReply'){claimed++;return original(module,{...command,type:'prepareFullReply'})}
      if(command.type==='finishDeferredFailure'){finished++;return {...bound,sourceId:'s',status:'cancelled'}}
      assert.notEqual(command.type,'prepareDeferredFullReply')
      return original(module,command)
    }
    const result=await runKanataP7NativeDeferredReply({...f.options,execute},true)
    assert.equal(result.state,stale?'failed':'complete');assert.equal(claimed,1);assert.equal(finished,stale?1:0)
    assert.equal(f.requests,stale?0:1)
  }
})

test('deferred group native claim is consumed once; exact role prefix persists, final task completion or known failure',async()=>{
  for(const mode of ['due','immediate','not-ready','second-stale','second-lost-commit']){
    const log=[],saved=[],controller=new AbortController();let index=0,terminal=0
    const complete=createDetailedCompletion(()=>({endpoint:'https://p7-provider.invalid/v1/chat/completions',apiKey:'synthetic',model:'test'}),async()=>{
      log.push('provider-'+index);return response('role '+index)
    })
    const execute=async(module,c)=>{
      assert.equal(module,'chat')
      if(c.type==='prepareDeferredGroupReply'||c.type==='prepareImmediateDeferredGroupReply'){
        assert.equal(index,0);assert.equal(c.type,mode==='immediate'?'prepareImmediateDeferredGroupReply':'prepareDeferredGroupReply')
        log.push('claim')
        if(mode==='not-ready')return {...bound,sourceId:'s',status:'not-ready'}
        return {...bound,sourceId:'s',ticket,speakerId:'actor0',index:0,count:2,messages:prompt}
      }
      if(c.type==='prepareGroupReply'){
        assert.equal(index,1);log.push('prepare-1')
        return {...bound,sourceId:'s',ticket,speakerId:'actor1',index:1,count:2,messages:prompt}
      }
      if(c.type==='recordGroupReplyAttempt'){
        const attempt=JSON.parse(c.attemptJson);log.push(attempt.status+'-'+index)
        return {...bound,attemptId:attempt.id,status:attempt.status}
      }
      if(c.type==='verifyGroupReplyDispatch'){
        log.push('dispatch-'+index)
        return {...bound,attemptId:c.attemptId,status:mode==='second-stale'&&index===1?'stale':'ready'}
      }
      if(c.type==='commitGroupReply'){
        const id='group-'+index,speakerId='actor'+index,remaining=1-index
        saved.push({role:'assistant',id,text:c.responseContent});log.push('commit-'+index)
        if(mode==='second-lost-commit'&&index===1)throw Error('commit receipt lost')
        index++
        return {...bound,sourceId:'s',messageId:id,speakerId,remaining}
      }
      if(c.type==='finishDeferredGroupFailure'){
        terminal++;log.push('settle');assert.equal(index,1)
        return {...bound,sourceId:'s',status:'failed'}
      }
      if(c.type==='readConversation')return {...bound,messages:[...saved]}
      throw Error('unrecognized command '+c.type)
    }
    const options={execute,complete,scope,signal:controller.signal,current:()=>true,beforeCommit:()=>{},onReceipt:()=>{}}
    if(mode==='second-lost-commit'){
      await assert.rejects(runKanataP7NativeDeferredGroupReply(options),/commit receipt lost/)
      assert.equal(terminal,0);assert.equal(saved.length,2)
    }else{
      const result=await runKanataP7NativeDeferredGroupReply(options,mode==='immediate')
      assert.equal(result.state,mode==='not-ready'?'not-ready':mode==='second-stale'?'failed':'complete')
      assert.equal(saved.length,mode==='not-ready'?0:mode==='second-stale'?1:2)
      assert.equal(terminal,mode==='second-stale'?1:0)
      if(result.state==='complete')assert.equal(result.verified,true)
    }
    assert.equal(log.filter(x=>x==='claim').length,1)
    assert.equal(log.filter(x=>x==='provider-1').length,mode==='due'||mode==='immediate'||mode==='second-lost-commit'?1:0)
  }
})

test('signed foreground due consumer skips current selected scope and executes bounded offscreen native reply exactly once',async()=>{
  const {createKanataP7NativeDueConsumer}=await import('../src/application/kanataP7NativeDueConsumer.js')
  const f=fixture(),original=f.options.execute,selected={worldId:'a',conversationId:'selected'},scans=[],uncertain=[],verified=[]
  let completed=false
  const execute=async(module,command)=>{
    if(command.type==='listDueDeferredScopes'){
      scans.push(command)
      return scans.length===1?{entries:[selected,bound],cursor:bound}:{entries:[]}
    }
    assert.equal(command.worldId,bound.worldId);assert.equal(command.conversationId,bound.conversationId)
    if(command.type==='inspectDeferredReply')return {...bound,status:completed?'succeeded':'pending',sourceId:'s',checkAt:100}
    if(command.type==='inspectConversationKind')return {...bound,kind:'private'}
    if(command.type==='prepareDeferredFullReply')return original(module,{...command,type:'prepareFullReply'})
    const result=await original(module,command)
    if(command.type==='commitFullReply')completed=true
    return result
  }
  const consumer=createKanataP7NativeDueConsumer({execute,complete:f.options.complete,selected:scope=>scope.worldId===selected.worldId})
  const controller=new AbortController()
  const owner={current:()=>true,signal:controller.signal,beforeCommit:s=>uncertain.push(s),onVerified:s=>verified.push(s)}
  assert.deepEqual(await consumer.run(owner),{succeeded:1,failed:0})
  assert.deepEqual(await consumer.run(owner),{succeeded:0,failed:0})
  assert.equal(f.requests,1);assert.equal(scans.length,2)
  assert.deepEqual(scans[1],{type:'listDueDeferredScopes',cursorWorldId:bound.worldId,cursorConversationId:bound.conversationId})
  assert.deepEqual(uncertain,[bound]);assert.deepEqual(verified,[bound]);assert.equal(f.log.filter(x=>x==='commit').length,1)
  controller.abort()
  await assert.rejects(consumer.run(owner),/OWNER_CHANGED/)
  assert.equal(f.requests,1)
})

test('configured transport composes with existing full reply proof; config revocation after native proof prevents provider and commit',async()=>{
  for(const revoke of [false,true]){
    const f=fixture()
    let revision=1
    const complete=createNativeConfiguredCompletion({
      readRuntime:()=>({sessionId:'session-fixture',scopeId:'scope-fixture',authEpoch:1,configurationRevision:revision,
        credentialStatus:'saved',endpoint:'https://p7-provider.invalid/v1',credentialRef:'credential-fixture',model:'test'}),
      isCurrent:binding=>binding.configurationRevision===revision,
      transport:async()=>{f.log.push('provider');return response()}
    })
    const execute=async(module,command)=>{
      const result=await f.options.execute(module,command)
      if(revoke&&command.type==='verifyFullReplyDispatch')revision++
      return result
    }
    if(revoke){
      await assert.rejects(runKanataP7NativeFullReply({...f.options,complete,execute}),/P7_PROVIDER_RUNTIME_REVOKED/)
      assert.deepEqual(f.log,['prepare','pending','dispatch','failed'])
    }else{
      assert.equal((await runKanataP7NativeFullReply({...f.options,complete,execute})).verified,true)
      assert.deepEqual(f.log,['prepare','pending','dispatch','provider','succeeded','uncertain','commit','receipt','readback'])
    }
  }
})
