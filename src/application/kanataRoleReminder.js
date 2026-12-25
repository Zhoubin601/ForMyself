// @ts-check
import {sha256Text} from '../shared/crypto/sha256Text.js'
import {ROLE_REMINDER_TEMPLATES,isRoleReminderModule,selectRoleReminder} from '../services/kanataRoleReminderTemplates.js'
/** @typedef {{allowPrompt?:boolean,mode?:'reminder-probe'|'reminder-generate',expectedFingerprint?:string}} LifeRequestOptions */
/** @typedef {import('../features/chat/domain/kanataTypes').CharacterInstance} FullInstance */
/** @typedef {import('../features/chat/domain/kanataTypes').CharacterDefinition} FullDefinition */
/** @typedef {import('../features/chat/domain/kanataTypes').LifeGrant} FullGrant */
/** @typedef {import('../features/chat/domain/kanataTypes').RoleBinding} Binding */
/** @typedef {import('../features/chat/domain/kanataTypes').Conversation} FullConversation */
/** @typedef {Pick<FullInstance,'id'|'worldId'|'revision'|'cardVersionId'>} Instance */
/** @typedef {Pick<FullDefinition,'speechStyle'>} Definition */
/** @typedef {Pick<FullGrant,'id'|'worldId'|'instanceId'|'moduleId'|'revision'|'read'>} Grant */
/** @typedef {Pick<FullConversation,'id'|'worldId'|'type'|'participantIds'|'revision'>} Conversation */
/** @param {string} moduleId @param {Binding} binding @param {Grant} grant @param {Instance} actor @param {Definition} definition @param {Conversation} conversation @param {string} identityId @param {number} bindingRevision */
export function makeRoleReminderPlan(moduleId,binding,grant,actor,definition,conversation,identityId,bindingRevision){
  if(!Number.isSafeInteger(bindingRevision)||bindingRevision<0||!isRoleReminderModule(moduleId)||!grant.read
    ||actor.id!==binding.instanceId||actor.worldId!==binding.worldId
    ||grant.worldId!==binding.worldId||grant.instanceId!==binding.instanceId||grant.moduleId!==moduleId
    ||conversation.worldId!==binding.worldId||conversation.type!=='private'
    ||!identityId||identityId===actor.id||conversation.participantIds.length!==2
    ||!conversation.participantIds.includes(actor.id)||!conversation.participantIds.includes(identityId))throw Error('REMINDER_SCOPE_UNAVAILABLE')
  // A reminder chooses a safe phrase using only the bound role's style. It
  // never queries life records, memory, lore, chat history or user identity.
  const speechStyle=Array.from(definition.speechStyle).slice(0,500).join('')
  const templates=ROLE_REMINDER_TEMPLATES[/** @type {import('../services/kanataRoleReminderTemplates.js').ReminderModule} */(moduleId)]
  return {
    fingerprint:sha256Text(JSON.stringify(['p7-role-v1',moduleId,bindingRevision,binding.worldId,binding.instanceId,grant.id,grant.revision,actor.revision,actor.cardVersionId,conversation.id,conversation.revision,identityId,speechStyle])),
    messages:[
      {role:/** @type {const} */('system'),content:'根据角色语言风格选择最合适的普通提醒。仅输出一个选项数字 1、2 或 3，不生成额外文案。'},
      {role:/** @type {const} */('user'),content:JSON.stringify({style:speechStyle,choices:templates.map((text,index)=>({number:index+1,text}))})}
    ]
  }
}
/** @param {string} moduleId @param {unknown} text */
export function requireRoleReminder(moduleId,text){
  const selected=selectRoleReminder(moduleId,text)
  if(!selected)throw Error('REMINDER_INVALID_SELECTION')
  return selected
}
