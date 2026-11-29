import { mkdir, writeFile } from 'node:fs/promises'
import { randomBytes } from 'node:crypto'
import path from 'node:path'

const [instance, release = 'v1.0.0', webPort = '18080', tracePort = '28086'] = process.argv.slice(2)
if (!instance?.match(/^[a-z][a-z0-9-]{1,35}$/) || !release.match(/^[a-zA-Z0-9][a-zA-Z0-9._-]{0,60}$/)
  || ![webPort, tracePort].every(port => /^\d{4,5}$/.test(port) && Number(port) >= 1024 && Number(port) <= 65535)
  || webPort === tracePort) {
  throw new Error('Usage: node scripts/init-compose.mjs <instance> [release] [web-port] [trace-port]')
}

// 每个部署实例的连接和演示账号密码独立生成，避免用开发配置初始化容器。
const secret = () => randomBytes(24).toString('hex')
const settings = {
  BIZAGENT_RELEASE: release,
  BIZAGENT_WEB_PORT: webPort,
  BIZAGENT_JAEGER_PORT: tracePort,
  BIZAGENT_DB_PASSWORD: secret(),
  BIZAGENT_DB_ROOT_PASSWORD: secret(),
  BIZAGENT_SEED_PASSWORD: secret(),
  BIZAGENT_MINIO_USER: 'bizagent-' + randomBytes(5).toString('hex'),
  BIZAGENT_MINIO_PASSWORD: secret(),
  BIZAGENT_MCP_SUPPLIER_TOKEN: randomBytes(32).toString('hex'),
}
const directory = path.join('local-data', 'compose', instance)
await mkdir(directory, { recursive: true })
const file = path.join(directory, 'release.env')
await writeFile(file, Object.entries(settings).map(([key, value]) => `${key}=${value}`).join('\n') + '\n', { flag: 'wx', mode: 0o600 })
console.log(file)
