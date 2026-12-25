// @ts-check
// Disposable signed proof computation, never a production command or model.
// Two actual instances of the same card must keep world-specific evidence,
// memories, relationships and event effects isolated even after revocation.
import { createKanataCharacterRepository } from '../features/chat/storage/sqlite/kanataCharacterRepository.js'
import { createKanataConversationRepository } from '../features/chat/storage/sqlite/kanataConversationRepository.js'
import { createKanataWorldRepository } from '../features/chat/storage/sqlite/kanataWorldRepository.js'
import { createKanataMessageRepository } from '../features/chat/storage/sqlite/kanataMessageRepository.js'
import { createKanataMemoryRepository } from '../features/chat/storage/sqlite/kanataMemoryRepository.js'
import { createKanataEventRepository } from '../features/chat/storage/sqlite/kanataEventRepository.js'
import { validId } from '../features/chat/storage/sqlite/kanataRepositoryValues.js'
/** @typedef {import('../platform/storage/kanataSqliteTypes').KanataSqliteOperation} Operation */
/** @typedef {{worldId:string,instanceId:string,conversationId:string}} Scope */
/** @typedef {{source:string,memory:string,relationship:string,event:string}} Side */
/** @typedef {{a:Side,b:Side}} Proof */
/** @typedef {{stage:'seed'|'read'|'delete'|'deleted-read',a:Scope,b:Scope,proof?:Proof}} Request */
/** @param {unknown} condition */
function need(condition){if(!condition)throw Error('P7_WORLD_ISOLATION_REFUSED')}
/** @param {()=>Promise<unknown>} work @param {RegExp} pattern */
async function refused(work,pattern){
  try{await work()}catch(error){if(pattern.test(String(/** @type {Error} */(error).message)))return;throw error}
  throw Error('P7_WORLD_ISOLATION_EXPECTED_DENIAL')
}
/** @param {number|undefined} actual @param {number} expected */
function near(actual,expected){return typeof actual==='number'&&Math.abs(actual-expected)<1e-9}
const A='P7 合成世界甲', B='P7 合成世界乙'
/** @param {{request:Request,operation:Operation,assertOwner:()=>void,tools:{id:()=>string,clock:()=>number}}} input */
export async function runKanataP7NativeWorldIsolationFixture({request,operation,assertOwner,tools}){
  assertOwner()
  const {stage,a,b}=request
  need(['seed','read','delete','deleted-read'].includes(stage)&&a&&b
    &&[a,b].every(s=>Object.keys(s).sort().join(',')==='conversationId,instanceId,worldId'&&Object.values(s).every(validId))
    &&a.worldId!==b.worldId&&a.instanceId!==b.instanceId&&a.conversationId!==b.conversationId)
  return operation.transaction(async tx=>{
    /** @type {import('../platform/storage/kanataSqliteTypes').KanataSqliteTransaction} */
    const guarded={async query(sql,args){assertOwner();const result=await tx.query(sql,args);assertOwner();return result},
      async execute(sql,args){assertOwner();const result=await tx.execute(sql,args);assertOwner();return result}}
    /** @type {Operation} */
    const op={transaction:async action=>{assertOwner();const result=await action(guarded);assertOwner();return result},
      health:()=>{throw Error('P7_WORLD_ISOLATION_HEALTH_REFUSED')}}
    const characters=createKanataCharacterRepository(op),worlds=createKanataWorldRepository(op),conversations=createKanataConversationRepository(op)
    const messages=createKanataMessageRepository(op,tools),memories=createKanataMemoryRepository(op,tools.id),events=createKanataEventRepository(op,tools)
    const ai=await characters.getInstance(a.worldId,a.instanceId),bi=await characters.getInstance(b.worldId,b.instanceId)
    const aw=await worlds.get(a.worldId),bw=await worlds.get(b.worldId)
    const ac=await conversations.get(a),bc=await conversations.get(b)
    if(!ai||!bi||!aw||!bw||!ac||!bc)throw Error('P7_WORLD_ISOLATION_REFUSED')
    need(ai.cardId===bi.cardId&&ai.cardVersionId===bi.cardVersionId&&aw.identity.userId===bw.identity.userId
      &&!aw.world.archived&&!bw.world.archived&&ac.type==='private'&&bc.type==='private'
      &&ac.participantIds.length===2&&ac.participantIds.includes(a.instanceId)&&ac.participantIds.includes(aw.identity.id)
      &&bc.participantIds.length===2&&bc.participantIds.includes(b.instanceId)&&bc.participantIds.includes(bw.identity.id))
    const now=tools.clock()
    need(Number.isSafeInteger(now)&&now>=0)
    /** @param {Scope} scope @param {typeof aw.identity} identity @param {string} label @param {'support'|'conflict'} kind */
    const seed=async(scope,identity,label,kind)=>{
      const {worldId,instanceId,conversationId}=scope
      const source=tools.id(),turn=tools.id(),memory=tools.id()
      await messages.insert({id:source,worldId,conversationId,role:'user',senderType:'user',senderId:identity.id,
        senderNameSnapshot:identity.displayName,content:label+' 消息来源',createdAt:now,revision:1,status:'complete',turnId:turn,batchId:turn,lifeSources:[]})
      const ref={messageId:source,revision:1}
      await memories.save({id:memory,worldId,ownerType:'character',ownerId:instanceId,layer:'L3',key:label+' 记忆键',content:label+' 私有记忆',
        sourceRefs:[ref],status:'active',revision:1,visibility:'private',knownBy:[instanceId],conversationId},null)
      const related=(await events.relationshipContext(worldId,{instanceId,group:false},64000)).relationships.find(r=>r.toId===identity.id)
      const relationship=related?.id??tools.id()
      if(related)need(near(related.dimensions?.trust,0)&&near(related.dimensions?.understanding,0)
        &&near(related.dimensions?.intimacy,0)&&!(await events.relationshipEvents(worldId,relationship)).entries.length)
      else await events.createRelationship({id:relationship,worldId,fromId:instanceId,toId:identity.id,kind:'friend',trustBaseline:'new',
        publicSummary:label+' 关系',dimensions:{trust:0,intimacy:0,understanding:0},sourceEventIds:[],dimensionRuleVersion:1,revision:1})
      const {id:event}=await events.proposeAcknowledged({worldId,participantIds:[instanceId,identity.id],sourceRefs:[ref],
        causedByEventIds:[],visibility:'private',summary:label+' 关系事件',effectiveAt:now,causality:'explicit',kind,action:{relationshipId:relationship}},tools.id())
      await events.commitAcknowledged(worldId,event,1)
      return {source,memory,relationship,event}
    }
    /** @type {Proof} */
    let proof
    if(stage==='seed'){
      need(!request.proof)
      proof={a:await seed(a,aw.identity,A,'support'),b:await seed(b,bw.identity,B,'conflict')}
    }else{
      if(!request.proof||Object.keys(request.proof).sort().join(',')!=='a,b'
          ||[request.proof.a,request.proof.b].some(s=>Object.keys(s).sort().join(',')!=='event,memory,relationship,source'||!Object.values(s).every(validId)))
        throw Error('P7_WORLD_ISOLATION_REFUSED')
      proof=request.proof
    }
    need(new Set([...Object.values(proof.a),...Object.values(proof.b)]).size===8)
    /** @param {Scope} scope @param {Side} own @param {Side} foreign @param {string} label @param {number} trust @param {number} understand @param {boolean} gone */
    const verify=async(scope,own,foreign,label,trust,understand,gone)=>{
      const {worldId,instanceId}=scope
      const context={worldId,instanceId}
      if(gone)await refused(()=>memories.readFor(context,own.memory),/MEMORY_(UNAVAILABLE|CONTEXT_DENIED)|SOURCE_STALE/)
      else{
        const mem=await memories.readFor(context,own.memory)
        need(mem.content===label+' 私有记忆'&&mem.status==='active')
        const resolved=await memories.resolveSource(context,own.memory,{messageId:own.source,revision:1})
        need(resolved.content===label+' 消息来源'&&resolved.conversationId===scope.conversationId)
      }
      await refused(()=>memories.readFor(context,foreign.memory),/MEMORY_(UNAVAILABLE|CONTEXT_DENIED)|SOURCE_STALE/)
      need(await events.relationship(worldId,foreign.relationship)===null)
      const rel=await events.relationship(worldId,own.relationship)
      need(rel?.fromId===instanceId&&rel.toId===(worldId===a.worldId?aw.identity.id:bw.identity.id)&&near(rel.dimensions.trust,trust)&&near(rel.dimensions.understanding,understand))
      const role=await events.relationshipContext(worldId,{instanceId,group:false},64000)
      const visible=role.relationships.find(r=>r.id===own.relationship)
      need(near(visible?.dimensions?.trust,trust)&&near(visible?.dimensions?.understanding,understand)&&!role.relationships.some(r=>r.id===foreign.relationship))
      const projection=await events.context(worldId,{instanceId,group:false},[])
      need(!projection.events.some(e=>e.id===foreign.event)&&projection.events.some(e=>e.id===own.event)===!gone)
      const event=await events.managedEvent(worldId,own.event)
      need(event&&((event.status==='committed')===!gone))
    }
    const deleted=stage==='deleted-read'
    await verify(a,proof.a,proof.b,A,deleted?0:0.03,deleted?0:0.02,deleted)
    await verify(b,proof.b,proof.a,B,-0.03,-0.01,false)
    if(stage==='delete'){
      await messages.revise(a,proof.a.source,1,{content:'',deleted:true})
      await verify(a,proof.a,proof.b,A,0,0,true)
      await verify(b,proof.b,proof.a,B,-0.03,-0.01,false)
    }
    assertOwner()
    return Object.freeze({proof,stage,cardId:ai.cardId,cardVersionId:ai.cardVersionId,deleted:stage==='delete'||deleted,isolated:true})
  })
}
