type KanataSqlValue = string | number | null
type KanataSqlRow = Readonly<Record<string, KanataSqlValue>>

export interface KanataSqliteWriteResult {
  readonly affectedRows: number
}

export interface KanataSqliteWrite {
  readonly sql: string
  readonly parameters: readonly KanataSqlValue[]
}

export interface KanataSqliteTransaction {
  /** Apply ordered one-row writes under this transaction; any failure aborts the batch. */
  executeBatch?(commands: readonly KanataSqliteWrite[]): Promise<{ readonly applied: number }>
  query(sql: string, parameters?: readonly KanataSqlValue[]): Promise<readonly KanataSqlRow[]>
  execute(sql: string, parameters?: readonly KanataSqlValue[]): Promise<KanataSqliteWriteResult>
}

export interface KanataSqliteHealth {
  readonly cipher: string
  readonly journalMode: 'wal'
  readonly synchronous: 2
  readonly foreignKeys: 1
  readonly cacheSize: -2048
  readonly checkpoint: 1000
  readonly busyTimeout: 5000
}

export interface KanataSqliteOperation {
  readonly p7CredentialProof?: P7OwnerCredentialProof
  transaction<T>(action: (tx: KanataSqliteTransaction) => Promise<T>): Promise<T>
  health(): Promise<KanataSqliteHealth>
}

export interface KanataSqliteContext {
  readonly sessionRevision: number
  readonly ownerGeneration: number
  assertCurrent(): void
  deriveKey(salt: string): Promise<Uint8Array>
}

export interface KanataSqliteDriver {
  open(context: KanataSqliteContext, options: { create: boolean }): Promise<KanataSqliteOperation>
  release(): Promise<void>
}

export interface KanataSqliteOwner {
  readonly sessionRevision: number
  readonly ownerGeneration: number
  readonly lease: string
}

export interface KanataSqliteCommand extends KanataSqliteOwner {
  readonly transaction: string
}

export interface KanataSqliteStatement extends KanataSqliteCommand {
  readonly statement: string
  readonly parameters: readonly KanataSqlValue[]
}

export interface KanataSqliteBridge {
  prepare(options: Omit<KanataSqliteOwner, 'lease'> & { create: boolean }): Promise<{ token: string; salt: string }>
  unlock(options: Omit<KanataSqliteOwner, 'lease'> & { token: string; kek: string }): Promise<{ lease: string }>
  begin(owner: KanataSqliteOwner): Promise<{ transaction: string }>
  query(command: KanataSqliteStatement): Promise<{ rows: readonly KanataSqlRow[] }>
  execute(command: KanataSqliteStatement): Promise<KanataSqliteWriteResult>
  executeBatch?(command: KanataSqliteCommand & {
    readonly statements: readonly Pick<KanataSqliteStatement, 'statement' | 'parameters'>[]
  }): Promise<{ readonly applied: number }>
  commit(command: KanataSqliteCommand): Promise<void>
  rollback(command: KanataSqliteCommand): Promise<void>
  health(owner: KanataSqliteOwner): Promise<KanataSqliteHealth>
  completeOpen(owner: KanataSqliteOwner): Promise<void>
  close(): Promise<void>
}

export type P7ProofPurpose = 'backup-export' | 'restore-prepare' | 'rotation-prepare'
export interface P7ProofBinding {
  readonly purpose: P7ProofPurpose
  readonly ownerId: string
  readonly sessionRevision: number
  readonly authoritativeEpoch: number
  readonly generationId: string
  readonly sequence: number
  readonly recordDigest: string
}
export interface P7ProofRequest {
  readonly protocol: 'kanata-p7-active-credential-v1'
  readonly nonce: string
  readonly binding: P7ProofBinding
}
export interface P7ProofTicket extends P7ProofRequest { readonly challengeId: string }
export interface P7OwnerCredentialProof {
  captureCurrentCredentialBinding(purpose: P7ProofPurpose): Promise<P7ProofBinding>
  beginCurrentCredentialProof(request: P7ProofRequest): Promise<P7ProofTicket & { readonly salt: string }>
  verifyCurrentCredentialProof(request: P7ProofTicket & { readonly kek: string }): Promise<P7ProofTicket & { readonly verified: true }>
  cancelCurrentCredentialProof(request: P7ProofTicket): Promise<void>
}

/** Future exact-P7 native adapter; never installed by the normal registered SQLite bridge. */
export interface P7OwnerCredentialTransport {
  captureCurrentCredentialBinding(input: KanataSqliteOwner & { readonly purpose: P7ProofPurpose }): Promise<unknown>
  beginCurrentCredentialProof(input: KanataSqliteOwner & P7ProofRequest): Promise<unknown>
  verifyCurrentCredentialProof(input: KanataSqliteOwner & P7ProofTicket & { readonly kek: string }): Promise<unknown>
  cancelCurrentCredentialProof(input: KanataSqliteOwner & P7ProofTicket): Promise<unknown>
}
