export interface CompletionUsage { promptTokens: number; completionTokens: number; cacheHitTokens: number | null }
export interface CompletionAttempt {
  id: string; model: string; officialProvider: boolean; startedAt: number; finishedAt: number | null
  transport: 'stream' | 'json'; status: 'pending' | 'succeeded' | 'failed'
  errorCode: string; finishReason: string; usage: CompletionUsage | null
  estimatedInputTokens: number; estimatedOutputTokens: number
}
export interface CompletionOptions {
  messages: { role: 'user' | 'assistant' | 'system'; content: string }[]
  signal?: AbortSignal; stream?: boolean; maxTokens?: number; timeoutMs?: number
  onDelta?: (content: string) => void
  /** Recheck live authorization after pending durability, before each actual HTTP attempt. */
  beforeTransport?: () => Promise<unknown>
  onAttempt: (attempt: CompletionAttempt) => Promise<unknown>
}
export interface CompletionRuntime { endpoint: string; apiKey: string; model: string }

/** Internal opaque native runtime binding; no key or endpoint in the lease. */
export interface NativeCompletionBinding {
  readonly sessionId: string; readonly scopeId: string
  readonly authEpoch: number; readonly configurationRevision: number
  readonly credentialRef: string
}
export interface NativeCompletionRuntime extends NativeCompletionBinding { endpoint: string; model: string; credentialStatus: 'saved' }
/** The authority, rather than the renderer, must advance/revoke the binding. */
export interface NativeConfiguredCompletionOptions {
  readRuntime: () => NativeCompletionRuntime | Promise<NativeCompletionRuntime>
  isCurrent: (binding: NativeCompletionBinding) => boolean
  /** Native transport resolves the opaque reference and must never return the key. */
  transport: (binding: NativeCompletionBinding, attemptId: string, input: RequestInfo | URL, init?: RequestInit) => Promise<Response>
}

/** Installation-local provider record. Null means intentionally unbound (no native transport). */
export interface NativeProviderSettingsRecord {
  url: string; model: string; revision: number; credentialRef: string | null
}
