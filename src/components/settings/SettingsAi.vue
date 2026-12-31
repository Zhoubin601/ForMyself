<script setup>
import { computed, nextTick, ref, toRefs } from 'vue'
import { appConfirm, appToast } from '../../services/uiFeedback.js'
const props = defineProps({ model: { type: Object, required: true } })
const { isGeneralSection, isTestingAI, settingsStore, testAIConnection } = toRefs(props.model)
const isSaving = ref(false)
const apiKeyInput = ref(null)
const storageStatus = computed(() => settingsStore.value.apiKeyStorageStatus)
const fieldsDisabled = computed(() => !settingsStore.value.isDataLoaded ||
  ['loading', 'load-error', 'resetting', 'reset-error'].includes(storageStatus.value))
const statusMessage = computed(() => ({
  loading: '正在读取 API Key…',
  empty: '尚未配置 API Key。',
  saving: '正在保存 API Key，请稍候…',
  saved: 'API Key 已安全保存。',
  'save-error': 'API Key 保存失败，请重试保存，成功前请勿关闭应用。',
  'load-error': 'API Key 读取失败。可以重试读取已保存的配置，或删除旧配置后重新设置。',
  resetting: '正在删除旧配置…',
  'reset-error': 'AI 配置删除失败，请重试删除。'
})[storageStatus.value] || '')
const saveSettings = async () => {
  isSaving.value = true
  try {
    await settingsStore.value.saveAiSettings()
    appToast('AI 配置已保存', { tone: 'success' })
  } catch {
    appToast('AI 配置保存失败，请重试', { tone: 'danger' })
  } finally { isSaving.value = false }
}
const resetSettings = async () => {
  const confirmed = await appConfirm('此操作会删除旧的 API Key，并将接口地址和模型恢复为默认值。之后可以输入新的配置。', {
    title: '删除旧的 AI 配置？',
    confirmText: '删除旧配置',
    destructive: true
  })
  if (!confirmed) return
  try {
    await settingsStore.value.resetAiSettings()
    appToast('旧 AI 配置已删除，可以重新设置', { tone: 'success' })
    await nextTick()
    apiKeyInput.value?.focus()
  } catch {
    appToast('AI 配置删除失败，请重试', { tone: 'danger' })
  }
}
</script>

<template>
    <!-- AI 情绪陪伴引擎 -->
    <div v-if="isGeneralSection('ai')" class="setting-section ai-settings-section">
      <h3 class="caption body-muted section-title">🤖 AI 情绪陪伴 (BYOK)</h3>
      <div class="store-utility-card" style="margin-top: 8px;">
        <p class="caption body-muted" style="margin: 0 0 16px 0;">自备 Key 接入，兼容 DeepSeek / OpenAI / 通义千问等标准 API。使用 AI 时，所选聊天与生活上下文会发送给这里配置的服务商；密码库、主密码、API Key 和其他安全凭据绝不会作为聊天上下文发送。</p>
        <div class="input-group">
          <label for="ai-provider-url" class="caption">API 接口地址</label>
          <input id="ai-provider-url" v-model="settingsStore.aiProviderUrl" :disabled="fieldsDisabled" type="text" class="apple-input" placeholder="https://api.deepseek.com" autocomplete="off" spellcheck="false" />
        </div>
        <div class="input-group">
          <label for="ai-api-key" class="caption">API Key</label>
          <input id="ai-api-key" ref="apiKeyInput" v-model="settingsStore.aiApiKey" type="password" class="apple-input" :disabled="fieldsDisabled" placeholder="sk-..." aria-describedby="ai-key-storage-status" autocomplete="off" spellcheck="false" />
          <p id="ai-key-storage-status" class="caption body-muted" role="status" aria-atomic="true">{{ statusMessage }}</p>
          <button v-if="storageStatus === 'load-error' || storageStatus === 'save-error'" class="button-secondary-pill full-width" type="button" @click="settingsStore.retryApiKeyStorage()">
            {{ storageStatus === 'load-error' ? '重试读取已保存的配置' : '重试保存 API Key' }}
          </button>
          <button v-if="storageStatus !== 'loading'" class="button-secondary-pill full-width danger-text ai-reset-button" type="button" :disabled="!settingsStore.isDataLoaded || storageStatus === 'resetting' || isSaving || isTestingAI" @click="resetSettings">
            {{ storageStatus === 'reset-error' ? '重试删除旧配置' : '删除旧配置' }}
          </button>
        </div>
        <div class="input-group">
          <label for="ai-model" class="caption">模型名称</label>
          <input id="ai-model" v-model="settingsStore.aiModel" :disabled="fieldsDisabled" type="text" class="apple-input" placeholder="deepseek-chat / gpt-4o-mini" autocomplete="off" spellcheck="false" />
        </div>
        <button class="button-secondary-pill full-width" type="button" style="margin-top: 8px;" :disabled="fieldsDisabled || isSaving" @click="saveSettings">
          {{ isSaving ? '正在保存…' : '保存配置' }}
        </button>
        <button class="button-primary full-width" style="margin-top: 8px;" :disabled="isTestingAI || isSaving || fieldsDisabled" @click="testAIConnection">
          {{ isTestingAI ? '⏳ 连接测试中...' : '⚡ 测试 AI 握手' }}
        </button>
      </div>
    </div>
</template>

<style scoped>
.ai-settings-section .full-width {
  display: flex;
  justify-content: center;
  width: 100%;
  min-height: 48px;
}
.ai-settings-section button:disabled { opacity: .5; cursor: default; }
.ai-reset-button { margin-top: 8px; }
</style>
