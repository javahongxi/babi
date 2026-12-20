export interface ChatMessage {
  role: 'user' | 'agent'
  content: string
  toolEvents?: ToolEvent[]
  reasoning?: string
}

export interface ToolEvent {
  tool: string
  type: 'tool_call' | 'tool_result' | 'subagent'
  state?: 'SUCCESS' | 'ERROR' | 'INTERRUPTED' | 'UNKNOWN' | 'RUNNING'
  /** 子 agent 展示名（仅 subagent 事件） */
  agent?: string
  /** 子 agent 任务摘要（仅 subagent 事件） */
  task?: string
}

/**
 * 一条待确认的工具调用（Spring AI 2.1 requiresConfirmation 暂停下发）。
 * 用户逐条决策后连同 confirmKey 回打 /api/chat/confirm/stream 恢复。
 */
export interface PendingConfirm {
  /** 决策 key，恢复时作为 decision.id 原样回传 */
  confirmKey: string
  /** 工具名，如 edit_file / shell_command */
  tool: string
  /** 工具入参（后端序列化为 JSON 字符串） */
  toolInput?: string
  /** 用户是否已选择（undefined = 未决） */
  allowed?: boolean
  /** 拒绝时给模型的说明（可选） */
  message?: string
}

/** 回传后端的一条决策 */
export interface ConfirmDecision {
  id: string
  allowed: boolean
  message?: string
}

/** 后端 ToolNotificationMiddleware 路由为子 agent 事件的框架工具集，与 Java 侧 SUBAGENT_TOOLS 保持一致 */
export const SUBAGENT_TOOLS = new Set([
  'agent_spawn', 'agent_generate',
  'task', 'task_output', 'task_cancel', 'task_list',
])

export type StreamEvent =
  | { event: 'token'; data: { data: string } }
  | { event: 'reasoning'; data: { data: string } }
  | { event: 'tool_call'; data: { tool: string } }
  | { event: 'tool_result'; data: { tool: string; state: string } }
  | { event: 'tool_confirm'; data: { tool: string; confirmKey: string; toolInput?: string } }
  | { event: 'subagent'; data: { tool: string; agent: string; task?: string } }
  | { event: 'done'; data: string }

export interface ModelInfo {
  name: string
  displayName: string
  description: string
}

export interface UIConfig {
  badge?: string
  defaultModel?: string
  models?: ModelInfo[]
  speech?: { enabled: boolean }
}

export interface WorkspaceItem {
  name: string
  path: string
  isDir: boolean
}

export interface FileContent {
  content: string
  language: string
  size: number
  error?: string
}

export interface PinnedRepo {
  name: string
  url: string
  desc: string
  lang: string
  stars: string
  forks: string
}

export interface PinnedRepos {
  username: string
  repos: PinnedRepo[]
}
