import { afterEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import KanataP7ProductLifePolicy from '../src/features/chat/KanataP7ProductLifePolicy.vue'
import { shallowReactive } from 'vue'
let view
afterEach(()=>view?.unmount())
it('real product view uses independent native permission and activity revisions, then verifies each readback',async()=>{
  let role={moduleId:'home',bindingRevision:2,grantRevision:4,role:{worldId:'world',instanceId:'actor',name:'合成角色'},status:'ready',read:true,remember:false,share:false}
  let projection={world:{worldId:'world',worldRevision:7,autonomyEnabled:true,proactiveEnabled:false,notificationsEnabled:true}}
  const execute=vi.fn(async command=>{
    if(command.type==='inspectLifeBinding')return role
    if(command.type==='setLifeGrant'){
      expect(command.bindingRevision).toBe(2);expect(command.grantRevision).toBe(4);expect(command.read).toBe(false);expect(command.remember).toBe(false);expect(command.share).toBe(false)
      role={...role,grantRevision:5,read:false};return {projection:role}
    }
    if(command.type==='inspectWorldActivity')return {projection}
    if(command.type==='listActors')return {entries:[]}
    if(command.type==='setWorldActivity'){
      expect(command.worldRevision).toBe(7);expect(command.autonomyEnabled).toBe(false);expect(command.proactiveEnabled).toBe(false);expect(command.notificationsEnabled).toBe(true)
      projection={world:{...projection.world,worldRevision:8,autonomyEnabled:false}};return {projection}
    }
    throw Error(command.type)
  })
  const store=shallowReactive({isDataLoaded:true,bindings:{settings:{execute}}})
  view=mount(KanataP7ProductLifePolicy,{props:{store,worldId:'world'}})
  await view.get('button').trigger('click')
  await view.get('[data-test=p7-product-life-inspect]').trigger('click');await flushPromises()
  await view.get('[data-test=p7-product-life-grant-fields] input[type=checkbox]').setValue(false)
  await view.get('[data-test=p7-product-life-grant-save]').trigger('click');await flushPromises()
  expect(view.text()).toContain('角色权限已保存并核对')
  await view.get('[data-test=p7-product-activity-inspect]').trigger('click');await flushPromises()
  await view.get('[data-test=p7-product-activity-fields] input[type=checkbox]').setValue(false)
  await view.get('[data-test=p7-product-activity-save]').trigger('click');await flushPromises()
  expect(view.text()).toContain('活动开关已保存并核对')
  expect(execute.mock.calls.map(([c])=>c.type)).toEqual(['inspectLifeBinding','setLifeGrant','inspectLifeBinding','inspectWorldActivity','listActors','setWorldActivity','inspectWorldActivity'])
})
