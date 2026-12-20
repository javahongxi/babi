<script setup lang="ts">
import { computed } from 'vue'
import type { PendingConfirm } from '../types/chat'
import { useConfirmPrefs } from '../composables/useConfirmPrefs'

const props = defineProps<{
  confirms: PendingConfirm[]
}>()

const emit = defineEmits<{
  submit: []
}>()

const confirmPrefs = useConfirmPrefs()

const title = computed(() =>
  props.confirms.length > 1
    ? `Agent 请求执行 ${props.confirms.length} 个敏感操作`
    : 'Agent 请求执行敏感操作',
)

// 友好展示工具入参（后端下发的是 JSON 字符串）
function formatInput(c: PendingConfirm): string {
  if (!c.toolInput) return ''
  try {
    return JSON.stringify(JSON.parse(c.toolInput), null, 2)
  } catch {
    return c.toolInput
  }
}

function setChoice(c: PendingConfirm, allowed: boolean) {
  c.allowed = allowed
  if (allowed) c.message = undefined
}

function decideAll(allowed: boolean) {
  for (const c of props.confirms) setChoice(c, allowed)
}

const allAllowed = computed(() => props.confirms.every((c) => c.allowed === true))
</script>

<template>
  <div v-if="confirms.length" class="confirm-overlay" role="dialog" aria-modal="true">
    <div class="confirm-card">
      <div class="confirm-head">
        <span class="confirm-icon">🔐</span>
        <div>
          <div class="confirm-title">{{ title }}</div>
          <div class="confirm-sub">以下操作需要你确认后才会执行</div>
        </div>
      </div>

      <div class="confirm-list">
        <div v-for="c in confirms" :key="c.confirmKey" class="confirm-item">
          <div class="item-head">
            <code class="tool-name">{{ c.tool }}</code>
            <div class="choice">
              <button
                class="chip allow"
                :class="{ on: c.allowed === true }"
                @click="setChoice(c, true)"
              >允许</button>
              <button
                class="chip deny"
                :class="{ on: c.allowed === false }"
                @click="setChoice(c, false)"
              >拒绝</button>
            </div>
          </div>
          <pre v-if="formatInput(c)" class="tool-input">{{ formatInput(c) }}</pre>
          <input
            v-if="c.allowed === false"
            v-model="c.message"
            class="deny-reason"
            type="text"
            placeholder="拒绝理由（可选，会告知模型）"
          />
        </div>
      </div>

      <div class="confirm-foot">
        <div class="quick">
          <label class="auto-check">
            <input
              type="checkbox"
              :checked="confirmPrefs.autoConfirm.value"
              @change="confirmPrefs.setAutoConfirm(($event.target as HTMLInputElement).checked)"
            />
            <span>以后自动允许，不再提示</span>
          </label>
          <button class="link-btn" @click="decideAll(true)">全部允许</button>
          <button class="link-btn" @click="decideAll(false)">全部拒绝</button>
        </div>
        <button class="submit-btn" @click="emit('submit')">
          {{ allAllowed ? '允许并继续' : '提交决策' }}
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.confirm-overlay {
  position: fixed; inset: 0; z-index: 1000;
  background: rgba(0, 0, 0, 0.45);
  display: flex; align-items: center; justify-content: center;
  padding: 20px;
}
.confirm-card {
  width: 100%; max-width: 560px; max-height: 80vh; overflow-y: auto;
  background: var(--bg); color: var(--text);
  border: 1px solid var(--border); border-radius: 12px;
  box-shadow: 0 12px 48px rgba(0, 0, 0, 0.28);
  display: flex; flex-direction: column;
}
.confirm-head { display: flex; gap: 12px; align-items: center; padding: 18px 20px 12px; }
.confirm-icon { font-size: 24px; }
.confirm-title { font-size: 16px; font-weight: 600; }
.confirm-sub { font-size: 13px; color: var(--text-muted); margin-top: 2px; }
.confirm-list { padding: 4px 20px; display: flex; flex-direction: column; gap: 12px; }
.confirm-item {
  border: 1px solid var(--border); border-radius: 8px; padding: 12px;
  background: var(--msg-agent-bg, var(--bg));
}
.item-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.tool-name {
  font-family: var(--mono); font-size: 13px; font-weight: 600;
  background: var(--code-bg); padding: 2px 8px; border-radius: 4px; color: var(--accent);
}
.choice { display: flex; gap: 6px; }
.chip {
  border: 1px solid var(--border); background: transparent; color: var(--text-muted);
  padding: 4px 14px; border-radius: 6px; cursor: pointer; font-size: 13px;
}
.chip.allow.on { background: #34a853; border-color: #34a853; color: #fff; }
.chip.deny.on { background: #ea4335; border-color: #ea4335; color: #fff; }
.tool-input {
  margin: 10px 0 0; background: var(--code-bg); border-radius: 6px; padding: 10px;
  font-family: var(--mono); font-size: 12px; line-height: 1.5; white-space: pre-wrap;
  word-break: break-word; max-height: 200px; overflow-y: auto;
}
.deny-reason {
  margin-top: 10px; width: 100%; box-sizing: border-box;
  border: 1px solid var(--border); border-radius: 6px; padding: 8px 10px;
  background: var(--bg); color: var(--text); font-size: 13px; outline: none;
}
.deny-reason:focus { border-color: var(--accent); }
.confirm-foot {
  display: flex; align-items: center; justify-content: space-between;
  padding: 14px 20px 18px; border-top: 1px solid var(--border); margin-top: 12px;
}
.quick { display: flex; gap: 14px; align-items: center; }
.auto-check {
  display: flex; align-items: center; gap: 6px;
  font-size: 13px; color: var(--text-muted); cursor: pointer; user-select: none;
}
.auto-check input { cursor: pointer; }
.link-btn {
  background: none; border: none; color: var(--text-muted); cursor: pointer;
  font-size: 13px; padding: 0; text-decoration: underline;
}
.link-btn:hover { color: var(--text); }
.submit-btn {
  background: var(--accent); color: #fff; border: none; border-radius: 8px;
  padding: 9px 22px; font-size: 14px; cursor: pointer;
}
.submit-btn:hover { opacity: 0.9; }
</style>
