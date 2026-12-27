// IM 协议帧体的 TypeScript 形状，与 babi-im 的 org.hongxi.babi.im.protocol 记录一一对应。
// 服务端 Jackson 3 按记录组件名序列化，未知字段忽略，因此这里只声明用得到的字段。

export interface ConversationSubscription {
  id: string
  lastAckSeq: number
}

export interface HandshakeRequest {
  userId: string
  deviceId: string
  token: string
  clientVersion: string
  conversations: ConversationSubscription[]
}

export interface ConversationState {
  id: string
  maxSeq: number
  gapFrom: number
  needSync: boolean
}

export interface HandshakeAck {
  connId: string
  serverTime: number
  conversations: ConversationState[]
}

export interface SendRequest {
  conversationId: string
  clientMsgId: string
  content: string
  contentType: string
}

export interface SendAck {
  conversationId: string
  clientMsgId: string
  serverSeq: number
  msgId: string | null
  serverTime: number
  /** ACCEPTED / DUPLICATE / REJECTED */
  status: string
  reason: string | null
}

/** 消息事件：IM 存储与投递的最小单元（不是消息快照）。 */
export interface MessageEvent {
  serverSeq: number
  msgId: string
  conversationId: string
  /** MSG_CREATED / MSG_EDITED / MSG_REVOKED */
  eventType: string
  refMsgId: string | null
  clientMsgId: string | null
  senderId: string
  /** USER / AGENT / SYSTEM */
  origin: string
  content: string
  contentType: string
  serverTime: number
}

export interface SyncRequest {
  conversationId: string
  fromSeq: number
  toSeq: number
  limit: number
}

export interface SyncResponse {
  conversationId: string
  events: MessageEvent[]
  fromSeq: number
  toSeq: number
  hasMore: boolean
  gapFrom: number
}

export interface ErrorBody {
  code: string
  message: string
  refSeq: number
}

export interface GoAwayBody {
  reason: string
  message: string
}

export interface PresenceBody {
  userId: string
  deviceId: string
  online: boolean
}

export interface AgentBeginBody {
  conversationId: string
  msgId: string
  agentId: string
  triggerMsgId: string
  /** 工具确认恢复后的续写段（同一 msgId 的第二段）。 */
  resumed: boolean
}

export interface AgentDeltaBody {
  conversationId: string
  msgId: string
  /** TEXT 参与落库；REASONING 只是过程信息。 */
  kind: string
  delta: string
}

export interface AgentEndBody {
  conversationId: string
  msgId: string
  /** COMPLETED / INTERRUPTED / ERROR / AWAITING_CONFIRMATION */
  status: string
  error: string | null
}

export interface ToolEventBody {
  conversationId: string
  msgId: string
  /** TOOL_CALL / TOOL_RESULT / TOOL_CONFIRM / SUBAGENT */
  type: string
  tool: string | null
  state: string | null
  confirmKey: string | null
  toolInput: string | null
  agent: string | null
  task: string | null
}

export interface ToolDecision {
  /** 决策 key，即 TOOL_CONFIRM 事件里的 confirmKey，原样回传。 */
  id: string
  allowed: boolean
  message?: string | undefined
}

export interface AgentDecisionBody {
  conversationId: string
  decisions: ToolDecision[]
}

export interface AgentInterruptBody {
  conversationId: string
}
