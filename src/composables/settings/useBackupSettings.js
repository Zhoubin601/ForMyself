import { BACKUP_TYPE_OPTIONS, moduleRegistry } from '../../application/moduleRegistry.js'
import { restoreState } from '../../platform/storage/restoreState.js'
import { androidBackupFile } from '../../platform/storage/androidBackupFile.js'
import { createFullBackupRuntime } from '../../application/fullBackupRuntime.js'
import { Capacitor } from '@capacitor/core'
import { ref } from 'vue'
import { Filesystem, Directory, Encoding } from '@capacitor/filesystem'
import { Share } from '@capacitor/share'
import CryptoJS from 'crypto-js'
import { syncReminderNotifications } from '../../services/notificationService'
import { getPersonalizedReminderBodies } from '../../services/reminderSchedule'
import { beginNativeActivityGuard, withNativeActivityGuard } from '../../services/nativeActivityGuard'
import { formatLocalDate } from '../../shared/date.js'
import { buildFullBackupSnapshot, getFullBackupCounts, normalizeFullBackupSnapshot } from '../../services/fullBackup'
import { buildMoodBackupSnapshot, normalizeMoodBackupSnapshot } from '../../features/mood/moodRecords'
import { buildChatBackupSnapshot, normalizeChatBackupSnapshot } from '../../features/chat/chatRecords'
import { syncChatProactiveNotifications } from '../../features/chat/chatProactive'
import { syncChatFollowupNotifications } from '../../features/chat/chatFollowup'
import { useAuthStore } from '../../stores/auth'
import { useProtectedAccessStore } from '../../stores/protectedAccess.js'
import { useDebtStore } from '../../stores/debt'
import { normalizeDebtGroups } from '../../services/debtOrdering.js'
import { useWeightStore } from '../../stores/weight'
import { useMoodStore } from '../../features/mood/moodStore'
import { useSettingsStore } from '../../stores/settings'
import { usePasswordVaultStore } from '../../stores/passwordVault'
import { readTodoBackup } from '../../features/todo/todoCore.js'
import { useTodoStore } from '../../features/todo/todoStore.js'
import { useScheduleStore } from '../../features/schedule/scheduleStore'
import { useChatStore } from '../../features/chat/chatStore'
import { syncScheduleNotifications } from '../../features/schedule/scheduleNotificationService'
import { normalizeScheduleData } from '../../features/schedule/scheduleCore'
import { appAlert, appConfirm, appToast } from '../../services/uiFeedback'

export function useBackupSettings() {

  const authStore = useAuthStore()
  const protectedAccess = useProtectedAccessStore()
  const backupModules = (type = exportDataType.value) => type === 'full' ? protectedAccess.moduleIds
    : moduleRegistry.list.filter(m => m.access && m.backup?.id === type).map(m => m.id)
  const debtStore = useDebtStore()
  const weightStore = useWeightStore()
  const moodStore = useMoodStore()
  const settingsStore = useSettingsStore()
  const vaultStore = usePasswordVaultStore()
  const scheduleStore = useScheduleStore()
  const todoStore = useTodoStore()
  const chatStore = useChatStore()

  const fileInputRef = ref(null)

  const exportDataType = ref('full')
  const backupPickerOpen = ref(false)
  const isExporting = ref(false)

  const backupTypeOptions = BACKUP_TYPE_OPTIONS

  // --- 数据导出/导入 ---
  const getDataTypeLabel = (type = exportDataType.value) => {
    return backupTypeOptions.find(item => item.value === type)?.label.replace('数据（全部数据与设置）', '数据') || '数据'
  }

  const getDataArray = type => fullBackup.registry.singleExport(type)
  const setDataArray = (data, overwrite) => fullBackup.registry.singleImport(exportDataType.value, data, { overwrite })
  const getFilePrefix = type => type === 'full' ? 'Full' : moduleRegistry.list.find(m => m.backup?.id === type)?.backup.prefix

  const fullBackup = createFullBackupRuntime()
  const { createFullBackupSnapshot, applyFullBackupSnapshot } = fullBackup
  const restoreFullBackup = snapshot => fullBackup.restore(snapshot, authStore.savedMasterPwd)

  const downloadAsFile = (content, filename) => {
    const blob = new Blob([content], { type: 'application/json' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = filename
    document.body.appendChild(a)
    a.click()
    document.body.removeChild(a)
    URL.revokeObjectURL(url)
  }

  const ensureOrdinaryDataReady = async () => {
    const required = { savings: debtStore, weight: weightStore, mood: moodStore, schedules: scheduleStore }
    const targets = exportDataType.value === 'full' ? Object.values(required) : [required[exportDataType.value]].filter(Boolean)
    if (targets.some(store => !store.isDataLoaded)) throw new Error('部分数据尚未安全读取，请重试读取后再备份或导入')
    for (const store of targets) await store.flush()
  }

  const prepareEncryptedExport = async (type, password, session) => {
    const isFullBackup = type === 'full'
    if (!isFullBackup) {
      if (type === 'todos') await todoStore.load()
      await fullBackup.registry.flush([type])
    }
    const data = isFullBackup ? await fullBackup.exportFullBackupSnapshot() : getDataArray(type)
    if (session !== authStore.sessionRevision || !password) return false

    const empty = {
      schedules: () => !data.series.length,
      chat: () => !data.data.messages.length && !data.data.memories.length,
      mood: () => !data.data.records.length
    }
    if (!isFullBackup && (empty[type]?.() ?? (Array.isArray(data) && data.length === 0))) return { session, empty: true }
    return {
      session,
      filename: `ForMyself_${getFilePrefix(type)}_Backup_${formatLocalDate()}.json`,
      data: CryptoJS.AES.encrypt(JSON.stringify(data), password).toString()
    }
  }

  const saveEncryptedExport = async (type, { filename, data, session }) => {
    if (!Capacitor.isNativePlatform()) {
      downloadAsFile(data, filename)
      return true
    }
    if (type === 'full' && Capacitor.getPlatform() === 'android') {
      // Activity state carries the call options. Keep the ciphertext in a cache file.
      const cachePath = `backup-exports/${globalThis.crypto.randomUUID()}.enc`
      const target = { path: cachePath, directory: Directory.Cache }
      try {
        await Filesystem.writeFile({ ...target, data, encoding: Encoding.UTF8, recursive: true })
        if (session !== authStore.sessionRevision) return false
        const result = await withNativeActivityGuard(() => androidBackupFile.save({ filename, cachePath }))
        if (result.saved) appToast('完整备份已保存', { tone: 'success' })
        return result.saved
      } finally {
        await Filesystem.deleteFile(target).catch(() => {})
      }
    }
    const { uri } = await Filesystem.writeFile({ path: filename, data, directory: Directory.Cache, encoding: Encoding.UTF8 })
    if (session !== authStore.sessionRevision) return false
    try {
      await withNativeActivityGuard(() => Share.share({ title: `导出${getDataTypeLabel(type)}加密备份`, files: [uri] }))
      return true
    } catch (error) {
      if (error?.message === 'Share canceled') return false
      throw error
    }
  }

  const exportJSON = async () => {
    if (isExporting.value) return false
    const type = exportDataType.value
    isExporting.value = true
    let backup
    try {
      backup = await protectedAccess.runOperation(backupModules(type), (password, session) =>
        prepareEncryptedExport(type, password, session))
      if (!backup || backup.session !== authStore.sessionRevision) return false
      if (backup.empty) {
        void appAlert(`没有检测到可导出的${getDataTypeLabel(type)}`)
        return false
      }
      return await saveEncryptedExport(type, backup)
    } catch {
      const aiNotReady = type === 'full' && ['loading', 'load-error', 'resetting', 'reset-error'].includes(settingsStore.apiKeyStorageStatus)
      const message = restoreState.blocked ? restoreState.message
        : backup ? '无法保存备份文件，请检查保存位置后重试。'
          : aiNotReady ? '请在「AI 服务」中重试读取已保存的配置，或删除旧配置后再导出完整备份。'
            : '备份数据尚未读取或保存成功，请检查数据状态后重试。'
      void appAlert(message, { title: '导出备份失败', tone: 'danger' })
      return false
    } finally {
      isExporting.value = false
    }
  }

  const triggerImport = async () => {
    if (isExporting.value) return
    if (!await protectedAccess.ensureModules(backupModules())) return
    if (!fileInputRef.value) return
    beginNativeActivityGuard()
    fileInputRef.value.click()
  }

  const handleFileUpload = (event) => {
    const file = event.target.files[0]
    if (!file) return
    const reader = new FileReader()
    reader.onload = async (e) => protectedAccess.runOperation(backupModules(), async (password, session) => {
      let decoded = false
      try {
        const encryptedContent = e.target.result
        const bytes = CryptoJS.AES.decrypt(encryptedContent, password)
        const decryptedData = bytes.toString(CryptoJS.enc.Utf8)
        if (!decryptedData) throw new Error('密码错误')
        const importedData = JSON.parse(decryptedData)
        decoded = true
        await ensureOrdinaryDataReady()
        const label = getDataTypeLabel()

        if (exportDataType.value === 'todos') {
          const data = readTodoBackup(importedData)
          if (!await appConfirm(`待办备份包含 ${data.tasks.length} 个任务版本和 ${data.completions.length} 条完成记录。继续将覆盖当前待办，其他模块保持不变。`, {title:'恢复每日待办？', confirmText:'覆盖并恢复',destructive:true})) return
          if (session !== authStore.sessionRevision) return
          await setDataArray(data, true)
          appToast('待办恢复成功')
          return
        }
        if (exportDataType.value === 'full') {
          const snapshot = normalizeFullBackupSnapshot(importedData)
          const counts = getFullBackupCounts(snapshot)
          const confirmed = await appConfirm(
        `完整备份包含：\n省钱 ${counts.savings} 项、体重 ${counts.weight} 条、心情 ${counts.mood} 条、密码 ${counts.passwords} 项、日程 ${counts.schedules} 项、待办 ${counts.todos} 个版本、聊天 ${counts.chatMessages} 条、长期记忆 ${counts.chatMemories} 条，以及女朋友头像。\n\n继续将覆盖以上全部数据和应用设置。主密码与设备生物识别凭据不会改变。`,
            { title: '恢复完整备份？', confirmText: '覆盖并恢复', destructive: true }
          )
          if (!confirmed) return
          if (session !== authStore.sessionRevision) return
          await restoreFullBackup(snapshot)
          appToast('完整数据恢复成功', { tone: 'success', duration: 3200 })
          return
        }

        if (exportDataType.value === 'schedules') {
          const normalized = normalizeScheduleData(importedData)
          const overwrite = await appConfirm(
            `成功解密出 ${normalized.series.length} 条日程。\n选择“覆盖”会替换当前日程和标签；取消则执行合并。`,
            { title: '选择恢复方式', confirmText: '覆盖当前数据', cancelText: '合并数据' }
          )
          if (session !== authStore.sessionRevision) return
          await setDataArray(normalized, overwrite)
          appToast('日程数据恢复成功', { tone: 'success' })
          return
        }

        if (exportDataType.value === 'chat') {
          const snapshot = normalizeChatBackupSnapshot(importedData)
          const overwrite = await appConfirm(
        `成功解密出 ${snapshot.data.messages.length} 条聊天和 ${snapshot.data.memories.length} 条长期记忆。\n选择“覆盖”会替换名字、头像、聊天和记忆；取消则合并数据并保留当前名字与头像。`,
            { title: '恢复温馨小家', confirmText: '覆盖当前数据', cancelText: '合并数据' }
          )
          if (session !== authStore.sessionRevision) return
          await setDataArray(snapshot.data, overwrite)
          appToast('温馨小家数据恢复成功', { tone: 'success' })
          return
        }

        if (exportDataType.value === 'mood') {
          const snapshot = normalizeMoodBackupSnapshot(importedData, moodStore.moodDefinitions)
          const overwrite = await appConfirm(
            `成功解密出 ${snapshot.data.records.length} 条心情记录，并包含标签与心情等级配置。\n选择“覆盖”会替换当前心情数据；取消则合并记录和等级。`,
            { title: '恢复心情日记', confirmText: '覆盖当前数据', cancelText: '合并数据' }
          )
          if (session !== authStore.sessionRevision) return
          await setDataArray(snapshot, overwrite)
          appToast('心情日记数据恢复成功', { tone: 'success' })
          return
        }

        if (exportDataType.value === 'savings') {
          const records = Array.isArray(importedData) ? importedData : importedData?.records
          if (!Array.isArray(records)) throw new Error('格式错误')
          const groups = normalizeDebtGroups(importedData?.groups, records)
          const overwrite = await appConfirm(`成功解密出 ${records.length} 条省钱计划和 ${groups.length} 个分组。\n选择“覆盖”会替换当前计划与分组；取消则合并。`, {
            title: '选择恢复方式', confirmText: '覆盖当前数据', cancelText: '合并数据'
          })
          if (session !== authStore.sessionRevision) return
          await setDataArray({ records, groups }, overwrite)
          appToast('省钱数据恢复成功', { tone: 'success' })
          return
        }

        if (!Array.isArray(importedData)) throw new Error('格式错误')

        if (await appConfirm(`成功解密出 ${importedData.length} 条${label}项目。\n选择“覆盖”会替换当前数据；取消则执行追加。`, {
          title: '选择恢复方式',
          confirmText: '覆盖当前数据',
          cancelText: '追加数据'
        })) {
          if (session !== authStore.sessionRevision) return
          await setDataArray(importedData, true)
        } else {
          if (session !== authStore.sessionRevision) return
          await setDataArray(importedData, false)
        }
        appToast(`${label}数据恢复成功`, { tone: 'success' })
      } catch (error) {
        if (restoreState.blocked) return appAlert(restoreState.message)
        if (decoded && exportDataType.value !== 'full') return appAlert('备份已解密，但恢复或同步失败，请检查保存状态并重试：' + error.message)
        if (error?.rollbackFailed) return appAlert('完整恢复回滚失败，请保留应用数据并重试恢复')
        if (exportDataType.value === 'todos') {
          appAlert('待办恢复失败：文件格式、版本或主密码不匹配；原待办保留')
        } else if (exportDataType.value === 'full') {
          appAlert('完整备份恢复失败：文件损坏、版本不兼容或主密码不匹配')
        } else {
          appAlert('解密失败：主密码与当前备份包不匹配')
        }
      } finally {
        event.target.value = ''
      }
    })
    reader.readAsText(file)
  }


  return {
    Capacitor,
    Filesystem,
    Directory,
    Encoding,
    Share,
    CryptoJS,
    syncReminderNotifications,
    getPersonalizedReminderBodies,
    beginNativeActivityGuard,
    buildFullBackupSnapshot,
    getFullBackupCounts,
    normalizeFullBackupSnapshot,
    buildMoodBackupSnapshot,
    normalizeMoodBackupSnapshot,
    buildChatBackupSnapshot,
    normalizeChatBackupSnapshot,
    syncChatProactiveNotifications,
    syncChatFollowupNotifications,
    syncScheduleNotifications,
    normalizeScheduleData,
    appAlert,
    appConfirm,
    appToast,
    authStore,
    debtStore,
    weightStore,
    moodStore,
    settingsStore,
    vaultStore,
    scheduleStore,
    chatStore,
    fileInputRef,
    exportDataType,
    backupPickerOpen,
    isExporting,
    backupTypeOptions,
    getDataTypeLabel,
    getDataArray,
    setDataArray,
    getFilePrefix,
    createFullBackupSnapshot,
    applyFullBackupSnapshot,
    restoreFullBackup,
    downloadAsFile,
    exportJSON,
    triggerImport,
    handleFileUpload
  }
}
