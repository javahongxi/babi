# Babi IM 实施方案（M0 + M1）

> 状态：方案定稿待实施，**本文档不含实现代码**。
> 范围：M0（长连接内核）+ M1（消息可靠与存储）。Agent 接入在 M2，方案另述。
> 定位：Babi 是 **IM 与 AI 双主线**。IM 是独立产品线，不是 AI 的附属通道。

---

## 1. 定位与范围

### 1.1 双主线定位

Babi 同时推进两条主线：

- **AI 线**：本地优先的对话式 Agent（现有 `babi-spring`）。
- **IM 线**：从传输内核长出来的完整 IM 能力（新增 `babi-im`）。

两条线在 M2 通过 SPI 接合：Agent 作为会话的一个参与方进入 IM 的消息流。**IM 内核不感知 AI 语义**，AI 只是它的一个接入方。

### 1.2 M0 / M1 目标

| 阶段 | 目标 |
|---|---|
| **M0** | Netty + WebSocket 长连接、握手鉴权、心跳保活、连接注册与会话订阅、文本消息实时互发、优雅停机 |
| **M1** | per-conversation serverSeq、clientMsgId 幂等、ACK / 重传、断线补齐（SYNC）、append-only 消息事件日志 |

### 1.3 一期不实现（不等于边界之外）

以下能力**一期不做**，但架构必须为它们留位（见 1.4）。它们是 IM 主线的后续里程碑，不是被排除的领域：

账号体系、好友关系、群管理（成员/角色/邀请）、离线推送、已读回执、typing、消息撤回与编辑、消息搜索、跨进程与集群、媒体消息（图片/文件/语音）、端到端加密。

### 1.4 一期必须留位（设计约束）

一期实现必须满足以下六条，否则后续能力会推翻一期结构：

| # | 留位 | 一期怎么做 | 二期怎么接 |
|---|---|---|---|
| 1 | **消息事件日志**（不是消息快照） | 存储写入 `MessageEvent`，一期只产生 `MSG_CREATED`，接口按事件抽象 | 新增 `MSG_EDITED` / `MSG_REVOKED`，存储格式不变 |
| 2 | **三层序分离** | `serverSeq`（会话内事件全序）、`ackSeq`（连接级投递确认）分开命名；ACK 帧语义只能是"投递确认" | 新增 `readSeq`（用户级已读位置），不与 ACK 混用 |
| 3 | **可靠帧 / 瞬时帧分流** | flags 定义 `TRANSIENT`：不落库、不占 serverSeq、不 ACK | typing、presence 走瞬时帧，不污染可靠投递链路 |
| 4 | **成员关系与在线订阅分离** | `ConversationRegistry` 只表示"谁在线订阅"，成员表留空 | 群管理提供持久成员表，订阅表不变 |
| 5 | **身份是一等公民** | `userId` 一期默认 `local`、鉴权走 `Authenticator` SPI；`Conn` / `MessageEvent.senderId` 按用户建模 | 账号体系替换 `Authenticator` 实现并提供用户表 |
| 6 | **组件接口化，跨进程可替换** | 六个 SPI 全部接口 + 单机实现；seq 分配不藏在静态/单例，不假设"一个用户只在一个进程" | 换成分布式实现（broker / Redis / 分布式日志） |

---

## 2. 模块划分

### 2.1 Maven 结构与依赖方向

现有根 pom：parent = `spring-boot-starter-parent:4.2.0`，groupId `org.hongxi`，当前只有 `babi-spring`。

```
babi (pom)
├── babi-im      → org.hongxi.babi.im.*      纯 IM 内核
└── babi-spring  → org.hongxi.babi.spring.*  依赖 babi-im
```

根 pom `<modules>` 增加 `<module>babi-im</module>`（置于 `babi-spring` 之前），`java.version` 沿用 parent，不单独设置。

**依赖方向必须单向：`babi-spring → babi-im`，不可反转。**

`babi-im` 依赖清单：

| 依赖 | 用途 | 备注 |
|---|---|---|
| `io.netty:netty-transport` | 传输 | 版本由 Boot BOM 管理，不写版本号 |
| `io.netty:netty-codec-http` | HTTP 升级 + WebSocket | 同上 |
| `org.springframework.boot:spring-boot-autoconfigure` | `@AutoConfiguration`、`@ConfigurationProperties`、`SmartLifecycle` | 不引 `spring-boot-starter-webflux` |
| `tools.jackson.core:jackson-databind` | JSON（Jackson 3） | **不要用 `spring-boot-starter-json`**（会拖进 spring-web）；与 `babi-spring` 保持同一 Jackson 3，避免 Jackson 2/3 并存 |
| `io.micrometer:micrometer-core` | 指标 | 可选 |
| `org.slf4j:slf4j-api` | 日志 | — |

`babi-im` **禁止**依赖：spring-ai、webflux、babi-spring。

**前端（已定）**：IM 视图**始终统一在 `babi-ui`，不新增 UI 模块**。一期在 `babi-ui` 内加最小 IM 视图 / 调试页；后续成员、未读、typing 等语义都在同一 UI 内扩展，不拆独立前端工程。

### 2.2 babi-im 包结构与职责

包前缀 `org.hongxi.babi.im`：

| 包 | 职责 | 一期关键类型 |
|---|---|---|
| `im.server` | 引导、生命周期、配置 | `ImServer`、`ImProperties`、`ImAutoConfiguration` |
| `im.codec` | 帧模型与编解码 | `ImFrame`、`ImFrameType`、`ImFlags`、`ImFrameDecoder`、`ImFrameEncoder` |
| `im.connection` | 连接、鉴权、心跳 | `Conn`、`ConnectionRegistry`(SPI)、`LocalConnectionRegistry`、`Authenticator`(SPI)、`StaticTokenAuthenticator`、`HeartbeatHandler`、`HandshakeHandler` |
| `im.conversation` | 在线订阅 | `ConversationRegistry`(SPI)、`LocalConversationRegistry` |
| `im.message` | 消息模型与可靠投递 | `MessageEvent`、`EventType`、`MessageOrigin`、`AckTracker`、`SyncService`、`OutboundDispatcher` |
| `im.store` | 消息事件日志 | `MessageStore`(SPI)、`FileMessageStore` |
| `im.handler` | 帧分发与业务处理 | `ImDispatchHandler`、`SendHandler`、`AckHandler`、`SyncHandler` |
| `im.spi` | 对外扩展点 | `AgentGateway`、`PushGateway`、`NoOpPushGateway` |

### 2.3 SPI 反转：Agent 接入点

`babi-im` 定义 `org.hongxi.babi.im.spi.AgentGateway`（入参 `conversationId` + 内容，出参 Agent 事件流），**一期无实现**；M2 由 `babi-spring` 提供实现 Bean。`babi-im` 侧用 `ObjectProvider<AgentGateway>` 可选注入。

效果：IM 内核编译期与运行期都不依赖 AI，AI 是 IM 的一个可选接入方。

### 2.4 装配

- `babi-im` 自带 `ImAutoConfiguration`（`@AutoConfiguration`），注册于 `babi-im/src/main/resources/META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`。
- 条件：`babi.im.enabled=true`（默认 `false`，一期不影响现有行为）。
- 不绑定 `babi-spring` 的任何 Bean；`AgentGateway` / `PushGateway` 缺失时使用空实现。
- 长期目标：`babi-im` 可独立起进程（跨进程演进的终点），因此装配上不引用 `babi-spring` 的配置类。

---

## 3. 帧格式与协议

### 3.1 帧布局

16 字节定长头 + UTF-8 JSON body，大端序：

```
 0                   1                   2                   3
 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1 2 3 4 5 6 7 8 9 0 1
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|        magic 0x42 0x41 ("BA") |  version 0x01 |     type      |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|     flags     |                  reserved (3B)                |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                          seq (8 bytes)                        |
|                                                               |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
|                        body (UTF-8 JSON)                     |
+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+-+
```

- `magic` 固定 `0x42 0x41`（"BA"，Babi）；`version` 一期为 `0x01`。不匹配 → `ERROR` + 关闭连接。
- `reserved` 必须填 0，接收方忽略。
- `seq` 为 64 位整数，语义随方向与类型变化（见 3.4）。
- **帧本身不含 body 长度字段**：长度边界由传输适配层提供——WebSocket 模式用 binary frame 边界；M4 私有 TCP 模式用 `LengthFieldBasedFrameDecoder` + `LengthFieldPrepender`。这样 `ImFrame` 编解码在两种传输下完全复用。
- `maxFrameSize` 默认 1 MiB，超限回 `ERROR(FRAME_TOO_LARGE)` 并关闭连接。
- **body 编码（已定）**：一期固定 JSON（Jackson 3）。帧头不绑定编码，M4 可换 protobuf 而不动帧头与帧类型表。

### 3.2 flags

| bit | 名称 | 含义 |
|---|---|---|
| 0 | `NEED_ACK` | 接收方必须回 `ACK`（可靠帧） |
| 1 | `RETRANSMIT` | 重传帧，接收方仍按 seq 幂等处理 |
| 2 | `TRANSIENT` | 瞬时帧：不落库、不占 serverSeq、不 ACK、丢失不补 |
| 3–7 | 预留 | 填 0 |

**可靠帧**（不带 `TRANSIENT`）才是可靠投递机制的对象；**瞬时帧**（带 `TRANSIENT`）允许在任何时刻丢弃。

### 3.3 帧类型分段

分段留号是"一期不做但不排除"的直接体现：一期只实现传输段 + 消息段的一部分。

| 段 | 用途 | 一期 |
|---|---|---|
| `0x01–0x0F` | 连接 / 传输 | 实现 |
| `0x10–0x1F` | 消息 | 部分实现 |
| `0x20–0x2F` | Agent（M2） | 留号 |
| `0x30–0x3F` | 账号 / 关系（账号、好友、群） | 留号 |
| `0x40–0x4F` | 集群内部（不面向客户端） | 留号 |

**连接 / 传输段**

| code | 名称 | 方向 | 可靠 | 说明 |
|---|---|---|---|---|
| `0x01` | `HANDSHAKE` | C→S | — | 握手，携带身份与各会话 `lastAckSeq` |
| `0x02` | `HANDSHAKE_ACK` | S→C | — | 分配 connId、各会话 maxSeq / gapFrom / needSync |
| `0x03` | `PING` | S→C | 瞬时 | 服务端空闲探测 |
| `0x04` | `PONG` | C→S | 瞬时 | 客户端响应 |
| `0x05` | `GOAWAY` | S→C | — | 优雅关闭 / 踢人 / 停机，携带 reason |
| `0x06` | `ACK` | C→S | — | 投递确认，seq 字段即 `ackSeq` |
| `0x07` | `SYNC` | C→S | — | 请求补齐区间 |
| `0x08` | `SYNC_RESP` | S→C | — | 补齐结果 |
| `0x09` | `ERROR` | S→C | — | 错误，携带 `refSeq` 指向出错帧 |
| `0x0A–0x0F` | 预留 | | | |

**消息段**

| code | 名称 | 方向 | 可靠 | 说明 |
|---|---|---|---|---|
| `0x10` | `MSG_SEND` | C→S | 需 ACK（业务确认） | 客户端发消息 |
| `0x11` | `MSG_SEND_ACK` | S→C | — | "已持久化"回执，携带 serverSeq |
| `0x12` | `MSG_PUSH` | S→C | `NEED_ACK` | 下行消息推送 |
| `0x13` | `MSG_EVENT` | S→C | `NEED_ACK` | 二期：编辑 / 撤回事件 |
| `0x14` | `READ` | C→S | — | 二期：已读位置上报 |
| `0x15` | `READ_NOTIFY` | S→C | 瞬时 | 二期：已读位置广播 |
| `0x16` | `TYPING` | 双向 | 瞬时 | 二期：正在输入 |
| `0x17` | `PRESENCE` | S→C | 瞬时 | 在线状态变更 |
| `0x18–0x1F` | 预留 | | | |

**Agent 段（M2 留号）**：`0x20 AGENT_BEGIN`、`0x21 AGENT_DELTA`、`0x22 AGENT_END`、`0x23 TOOL_EVENT`、`0x24 AGENT_DECISION`(C→S)、`0x25 AGENT_INTERRUPT`(C→S)。

### 3.4 seq 语义

| 方向 | 类型 | seq 含义 |
|---|---|---|
| C→S | `HANDSHAKE` | 0 |
| C→S | `MSG_SEND` | 客户端自增 requestSeq（用于匹配 `MSG_SEND_ACK`） |
| C→S | `ACK` | `ackSeq`：该会话已确认到的 serverSeq |
| C→S | `SYNC` | `fromSeq` |
| C→S | `PING`/`PONG` | 心跳序号，单调自增 |
| S→C | `HANDSHAKE_ACK` | 0（会话信息在 body） |
| S→C | `MSG_SEND_ACK` | 回显客户端 requestSeq |
| S→C | `MSG_PUSH` / `MSG_EVENT` | 该消息事件的 `serverSeq` |
| S→C | `SYNC_RESP` | 本批最后一条的 serverSeq |
| S→C | `ERROR` | 出错帧的 seq（无法确定时为 0） |
| 任意 | 瞬时帧 | 0（瞬时帧不占 serverSeq） |

### 3.5 body 字段

**`HANDSHAKE`**

```json
{
  "userId": "local",
  "deviceId": "web-1",
  "token": "",
  "clientVersion": "1.0.0",
  "conversations": [ { "id": "default", "lastAckSeq": 12 } ]
}
```

**`HANDSHAKE_ACK`**

```json
{
  "connId": "c-8f3a...",
  "serverTime": 1735689600000,
  "conversations": [ { "id": "default", "maxSeq": 20, "gapFrom": 1, "needSync": true } ]
}
```

`gapFrom` = 内存窗口起点 seq（窗口外的历史需走 SYNC 落盘读取）。`needSync = maxSeq > lastAckSeq`。

**`MSG_SEND`**

```json
{
  "conversationId": "default",
  "clientMsgId": "uuid-v4",
  "content": "hello",
  "contentType": "text"
}
```

**`MSG_SEND_ACK`**

```json
{
  "conversationId": "default",
  "clientMsgId": "uuid-v4",
  "serverSeq": 21,
  "msgId": "m-01J...",
  "serverTime": 1735689600123,
  "status": "ACCEPTED"
}
```

`status` ∈ `ACCEPTED`（新落库）、`DUPLICATE`（幂等回放，seq 不变）、`REJECTED`（校验失败，附 `reason`）。

**`MSG_PUSH` / `MSG_EVENT`**

body 即 `MessageEvent` 的 JSON 序列化（字段见 7.1）。

**`ACK`**

```json
{ "conversationId": "default" }
```

**`SYNC`**

```json
{ "conversationId": "default", "fromSeq": 13, "toSeq": 20, "limit": 200 }
```

`toSeq` 省略表示"到最新"。`limit` 上限由服务端裁剪（一期默认 200）。

**`SYNC_RESP`**

```json
{
  "conversationId": "default",
  "events": [ /* MessageEvent[]，按 serverSeq 升序 */ ],
  "fromSeq": 13,
  "toSeq": 20,
  "hasMore": false,
  "gapFrom": 1
}
```

`hasMore=true` 表示区间被 `limit` 截断，客户端应继续请求 `toSeq+1`。

**`GOAWAY`**：`{ "reason": "SHUTDOWN | DUPLICATE_LOGIN | PROTOCOL_ERROR | AUTH_FAILED", "message": "" }`

**`ERROR`**：`{ "code": "UNAUTHORIZED | FRAME_TOO_LARGE | BAD_FRAME | UNKNOWN_TYPE | RATE_LIMITED | INTERNAL", "message": "", "refSeq": 12 }`

---

## 4. Netty pipeline 与线程模型

### 4.1 pipeline

```
[HTTP 升级阶段]
HttpServerCodec
HttpObjectAggregator(65536)
WebSocketServerProtocolHandler("/im", null, true, maxFrameSize)

[WS 就绪后]
ImFrameDecoder          BinaryWebSocketFrame → ImFrame
ImFrameEncoder          ImFrame → BinaryWebSocketFrame
IdleStateHandler(readerIdle = heartbeat-seconds)
HeartbeatHandler        空闲 → PING；收 PONG 清零；连续 max-missed-pings 未响应 → close
HandshakeHandler        握手状态机：握手前拒绝业务帧；HandshakeComplete 事件触发补齐下发
ImDispatchHandler       按 type 分发；业务处理投递 imExecutor
```

要点：

- `ImFrameEncoder` **必须**放在 `ImFrameDecoder` 之后（更靠 tail）。outbound 事件从 tail 向 head 传播，这样 `ImFrame` 才先被编码。
- `IdleStateHandler` 放在 WS handler 之后，握手期间不计时。
- `HandshakeHandler` 监听 `WebSocketServerProtocolHandler.HandshakeComplete` 用户事件作为"连接就绪"信号。
- M4 扩展位：pipeline 最前面插 `ProtocolDetectHandler`，按首字节分流私有 TCP 帧与 HTTP upgrade（jaws 单端口自适应的简化版），`ImFrame*` 无需改动。

### 4.2 线程模型

| 线程 | 职责 | 禁忌 |
|---|---|---|
| Netty `EventLoopGroup`（boss 1 + worker N，独立于 Reactor Netty） | 握手、编解码、心跳、写出 | **绝不阻塞**：不碰磁盘、不调 Agent、不做业务计算 |
| `imExecutor`（**单线程**，命名 `babi-im-exec`） | seq 分配、幂等查重、落库、ACK 记账、SYNC 组装、广播决策 | 不做长耗时外部调用 |

**核心简化决策**：所有业务处理串行在单线程 `imExecutor`。

它一次解决四件事：

1. `serverSeq` 分配无竞争（会话内严格递增）。
2. 写盘顺序与 seq 顺序一致。
3. 下行写出顺序确定（同一 channel 只有一个线程在写）。
4. 无锁——一期不需要并发控制。

吞吐不够时（M4）可按 `conversationId` 哈希分片成 N 个 executor，保持"同一会话单线程"不变。

**为什么独立 EventLoopGroup**：原生 Netty `ServerBootstrap` 无法复用 Reactor Netty 的 EventLoop（`LoopResources` 不向外部暴露 EventLoop）。代价是多一组线程，本地优先场景可接受。收益是 IM 内核与 AI 链路故障隔离。

**回写唯一出口**：`OutboundDispatcher`。所有下行帧必须经它写出。`channel.writeAndFlush` 本身线程安全，但因为只有 `imExecutor` 一个线程在写同一 channel，**下行顺序天然保证**——这一条从 M0 就位，避免 M2 的 token 增量乱序。

**跨到 Reactor 世界（M2）**：订阅 `Flux` 必须在 `Schedulers.boundedElastic()` 上，**绝不 `subscribe` 在 EventLoop 里**；Reactor 侧事件回到 IM 时走 `OutboundDispatcher`。

### 4.3 启动与停机

- `ImServer` 实现 `SmartLifecycle`，随 Spring 上下文启动；`babi.im.enabled=false` 时不启动任何端口。
- 停机顺序：向所有连接发 `GOAWAY(SHUTDOWN)` → 等待在途帧写出 → `MessageStore.flush()` → 关闭 EventLoopGroup 与 `imExecutor`。`getPhase()` 取值需保证 **IM 早于 Web 服务器停止**（phase 越大越先停，Web server 的 phase 接近 `Integer.MAX_VALUE`，实施时以实测为准）。

---

## 5. 连接管理

### 5.1 Conn

```
Conn
├── connId        服务端生成，连接唯一标识
├── userId        身份（一期默认 "local"）
├── deviceId      设备标识（同一用户可多端）
├── channel       Netty Channel
├── handshakeAt   握手时间
└── state         HANDSHAKING / READY / CLOSING
```

`Conn` 通过 Channel attribute 挂载，避免额外 map 反查。

### 5.2 注册表

`ConnectionRegistry`（SPI）：

- 正向：`userId → deviceId → Conn`
- 反向：Channel attribute
- 提供：`register` / `unregister` / `find(userId, deviceId)` / `online(userId)` / `all()`

一期 `LocalConnectionRegistry` 用 `ConcurrentHashMap` 实现；跨进程时替换为 Redis / broker 实现。

### 5.3 握手与鉴权

1. WS 握手完成（`HandshakeComplete`）。
2. 客户端必须在首个业务帧发 `HANDSHAKE`；**握手前收到任何业务帧 → `ERROR(UNAUTHORIZED)` + 关闭**。
3. `Authenticator`（SPI）校验 token → 返回身份。一期 `StaticTokenAuthenticator`：`babi.im.auth-token` 为空则免鉴权（本地单机默认），非空则强制校验。
4. 注册 `Conn`，按 `conversations[]` 建立订阅。
5. 回 `HANDSHAKE_ACK`（connId、serverTime、各会话 `maxSeq` / `gapFrom` / `needSync`）。
6. `needSync=true` 且缺口在内存窗口内 → 立即补推；缺口落在窗口外 → 由客户端按 `gapFrom` 发起 `SYNC`。
7. 状态转 `READY`，开始接受业务帧。

**握手超时**：连接建立后 `handshake-timeout-seconds`（默认 10s）内未完成握手 → `GOAWAY(AUTH_FAILED)` + 关闭。

### 5.4 心跳

- `IdleStateHandler` readerIdle = `heartbeat-seconds`（默认 60s）；任何入站帧都算活跃。
- 空闲触发 → 服务端发 `PING`（瞬时帧，seq 自增）。
- 收到 `PONG` 或任何业务帧 → 未响应计数清零。
- 连续 `max-missed-pings`（默认 3）次无响应 → 判定死亡，`close()`。
- 客户端侧同样可主动 `PING`（双向支持，服务端回 `PONG`）。

### 5.5 重复登录与在线状态

- 同一 `userId + deviceId` 再次握手成功 → 旧连接发 `GOAWAY(DUPLICATE_LOGIN)` 并关闭，新连接生效。
- 同一 `userId` 不同 `deviceId` → 多端共存（多端同步是 IM 的基础能力，一期即支持）。
- 连接 `READY` / 断开时，向其订阅会话的其他连接广播 `PRESENCE`（瞬时帧）。一期 `PRESENCE` 只携带 `userId` / `deviceId` / `online`，不做隐身等策略。

### 5.6 会话订阅

`ConversationRegistry`（SPI）：`conversationId → Set<Conn>`。

- 一期：握手时按 `conversations[]` 声明订阅；不做成员校验（成员表二期由群管理提供）。
- 广播：遍历订阅集合逐个写。**语义严格限定为"在线订阅"，不是成员表**（留位 #4）。

---

## 6. 消息可靠机制

### 6.1 三层序

| 序 | 作用域 | 含义 | 一期 |
|---|---|---|---|
| `serverSeq` | per-conversation | 消息事件在会话内的全序，存储与补齐的唯一依据 | 实现 |
| `ackSeq` | per-conn per-conversation | 该连接已确认投递到的 serverSeq，**传输层** | 实现 |
| `readSeq` | per-user per-conversation | 该用户已读到的 serverSeq，**业务层** | 留位 |

三者命名与语义必须严格分离。ACK 帧只能表示"投递确认"，任何文档与代码注释都不得把 ACK 称作"已读"。

### 6.2 发送闭环

**设计支点：消息落库是唯一不变量，`MSG_PUSH` 只是"尽力通知"。** 消息一旦落库拿到 `serverSeq`，客户端无论断线多久都能通过 `SYNC` 补齐。这把"必须送达"降级为"可拉取"，省掉滑动窗口、离线队列、推送通道一整套复杂度。

1. C→S `MSG_SEND(conversationId, clientMsgId, content)`。
2. 服务端校验：连接 `READY`、会话已订阅、`contentType` 合法、body 不超限。
3. **幂等查重**：命中 `clientMsgId` → 不重复入库，直接回放原 `MSG_SEND_ACK(status=DUPLICATE, serverSeq 不变)`。
4. 未命中 → 分配 `serverSeq` → 构造 `MessageEvent(MSG_CREATED)` → 落库 → 内存窗口入队。
5. 回 `MSG_SEND_ACK(status=ACCEPTED)`——**"已持久化"的唯一凭据**。
6. 广播：向该会话所有在线订阅者发 `MSG_PUSH(seq)`，flags `NEED_ACK`。发送方自己也会收到（多端一致性）。
7. C→S `ACK(seq)`；服务端 `AckTracker` 清除 ≤ seq 的 pending，`ackSeq` 只前进不后退。
8. `PushGateway` 触发点：消息已落库且目标用户**无任何在线连接**时调用（一期 NoOp）。
9. 超时未 ACK → 重传（见 6.4）；仍失败则放弃，等客户端 `SYNC` 兜底。

**关键不变量**：

- `MSG_SEND_ACK` 丢失是安全的 → 客户端重发同 `clientMsgId`，服务端幂等回放同一条 ACK。
- `MSG_PUSH` 丢失是安全的 → 客户端凭 `lastAckSeq` / `SYNC` 补齐。

### 6.3 幂等

- 幂等键：`(conversationId, clientMsgId)`。
- 索引范围：内存窗口内（默认 1000 条 / 会话）。重启后从日志尾部重建该窗口。
- 客户端重试策略：未收到 `MSG_SEND_ACK` 时按指数退避重发同一 `clientMsgId`（客户端侧行为，服务端只需保证幂等）。
- 窗口外命中（极端长连接 + 超大窗口才会出现）：一期接受"落盘后未在窗口内"的重发会入库为新消息的极低概率风险；二期可加布隆过滤器或全量 `clientMsgId` 索引。

### 6.4 ACK 与重传

`AckTracker` 维护：`conn → conversationId → { ackSeq, pending: Map<serverSeq, Attempt> }`。

- pending 记录：首次下发时间、已重传次数、下次重传时间。
- 收到 `ACK(seq)`：清除 `pending` 中 ≤ seq 的条目，`ackSeq = max(ackSeq, seq)`。
- 重传：超过 `ack-timeout-ms`（默认 5000ms）未确认 → 重发 `MSG_PUSH`，flags `NEED_ACK | RETRANSMIT`，指数退避（5s / 10s / 20s），最多 `max-retries`（默认 3）次。
- 重传仍失败 → 放弃该条目（不再重传），交给客户端 `SYNC` 兜底。
- 扫描方式：单线程 `imExecutor` 内 1 秒周期扫描 pending 表（一期足够；M4 可换 `HashedWheelTimer`）。
- 连接断开 → 清理该 conn 的全部 pending（重连后由 `lastAckSeq` 重新计算缺口）。

### 6.5 断线补齐（SYNC）

触发时机：

- 重连握手时 `HANDSHAKE.conversations[].lastAckSeq` < 服务端 `maxSeq`（`needSync=true`）。
- 客户端收到 `MSG_PUSH` 的 seq > 本地 `lastSeq + 1`（出现空洞）。
- 客户端本地记录缺失（如本地缓存丢失）。

处理：

- 缺口在内存窗口内 → 服务端握手后直接补推。
- 缺口落在窗口外（`< gapFrom`）→ 客户端发 `SYNC(fromSeq, toSeq, limit)`，服务端从日志文件按序读取返回 `SYNC_RESP`。
- `hasMore=true` → 客户端继续请求 `toSeq+1`，直到追平。
- 客户端对已持有的 seq 幂等丢弃（按 `serverSeq` 去重）。

**不丢、不重、不乱序**由三点保证：serverSeq 单调连续、SYNC 按序返回、客户端按 seq 幂等。

### 6.6 慢消费者保护

- `WriteBufferWaterMark`（低 16 KiB / 高 64 KiB）。
- 下发前检查 `channel.isWritable()`：不可写 → **不发 `MSG_PUSH`**，仅在 `AckTracker` 记账为 pending。
- 服务端永不因某个慢连接阻塞或 OOM；pending 会在重传周期或客户端 `SYNC` 时重新尝试。
- 连接长期不可写（超过 `slow-consumer-timeout-seconds`，默认 120s）→ `GOAWAY(SLOW_CONSUMER)` + 关闭，由客户端重连 + SYNC 恢复。

### 6.7 瞬时帧

`flags.TRANSIENT` 的帧（`PING`/`PONG`/`PRESENCE`/`TYPING`/`READ_NOTIFY`）：

- 不落库、不占 `serverSeq`、不 ACK、不进 `AckTracker`、不参与 SYNC。
- seq 恒为 0。
- 写不出就丢弃，**不记账、不重试**。
- 丢帧不影响任何一致性。

---

## 7. 存储

### 7.1 消息事件模型

存储单元是**事件**而非消息快照（留位 #1）：

```
MessageEvent
├── serverSeq        会话内全序
├── msgId            消息唯一 id（服务端生成，ULID/UUID）
├── conversationId
├── eventType        MSG_CREATED | MSG_EDITED | MSG_REVOKED
├── refMsgId         EDITED / REVOKED 指向原消息；CREATED 为 null
├── clientMsgId      幂等键（仅 CREATED）
├── senderId         发送者用户 id
├── origin           USER | AGENT | SYSTEM
├── content          正文（REVOKED 为空）
├── contentType      text | markdown | image | file ...
└── serverTime       服务端时间戳（毫秒）
```

- `origin` 一期恒为 `USER`（`SYSTEM` 留给系统消息），M2 的 Agent 消息在同一 seq 流里以 `origin=AGENT` 落库——**AI 消息与用户消息共享同一套可靠投递机制**。
- 客户端渲染时按 `msgId` 把事件折叠成最终态（一期只有 CREATED，折叠结果即消息本身）。
- 二期新增 `MSG_EDITED` / `MSG_REVOKED` 时，`MessageStore` 接口与文件格式不变。

### 7.2 目录与文件格式

```
~/.babi/im/<conversationId>/
├── messages.jsonl      append-only，一行一个 MessageEvent JSON
└── meta.json           { conversationId, maxSeq, createdAt, windowSize }（可选，用于快速启动）
```

- **存储位置（已定）**：独立 `~/.babi/im/`，**不复用** `~/.babi/sessions/<sessionId>/events.jsonl`。IM 消息日志与 AI 会话事件日志职责不同，生命周期与保留策略也不同。M2 再决定是否桥接或双写。
- JSONL 人类可读，便于排查，与项目现有风格一致。
- `conversationId` 需做文件名安全化（非法字符替换），避免目录穿越。

### 7.3 MessageStore 接口（SPI）

| 方法 | 说明 |
|---|---|
| `append(MessageEvent event)` | 分配 serverSeq 并落库；幂等键命中时返回已有事件 |
| `maxSeq(conversationId)` | 当前最大 serverSeq |
| `range(conversationId, fromSeq, toSeq, limit)` | 按序读取区间（窗口内走内存，窗口外读文件） |
| `findByClientMsgId(conversationId, clientMsgId)` | 幂等查重 |
| `gapFrom(conversationId)` | 内存窗口起点 seq |
| `flush()` | 停机 / 定时刷盘 |

一期 `FileMessageStore`：单线程 `imExecutor` 内调用，**内部无并发**。跨进程时替换为分布式日志实现。

### 7.4 内存窗口与恢复

- 每会话保留尾部 `window-size`（默认 1000）条事件的环形缓冲 + `maxSeq` + `clientMsgId → serverSeq` 索引。
- **启动时只扫描各会话日志尾部**恢复窗口与 `maxSeq`，不加载全量日志。这与 `JsonFileSessionRepository` 启动全量加载的做法**刻意不同**：IM 消息量会远超对话轮次，全量加载会拖垮启动。
- `range()` 落在窗口外时按序读文件（一期顺序扫描，本地文件足够快；M4 可加 offset 索引）。

### 7.5 崩溃安全

- append 后 `flush`；`fsync` 可配（默认关，本地优先省 IO）。
- 未 fsync 的尾部丢失由客户端重发补齐——因为 `MSG_SEND_ACK` 在落库后才回，客户端未收到 ACK 会重发同 `clientMsgId`，闭环成立。
- 恢复时忽略无法解析的行（与现有会话日志的容错策略一致），但需记录告警。

---

## 8. SPI 清单与留位映射

| SPI | 一期实现 | 二期替换 | 对应留位 |
|---|---|---|---|
| `MessageStore` | `FileMessageStore`（append-only + 内存窗口） | 分布式日志 | #1、#6 |
| `ConnectionRegistry` | `LocalConnectionRegistry`（内存） | Redis / broker | #5、#6 |
| `ConversationRegistry` | `LocalConversationRegistry`（在线订阅） | 订阅表 + 持久成员表分离 | #4、#6 |
| `Authenticator` | `StaticTokenAuthenticator`（可免鉴权） | 账号体系（登录、token 签发、用户表） | #5 |
| `PushGateway` | `NoOpPushGateway` | 离线推送通道（APNs / FCM / 本地通知） | #6 |
| `AgentGateway` | **一期无实现** | `babi-spring` 提供实现（M2） | — |
| `AckTracker` | 内存 pending 表 + 1s 扫描 | 分布式 / 时间轮 | #2、#6 |

**跨进程约束**（一期即须遵守）：

- seq 分配不得藏在静态字段或单例里，必须经 `MessageStore`。
- 不假设"一个用户只在一个进程"：`userId → deviceId → Conn` 的映射语义要允许多进程各持一部分连接。
- 不假设"一个会话只在一个进程"：广播必须经 `ConversationRegistry` 抽象，不直接遍历本地 `Conn` 集合做跨进程假设。

---

## 9. 与现有 SSE / 事件总线 / Agent 的边界

### 9.1 M0 / M1 硬边界

| 维度 | 约定 |
|---|---|
| 编译依赖 | `babi-im` 不引用 `BabiService`、`ToolEventBus`、`ChatClient`、`PendingConfirmationRegistry`、`babi-spring` 的任何类 |
| 反向依赖 | `babi-spring` 的现有类**不依赖 im**；一期不改 `BabiAgentController` 及任何现有文件 |
| 行为影响 | `babi.im.enabled=false`（默认）时，服务行为与现在完全一致 |
| 会话标识 | **IM 的 `conversationId` 与 AI 的 `sessionId` 用同一字符串空间**（一期默认 `"default"`）。M2 时 `MessageEvent.content` 可直接作为 `BabiService.streamChat(message, sessionId, model)` 入参，零适配 |
| 线程边界 | IM EventLoop ≠ Reactor 调度器。M2 订阅 `Flux` 必须在 `Schedulers.boundedElastic()`；Reactor 侧事件回 IM 走 `OutboundDispatcher` 单出口 |

### 9.2 M2 接缝（本期只做设计确认，不实现）

- **事件 fan-out**：`ToolEventBus` 是按 `sessionId` filter 的 multicast `Flux`，M2 只需 IM 侧新增一个 `toolEventBus.subscribe(sessionId)` 订阅者，即可并行推给 SSE 与 IM，**无需改 `ToolEventBus`**。
- **已知风险（M2 前必须评估）**：`Sinks.many().multicast().onBackpressureBuffer(256, false)` 在多订阅者 / 慢消费者下 `tryEmitNext` 会静默返回 `FAIL_OVERFLOW` 丢事件。M2 前需决定加大缓冲还是改 per-session sink。
- **会话级互斥**：现由 controller 的 `activeSessions` 去重 + `babiService.registerSubscription` / `interrupt` 承担。M2 需引入 `TurnCoordinator`（按 `sessionId` 串行化一轮对话）与该语义对齐。
- **工具确认**：`PendingConfirmationRegistry` 按 sessionId 存、一次性消费。M2 用 `TOOL_EVENT`（携带 TOOL_CONFIRM）+ `AGENT_DECISION` 帧走 `babiService.resume(sessionId, decisions, model)`，**不改 registry**。
- **下行事件装配**：现有 `buildMergedStream` 是 controller 内的 chat 专属逻辑。M2 需要一个被 SSE 与 IM 共用的"下行事件装配"抽象——**M2 再抽，一期不动 controller**。

---

## 10. 配置

```yaml
babi:
  im:
    enabled: false                  # 默认关，一期不影响现有行为
    port: 7891                      # 已定：独立端口，不复用 8888
    path: /im                       # WebSocket 路径
    auth-token: ""                  # 空 = 免鉴权（本地单机）
    handshake-timeout-seconds: 10
    heartbeat-seconds: 60
    max-missed-pings: 3
    max-frame-bytes: 1048576
    worker-threads: 0               # 0 = 使用 Netty 默认（CPU 核数 × 2）
    store-dir: ~/.babi/im           # 已定：独立目录，不复用 ~/.babi/sessions
    store:
      window-size: 1000
      fsync: false
      sync-limit: 200
    ack:
      timeout-ms: 5000
      max-retries: 3
      scan-interval-ms: 1000
    slow-consumer-timeout-seconds: 120
```

属性类：`org.hongxi.babi.im.server.ImProperties`（`@ConfigurationProperties(prefix = "babi.im")`）。

---

## 11. 验收标准

### M0

- `babi.im.enabled=false` 时服务行为与现状**完全一致**（回归基线）。
- 启用后：前端可连接并握手成功，`HANDSHAKE_ACK` 返回 connId 与 serverTime。
- IM 视图落在 `babi-ui` 内，**不新增 UI 模块**（已定）。
- 空闲 60s 服务端自动 `PING`；连续 3 次无 `PONG` 连接被关闭。
- 两个连接互发文本消息实时到达。
- 同一 `userId + deviceId` 重复登录，旧连接收到 `GOAWAY(DUPLICATE_LOGIN)` 并断开。
- 同一 `userId` 不同 `deviceId` 多端共存，各端都收到消息。
- 未握手发送业务帧 → `ERROR(UNAUTHORIZED)` + 关闭。
- 停机时所有连接收到 `GOAWAY(SHUTDOWN)`，无异常堆栈。
- 连接数、当前 seq、pending 数指标可见。

### M1

- 同一 `clientMsgId` 重发（连续多次、间隔重发）**只产生一条**消息事件。
- 每会话 `serverSeq` 严格连续递增，无空洞、无重复。
- `ACK` 推进 `ackSeq`，pending 条目被回收。
- 杀连接后重连 `SYNC` 补齐：**不丢、不重、不乱序**（用自动化脚本灌 1000 条后断线验证）。
- 人为不读 socket 的慢消费者：不阻塞其他连接、不 OOM、服务端内存稳定；恢复读取后经 SYNC 追平。
- 服务端重启后：历史可补齐、`maxSeq` 正确、`clientMsgId` 幂等窗口生效。
- 撤销 ACK（模拟 ACK 丢失）后重传成功；重传 3 次后放弃，SYNC 仍能追平。
- `messages.jsonl` 可直接肉眼排查，单行损坏不影响启动。
- 消息事件里 `origin` / `eventType` / `refMsgId` 字段齐备（为二期编辑/撤回预留）。

---

## 12. 演进落位

| 后续能力 | 一期留位 | 改动点 |
|---|---|---|
| 消息撤回 / 编辑 | 事件日志模型（#1）、`MSG_EVENT` 帧 | 新增 `MSG_EDITED` / `MSG_REVOKED` 事件类型 + 客户端折叠逻辑；存储格式不变 |
| 已读回执 | 三层序分离（#2）、`READ` / `READ_NOTIFY` 帧留号 | 新增 `readSeq` 记账（per-user per-conversation）+ 广播 |
| typing / presence | `TRANSIENT` flag（#3）、`TYPING` / `PRESENCE` 帧留号 | 只加 handler，不进存储与可靠链路 |
| 账号体系 | `Authenticator` SPI（#5）、`userId` 一等建模、`0x30–0x3F` 留号 | 替换 `Authenticator` + 用户表 + token 签发；连接与消息模型不变 |
| 好友 / 群管理 | 成员与订阅分离（#4）、`0x30–0x3F` 留号 | 新增持久成员表；`ConversationRegistry` 语义不变 |
| 离线推送 | `PushGateway` SPI（#6）、触发点已就位 | 实现 gateway（APNs / FCM / 本地通知） |
| 跨进程 / 集群 | 六 SPI 接口化（#6）、`0x40–0x4F` 留号 | 替换为分布式实现；`imExecutor` 分片 |
| Agent 接入（M2） | `AgentGateway` SPI、`origin` 字段、`0x20–0x2F` 留号 | `babi-spring` 提供实现；AI 消息以 `origin=AGENT` 进同一 seq 流 |
| 私有 TCP 协议（M4） | `ImFrame` 不含长度字段、pipeline 前置检测位 | 插 `ProtocolDetectHandler` + `LengthFieldBasedFrameDecoder`；编解码复用 |
| 媒体消息 | `contentType` 字段 | 新增类型 + 上传/下载通道 + `max-frame-bytes` 调整 |
| 消息搜索 | append-only JSONL + 事件模型 | 加索引（本地可先用 SQLite / Lucene） |
| 前端视图 | 统一在 `babi-ui`，不新增 UI 模块 | 成员 / 未读 / typing 等语义都在同一 UI 内扩展 |

---

## 附：已定决策

| # | 决策 | 结论 | 理由 |
|---|---|---|---|
| 1 | 端口 | **独立 `7891`**，不复用 `8888` | 故障隔离、改动面最小；不必接管 Reactor Netty 路由 |
| 2 | body 编码 | **JSON 起步**（Jackson 3） | 与项目现有风格一致；帧头不绑定编码，M4 换 protobuf 不动头与帧类型表 |
| 3 | 存储位置 | **独立 `~/.babi/im/`** | 与 `~/.babi/sessions/` 职责分离，生命周期与保留策略不同 |
| 4 | 前端 | **始终统一在 `babi-ui`，不新增 UI 模块** | 双主线共用一个前端工程；成员 / 未读 / typing 等语义都在同一 UI 内扩展 |

四项基础决策已全部确定，方案无待决项，可按 M0 开工。
