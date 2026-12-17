import type { UIConfig, WorkspaceItem, FileContent } from '../types/chat'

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

export async function deleteMemory(sessionId: string): Promise<string> {
  const res = await fetch(`/api/chat/memory?sessionId=${encodeURIComponent(sessionId)}`, {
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
