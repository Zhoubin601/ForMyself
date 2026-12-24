import { describe, expect, it } from 'vitest'
import { classifyP7LoadBridgeStage, classifyP7LoadError } from '../src/application/kanataP7LoadDiagnostics.js'

describe('P7 protected read failure diagnostic', () => {
  it.each([
    'KANATA_SQLITE_SESSION_CHANGED',
    'KANATA_SQLITE_LEASE_REVOKED',
    'KANATA_SQLITE_ADMISSION_CLOSED',
    'KANATA_SQLITE_BRIDGE_FAILED',
  'KANATA_SQLITE_PREFERENCES_BACKUP_PRESENT', 'KANATA_SQLITE_LEGACY_OR_ROTATION_PENDING',
    'KANATA_SCHEMA_STRUCTURE_MISMATCH',
  ])('retains the fixed %s category', code => {
    expect(classifyP7LoadError(Object.assign(new Error('omitted detail'), { code }))).toBe(code)
  })
  it('accepts only fixed bridge phases', () => {
    expect(classifyP7LoadBridgeStage({ bridgeStage: 'prepare' })).toBe('prepare')
    expect(classifyP7LoadBridgeStage({ bridgeStage: 'private arbitrary stage' })).toBeNull()
  })
  it('does not report unknown codes or inspect exception messages', () => {
    expect(classifyP7LoadError({ code: 'KANATA_SQLITE_UNRECOGNIZED', message: 'private detail' })).toBe('P7_CHAT_LOAD_FAILED')
    expect(classifyP7LoadError(new Error('KANATA_SQLITE_LEASE_REVOKED'))).toBe('P7_CHAT_LOAD_FAILED')
    expect(classifyP7LoadError(null)).toBe('P7_CHAT_LOAD_FAILED')
  })
})
