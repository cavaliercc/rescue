/// <reference types="vitest/config" />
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
  build: {
    rollupOptions: {
      output: {
        // 第三方库单独成包：它们很少变，重新部署后浏览器只用下载改过的业务代码
        manualChunks(id) {
          if (/node_modules\/(element-plus|@element-plus|@floating-ui|dayjs|lodash|lodash-es|async-validator|@vueuse)\//.test(id)) return 'element-plus'
          if (/node_modules\/(vue|@vue|vue-router|pinia|vue-demi)\//.test(id)) return 'vue'
        },
      },
    },
  },
  test: {
    testTimeout: 15_000, // 整页测试平时 1～2 秒，机器忙时会超过默认的 5 秒
    environment: 'happy-dom',
    include: ['src/**/*.test.ts'],
    setupFiles: ['src/test/setup.ts'],
    // 不经过 Vite 的话，Node 按 CommonJS 加载 async-validator，表单校验会悄悄变成「永远通过」
    server: { deps: { inline: ['element-plus', 'async-validator'] } },
    // 测试不发真实请求，也不读 .env 里的密钥
    env: { VITE_API_BASE_URL: '', VITE_AMAP_KEY: 'test-js-key', VITE_AMAP_SERVICE_KEY: 'test-key' },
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
