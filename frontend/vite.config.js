import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  plugins: [vue()],
  server: {
    host: '127.0.0.1', port: 5173, strictPort: true,
    // 验收截图可能正被 Chrome 写入，不需要监听它们或触发热更新。
    watch: { ignored: ['**/coverage/**'] },
    proxy: { '/api': 'http://127.0.0.1:8085' }
  }
})
