/**
 * Separate Vite split entry for native QA inspection of the app's shared restore & rotation gates.
 * Loaded dynamically ONLY when the isolated Kanata M6 restore bridge is registered (`com.yubin.formyself.m2qa`).
 */
import { restoreState } from './restoreState.js'
import { restoreJournal } from './restoreJournal.js'
import { writerAdmission } from './writerAdmission.js'
import {
  probeMasterPasswordRotation,
  getSharedMasterPasswordRotationCoordinator,
} from '../../application/masterPasswordRotationCoordinator.js'
import { ROTATION_TX_STATE } from '../../services/masterPasswordChange.js'
import { createMessageArchiveRepository } from '../../features/chat/storage/messageArchiveRepository.js'
import { createKanataRepository } from '../../features/chat/storage/kanataRepository.js'
import { createEmptyKanataData } from '../../features/chat/domain/kanataCore.js'
import { instantiateWorldPreset } from '../../features/chat/domain/presetCore.js'
import abydosPreset from '../../features/chat/presets/abydos.v1.json' with { type: 'json' }
import { mapInBatches } from '../../shared/async/mapInBatches.js'

/**
 * Deterministic synthetic Kanata dataset + multi-page archive seeder for M6-04 E2E / 100k benchmark.
 * Uses real `createMessageArchiveRepository().write()` and `createKanataRepository().write()`.
 *
 * @param {{
 *   password: string,
 *   activeMessages?: number,
 *   archivePages?: number,
 *   pageSize?: number,
 *   initKey?: string,
 * }} options
 */
async function seedKanataWorldWithArchives({
  password,
  activeMessages = 50,
  archivePages = 4,
  pageSize = 50,
  initKey = 'm604-e2e-seed',
}) {
  const base = instantiateWorldPreset(createEmptyKanataData('user-synth-e2e'), abydosPreset, {
    initializationKey: initKey,
    now: 1700000000000,
    timeZone: 'Asia/Shanghai',
    idFactory: (kind, key) => `${kind}-${[...key].reduce((v, c) => ((v * 31 + c.charCodeAt(0)) >>> 0), 1).toString(16)}`,
  })
  const worldId = base.worlds[0].id
  const conversationId = base.conversations[0].id
  const senderId = base.identities[0].id
  const characterName = base.cardVersions[0]?.definition?.name || '合成角色'

  const repo = createKanataRepository()
  const archives = repo.archives ?? createMessageArchiveRepository()
  await archives.retireExcept([]).catch(() => {})

  const pageIndices = Array.from({ length: archivePages }, (_, idx) => idx)
  const descriptors = archivePages > 0
    ? await mapInBatches(
        pageIndices,
        pageIdx => {
          const msgs = []
          for (let j = 0; j < pageSize; j += 1) {
            const seq = pageIdx * pageSize + j
            msgs.push({
              id: `arch-${String(seq).padStart(6, '0')}`,
              worldId,
              conversationId,
              role: seq % 2 === 0 ? 'user' : 'assistant',
              senderType: seq % 2 === 0 ? 'user' : 'character',
              senderId: seq % 2 === 0 ? senderId : base.instances[0].id,
              senderNameSnapshot: seq % 2 === 0 ? '用户' : characterName,
              content: `归档合成消息 #${seq}`,
              createdAt: 1700000010000 + seq * 10,
              revision: 1,
              status: 'complete',
              turnId: `turn-a-${seq}`,
              batchId: `batch-a-${Math.floor(seq / 10)}`,
            })
          }
          return archives.write(msgs, password, { worldId, conversationId })
        },
        8,
      )
    : []

  const activeOffset = archivePages * pageSize
  for (let i = 0; i < activeMessages; i += 1) {
    const seq = activeOffset + i
    base.messages.push({
      id: `act-${String(seq).padStart(6, '0')}`,
      worldId,
      conversationId,
      role: 'user',
      senderType: 'user',
      senderId,
      senderNameSnapshot: '合成用户',
      content: `活跃合成消息 #${seq}`,
      createdAt: 1700000010000 + seq * 10,
      revision: 1,
      status: 'complete',
      turnId: `turn-live-${seq}`,
      batchId: `batch-live-${seq}`,
    })
  }
  if (descriptors.length > 0) {
    base.version = 2
    base.messageArchives = descriptors
  }
  await repo.read(password)
  await repo.write(base, password)
  await repo.flush()
  return {
    worldId,
    conversationId,
    activeMessages,
    archivePages: descriptors.length,
    totalMessages: activeOffset + activeMessages,
  }
}

if (typeof globalThis !== 'undefined') {
  globalThis.__kanataM6Qa = Object.freeze({
    restoreState,
    writerAdmission,
    ROTATION_TX_STATE,
    probeMasterPasswordRotation,
    getSharedMasterPasswordRotationCoordinator,
    createMessageArchiveRepository,
    createKanataRepository,
    seedKanataWorldWithArchives,
    mapInBatches,
  })
}

export {
  restoreState,
  restoreJournal,
  writerAdmission,
  ROTATION_TX_STATE,
  probeMasterPasswordRotation,
  getSharedMasterPasswordRotationCoordinator,
  createMessageArchiveRepository,
  createKanataRepository,
  seedKanataWorldWithArchives,
  mapInBatches,
}
