# Babi Agent ♻️

本地优先的 AI 办公助手，基于 Spring AI 2.1 构建，AI 与 IM 双主线。Agent 引擎、工具执行、会话存储与 IM 内核全部运行在用户本机，模型 API 直连，无需远端后端，文件与对话数据不离开本机。编码辅助是核心能力之一。

| 模块            | 技术栈                    | 说明                                   |
|-----------------|---------------------------|----------------------------------------|
| **babi-ai** | Spring AI 2.1.1           | 产品后端主干，Web API                  |
| **babi-im**     | Netty WebSocket           | 独立 IM 内核，消息可靠投递，随主干启动 |
| **babi-ui**     | Vue 3 + TypeScript + Vite | 产品唯一前端，可定制聊天界面           |

> 基于 AgentScope Java 的上一代实现（含 CLI 模式）已归档至 `archive/agentscope` 分支（tag: `v0.9-agentscope`）；更早的三框架对照实现归档于 `archive/multi-framework` 分支（tag: `v0.9-multi-framework`）。

## 架构要点

- **模型接入** — 自研 `DashScopeChatModel` 直连 DashScope SDK，按模型自动路由文本/多模态端点；流式下工具调用分片累积合并，兼容 Spring AI 的流式聚合
- **会话持久化** — Spring AI 2.1 Session API（`SessionAdvisors`：`SessionTurnAdvisor` + `SessionMemoryAdvisor`），会话事件流落盘 `~/.babi/sessions/`，消息/推理/工具调用以有序 MessagePart 保存，跨重启恢复；`SessionTurnAdvisor` 在新回合前自动为悬空工具调用补占位结果，保证历史合法
- **思考过程展示** — 模型 reasoning 以 `ReasoningPart` 随流发出，前端折叠区块可视化
- **工具通知** — `NotifyingToolCallingManager` 包装默认实现，工具调用与结果经 `ToolEventBus` 按会话推送 SSE（`tool_call` / `tool_result` / `tool_confirm` 事件）
- **工具调用限额** — 单工具/总调用次数上限与超限策略可配置（`babi.agent.tool-limits.*`）
- **IM 内核** — babi-im 基于 Netty WebSocket（默认 7891，与后端同进程并行）：握手鉴权、心跳保活；per-conversation serverSeq 全序 + clientMsgId 幂等 + ACK 重传 + 断线 SYNC 补齐，append-only 消息事件日志落盘；组件全 SPI 化，单机实现可替换为分布式（详见 `doc/im.md`）
- **Agent 接入 IM** — 通过 `AgentGateway` SPI，Agent 作为会话参与方进入同一条 serverSeq 消息流（origin=AGENT）；流式过程帧走瞬时通道不落库，结果帧走可靠通道

## 特性

- **本地优先** — 无远端后端，会话与文件全部留在本机，自带 API Key 直连模型服务
- **代码读写** — 读取、分析源码，精准文本替换编辑文件
- **代码搜索** — 基于 ripgrep/grep 的模式匹配，快速定位代码
- **文件搜索** — 基于 glob 模式的文件名匹配，快速发现目标文件（如 `**/*.java`）
- **Shell 执行** — 运行构建、测试、部署等终端命令
- **网页抓取** — 获取网页内容，保留结构化文本
- **Web 搜索** — 模型内置联网检索，实时获取最新信息（无需额外 API Key）
- **HTTP 请求** — 调用任意 REST API
- **GitHub 集成** — 通过 API 操作 Issues、PR、仓库、Pinned Repos 等
- **本地知识库** — 文档（pdf/docx/txt/md/rst）分块向量化持久化到本机，支持语义检索，提供增删查列四类工具
- **长期记忆** — 跨会话记住用户偏好与既有决策，MEMORY.md 每轮注入系统提示（模型自主存取，无额外调用）
- **任务追踪** — 通过 todo_write 工具管理待办事项，追踪多步骤任务执行进度
- **Skills 扩展** — Markdown 定义的可复用工作流指令，支持全局、Babi 专属、项目级三级加载
- **事件实时推送** — 总线按会话隔离接管工具调用链，调用的工具名和成败状态实时推送前端
- **会话中断** — 用户可随时终止 LLM 生成，真正停止 token 输出以节省资源消耗
- **人工确认** — 高危工具运行前暂停弹窗确认，可允许/拒绝并附理由回传模型，支持全局自动允许开关
- **图片生成** — 优先使用 Skills 扩展，找不到技能时使用内置的 generate_image 工具
- **模型选择** — 前端下拉框动态切换模型，支持 Qwen、DeepSeek、GLM 等系列模型
- **语音交互** — 语音输入转文字直接发送，回复可自动朗读（DashScope ASR + CosyVoice TTS）
- **IM 即时通讯** — 独立长连接内核，消息可靠投递（ACK 重传、断线补齐），前端 `#im` 视图可调试会话收发

## 环境准备

默认使用 Qwen 系列模型：

| 模块            | 模型          | SDK                          | 环境变量            |
|-----------------|---------------|------------------------------|---------------------|
| **babi-ai** | qwen3.8-flash | dashscope-sdk-java（自研适配） | `DASHSCOPE_API_KEY` |

> 支持配置备用模型（`babi.dashscope.chat.fallback-model`），前端可动态切换。
> 知识库向量化走 DashScope 的 OpenAI 兼容端点（`text-embedding-v4`），复用同一个 API Key。

```bash
# 阿里云百炼 API Key
export DASHSCOPE_API_KEY=your_api_key

# 可选 — GitHub API 令牌（用于 GitHub 相关功能，如查询 pinned 仓库等）
export GITHUB_TOKEN=your_github_token
```

## 快速开始

```bash
# 1. 启动后端 http://localhost:8888（IM WebSocket 7891 同进程并行启动）
mvn spring-boot:run -pl babi-ai

# 2. 启动前端 http://localhost:5173
cd babi-ui
npm install
npm run dev
```

支持 Markdown 实时渲染、工具调用状态可视化、多轮会话（Session ID 隔离上下文）。

babi-ui 用 Vue 3 + TypeScript 实现聊天界面，是 Babi Agent 的唯一前端，后端不再内置静态页面；`/api` 与 `/im` 代理目标端口写在 `vite.config.ts`，默认分别指向 8888 与 7891。`npm run build` 产出到 `babi-ui/dist/`，可部署到任意静态服务器。

前端特性：

- **热模块替换** — Vite 监听源码，改文件即时推送到浏览器，无需重启后端或手动刷新
- **组件化 + 类型化** — 界面拆成独立组件，`types/chat.ts` 以 TypeScript 建模后端契约，字段不符编译期即报错
- **按需加载** — highlight.js 仅注册常用语言，产物体积可控
- **IM 聊天视图** — 头部右上角入口进入 `#im` 视图（会话列表 + 消息气泡），帧协议编解码与后端握手/ACK/SYNC/Agent 帧逻辑对齐

## Skills 扩展

Skills 是 Markdown 格式的可复用工作流指令，从以下目录自动加载（后者覆盖前者）：

| 优先级 | 目录                         | 说明                                |
|--------|------------------------------|-------------------------------------|
| 低     | `~/.agents/skills/`          | 全局共享 Skills                     |
| 中     | `~/.babi/skills/`            | Babi 专属 Skills                    |
| 高     | `{workspace}/.qoder/skills/` | 项目级 Skills（相对于工作区根目录） |

支持两种文件格式：
- **单文件**：`my-skill.md`
- **目录格式**：`my-skill/SKILL.md`

## 路线图

- **Subagent 协作** — 声明式子 agent 角色派发（AgentScope 内置能力，Spring AI 侧待按 2.1 范式重建，事件协议 `subagent` 通道已预留）
- **MCP 工具** — 接入 Spring AI 无状态 MCP（Streamable HTTP）客户端
- **IM 产品化** — 账号体系、好友关系、群管理、离线推送、已读回执、消息搜索等后续里程碑（架构已留位，见 `doc/im.md`）

&copy; [hongxi.org](http://hongxi.org)
