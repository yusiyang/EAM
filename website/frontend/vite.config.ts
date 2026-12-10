import { defineConfig, loadEnv } from 'vite'
import vue from '@vitejs/plugin-vue'
import Components from 'unplugin-vue-components/vite'
import { ElementPlusResolver } from 'unplugin-vue-components/resolvers'

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '')
  return {
    plugins: [vue(), Components({ resolvers: [ElementPlusResolver()], dts: false })],
    server: { proxy: { '/api': { target: env.EAM_API_PROXY || 'http://localhost:8080', changeOrigin: true } } },
    preview: { proxy: { '/api': { target: env.EAM_API_PROXY || 'http://localhost:8080', changeOrigin: true } } },
  }
})
