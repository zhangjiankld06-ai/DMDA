import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// Vite 配置
// proxy 是前端学习的重要概念：开发阶段把 /api 开头的请求转发到后端 8080，
// 避免浏览器跨域(CORS)问题 —— 上线后由 Nginx 承担同样的角色
export default defineConfig({
  plugins: [react()],
  build: {
    rollupOptions: { input: { app: 'index.html', pilot: 'pilot.html' } },
  },
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: 'http://127.0.0.1:8080',
        changeOrigin: true,
      },
    },
  },
});
