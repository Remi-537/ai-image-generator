import vue from '@vitejs/plugin-vue'
import { defineConfig } from 'vite'

const api = { '/api': 'http://127.0.0.1:8080' }

export default defineConfig({
  server: { proxy: api },
  preview: { proxy: api },
  plugins: [vue()],
})
