import assert from 'node:assert/strict'
import { randomUUID, createHash } from 'node:crypto'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { setTimeout as delay } from 'node:timers/promises'
import { performance } from 'node:perf_hooks'

const [origin, mode = 'controlled'] = process.argv.slice(2)
const output = 'backend/target/round12-verification'
const scope = { tenantId: 1, shopId: 11 }
const range = '?' + new URLSearchParams(scope)
const supplier = 'querySupplierLeadTime'
const riskQuestion = 'SKU-A 的库存还能支撑多久？结合公司的补货制度和供应商交付周期，分析是否存在断货风险。'
assert.match(origin ?? '', /^http:\/\/127\.0\.0\.1:\d{4,5}$/)
assert.ok(['controlled', 'outage', 'observer-outage', 'paid', 'qwen-retest', 'qwen-explicit'].includes(mode))
const password = process.env.BIZAGENT_EVAL_PASSWORD
assert.ok(password, '需要已核对的隔离实例模拟登录口令')
const runtime = await fetch(origin + '/api/runtime').then(result => result.json())
assert.equal(runtime.application, 'bizagent-ai')
assert.equal(runtime.profile, 'local')
assert.equal(runtime.knowledgeQueue, 'rocketmq')
assert.equal(runtime.supplierMcpConfigured, true)
const paidChat = ['paid', 'qwen-retest', 'qwen-explicit'].includes(mode)
assert.equal(runtime.model.mode, paidChat ? 'DASHSCOPE' : 'CONTROLLED')
assert.equal(runtime.embedding, mode === 'paid' ? 'text-embedding-v4' : 'TEST_128')
await mkdir(output, { recursive: true })

/** 通过实际 Session、CSRF 和已受理 SSE 路径，保留脱敏测试证据。 */
class Session {
  #cookies = new Map()

  async request(method, path, payload, expected = 200) {
    const headers = new Headers()
    let body = payload
    if (method !== 'GET') {
      const csrf = await this.get('/auth/csrf')
      headers.set(csrf.headerName, csrf.token)
      if (!(payload instanceof FormData || payload instanceof URLSearchParams)) {
        headers.set('content-type', 'application/json')
        body = JSON.stringify(payload)
      }
    }
    if (this.#cookies.size) headers.set('cookie', [...this.#cookies].map(([key, value]) => key + '=' + value).join('; '))
    const response = await fetch(origin + '/api' + path, { method, body, headers, signal: AbortSignal.timeout(52_000) })
    for (const cookie of response.headers.getSetCookie()) {
      const match = /^([^=]+)=([^;]*)/.exec(cookie)
      if (match) this.#cookies.set(match[1], match[2])
    }
    assert.equal(response.status, expected, `${method} ${path}`)
    return response
  }

  async get(path, status = 200) { return this.request('GET', path, undefined, status).then(result => result.json()) }
  async post(path, body, status) { return this.request('POST', path, body, status).then(result => result.json()) }

  async login(username) {
    await this.request('POST', '/auth/login', new URLSearchParams({ username, password }), 204)
    return this.get('/auth/me')
  }
}

const admin = new Session()
await admin.login('atlas.admin')
const ops = new Session()
const actor = await ops.login('atlas.ops')
assert.equal(actor.tenant.id, scope.tenantId)
assert.equal(actor.shop.id, scope.shopId)

async function waitUpload(policy) {
  const library = await admin.post('/knowledge/libraries' + range, { name: '第十二轮验收 · ' + randomUUID().slice(0, 8), adminOnly: false }, 201)
  const file = policy ? '补货制度' : '库存管理'
  const bytes = await readFile('docs/knowledge-samples/atlas/' + file + '.pdf')
  const form = new FormData()
  form.append('file', new Blob([bytes], { type: 'application/pdf' }), file + '.pdf')
  if (policy) form.append('policy', 'true')
  const uploaded = await admin.post(`/knowledge/libraries/${library.id}/documents${range}`, form, 202)
  const started = performance.now()
  do {
    const doc = await admin.get('/knowledge/documents/' + uploaded.id + range)
    const version = doc.versions[0]
    if (version.status === 'FAILED') throw new Error('知识入库失败 ' + version.error + ' trace=' + version.traceId)
    if (version.status === 'READY') {
      const original = await admin.request('GET', '/knowledge/versions/' + version.id + '/file' + range)
      const checksum = blob => createHash('sha256').update(blob).digest('hex')
      assert.equal(checksum(bytes), checksum(Buffer.from(await original.arrayBuffer())))
      return { libraryId: library.id, documentId: doc.id, version, elapsedMs: Math.round(performance.now() - started), minioChecksum: true }
    }
    await delay(180)
  } while (performance.now() - started < 65_000)
  throw new Error('未在验收窗口完成入库')
}

/** 已创建的任务只订阅一次，重放检查阶段和服务端绑定后的结果。 */
async function ask(question, conversationId) {
  const id = conversationId ?? (await ops.post('/agent/conversations', scope, 201)).id
  const started = performance.now()
  const accepted = await ops.post('/agent/conversations/' + id + '/tasks', { ...scope, question, clientRequestId: randomUUID() }, 202)
  const stream = await ops.request('GET', '/agent/tasks/' + accepted.id + '/events' + range)
  assert.equal(stream.headers.get('X-BizAgent-Trace-Id'), accepted.id)
  const payload = await stream.text()
  const events = []
  for (const block of payload.split(/(?:\r?\n){2}/)) {
    const event = /^event:\s*([^\r\n]+)/m.exec(block)?.[1]
    const data = /^data:\s*([^\r\n]+)/m.exec(block)?.[1]
    if (!event || !data) continue
    const state = JSON.parse(data)
    events.push({ event, step: state.step, error: state.error ?? null })
  }
  const task = await ops.get('/agent/tasks/' + accepted.id + range)
  return { conversationId: id, id: accepted.id, status: task.status, error: task.error,
    result: task.result, events, elapsedMs: Math.round(performance.now() - started) }
}

if (paidChat) {
  // 单次库存任务和一份 PDF 分别使用应用配置的两次对话、一次向量预算。
  const question = mode === 'qwen-explicit'
    ? '请先调用 queryInventory 工具查询当前店铺 SKU-A 有多少件可售库存。工具结果回来后，只根据这次工具的证据作答。'
    : 'SKU-A 的可售库存是多少件？请查询实际库存并用库存卡展示。'
  const qwen = await ask(question)
  const filename = mode === 'paid' ? '/qwen-live.json' : '/' + mode + '.json'
  await writeFile(output + filename, JSON.stringify(qwen, null, 2))
  console.log(JSON.stringify({ qwen: qwen.status, error: qwen.error, trace: qwen.id, elapsedMs: qwen.elapsedMs }))
  if (mode === 'paid') {
    const embedding = await waitUpload(false)
    await writeFile(output + '/embedding-live.json', JSON.stringify(embedding, null, 2))
    assert.equal(embedding.version.vectorSpace, 'QWEN3_V4_1024')
    assert.equal(embedding.version.attempts, 1)
  }
  assert.equal(qwen.status, 'SUCCEEDED', qwen.error)
  assert.equal(qwen.result.model.mode, 'DASHSCOPE')
  assert.equal(qwen.result.model.name, 'qwen-plus')
  assert.deepEqual(qwen.result.executions.map(item => item.tool), ['queryInventory'])
  assert.equal(qwen.result.evidence[0].data.inventory.available, 20)
} else if (mode === 'observer-outage') {
  const ingested = await waitUpload(false)
  const ordinary = await ask('SKU-A 还有多少库存？')
  const knowledge = await ask('公司的库存预警覆盖天数和补货制度是什么？')
  assert.equal(ordinary.result.evidence[0].data.inventory.available, 20)
  assert.equal(knowledge.result.evidence[0].data.knowledge.status, 'MATCHED')
  await writeFile(output + '/observer-outage.json', JSON.stringify({ ingested, ordinary, knowledge }, null, 2))
} else {
  const policy = mode === 'controlled' ? await waitUpload(true) : null
  const joint = await ask(riskQuestion)
  await writeFile(output + '/joint-' + mode + '.json', JSON.stringify({ runtime, policy, joint }, null, 2))
  assert.equal(joint.status, 'SUCCEEDED', joint.error)
  assert.equal(joint.result.focus, 'SUPPLY_RISK')
  const facts = Object.fromEntries(joint.result.evidence.map(item => [item.tool, item.data]))
  assert.equal(facts.queryInventory.inventory.available, 20)
  assert.equal(facts.queryInventory.inventory.coverageDays, 1.17)
  assert.equal(facts.querySkuContribution.contribution.rows[0].currentUnits, 120)
  assert.ok(facts.searchKnowledge.knowledge.references.some(citation => citation.policyCode === 'BIZAGENT-REPLENISH-V1' && citation.page > 0))
  assert.ok(joint.events.some(event => event.event === 'tool_started' && event.step?.tool === supplier))
  assert.ok(joint.events.some(event => event.event === 'tool_completed' && event.step?.tool === supplier))
  if (mode === 'controlled') {
    assert.equal(facts[supplier].supplier.leadTimeDays, 5)
    assert.equal(facts[supplier].supplier.weeklyCapacity, 240)
    assert.match(joint.result.summary, /预计在交付前存在断货风险/)
    assert.equal(joint.result.advice, null)
    assert.ok(joint.result.ui.nodes.some(node => node.type === 'citations'))
    const history = await ops.get('/agent/conversations/' + joint.conversationId + '/messages' + range)
    assert.equal(history[0].result.evidence.find(fact => fact.tool === supplier).data.supplier.sku, 'SKU-A')
    const followUp = await ask('它的交付周期和供货能力怎么样？', joint.conversationId)
    assert.equal(followUp.result.focus, 'SUPPLIER')
    assert.equal(followUp.result.evidence[0].arguments.sku, 'SKU-A')
    assert.notEqual(followUp.result.evidence[0].ref, history[0].result.evidence.find(fact => fact.tool === supplier).ref)
    const foreign = new Session()
    const other = await foreign.login('boreal.ops')
    await foreign.request('GET', '/agent/tasks/' + joint.id + '?' + new URLSearchParams({ tenantId: other.tenant.id, shopId: other.shop.id }), undefined, 404)
    await ops.request('GET', '/agent/tasks/' + joint.id + '?tenantId=1&shopId=12', undefined, 403)
    await writeFile(output + '/joint-memory-and-scope.json', JSON.stringify({ followUp, crossTenant: 404, crossShop: 403 }, null, 2))
  } else {
    assert.equal(facts[supplier].supplier.status, 'UNAVAILABLE')
    assert.equal(facts[supplier].supplier.leadTimeDays, null)
    assert.match(joint.result.summary, /暂无法判断交付前的断货风险/)
    const ordinary = await ask('SKU-A 还有多少库存？')
    assert.equal(ordinary.result.evidence[0].data.inventory.available, 20)
    const knowledge = await ask('公司的库存预警覆盖天数和补货制度是什么？')
    assert.equal(knowledge.result.evidence[0].data.knowledge.status, 'MATCHED')
    await writeFile(output + '/outage-ordinary.json', JSON.stringify({ ordinary, knowledge }, null, 2))
  }
  console.log(JSON.stringify({ mode, trace: joint.id, steps: joint.result.executions.map(item => item.tool), elapsedMs: joint.elapsedMs }))
}
