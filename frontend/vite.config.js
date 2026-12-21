import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

// 开发模式代理到后端；构建产物直接输出到后端 resources/static/，由 Maven 打进单 jar
export default defineConfig({
  plugins: [vue()],
  build: {
    outDir: '../src/main/resources/static',
    emptyOutDir: true
  },
  server: {
    port: 5173,
    proxy: {
      '/api': 'http://localhost:8080'
    }
  }
})
