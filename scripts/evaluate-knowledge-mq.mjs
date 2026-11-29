import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { performance } from 'node:perf_hooks'
import { setTimeout as delay } from 'node:timers/promises'

const [origin, action, label, count = '1', optional = ''] = process.argv.slice(2)
assert.match(origin ?? '', /^http:\/\/127\.0\.0\.1:\d{4,5}$/)
assert.match(label ?? '', /^[a-z0-9-]{1,60}$/)
assert.ok(['enqueue', 'wait', 'snapshot', 'running'].includes(action))
const password = process.env.BIZAGENT_EVAL_PASSWORD
assert.ok(password, '需要隔离实例的模拟登录口令')
const output = 'backend/target/round11-verification'
const scope = '?tenantId=1&shopId=11'
const runtime = await fetch(origin + '/api/runtime').then(result => result.json())
assert.equal(runtime.application, 'bizagent-ai')
assert.equal(runtime.model.mode, 'CONTROLLED')
assert.equal(runtime.embedding, 'TEST_128')
assert.equal(runtime.knowledgeQueue, 'rocketmq')
await mkdir(output, { recursive: true })
const cookies = new Map()

/** 用真实同源会话和 CSRF 请求执行回归，仅保留测试编号和实际任务状态。 */
async function call(route, payload, expected = 200) {
  const headers = new Headers()
  if (payload !== undefined) {
    const csrf = await call('/auth/csrf')
    headers.set(csrf.headerName, csrf.token)
    if (!(payload instanceof FormData || payload instanceof URLSearchParams)) {
      headers.set('Content-Type', 'application/json')
      payload = JSON.stringify(payload)
    }
  }
  if (cookies.size) headers.set('cookie', [...cookies].map(([name, value]) => name + '=' + value).join('; '))
  const response = await fetch(origin + '/api' + route, { headers, method: payload === undefined ? 'GET' : 'POST', body: payload,
    signal: AbortSignal.timeout(15_000) })
  for (const cookie of response.headers.getSetCookie()) {
    const match = /^([^=]+)=([^;]*)/.exec(cookie)
    if (match) cookies.set(match[1], match[2])
  }
  assert.equal(response.status, expected, route)
  if (response.status === 204) return null
  return response.headers.get('content-type')?.includes('application/pdf') ? Buffer.from(await response.arrayBuffer()) : response.json()
}

await call('/auth/login', new URLSearchParams({ username: 'atlas.admin', password }), 204)
const session = await call('/auth/me')
assert.equal(session.tenant.id, 1)
assert.equal(session.shop.id, 11)
assert.ok(session.permissions.includes('knowledge:manage'))
const manifestFile = `${output}/${label}-manifest.json`

/** 生成合法的多页 PDF，在可控模式下延长活跃窗口以观察崩溃恢复。 */
function largePdf() {
  const pages = 30
  const kids = Array.from({ length: pages }, (_, i) => `${4 + i * 2} 0 R`).join(' ')
  const objects = ['<< /Type /Catalog /Pages 2 0 R >>', `<< /Type /Pages /Kids [${kids}] /Count ${pages} >>`,
    '<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>']
  for (let page = 0; page < pages; page++) {
    const lines = Array.from({ length: 27 }, (_, i) => `(Warehouse ${page + 1} inventory entry ${i + 1}: SKU A snapshot and stock aging example.) Tj T*`)
    const content = 'BT /F1 10 Tf 13 TL 48 720 Td\n' + lines.join('\n') + '\nET\n'
    objects.push(`<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 3 0 R >> >> /Contents ${5 + page * 2} 0 R >>`,
      `<< /Length ${Buffer.byteLength(content)} >>\nstream\n${content}endstream`)
  }
  let pdf = '%PDF-1.4\n'
  const offsets = []
  objects.forEach((object, i) => { offsets.push(Buffer.byteLength(pdf)); pdf += `${i + 1} 0 obj\n${object}\nendobj\n` })
  const table = Buffer.byteLength(pdf)
  pdf += `xref\n0 ${objects.length + 1}\n0000000000 65535 f \n`
  pdf += offsets.map(offset => String(offset).padStart(10, '0') + ' 00000 n \n').join('')
  return Buffer.from(pdf + `trailer\n<< /Size ${objects.length + 1} /Root 1 0 R >>\nstartxref\n${table}\n%%EOF\n`)
}

if (action === 'enqueue') {
  const n = Number(count)
  assert.ok(Number.isInteger(n) && n >= 1 && n <= 16)
  const library = await call('/knowledge/libraries' + scope, { name: 'RocketMQ 验收 · ' + label + ' · ' + Date.now().toString(36), adminOnly: false }, 201)
  const raw = optional === 'large' ? largePdf() : await readFile('docs/knowledge-samples/atlas/库存管理.pdf')
  const started = performance.now()
  const docs = await Promise.all(Array.from({ length: n }, async (_, index) => {
    const body = new FormData()
    body.append('file', new Blob([raw], { type: 'application/pdf' }), `${label}-${index + 1}.pdf`)
    const doc = await call(`/knowledge/libraries/${library.id}/documents${scope}`, body, 202)
    return { id: doc.id, name: doc.name, accepted: doc.versions[0].stage }
  }))
  const manifest = { label, startedAt: new Date(Date.now() - (performance.now() - started)).toISOString(),
    libraryId: library.id, originalSha256: createHash('sha256').update(raw).digest('hex'), docs }
  await writeFile(manifestFile, JSON.stringify(manifest, null, 2))
  console.log(JSON.stringify(manifest))
} else {
  const manifest = JSON.parse(await readFile(manifestFile, 'utf8'))
  const url = `/knowledge/libraries/${manifest.libraryId}/documents${scope}`
  const active = new Set(['PARSING', 'CHUNKING', 'EMBEDDING', 'INDEXING'])
  const terminal = new Set(['READY', 'FAILED'])
  const goal = optional || 'READY'
  let peak = 0
  const deadline = Date.now() + 100_000
  do {
    const list = await call(url)
    assert.equal(list.length, manifest.docs.length)
    const rows = list.map(doc => ({ id: doc.id, name: doc.name, ...doc.versions[0], documentId: doc.id, versionId: doc.versions[0].id }))
    const running = rows.filter(task => active.has(task.stage)).length
    peak = Math.max(peak, running)
    if (action === 'running' && rows.every(task => terminal.has(task.stage))) {
      throw new Error('任务已结束，未捕获到可用于进程中断的处理窗口')
    }
    if (action === 'snapshot' || action === 'running' && running > 0 || action === 'wait' && rows.every(task => terminal.has(task.stage))) {
      const result = { label, peakObservedActive: peak, elapsedMs: Date.now() - Date.parse(manifest.startedAt), rows }
      if (action === 'wait' && goal === 'READY' && rows.every(task => task.stage === 'READY')) {
        const first = await call(`/knowledge/versions/${rows[0].versionId}/file${scope}`)
        result.originalMatches = createHash('sha256').update(first).digest('hex') === manifest.originalSha256
        assert.ok(result.originalMatches)
      }
      await writeFile(`${output}/${label}-${action}.json`, JSON.stringify(result, null, 2))
      console.log(JSON.stringify(result))
      if (action === 'wait') assert.ok(rows.every(task => task.stage === goal), `Expected ${goal}`)
      process.exit(0)
    }
    await delay(action === 'running' ? 20 : 100)
  } while (Date.now() < deadline)
  throw new Error('任务未在验收窗口内达到目标状态')
}
