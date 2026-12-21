import { nextTick } from 'vue'
import { mount } from '@vue/test-utils'
import { afterEach, describe, expect, it, vi } from 'vitest'
import KanataP7SendForm from '../src/features/chat/KanataP7SendForm.vue'

function deferred() {
  let resolve
  let reject
  const promise = new Promise((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

async function flushAsync() {
  await Promise.resolve()
  await nextTick()
  await Promise.resolve()
  await nextTick()
}

let wrapper = null

afterEach(() => {
  wrapper?.unmount()
  wrapper = null
})

describe('KanataP7SendForm', () => {
  it('renders a Chinese labeled plain textarea with max 4000 UTF-16 and does not auto-send or auto-cancel on mount', () => {
    const onSend = vi.fn(() => Promise.resolve())
    const onCancel = vi.fn()
    wrapper = mount(KanataP7SendForm, {
      props: {
        scopeKey: 'w1:c1',
        enabled: true,
        onSend,
        onCancel,
      },
    })

    const label = wrapper.find('label')
    const textarea = wrapper.find('textarea')
    const submit = wrapper.find('button[type="submit"]')

    expect(label.exists()).toBe(true)
    expect(label.text()).toContain('发送消息')
    expect(label.attributes('for')).toBe(textarea.attributes('id'))
    expect(textarea.attributes('maxlength')).toBe('4000')
    expect(submit.attributes('disabled')).toBeDefined()
    expect(wrapper.find('[data-test="kanata-p7-send-cancel"]').exists()).toBe(false)
    expect(onSend).not.toHaveBeenCalled()
    expect(onCancel).not.toHaveBeenCalled()
  })

  it('keeps form disabled when enabled is false and sends trimmed text only on explicit submit', async () => {
    const onSend = vi.fn(() => Promise.resolve())
    wrapper = mount(KanataP7SendForm, {
      props: {
        scopeKey: 'w1:c1',
        enabled: false,
        onSend,
      },
    })

    const textarea = wrapper.find('textarea')
    const form = wrapper.find('form')
    expect(textarea.attributes('disabled')).toBeDefined()

    await textarea.setValue('  不可发送  ')
    await form.trigger('submit')
    expect(onSend).not.toHaveBeenCalled()

    await wrapper.setProps({ enabled: true })
    await textarea.setValue('   ')
    await form.trigger('submit')
    expect(onSend).not.toHaveBeenCalled()

    await textarea.setValue('  你好，彼方  ')
    expect(onSend).not.toHaveBeenCalled()

    await form.trigger('submit')
    await flushAsync()

    expect(onSend).toHaveBeenCalledTimes(1)
    expect(onSend).toHaveBeenCalledWith('你好，彼方')
    expect(textarea.element.value).toBe('')
  })

  it('blocks programmatic input over 4000 UTF-16 code units without calling onSend', async () => {
    const onSend = vi.fn(() => Promise.resolve())
    wrapper = mount(KanataP7SendForm, {
      props: {
        scopeKey: 'w1:c1',
        enabled: true,
        onSend,
      },
    })

    const textarea = wrapper.find('textarea')
    await textarea.setValue('a'.repeat(4001))
    expect(wrapper.find('button[type="submit"]').attributes('disabled')).toBeDefined()

    await wrapper.find('form').trigger('submit')
    await flushAsync()

    expect(onSend).not.toHaveBeenCalled()
    expect(wrapper.find('[role="alert"]').exists()).toBe(true)
  })

  it('allows only one in-flight send per current scope and prevents double submit', async () => {
    const pendingSend = deferred()
    const onSend = vi.fn(() => pendingSend.promise)
    wrapper = mount(KanataP7SendForm, {
      props: {
        scopeKey: 'w1:c1',
        enabled: true,
        onSend,
      },
    })

    const textarea = wrapper.find('textarea')
    const form = wrapper.find('form')
    const submit = wrapper.find('button[type="submit"]')

    await textarea.setValue('第一条消息')
    await form.trigger('submit')
    expect(onSend).toHaveBeenCalledTimes(1)
    expect(submit.attributes('disabled')).toBeDefined()
    expect(wrapper.find('[data-test="kanata-p7-send-cancel"]').exists()).toBe(false)

    await form.trigger('submit')
    expect(onSend).toHaveBeenCalledTimes(1)

    pendingSend.resolve()
    await flushAsync()

    expect(textarea.element.value).toBe('')
    expect(wrapper.find('button[type="submit"]').attributes('disabled')).toBeDefined()
  })

  it('preserves draft on success if the user changed the draft while in flight', async () => {
    const pendingSend = deferred()
    const onSend = vi.fn(() => pendingSend.promise)
    wrapper = mount(KanataP7SendForm, {
      props: {
        scopeKey: 'w1:c1',
        enabled: true,
        onSend,
      },
    })

    const textarea = wrapper.find('textarea')
    await textarea.setValue('第一条消息')
    await wrapper.find('form').trigger('submit')

    await textarea.setValue('继续编辑的新草稿')
    pendingSend.resolve()
    await flushAsync()

    expect(textarea.element.value).toBe('继续编辑的新草稿')
    expect(wrapper.find('button[type="submit"]').attributes('disabled')).toBeUndefined()
  })

  it('supports explicit cancel only when pending and ignores late resolve or reject', async () => {
    const firstSend = deferred()
    const secondSend = deferred()
    const onSend = vi.fn()
      .mockImplementationOnce(() => firstSend.promise)
      .mockImplementationOnce(() => secondSend.promise)
    const onCancel = vi.fn()

    wrapper = mount(KanataP7SendForm, {
      props: {
        scopeKey: 'w1:c1',
        enabled: true,
        onSend,
        onCancel,
      },
    })

    expect(wrapper.find('[data-test="kanata-p7-send-cancel"]').exists()).toBe(false)

    const textarea = wrapper.find('textarea')
    await textarea.setValue('待取消的消息')
    await wrapper.find('form').trigger('submit')

    const cancelButton = wrapper.find('[data-test="kanata-p7-send-cancel"]')
    expect(cancelButton.exists()).toBe(true)
    expect(cancelButton.attributes('type')).toBe('button')

    await cancelButton.trigger('click')
    expect(onCancel).toHaveBeenCalledTimes(1)
    expect(wrapper.find('[data-test="kanata-p7-send-cancel"]').exists()).toBe(false)
    expect(textarea.element.value).toBe('待取消的消息')

    firstSend.resolve()
    await flushAsync()
    expect(textarea.element.value).toBe('待取消的消息')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)

    await wrapper.find('form').trigger('submit')
    expect(onSend).toHaveBeenCalledTimes(2)
    await wrapper.find('[data-test="kanata-p7-send-cancel"]').trigger('click')
    expect(onCancel).toHaveBeenCalledTimes(2)

    secondSend.reject(new Error('LATE_CANCELLED_RAW_ERROR'))
    await flushAsync()
    expect(textarea.element.value).toBe('待取消的消息')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('LATE_CANCELLED_RAW_ERROR')
  })

  it('revokes local async results and clears draft and error on scope change or unmount without auto-cancelling', async () => {
    const firstSend = deferred()
    const secondSend = deferred()
    const onSend = vi.fn()
      .mockImplementationOnce(() => firstSend.promise)
      .mockImplementationOnce(() => secondSend.promise)
    const onCancel = vi.fn()

    wrapper = mount(KanataP7SendForm, {
      props: {
        scopeKey: 'w1:c1',
        enabled: true,
        onSend,
        onCancel,
      },
    })

    const textarea = wrapper.find('textarea')
    await textarea.setValue('旧会话消息')
    await wrapper.find('form').trigger('submit')

    await wrapper.setProps({ scopeKey: 'w1:c2' })
    expect(onCancel).not.toHaveBeenCalled()
    expect(textarea.element.value).toBe('')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    expect(wrapper.find('[data-test="kanata-p7-send-cancel"]').exists()).toBe(false)

    await textarea.setValue('新会话草稿')
    firstSend.reject(new Error('OLD_SCOPE_RAW_ERROR'))
    await flushAsync()

    expect(textarea.element.value).toBe('新会话草稿')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('OLD_SCOPE_RAW_ERROR')

    await wrapper.setProps({ scopeKey: 'w1:c1' })
    expect(textarea.element.value).toBe('')

    await textarea.setValue('再次发送')
    await wrapper.find('form').trigger('submit')
    expect(onSend).toHaveBeenCalledTimes(2)

    wrapper.unmount()
    wrapper = null
    expect(onCancel).not.toHaveBeenCalled()

    secondSend.resolve()
    await flushAsync()
  })

  it('retains draft and shows a generic separate Chinese error without surfacing raw response on failure', async () => {
    const onSend = vi.fn(() => Promise.reject(new Error('RAW_SQLITE_STACK_TOKEN_12345')))
    wrapper = mount(KanataP7SendForm, {
      props: {
        scopeKey: 'w1:c1',
        enabled: true,
        onSend,
      },
    })

    const textarea = wrapper.find('textarea')
    await textarea.setValue('发送失败保留文本')
    await wrapper.find('form').trigger('submit')
    await flushAsync()

    expect(textarea.element.value).toBe('发送失败保留文本')
    const alert = wrapper.find('[role="alert"]')
    expect(alert.exists()).toBe(true)
    expect(alert.text()).toBe('发送失败，请稍后重试。')
    expect(wrapper.text()).not.toContain('RAW_SQLITE_STACK_TOKEN_12345')
    expect(wrapper.find('button[type="submit"]').attributes('disabled')).toBeUndefined()

    await wrapper.setProps({ scopeKey: 'w1:c2' })
    expect(textarea.element.value).toBe('')
    expect(wrapper.find('[role="alert"]').exists()).toBe(false)
  })
})

it('does not resend in the same conversation after an unconfirmed commit', async () => {
  const onSend = vi.fn().mockRejectedValueOnce(Object.assign(new Error('private detail'), { commitUnconfirmed: true }))
    .mockResolvedValue(undefined)
  wrapper = mount(KanataP7SendForm, { props: { scopeKey: 'w1:c1', enabled: true, onSend } })
  const input = wrapper.find('textarea')
  await input.setValue('先确认有没有保存')
  await wrapper.find('form').trigger('submit')
  await flushAsync()
  expect(wrapper.find('[role=alert]').text()).toContain('发送结果未确认')
  expect(wrapper.find('[role=alert]').text()).not.toContain('private')
  expect(input.element.value).toBe('先确认有没有保存')
  await wrapper.find('form').trigger('submit')
  expect(onSend).toHaveBeenCalledTimes(1)
  await wrapper.setProps({ scopeKey: 'w1:c2' })
  await input.setValue('另一个会话')
  await wrapper.find('form').trigger('submit')
  expect(onSend).toHaveBeenCalledTimes(2)
})
