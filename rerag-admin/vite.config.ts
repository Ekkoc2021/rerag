import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'

export default defineConfig({
  base: './',
  plugins: [vue()],
  server: {
    host: '127.0.0.1',
    proxy: {
      '^/(api/|mark\\.svg$|account\\.(html|js|css)(\\?|$))': {
        target: 'http://127.0.0.1:18080',
        changeOrigin: false,
      },
    },
  },
  build: {
    target: 'es2022',
    sourcemap: false,
    rollupOptions: { output: { chunkFileNames: 'assets/[hash].js' } },
  },
})
