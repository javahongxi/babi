import { ref, readonly } from 'vue'

// 全局（跨会话、跨刷新）持久：命中后所有 requiresConfirmation 工具自动放行，不再弹窗。
const AUTO_CONFIRM_KEY = 'babi.autoConfirm'

// 模块级 ref：多处 useConfirmPrefs() 共享同一份状态，与 useSpeech 的 autoSpeak 同构。
const autoConfirm = ref(localStorage.getItem(AUTO_CONFIRM_KEY) === '1')

export function useConfirmPrefs() {
  function setAutoConfirm(value: boolean) {
    autoConfirm.value = value
    localStorage.setItem(AUTO_CONFIRM_KEY, value ? '1' : '0')
  }

  function toggleAutoConfirm() {
    setAutoConfirm(!autoConfirm.value)
  }

  return {
    autoConfirm: readonly(autoConfirm),
    setAutoConfirm,
    toggleAutoConfirm,
  }
}
