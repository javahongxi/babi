<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { useChat } from './composables/useChat'
import { useSpeech } from './composables/useSpeech'
import { useWorkspace } from './composables/useWorkspace'
import { useTheme } from './composables/useTheme'
import { useConnection } from './composables/useConnection'
import { useConfirmPrefs } from './composables/useConfirmPrefs'

import AppHeader from './components/AppHeader.vue'
import SessionBar from './components/SessionBar.vue'
import ChatPanel from './components/ChatPanel.vue'
import InputArea from './components/InputArea.vue'
import Sidebar from './components/Sidebar.vue'
import FilePreview from './components/FilePreview.vue'
import Lightbox from './components/Lightbox.vue'
import ConfirmDialog from './components/ConfirmDialog.vue'
import ImChatView from './components/ImChatView.vue'

const chat = useChat()
const speech = useSpeech()
const workspace = useWorkspace()
const conn = useConnection()
const confirmPrefs = useConfirmPrefs()
const { theme, init: initTheme, toggle: toggleTheme } = useTheme()

// IM 聊天视图用 hash 开关：#im 进入 IM 聊天，其余保持对话视图
const showIm = ref(window.location.hash === '#im')

function openIm() {
  window.location.hash = '#im'
}

function closeIm() {
  window.location.hash = ''
}

function onHashChange() {
  showIm.value = window.location.hash === '#im'
}

async function toggleRecording() {
  if (speech.recording.value) {
    await speech.stopRecording()
  } else {
    await speech.startRecording()
  }
}

// 识别完成后自动作为一条消息发送（手动停止与超时自动停止都走这里）
watch(speech.lastTranscript, (transcript) => {
  if (transcript?.text) chat.sendMessage(transcript.text)
})

onMounted(async () => {
  initTheme()
  conn.init()
  window.addEventListener('hashchange', onHashChange)
  await chat.loadConfig()
  await workspace.loadTree()
})

onUnmounted(() => {
  conn.stop()
  window.removeEventListener('hashchange', onHashChange)
})
</script>

<template>
  <ImChatView v-if="showIm" @close="closeIm" />
  <div v-else class="app">
    <Transition name="banner">
      <div v-if="conn.isOffline.value" class="offline-banner" role="alert">
        ⚠️ {{ conn.message.value }}
      </div>
    </Transition>
    <AppHeader
      :badge="chat.badge.value"
      :models="chat.models.value"
      :selected-model="chat.selectedModel.value"
      :theme="theme"
      :speech-available="speech.available.value"
      :auto-speak="speech.autoSpeak.value"
      :auto-confirm="confirmPrefs.autoConfirm.value"
      @update:selected-model="(m) => (chat.selectedModel.value = m)"
      @toggle-theme="toggleTheme"
      @toggle-speak="speech.toggleAutoSpeak"
      @toggle-confirm="confirmPrefs.toggleAutoConfirm"
      @open-im="openIm"
    />
    <SessionBar
      v-model:session-id="chat.sessionId.value"
      @clear-chat="chat.clearChat()"
      @clear-memory="chat.clearMemory()"
    />
    <div class="main-content">
      <Sidebar
        :nodes="workspace.treeItems.value"
        :visible="workspace.sidebarVisible.value"
        @open-file="workspace.openFile"
        @toggle-dir="workspace.toggleDir"
        @refresh="workspace.refresh"
        @close="workspace.toggleSidebar()"
      />
      <div class="content-area">
        <ChatPanel
          :messages="chat.messages.value"
          :is-streaming="chat.isStreaming.value"
          :streaming-started="chat.streamingStarted.value"
        />
        <InputArea
          :is-streaming="chat.isStreaming.value"
          :speech-available="speech.available.value"
          :recording="speech.recording.value"
          :transcribing="speech.transcribing.value"
          :speech-error="speech.error.value"
          @send="chat.sendMessage"
          @interrupt="chat.interrupt"
          @voice="toggleRecording"
        />
      </div>
      <FilePreview
        :file="workspace.previewFile.value"
        :filename="workspace.previewFilename.value"
        :path="workspace.previewPath.value"
        :open="workspace.previewOpen.value"
        @close="workspace.closePreview()"
      />
    </div>

    <!-- Floating button to reopen the sidebar when collapsed -->
    <button
      v-if="!workspace.sidebarVisible.value"
      class="sidebar-toggle"
      @click="workspace.toggleSidebar()"
      title="展开侧边栏"
    >☰</button>

    <Lightbox />

    <ConfirmDialog
      v-if="chat.confirmDialogVisible.value"
      :confirms="chat.pendingConfirms.value"
      @submit="chat.submitConfirms"
    />
  </div>
</template>

<style>
.app { height: 100vh; display: flex; flex-direction: column; overflow: hidden; background: var(--bg); }
.offline-banner {
  background: #ea4335; color: #fff; text-align: center;
  padding: 8px 16px; font-size: 14px; z-index: 200;
}
.banner-enter-active, .banner-leave-active { transition: all 0.25s ease; }
.banner-enter-from, .banner-leave-to { opacity: 0; transform: translateY(-100%); }
.main-content { flex: 1; display: flex; overflow: hidden; }
.content-area { flex: 1; display: flex; flex-direction: column; min-width: 0; }
.sidebar-toggle {
  position: fixed; left: 8px; bottom: 60px; z-index: 100;
  background: var(--accent); color: #fff; border: none; border-radius: 50%;
  width: 36px; height: 36px; font-size: 18px; cursor: pointer;
  box-shadow: 0 2px 8px rgba(0,0,0,0.2);
  display: flex; align-items: center; justify-content: center;
}
</style>
