<script setup>
import { computed, onBeforeUnmount, ref, useId, watch } from 'vue'

const MAX_UTF16_LENGTH = 4000
const GENERIC_SEND_ERROR = '发送失败，请稍后重试。'
const UNCONFIRMED_ERROR = '发送结果未确认。请先核对会话记录，不要重复发送。'
const STILL_UNCONFIRMED = '还没有确认这条消息是否保存。请检查会话记录，不要重复发送。'
const CONFIRMED_BY_READBACK = '已在会话里找到这条消息，不用重发。'
const LENGTH_ERROR = '消息内容不能超过 4000 个字符。'



const props = defineProps({
  scopeKey: { type: String, default: '' },
  enabled: { type: Boolean, default: false },
  onSend: { type: Function, required: true },
  onCancel: { type: Function, default: null },
  onReconcile: { type: Function, default: null },
})

const instanceId = useId()
const textareaId = `kanata-p7-send-input-${instanceId}`
const errorId = `kanata-p7-send-error-${instanceId}`

const draft = ref('')
const pending = ref(false)
const awaitingReadback = ref(false)
const reconciling = ref(false)
const canReconcile = computed(() => awaitingReadback.value && typeof props.onReconcile === 'function')
let uncertainDraft = ''
let pendingMessageId
const errorMessage = ref('')

let generation = 0
let unmounted = false

const trimmedDraft = computed(() => draft.value.trim())
const hasCancelHandler = computed(() => typeof props.onCancel === 'function')
const canCancel = computed(() => pending.value && hasCancelHandler.value)
const canSubmit = computed(() => (
  props.enabled
  && !pending.value
  && !awaitingReadback.value
  && trimmedDraft.value.length > 0
  && draft.value.length <= MAX_UTF16_LENGTH
))

function resetState() {
  generation++
  pending.value = false
  awaitingReadback.value = false
  reconciling.value = false
  uncertainDraft = ''
  pendingMessageId = undefined
  draft.value = ''
  errorMessage.value = ''
}

watch(() => props.scopeKey, () => {
  resetState()
}, { flush: 'sync' })

onBeforeUnmount(() => {
  unmounted = true
  resetState()
})

async function handleSubmit() {
  if (!props.enabled || pending.value || awaitingReadback.value || typeof props.onSend !== 'function') return
  if (draft.value.length > MAX_UTF16_LENGTH) {
    errorMessage.value = LENGTH_ERROR
    return
  }
  const text = trimmedDraft.value
  if (!text || text.length > MAX_UTF16_LENGTH) return

  const attemptGeneration = ++generation
  const attemptScope = props.scopeKey
  const sentDraft = draft.value
  const isCurrentAttempt = () => (
    !unmounted
    && attemptGeneration === generation
    && attemptScope === props.scopeKey
  )

  pending.value = true
  errorMessage.value = ''
  try {
    await props.onSend(text)
    if (!isCurrentAttempt()) return
    if (draft.value === sentDraft) {
      draft.value = ''
    }
  } catch (error) {
    if (isCurrentAttempt()) {
      awaitingReadback.value = error?.commitUnconfirmed === true
        || error?.message === 'P7_NATIVE_CHAT_SEND_UNCONFIRMED'
      if (awaitingReadback.value) {
        uncertainDraft = sentDraft
        pendingMessageId = typeof error?.pendingMessageId === 'string' ? error.pendingMessageId : undefined
      }
      errorMessage.value = awaitingReadback.value ? UNCONFIRMED_ERROR : GENERIC_SEND_ERROR
    }
  } finally {
    if (isCurrentAttempt()) {
      pending.value = false
    }
  }
}

async function reconcileSend() {
  if (!props.enabled || !canReconcile.value || reconciling.value) return
  const attemptGeneration = generation
  reconciling.value = true
  let saved = false
  try {
    saved = (await props.onReconcile(pendingMessageId)) === true
  } catch {
    // A failed or incomplete read does not confirm a rollback.
  }
  if (unmounted || generation !== attemptGeneration) return
  reconciling.value = false
  if (!saved) {
    errorMessage.value = STILL_UNCONFIRMED
    return
  }
  awaitingReadback.value = false
  if (draft.value === uncertainDraft) draft.value = ''
  uncertainDraft = ''
  pendingMessageId = undefined
  errorMessage.value = CONFIRMED_BY_READBACK
}

function handleCancel() {
  if (!pending.value || !hasCancelHandler.value) return
  generation++
  pending.value = false
  errorMessage.value = ''
  try {
    const result = props.onCancel()
    if (result && typeof result.catch === 'function') {
      result.catch(() => {})
    }
  } catch {
    // Keep cancelled state clean without exposing raw errors.
  }
}
</script>

<template>
  <form
    class="kanata-p7-send-form"
    data-test="kanata-p7-send-form"
    :aria-busy="pending ? 'true' : 'false'"
    @submit.prevent="handleSubmit"
  >
    <label :for="textareaId" class="kanata-p7-send-label">发送消息</label>
    <textarea
      :id="textareaId"
      v-model="draft"
      class="kanata-p7-send-textarea"
      data-test="kanata-p7-send-textarea"
      maxlength="4000"
      rows="3"
      placeholder="输入消息内容（最多 4000 个字符）"
      :disabled="!enabled"
      :aria-invalid="errorMessage ? 'true' : 'false'"
      :aria-describedby="errorMessage ? errorId : undefined"
    />
    <p
      v-if="errorMessage"
      :id="errorId"
      class="kanata-p7-send-error"
      data-test="kanata-p7-send-error"
      role="alert"
    >
      {{ errorMessage }}
    </p>
    <div class="kanata-p7-send-actions">
      <button
        type="submit"
        class="kanata-p7-send-submit"
        data-test="kanata-p7-send-submit"
        :disabled="!canSubmit"
      >
        {{ pending ? '发送中…' : '发送' }}
      </button>
      <button
        v-if="canReconcile"
        type="button"
        data-test="kanata-p7-send-reconcile"
        :disabled="!enabled || reconciling"
        @click="reconcileSend"
      >
        {{ reconciling ? '正在核对…' : '核对会话记录' }}
      </button>
      <button
        v-if="canCancel"
        type="button"
        class="kanata-p7-send-cancel"
        data-test="kanata-p7-send-cancel"
        @click="handleCancel"
      >
        取消发送
      </button>
    </div>
  </form>
</template>

<style scoped>
.kanata-p7-send-form {
  display: flex;
  flex-direction: column;
  gap: 0.5rem;
}

.kanata-p7-send-label {
  font-weight: 600;
}

.kanata-p7-send-textarea {
  width: 100%;
  resize: vertical;
  font: inherit;
  padding: 0.5rem;
}

.kanata-p7-send-error {
  margin: 0;
  color: #b91c1c;
}

.kanata-p7-send-actions {
  display: flex;
  gap: 0.5rem;
}
</style>
