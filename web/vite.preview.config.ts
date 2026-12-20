import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath, URL } from 'node:url'

export default defineConfig({
  plugins: [vue()],
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
    },
  },
  build: {
    outDir: 'preview-dist',
    emptyOutDir: true,
    rollupOptions: {
      input: { preview: fileURLToPath(new URL('./preview/memory-preview.html', import.meta.url)) },
    },
  },
})
