import { afterEach, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import KanataP7ProductChatControls from '../src/features/chat/KanataP7ProductChatControls.vue'
import { shallowReactive } from 'vue'

let view
afterEach(()=>view?.unmount())
it('requires native revision before editing or deleting and exact group revision before changing limits',async()=>{
  const scope={worldId:'world',conversationId:'conversation'}
  const native={
    inspect:vi.fn(async()=>({messageId:'m',revision:4,content:'original',deleted:false})),
    revise:vi.fn(async()=>({messageId:'m',revision:5,deleted:false})),
    remove:vi.fn(async()=>({messageId:'m',revision:5,deleted:true})),
    kind:vi.fn(async()=>({kind:'group'})),
    inspectGroup:vi.fn(async()=>({revision:7,maxSpeakers:2,maxMessages:4})),
    setGroup:vi.fn(async()=>({revision:8,maxSpeakers:3,maxMessages:4})),
  }
  const store=shallowReactive({isDataLoaded:true,bindings:{messageControls:native}})
  view=mount(KanataP7ProductChatControls,{props:{store,...scope,messages:[{id:'m',role:'user',content:'original'}]}})
  await view.get('[data-test=p7-product-message-choice][data-message-id=m]').trigger('click')
  await view.get('[data-test=p7-product-message-inspect]').trigger('click');await flushPromises()
  await view.get('[data-test=p7-product-message-content]').setValue('updated')
  await view.get('[data-test=p7-product-message-save]').trigger('click');await flushPromises()
  expect(native.revise).toHaveBeenCalledWith(scope,'m',4,'updated',expect.any(Function))
  expect(native.remove).not.toHaveBeenCalled()
  await view.get('[data-test=p7-product-group-limits]').trigger('click');await flushPromises()
  await view.get('input[type=number]').setValue('3')
  await view.get('form').trigger('submit');await flushPromises()
  expect(native.setGroup).toHaveBeenCalledWith(scope,7,3,4,expect.any(Function))
  store.isDataLoaded=false;await flushPromises()
  expect(view.get('[data-test=p7-product-group-limits]').attributes('disabled')).toBeDefined()
})
