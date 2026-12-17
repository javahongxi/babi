import { ref, readonly } from 'vue'
import { transcribeAudio, synthesizeSpeech } from '../api/client'

/**
 * 语音交互：录音 → 后端 ASR 转文字；AI 回复按句切分 → 后端 TTS → 顺序播报。
 *
 * 状态为模块级单例，useChat（喂 token）与 InputArea（录音/开关）共用同一份。
 */

const AUTO_SPEAK_KEY = 'babi.autoSpeak'
/** DashScope ASR 单次音频上限为 5 分钟，到时自动停止录音 */
const MAX_RECORD_MS = 5 * 60 * 1000
const MIME_CANDIDATES = ['audio/webm;codecs=opus', 'audio/webm', 'audio/mp4', 'audio/ogg;codecs=opus']
const SENTENCE_END = /[。！？!?；;]/

const available = ref(false)
const autoSpeak = ref(localStorage.getItem(AUTO_SPEAK_KEY) === '1')
const recording = ref(false)
const transcribing = ref(false)
const speaking = ref(false)
const error = ref('')
/** 最近一次识别结果，seq 保证相同文本也能触发监听 */
const lastTranscript = ref<{ seq: number; text: string } | null>(null)
let transcriptSeq = 0

// ---- 录音 ----
let mediaRecorder: MediaRecorder | null = null
let chunks: BlobPart[] = []
let recordTimer: number | undefined

// ---- 朗读 ----
let sentence = ''
let ticks = 0
let inCodeFence = false
let queue: string[] = []
let pumping = false
/** 每次 stop() 自增，用于作废在途的合成请求与播放 */
let epoch = 0
let controller = new AbortController()
let currentAudio: HTMLAudioElement | null = null
let stopPlay: (() => void) | null = null

function setAvailable(value: boolean) {
  available.value = value
  if (!value) {
    autoSpeak.value = false
    stop()
  }
}

function toggleAutoSpeak() {
  if (!available.value) return
  autoSpeak.value = !autoSpeak.value
  localStorage.setItem(AUTO_SPEAK_KEY, autoSpeak.value ? '1' : '0')
  if (!autoSpeak.value) stop()
}

/** 开始录音（再次调用前请先 stopRecording） */
async function startRecording(): Promise<void> {
  if (recording.value || transcribing.value) return
  error.value = ''
  if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
    error.value = '当前浏览器不支持录音'
    return
  }
  try {
    const stream = await navigator.mediaDevices.getUserMedia({ audio: true })
    const mimeType = MIME_CANDIDATES.find((t) => MediaRecorder.isTypeSupported(t))
    const recorder = mimeType ? new MediaRecorder(stream, { mimeType }) : new MediaRecorder(stream)
    chunks = []
    recorder.ondataavailable = (e) => {
      if (e.data.size > 0) chunks.push(e.data)
    }
    recorder.start()
    mediaRecorder = recorder
    recording.value = true
    recordTimer = window.setTimeout(() => {
      if (recording.value) void stopRecording()
    }, MAX_RECORD_MS)
  } catch (e: any) {
    error.value = `无法访问麦克风：${e?.message || e}`
  }
}

/** 停止录音并上传识别，结果写入 lastTranscript */
function stopRecording(): Promise<void> {
  const recorder = mediaRecorder
  if (!recorder || !recording.value) return Promise.resolve()
  clearTimeout(recordTimer)

  return new Promise<void>((resolve) => {
    recorder.onstop = async () => {
      recorder.stream.getTracks().forEach((t) => t.stop())
      recording.value = false
      mediaRecorder = null
      const blob = new Blob(chunks, { type: recorder.mimeType || 'audio/webm' })
      chunks = []
      if (blob.size === 0) {
        resolve()
        return
      }
      transcribing.value = true
      try {
        const text = await transcribeAudio(blob)
        if (text.trim()) {
          lastTranscript.value = { seq: ++transcriptSeq, text: text.trim() }
        }
      } catch (e: any) {
        error.value = `语音识别失败：${e?.message || e}`
      } finally {
        transcribing.value = false
        resolve()
      }
    }
    recorder.stop()
  })
}

/** 把流式回复的增量文本喂给切句器 */
function feedToken(delta: string) {
  if (!available.value || !autoSpeak.value || !delta) return
  for (const ch of delta) {
    if (ch === '`') {
      // 连续三个反引号视为代码块围栏，代码内容不朗读
      if (++ticks === 3) {
        inCodeFence = !inCodeFence
        ticks = 0
      }
      continue
    }
    ticks = 0
    if (inCodeFence) continue
    if (ch === '\n') {
      pushSentence()
      continue
    }
    sentence += ch
    if (SENTENCE_END.test(ch)) pushSentence()
  }
}

/** 回复结束时把缓冲区里剩余的半句也送去合成 */
function flush() {
  inCodeFence = false
  ticks = 0
  pushSentence()
}

/** 打断朗读：作废在途请求、停止当前播放、清空队列 */
function stop() {
  epoch++
  controller.abort()
  controller = new AbortController()
  queue = []
  sentence = ''
  ticks = 0
  inCodeFence = false
  stopPlay?.()
  stopPlay = null
  if (currentAudio) {
    currentAudio.pause()
    currentAudio = null
  }
  speaking.value = false
}

function pushSentence() {
  const text = cleanForSpeech(sentence)
  sentence = ''
  if (text.length < 2) return
  queue.push(text)
  speaking.value = true
  void pump()
}

/** 去掉不适合朗读的 markdown 标记、图片、裸链接 */
function cleanForSpeech(raw: string): string {
  return raw
    .replace(/!\[[^\]]*\]\([^)]*\)/g, ' ')
    .replace(/\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/https?:\/\/\S+/g, ' ')
    .replace(/[*_#>|~`]/g, '')
    .replace(/^\s*[-+•]\s+/, '')
    .replace(/\s+/g, ' ')
    .trim()
}

/** 串行播报队列，播放当前句的同时预取下一句以减少停顿 */
async function pump() {
  if (pumping) return
  pumping = true
  const myEpoch = epoch

  const take = (): Promise<Blob | null> | null => {
    const text = queue.shift()
    if (text === undefined) return null
    return synthesizeSpeech(text, controller.signal).catch((e: any) => {
      if (e?.name !== 'AbortError') error.value = `语音合成失败：${e?.message || e}`
      return null
    })
  }

  while (myEpoch === epoch) {
    let pending = take()
    if (!pending) break
    while (myEpoch === epoch) {
      const blob = await pending
      pending = take()
      if (myEpoch !== epoch) break
      if (blob) await play(blob)
      if (!pending) break
    }
  }

  pumping = false
  if (queue.length > 0) {
    void pump()
  } else if (myEpoch === epoch) {
    speaking.value = false
  }
}

function play(blob: Blob): Promise<void> {
  return new Promise((resolve) => {
    const url = URL.createObjectURL(blob)
    const audio = new Audio(url)
    currentAudio = audio
    let settled = false
    let finish: () => void

    const done = () => {
      if (settled) return
      settled = true
      URL.revokeObjectURL(url)
      if (currentAudio === audio) currentAudio = null
      if (stopPlay === finish) stopPlay = null
      resolve()
    }
    finish = () => {
      audio.pause()
      done()
    }

    stopPlay = finish
    audio.onended = done
    audio.onerror = done
    audio.play().catch(done)
  })
}

export function useSpeech() {
  return {
    available: readonly(available),
    autoSpeak: readonly(autoSpeak),
    recording: readonly(recording),
    transcribing: readonly(transcribing),
    speaking: readonly(speaking),
    error: readonly(error),
    lastTranscript: readonly(lastTranscript),
    setAvailable,
    toggleAutoSpeak,
    startRecording,
    stopRecording,
    feedToken,
    flush,
    stop,
  }
}
