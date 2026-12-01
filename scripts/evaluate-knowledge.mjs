import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import path from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'

const [origin, command, mode = 'test', suite = 'holdout', strategyList] = process.argv.slice(2)
assert.match(origin ?? '', /^http:\/\/127\.0\.0\.1:\d{4,5}$/)
assert.ok(['seed', 'eval'].includes(command) && ['test', 'real', 'real-all'].includes(mode))
assert.ok(['development', 'holdout'].includes(suite))
const real = mode !== 'test'
assert.ok(!real || suite === 'holdout', '真实请求仅运行获准的冻结评估集')
const allowed = ['DENSE', 'KEYWORD', 'HYBRID', 'HYBRID_RERANK', 'REWRITE_HYBRID_RERANK']
const strategies = strategyList?.split(',') ?? allowed
assert.ok(strategies.length && new Set(strategies).size === strategies.length && strategies.every(value => allowed.includes(value)))
const output = process.env.BIZAGENT_RAG_EVAL_OUTPUT ?? 'backend/target/round9-verification'
await mkdir(output, { recursive: true })
const runtime = await fetch(origin + '/api/runtime').then(response => response.json())
assert.equal(runtime.application, 'bizagent-ai')
assert.equal(runtime.profile, 'local')
assert.equal(runtime.embedding, real ? 'text-embedding-v4' : 'TEST_128')
const password = process.env.BIZAGENT_EVAL_PASSWORD
assert.ok(password, '请安全注入隔离开发账号口令')
const corpus = await readFile('docs/eval/rag-corpus.json')
const catalog = JSON.parse(corpus)
const roles = { atlas: [1, 11], boreal: [2, 21] }

class Session {
  cookies = new Map()

  /** 保留会话轮换及 CSRF，绝不记录请求头或凭据。 */
  async call(resource, init = {}, expected = 200) {
    const headers = new Headers(init.headers)
    if (this.cookies.size) headers.set('cookie', [...this.cookies].map(([name, value]) => name + '=' + value).join('; '))
    const response = await fetch(origin + '/api' + resource, { ...init, headers, signal: AbortSignal.timeout(55_000) })
    for (const cookie of response.headers.getSetCookie()) {
      const match = /^([^=]+)=([^;]*)/.exec(cookie)
      if (match) this.cookies.set(match[1], match[2])
    }
    assert.equal(response.status, expected, init.method + ' ' + resource)
    return response
  }

  async json(resource) { return this.call(resource).then(response => response.json()) }

  async post(resource, payload, expected = 200) {
    const csrf = await this.json('/auth/csrf')
    const headers = { [csrf.headerName]: csrf.token }
    let body = payload
    if (!(payload instanceof FormData || payload instanceof URLSearchParams)) {
      headers['content-type'] = 'application/json'
      body = JSON.stringify(payload)
    }
    return this.call(resource, { method: 'POST', headers, body }, expected)
  }

  async logIn(tenant, role = 'admin') {
    await this.post('/auth/login', new URLSearchParams({ username: tenant + '.' + role, password }), 204)
    const session = await this.json('/auth/me')
    assert.equal(session.tenant.id, roles[tenant][0])
    if (role === 'admin') assert.ok(session.permissions.includes('knowledge:manage'))
    return '?tenantId=' + session.tenant.id + '&shopId=' + session.shop.id
  }
}

const connections = {}
for (const tenant of Object.keys(roles)) {
  const client = new Session()
  const scope = await client.logIn(tenant)
  const name = 'RAG 评估资料 · ' + mode.toUpperCase()
  let library = (await client.json('/knowledge/libraries' + scope)).find(item => item.name === name)
  if (command === 'seed' && !library) {
    library = await client.post('/knowledge/libraries' + scope, { name, adminOnly: false }, 201).then(response => response.json())
  }
  assert.ok(library, '请先导入和核对评估语料 ' + tenant)
  connections[tenant] = { client, scope, library }
}

async function activeDocs({ client, library, scope }) {
  return client.json('/knowledge/libraries/' + library.id + '/documents' + scope)
}

async function waitVersion(conn, created, version) {
  const start = Date.now()
  while (Date.now() - start < 65_000) {
    const doc = await conn.client.json('/knowledge/documents/' + created.id + conn.scope)
    const item = doc.versions.find(value => value.version === version)
    if (item?.status === 'READY') return item
    assert.notEqual(item?.status, 'FAILED', created.name + ' 入库失败 ' + item?.error)
    await delay(300)
  }
  throw new Error('评估版本入库超时 ' + created.name)
}

if (command === 'seed') {
  const indexed = {}
  for (const [tenant, conn] of Object.entries(connections)) {
    const { client, scope, library } = conn
    for (const item of catalog[tenant]) {
      const name = item.name + '.pdf'
      const found = (await activeDocs(conn)).find(doc => doc.name === name)
      if (found?.versions.some(v => v.version === item.version && ['READY', 'RETIRED'].includes(v.status))) continue
      const payload = new FormData()
      payload.append('file', new Blob([await readFile(path.join(output, 'corpus', tenant, item.name + '-v' + item.version + '.pdf'))],
        { type: 'application/pdf' }), name)
      if (!found && mode === 'real' && tenant === 'atlas' && item.name === '旗舰店补货制度') payload.append('policy', 'true')
      const endpoint = found ? '/knowledge/documents/' + found.id + '/versions' : '/knowledge/libraries/' + library.id + '/documents'
      const created = await client.post(endpoint + scope, payload, 202).then(response => response.json())
      const finished = await waitVersion(conn, created, item.version)
      assert.equal(finished.pages, item.pages.length, name + ' PDF 页数')
      assert.equal(finished.vectorSpace, real ? 'QWEN3_V4_1024' : 'TEST_128')
      console.log('入库', tenant, name, 'v' + item.version, finished.chunks + ' 切片')
    }
    const rebuild = await client.post('/knowledge/libraries/' + library.id + '/keyword-index' + scope, {})
      .then(response => response.json())
    assert.equal(rebuild.errorCode, null)
    assert.equal(rebuild.remaining, 0, '所有评估版本的关键词索引必须完成')
    indexed[tenant] = (await activeDocs(conn)).map(doc => ({
      id: doc.id, name: doc.name, activeVersionId: doc.activeVersionId, versions: doc.versions,
    }))
  }
  await writeFile(path.join(output, 'index-' + mode + '.json'), JSON.stringify(indexed, null, 2))
  process.exit(0)
}

const frozenInput = await readFile('docs/eval/rag-' + suite + '.json')
const frozen = JSON.parse(frozenInput)
const cases = mode === 'real' ? frozen.filter(item => item.online) : frozen
const locator = hit => [hit.documentName ?? hit.document, hit.version, hit.page].join('/')
const records = []
const boundaries = {}
for (const [tenant, conn] of Object.entries(connections)) {
  const docs = await activeDocs(conn)
  conn.valid = new Set(docs.map(doc => doc.activeVersionId))
  if (tenant === 'atlas') {
    const retired = docs.find(doc => doc.name === '发布换版手册.pdf')?.versions.find(version => version.status === 'RETIRED')
    assert.ok(retired)
    const old = await conn.client.call('/knowledge/versions/' + retired.id + '/file' + conn.scope, {}, 404)
    boundaries.retiredFile = old.status
  }
}
const atlas = connections.atlas
const boreal = connections.boreal
const foreign = await atlas.client.post('/knowledge/search/debug' + atlas.scope,
  { libraryId: boreal.library.id, strategy: 'HYBRID', query: 'BOREAL-Q61', topK: 5 }, 404)
boundaries.foreignLibrary = foreign.status
const operator = new Session()
const opsScope = await operator.logIn('atlas', 'ops')
const forbidden = await operator.post('/knowledge/search/debug' + opsScope,
  { libraryId: atlas.library.id, strategy: 'KEYWORD', query: '补货执行', topK: 5 }, 403)
boundaries.operatorDebug = forbidden.status

for (const scenario of cases) {
  const { scope, client, library, valid } = connections[scenario.tenant]
  for (const strategy of strategies) {
    const report = await client.post('/knowledge/search/debug' + scope, {
      libraryId: library.id, query: scenario.query, strategy, topK: 5, topic: scenario.topic ?? null,
    }).then(response => response.json())
    const stages = [report.vectorRanks, report.keywordRanks, report.fusedRanks, report.rerankRanks, report.result.references]
    const invalid = stages.flat().filter(hit => !valid.has(hit.versionId))
    const responses = report.result.references
    assert.equal(new Set(responses.map(hit => hit.chunkId)).size, responses.length, '切片重复')
    records.push({ caseId: scenario.id, category: scenario.category, strategy,
      status: report.result.status, notices: report.result.notices, usage: report.modelCalls,
      ms: report.stageMs, rewritten: report.rewrittenQuery,
      expected: scenario.expected.map(locator), ranks: responses.map(locator),
      invalid: invalid.map(hit => hit.versionId),
      firstFused: report.fusedRanks.slice(0, 5), firstReranked: report.rerankRanks.slice(0, 5),
    })
  }
  if (records.length % 30 === 0 || mode === 'real') console.log('已评估', scenario.id, records.length, '次检索')
}

function percentile(data, fraction) {
  const ordered = data.toSorted((a, b) => a - b)
  return ordered[Math.max(0, Math.ceil(ordered.length * fraction) - 1)] ?? null
}

/** 相关性按真实文档、版本和物理页判定。不到 5 个结果时剩余位置按未命中计。 */
function summarize(strategy) {
  const selected = records.filter(record => record.strategy === strategy)
  const positive = selected.filter(record => record.expected.length)
  const negative = selected.filter(record => !record.expected.length)
  const irrelevant = negative.filter(record => record.category === 'unrelated')
  const rate = (rows, value) => rows.length ? rows.reduce((sum, row) => sum + value(row), 0) / rows.length : null
  const hits = row => new Set(row.ranks.filter(rank => row.expected.includes(rank))).size
  const first = row => row.ranks.findIndex(rank => row.expected.includes(rank)) + 1
  const usage = selected.flatMap(record => record.usage)
  return {
    strategy, cases: selected.length, positive: positive.length, negative: negative.length,
    recall5: rate(positive, row => hits(row) / row.expected.length),
    mrr5: rate(positive, row => first(row) ? 1 / first(row) : 0),
    precision5: rate(positive, row => hits(row) / 5),
    unrelatedRefused: rate(irrelevant, row => Number(row.status === 'EMPTY')),
    negativeRefused: rate(negative, row => Number(row.status === 'EMPTY')),
    unavailable: selected.filter(row => row.status === 'UNAVAILABLE').length,
    unauthorizedOrRetired: selected.reduce((total, row) => total + row.invalid.length, 0),
    p50: percentile(selected.map(row => row.ms.total), 0.5),
    p95: percentile(selected.map(row => row.ms.total), 0.95),
    rewrites: selected.filter(row => row.rewritten !== null).length,
    notices: [...new Set(selected.flatMap(row => row.notices))],
    usage: Object.fromEntries(['embedding', 'rewrite', 'rerank'].map(stage => {
      const calls = usage.filter(call => call.stage === stage)
      const input = calls.reduce((sum, call) => sum + (call.inputTokens ?? 0), 0)
      const output = calls.reduce((sum, call) => sum + (call.outputTokens ?? 0), 0)
      return [stage, { requests: calls.length, successful: calls.filter(call => call.outcome === 'OK').length,
        inputTokens: input, outputTokens: output, unknownUsage: calls.filter(call => call.inputTokens === null).length,
        estimatedCny: stage === 'rewrite' ? null : input * 0.5 / 1_000_000,
        deepSeekPeakUsdCeiling: stage === 'rewrite' ? (input * 0.3 + output * 1.2) / 1_000_000 : null }]
    })),
  }
}

const metrics = strategies.map(summarize)
const sha256 = content => createHash('sha256').update(content).digest('hex')
await writeFile(path.join(output, 'metrics-' + mode + '-' + suite + '.json'),
  JSON.stringify({ mode, suite, runtime, cases: cases.length, corpusSha256: sha256(corpus),
    questionsSha256: sha256(frozenInput), boundaries, metrics, records }, null, 2))
console.table(metrics.map(({ strategy, recall5, mrr5, precision5, unrelatedRefused, unauthorizedOrRetired, p50, p95 }) =>
  ({ strategy, recall5, mrr5, precision5, unrelatedRefused, unauthorizedOrRetired, p50, p95 })))
assert.ok(records.every(row => row.invalid.length === 0), '调试轨迹或最终引用包含无效版本')
