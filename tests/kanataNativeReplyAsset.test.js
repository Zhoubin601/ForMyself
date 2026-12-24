import test from 'node:test'
import assert from 'node:assert/strict'
import { mkdtemp, readFile, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { promisify } from 'node:util'
import { execFile } from 'node:child_process'
import { runInNewContext } from 'node:vm'

test('app-owned detached reply asset contains no signed fixture assertions and refuses non-UI mode before SQL',async()=>{
  const dir=await mkdtemp(join(tmpdir(),'kanata-native-reply-'))
  try{
    await promisify(execFile)(process.execPath,['scripts/build-kanata-native-reply-asset.mjs',dir])
    const asset=await readFile(join(dir,'kanata-sqlite-native-reply.js'),'utf8')
    assert.ok(asset.length>0 && asset.length<2*1024*1024)
    for(const text of ['原生完整上下文合成回复','原生验收许可设定','p7-context-memory','P7_REPLY_CONTEXT_PROOF_MISMATCH'])
      assert.equal(asset.includes(text),false)
    for(const mode of [undefined,'commit','unknown']){
      const operations=[]
      const result=await new Promise((resolve,reject)=>{
        const timeout=setTimeout(()=>reject(Error('no refusal')),1000)
        const bridge={invoke(raw){
          const req=JSON.parse(raw);operations.push(req.op)
          if(req.op==='scope')return JSON.stringify({ok:true,value:{mode}})
          if(req.op==='fail'){clearTimeout(timeout);resolve(req.code);return '{"ok":true}'}
          clearTimeout(timeout);reject(Error('unexpected native action '+req.op));return '{"ok":false}'
        }}
        runInNewContext(asset,{window:{P7ReplyContextFixture:bridge},crypto:globalThis.crypto,TextEncoder,TextDecoder})
      })
      assert.equal(result,'P7_REPLY_CONTEXT_MODE_DENIED')
      assert.deepEqual(operations,['scope','fail'])
    }
  }finally{await rm(dir,{recursive:true,force:true})}
})
