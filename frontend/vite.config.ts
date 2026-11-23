import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { resolve } from 'path'

export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': resolve(__dirname, 'src'),
    },
  },
  server: {
    port: 5173,
    allowedHosts: ['rescue.289111.xyz'],
    proxy: {
      '/api': {
        // 后端固定在 8080（docker-compose 与 CLAUDE.md 都是这个口），8081 上没有服务
        target: 'http://localhost:8080',
        changeOrigin: true,
      },
    },
  },
})
