<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useIm } from '../composables/useIm'
import MessageBubble from './MessageBubble.vue'
import ConfirmDialog from './ConfirmDialog.vue'

const emit = defineEmits<{ close: [] }>()

const im = useIm()
const draft = ref('')
const newConversation = ref('')
const listRef = ref<HTMLElement | null>(null)

const isReady = computed(() => im.status.value === 'ready')
const activeState = computed(() => im.states.value[im.activeId.value])
const activeAckSeq = computed(() => im.ackSeq.value[im.activeId.value] ?? 0)

const statusLabel = computed(() => {
  switch (im.status.value) {
    case 'ready':
      return '已连接'
    case 'connecting':
      return '连接中'
    case 'closed':
      return '已断开'
    case 'error':
      return '出错'
    default:
      return '未连接'
  }
})

function send(): void {
  const content = draft.value.trim()
  if (!content || !isReady.value) return
  im.sendMessage(content)
  draft.value = ''
}

function onKeydown(event: KeyboardEvent): void {
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing) return
  event.preventDefault()
  send()
}

function createConversation(): void {
  if (im.addConversation(newConversation.value)) {
    newConversation.value = ''
  }
}

function formatTime(time: number): string {
  return time > 0 ? new Date(time).toLocaleTimeString() : ''
}

function scrollToBottom(): void {
  nextTick(() => {
    if (listRef.value) listRef.value.scrollTop = listRef.value.scrollHeight
  })
}

// 首次进入自动连接；主动断开过（closed）则不擅自重连
onMounted(() => {
  if (im.status.value === 'idle') im.connect()
})

watch(() => im.activeId.value, scrollToBottom)
watch(() => im.activeItems.value.length, scrollToBottom)
watch(
  () => {
    const items = im.activeItems.value
    const last = items[items.length - 1]
    if (!last) return 0
    const message = last.message
    return message.content.length + (message.reasoning?.length ?? 0) + (message.toolEvents?.length ?? 0)
  },
  scrollToBottom,
)
</script>

<template>
  <div class="im-chat">
    <aside class="conv-list">
      <div class="conv-head">
        <span class="title">IM</span>
        <span class="status" :class="im.status.value">{{ statusLabel }}</span>
        <span class="spacer"></span>
        <button
          v-if="!isReady"
          :disabled="im.status.value === 'connecting'"
          @click="im.connect()"
        >连接</button>
        <button v-else @click="im.disconnect()">断开</button>
      </div>

      <div class="conv-items">
        <div
          v-for="c in im.conversationItems.value"
          :key="c.id"
          class="conv-item"
          :class="{ active: c.id === im.activeId.value }"
          @click="im.selectConversation(c.id)"
        >
          <div class="conv-id">
            {{ c.id }}
            <span v-if="c.unread" class="unread">{{ c.unread }}</span>
          </div>
          <div class="conv-preview">{{ c.preview || '暂无消息' }}</div>
        </div>
      </div>

      <div class="conv-new">
        <input
          v-model="newConversation"
          placeholder="新建会话 id"
          @keydown.enter="createConversation"
        />
        <button @click="createConversation">添加</button>
      </div>

      <details class="conn-settings">
        <summary>连接设置</summary>
        <label>URL <input v-model="im.url.value" /></label>
        <label>userId <input v-model="im.userId.value" /></label>
        <label>deviceId <input v-model="im.deviceId.value" /></label>
        <label>token <input v-model="im.token.value" placeholder="留空免鉴权" /></label>
        <p class="hint">订阅只在握手时声明，添加会话会自动重连。</p>
      </details>

      <div v-if="im.lastError.value" class="error">{{ im.lastError.value }}</div>
    </aside>

    <main class="chat">
      <header class="chat-head">
        <span class="chat-title">{{ im.activeId.value }}</span>
        <span v-if="activeState" class="meta">
          maxSeq={{ activeState.maxSeq }} · gapFrom={{ activeState.gapFrom }} · ackSeq={{
            activeAckSeq
          }}
        </span>
        <span class="spacer"></span>
        <button :disabled="!isReady" @click="im.syncActive()">同步</button>
        <button @click="emit('close')">返回对话</button>
      </header>

      <div ref="listRef" class="messages">
        <div class="messages-inner">
          <div
            v-for="item in im.activeItems.value"
            :key="item.key"
            class="item"
            :class="item.message.role"
          >
            <MessageBubble :message="item.message" :streaming="item.streaming" />
            <div class="item-meta">
              <span v-if="item.serverSeq !== null">#{{ item.serverSeq }}</span>
              <span v-if="item.senderId">{{ item.senderId }}</span>
              <span v-if="item.time">{{ formatTime(item.time) }}</span>
              <span v-if="item.status">{{ item.status }}</span>
              <span v-if="item.error" class="err">{{ item.error }}</span>
              <span v-if="item.gaps" class="warn">过程帧丢 {{ item.gaps }} 段</span>
            </div>
          </div>
          <div v-if="!im.activeItems.value.length" class="empty">
            发一条消息，Agent 会以同一会话参与方的身份回复
          </div>
        </div>
      </div>

      <div class="composer">
        <textarea
          v-model="draft"
          rows="2"
          placeholder="输入消息，Enter 发送，Shift+Enter 换行"
          @keydown="onKeydown"
        ></textarea>
        <div class="composer-actions">
          <span v-if="im.lastSendAck.value" class="ack">
            回执 {{ im.lastSendAck.value.status }} · serverSeq={{ im.lastSendAck.value.serverSeq }}
          </span>
          <button v-if="im.isStreaming.value" class="danger" @click="im.interrupt()">中断</button>
          <button :disabled="!isReady || !draft.trim()" @click="send">发送</button>
        </div>
      </div>

      <ConfirmDialog
        v-if="im.activeConfirms.value.length"
        :confirms="im.activeConfirms.value"
        @submit="im.submitConfirms()"
      />
    </main>
  </div>
</template>

<style scoped>
.im-chat {
  height: 100vh;
  display: grid;
  grid-template-columns: 260px 1fr;
  background: var(--bg);
  color: var(--text);
}

/* 左侧：会话列表 */
.conv-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px;
  border-right: 1px solid var(--border);
  overflow-y: auto;
}
.conv-head { display: flex; align-items: center; gap: 8px; }
.conv-head .title { font-weight: 600; font-size: 15px; }
.spacer { flex: 1; }
.status { font-size: 12px; padding: 1px 8px; border-radius: 10px; background: #777; color: #fff; }
.status.ready { background: #2e7d32; }
.status.connecting { background: #ef6c00; }
.status.error { background: #c62828; }
.status.closed { background: #555; }
.conv-items { display: flex; flex-direction: column; gap: 4px; }
.conv-item {
  padding: 8px 10px;
  border: 1px solid var(--border);
  border-radius: 8px;
  cursor: pointer;
}
.conv-item:hover { border-color: var(--accent); }
.conv-item.active { background: var(--msg-agent-bg); border-color: var(--accent); }
.conv-id { display: flex; align-items: center; justify-content: space-between; font-weight: 600; font-size: 13px; }
.unread {
  background: #ea4335; color: #fff; border-radius: 10px;
  padding: 0 6px; font-size: 11px; font-weight: 400;
}
.conv-preview {
  color: var(--text-muted); font-size: 12px; margin-top: 2px;
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
}
.conv-new { display: flex; gap: 6px; }
.conv-new input { flex: 1; min-width: 0; }
.conn-settings { font-size: 12px; color: var(--text-muted); }
.conn-settings summary { cursor: pointer; }
.conn-settings label { display: flex; align-items: center; gap: 6px; margin-top: 6px; }
.conn-settings input { flex: 1; min-width: 0; }
.hint { margin-top: 6px; }
.error { color: #c62828; font-size: 12px; font-family: var(--mono); word-break: break-all; }

/* 右侧：聊天区 */
.chat { display: flex; flex-direction: column; min-width: 0; overflow: hidden; }
.chat-head {
  display: flex; align-items: center; gap: 10px;
  padding: 8px 14px; border-bottom: 1px solid var(--border);
}
.chat-title { font-weight: 600; }
.meta { color: var(--text-muted); font-size: 12px; font-family: var(--mono); }
.messages { flex: 1; overflow-y: auto; padding: 20px; }
.messages-inner {
  max-width: 900px; width: 100%; margin: 0 auto;
  display: flex; flex-direction: column; gap: 14px;
}
.item { display: flex; flex-direction: column; align-items: flex-start; gap: 2px; }
.item.user { align-items: flex-end; }
.item-meta {
  display: flex; gap: 8px; flex-wrap: wrap;
  color: var(--text-muted); font-size: 11px; font-family: var(--mono);
}
.item-meta .err { color: #c62828; }
.item-meta .warn { color: #ef6c00; }
.empty { color: var(--text-muted); text-align: center; padding: 40px 0; }

.composer {
  display: flex; flex-direction: column; gap: 6px;
  padding: 10px 14px; border-top: 1px solid var(--border);
}
.composer textarea { resize: vertical; min-height: 44px; }
.composer-actions { display: flex; align-items: center; justify-content: flex-end; gap: 8px; }
.ack { color: var(--text-muted); font-size: 12px; font-family: var(--mono); margin-right: auto; }

input, textarea, button { font: inherit; color: inherit; }
input, textarea {
  background: var(--bg); border: 1px solid var(--border);
  border-radius: 6px; padding: 5px 8px;
}
button {
  background: var(--accent); color: #fff; border: none;
  border-radius: 6px; padding: 5px 12px; cursor: pointer;
}
button:disabled { opacity: 0.45; cursor: not-allowed; }
button.danger { background: #c62828; }
</style>
