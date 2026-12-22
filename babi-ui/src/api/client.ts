import type { UIConfig, WorkspaceItem, FileContent } from '../types/chat'

/** 一条解析后的 SSE 事件 */
export interface SseFrame {
  event: string
  data: string
}

/**
 * 通用 SSE 流式读取：POST + JSON body 发起，逐帧解析后回调 onFrame。
 * 发送对话与确认恢复两条链路共用此函数（均遵循项目 POST+JSON body 约定）。
 */
export async function streamSse(
  url: string,
  body: Record<string, unknown>,
  onFrame: (frame: SseFrame) => void,
  signal: AbortSignal,
): Promise<void> {
  const res = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
    signal,
  })
  if (!res.ok) throw new Error(`HTTP ${res.status}`)

  const reader = res.body!.getReader()
  const decoder = new TextDecoder()
  let buffer = ''

  while (true) {
    const { done, value } = await reader.read()
    if (done) break

    buffer += decoder.decode(value, { stream: true })
    const lines = buffer.split('\n')
    buffer = lines.pop()!

    let event = ''
    let data = ''
    for (const line of lines) {
      if (line.startsWith('event:')) {
        event = line.slice(6).trim()
      } else if (line.startsWith('data:')) {
        data = line.slice(5).trim()
      } else if (line === '' && event) {
        onFrame({ event, data })
        event = ''
        data = ''
      }
    }
  }
}

export async function fetchUIConfig(): Promise<UIConfig> {
  const res = await fetch('/api/ui/config')
  if (!res.ok) throw new Error(`HTTP ${res.status}`)
  return res.json()
}

export async function fetchFileTree(path: string): Promise<WorkspaceItem[]> {
  const res = await fetch(`/api/workspace/tree?path=${encodeURIComponent(path)}`)
  if (!res.ok) throw new Error(`HTTP ${res.status}`)
  return res.json()
}

export async function fetchWorkspaceFiles(q: string, limit = 20): Promise<string[]> {
  const res = await fetch(`/api/workspace/files?q=${encodeURIComponent(q)}&limit=${limit}`)
  if (!res.ok) throw new Error(`HTTP ${res.status}`)
  return res.json()
}

export async function fetchFileContent(path: string): Promise<FileContent> {
  const res = await fetch(`/api/workspace/file?path=${encodeURIComponent(path)}`)
  if (!res.ok) throw new Error(`HTTP ${res.status}`)
  return res.json()
}

export async function deleteSession(sessionId: string): Promise<void> {
  await fetch(`/api/chat/session?sessionId=${encodeURIComponent(sessionId)}`, {
    method: 'DELETE',
  })
}

/** Long-term memory is one workspace-wide store, so no sessionId is sent. */
export async function deleteMemory(): Promise<string> {
  const res = await fetch('/api/chat/memory', {
    method: 'DELETE',
  })
  try {
    const data = await res.json()
    return data.message || 'Memory cleared'
  } catch {
    return res.ok ? 'Memory cleared' : `清除记忆失败 (HTTP ${res.status})`
  }
}

export async function interruptChat(sessionId: string): Promise<void> {
  await fetch(`/api/chat/interrupt?sessionId=${encodeURIComponent(sessionId)}`, {
    method: 'POST',
  })
}

/** 语音识别：上传录音，返回识别文本 */
export async function transcribeAudio(blob: Blob): Promise<string> {
  const res = await fetch('/api/speech/asr', {
    method: 'POST',
    headers: { 'Content-Type': blob.type || 'application/octet-stream' },
    body: blob,
  })
  if (!res.ok) throw new Error(await readErrorMessage(res))
  const data = (await res.json()) as { text?: string }
  return data.text ?? ''
}

/** 语音合成：返回 MP3 音频 */
export async function synthesizeSpeech(text: string, signal?: AbortSignal): Promise<Blob> {
  const res = await fetch('/api/speech/tts', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ text }),
    signal,
  })
  if (!res.ok) throw new Error(await readErrorMessage(res))
  return await res.blob()
}

async function readErrorMessage(res: Response): Promise<string> {
  try {
    const data = (await res.json()) as { error?: string }
    return data.error || `HTTP ${res.status}`
  } catch {
    return `HTTP ${res.status}`
  }
}
