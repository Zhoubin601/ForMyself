import { shallowReactive } from 'vue'

// Shared product Settings adapter. Native owns both password dialogs and
// restore/rotation decisions. Renderer gets only a bounded state receipt.
const READY=new Set(['REHEARSAL_READY','REHEARSAL_FRESH_READY','REHEARSAL_FRESH_RESTORED_READY','REHEARSAL_FRESH_ROTATED_READY','REHEARSAL_REPEAT_RESTORED_READY'])
const IMPORT_READY=new Set(['REHEARSAL_READY','REHEARSAL_FRESH_READY'])
const FRESH_ROTATABLE=new Set(['REHEARSAL_FRESH_READY','REHEARSAL_FRESH_RESTORED_READY','PRODUCT_READY'])
const RESTORE=new Set(['REHEARSAL_RESTORE_PREPARED','REHEARSAL_RESTORE_DECIDED','PRODUCT_RESTORE_PREPARED','PRODUCT_RESTORE_DECIDED','PRODUCT_RESTORE_RECOVER_PREVIOUS'])
const ROTATION=new Set(['REHEARSAL_ROTATION_STAGED','REHEARSAL_ROTATION_PREPARED','REHEARSAL_ROTATION_DECIDED','PRODUCT_ROTATION_RECOVER_PREVIOUS','PRODUCT_ROTATION_RECOVER_TARGET'])
const PHASE_TEXT=Object.freeze({
  PRODUCT_READY:'本地 SQLite 已核对，可原生修改主密码。',
  PRODUCT_RESTORE_PREPARED:'备份已经准备，尚未切换原库；需原生确认。',
  PRODUCT_RESTORE_DECIDED:'恢复方向已确定，请使用当前主密码继续核对。',
  PRODUCT_RESTORE_RECOVER_PREVIOUS:'恢复待核对；尚未提交的恢复将保留原库。',
  PRODUCT_ROTATION_RECOVER_PREVIOUS:'未决改密需用旧密码确认回退或完成恢复。',
  PRODUCT_ROTATION_RECOVER_TARGET:'改密方向已确定，请使用新密码继续。',
  REHEARSAL_ROTATION_STAGED:'新密码候选已封存，尚未改变当前密码。',
  REHEARSAL_ROTATION_PREPARED:'改密准备完成，请原生确认生效或回退。',
  REHEARSAL_ROTATION_DECIDED:'改密方向已保存，请验证选定密码并完成。',
  REHEARSAL_FRESH_ROTATED_READY:'改密后的原生会话：请使用当前有效密码解锁。',
  REHEARSAL_RESTORE_PREPARED:'已发现待处理的恢复，必须通过原生确认。',
  REHEARSAL_RESTORE_DECIDED:'恢复决策已保存，请验证并完成恢复。',
  REHEARSAL_FRESH_RESTORED_READY:'恢复后的原生会话，请重新验证。',
  REHEARSAL_REPEAT_RESTORED_READY:'再次恢复后的原生会话，请重新验证。',
})
const exactState=value=>value&&Object.keys(value).length===1&&typeof value.state==='string'?value.state:'BLOCKED'

export function createKanataP7NativeActiveSettings({bridge,portable,retireChat}){
  const state=shallowReactive({foreground:false,phase:'BLOCKED',importAvailable:false,busy:false,notice:''})
  let disposed=false,epoch=0,work=null
  const current=token=>!disposed&&state.foreground&&epoch===token
  const can=kind=>!disposed&&state.foreground&&!state.busy&&(
    kind==='export'?(READY.has(state.phase)||state.phase==='PRODUCT_READY'&&state.importAvailable)&&typeof portable?.createBackup==='function':
    kind==='import'?(IMPORT_READY.has(state.phase)||state.phase==='PRODUCT_READY')&&state.importAvailable===true:
    kind==='restore'?RESTORE.has(state.phase):
    kind==='rotate'?FRESH_ROTATABLE.has(state.phase)||ROTATION.has(state.phase):false)
  async function probe(){
    if(disposed||!state.foreground||state.busy||work)return false
    const token=epoch
    state.busy=true;state.phase='BLOCKED';state.importAvailable=false
    try{
      await retireChat()
      if(!current(token))return false
      const phase=exactState(await bridge.probe({}))
      if(!current(token))return false
      state.phase=phase
      if((IMPORT_READY.has(phase)||phase==='PRODUCT_READY')&&typeof portable?.probe==='function'){
        const result=await portable.probe({})
        if(current(token))state.importAvailable=exactState(result)==='IMPORT_AVAILABLE'
      }
      return current(token)
    }catch{if(current(token))state.phase='BLOCKED';return false}
    finally{state.busy=false;if(!disposed&&state.foreground&&token!==epoch)void probe()}
  }
  async function run(kind){
    if(!can(kind)||work)return false
    const token=epoch
    state.busy=true;state.notice='请按 Android 原生窗口操作。'
    const job=Promise.resolve().then(async()=>{
      try{
        await retireChat()
        if(!current(token))return false
        // No renderer credentials, direction, file path, or automatic retries.
        const result=kind==='export'?await portable.createBackup({}):
          kind==='import'?await portable.prepareRestore({}):
          kind==='restore'?await bridge.restoreRecovery({}):await bridge.rotationCeremony({})
        if(!disposed){
          const receipt=exactState(result)
          state.notice=kind==='export'&&receipt==='VERIFIED'?'备份已导出，读回验证成功。':
            kind==='import'&&receipt==='PREPARED'?'备份已验证并准备恢复；尚未切换当前库。':kind==='rotate'&&receipt==='COMPLETED'?'主密码更新与 Auth/Vault/SQLite 核验完成。':kind==='restore'&&receipt==='RESTORE_COMPLETED'?'恢复完成，原生 Auth/Vault 和新库均已核对。':kind==='restore'&&receipt==='RESTORE_ROLLED_BACK'?'恢复已回退，原库和原主密码保留。':'操作已返回，请核对原生状态。'
        }
        return true
      }catch{if(!disposed)state.notice=kind==='export'?'备份未确认成功，请检查所选文件。':'操作结果未确认，请先核对，不会自动重试。';return false}
      finally{state.phase='BLOCKED';state.importAvailable=false}
    })
    work=job
    try{return await job}
    finally{if(work===job){work=null;state.busy=false;if(!disposed&&state.foreground)void probe()}}
  }
  return Object.freeze({state,can,probe,run,phaseText:()=>PHASE_TEXT[state.phase]??(READY.has(state.phase)?'本地 SQLite 已核对，请重新验证。':'本地数据库暂不可用，不会使用旧存储。'),
    setForeground(active){
      if(disposed||state.foreground===(active===true))return
      state.foreground=active===true;epoch++;state.phase='BLOCKED';state.importAvailable=false
      if(!state.foreground){state.notice='会话已锁定，请重新核对。';return}
      if(!work)void probe()
    },
    dispose(){disposed=true;epoch++;state.foreground=false;state.phase='BLOCKED';state.importAvailable=false},
  })
}
