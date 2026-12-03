// 构建工具读取 TSX 和本地 Tailwind 样式。开发服务器不代理受控写请求。
import { defineConfig } from 'vitest/config'
import react from '@vitejs/plugin-react'
import tailwind from '@tailwindcss/vite'
export default defineConfig({
  plugins: [react(), tailwind()],
  test: { environment: 'jsdom', include: ['tests/**/*.test.{ts,tsx}'] },
})
