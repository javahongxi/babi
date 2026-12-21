import { ref, reactive, readonly } from 'vue'
import type { ChatMessage, ModelInfo, UIConfig, PendingConfirm, ConfirmDecision } from '../types/chat'
import { SUBAGENT_TOOLS } from '../types/chat'
import { fetchUIConfig, deleteSession, deleteMemory, interruptChat, streamSse } from '../api/client'
import { useSpeech } from './useSpeech'
import { useConfirmPrefs } from './useConfirmPrefs'

export function useChat() {
  const speech = useSpeech()
  const confirmPrefs = useConfirmPrefs()
  const messages = ref<ChatMessage[]>([])
  const isStreaming = ref(false)
  const models = ref<ModelInfo[]>([])
  const selectedModel = ref<string>('')
  const badge = ref('') // 由后端 /api/ui/config 下发；为空时前端不渲染
  const sessionId = ref('default')
  const toolCallCount = ref(0)
  const streamingStarted = ref(false) // first token arrived?
  // 待确认的工具调用（Spring AI 2.1 requiresConfirmation 暂停下发）
  const pendingConfirms = ref<PendingConfirm[]>([])
  // 弹窗显隐：仅在 tool_confirm 到达时按当时开关确定，勾选"以后自动允许"不会关掉当前这次
  const dialogVisible = ref(false)

  let abortController: AbortController | null = null
  // 当前正在接收流式的 agent 消息（暂停后恢复时继续沿用同一条气泡）
  let activeMsg: ChatMessage | null = null

  async function loadConfig() {
    try {
      const config: UIConfig = await fetchUIConfig()
      if (config.badge) badge.value = config.badge
      if (config.models) models.value = config.models
      if (config.defaultModel) selectedModel.value = config.defaultModel
      speech.setAvailable(config.speech?.enabled ?? false)
    } catch (e) {
      console.warn('Failed to load UI config:', e)
    }
  }

  /**
   * 打开一条 SSE 流并把事件喂给 handleStreamEvent。
   * 发送对话与确认恢复共用此逻辑；resetCount=true 时重置本轮工具计数。
   */
  async function runStream(
    url: string,
    body: Record<string, unknown>,
    msg: ChatMessage,
    resetCount: boolean,
  ) {
    activeMsg = msg
    isStreaming.value = true
    streamingStarted.value = false
    if (resetCount) toolCallCount.value = 0
    abortController = new AbortController()

    try {
      await streamSse(url, body, (frame) => handleStreamEvent(msg, frame.event, frame.data), abortController.signal)
    } catch (err: any) {
      if (err.name === 'AbortError') {
        // user interrupted, keep partial content
      } else {
        if (!msg.content) msg.content = '⚠️ 连接中断，请重试'
        console.error('Stream error:', err)
      }
    } finally {
      isStreaming.value = false
      streamingStarted.value = false
      abortController = null
      speech.flush()
    }
  }

  async function sendMessage(text: string) {
    if (!text.trim() || isStreaming.value) return

    // 新一轮回复开始前，打断上一轮尚未播完的朗读
    speech.stop()

    messages.value.push({ role: 'user', content: text.trim() })

    // Use reactive() so mutations on the proxy trigger Vue reactivity,
    // even though we hold a local reference and push it into messages.value.
    const agentMsg = reactive<ChatMessage>({
      role: 'agent',
      content: '',
      toolEvents: [],
      reasoning: '',
    })
    messages.value.push(agentMsg)
    pendingConfirms.value = []
    dialogVisible.value = false

    const body: Record<string, unknown> = {
      message: text.trim(),
      sessionId: sessionId.value,
    }
    if (selectedModel.value) body.model = selectedModel.value

    await runStream('/api/chat/stream', body, agentMsg, true)
    await maybeAutoResume()
  }

  /**
   * 提交工具确认决策并恢复流式对话。
   * 继续沿用暂停前的 agent 气泡，让恢复后的推理/文本/工具事件追加在同一处。
   */
  async function submitConfirms() {
    if (isStreaming.value || pendingConfirms.value.length === 0) return
    // 每条待确认都必须给出决策（后端要求覆盖整批），未显式选择按拒绝处理
    const decisions: ConfirmDecision[] = pendingConfirms.value.map((c) => ({
      id: c.confirmKey,
      allowed: c.allowed === true,
      message: c.allowed === false && c.message?.trim() ? c.message.trim() : undefined,
    }))

    const resumeMsg = activeMsg ?? reactive<ChatMessage>({
      role: 'agent',
      content: '',
      toolEvents: [],
      reasoning: '',
    })
    if (!activeMsg) messages.value.push(resumeMsg)

    pendingConfirms.value = []
    dialogVisible.value = false

    const body: Record<string, unknown> = {
      sessionId: sessionId.value,
      decisions,
    }
    if (selectedModel.value) body.model = selectedModel.value

    await runStream('/api/chat/confirm/stream', body, resumeMsg, false)
    await maybeAutoResume()
  }

  /**
   * 全局"自动允许"开启时：本轮流结束后若仍有待确认项，全部按"允许"链式恢复，
   * 不再弹窗。submitConfirms 结束后会再次调用本函数，因而连续暂停也能自动跑完。
   */
  async function maybeAutoResume() {
    if (!confirmPrefs.autoConfirm.value) return
    if (isStreaming.value) return
    if (pendingConfirms.value.length === 0) return
    await submitConfirms()
  }

  function handleStreamEvent(msg: ChatMessage, event: string, data: string) {
    if (!data) return
    let parsed: any
    try { parsed = JSON.parse(data) } catch { return }

    switch (event) {
      case 'token':
        msg.content = (msg.content || '') + (parsed.data || '')
        speech.feedToken(parsed.data || '')
        if (!streamingStarted.value) streamingStarted.value = true
        break
      case 'reasoning':
        msg.reasoning = (msg.reasoning || '') + (parsed.data || '')
        if (!streamingStarted.value) streamingStarted.value = true
        break
      case 'tool_call':
        msg.toolEvents = [...(msg.toolEvents || []), { tool: parsed.tool || 'unknown', type: 'tool_call' }]
        toolCallCount.value++
        break
      case 'subagent':
        msg.toolEvents = [...(msg.toolEvents || []), {
          tool: parsed.tool || 'agent_spawn',
          type: 'subagent',
          agent: parsed.agent || 'subagent',
          task: parsed.task,
          state: 'RUNNING',
        }]
        toolCallCount.value++
        break
      case 'tool_confirm': {
        const confirmKey = parsed.confirmKey
        if (!confirmKey) break
        // 按 confirmKey 去重，避免重复帧
        if (pendingConfirms.value.some((c) => c.confirmKey === confirmKey)) break
        pendingConfirms.value = [...pendingConfirms.value, {
          confirmKey,
          tool: parsed.tool || 'unknown',
          toolInput: parsed.toolInput,
          allowed: true,
        }]
        // 全局自动允许已开启则不弹窗，交给流结束后的 maybeAutoResume 链式恢复；否则弹窗等待决策
        dialogVisible.value = !confirmPrefs.autoConfirm.value
        break
      }
      case 'tool_result': {
        const tool = parsed.tool || 'unknown'
        // 子 agent 工具的结果不单独成行，回填到对应的 RUNNING 条目上
        if (SUBAGENT_TOOLS.has(tool)) {
          const events = [...(msg.toolEvents || [])]
          for (let i = events.length - 1; i >= 0; i--) {
            const e = events[i]
            if (e.type === 'subagent' && e.tool === tool && e.state === 'RUNNING') {
              events[i] = { ...e, state: parsed.state }
              msg.toolEvents = events
              return
            }
          }
        }
        msg.toolEvents = [...(msg.toolEvents || []), {
          tool,
          type: 'tool_result',
          state: parsed.state,
        }]
        break
      }
      case 'done':
        break
    }
  }

  async function interrupt() {
    abortController?.abort()
    speech.stop()
    await interruptChat(sessionId.value).catch(() => {})
  }

  async function clearChat() {
    messages.value = []
    toolCallCount.value = 0
    pendingConfirms.value = []
    dialogVisible.value = false
    activeMsg = null
    await deleteSession(sessionId.value)
  }

  async function clearMemory() {
    if (!confirm('确定要清除工作区记忆吗？这将删除 MEMORY.md，Agent 将不再记得之前的个人信息和上下文。')) return
    const message = await deleteMemory(sessionId.value)
    alert(message)
  }

  return {
    messages: readonly(messages),
    isStreaming: readonly(isStreaming),
    streamingStarted: readonly(streamingStarted),
    toolCallCount: readonly(toolCallCount),
    pendingConfirms,
    confirmDialogVisible: readonly(dialogVisible),
    models,
    selectedModel,
    badge,
    sessionId,
    loadConfig,
    sendMessage,
    submitConfirms,
    interrupt,
    clearChat,
    clearMemory,
  }
}
