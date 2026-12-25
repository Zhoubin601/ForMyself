// @ts-check
// Only these fixed, non-personal strings may leave the app on a lock screen.
// Provider output selects a number; it is never itself notification text.
export const ROLE_REMINDER_TEMPLATES = Object.freeze({
  mood: Object.freeze(['给今天留下一点真实的感受吧。', '今天辛苦了，记得照顾自己的心情。', '慢下来，给自己一点记录心情的时间。']),
  weight: Object.freeze(['保持相同时间记录，趋势会更有参考价值。', '记得今天的记录，不必急于评价自己。', '按自己的节奏，坚持记录就好。']),
  savings: Object.freeze(['一点点积累，也是在向目标靠近。', '今天也抽一点时间看看计划吧。', '稳稳地向目标前进，别忘记记录。']),
})
/** @typedef {keyof typeof ROLE_REMINDER_TEMPLATES} ReminderModule */
/** @param {string} moduleId */
export const isRoleReminderModule = moduleId => Object.hasOwn(ROLE_REMINDER_TEMPLATES,moduleId)
/** @param {string} moduleId @param {unknown} body */
export function isSafeRoleReminder(moduleId,body){
  return isRoleReminderModule(moduleId)&&ROLE_REMINDER_TEMPLATES[/** @type {ReminderModule} */(moduleId)].some(text=>text===body)
}
/** @param {string} moduleId @param {unknown} content */
export function selectRoleReminder(moduleId,content){
  if(!isRoleReminderModule(moduleId)||typeof content!=='string'||!/^[123]$/.test(content.trim()))return ''
  return ROLE_REMINDER_TEMPLATES[/** @type {ReminderModule} */(moduleId)][Number(content.trim())-1]
}
