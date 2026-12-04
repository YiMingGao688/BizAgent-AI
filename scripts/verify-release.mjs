import assert from 'node:assert/strict'
import { createHash, randomUUID } from 'node:crypto'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { setTimeout as delay } from 'node:timers/promises'

const [origin, envFile, mode = 'smoke', argument] = process.argv.slice(2)
const output = process.env.BIZAGENT_RELEASE_EVIDENCE ?? 'backend/target/round13-acceptance'
const atlas = { tenantId: 1, shopId: 11 }
const boreal = { tenantId: 2, shopId: 21 }
const pathTo = (path, scope = atlas) => path + '?' + new URLSearchParams(scope)
const accountPath = id => `/iam/accounts${id ? '/' + id : ''}?tenantId=1`
const execution = '/execution/replenishments'
const releaseEnv = (await readFile(envFile, 'utf8')).split(/\r?\n/)
const value = key => releaseEnv.find(line => line.startsWith(key + '='))?.slice(key.length + 1)
const password = value('BIZAGENT_SEED_PASSWORD')
assert.match(origin ?? '', /^http:\/\/127\.0\.0\.1:\d{4,5}$/)
assert.equal(new URL(origin).port, value('BIZAGENT_WEB_PORT'))
assert.ok(['smoke', 'demo', 'real-core', 'benchmark', 'enqueue', 'wait', 'readback', 'heartbeat'].includes(mode))
if (mode === 'enqueue' || mode === 'wait') assert.match(argument ?? 'broker', /^[a-z0-9-]{1,32}$/)
assert.ok(/^[0-9a-f]{48}$/.test(password ?? ''), '需要使用脚本生成的独立演示口令')
await mkdir(output, { recursive: true })

const probe = await fetch(origin + '/api/runtime', { signal: AbortSignal.timeout(5000) })
assert.equal(probe.status, 200)
const runtime = await probe.json()
assert.equal(runtime.application, 'bizagent-ai')
assert.equal(runtime.release, value('BIZAGENT_RELEASE'))
assert.equal(runtime.release, probe.headers.get('x-bizagent-expected-release'))
assert.equal(String(runtime.port), probe.headers.get('x-bizagent-expected-port'))
assert.equal(runtime.model.mode, mode === 'real-core' ? 'DASHSCOPE' : 'CONTROLLED')
if (mode === 'real-core') assert.equal(runtime.model.name, 'qwen-plus')
if (mode !== 'smoke') {
  assert.equal(runtime.knowledgeQueue, 'rocketmq')
  assert.equal(runtime.embedding, mode === 'real-core' ? 'text-embedding-v4' : 'TEST_128')
}

/** 保持浏览器同源的 Session 和 CSRF 语义，凭据只存在于内存。 */
class Session {
  #cookies = new Map()
  #csrf

  async request(method, path, { payload, expected = 200, headers, csrf = true } = {}) {
    headers = new Headers(headers)
    let body = payload
    if (method !== 'GET') {
      if (csrf) {
        this.#csrf ??= this.get('/auth/csrf')
        const token = await this.#csrf
        headers.set(token.headerName, token.token)
      }
      if (payload !== undefined && !(payload instanceof FormData || payload instanceof URLSearchParams)) {
        headers.set('content-type', 'application/json')
        body = JSON.stringify(payload)
      }
    }
    if (this.#cookies.size) headers.set('cookie', [...this.#cookies].map(([key, value]) => key + '=' + value).join('; '))
    const response = await fetch(origin + '/api' + path, { method, body, headers, signal: AbortSignal.timeout(55_000) })
    for (const cookie of response.headers.getSetCookie()) {
      const match = /^([^=]+)=([^;]*)/.exec(cookie)
      if (match) this.#cookies.set(match[1], match[2])
    }
    assert.equal(response.status, expected, `${method} ${path}`)
    return response
  }

  async get(path) { return this.request('GET', path).then(response => response.json()) }
  async post(path, payload, expected = 200) {
    return this.request('POST', path, { payload, expected }).then(response => response.json())
  }

  async login(username, expected = 204, testPassword = password) {
    const response = await this.request('POST', '/auth/login', { payload: new URLSearchParams({ username, password: testPassword }), expected })
    this.#csrf = undefined
    if (expected !== 204) return
    assert.ok(response.headers.getSetCookie().some(cookie => /JSESSIONID=.*;.*HttpOnly/i.test(cookie)))
    return this.get('/auth/me')
  }
}

async function connect(username) {
  const session = new Session()
  await session.login(username)
  return session
}

async function save(name, data) {
  await writeFile(`${output}/${name}.json`, JSON.stringify(data, null, 2) + '\n')
}

async function smoke() {
  const dashboard = pathTo('/dashboard')
  await new Session().request('GET', dashboard, { expected: 401 })
  await new Session().login('atlas.ops', 401, 'release-check-invalid-password')
  const admin = await connect('atlas.admin')
  const ops = await connect('atlas.ops')
  const foreign = await connect('boreal.ops')
  const pages = await Promise.all(['/login', '/', '/ai'].map(path => fetch(origin + path)))
  for (const page of pages) {
    assert.equal(page.status, 200)
    assert.equal(page.headers.get('cache-control'), 'no-store')
    assert.ok(page.headers.has('content-security-policy'))
  }
  const deployedAsset = /src="(\/assets\/[^" ]+\.js)"/.exec(await pages[0].text())?.[1]
  assert.ok(deployedAsset)
  const asset = await fetch(origin + deployedAsset)
  assert.equal(asset.status, 200)
  assert.match(asset.headers.get('cache-control'), /immutable/)
  await asset.body.cancel()
  const missing = await fetch(origin + '/assets/round13-missing.js')
  assert.equal(missing.status, 404)
  assert.match(await missing.text(), /BizAgent/)
  const summary = (await ops.get(dashboard)).sourceDetails.summary
  assert.equal(summary.current.units, 840)
  assert.equal(summary.previous.units, 1000)
  assert.equal(summary.unitsDelta, -160)
  assert.equal(summary.unitsChangePercent, -16)
  await foreign.request('GET', dashboard, { expected: 403 })
  await ops.request('GET', pathTo('/dashboard', { tenantId: 1, shopId: 12 }), { expected: 403 })
  await ops.request('GET', accountPath(), { expected: 403 })
  await admin.request('GET', '/iam/accounts?tenantId=2', { expected: 403 })

  const list = async () => (await admin.get(accountPath())).accounts
  const find = async username => (await list()).find(row => row.profile.username === username)
  const record = await find('shared.ops')
  const target = accountPath(record.profile.id)
  const original = { enabled: record.profile.enabled, roleCodes: record.roles.map(role => role.code), shopIds: record.shopIds }
  const update = (payload, expected = 204, csrf = true) => admin.request('PUT', target, { payload, expected, csrf })
  const rights = { ...original, enabled: true, roleCodes: ['SUPPORT'], shopIds: [12], revision: record.profile.revision }
  const shared = await connect('shared.ops')
  const support = await connect('atlas.support')
  await support.request('GET', pathTo('/dashboard', { tenantId: 1, shopId: 12 }), { expected: 403 })
  await shared.get(dashboard)
  await update(rights, 403, false)
  await update({ ...rights, shopIds: [21] }, 400)
  await update({ ...rights, roleCodes: ['TENANT_ADMIN'] }, 400)
  const protectedAccount = await find('atlas.admin')
  await admin.request('PUT', accountPath(protectedAccount.profile.id), { payload: rights, expected: 403 })
  try {
    await update(rights)
    await shared.request('GET', dashboard, { expected: 403 })
    await update(rights, 409)
    const changed = await find('shared.ops')
    assert.deepEqual(changed.roles.map(role => role.code), ['SUPPORT'])
    assert.deepEqual(changed.shopIds, [12])
    await update({ ...rights, enabled: false, revision: changed.profile.revision })
    const disabled = await find('shared.ops')
    assert.equal(disabled.profile.enabled, false)
    await shared.login('shared.ops')
    await shared.request('POST', '/auth/scope', { payload: atlas, expected: 403 })
    const otherTenant = await shared.post('/auth/scope', boreal)
    assert.equal(otherTenant.tenant.id, 2)
    await shared.get(pathTo('/dashboard', boreal))
    await shared.request('GET', dashboard, { expected: 403 })
  } finally {
    const latest = await find('shared.ops')
    await update({ ...original, revision: latest.profile.revision })
  }

  const solo = await find('atlas.support')
  const soloPath = accountPath(solo.profile.id)
  const soloGrant = { roleCodes: solo.roles.map(role => role.code), shopIds: solo.shopIds }
  await admin.request('PUT', soloPath, { payload: { ...soloGrant, enabled: false, revision: solo.profile.revision }, expected: 204 })
  try {
    await new Session().login('atlas.support', 401)
    await support.request('GET', '/auth/me', { expected: 401 })
  } finally {
    const latest = await find('atlas.support')
    await admin.request('PUT', soloPath, { payload: { ...soloGrant, enabled: true, revision: latest.profile.revision }, expected: 204 })
  }

  const streamChat = (await conversation(ops)).id
  let sse
  try {
    const run = await ask(ops, streamChat, 'SKU-A 还有多少库存？', { reconnect: true })
    assert.ok(run.events.some(event => event.event === 'tool_completed' && event.tool === 'queryInventory'))
    sse = { status: run.status, firstEventMs: Math.round(run.firstEventMs), durationMs: Math.round(run.durationMs),
      events: run.events.map(event => event.event) }
  } finally {
    await ops.request('DELETE', pathTo(`/agent/conversations/${streamChat}`), { expected: 204 })
  }
  await ops.request('POST', '/auth/logout', { expected: 204 })
  await ops.request('GET', dashboard, { expected: 401 })
  const result = { runtime, dashboard: summary, ingress: { api: true, assets: true, spa: true, errors: true }, sse,
    denied: { anonymous: 401, password: 401, csrf: 403, crossTenant: 403, crossShop: 403, staleRevision: 409 },
    rbac: { statusRoleShopChanged: true, retainedBorealGrant: true, protectedAdmin: true, disabledSession: 401, logout: true } }
  await save('smoke-' + new URL(origin).port, result)
  console.log(JSON.stringify(result))
}

/** 运行一个任务并检查可续读事件和业务结果，事件流本身不创建新任务。 */
async function ask(owner, conversation, question, { scope = atlas, reconnect = false, allowUnavailable = false } = {}) {
  const start = performance.now()
  const taskPath = `/agent/conversations/${conversation}/tasks`
  const request = { ...scope, clientRequestId: randomUUID(), question }
  const task = await owner.post(taskPath, request, 202)
  const acceptedMs = performance.now() - start
  const streamPath = pathTo(`/agent/tasks/${task.id}/events`, scope)
  const events = []
  const comments = []
  let firstEventMs
  async function subscribe(last, interrupt) {
    const response = await owner.request('GET', streamPath, { headers: last ? { 'Last-Event-ID': String(last) } : {} })
    assert.equal(response.headers.get('x-bizagent-trace-id'), task.id)
    assert.equal(response.headers.get('x-accel-buffering'), 'no')
    assert.match(response.headers.get('content-type'), /^text\/event-stream/)
    const reader = response.body.pipeThrough(new TextDecoderStream()).getReader()
    let buffer = ''
    while (true) {
      const part = await reader.read()
      if (part.done) break
      buffer += part.value.replaceAll('\r\n', '\n')
      for (let boundary; (boundary = buffer.indexOf('\n\n')) >= 0;) {
        const block = buffer.slice(0, boundary)
        buffer = buffer.slice(boundary + 2)
        if (block.startsWith(':')) comments.push({ type: block.slice(1).trim(), elapsedMs: Math.round(performance.now() - start) })
        const id = Number(/^id:\s*(\d+)/m.exec(block)?.[1])
        if (!id) continue
        const event = /^event:\s*([^\n]+)/m.exec(block)?.[1]
        const data = JSON.parse(/^data:\s*([^\n]+)/m.exec(block)[1])
        assert.equal(id, (events.at(-1)?.id ?? 0) + 1)
        firstEventMs ??= performance.now() - start
        events.push({ id, event, tool: data.step?.tool ?? null })
        if (interrupt) {
          await reader.cancel()
          return
        }
      }
    }
  }
  if (reconnect) {
    await subscribe(0, true)
    assert.equal(events.length, 1)
    // HTTP 重传同一受理请求只返回原任务。续读从已消费的事件位置开始。
    assert.equal((await owner.post(taskPath, request, 202)).id, task.id)
  }
  await subscribe(events.at(-1)?.id, false)
  const summary = await owner.get(pathTo(`/agent/tasks/${task.id}`, scope))
  assert.equal(events[0]?.event, 'accepted')
  if (!allowUnavailable || summary.status === 'SUCCEEDED') {
    assert.equal(summary.status, 'SUCCEEDED', summary.error)
    assert.equal(events.at(-1)?.event, 'completed')
    assert.equal(events.filter(event => event.event === 'result').length, 1)
  }
  assert.ok(events.filter(event => event.event === 'tool_started').length <= 8)
  return { id: task.id, conversation, status: summary.status, result: summary.result, events, comments,
    acceptedMs, firstEventMs, durationMs: performance.now() - start }
}

/** 用稳定的隔离知识库名上传同一套模拟制度，重复运行时复用已有原件。 */
async function queueFile(session, scope, filename, { policy = false, libraryName = 'V1.0 验收知识库' } = {}) {
  const libraries = pathTo('/knowledge/libraries', scope)
  let library = (await session.get(libraries)).find(item => item.name === libraryName)
  library ??= await session.post(libraries, { name: libraryName, adminOnly: false }, 201)
  const docs = pathTo(`/knowledge/libraries/${library.id}/documents`, scope)
  const pdfName = filename + '.pdf'
  const tenant = scope.tenantId === 1 ? 'atlas' : 'boreal'
  const bytes = await readFile(`docs/knowledge-samples/${tenant}/${pdfName}`)
  let doc = (await session.get(docs)).find(item => item.name === pdfName || item.title === pdfName || item.filename === pdfName)
  if (!doc) {
    const form = new FormData()
    form.append('file', new Blob([bytes], { type: 'application/pdf' }), pdfName)
    if (policy) form.append('policy', 'true')
    doc = await session.post(docs, form, 202)
  }
  return { id: doc.id, libraryId: library.id, scope, filename: pdfName, checksum: checksum(bytes) }
}

const checksum = bytes => createHash('sha256').update(bytes).digest('hex')

async function ready(session, entry) {
  const started = performance.now()
  do {
    const doc = await session.get(pathTo(`/knowledge/documents/${entry.id}`, entry.scope))
    const v = doc.versions[0]
    if (v.status === 'FAILED') throw new Error(`入库失败 code=${v.error} trace=${v.traceId}`)
    if (v.status === 'READY') {
      const source = await session.request('GET', pathTo(`/knowledge/versions/${v.id}/file`, entry.scope))
      assert.equal(checksum(Buffer.from(await source.arrayBuffer())), entry.checksum)
      return { ...entry, version: v, originalVerified: true, observedMs: Math.round(performance.now() - started) }
    }
    await delay(220)
  } while (performance.now() - started < 115_000)
  throw new Error(`文档 ${entry.id} 未在验收窗口入库`)
}

const fact = (run, name) => run.result.evidence.find(item => item.tool === name)?.data
const conversation = (session, scope = atlas) => session.post('/agent/conversations', scope, 201)

async function demo() {
  const admin = await connect('atlas.admin')
  const owner = await connect('atlas.ops')
  const outside = await connect('boreal.ops')
  const supervisor = await connect('atlas.supervisor')
  const otherAdmin = await connect('boreal.admin')
  const batchStart = performance.now()
  const enqueueAll = async (client, scope) => {
    const documents = []
    for (const filename of ['补货制度', '库存管理', '订单处理', '售后退款', '经营分析']) {
      documents.push(await queueFile(client, scope, filename, { policy: scope.tenantId === 1 && filename === '补货制度' }))
    }
    return Promise.all(documents.map(entry => ready(client, entry)))
  }
  const documents = (await Promise.all([enqueueAll(admin, atlas), enqueueAll(otherAdmin, boreal)])).flat()
  const batchMs = Math.round(performance.now() - batchStart)
  const policy = documents.find(entry => entry.scope.tenantId === 1 && entry.filename === '补货制度.pdf')
  await outside.request('GET', pathTo(`/knowledge/versions/${policy.version.id}/file`, boreal), { expected: 404 })

  const chat = (await conversation(owner)).id
  const stock = await ask(owner, chat, 'SKU-A 还有多少库存？', { reconnect: true })
  const coverage = await ask(owner, chat, '那它还能卖几天？')
  const decline = await ask(owner, chat, '它最近销量下降了多少？')
  assert.equal(fact(stock, 'queryInventory').inventory.available, 20)
  assert.equal(fact(coverage, 'queryInventory').inventory.coverageDays, 1.17)
  assert.equal(fact(decline, 'querySkuContribution').contribution.rows[0].currentUnits, 120)
  assert.equal(fact(decline, 'querySkuContribution').contribution.rows[0].previousUnits, 240)
  const chartChat = (await conversation(owner)).id
  const chart = await ask(owner, chartChat, '最近七天卖出了多少件商品？用柱状图展示。')
  const table = await ask(owner, chartChat, '把上一条结果换成表格')
  assert.ok(chart.result.ui.nodes.some(node => node.type === 'bar'))
  assert.ok(table.result.ui.nodes.some(node => node.type === 'table'))
  assert.deepEqual(chart.result.evidence.map(e => e.data), table.result.evidence.map(e => e.data))

  const riskChat = (await conversation(owner)).id
  const risk = await ask(owner, riskChat, 'SKU-A 的库存还能支撑多久？结合公司的补货制度和供应商交付周期，分析是否存在断货风险。')
  assert.equal(risk.result.focus, 'SUPPLY_RISK')
  assert.equal(fact(risk, 'queryInventory').inventory.coverageDays, 1.17)
  assert.equal(fact(risk, 'querySupplierLeadTime').supplier.leadTimeDays, 5)
  assert.equal(fact(risk, 'querySupplierLeadTime').supplier.weeklyCapacity, 240)
  assert.ok(fact(risk, 'searchKnowledge').knowledge.references.some(ref => ref.policyCode === 'BIZAGENT-REPLENISH-V1' && ref.page === 2))
  await outside.request('GET', pathTo(`/agent/tasks/${risk.id}/events`, boreal), { expected: 404 })
  await owner.request('GET', pathTo(`/agent/tasks/${risk.id}/events`, { tenantId: 1, shopId: 12 }), { expected: 403 })

  const core = await replenishmentCore(owner, supervisor, outside)
  const history = await (await connect('atlas.ops')).get(pathTo(`/agent/conversations/${chat}/messages`))
  assert.equal(history.length, 3)
  const result = { runtime, documents, policy, batchMs, stock, coverage, decline, chart, table, risk, ...core }
  await save('demo-' + new URL(origin).port, result)
  console.log(JSON.stringify({ batchMs, documents: documents.length, chat, chart: chartChat, risk: riskChat,
    approvalChat: core.approvalChat, approval: core.approval.id, trace: risk.id, stock: stock.id,
    tools: risk.events.filter(event => event.event === 'tool_completed') }))
}

/** 从未指定 SKU 的真实业务问题开始，回读统计和趋势后再选品并人工审批。 */
async function replenishmentCore(owner, supervisor, outside) {
  const suffix = new URL(origin).port
  const approvalChat = (await conversation(owner)).id
  const report = await ask(owner, approvalChat, '帮我分析最近七天的店铺经营情况，找出销量下降的原因，并给出补货建议。', { reconnect: true })
  await save('primary-report-' + suffix, report)
  assert.equal(report.result.model.mode, runtime.model.mode)
  assert.equal(report.result.focus, 'OVERVIEW')
  assert.equal(fact(report, 'querySalesStatistics').statistics.current.units, 840)
  assert.equal(fact(report, 'querySalesStatistics').statistics.previous.units, 1000)
  assert.equal(fact(report, 'querySalesTrend').trend.length, 7)
  const largest = fact(report, 'querySkuContribution').contribution.rows[0]
  assert.equal(largest.sku, 'SKU-A')
  assert.equal(largest.delta, -120)
  assert.equal(report.result.advice, null)

  const question = '我确认先看 SKU-A。请结合现有库存、近七天销量和公司的生效补货制度给出补货建议。'
  const recommendation = await ask(owner, approvalChat, question)
  await save('primary-advice-' + suffix, recommendation)
  assert.equal(recommendation.result.model.mode, runtime.model.mode)
  const previous = await readFile(`${output}/approval-${suffix}.json`, 'utf8').then(JSON.parse).catch(error => {
    if (error.code === 'ENOENT') return null
    throw error
  })
  let final
  let concurrent = []
  const resumeId = previous?.id ?? argument
  if (resumeId) assert.match(resumeId, /^[a-f0-9-]{36}$/)
  const saved = resumeId ? await owner.get(pathTo(`${execution}/${resumeId}`)) : null
  assert.equal(recommendation.result.advice.status, saved?.state === 'EXECUTED' ? 'PENDING_REPLENISHMENT' : 'SUGGESTED')
  const preview = saved ?? await owner.post(`${execution}/previews`, { ...atlas, taskId: recommendation.id })
  assert.equal(preview.proposal.quantity, 100)
  assert.equal(preview.citation.page, 2)
  const clientKey = previous?.clientKey ?? randomUUID()
  await save('approval-' + suffix, { id: preview.id, clientKey })
  if (preview.state === 'EXECUTED') {
    final = await supervisor.get(pathTo(`${execution}/${preview.id}`))
  } else if (preview.state === 'PREVIEW' || preview.state === 'PENDING') {
    const submit = { ...atlas, clientKey }
    const pending = await Promise.all([1, 2, 3].map(() => owner.post(`${execution}/${preview.id}/submit`, submit)))
    assert.equal(new Set(pending.map(draft => draft.id + ':' + draft.revision)).size, 1)
    assert.equal(pending[0].state, 'PENDING')
    const decision = { ...atlas, revision: pending[0].revision, approve: true, reason: '' }
    await owner.request('POST', `${execution}/${preview.id}/decision`, { payload: decision, expected: 403 })
    const completed = await Promise.all([1, 2].map(() => supervisor.post(`${execution}/${preview.id}/decision`, decision)))
    // 并发批准只保证单一执行者：后到请求读回的原状态可能仍在执行，尚无回执。
    for (const draft of completed) assert.ok(['APPROVED', 'EXECUTING', 'VERIFYING', 'EXECUTED'].includes(draft.state), draft.state)
    concurrent = completed.map(draft => ({ state: draft.state, hasReceipt: Boolean(draft.receipt) }))
    const receipts = completed.map(draft => draft.receipt).filter(Boolean)
    for (const receipt of receipts) assert.deepEqual(receipt, receipts[0])
    final = await supervisor.get(pathTo(`${execution}/${preview.id}`))
    assert.equal(final.state, 'EXECUTED')
    // 执行完成后的重复批准只读回原批准版本，不产生第二张单。
    assert.deepEqual((await supervisor.post(`${execution}/${preview.id}/decision`, decision)).receipt, final.receipt)
  } else throw new Error(`草案 ${preview.id} 当前状态 ${preview.state} 不可复用`)
  assert.equal(final.state, 'EXECUTED')
  assert.equal(final.receipt.status, 'PENDING_RECEIPT')
  assert.equal(final.receipt.quantity, 100)
  assert.equal(final.audit.filter(event => event.actionCode === 'EXECUTED').length, 1)
  await outside.request('GET', pathTo(`${execution}/${final.id}`, boreal), { expected: 404 })
  const inTransit = preview.state === 'EXECUTED' ? recommendation : await ask(owner, approvalChat, question)
  assert.equal(inTransit.result.advice.status, 'PENDING_REPLENISHMENT')
  assert.equal(inTransit.result.advice.quantity, null)
  return { report, recommendation, inTransit, approvalChat, approval: final, concurrentApprovals: concurrent }
}

/** 仅在配置的获批真实模型及向量环境核验主链，使用独立模拟库。 */
async function realCore() {
  const admin = await connect('atlas.admin')
  const owner = await connect('atlas.ops')
  const supervisor = await connect('atlas.supervisor')
  const outside = await connect('boreal.ops')
  const policy = await ready(admin, await queueFile(admin, atlas, '补货制度', { policy: true }))
  assert.equal(policy.version.vectorSpace, 'QWEN3_V4_1024')
  const core = await replenishmentCore(owner, supervisor, outside)
  await save('real-core-' + new URL(origin).port, { runtime, policy, ...core })
  console.log(JSON.stringify({ model: runtime.model.name, report: core.report.id, recommendation: core.recommendation.id,
    approval: core.approval.id, inTransit: core.inTransit.id, receipt: core.approval.receipt.number }))
}

function stats(numbers) {
  numbers.sort((a, b) => a - b)
  const percentile = p => Math.round(numbers[Math.ceil(numbers.length * p) - 1])
  return { n: numbers.length, p50Ms: percentile(0.5), p95Ms: percentile(0.95), maxMs: Math.round(numbers.at(-1)) }
}

async function benchmark() {
  const samples = await Promise.all(Array.from({ length: 5 }, async () => {
    const owner = await connect('atlas.ops')
    const chat = (await conversation(owner)).id
    const runs = []
    for (let turn = 0; turn < 10; turn++) {
      const start = performance.now()
      const snapshot = await owner.get(pathTo('/dashboard'))
      const dashboard = performance.now() - start
      assert.equal(snapshot.sourceDetails.summary.current.units, 840)
      const { result, durationMs, firstEventMs, acceptedMs } = await ask(owner, chat, 'SKU-A 还有多少库存？')
      assert.equal(result.evidence[0].data.inventory.available, 20)
      runs.push({ dashboard, durationMs, firstEventMs, acceptedMs })
    }
    return runs
  }))
  const runs = samples.flat()
  const metrics = Object.fromEntries(Object.keys(runs[0]).map(key => [key, stats(runs.map(row => row[key]))]))
  await save('performance', { concurrentSessions: 5, metrics, runs })
  console.log(JSON.stringify(metrics))
  assert.ok(metrics.dashboard.p95Ms <= 1000 && metrics.firstEventMs.p95Ms <= 2000 && metrics.durationMs.maxMs <= 45_000)
}

async function readback() {
  const evidence = JSON.parse(await readFile(argument, 'utf8'))
  const admin = await connect('atlas.admin')
  const ops = await connect('atlas.ops')
  const supervisor = await connect('atlas.supervisor')
  const original = await ready(admin, evidence.policy)
  const history = await ops.get(pathTo(`/agent/conversations/${evidence.stock.conversation}/messages`))
  const task = await ops.get(pathTo(`/agent/tasks/${evidence.risk.id}`))
  const approval = await supervisor.get(pathTo(`${execution}/${evidence.approval.id}`))
  const recall = await ops.post(pathTo('/knowledge/search'), { query: '补货制度目标库存覆盖', topK: 5, libraryId: original.libraryId })
  assert.equal(history.length, 3)
  assert.equal(task.result.focus, 'SUPPLY_RISK')
  assert.deepEqual(approval.receipt, evidence.approval.receipt)
  assert.ok(recall.references.some(ref => ref.versionId === original.version.id && ref.page === 2))
  console.log(JSON.stringify({ origin, sameReceipt: true, historicalTurns: history.length, originalVerified: true, retrievedPolicyPage: 2 }))
}

if (mode === 'smoke') await smoke()
if (mode === 'demo') await demo()
if (mode === 'real-core') await realCore()
if (mode === 'benchmark') await benchmark()
if (mode === 'readback') await readback()
if (mode === 'heartbeat') {
  const owner = await connect('atlas.ops')
  const chat = (await conversation(owner)).id
  const instance = await ask(owner, chat, 'SKU-A 的库存还能支撑多久？结合公司的补货制度和供应商交付周期，分析是否存在断货风险。',
    { allowUnavailable: true })
  const dashboard = await owner.get(pathTo('/dashboard'))
  assert.equal(dashboard.sourceDetails.summary.current.units, 840)
  await save('heartbeat', { id: instance.id, status: instance.status, comments: instance.comments, events: instance.events })
  assert.ok(instance.comments.some(comment => comment.type === 'heartbeat'), '当前请求没有持续到心跳间隔')
  console.log(JSON.stringify({ status: instance.status, comments: instance.comments, dashboard: 840 }))
}
if (mode === 'enqueue') {
  const queued = await queueFile(await connect('atlas.admin'), atlas, '库存管理', { libraryName: 'V1.0 恢复演示 ' + (argument ?? 'broker') })
  await save('queue-' + (argument ?? 'broker'), queued)
  console.log(JSON.stringify(queued))
}
if (mode === 'wait') {
  const queued = JSON.parse(await readFile(`${output}/queue-${argument ?? 'broker'}.json`, 'utf8'))
  console.log(JSON.stringify(await ready(await connect('atlas.admin'), queued)))
}
