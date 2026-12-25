import { normalizeReminderSettings,normalizeNotificationAiCache,EMPTY_NOTIFICATION_AI_CACHE } from './reminderSchedule.js'
import {isSafeRoleReminder} from './kanataRoleReminderTemplates.js'

function dateKey(date){
  return [date.getFullYear(),String(date.getMonth()+1).padStart(2,'0'),String(date.getDate()).padStart(2,'0')].join('-')
}
// Cache entries are inert choices, not authorization. Every generation or
// reuse first resolves the current authenticated route without a password UI.
export async function refreshRoleBoundReminderContent({
  settings,cache,hasApiKey,force=false,referenceDate=new Date(),createRuntime
}){
  const options=normalizeReminderSettings(settings),old=normalizeNotificationAiCache(cache)
  const next=normalizeNotificationAiCache({}),bodies={},errors=[]
  let generated=0
  for(const type of Object.keys(options)){
    if(!options[type].enabled||!options[type].useAI)continue
    if(!hasApiKey){errors.push({type,code:'MISSING_KEY'});continue}
    let runtime
    try{
      runtime=await createRuntime()
      const task='普通每日提醒'
      const probe=await runtime.request(type,task,{allowPrompt:false,mode:'reminder-probe'})
      if(probe.status!=='ready'||!Number.isSafeInteger(probe.sessionRevision)
        ||!runtime.isCurrent(probe.sessionRevision)||!(/^[a-f0-9]{64}$/.test(probe.bindingFingerprint||''))){
        errors.push({type,code:'REMINDER_ROLE_UNAVAILABLE'});continue
      }
      const fingerprint='p7-role-v1:'+dateKey(referenceDate)+':'+probe.bindingFingerprint
      if(!force&&old[type].fingerprint===fingerprint&&isSafeRoleReminder(type,old[type].body)){
        next[type]=old[type];bodies[type]=old[type].body;continue
      }
      const result=await runtime.request(type,task,{allowPrompt:false,mode:'reminder-generate',expectedFingerprint:probe.bindingFingerprint})
      if(result.status!=='succeeded'||result.sessionRevision!==probe.sessionRevision
        ||result.bindingFingerprint!==probe.bindingFingerprint||!runtime.isCurrent(result.sessionRevision)
        ||!isSafeRoleReminder(type,result.text))throw Error('REMINDER_ROLE_UNAVAILABLE')
      next[type]={body:result.text,fingerprint,generatedAt:new Date().toISOString()}
      bodies[type]=result.text;generated++
    }catch{
      // No provider error body, data summary or stale role message propagates.
      next[type]={...EMPTY_NOTIFICATION_AI_CACHE[type]};delete bodies[type]
      errors.push({type,code:'REMINDER_ROLE_UNAVAILABLE'})
    }finally{runtime?.dispose()}
  }
  return {cache:next,bodies,generated,errors}
}
