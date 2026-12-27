import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vite'

// https://vite.dev/config/
export default defineConfig({
  plugins: [vue()],

  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: 'http://localhost:8888',
        changeOrigin: true,
      },
      // IM 内核（babi-im）的 Netty WebSocket，路径与 babi.im.path 保持一致
      '/im': {
        target: 'ws://localhost:7891',
        ws: true,
        changeOrigin: true,
      },
    },
  },

  build: {
    // 输出到 babi-ui/dist/（已被 .gitignore 忽略），可部署到任意静态服务器
    outDir: 'dist',
    emptyOutDir: true,
  },
})
