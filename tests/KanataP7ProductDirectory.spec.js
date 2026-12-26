import { afterEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import KanataP7SqliteView from '../src/features/chat/KanataP7SqliteView.vue'
import { createKanataP7NativeSharedReadStore } from '../src/application/kanataP7NativeSharedReadStore.js'

const world='00000000-0000-4000-8000-000000000011'
const conv='00000000-0000-4000-8000-000000000012'
const instance='00000000-0000-4000-8000-000000000013'
const ok=data=>({state:'OK',data})
let hook,view
afterEach(()=>{view?.unmount();hook?.dispose();view=null;hook=null})
function port(){
  let title='',rev=1,attached=false
  const execute=vi.fn(async({command:c})=>{
    if(c.type==='listWorlds')return ok({entries:title?[{id:world,title}]:[]})
    if(c.type==='inspectDefaultPreset')return ok({available:false})
    if(c.type==='createWorld'){title=c.title;return ok({worldId:world,title,revision:1})}
    if(c.type==='inspectWorldTitle')return ok({worldId:world,title,revision:rev})
    if(c.type==='renameWorld'){expect(c.expectedRevision).toBe(rev);title=c.title;rev++;return ok({worldId:world,title,revision:rev})}
    if(c.type==='listConversations')return ok({worldId:world,entries:attached?[{id:conv,title:'合成角色'}]:[]})
    if(c.type==='listCards')return ok({entries:[{id:'card-1',versionId:'version-1',title:'合成角色'}]})
    if(c.type==='attachCard'){expect(c.worldId).toBe(world);expect(c.cardId).toBe('card-1');expect(c.versionId).toBe('version-1');attached=true;return ok({worldId:world,conversationId:conv,instanceId:instance,title:'合成角色',revision:1})}
    if(c.type==='readConversation')return ok({worldId:world,conversationId:conv,messages:[]})
    throw Error('unexpected')
  })
  return {adopt:vi.fn(async()=>({state:'READY',lease:'native-product-test',revision:1})),revoke:vi.fn(async()=>{}),execute}
}
it('product shared view creates, renames with revision, and attaches current role within the selected native world',async()=>{
  const native=port()
  hook=createKanataP7NativeSharedReadStore(native,{productPreset:true})
  hook.setForeground(true);expect(await hook.unlock()).toBe(true)
  view=mount(KanataP7SqliteView,{props:{store:hook.store,isVisible:true}})
  await flushPromises()
  await view.get('[data-test=p7-product-world-create]').trigger('click')
  await view.get('[data-test=p7-product-directory-title]').setValue('合成新世界')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(view.get('[data-world-id='+world+']').text()).toBe('合成新世界')
  await view.get('[data-test=p7-product-world-rename]').trigger('click')
  await flushPromises()
  await view.get('[data-test=p7-product-directory-title]').setValue('改名后的世界')
  await view.get('form').trigger('submit')
  await flushPromises()
  expect(view.get('[data-world-id='+world+']').text()).toBe('改名后的世界')
  await view.get('[data-test=p7-product-card-attach]').trigger('click')
  await flushPromises()
  await view.get('[data-test=p7-product-add-card]').trigger('click')
  await flushPromises()
  expect(view.get('[data-conversation-id='+conv+']').text()).toBe('合成角色')
  expect(native.execute.mock.calls.map(([x])=>x.command.type).filter(x=>['createWorld','renameWorld','attachCard'].includes(x))).toEqual(['createWorld','renameWorld','attachCard'])
  await hook.lock();await flushPromises()
  expect(view.find('[data-test=p7-product-world-create]').exists()).toBe(false)
})
