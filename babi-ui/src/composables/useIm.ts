import { computed, ref, watch } from 'vue'
import {
  decodeFrame,
  encodeFrame,
  FrameFlag,
  FrameType,
  hasFlag,
  parseBody,
  type ImFrame,
} from '../im/frame'
import type {
  AgentBeginBody,
  AgentDecisionBody,
  AgentDeltaBody,
  AgentEndBody,
  AgentInterruptBody,
  ConversationState,
  ErrorBody,
  GoAwayBody,
  HandshakeAck,
  MessageEvent as ImMessageEvent,
  SendAck,
  SyncResponse,
  ToolDecision,
  ToolEventBody,
} from '../im/protocol'
import type { ChatMessage, PendingConfirm, ToolEvent } from '../types/chat'
import { useConfirmPrefs } from './useConfirmPrefs'

// IM 聊天通道：握手、可靠收发（ACK / SYNC）、Agent 过程帧聚合。
// 状态放模块级，与 useConnection 一样单实例共享，组件重挂不丢状态。
//
// 关键语义（与 babi-im 一致）：
// - 过程帧（AGENT_* / TOOL_EVENT）是瞬时帧：不落库、不占 serverSeq、不 ACK、丢了不补；
// - 结果帧 MSG_PUSH 才是可靠投递：落库、占 serverSeq、必须 ACK、可被 SYNC 补齐。

export type ImStatus = 'idle' | 'connecting' | 'ready' | 'closed' | 'error'

/** 一轮 Agent 输出的过程视图；最终内容以 MSG_PUSH 落库为准。 */
export interface AgentTurnView {
  msgId: string
  conversationId: string
  agentId: string
  triggerMsgId: string
  resumed: boolean
  segments: number
  text: string
  reasoning: string
  status: string
  error: string
  toolEvents: ToolEventBody[]
  lastStreamSeq: number
  gaps: number
  persisted: boolean
}

/** 待确认工具：复用 SSE 侧的 PendingConfirm 形状，额外带会话与消息归属。 */
export interface ImPendingConfirm extends PendingConfirm {
  conversationId: string
  msgId: string
}

export interface ConversationItem {
  id: string
  unread: number
  preview: string
  lastTime: number
  maxSeq: number
  needSync: boolean
}

/** 聊天区一行：直接喂给 MessageBubble 的 message + 协议侧元信息。 */
export interface ImDisplayItem {
  key: string
  message: ChatMessage
  streaming: boolean
  senderId: string
  serverSeq: number | null
  time: number
  status: string
  error: string
  gaps: number
}

const CONVERSATIONS_KEY = 'babi.im.conversations'
const ACTIVE_KEY = 'babi.im.activeConversation'
const ACK_SEQ_KEY = 'babi.im.ackSeq'
const PREVIEW_MAX_CHARS = 40

function loadJson<T>(key: string, fallback: T): T {
  try {
    const raw = localStorage.getItem(key)
    return raw ? (JSON.parse(raw) as T) : fallback
  } catch {
    return fallback
  }
}

function saveJson(key: string, value: unknown): void {
  try {
    localStorage.setItem(key, JSON.stringify(value))
  } catch {
    // 隐私模式等场景写不进去，忽略即可：只影响跨刷新续传
  }
}

function defaultUrl(): string {
  const scheme = window.location.protocol === 'https:' ? 'wss' : 'ws'
  return `${scheme}://${window.location.host}/im`
}

const confirmPrefs = useConfirmPrefs()

const url = ref(defaultUrl())
const userId = ref('local')
const deviceId = ref('web')
const token = ref('')

const conversationIds = ref<string[]>(loadJson<string[]>(CONVERSATIONS_KEY, ['default']))
const activeId = ref<string>(loadJson<string>(ACTIVE_KEY, 'default'))
const ackSeq = ref<Record<string, number>>(loadJson<Record<string, number>>(ACK_SEQ_KEY, {}))
const unread = ref<Record<string, number>>({})
const states = ref<Record<string, ConversationState>>({})
const messagesByConv = ref<Record<string, ImMessageEvent[]>>({})
const turns = ref<AgentTurnView[]>([])
const pendingConfirms = ref<ImPendingConfirm[]>([])

const status = ref<ImStatus>('idle')
const connId = ref('')
const lastError = ref('')
const lastSendAck = ref<SendAck | null>(null)

if (!conversationIds.value.includes(activeId.value)) {
  activeId.value = conversationIds.value[0] ?? 'default'
}

watch(conversationIds, (value) => saveJson(CONVERSATIONS_KEY, value), { deep: true })
watch(activeId, (value) => saveJson(ACTIVE_KEY, value))
watch(ackSeq, (value) => saveJson(ACK_SEQ_KEY, value), { deep: true })

let socket: WebSocket | null = null
let requestSeq = 0
const seenEvents = new Set<string>()

function send(type: number, flags: number, seq: number, body?: unknown): boolean {
  if (!socket || socket.readyState !== WebSocket.OPEN) {
    lastError.value = '连接未就绪，无法发送'
    return false
  }
  socket.send(encodeFrame(type, flags, seq, body))
  return true
}

function previewOf(event: ImMessageEvent): string {
  const text = event.content.replace(/\s+/g, ' ').trim()
  return text.length > PREVIEW_MAX_CHARS ? `${text.slice(0, PREVIEW_MAX_CHARS)}…` : text
}

function mergeEvent(event: ImMessageEvent, countUnread: boolean): void {
  const key = `${event.conversationId}:${event.serverSeq}`
  if (seenEvents.has(key)) return
  seenEvents.add(key)

  const list = [...(messagesByConv.value[event.conversationId] ?? []), event]
  list.sort((a, b) => a.serverSeq - b.serverSeq)
  messagesByConv.value = { ...messagesByConv.value, [event.conversationId]: list }

  if (countUnread && event.conversationId !== activeId.value) {
    unread.value = {
      ...unread.value,
      [event.conversationId]: (unread.value[event.conversationId] ?? 0) + 1,
    }
  }
}

function ensureTurn(msgId: string, conversation: string): AgentTurnView {
  let turn = turns.value.find((t) => t.msgId === msgId)
  if (!turn) {
    turn = {
      msgId,
      conversationId: conversation,
      agentId: '',
      triggerMsgId: '',
      resumed: false,
      segments: 0,
      text: '',
      reasoning: '',
      status: '',
      error: '',
      toolEvents: [],
      lastStreamSeq: 0,
      gaps: 0,
      persisted: false,
    }
    turns.value.push(turn)
  }
  return turn
}

// 过程帧的 seq 是 turn 内 streamSeq：据此发现增量空洞。
// 空洞不影响一致性——最终内容由 MSG_PUSH / SYNC 承载。
function trackStreamSeq(turn: AgentTurnView, seq: number): void {
  if (turn.lastStreamSeq > 0 && seq !== turn.lastStreamSeq + 1) {
    turn.gaps += 1
  }
  turn.lastStreamSeq = seq
}

function addPendingConfirm(body: ToolEventBody): void {
  const key = body.confirmKey
  if (!key) return
  if (pendingConfirms.value.some((p) => p.confirmKey === key)) return
  pendingConfirms.value.push({
    conversationId: body.conversationId,
    msgId: body.msgId,
    confirmKey: key,
    tool: body.tool ?? 'unknown',
    toolInput: body.toolInput ?? undefined,
    // 默认预选"允许"，与 SSE 侧一致；未显式选择按拒绝提交
    allowed: true,
  })
}

function ack(conversation: string, serverSeq: number): void {
  if (!send(FrameType.ACK, 0, serverSeq, { conversationId: conversation })) return
  ackSeq.value = {
    ...ackSeq.value,
    [conversation]: Math.max(ackSeq.value[conversation] ?? 0, serverSeq),
  }
}

function sendSync(conversation: string, fromSeq: number): void {
  send(FrameType.SYNC, 0, fromSeq, { conversationId: conversation, fromSeq, toSeq: 0, limit: 0 })
}

function mapToolEvents(events: ToolEventBody[]): ToolEvent[] | undefined {
  const mapped: ToolEvent[] = []
  for (const event of events) {
    // TOOL_CONFIRM 由确认弹窗单独渲染，不进工具事件列表
    if (event.type === 'TOOL_CONFIRM') continue
    if (event.type === 'SUBAGENT') {
      mapped.push({
        tool: event.tool ?? 'subagent',
        type: 'subagent',
        agent: event.agent ?? undefined,
        task: event.task ?? undefined,
        state: normalizeState(event.state),
      })
      continue
    }
    if (event.type === 'TOOL_RESULT') {
      mapped.push({ tool: event.tool ?? 'unknown', type: 'tool_result', state: normalizeState(event.state) })
      continue
    }
    mapped.push({ tool: event.tool ?? 'unknown', type: 'tool_call' })
  }
  return mapped.length ? mapped : undefined
}

function normalizeState(state: string | null): ToolEvent['state'] | undefined {
  if (
    state === 'SUCCESS' ||
    state === 'ERROR' ||
    state === 'INTERRUPTED' ||
    state === 'UNKNOWN' ||
    state === 'RUNNING'
  ) {
    return state
  }
  return undefined
}

function handleHandshakeAck(body: HandshakeAck): void {
  connId.value = body.connId
  status.value = 'ready'
  const next: Record<string, ConversationState> = {}
  for (const state of body.conversations ?? []) {
    next[state.id] = state
    if (state.maxSeq <= 0) continue
    const local = messagesByConv.value[state.id] ?? []
    const acked = ackSeq.value[state.id] ?? 0
    if (local.length === 0) {
      // 本地没有缓存：拉全量历史（SYNC 才是补齐的正解）
      sendSync(state.id, 1)
    } else if (state.needSync && acked + 1 < state.gapFrom) {
      // 缺口落在内存窗口外：握手不会补推，客户端必须显式 SYNC
      sendSync(state.id, acked + 1)
    }
    // 窗口内的缺口由握手后的 catch-up 补推处理
  }
  states.value = next
}

function handleFrame(buffer: ArrayBuffer): void {
  let frame: ImFrame
  try {
    frame = decodeFrame(buffer)
  } catch (e) {
    lastError.value = `解码失败：${(e as Error).message}`
    return
  }

  switch (frame.type) {
    case FrameType.HANDSHAKE_ACK: {
      const body = parseBody<HandshakeAck>(frame)
      if (body) handleHandshakeAck(body)
      return
    }
    case FrameType.PING:
      send(FrameType.PONG, FrameFlag.TRANSIENT, frame.seq)
      return
    case FrameType.MSG_PUSH: {
      const event = parseBody<ImMessageEvent>(frame)
      if (!event) return
      mergeEvent(event, true)
      if (event.origin === 'AGENT') {
        const turn = turns.value.find((t) => t.msgId === event.msgId)
        if (turn) turn.persisted = true
      }
      if (hasFlag(frame.flags, FrameFlag.NEED_ACK)) {
        ack(event.conversationId, event.serverSeq)
      }
      return
    }
    case FrameType.MSG_SEND_ACK: {
      const body = parseBody<SendAck>(frame)
      if (!body) return
      lastSendAck.value = body
      if (body.status === 'REJECTED') {
        lastError.value = `发送被拒：${body.reason ?? ''}`
      }
      return
    }
    case FrameType.SYNC_RESP: {
      const body = parseBody<SyncResponse>(frame)
      if (!body) return
      const events = body.events ?? []
      for (const event of events) {
        mergeEvent(event, false)
        if (event.origin === 'AGENT') {
          const turn = turns.value.find((t) => t.msgId === event.msgId)
          if (turn) turn.persisted = true
        }
      }
      const lastEvent = events[events.length - 1]
      if (body.hasMore && lastEvent) {
        sendSync(body.conversationId, lastEvent.serverSeq + 1)
      }
      return
    }
    case FrameType.ERROR: {
      const body = parseBody<ErrorBody>(frame)
      lastError.value = body ? `ERROR ${body.code}: ${body.message}` : `ERROR: ${frame.body}`
      return
    }
    case FrameType.GOAWAY: {
      const body = parseBody<GoAwayBody>(frame)
      lastError.value = body ? `GOAWAY ${body.reason}: ${body.message}` : 'GOAWAY'
      return
    }
    case FrameType.AGENT_BEGIN: {
      const body = parseBody<AgentBeginBody>(frame)
      if (!body) return
      const turn = ensureTurn(body.msgId, body.conversationId)
      turn.agentId = body.agentId
      turn.triggerMsgId = body.triggerMsgId
      turn.resumed = body.resumed
      turn.segments += 1
      trackStreamSeq(turn, frame.seq)
      if (body.resumed) {
        pendingConfirms.value = pendingConfirms.value.filter((p) => p.msgId !== body.msgId)
      }
      return
    }
    case FrameType.AGENT_DELTA: {
      const body = parseBody<AgentDeltaBody>(frame)
      if (!body) return
      const turn = ensureTurn(body.msgId, body.conversationId)
      trackStreamSeq(turn, frame.seq)
      if (body.kind === 'REASONING') {
        turn.reasoning += body.delta
      } else {
        turn.text += body.delta
      }
      return
    }
    case FrameType.AGENT_END: {
      const body = parseBody<AgentEndBody>(frame)
      if (!body) return
      const turn = ensureTurn(body.msgId, body.conversationId)
      trackStreamSeq(turn, frame.seq)
      turn.status = body.status
      turn.error = body.error ?? ''
      maybeAutoResume()
      return
    }
    case FrameType.TOOL_EVENT: {
      const body = parseBody<ToolEventBody>(frame)
      if (!body) return
      const turn = ensureTurn(body.msgId, body.conversationId)
      trackStreamSeq(turn, frame.seq)
      turn.toolEvents.push(body)
      if (body.type === 'TOOL_CONFIRM') {
        addPendingConfirm(body)
      }
      return
    }
    default:
      return
  }
}

function connect(): void {
  if (socket && (socket.readyState === WebSocket.OPEN || socket.readyState === WebSocket.CONNECTING)) {
    return
  }
  status.value = 'connecting'
  lastError.value = ''

  const ws = new WebSocket(url.value)
  ws.binaryType = 'arraybuffer'
  socket = ws

  ws.onopen = () => {
    send(FrameType.HANDSHAKE, 0, 0, {
      userId: userId.value,
      deviceId: deviceId.value,
      token: token.value,
      clientVersion: 'babi-ui-im',
      conversations: conversationIds.value.map((id) => ({ id, lastAckSeq: ackSeq.value[id] ?? 0 })),
    })
  }

  ws.onmessage = (event) => {
    const data: unknown = event.data
    if (!(data instanceof ArrayBuffer)) {
      lastError.value = '收到非二进制帧'
      return
    }
    handleFrame(data)
  }

  ws.onerror = () => {
    if (socket !== ws) return
    lastError.value = 'WebSocket 错误'
    status.value = 'error'
  }

  ws.onclose = (event) => {
    // 已被新连接顶替（重连场景）：旧连接的关闭事件不该影响新状态
    if (socket !== ws) return
    socket = null
    status.value = 'closed'
    if (event.code !== 1000 && event.code !== 1005) {
      lastError.value = `连接关闭：code=${event.code} ${event.reason}`
    }
  }
}

function disconnect(): void {
  if (socket) {
    socket.close(1000, 'client disconnect')
    socket = null
  }
  status.value = 'closed'
}

function selectConversation(id: string): void {
  activeId.value = id
  unread.value = { ...unread.value, [id]: 0 }
}

function addConversation(raw: string): boolean {
  const id = raw.trim()
  if (!id || conversationIds.value.includes(id)) return false
  conversationIds.value = [...conversationIds.value, id]
  selectConversation(id)
  // 订阅只在握手时声明：已连接时重连一次让新会话生效
  if (status.value === 'ready' || status.value === 'connecting') {
    disconnect()
    connect()
  }
  return true
}

function sendMessage(content: string): void {
  if (!content) return
  requestSeq += 1
  send(FrameType.MSG_SEND, 0, requestSeq, {
    conversationId: activeId.value,
    clientMsgId: `c-${crypto.randomUUID()}`,
    content,
    contentType: 'text',
  })
}

function syncActive(fromSeq?: number): void {
  const from = fromSeq && fromSeq > 0 ? fromSeq : (ackSeq.value[activeId.value] ?? 0) + 1
  sendSync(activeId.value, from)
}

function interrupt(): void {
  const body: AgentInterruptBody = { conversationId: activeId.value }
  send(FrameType.AGENT_INTERRUPT, 0, 0, body)
}

const activeConfirms = computed(() =>
  pendingConfirms.value.filter((p) => p.conversationId === activeId.value),
)

function submitConfirms(): void {
  const pending = activeConfirms.value
  if (!pending.length) return
  // 每条待确认都必须给出决策（服务端要求覆盖整批），未显式选择按拒绝处理
  const decisions: ToolDecision[] = pending.map((c) => ({
    id: c.confirmKey,
    allowed: c.allowed === true,
    message: c.allowed === false && c.message?.trim() ? c.message.trim() : undefined,
  }))
  const body: AgentDecisionBody = { conversationId: activeId.value, decisions }
  if (!send(FrameType.AGENT_DECISION, 0, 0, body)) return
  const keys = pending.map((p) => p.confirmKey)
  pendingConfirms.value = pendingConfirms.value.filter((p) => !keys.includes(p.confirmKey))
}

/**
 * 全局"自动允许"开启时不弹窗：本段以 AWAITING_CONFIRMATION 结束后直接整批放行。
 * 必须等暂停态确认后再提交——TOOL_CONFIRM 先到、AGENT_END 后到，早发会被服务端拒。
 */
function maybeAutoResume(): void {
  if (!confirmPrefs.autoConfirm.value) return
  if (!activeConfirms.value.length) return
  if (!turns.value.some((t) => t.status === 'AWAITING_CONFIRMATION')) return
  submitConfirms()
}

const activeTurn = computed<AgentTurnView | null>(() => {
  const list = turns.value.filter((t) => t.conversationId === activeId.value)
  return list[list.length - 1] ?? null
})

/** 正在输出（尚未收到 AGENT_END）——此时中断才有意义。 */
const isStreaming = computed(() => activeTurn.value?.status === '')

const conversationItems = computed<ConversationItem[]>(() =>
  conversationIds.value.map((id) => {
    const list = messagesByConv.value[id] ?? []
    const last = list[list.length - 1]
    const state = states.value[id]
    return {
      id,
      unread: unread.value[id] ?? 0,
      preview: last ? previewOf(last) : '',
      lastTime: last ? last.serverTime : 0,
      maxSeq: state?.maxSeq ?? 0,
      needSync: state?.needSync ?? false,
    }
  }),
)

const activeItems = computed<ImDisplayItem[]>(() => {
  const conversation = activeId.value
  const events = messagesByConv.value[conversation] ?? []
  const convTurns = turns.value.filter((t) => t.conversationId === conversation)
  const items: ImDisplayItem[] = []

  // 已落库的可靠消息：Agent 消息若本轮过程还在内存里，带上思考过程与工具事件
  for (const event of events) {
    const turn = event.origin === 'AGENT' ? convTurns.find((t) => t.msgId === event.msgId) : undefined
    items.push({
      key: `${event.conversationId}:${event.serverSeq}`,
      message: {
        role: event.origin === 'USER' ? 'user' : 'agent',
        content: event.content,
        reasoning: turn?.reasoning || undefined,
        toolEvents: turn ? mapToolEvents(turn.toolEvents) : undefined,
      },
      streaming: false,
      senderId: event.senderId,
      serverSeq: event.serverSeq,
      time: event.serverTime,
      status: '',
      error: '',
      gaps: 0,
    })
  }

  // 尚未落库的过程段：流式气泡（暂停、报错、中断但正文为空时也走这里）
  for (const turn of convTurns) {
    if (events.some((e) => e.msgId === turn.msgId)) continue
    items.push({
      key: `turn:${turn.msgId}`,
      message: {
        role: 'agent',
        content: turn.text,
        reasoning: turn.reasoning || undefined,
        toolEvents: mapToolEvents(turn.toolEvents),
      },
      streaming: turn.status === '',
      senderId: turn.agentId,
      serverSeq: null,
      time: 0,
      status: turn.status,
      error: turn.error,
      gaps: turn.gaps,
    })
  }

  return items
})

export function useIm() {
  return {
    url,
    userId,
    deviceId,
    token,
    conversationIds,
    activeId,
    ackSeq,
    states,
    status,
    connId,
    lastError,
    lastSendAck,
    conversationItems,
    activeItems,
    activeConfirms,
    activeTurn,
    isStreaming,
    connect,
    disconnect,
    selectConversation,
    addConversation,
    sendMessage,
    syncActive,
    interrupt,
    submitConfirms,
  }
}
