import { expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import KanataP7SqliteView from '../src/features/chat/KanataP7SqliteView.vue'

it('commits only on explicit submit and clears a draft already saved when its reply fails', async () => {
  const messages = []
  const activate = vi.fn()
  const send = vi.fn(async (_conversation, options) => {
    messages.push({ id: 'saved', content: options.text })
    throw Object.assign(new Error('mock completion error'), { sourceSaved: true })
  })
  const wrapper = mount(KanataP7SqliteView, { props: { store: {
    isDataLoaded: true,
    bindings: {
      world: {
        listWorlds: async () => ({ entries: [{ id: 'world', title: 'Send world' }], cursor: null }),
        select: () => ({ list: async () => ({ entries: [{ id: 'conversation', title: 'Send conversation' }] }) }),
      },
      chat: { activate, send },
      readRecent: async () => ({ messages: [...messages] }),
    },
  } } })
  try {
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === 'Send world').trigger('click')
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === 'Send conversation').trigger('click')
    await flushPromises()
    expect(activate).not.toHaveBeenCalled()
    await wrapper.get('[data-test="kanata-p7-send-textarea"]').setValue('  synthetic send  ')
    await wrapper.get('[data-test="kanata-p7-send-form"]').trigger('submit')
    await flushPromises()
    expect(activate).toHaveBeenNthCalledWith(1, { worldId: 'world', conversationId: 'conversation' }, { poll: false })
    expect(send).toHaveBeenCalledExactlyOnceWith('conversation', { text: 'synthetic send', timing: 'immediate' })
    expect(wrapper.get('ol').text()).toContain('synthetic send')
    expect(wrapper.get('[data-test="kanata-p7-send-textarea"]').element.value).toBe('')
  } finally { wrapper.unmount() }
})
