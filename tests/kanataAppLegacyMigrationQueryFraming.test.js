import assert from 'node:assert/strict'
import test from 'node:test'
import {DatabaseSync} from 'node:sqlite'
import {encryptPassphraseAes} from '../src/shared/crypto/passphraseAes.js'
import {sha256Text} from '../src/shared/crypto/sha256Text.js'
import {readKanataMigrationQuery} from '../src/features/chat/storage/sqlite/kanataAppLegacyMigrationDriver.js'

const queryId='a'.repeat(64)
const queryTicket='00000000-0000-4000-8000-000000000042'
const sourceTicket='00000000-0000-4000-8000-000000000043'
const MAX=2*1024*1024
function queryPort(rows,mode='ok'){
  let offset=0,frame=null,closed=false,cancelled=false
  const call=(op,fields={})=>{
    if(op==='query'){
      assert.equal(fields.id,queryId);assert.deepEqual(fields.args,[])
      return {framed:true,ticket:queryTicket,count:rows.length}
    }
    if(op==='query-next'){
      assert.equal(fields.ticket,queryTicket);assert.equal(fields.offset,offset)
      assert.equal(frame,null)
      const page=rows.slice(offset,offset+10),json=JSON.stringify(page),bytes=Buffer.from(json)
      frame={start:offset,cursor:0,bytes}
      return {ticket:sourceTicket,queryTicket,offset:mode==='offset'?offset+1:offset,count:page.length,
        bytes:bytes.length,sha256:mode==='digest'?'b'.repeat(64):sha256Text(json)}
    }
    if(op==='source-chunk'){
      assert.equal(fields.ticket,sourceTicket);assert.equal(fields.offset,frame.cursor)
      const {bytes,cursor}=frame;frame.cursor+=fields.length
      return {ticket:sourceTicket,offset:cursor,data:bytes.subarray(cursor,frame.cursor).toString('base64')}
    }
    if(op==='source-finish'){
      assert.equal(fields.ticket,sourceTicket);assert.equal(frame.cursor,frame.bytes.length)
      offset+=Math.min(10,rows.length-offset);frame=null;return null
    }
    if(op==='source-cancel'){frame=null;return null}
    if(op==='query-finish'){assert.equal(fields.ticket,queryTicket);assert.equal(offset,rows.length);closed=true;return null}
    if(op==='query-cancel'){assert.equal(fields.ticket,queryTicket);frame=null;cancelled=true;return null}
    assert.fail(op)
  }
  return {call,get closed(){return closed},get cancelled(){return cancelled}}
}

test('50 real SQLite rows from two legal-sized encrypted source pages overflow legacy response but survive framed query',()=>{
  const db=new DatabaseSync(':memory:')
  try{
    db.exec('CREATE TABLE messages(id TEXT PRIMARY KEY,content TEXT NOT NULL)')
    const insert=db.prepare('INSERT INTO messages VALUES (?,?)')
    for(let p=0;p<2;p++){
      const messages=[]
      for(let i=0;i<25;i++){
        const id='synthetic-'+p+'-'+i,content='x'.repeat(44000)
        messages.push({id,revision:1,createdAt:p*25+i,content})
        insert.run(id,content)
      }
      const wire=encryptPassphraseAes(JSON.stringify({type:'kanata-message-page',version:1,worldId:'synthetic-world',conversationId:'synthetic-conversation',messages}),'synthetic-pass-only')
      assert.ok(Buffer.byteLength(wire)<MAX)
    }
    const rows=db.prepare('SELECT rowid AS __rowid,id,content FROM messages ORDER BY rowid LIMIT 50').all().map(row=>({...row}))
    assert.ok(Buffer.byteLength(JSON.stringify({ok:true,value:rows}))>MAX)
    const port=queryPort(rows)
    const actual=readKanataMigrationQuery(port.call,queryId,[])
    assert.deepEqual(actual,rows);assert.equal(port.closed,true);assert.equal(port.cancelled,false)
  }finally{db.close()}
})

test('small query stays fast path; malformed framed query cannot finish',()=>{
  assert.deepEqual(readKanataMigrationQuery((op,fields)=>{assert.equal(op,'query');assert.equal(fields.id,queryId);return [{count:0}]},queryId,[]),[{count:0}])
  for(const mode of ['offset','digest']){
    const port=queryPort([{id:'synthetic'}],mode)
    assert.throws(()=>readKanataMigrationQuery(port.call,queryId,[]),/P7_MIGRATION_QUERY_FRAME|P7_MIGRATION_SOURCE_FRAME/)
    assert.equal(port.closed,false);assert.equal(port.cancelled,true)
  }
})
