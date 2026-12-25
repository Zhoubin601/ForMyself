import { beforeEach, expect, it, vi } from 'vitest'
import { webcrypto } from 'node:crypto'
import { createKanataBackupRuntime } from '../src/application/kanataBackupRuntime.js'
import { createRestoreJournal, openRestoreRecord } from '../src/platform/storage/restoreJournal.js'
import preset from '../src/features/chat/presets/abydos.v1.json'
import { createEmptyKanataData } from '../src/features/chat/domain/kanataCore.js'
import { instantiateWorldPreset } from '../src/features/chat/domain/presetCore.js'
import { buildFullBackupSnapshot } from '../src/services/fullBackup.js'
const clone=value=>JSON.parse(JSON.stringify(value))
const seed=()=>instantiateWorldPreset(createEmptyKanataData('user-local'),preset,{initializationKey:'one',now:1000,timeZone:'Asia/Shanghai',idFactory:(kind,key)=>kind+'-'+[...key].reduce((v,c)=>(v*31+c.charCodeAt(0))>>>0,1).toString(16)})
beforeEach(()=>vi.stubGlobal('crypto',webcrypto))
function harness() {
  const files=new Map(), calls=[], state={blocked:false,busy:false,message:'',syncError:''}
  const missing=()=>new Error('File does not exist')
  const filesystem={
    async readFile({path}){if(!files.has(path))throw missing();return{data:files.get(path)}},
    async writeFile({path,data}){files.set(path,data)},
    async rename({from,to}){files.set(to,files.get(from));files.delete(from)},
    async deleteFile({path}){if(!files.has(path))throw missing();files.delete(path)}
  }
  const parts={savings:{data:[],metadata:{groups:[]}},weight:{data:[{id:'previous-weight',weight:60,date:'2026-01-01'}]},mood:{data:[],metadata:{}},passwords:{data:[],metadata:{categories:[]}},schedules:{data:{}},chat:{data:seed()},settings:{data:{}}}
  const control={failTarget:false,failRollback:false,prepare:null,beforeRestore:null,denyChat:false}
  const touch=(id,phase)=>{if(id==='chat'&&control.denyChat)throw new Error('CHAT_TOUCHED:'+phase)}
  const participants=Object.entries(parts).map(([id])=>({id,ready:()=>{touch(id,'ready');return true},flush:async()=>{touch(id,'flush')},
    initialize:async()=>{touch(id,'initialize')},prepareExport:async()=>{touch(id,'prepareExport')},
    export:()=>{touch(id,'export');return clone(parts[id])},restore:async part=>{
      touch(id,'restore')
      calls.push(id)
      control.beforeRestore?.(id,part)
      if(id==='weight' && control.failTarget && part.data[0]?.id==='target-weight')throw new Error('target-failed')
      if(id==='weight' && control.failRollback && part.data[0]?.id==='previous-weight')throw new Error('rollback-failed')
      parts[id]=clone(part)
    }}))
  const journal=createRestoreJournal(filesystem)
  const runtime=createKanataBackupRuntime({participants,journal,state,prepare:async options=>{await control.prepare?.(options)}})
  return {runtime,parts,calls,files,state,control,journal}
}
it('P2 actual coordinator: legacy restore requires discard consent and never restores chat',async()=>{
  const h=harness(), previous=clone(h.parts.chat)
  const old=buildFullBackupSnapshot({weight:[{id:'target-weight',weight:70,date:'2026-01-02'}],chat:{messages:[{id:'legacy',role:'user',content:'synthetic old conversation',createdAt:1}]}})
  expect(()=>h.runtime.restore(old,'synthetic-password')).toThrow('LEGACY_CHAT_DISCARD_CONFIRMATION_REQUIRED')
  expect(h.calls).toEqual([])
  await h.runtime.restore(old,'synthetic-password',{legacyChat:'discard'})
  expect(h.parts.weight.data[0].id).toBe('target-weight')
  expect(h.parts.chat).toEqual(previous);expect(h.calls).not.toContain('chat');expect(h.state.blocked).toBe(false)
  expect(h.files.size).toBe(0)
})
it('P2 actual coordinator: new backup target failure restores full previous graph and preserves tasks',async()=>{
  const h=harness(), previous=clone(h.parts)
  const target=await h.runtime.exportFull();target.data.weight=[{id:'target-weight',weight:70,date:'2026-01-02'}]
  target.data.chat.worlds[0].name='target-world';h.control.failTarget=true
  await expect(h.runtime.restore(target,'synthetic-password')).rejects.toThrow('target-failed')
  expect(h.parts.chat).toEqual(previous.chat);expect(h.parts.weight).toEqual(previous.weight)
  expect(h.state.blocked).toBe(false);expect(h.files.size).toBe(0)
})
it('P2 actual coordinator: rollback failure retains encrypted journal/barrier and can recover',async()=>{
  const h=harness(), target=await h.runtime.exportFull()
  target.data.weight=[{id:'target-weight',weight:70,date:'2026-01-02'}];h.control.failTarget=true;h.control.failRollback=true
  await expect(h.runtime.restore(target,'synthetic-password')).rejects.toHaveProperty('rollbackFailed',true)
  expect(h.state.blocked).toBe(true)
  expect([...h.files.values()].join('')).not.toContain('previous-weight')
  h.control.failTarget=false;h.control.failRollback=false
  await h.runtime.recover('synthetic-password')
  expect(h.parts.weight.data[0].id).toBe('previous-weight');expect(h.state.blocked).toBe(false);expect(h.files.size).toBe(0)
})
it('P2 actual coordinator: invalid new graph is zero-write before journal',async()=>{
  const h=harness(), target=await h.runtime.exportFull();target.data.chat.instances[0].worldId='missing'
  expect(()=>h.runtime.restore(target,'synthetic-password')).toThrow('ORPHAN_WORLD')
  expect(h.calls).toEqual([]);expect(h.files.size).toBe(0);expect(h.state.blocked).toBe(false)
})
it('P7 canonical target is detached before async prepare and stays immutable through participant apply',async()=>{
  const h=harness(),target=await h.runtime.exportFull(),expected=target.data.chat.worlds[0].name
  let resume,entered
  const waiting=new Promise(resolve=>{entered=resolve})
  h.control.prepare=async()=>{entered();await new Promise(resolve=>{resume=resolve})}
  let checked=false
  h.control.beforeRestore=(id,part)=>{
    if(id!=='chat')return
    checked=true
    expect(Object.isFrozen(part.data)).toBe(true)
    expect(Object.isFrozen(part.data.worlds[0])).toBe(true)
    expect(()=>{part.data.worlds[0].name='participant mutation'}).toThrow(TypeError)
  }
  const restoring=h.runtime.restore(target,'synthetic-password')
  await waiting
  // This caller-owned object remains editable, but cannot change the captured target.
  target.data.chat.worlds[0].name='late caller mutation'
  target.data.chat.instances[0].worldId='late orphan'
  resume();await restoring
  expect(checked).toBe(true);expect(h.parts.chat.data.worlds[0].name).toBe(expected)
  expect(h.parts.chat.data.instances[0].worldId).toBe(h.parts.chat.data.worlds[0].id)
  expect(h.state.blocked).toBe(false);expect(h.files.size).toBe(0)
})
it('P7 separate public restores revalidate a mutated export rather than reuse prior object identity',async()=>{
  const h=harness(),target=await h.runtime.exportFull()
  await h.runtime.restore(target,'synthetic-password')
  h.calls.length=0
  target.data.chat.instances[0].worldId='changed-after-success'
  expect(()=>h.runtime.restore(target,'synthetic-password')).toThrow('ORPHAN_WORLD')
  expect(h.calls).toEqual([]);expect(h.files.size).toBe(0);expect(h.state.blocked).toBe(false)
})
it('P7 consumed registry export has no alias to live parts or later exports across modules',async()=>{
  const h=harness(),first=await h.runtime.exportFull(),original=clone(h.parts)
  first.data.chat.worlds[0].name='changed first export'
  first.data.weight[0].weight=999
  const second=await h.runtime.exportFull()
  expect(h.parts).toEqual(original)
  expect(second.data.chat.worlds[0].name).toBe(original.chat.data.worlds[0].name)
  expect(second.data.weight[0].weight).toBe(60)
  expect(second.data.chat.worlds[0]).not.toBe(first.data.chat.worlds[0])
})


const oldTarget=()=>buildFullBackupSnapshot({weight:[{id:'target-weight',weight:70,date:'2026-01-02'}],chat:{messages:[{id:'legacy',role:'user',content:'synthetic discard',createdAt:1}]}})
it.each([1,12])('P7 preserve v%s never initializes, loads, flushes, exports or restores chat',async version=>{
  const h=harness(),before=clone(h.parts.chat),input=oldTarget()
  input.version=version;h.control.denyChat=true
  const preparation=vi.fn();h.control.prepare=preparation
  await h.runtime.restore(input,'synthetic-password',{legacyChat:'discard'})
  expect(preparation).toHaveBeenCalledWith({mode:'preserve'})
  expect(h.parts.weight.data[0].id).toBe('target-weight')
  expect(h.parts.chat).toEqual(before)
  expect(h.calls).not.toContain('chat')
  expect(h.files.size).toBe(0)
})
it('P7 failed preserve restore compensates only nonchat participants',async()=>{
  const h=harness(),before=clone(h.parts.chat)
  h.control.denyChat=true;h.control.failTarget=true
  await expect(h.runtime.restore(oldTarget(),'synthetic-password',{legacyChat:'discard'})).rejects.toThrow('target-failed')
  expect(h.parts.weight.data[0].id).toBe('previous-weight')
  expect(h.parts.chat).toEqual(before);expect(h.calls).not.toContain('chat')
  expect(h.state.blocked).toBe(false);expect(h.files.size).toBe(0)
})
it('P7 failed preserve compensation records both nonchat images; same authenticated journal recovers without chat',async()=>{
  const h=harness(),before=clone(h.parts.chat)
  h.control.denyChat=true;h.control.failTarget=true;h.control.failRollback=true
  const preparation=vi.fn();h.control.prepare=preparation
  await expect(h.runtime.restore(oldTarget(),'synthetic-password',{legacyChat:'discard'})).rejects.toHaveProperty('rollbackFailed',true)
  const record=await h.journal.inspect()
  expect(record.committed).toBe(false)
  const images=await openRestoreRecord(record.encrypted,'synthetic-password')
  for(const image of [images.previous,images.target]){
    expect(image.mode).toBe('preserve');expect(image.kanata).toBe(null);expect(image.backup.data.chat).toEqual({})
  }
  expect(h.state.blocked).toBe(true)
  await expect(h.runtime.recover('synthetic-wrong')).rejects.toThrow()
  expect(h.state.blocked).toBe(true);expect(await h.journal.inspect()).toEqual(record)
  h.control.failTarget=false;h.control.failRollback=false
  await h.runtime.recover('synthetic-password')
  expect(preparation).toHaveBeenLastCalledWith({recovering:true,mode:'preserve'})
  expect(h.parts.weight.data[0].id).toBe('previous-weight')
  expect(h.parts.chat).toEqual(before);expect(h.calls).not.toContain('chat')
  expect(h.state.blocked).toBe(false);expect(h.files.size).toBe(0)
})
it('P7 old mixed-mode journal honors authenticated direction rather than silently dropping previous chat',async()=>{
  const h=harness(),before=clone(h.parts.chat)
  const previous={type:'kanata-restore-snapshot',version:1,mode:'replace',backup:(await import('../src/features/chat/backup/kanataBackup.js')).prepareKanataFullRestore(oldTarget(),{legacyChat:'discard'}).backup,kanata:before.data}
  const target=(await import('../src/features/chat/backup/kanataBackup.js')).prepareKanataFullRestore(oldTarget(),{legacyChat:'discard'})
  await h.journal.prepare({version:1,previous,target},'synthetic-password')
  h.state.blocked=true;h.control.denyChat=true
  await expect(h.runtime.recover('synthetic-password')).rejects.toThrow('CHAT_TOUCHED:')
  expect(h.state.blocked).toBe(true);expect(await h.journal.inspect()).not.toBe(null)
  h.control.denyChat=false;h.parts.chat.data.worlds[0].name='interrupted'
  await h.runtime.recover('synthetic-password')
  expect(h.calls).toContain('chat')
  expect(h.parts.chat).toEqual(before)
  expect(h.state.blocked).toBe(false)
})
