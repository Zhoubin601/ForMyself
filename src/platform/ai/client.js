import { createDetailedCompletion, parseCompletionUsage } from './completion.js'

export function createAIClient(configuration, { legacyAccounting = null } = {}) {

const DEFAULT_SYSTEM_PROMPT = '你是一个真诚、温暖的个人生活伴侣。请用简短、自然、像真人发微信的语气说话。'

const resolveRuntime = () => {
  const { aiProviderUrl, aiApiKey, aiModel } = configuration()
  if (!aiApiKey || !aiApiKey.trim()) throw new Error('MISSING_KEY')

  let endpoint = aiProviderUrl.trim().replace(/\/+$/, '')
  if (!endpoint.endsWith('/v1/chat/completions') && !endpoint.endsWith('/chat/completions')) {
    endpoint += endpoint.endsWith('/v1') ? '/chat/completions' : '/v1/chat/completions'
  }
  return {
    endpoint,
    apiKey: aiApiKey.trim(),
    model: aiModel.trim() || 'deepseek-chat'
  }
}

// This transport historically returned only text. Keep its compatible
// response/fallback behavior, but account for EVERY admitted HTTP attempt.
// Scoped completeChat has its own repository callback: never double-count it.
const usageFailure=()=>Object.assign(Error('AI_USAGE_LEDGER_UNAVAILABLE'),{code:'AI_USAGE_LEDGER_UNAVAILABLE'})
const recordedAttempt=async({runtime,payload,signal,source,transport},operation)=>{
  if(signal?.aborted)throw Object.assign(Error('ABORTED'),{code:'ABORTED'})
  const encoder=new TextEncoder(),startedAt=Date.now()
  let receipt=null,observedUsage=null,output='',answer,error,didFail=false
  if(legacyAccounting){
    try{
      receipt=await legacyAccounting.begin({source,model:runtime.model,
        officialProvider:new URL(runtime.endpoint).origin==='https://api.deepseek.com',
        startedAt,transport,estimatedInputTokens:encoder.encode(payload.messages.map(m=>m.content).join('\n')).length})
    }catch{throw usageFailure()}
  }
  const observeUsage=data=>{if(data?.usage!==undefined)observedUsage=parseCompletionUsage(data.usage)}
  const observeOutput=value=>{output=String(value||'')}
  try{
    if(signal?.aborted)throw Object.assign(Error('ABORTED'),{code:'ABORTED'})
    answer=await operation(observeUsage,observeOutput)
    if(typeof answer==='string')observeOutput(answer)
  }catch(failed){didFail=true;error=failed}
  if(legacyAccounting){
    try{await legacyAccounting.settle(receipt,{status:didFail?'failed':'succeeded',
      finishedAt:Math.max(startedAt,Date.now()),estimatedOutputTokens:encoder.encode(output).length,usage:observedUsage})}
    catch{throw usageFailure()} // An uncertain accounting commit must never trigger a second HTTP call.
  }
  if(didFail)throw error
  return answer
}

const supportsSystemRole = model => {
  const normalized = model.toLowerCase()
  return !normalized.includes('r1') && !normalized.includes('glm')
}

const normalizeMessages = (messages, systemPrompt, model, injectSystemFallback = true) => {
  const normalized = (Array.isArray(messages) ? messages : [])
    .filter(item => ['user', 'assistant'].includes(item?.role) && String(item?.content || '').trim())
    .map(item => ({ role: item.role, content: String(item.content).trim() }))
  if (!systemPrompt) return normalized
  if (supportsSystemRole(model)) return [{ role: 'system', content: systemPrompt }, ...normalized]
  if (!injectSystemFallback) return normalized
  return [{ role: 'user', content: `【必须始终遵守的角色与行为设定】\n${systemPrompt}` }, ...normalized]
}

const classifyHttpError = (status, message = '') => {
  const text = String(message)
  if (
    status === 413 ||
    /(?:context length|maximum context|too many tokens|token limit|上下文.{0,8}(?:超|长)|超过.{0,8}token)/i.test(text)
  ) {
    const error = new Error(text || 'CONTEXT_LENGTH_EXCEEDED')
    error.code = 'CONTEXT_LENGTH_EXCEEDED'
    return error
  }
  const error = new Error(text || `HTTP ${status}`)
  error.code = `HTTP_${status}`
  return error
}

const fetchCompletion = async ({ endpoint, apiKey, payload, signal }) => {
  try {
    return await fetch(endpoint, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'Authorization': `Bearer ${apiKey}` },
      body: JSON.stringify(payload),
      signal
    })
  } catch (error) {
    if (error?.name === 'AbortError') {
      const aborted = new Error('ABORTED')
      aborted.code = 'ABORTED'
      throw aborted
    }
    const network = new Error('NETWORK_ERROR')
    network.code = 'NETWORK_ERROR'
    throw network
  }
}

const parseErrorResponse = async response => {
  const data = await response.json().catch(() => ({}))
  throw classifyHttpError(response.status, data.error?.message)
}

const extractMessageContent = data => {
  let content = String(data?.choices?.[0]?.message?.content || '').trim()
  if (!content) {
    const reasoning = String(data?.choices?.[0]?.message?.reasoning_content || '')
    if (reasoning) {
      const lines = reasoning
        .split('\n')
        .map(line => line.trim())
        .filter(line => line.length > 2 && !line.match(/^[\d*#\-\s]+$/) && !line.includes('**'))
      content = lines
        .filter(line => !line.includes('分析') && !line.includes('指令') && !line.includes('限制') && !line.includes('识别') && !line.includes('冲突'))
        .pop() || ''
    }
  }
  if (!content) throw new Error('EMPTY_RESPONSE')
  return content
}

const finishReasonOf = choice => String(
  choice?.finish_reason ||
  choice?.stop_reason ||
  choice?.finish_details?.type ||
  ''
).trim().toLowerCase()

const isOutputLimitReason = reason => [
  'length',
  'max_tokens',
  'max_output_tokens',
  'token_limit'
].includes(String(reason || '').toLowerCase())

const outputTruncatedError = (content = '', finishReason = 'length') => {
  const error = new Error('OUTPUT_TRUNCATED')
  error.code = 'OUTPUT_TRUNCATED'
  error.finishReason = finishReason
  error.partialContent = String(content || '').trim()
  return error
}

const requestNonStreaming = async ({ runtime, messages, systemPrompt, temperature, maxTokens, signal, injectSystemFallback = true, source='legacy' }) => {
  const payload = {
    model: runtime.model,
    messages: normalizeMessages(messages, systemPrompt, runtime.model, injectSystemFallback),
    temperature
  }
  if (Number.isFinite(maxTokens)) payload.max_tokens = maxTokens
  return recordedAttempt({runtime,payload,signal,source,transport:'json'},async(observeUsage,observeOutput)=>{
    const response = await fetchCompletion({endpoint:runtime.endpoint,apiKey:runtime.apiKey,payload,signal})
    if (!response.ok) return parseErrorResponse(response)
    const data = await response.json().catch(() => {throw new Error('INVALID_RESPONSE')})
    observeUsage(data)
    const finishReason = finishReasonOf(data?.choices?.[0])
    const directContent = String(data?.choices?.[0]?.message?.content || '').trim()
    observeOutput(directContent)
    if (isOutputLimitReason(finishReason)) throw outputTruncatedError(directContent, finishReason)
    return extractMessageContent(data)
  })
}

const consumeSse = async (response, onDelta, signal, onUsage) => {
  if (!response.body?.getReader) throw new Error('STREAM_UNSUPPORTED')
  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ''
  let content = ''
  let finishReason = ''

  const consumeEvent = eventText => {
    const dataLines = eventText
      .split(/\r?\n/)
      .filter(line => line.startsWith('data:'))
      .map(line => line.slice(5).trim())
    for (const line of dataLines) {
      if (!line || line === '[DONE]') continue
      let event
      try {
        event = JSON.parse(line)
      } catch {
        continue
      }
      onUsage?.(event)
      const choice = event?.choices?.[0]
      const eventFinishReason = finishReasonOf(choice)
      if (eventFinishReason) finishReason = eventFinishReason
      const delta = String(choice?.delta?.content || '')
      if (!delta) continue
      content += delta
      onDelta?.(delta, content)
    }
  }

  while (true) {
    if (signal?.aborted) {
      await reader.cancel().catch(() => {})
      const error = new Error('ABORTED')
      error.code = 'ABORTED'
      throw error
    }
    const { value, done } = await reader.read()
    buffer += decoder.decode(value || new Uint8Array(), { stream: !done })
    const events = buffer.split(/\r?\n\r?\n/)
    buffer = events.pop() || ''
    events.forEach(consumeEvent)
    if (done) break
  }
  if (buffer.trim()) consumeEvent(buffer)
  if (isOutputLimitReason(finishReason)) throw outputTruncatedError(content, finishReason)
  if (!content.trim()) throw new Error('EMPTY_RESPONSE')
  return content.trim()
}

async function streamAIChat({
  messages,
  systemPrompt = '',
  signal,
  onDelta,
  temperature = 0.82,
  maxTokens,
  source = 'legacy'
} = {}) {
  const runtime = resolveRuntime()
  const payload = {
    model: runtime.model,
    messages: normalizeMessages(messages, systemPrompt, runtime.model, true),
    temperature,
    stream: true,
    stream_options: { include_usage: true }
  }
  if (Number.isFinite(maxTokens)) payload.max_tokens = maxTokens
  try {
    return await recordedAttempt({runtime,payload,signal,source,transport:'stream'},async(observeUsage,observeOutput)=>{
      const response = await fetchCompletion({endpoint:runtime.endpoint,apiKey:runtime.apiKey,payload,signal})
      if (!response.ok) return parseErrorResponse(response)
      const contentType = String(response.headers?.get?.('content-type') || '')
      if (!contentType.includes('text/event-stream')) {
        const data = await response.json().catch(() => {throw new Error('STREAM_UNSUPPORTED')})
        observeUsage(data)
        const direct=String(data?.choices?.[0]?.message?.content||'').trim()
        observeOutput(direct)
        const finishReason=finishReasonOf(data?.choices?.[0])
        if(isOutputLimitReason(finishReason))throw outputTruncatedError(direct,finishReason)
        const content = extractMessageContent(data)
        observeOutput(content)
        onDelta?.(content, content)
        return content
      }
      return consumeSse(response,(delta,full)=>{observeOutput(full);onDelta?.(delta,full)},signal,observeUsage)
    })
  } catch (error) {
    if (
      error?.code === 'AI_USAGE_LEDGER_UNAVAILABLE' ||
      error?.code === 'ABORTED' ||
      error?.code === 'CONTEXT_LENGTH_EXCEEDED' ||
      error?.code === 'OUTPUT_TRUNCATED'
    ) throw error
    const content = await requestNonStreaming({
      runtime,
      messages,
      systemPrompt,
      temperature,
      maxTokens,
      signal,
      injectSystemFallback: true,
      source
    })
    onDelta?.(content, content)
    return content
  }
}

async function askAI(prompt, {source='legacy'} = {}) {
  const runtime = resolveRuntime()
  return requestNonStreaming({
    runtime,
    messages: [{ role: 'user', content: prompt }],
    systemPrompt: supportsSystemRole(runtime.model) ? DEFAULT_SYSTEM_PROMPT : '',
    temperature: 0.7,
    maxTokens: 1024,
    injectSystemFallback: false,
    source
  })
}

  return { askAI, streamAIChat, completeChat: createDetailedCompletion(resolveRuntime) }
}
