import { defineConfig } from 'vitest/config'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

// 与 vite.config.ts 保持一致（vitest 复用同一份插件与别名），
// 另加 test 段。environment 用 happy-dom：比 jsdom 轻得多，
// 本项目的测试只需要 DOM 事件与基本布局 API。
export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  },
  test: {
    environment: 'happy-dom',
    // 按浏览器的模块互操作加载真实校验器，避免 CommonJS default 导致必填校验假通过。
    server: { deps: { inline: [/element-plus/, /async-validator/] } },
    setupFiles: ['src/testSetup.ts'],
    include: ['src/**/*.test.ts']
  }
})
