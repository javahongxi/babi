// IM 帧编解码与协议常量。
//
// 线格式与 babi-im 的 ImFrameCodec 严格对齐：16 字节大端头 + UTF-8 JSON body。
// 帧本身**不含** body 长度字段——长度边界由 WebSocket binary frame 提供。
//
//   magic(2) 0x4241 "BA" | version(1) 0x01 | type(1)
//   flags(1) | reserved(3) 填 0
//   seq(8)
//   body(UTF-8 JSON)

export const MAGIC = 0x4241
export const VERSION = 1
export const HEADER_BYTES = 16

/** 帧类型码，与 ImFrameType 一一对应。 */
export const FrameType = {
  // 0x01–0x0F 连接 / 传输
  HANDSHAKE: 0x01,
  HANDSHAKE_ACK: 0x02,
  PING: 0x03,
  PONG: 0x04,
  GOAWAY: 0x05,
  ACK: 0x06,
  SYNC: 0x07,
  SYNC_RESP: 0x08,
  ERROR: 0x09,
  // 0x10–0x1F 消息
  MSG_SEND: 0x10,
  MSG_SEND_ACK: 0x11,
  MSG_PUSH: 0x12,
  PRESENCE: 0x17,
  // 0x20–0x2F Agent
  AGENT_BEGIN: 0x20,
  AGENT_DELTA: 0x21,
  AGENT_END: 0x22,
  TOOL_EVENT: 0x23,
  AGENT_DECISION: 0x24,
  AGENT_INTERRUPT: 0x25,
} as const

/** 帧头 flags 位，与 ImFlags 一致。 */
export const FrameFlag = {
  /** 接收方必须回 ACK（可靠帧）。 */
  NEED_ACK: 0x01,
  /** 重传帧，接收方仍按 seq 幂等处理。 */
  RETRANSMIT: 0x02,
  /** 瞬时帧：不落库、不占 serverSeq、不 ACK、丢失不补。 */
  TRANSIENT: 0x04,
} as const

const TYPE_NAMES = new Map<number, string>()
for (const [name, code] of Object.entries(FrameType)) {
  TYPE_NAMES.set(code, name)
}

export function typeName(type: number): string {
  return TYPE_NAMES.get(type) ?? `UNKNOWN(0x${type.toString(16)})`
}

export function hasFlag(flags: number, flag: number): boolean {
  return (flags & flag) !== 0
}

export function flagNames(flags: number): string[] {
  const names: string[] = []
  if (hasFlag(flags, FrameFlag.NEED_ACK)) names.push('NEED_ACK')
  if (hasFlag(flags, FrameFlag.RETRANSMIT)) names.push('RETRANSMIT')
  if (hasFlag(flags, FrameFlag.TRANSIENT)) names.push('TRANSIENT')
  return names
}

export interface ImFrame {
  type: number
  flags: number
  seq: number
  body: string
}

const textEncoder = new TextEncoder()
const textDecoder = new TextDecoder()

const TWO_POW_32 = 4294967296

// seq 是 64 位无符号整数；拆成两个 32 位读写，避免依赖 BigInt。
function readSeq(view: DataView): number {
  return view.getUint32(8) * TWO_POW_32 + view.getUint32(12)
}

function writeSeq(view: DataView, seq: number): void {
  const safe = Number.isFinite(seq) && seq > 0 ? Math.floor(seq) : 0
  view.setUint32(8, Math.floor(safe / TWO_POW_32))
  view.setUint32(12, safe % TWO_POW_32)
}

export function encodeFrame(type: number, flags: number, seq: number, body?: unknown): ArrayBuffer {
  const text =
    body === undefined || body === null ? '' : typeof body === 'string' ? body : JSON.stringify(body)
  const payload = textEncoder.encode(text)
  const buffer = new ArrayBuffer(HEADER_BYTES + payload.byteLength)
  const view = new DataView(buffer)
  view.setUint16(0, MAGIC)
  view.setUint8(2, VERSION)
  view.setUint8(3, type)
  view.setUint8(4, flags)
  view.setUint8(5, 0)
  view.setUint8(6, 0)
  view.setUint8(7, 0)
  writeSeq(view, seq)
  new Uint8Array(buffer, HEADER_BYTES).set(payload)
  return buffer
}

export function decodeFrame(buffer: ArrayBuffer): ImFrame {
  if (buffer.byteLength < HEADER_BYTES) {
    throw new Error(`帧长度不足：${buffer.byteLength} 字节`)
  }
  const view = new DataView(buffer)
  const magic = view.getUint16(0)
  if (magic !== MAGIC) {
    throw new Error(`magic 不匹配：0x${magic.toString(16)}`)
  }
  const version = view.getUint8(2)
  if (version !== VERSION) {
    throw new Error(`不支持的帧版本：${version}`)
  }
  const body = textDecoder.decode(new Uint8Array(buffer, HEADER_BYTES))
  return { type: view.getUint8(3), flags: view.getUint8(4), seq: readSeq(view), body }
}

export function parseBody<T>(frame: ImFrame): T | null {
  if (!frame.body) return null
  try {
    return JSON.parse(frame.body) as T
  } catch {
    return null
  }
}
