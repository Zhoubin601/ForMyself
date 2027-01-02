import type { Component } from 'vue'

export interface ModuleDescriptor {
  id: string
  title: string
  loadView(): Promise<Component | { default: Component }>
  label?: string
  menuGroup?: string
  meta?: string
  icon?: string
  name?: string
  cache?: boolean
  access?: 'protected'
  settings?: string
  backup?: { id: string; label: string; prefix: string }
  enabled?(context: { warmHomeEnabled?: boolean }): boolean
  bindings?(context: Record<string, any>): Record<string, unknown>
}
export interface BackupPart { data: unknown; metadata?: any }
export type ApiKeyStorageStatus = 'loading' | 'empty' | 'ready' | 'saving' | 'saved' | 'save-error' | 'load-error' | 'resetting' | 'reset-error'
export interface AiSettingsRecovery {
  readonly apiKeyStorageStatus: ApiKeyStorageStatus
  retryApiKeyStorage(): Promise<boolean>
  resetAiSettings(): Promise<void>
}
export interface BackupParticipant {
  id: string
  optional?: boolean
  ready(): boolean
  initialize?(): unknown
  export(): BackupPart
  restore(part: BackupPart): unknown
  flush(): unknown
  validate?(part: BackupPart): void
  singleExport?(): unknown
  import?(value: unknown, options: { overwrite: boolean }): unknown
  synchronize?(): unknown
}
export interface PreferenceDriver {
  get(options: { key: string }): Promise<{ value: string | null }>
  set(options: { key: string; value: string }): Promise<unknown>
  remove?(options: { key: string }): Promise<unknown>
  flush?(): Promise<unknown>
}
export interface PreferenceRepository extends PreferenceDriver {
  remove(options: { key: string }): Promise<unknown>
  flush(): Promise<void>
}
export interface LifecycleParticipant {
  id: string
  initialize?(): unknown
  resume?(): unknown
  flush?(): unknown
  subscribe?(): (() => void) | void
  dispose?(): void
}
export interface NativeListenerHandle { remove(): void | Promise<void> }
export interface NativeListenerPlugin {
  addListener(event: string, listener: (...args: any[]) => unknown): Promise<NativeListenerHandle>
}
export interface RestoreState { blocked: boolean; busy: boolean; message: string; syncError: string }
export interface RestoreRecord<Snapshot> { version: 1; previous: Snapshot; target: Snapshot }
export interface RestoreJournal<Snapshot> {
  inspect(): Promise<{ encrypted: string; committed: boolean; digest: string } | null>
  prepare(record: RestoreRecord<Snapshot>, password: string): Promise<void>
  commit(): Promise<void>
  clear(): Promise<void>
}
export interface RestoreCoordinatorOptions<Snapshot> {
  journal: RestoreJournal<Snapshot>
  state: RestoreState
  prepare(options?: { recovering?: boolean }): Promise<unknown>
  capture(): Snapshot
  apply(snapshot: Snapshot): Promise<unknown>
  validate(value: unknown): Snapshot
  synchronize?(): Promise<unknown>
}
export interface FullBackupDTO {
  type: 'formyself-full-backup'
  version: 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 | 10 | 11 | 12
  createdAt: string
  data: {
    savings: Record<string, unknown>[]
    weight: Record<string, unknown>[]
    mood: Record<string, unknown>[]
    passwords: Record<string, unknown>[]
    schedules: Record<string, any>
    chat: Record<string, any>
    todos?: Record<string, any>
  }
  metadata: { savings: Record<string, any>; mood: Record<string, any>; vault: Record<string, any> }
  settings: Record<string, any>
}
export interface FullBackupExport {
  exportFullBackupSnapshot(): Promise<FullBackupDTO>
}
export interface AndroidBackupFile {
  save(options: { filename: string; cachePath: string }): Promise<{ saved: boolean }>
}
