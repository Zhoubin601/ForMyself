import assert from 'node:assert/strict'
import test from 'node:test'
import {kanataSqliteFixture} from './helpers/kanataSqliteFixture.js'
import {kanataMigrationMessageCommands} from '../src/features/chat/storage/sqlite/kanataDataMigrationRows.js'
import {encryptPassphraseAes} from '../src/shared/crypto/passphraseAes.js'
import {sha256Text} from '../src/shared/crypto/sha256Text.js'
import {executeKanataMigrationCommand} from '../src/features/chat/storage/sqlite/kanataAppLegacyMigrationDriver.js'

const ticket='00000000-0000-4000-8000-000000000099'
function port(id,args,mode='ok'){
  let bytes,offset=0,digest,finished=false,cancelled=false
  const log=[]
  return {
    call(op,fields={}){
      log.push(op)
      if(op==='execute-open'){
        assert.equal(fields.id,id);assert.equal(fields.sha256,sha256Text(JSON.stringify(args)))
        assert.ok(fields.bytes>2*1024*1024&&fields.bytes<=4*1024*1024)
        bytes=Buffer.alloc(fields.bytes);digest=fields.sha256
        return {ticket}
      }
      if(op==='execute-chunk'){
        assert.equal(fields.ticket,ticket);assert.equal(fields.offset,offset)
        const data=Buffer.from(fields.data,'base64')
        assert.equal(data.length,fields.length);assert.ok(data.length<=65536)
        assert.equal(fields.data,data.toString('base64'))
        data.copy(bytes,offset);offset+=data.length
        return {ticket,offset:mode==='ack'?offset+1:offset}
      }
      if(op==='execute-finish'){
        assert.equal(fields.ticket,ticket);assert.equal(offset,bytes.length)
        const decoded=bytes.toString('utf8');assert.equal(sha256Text(decoded),digest)
        assert.deepEqual(JSON.parse(decoded),args);finished=true;return {affectedRows:1}
      }
      if(op==='execute-cancel'){assert.equal(fields.ticket,ticket);cancelled=true;bytes?.fill(0);return null}
      assert.fail(op)
    },log,get finished(){return finished},get cancelled(){return cancelled}
  }
}
test('one encrypted source under 2 MiB can produce a larger normalized bound SQL argument; frame and reconstruct exactly',()=>{
  const row={...kanataSqliteFixture().messages[0],unknownExtension:'\\"'.repeat(350000)}
  const plaintext=JSON.stringify({type:'kanata-message-page',version:1,worldId:row.worldId,conversationId:row.conversationId,messages:[row]})
  const wire=encryptPassphraseAes(plaintext,'synthetic-pass-only')
  assert.ok(Buffer.byteLength(wire)<=2*1024*1024)
  const command=kanataMigrationMessageCommands(row,true).find(c=>c.table==='messages')
  const id=sha256Text(command.sql),args=command.values
  assert.ok(Buffer.byteLength(JSON.stringify({op:'execute',id,args}))>2*1024*1024)
  const mock=port(id,args)
  assert.deepEqual(executeKanataMigrationCommand(mock.call,id,args),{affectedRows:1})
  assert.equal(mock.finished,true);assert.equal(mock.cancelled,false);assert.equal(mock.log[0],'execute-open')
})
test('ordinary writes stay fast; malformed ack cancels and oversized arguments never open',()=>{
  const id='a'.repeat(64),args=['hello']
  assert.deepEqual(executeKanataMigrationCommand((op,fields)=>{assert.equal(op,'execute');assert.deepEqual(fields,{id,args});return {affectedRows:1}},id,args),{affectedRows:1})
  const large=['顽'.repeat(800000)],mock=port(id,large,'ack')
  assert.throws(()=>executeKanataMigrationCommand(mock.call,id,large),/P7_MIGRATION_EXECUTE_FRAME_INVALID/)
  assert.equal(mock.finished,false);assert.equal(mock.cancelled,true)
  assert.throws(()=>executeKanataMigrationCommand(()=>assert.fail('unsafe open'),id,['x'.repeat(4*1024*1024)]),/P7_MIGRATION_EXECUTE_FRAME_INVALID/)
})
