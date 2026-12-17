import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// 開發時 /api 與 /ws 代理到後端（localhost:8084）；compose 內由 nginx 代理。
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5174,
    proxy: {
      '/api': 'http://localhost:8084',
      '/ws': { target: 'ws://localhost:8084', ws: true },
    },
  },
})
