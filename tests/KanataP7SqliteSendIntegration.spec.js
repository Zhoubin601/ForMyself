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

it('checks exact committed IDs without replaying a write whose reply was lost', async () => {
  let visible = [{ id: 'older-copy', content: '相同的消息' }]
  const send = vi.fn(async () => {
    throw Object.assign(new Error('transport'), { commitUnconfirmed: true, pendingMessageId: 'known-id' })
  })
  const readRecent = vi.fn(async () => ({ messages: [...visible] }))
  const wrapper = mount(KanataP7SqliteView, { props: { store: {
    isDataLoaded: true,
    bindings: {
      world: {
        listWorlds: async () => ({ entries: [{ id: 'world', title: 'Send world' }], cursor: null }),
        select: () => ({ list: async () => ({ entries: [{ id: 'conversation', title: 'Send conversation' }] }) }),
      },
      chat: { activate: vi.fn(), send },
      readRecent,
    },
  } } })
  try {
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === 'Send world').trigger('click')
    await flushPromises()
    await wrapper.findAll('button').find(button => button.text() === 'Send conversation').trigger('click')
    await flushPromises()
    const draft = wrapper.get('[data-test="kanata-p7-send-textarea"]')
    await draft.setValue('相同的消息')
    await wrapper.get('[data-test="kanata-p7-send-form"]').trigger('submit')
    await flushPromises()
    expect(readRecent).toHaveBeenCalledTimes(1)
    await wrapper.get('[data-test="kanata-p7-send-reconcile"]').trigger('click')
    await flushPromises()
    expect(wrapper.get('[data-test="kanata-p7-send-error"]').text()).toContain('还没有确认')
    expect(draft.element.value).toBe('相同的消息')
    await wrapper.get('[data-test="kanata-p7-send-form"]').trigger('submit')
    expect(send).toHaveBeenCalledTimes(1)
    visible = [...visible, { id: 'known-id', content: '相同的消息' }]
    await wrapper.get('[data-test="kanata-p7-send-reconcile"]').trigger('click')
    await flushPromises()
    expect(readRecent).toHaveBeenCalledTimes(3)
    expect(send).toHaveBeenCalledTimes(1)
    expect(wrapper.get('ol').findAll('li')).toHaveLength(2)
    expect(wrapper.get('[data-test="kanata-p7-send-error"]').text()).toContain('已在会话里找到')
    expect(draft.element.value).toBe('')
  } finally { wrapper.unmount() }
})
