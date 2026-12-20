<script setup lang="ts">
import { ref, nextTick, watch, onBeforeUnmount } from 'vue'
import { fetchWorkspaceFiles } from '../api/client'

defineProps<{
  isStreaming: boolean
  speechAvailable?: boolean
  recording?: boolean
  transcribing?: boolean
  speechError?: string
}>()
const emit = defineEmits<{
  send: [message: string]
  interrupt: []
  voice: []
}>()

const text = ref('')
const textareaRef = ref<HTMLTextAreaElement | null>(null)

// ---- @-mention file completion ----
const mentionOpen = ref(false)
const mentionItems = ref<string[]>([])
const mentionActive = ref(0)
const mentionLoading = ref(false)
let mentionStart = -1 // index of the triggering '@' in text
let mentionTimer: number | undefined
let mentionSeq = 0 // guards against out-of-order responses

function closeMention() {
  mentionOpen.value = false
  mentionItems.value = []
  mentionActive.value = 0
  mentionStart = -1
}

/** Detect an '@token' immediately before the caret and open the popup. */
function detectMention() {
  const el = textareaRef.value
  if (!el) return closeMention()
  const caret = el.selectionStart ?? 0
  const match = /@([^\s@]*)$/.exec(text.value.slice(0, caret))
  if (!match) return closeMention()
  mentionStart = caret - match[0].length
  mentionActive.value = 0
  mentionOpen.value = true
  const query = match[1]
  clearTimeout(mentionTimer)
  mentionTimer = window.setTimeout(() => loadMentionItems(query), 150)
}

async function loadMentionItems(query: string) {
  const seq = ++mentionSeq
  mentionLoading.value = true
  try {
    const items = await fetchWorkspaceFiles(query)
    if (seq === mentionSeq && mentionOpen.value) mentionItems.value = items
  } catch {
    if (seq === mentionSeq) mentionItems.value = []
  } finally {
    if (seq === mentionSeq) mentionLoading.value = false
  }
}

/** Replace '@token' with the selected workspace-relative path. */
function applyMention(path: string) {
  const el = textareaRef.value
  if (!el || mentionStart < 0) return
  const start = mentionStart
  const caret = el.selectionStart ?? 0
  const insert = '@' + path + ' '
  text.value = text.value.slice(0, start) + insert + text.value.slice(caret)
  closeMention()
  nextTick(() => {
    el.focus()
    const pos = start + insert.length
    el.setSelectionRange(pos, pos)
    el.style.height = 'auto'
    el.style.height = Math.min(el.scrollHeight, 120) + 'px'
  })
}

watch(mentionActive, () => {
  nextTick(() => {
    document.querySelector('.mention-item.active')?.scrollIntoView({ block: 'nearest' })
  })
})

onBeforeUnmount(() => clearTimeout(mentionTimer))

function baseName(path: string): string {
  return path.substring(path.lastIndexOf('/') + 1)
}

function dirName(path: string): string {
  const idx = path.lastIndexOf('/')
  return idx > 0 ? path.slice(0, idx) : ''
}

function handleSend() {
  if (!text.value.trim()) return
  closeMention()
  if (emit) {
    emit('send', text.value)
    text.value = ''
    // Reset textarea height
    nextTick(() => {
      if (textareaRef.value) textareaRef.value.style.height = 'auto'
    })
  }
}

function handleKeydown(e: KeyboardEvent) {
  if (mentionOpen.value) {
    if (e.key === 'Escape') {
      e.preventDefault()
      closeMention()
      return
    }
    if (mentionItems.value.length > 0) {
      if (e.key === 'ArrowDown') {
        e.preventDefault()
        mentionActive.value = (mentionActive.value + 1) % mentionItems.value.length
        return
      }
      if (e.key === 'ArrowUp') {
        e.preventDefault()
        mentionActive.value =
          (mentionActive.value - 1 + mentionItems.value.length) % mentionItems.value.length
        return
      }
      if (e.key === 'Enter' || e.key === 'Tab') {
        e.preventDefault()
        applyMention(mentionItems.value[mentionActive.value])
        return
      }
    }
  }
  if (e.key === 'Enter' && !e.shiftKey) {
    e.preventDefault()
    handleSend()
  }
}

function onInput(e: Event) {
  autoResize(e)
  detectMention()
}

function autoResize(e: Event) {
  const el = e.target as HTMLTextAreaElement
  el.style.height = 'auto'
  el.style.height = Math.min(el.scrollHeight, 120) + 'px'
}
</script>

<template>
  <div class="input-area">
    <div v-if="speechAvailable && (recording || transcribing || speechError)" class="speech-hint">
      <span v-if="recording">正在录音，再次点击停止图标结束并发送</span>
      <span v-else-if="transcribing">识别中...</span>
      <span v-else class="speech-error">{{ speechError }}</span>
    </div>
    <div class="input-inner">
      <div v-if="mentionOpen" class="mention-menu">
        <div v-if="mentionLoading && mentionItems.length === 0" class="mention-empty">搜索中...</div>
        <div v-else-if="mentionItems.length === 0" class="mention-empty">无匹配文件</div>
        <div
          v-for="(path, i) in mentionItems"
          :key="path"
          class="mention-item"
          :class="{ active: i === mentionActive }"
          @mousedown.prevent="applyMention(path)"
          @mouseenter="mentionActive = i"
        >
          <span class="mention-name">{{ baseName(path) }}</span>
          <span class="mention-dir">{{ dirName(path) }}</span>
        </div>
      </div>
      <textarea
        ref="textareaRef"
        v-model="text"
        :placeholder="isStreaming ? '等待回复中...' : '输入消息，Enter 发送，Shift+Enter 换行，@ 引用工作区文件...'"
        rows="1"
        @keydown="handleKeydown"
        @input="onInput"
        @click="detectMention"
        @blur="closeMention"
      />
      <button
        v-if="speechAvailable"
        class="icon-btn mic-btn"
        :class="{ recording }"
        :title="recording ? '结束录音' : '语音输入'"
        @click="emit('voice')"
      >
        <!-- 录音中：停止方块；空闲：话筒线条图标 -->
        <svg v-if="recording" viewBox="0 0 24 24" width="16" height="16" fill="currentColor">
          <rect x="7" y="7" width="10" height="10" rx="2"/>
        </svg>
        <svg v-else viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
          <path d="M12 1a3 3 0 0 0-3 3v8a3 3 0 0 0 6 0V4a3 3 0 0 0-3-3z"/>
          <path d="M19 10v2a7 7 0 0 1-14 0v-2"/>
          <line x1="12" y1="19" x2="12" y2="23"/>
        </svg>
      </button>
      <button
        v-if="!isStreaming"
        class="icon-btn send-btn"
        :disabled="!text.trim()"
        title="发送"
        @click="handleSend"
      >
        <svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
          <line x1="12" y1="19" x2="12" y2="5"/>
          <polyline points="5 12 12 5 19 12"/>
        </svg>
      </button>
      <button v-else class="icon-btn send-btn stop-btn" title="停止" @click="emit('interrupt')">
        <svg viewBox="0 0 24 24" width="16" height="16" fill="currentColor">
          <rect x="7" y="7" width="10" height="10" rx="2"/>
        </svg>
      </button>
    </div>
  </div>
</template>

<style scoped>
.input-area { padding: 16px 24px; display: flex; flex-direction: column; align-items: center; }
.input-inner { max-width: 1100px; width: 100%; position: relative; display: flex; align-items: flex-end; }
.speech-hint { max-width: 1100px; width: 100%; font-size: 12px; color: var(--text-muted); padding: 0 2px 6px; }
.speech-error { color: #ea4335; }
textarea {
  flex: 1; border: 1px solid var(--border); border-radius: 8px;
  padding: 12px 100px 12px 14px; font-size: 16px; font-family: inherit;
  resize: none; outline: none; min-height: 48px; max-height: 120px;
  line-height: 1.5; background: var(--bg); color: var(--text);
}
textarea:focus { border-color: var(--accent); }
button {
  position: absolute; bottom: 6px; cursor: pointer;
}
.icon-btn {
  width: 36px; height: 36px; padding: 0; border-radius: 50%; border: none;
  display: flex; align-items: center; justify-content: center;
}
.mic-btn {
  right: 54px; background: none; color: var(--text-muted);
}
.mic-btn:hover { background: var(--code-bg); color: var(--text); }
.mic-btn.recording { background: #ea4335; color: #fff; animation: pulse 1.2s infinite; }
.send-btn {
  right: 8px; background: var(--accent); color: #fff;
}
.send-btn:hover { opacity: 0.9; }
.send-btn:disabled { background: var(--code-bg); color: var(--text-muted); cursor: not-allowed; }
@keyframes pulse { 0%, 100% { opacity: 1; } 50% { opacity: 0.55; } }
.stop-btn { background: #ea4335; }
.stop-btn:hover { background: #c5221f; opacity: 1; }
.mention-menu {
  position: absolute; bottom: calc(100% + 6px); left: 0; right: 0;
  max-height: 280px; overflow-y: auto; background: var(--bg);
  border: 1px solid var(--border); border-radius: 8px;
  box-shadow: 0 8px 32px rgba(0,0,0,0.18); z-index: 1000; padding: 4px;
}
.mention-item {
  display: flex; align-items: baseline; gap: 8px; padding: 8px 12px;
  border-radius: 6px; cursor: pointer; font-size: 14px;
}
.mention-item.active { background: var(--code-bg); }
.mention-name { color: var(--text); font-weight: 600; white-space: nowrap; }
.mention-dir {
  color: var(--text-muted); font-size: 12px; overflow: hidden;
  text-overflow: ellipsis; white-space: nowrap; direction: rtl; text-align: left;
}
.mention-empty { padding: 10px 12px; color: var(--text-muted); font-size: 13px; }
</style>
