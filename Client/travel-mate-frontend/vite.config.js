import { fileURLToPath, URL } from 'node:url'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],

  server: {
    fs: { allow: [fileURLToPath(new URL('../..', import.meta.url))] },
    proxy: {
      '/api': {
        target: process.env.VITE_PROXY_API_TARGET || 'http://127.0.0.1:8080',
        changeOrigin: true,
        // 502의 원인을 서버 실행 기록(turnId)에서 찾을 수 있게 시각과 요청 ID만 남긴다.
        configure: (proxy) =>
          proxy.on('error', (_failure, request) =>
            console.error(
              `[proxy] 응답을 받지 못함 time=${new Date().toISOString()} requestId=${request?.headers['idempotency-key'] ?? '없음'}`,
            ),
          ),
      },
    },
  },
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url)),
      '@lili': fileURLToPath(new URL('../../Resouces/Images/LiLi', import.meta.url)),
    },
  },
})
