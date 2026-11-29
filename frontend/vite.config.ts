import { fileURLToPath, URL } from 'node:url'
import tailwindcss from '@tailwindcss/vite'
import vue from '@vitejs/plugin-vue'
import { defineConfig, loadEnv } from 'vite'

export default defineConfig(({ mode }) => {
  // 开发和预览使用同一个后端地址。使用本机覆盖值避免把请求发给旧实例。
  const env = loadEnv(mode, fileURLToPath(new URL('.', import.meta.url)), 'BIZAGENT_API_')
  const target = new URL(env.BIZAGENT_API_PROXY_TARGET?.trim() || 'http://127.0.0.1:8083')
  const port = target.port || (target.protocol === 'https:' ? '443' : '80')
  const proxy = {
    '/api': {
      target: target.href,
      // 运行身份握手由 Vite 代理附带预期端口和启动脚本所选构建。开发与生产预览用同一套检查。
      configure(proxyServer: Parameters<NonNullable<import('vite').ProxyOptions['configure']>>[0]) {
        proxyServer.on('proxyRes', (response, request) => {
          if (request.url?.split('?')[0] !== '/api/runtime') return
          response.headers['x-bizagent-expected-port'] = port
          response.headers['x-bizagent-expected-build'] = env.BIZAGENT_API_BUILD_TIME?.trim() || ''
        })
      },
    },
  }

  return {
    plugins: [vue(), tailwindcss()],
    resolve: {
      alias: { '@': fileURLToPath(new URL('./src', import.meta.url)) },
    },
    server: { host: '127.0.0.1', port: 5173, strictPort: true, proxy },
    preview: { host: '127.0.0.1', proxy },
    build: {
      rolldownOptions: {
        output: {
          codeSplitting: {
            groups: [{ name: 'charts', test: /[\\/]node_modules[\\/](echarts|zrender)[\\/]/ }],
          },
        },
      },
    },
  }
})
