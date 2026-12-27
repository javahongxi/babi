<script setup lang="ts">
import type { ModelInfo } from '../types/chat'
import ModelDropdown from './ModelDropdown.vue'

defineProps<{
  badge?: string
  models: ModelInfo[]
  selectedModel: string
  theme: 'light' | 'dark'
  speechAvailable?: boolean
  autoSpeak?: boolean
  autoConfirm?: boolean
}>()

defineEmits<{
  'update:selectedModel': [model: string]
  'toggle-theme': []
  'toggle-speak': []
  'toggle-confirm': []
  'open-im': []
}>()
</script>

<template>
  <header class="app-header">
    <div class="header-inner">
      <h1>Babi Agent</h1>
      <span v-if="badge" class="badge">{{ badge }}</span>
      <ModelDropdown
        :models="models"
        :model-value="selectedModel"
        @update:model-value="(m) => $emit('update:selectedModel', m)"
      />
      <!-- IM 入口：微信风格的双气泡（后大前小、各带尾巴与两点眼睛），置于 GitHub 图标之前 -->
      <button class="im-toggle" title="打开 IM 聊天" @click="$emit('open-im')">
        <svg viewBox="0 0 24 24" width="22" height="22">
          <ellipse cx="9.2" cy="9" rx="7.2" ry="5.9" fill="currentColor" />
          <path d="M4.6 12.8 3 16.6l4.2-2z" fill="currentColor" />
          <circle class="im-eye" cx="6.5" cy="8.4" r="1.05" />
          <circle class="im-eye" cx="11.9" cy="8.4" r="1.05" />
          <ellipse class="im-front" cx="16" cy="14.6" rx="5.6" ry="4.6" />
          <path d="M20.2 16.6 21.2 20.8l-3.8-2z" fill="currentColor" />
          <circle class="im-eye" cx="13.6" cy="14" r="0.95" />
          <circle class="im-eye" cx="18.4" cy="14" r="0.95" />
        </svg>
      </button>
      <a class="github-link" href="https://github.com/javahongxi/babi" target="_blank">
        <svg viewBox="0 0 16 16" width="18" height="18">
          <path fill="currentColor" d="M8 0C3.58 0 0 3.58 0 8c0 3.54 2.29 6.53 5.47 7.59.4.07.55-.17.55-.38 0-.19-.01-.82-.01-1.49-2.01.37-2.53-.49-2.69-.94-.09-.23-.48-.94-.82-1.13-.28-.15-.68-.52-.01-.53.63-.01 1.08.58 1.23.82.72 1.21 1.87.87 2.33.66.07-.52.28-.87.51-1.07-1.78-.2-3.64-.89-3.64-3.95 0-.87.31-1.59.82-2.15-.08-.2-.36-1.02.08-2.12 0 0 .67-.21 2.2.82.64-.18 1.32-.27 2-.27.68 0 1.36.09 2 .27 1.53-1.04 2.2-.82 2.2-.82.44 1.1.16 1.92.08 2.12.51.56.82 1.27.82 2.15 0 3.07-1.87 3.75-3.65 3.95.29.25.54.73.54 1.48 0 1.07-.01 1.93-.01 2.2 0 .21.15.46.55.38A8.013 8.013 0 0016 8c0-4.42-3.58-8-8-8z"/>
        </svg>
      </a>
      <!-- 自动朗读开关：参照千问，喇叭线条图标置于右上角 -->
      <button
        v-if="speechAvailable"
        class="speak-toggle"
        :class="{ on: autoSpeak }"
        :title="autoSpeak ? '关闭自动朗读' : '开启自动朗读'"
        @click="$emit('toggle-speak')"
      >
        <svg v-if="autoSpeak" viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
          <polygon points="11 5 6 9 2 9 2 15 6 15 11 19 11 5"/>
          <path d="M15.54 8.46a5 5 0 0 1 0 7.07"/>
          <path d="M19.07 4.93a10 10 0 0 1 0 14.14"/>
        </svg>
        <svg v-else viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
          <polygon points="11 5 6 9 2 9 2 15 6 15 11 19 11 5"/>
          <line x1="23" y1="9" x2="17" y2="15"/>
          <line x1="17" y1="9" x2="23" y2="15"/>
        </svg>
      </button>
      <!-- 自动允许开关：全局开启后敏感工具不再弹窗，仅在开启时提供反向关闭入口 -->
      <button
        v-if="autoConfirm"
        class="confirm-toggle on"
        title="工具确认已全局自动允许，点击关闭"
        @click="$emit('toggle-confirm')"
      >
        <svg viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
          <path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"/>
          <path d="M9 12l2 2 4-4"/>
        </svg>
      </button>
      <button class="theme-toggle" :title="theme === 'dark' ? '切换为白天模式' : '切换为黑夜模式'" @click="$emit('toggle-theme')">
        <!-- 与语音图标同风格的线条图标：黑夜显示太阳，白天显示月亮 -->
        <svg v-if="theme === 'dark'" viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
          <circle cx="12" cy="12" r="5"/>
          <line x1="12" y1="1" x2="12" y2="3"/>
          <line x1="12" y1="21" x2="12" y2="23"/>
          <line x1="4.22" y1="4.22" x2="5.64" y2="5.64"/>
          <line x1="18.36" y1="18.36" x2="19.78" y2="19.78"/>
          <line x1="1" y1="12" x2="3" y2="12"/>
          <line x1="21" y1="12" x2="23" y2="12"/>
          <line x1="4.22" y1="19.78" x2="5.64" y2="18.36"/>
          <line x1="18.36" y1="5.64" x2="19.78" y2="4.22"/>
        </svg>
        <svg v-else viewBox="0 0 24 24" width="20" height="20" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
          <path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z"/>
        </svg>
      </button>
    </div>
  </header>
</template>

<style scoped>
.app-header { background: var(--header-bg); color: #fff; padding: 12px 24px; }
.header-inner { max-width: 1100px; margin: 0 auto; display: flex; align-items: center; gap: 12px; }
.header-inner h1 { font-size: 18px; font-weight: 600; margin: 0; }
.badge { background: rgba(255,255,255,0.18); color: #eee; font-size: 12px; padding: 2px 8px; border-radius: 10px; }
.im-toggle { background: none; border: none; padding: 4px; cursor: pointer; color: #fff; opacity: 0.8; display: flex; align-items: center; margin-left: auto; }
.im-toggle:hover { opacity: 1; }
/* 眼睛与前气泡描边用头部底色：在纯色头部上等价于"挖空" */
.im-toggle .im-eye { fill: var(--header-bg); }
.im-toggle .im-front { fill: currentColor; stroke: var(--header-bg); stroke-width: 1.4; }
/* display:flex 去掉内联 svg 的基线对齐（会带一段下行留白），否则图标视觉上偏高 */
.github-link { color: #fff; opacity: 0.8; padding: 4px; display: flex; align-items: center; }
.github-link:hover { opacity: 1; }
.speak-toggle { background: none; border: none; padding: 4px; cursor: pointer; color: #fff; opacity: 0.7; display: flex; align-items: center; }
.speak-toggle:hover { opacity: 1; }
.speak-toggle.on { opacity: 1; color: #fff; }
.confirm-toggle { background: none; border: none; padding: 4px; cursor: pointer; color: #fff; opacity: 0.7; display: flex; align-items: center; }
.confirm-toggle:hover { opacity: 1; }
.confirm-toggle.on { opacity: 1; color: #34a853; }
.theme-toggle { background: none; border: none; padding: 4px; cursor: pointer; color: #fff; opacity: 0.7; display: flex; align-items: center; }
.theme-toggle:hover { opacity: 1; }
</style>
