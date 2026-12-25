import test from 'node:test'
import assert from 'node:assert/strict'
import {DatabaseSync} from 'node:sqlite'
import {mkdtempSync,rmSync} from 'node:fs'
import {tmpdir} from 'node:os'
import {join} from 'node:path'
import {deflateSync} from 'node:zlib'
import {migrateKanataSchema} from '../src/features/chat/storage/sqlite/kanataSchemaMigrator.js'
import {kanataSchemaAdapter} from '../src/features/chat/storage/sqlite/kanataSchemaAdapter.js'
import {createKanataCharacterRepository} from '../src/features/chat/storage/sqlite/kanataCharacterRepository.js'
import {importKanataP7NativeCard} from '../src/application/kanataP7NativeCardImport.js'
import {sha256Text} from '../src/shared/crypto/sha256Text.js'

function operation(db,onWrite=()=>{}){
  return {async transaction(action){
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await action({
        async query(sql,args=[]){return db.prepare(sql).all(...args)},
        async execute(sql,args=[]){const affectedRows=Number(db.prepare(sql).run(...args).changes);onWrite(sql);return {affectedRows}},
      })
      db.exec('COMMIT');return result
    }catch(error){db.exec('ROLLBACK');throw error}
  }}
}

const raw={spec:'chara_card_v3',spec_version:'3.0',data:{
  name:'合成角色卡兼容专项',description:'合成描述',personality:'沉稳',mes_example:'',first_mes:'测试问候',
  extensions:{'vendor.unknown':{nested:[null,0,false,'扩展'],keep:{uri:'https://invalid.example/asset'}}},
}}
const bytes=new TextEncoder().encode(JSON.stringify(raw))
const sourceBase64=Buffer.from(bytes).toString('base64'),sourceDigest=sha256Text(sourceBase64)
const EXTENDED_VERSION='776261b5b8702878ca9cfb4aff275644de36f6b66a3bf82acac191a4b47bb212'
const FILE_LIMIT=8*1024*1024
function pngChunk(type,data){
  const head=Buffer.alloc(8);head.writeUInt32BE(data.length);head.write(type,4,'ascii')
  let crc=0xffffffff
  for(const block of [head.subarray(4),data])for(const byte of block){
    crc^=byte;for(let i=0;i<8;i++)crc=(crc&1)?(crc>>>1)^0xedb88320:crc>>>1
  }
  const tail=Buffer.alloc(4);tail.writeUInt32BE((crc^0xffffffff)>>>0)
  return Buffer.concat([head,data,tail])
}
function limitPng(card){
  const sig=Buffer.from([137,80,78,71,13,10,26,10])
  const header=Buffer.alloc(13);header.writeUInt32BE(1,0);header.writeUInt32BE(1,4);header[8]=8;header[9]=6
  const text=pngChunk('tEXt',Buffer.from('ccv3\0'+Buffer.from(JSON.stringify(card)).toString('base64'),'ascii'))
  const image=pngChunk('IDAT',deflateSync(Buffer.from([0,90,100,110,255]))),end=pngChunk('IEND',Buffer.alloc(0))
  const parts=[sig,pngChunk('IHDR',header),text,image,end]
  const len=FILE_LIMIT-parts.reduce((n,b)=>n+b.length,0)-12
  const inert=Buffer.alloc(len,120);inert.write('synthetic-note\0','ascii')
  return Buffer.concat([parts[0],parts[1],parts[2],pngChunk('tEXt',inert),parts[3],parts[4]])
}
const assertOwner=()=>{}
function options(key){let id=0;return {key,now:1800000,timeZone:'UTC',idFactory:kind=>kind+'-'+key+'-'+(++id)}}
const input=(operation,key,extra={})=>({bytes,fileName:'synthetic-card.json',mimeType:'application/json',sourceDigest,
  operation,options:options(key),assertOwner,...extra})

test('native card computation preserves source and unknown extensions, deduplicates without replacing edited current version',async t=>{
  const dir=mkdtempSync(join(tmpdir(),'p7-card-proof-')),file=join(dir,'store.db')
  let db=new DatabaseSync(file);t.after(()=>{if(db.isOpen)db.close();rmSync(dir,{recursive:true,force:true})})
  db.exec('PRAGMA foreign_keys=ON')
  const op=operation(db);await migrateKanataSchema(kanataSchemaAdapter(op))
  const first=await importKanataP7NativeCard(input(op,'test-card-first'))
  assert.equal(first.revision,1);assert.equal(first.versionId,first.originalVersionId);assert.equal(first.sourceDigest,sourceDigest)
  assert.deepEqual(Object.keys(first).sort(),['archived','cardId','originalVersionId','revision','sourceDigest','versionId'])
  const repo=createKanataCharacterRepository(op)
  const original=(await repo.versions(first.cardId,0,1)).versions[0]
  const published=await repo.publish(first.cardId,{...original.definition,summary:'更新后的合成简介'},first.versionId,options('test-card-edit'))
  const duplicate=await importKanataP7NativeCard(input(op,'test-card-dedup'))
  assert.equal(duplicate.cardId,first.cardId);assert.equal(duplicate.originalVersionId,first.originalVersionId)
  assert.equal(duplicate.versionId,published.id);assert.equal(duplicate.revision,2)
  db.close();db=new DatabaseSync(file)
  const reopened=createKanataCharacterRepository(operation(db))
  assert.equal((await reopened.definition(first.cardId)).definition.summary,'更新后的合成简介')
  const cold=(await reopened.versions(first.cardId,0,1)).versions[0]
  assert.deepEqual(cold.rawData,raw);assert.equal(cold.imported.sourceBase64,sourceBase64)
  assert.equal(db.prepare('SELECT count(*) AS n FROM character_cards').get().n,1)
  assert.equal(db.prepare('SELECT count(*) AS n FROM card_versions').get().n,2)
})

test('native card computation refuses wrong bytes and rolls back on owner revocation inside write transaction',async t=>{
  const db=new DatabaseSync(':memory:');t.after(()=>db.close());db.exec('PRAGMA foreign_keys=ON')
  await migrateKanataSchema(kanataSchemaAdapter(operation(db)))
  await assert.rejects(()=>importKanataP7NativeCard(input(operation(db),'bad-digest',{sourceDigest:'0'.repeat(64)})),/P7_CARD_IMPORT_REFUSED/)
  let live=true,writes=0
  const op=operation(db,()=>{writes++;live=false})
  await assert.rejects(()=>importKanataP7NativeCard(input(op,'revoked',{assertOwner:()=>{if(!live)throw Error('OWNER_REVOKED')}})),/OWNER_REVOKED/)
  assert.ok(writes>0)
  for(const table of ['character_cards','card_versions'])assert.equal(db.prepare('SELECT count(*) AS n FROM '+table).get().n,0)
})

test('exact separate card bundle uses native scope, chunks and catalog statements; revoked owner leaves no rows',async t=>{
  const {readFileSync}=await import('node:fs')
  const {execFileSync}=await import('node:child_process')
  const {runInNewContext}=await import('node:vm')
  const dir=mkdtempSync(join(tmpdir(),'p7-card-asset-'));t.after(()=>rmSync(dir,{recursive:true,force:true}))
  execFileSync(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',dir])
  execFileSync(process.execPath,['scripts/build-kanata-sqlite-catalog.mjs',dir])
  const asset=readFileSync(join(dir,'kanata-sqlite-native-card.js'),'utf8')
  const allowed=JSON.parse(readFileSync(join(dir,'kanata-sqlite-native-card-statements.json'),'utf8'))
  const catalog=JSON.parse(readFileSync(join(dir,'kanata-sqlite-catalog.json'),'utf8'))
  const db=new DatabaseSync(':memory:');t.after(()=>db.close());db.exec('PRAGMA foreign_keys=ON')
  await migrateKanataSchema(kanataSchemaAdapter(operation(db)))
  const scope={mode:'card-import-rehearsal',byteLength:bytes.length,fileName:'synthetic-card.json',
    mimeType:'application/json',sourceDigest,now:1800000,operationKey:'c0e333f2-1c0e-4a24-9294-e456c553b71e'}
  async function invoke(pinned,revoke=false,wire=sourceBase64){
    const used=[],statements=[];let live=true,pendingLarge=null
    db.exec('BEGIN IMMEDIATE')
    try{
      const result=await new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('card bundle timeout')),180000)
        const ok=value=>JSON.stringify({ok:true,value})
        const bridge={invoke(raw){
          const req=JSON.parse(raw);used.push(req.op)
          try{
            if(req.op==='scope')return ok(pinned)
            if(req.op==='fail'||req.op==='finish'){clearTimeout(timeout);resolve(req.op==='finish'&&!live?{op:'fail'}:req);return ok(null)}
            if(!live)return '{"ok":false}'
            if(pendingLarge)assert.ok(['largeArg','finishLarge'].includes(req.op))
            if(req.op==='current')return ok(null)
            if(req.op==='beginLarge'){
              assert.ok(['accb231ee0d1bdd5b63045696be79007922891e27b39880a9953fad68a916ffb',EXTENDED_VERSION].includes(req.id))
              const entry=catalog.statements[req.id];assert.equal(entry.arity,req.id===EXTENDED_VERSION?124:82)
              pendingLarge={id:req.id,args:[]};return ok(null)
            }
            if(req.op==='largeArg'){
              assert.equal(req.index,pendingLarge.args.length)
              assert.ok(typeof req.value!=='string'||req.value.length<=250000)
              assert.ok(raw.length<=2*1024*1024)
              pendingLarge.args.push(req.value);return ok(null)
            }
            if(req.op==='finishLarge'){
              assert.equal(pendingLarge.args.length,pendingLarge.id===EXTENDED_VERSION?124:82)
              const entry=catalog.statements[pendingLarge.id]
              statements.push({id:pendingLarge.id,mode:entry.mode,sql:entry.sql})
              const affectedRows=Number(db.prepare(entry.sql).run(...pendingLarge.args).changes)
              pendingLarge=null;if(revoke===true)live=false;return ok({affectedRows})
            }
            if(req.op==='sourceChunk'){
              assert.equal(req.count,Math.min(196608,wire.length-req.offset))
              return ok(wire.slice(req.offset,req.offset+req.count))
            }
            if(req.op==='query'||req.op==='execute'){
              const entry=catalog.statements[req.id]
              assert.ok(entry&&allowed.includes(req.id)&&entry.phase==='business'&&entry.arity===req.args.length)
              statements.push({id:req.id,mode:entry.mode,sql:entry.sql})
              if(req.op==='query'){assert.equal(entry.mode,'query');const rows=db.prepare(entry.sql).all(...req.args);if(revoke==='readback'&&statements.some(e=>e.mode==='write')&&/SELECT substr\((definition_json|raw_data_json|imported_json),/.test(entry.sql)){live=false;return '{"ok":false}'}return ok(rows)}
              assert.equal(entry.mode,'write')
              const affectedRows=Number(db.prepare(entry.sql).run(...req.args).changes)
              if(revoke===true)live=false
              return ok({affectedRows})
            }
            throw Error('unexpected card bridge action')
          }catch(e){clearTimeout(timeout);reject(e);return '{"ok":false}'}
        }}
        runInNewContext(asset,{window:{P7CardImportFixture:bridge},TextEncoder,TextDecoder,atob,btoa})
      })
      db.exec(result.op==='finish'?'COMMIT':'ROLLBACK')
      return {result,used,statements}
    }catch(e){db.exec('ROLLBACK');throw e}
  }
  const wrong=await invoke({...scope,mode:'private-reply'});assert.equal(wrong.result.op,'fail');assert.deepEqual(wrong.used,['scope','fail'])
  const revoked=await invoke(scope,true);assert.equal(revoked.result.op,'fail');assert.equal(db.prepare('SELECT count(*) AS n FROM character_cards').get().n,0)
  const completed=await invoke(scope);assert.equal(completed.result.op,'finish');assert.equal(completed.result.receipt.sourceDigest,sourceDigest)
  assert.equal(completed.result.receipt.revision,1)
  assert.ok(completed.statements.length>0)
  const duplicate=await invoke({...scope,operationKey:'c0e333f2-1c0e-4a24-9294-e456c553b71f'})
  assert.equal(duplicate.result.receipt.cardId,completed.result.receipt.cardId)
  assert.equal(db.prepare('SELECT count(*) AS n FROM character_cards').get().n,1)
  const existingRepo=createKanataCharacterRepository(operation(db))
  const original=(await existingRepo.versions(completed.result.receipt.cardId,0,1)).versions[0]
  const published=await existingRepo.publish(completed.result.receipt.cardId,{...original.definition,summary:'编辑后的卡片'},original.id,options('asset-edit'))
  const editedDuplicate=await invoke({...scope,operationKey:'c0e333f2-1c0e-4a24-9294-e456c553b724'})
  assert.equal(editedDuplicate.result.op,'finish');assert.equal(editedDuplicate.result.receipt.versionId,published.id)
  assert.equal(editedDuplicate.result.receipt.originalVersionId,original.id)
  const largeRaw=structuredClone(raw);largeRaw.data.extensions['vendor.unknown'].blob='x'.repeat(1400000)
  const largeBytes=new TextEncoder().encode(JSON.stringify(largeRaw)),largeWire=Buffer.from(largeBytes).toString('base64')
  const largeScope={...scope,byteLength:largeBytes.length,sourceDigest:sha256Text(largeWire),operationKey:'c0e333f2-1c0e-4a24-9294-e456c553b720'}
  const interrupted=await invoke(largeScope,'readback',largeWire)
  assert.equal(interrupted.result.op,'fail');assert.equal(db.prepare('SELECT count(*) AS n FROM character_cards').get().n,1)
  const large=await invoke(largeScope,false,largeWire)
  assert.equal(large.result.op,'finish');assert.ok(large.used.filter(op=>op==='sourceChunk').length>1);assert.equal(large.used.filter(op=>op==='largeArg').length,82)
  const largeDuplicate=await invoke({...largeScope,operationKey:'c0e333f2-1c0e-4a24-9294-e456c553b721'},false,largeWire)
  assert.equal(largeDuplicate.result.receipt.cardId,large.result.receipt.cardId)
  assert.equal(db.prepare('SELECT count(*) AS n FROM character_cards').get().n,2)
  const largeOriginal=(await createKanataCharacterRepository(operation(db)).versions(large.result.receipt.cardId,0,1)).versions[0]
  assert.deepEqual(largeOriginal.rawData,largeRaw);assert.equal(largeOriginal.imported.sourceBase64,largeWire)
  const pngRaw=structuredClone(raw);pngRaw.data.name='合成 8MiB PNG 卡'
  pngRaw.data.mes_example='sentinel'
  const rawPrefix=JSON.stringify(pngRaw).indexOf('sentinel')
  assert(rawPrefix>0&&rawPrefix<249999)
  pngRaw.data.mes_example='a'.repeat(249999-rawPrefix)+'😀'+'a'.repeat(1900000-(249999-rawPrefix))
  assert.equal(JSON.stringify(pngRaw).charCodeAt(249999),0xd83d)
  assert.equal(JSON.stringify(pngRaw).charCodeAt(250000),0xde00)
  const png=limitPng(pngRaw),pngWire=png.toString('base64')
  assert.equal(png.length,FILE_LIMIT)
  const pngScope={...scope,byteLength:png.length,fileName:'limit-card.png',mimeType:'image/png',
    sourceDigest:sha256Text(pngWire),operationKey:'c0e333f2-1c0e-4a24-9294-e456c553b722'}
  const oversized=await invoke({...pngScope,byteLength:FILE_LIMIT+1},false,pngWire)
  assert.equal(oversized.result.op,'fail');assert.deepEqual(oversized.used,['scope','fail'])
  const start=performance.now()
  const full=await invoke(pngScope,false,pngWire)
  assert.equal(full.result.op,'finish');assert.equal(full.used.filter(op=>op==='largeArg').length,124)
  const fullColumnReads=full.statements.filter(e=>e.mode==='query'&&/SELECT substr\((definition_json|raw_data_json|imported_json),/.test(e.sql))
  assert(fullColumnReads.length>100&&fullColumnReads.length<170,'initial 8 MiB row must not be read in full twice')
  assert(full.used.filter(op=>op==='current').length<25,'native statement guards must avoid per-query current round trips')
  assert.equal(full.used.filter(op=>op==='sourceChunk').length,Math.ceil(pngWire.length/196608))
  const card=(await createKanataCharacterRepository(operation(db)).versions(full.result.receipt.cardId,0,1)).versions[0]
  assert.deepEqual(card.rawData,pngRaw);assert.equal(card.imported.sourceBase64,pngWire)
  assert.equal(card.definition.avatarDataUrl,'data:image/png;base64,'+pngWire)
  assert.equal(card.definition.speechStyle,pngRaw.data.mes_example)
  assert.equal(card.definition.exampleDialogue,pngRaw.data.mes_example)
  t.diagnostic('8 MiB PNG host synthetic import and independent read: '+Math.round(performance.now()-start)+' ms; not Android acceptance')
  const pngDuplicate=await invoke({...pngScope,operationKey:'c0e333f2-1c0e-4a24-9294-e456c553b723'},false,pngWire)
  assert.equal(pngDuplicate.result.receipt.cardId,full.result.receipt.cardId)
  assert.equal(db.prepare('SELECT count(*) AS n FROM character_cards').get().n,3)
  // Fixed initial card SQL subset; native will use these exact hashes,
  // rather than allowing any business-catalog statement for card import.
  const ids=[...new Set([...completed.statements,...duplicate.statements,...editedDuplicate.statements,...large.statements,...largeDuplicate.statements,...full.statements,...pngDuplicate.statements].map(x=>x.id))].sort()
  assert.deepEqual(ids,allowed)
})
