import test from 'node:test'
import assert from 'node:assert/strict'
import {readKanataMigrationSourceChunks,SIGNED_MIGRATION_SOURCE_BYTES,PRODUCT_MIGRATION_PRIMARY_BYTES} from '../src/features/chat/storage/sqlite/kanataAppLegacyMigrationDriver.js'
import {sha256Text} from '../src/shared/crypto/sha256Text.js'

const ticket='00000000-0000-4000-8000-000000000001',fingerprint='a'.repeat(64)
function port(json,mode='ok'){
  const bytes=Buffer.from(json),log=[]
  let cursor=0,finished=false,cancelled=false
  const call=(op,fields={})=>{
    log.push(op)
    if(op==='header-open')return {ticket,bytes:mode==='oversize'?SIGNED_MIGRATION_SOURCE_BYTES+1:bytes.length,sha256:mode==='digest'?'0'.repeat(64):sha256Text(json),
      primaryFingerprint:fingerprint,dataset:'synthetic',version:2,archiveCount:0}
    assert.equal(fields.ticket,ticket)
    if(op==='source-chunk'){
      assert.equal(fields.offset,cursor);assert.ok(fields.length>0&&fields.length<=65536)
      const body=bytes.subarray(cursor,cursor+fields.length);const offset=cursor;cursor+=fields.length
      return {ticket,offset:mode==='offset'?offset+1:offset,data:mode==='short'?'eA==':body.toString('base64')}
    }
    if(op==='source-finish'){assert.equal(cursor,bytes.length);finished=true;return null}
    if(op==='source-cancel'){cancelled=true;return null}
    assert.fail(op)
  }
  return {call,log,get finished(){return finished},get cancelled(){return cancelled}}
}

test('valid source under signed plaintext bound can exceed old nested JSON bridge response, chunking reconstructs exact UTF-8',()=>{
  const json=JSON.stringify({legacy:'\\"'.repeat(350000)+'🚀'})
  assert.ok(Buffer.byteLength(json)<SIGNED_MIGRATION_SOURCE_BYTES)
  assert.ok(Buffer.byteLength(JSON.stringify({json}))>SIGNED_MIGRATION_SOURCE_BYTES)
  const mock=port(json)
  const receipt=readKanataMigrationSourceChunks(mock.call,'header-open')
  assert.equal(receipt.json,json)
  assert.equal(receipt.primaryFingerprint,fingerprint)
  assert.ok(mock.log.filter(op=>op==='source-chunk').length>2)
  assert.equal(mock.finished,true);assert.equal(mock.cancelled,false)
})

test('oversized header, wrong offset/length or tampered digest never closes successfully',()=>{
  for(const mode of ['oversize','offset','short','digest']){
    const mock=port(JSON.stringify({legacy:'hello'}),mode)
    assert.throws(()=>readKanataMigrationSourceChunks(mock.call,'header-open'),/P7_MIGRATION_SOURCE_FRAME/)
    assert.equal(mock.finished,false);assert.equal(mock.cancelled,true)
  }
})

test('archive response must belong to the exact requested key',()=>{
  const key='b'.repeat(64),other='c'.repeat(64)
  const json='{"legacy":"archive"}'
  const base=port(json)
  const call=(op,fields={})=>op==='archive-open'
    ?{ticket,bytes:Buffer.byteLength(json),sha256:sha256Text(json),primaryFingerprint:fingerprint,key:other}
    :base.call(op,fields)
  assert.throws(()=>readKanataMigrationSourceChunks(call,'archive-open',{key}),/P7_MIGRATION_SOURCE_FRAME/)
  assert.equal(base.cancelled,true)
  assert.equal(base.finished,false)
})

test('noncanonical padding and invalid UTF-8 are refused before a successful finish',()=>{
  // YR== decodes to the same byte as canonical YQ==. Reject ambiguous framing.
  for(const body of ['YR==','/w==']){
    const base=port('a')
    const call=(op,fields={})=>op==='source-chunk'
      ?{ticket,offset:0,data:body}
      :base.call(op,fields)
    assert.throws(()=>readKanataMigrationSourceChunks(call,'header-open'),/P7_MIGRATION_SOURCE_FRAME/)
    assert.equal(base.cancelled,true);assert.equal(base.finished,false)
  }
})

test('product-primary exact profile carries a 100k descriptor-scale header while signed and archive bounds remain unchanged',()=>{
  // Realistic metadata envelope only: this is a transport check, not a
  // claim that 100k records were imported into Android SQLite.
  const descriptors=Array.from({length:2000},(_,page)=>({
    key:page.toString(16).padStart(64,'0'),worldId:'world',conversationId:'conversation',version:1,bytes:4096,index:'a'.repeat(1024),
    messages:Array.from({length:50},(_,i)=>({id:String(page*50+i).padStart(36,'0'),revision:1,createdAt:1798000000000})),
  }))
  const json=JSON.stringify({messageArchives:descriptors})
  assert.ok(Buffer.byteLength(json)>10*1024*1024)
  assert.ok(Buffer.byteLength(json)<PRODUCT_MIGRATION_PRIMARY_BYTES)
  const signed=port(json)
  assert.throws(()=>readKanataMigrationSourceChunks(signed.call,'header-open'),/P7_MIGRATION_SOURCE_FRAME/)
  assert.equal(signed.cancelled,true)
  const product=port(json)
  const call=(op,fields={})=>op==='header-open'
    ?{...product.call(op,fields),primaryProfile:'product-primary-v1',archiveCount:2000}
    :product.call(op,fields)
  const result=readKanataMigrationSourceChunks(call,'header-open')
  assert.equal(result.json,json)
  assert.equal(result.archiveCount,2000)
  assert.equal(product.finished,true)
  const archive=port('a')
  const fake=(op,fields={})=>op==='archive-open'
    ?{ticket,bytes:SIGNED_MIGRATION_SOURCE_BYTES+1,sha256:sha256Text('a'),primaryFingerprint:fingerprint,key:fingerprint,primaryProfile:'product-primary-v1'}
    :archive.call(op,fields)
  assert.throws(()=>readKanataMigrationSourceChunks(fake,'archive-open',{key:fingerprint}),/P7_MIGRATION_SOURCE_FRAME/)
  assert.equal(archive.cancelled,true)
})
