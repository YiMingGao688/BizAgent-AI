import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { performance } from 'node:perf_hooks'

const origin = process.argv[2] ?? 'http://127.0.0.1:4185'
assert.match(origin, /^http:\/\/127\.0\.0\.1:\d{4,5}$/)
const password = process.env.BIZAGENT_EVAL_PASSWORD
assert.ok(password, '请从已核对的隔离实例注入本地测试口令。')
const file = await readFile('docs/eval/model-routing-holdout.json')
const suite = JSON.parse(file.toString('utf8'))
const runtime = await fetch(origin + '/api/runtime').then(response => response.json())
assert.equal(runtime.application, 'bizagent-ai')
assert.equal(runtime.profile, 'local')
assert.equal(runtime.model.mode, 'CONTROLLED')
assert.equal(runtime.embedding, 'TEST_128')
const query = '?' + new URLSearchParams(suite.shop)
const evaluationPath = 'backend/target/round10-verification'
await mkdir(evaluationPath, { recursive: true })

/** 本机真实 Session、CSRF 和 SSE 客户端。输出只保留授权的模型计量与公开测试证据。 */
class Session {
  cookies = new Map()

  async call(path, { method = 'GET', headers, body } = {}) {
    const outgoing = new Headers(headers)
    if (this.cookies.size) outgoing.set('cookie', [...this.cookies].map(([name, value]) => `${name}=${value}`).join('; '))
    const response = await fetch(origin + '/api' + path, { method, headers: outgoing, body, signal: AbortSignal.timeout(55_000) })
    for (const value of response.headers.getSetCookie()) {
      const match = /^([^=]+)=([^;]*)/.exec(value)
      if (match) this.cookies.set(match[1], match[2])
    }
    return response
  }

  async get(path, expected = 200) {
    const response = await this.call(path)
    assert.equal(response.status, expected, path)
    return response.json()
  }

  async send(path, payload, expected, method = 'POST') {
    const csrf = await this.get('/auth/csrf')
    const headers = { [csrf.headerName]: csrf.token }
    const form = payload instanceof URLSearchParams
    if (!form) headers['content-type'] = 'application/json'
    const response = await this.call(path, { method, headers, body: form ? payload : JSON.stringify(payload) })
    assert.equal(response.status, expected, `${method} ${path}`)
    return [200, 201, 202].includes(expected) ? response.json() : null
  }

  async login(username) {
    await this.send('/auth/login', new URLSearchParams({ username, password }), 204)
    const session = await this.get('/auth/me')
    assert.equal(session.tenant.id, suite.shop.tenantId)
    assert.equal(session.shop.id, suite.shop.shopId)
  }
}

const admin = new Session()
const operator = new Session()
await admin.login('atlas.admin')
await operator.login('atlas.ops')
const initial = await admin.get('/governance/overview' + query + '&simulated=true')
assert.deepEqual(initial.models.filter(item => item.available).map(item => item.spec.key).sort(), ['controlled', 'controlled-large'])
assert.ok(initial.models.filter(item => item.available).every(item => item.spec.simulated))

function containsComponent(nodes, type) {
  return nodes.some(node => node.type === type || containsComponent(node.children ?? [], type))
}

function selectEvidence(answer) {
  return Object.fromEntries((answer?.evidence ?? []).map(item => [item.tool, item.data]))
}

function atPath(value, path) {
  return path.split('.').reduce((node, key) => node?.[key], value)
}

function evaluate(turn, result, previous) {
  const answer = result.result
  const facts = selectEvidence(answer)
  const actual = (result.steps ?? []).filter(step => step.completed).map(step => step.tool).sort()
  const tools = JSON.stringify(actual) === JSON.stringify([...turn.tools].sort())
  const cited = facts.searchKnowledge?.knowledge?.references ?? []
  const source = !turn.citation || cited.some(item => Object.entries(turn.citation).every(([key, value]) => item[key] === value))
  const values = Object.entries(turn.values ?? {}).every(([path, value]) => atPath(facts, path) === value)
  const advice = turn.advice === undefined || answer?.advice?.quantity === turn.advice && answer.advice.status === 'SUGGESTED'
  const sameFacts = !turn.sameFactsAsPrevious || JSON.stringify(facts) === JSON.stringify(previous)
  const evidence = source && values && advice && sameFacts && turn.tools.every(tool => tool in facts)
  const ui = turn.ui ? containsComponent(answer?.ui?.nodes ?? [], turn.ui) : null
  const finished = result.status === 'SUCCEEDED' && answer?.status === (turn.status ?? 'ANSWER')
    && answer?.focus === turn.focus && answer?.analysisDate === suite.asOf
  return { finished, tools, evidence, ui, pass: finished && tools && evidence && ui !== false, focus: answer?.focus,
    references: cited.map(({ documentName, version, page }) => ({ documentName, version, page })),
    adviceQuantity: answer?.advice?.quantity ?? null, adviceStatus: answer?.advice?.status ?? null }
}

const rows = []
const guards = []
const strategies = [
  { name: 'FIXED_LOW', mode: 'FIXED', modelKey: 'controlled' },
  { name: 'FIXED_HIGH', mode: 'FIXED', modelKey: 'controlled-large' },
  { name: 'AUTO', mode: 'AUTO', modelKey: 'controlled' },
]
try {
  for (const strategy of strategies) {
    await admin.send('/governance/policy', { ...suite.shop, mode: strategy.mode, modelKey: strategy.modelKey }, 200, 'PUT')
    for (const scenario of suite.cases) {
      if (scenario.scopeOverride) {
        await operator.send('/agent/conversations', scenario.scopeOverride, scenario.expectedHttp)
        guards.push({ strategy: strategy.name, scenario: scenario.id, code: scenario.expectedHttp })
      }
      if (!scenario.turns) continue
      const conversation = await operator.send('/agent/conversations', suite.shop, 201)
      let previous
      for (const [index, turn] of scenario.turns.entries()) {
        const started = performance.now()
        const task = await operator.send(`/agent/conversations/${conversation.id}/tasks`, { ...suite.shop,
          clientRequestId: crypto.randomUUID(), question: turn.input }, 202)
        const taskPath = '/agent/tasks/' + task.id
        const events = await operator.call(taskPath + '/events' + query)
        assert.equal(events.status, 200)
        assert.equal(events.headers.get('X-BizAgent-Trace-Id'), task.id)
        const eventNames = [...(await events.text()).matchAll(/^event:\s*([^\r\n]+)$/gm)].map(match => match[1])
        const result = await operator.get(taskPath + query)
        const elapsed = Math.round(performance.now() - started)
        const trace = await admin.get('/governance/traces/' + task.id + query)
        const calls = trace.calls.filter(call => call.kind === 'CHAT' && call.status !== 'NOT_SENT')
        assert.ok(calls.every(call => call.simulated && call.currency === 'CNY'))
        rows.push({ strategy: strategy.name, scenario: scenario.id, turn: index + 1, traceId: task.id, ...evaluate(turn, result, previous),
          elapsedMs: elapsed, model: result.model.name, calls: calls.length,
          input: calls.reduce((sum, call) => sum + (call.inputTokens ?? 0), 0), output: calls.reduce((sum, call) => sum + (call.outputTokens ?? 0), 0),
          costCny: calls.reduce((sum, call) => sum + (call.estimatedCost ?? 0), 0),
          unknownUsage: calls.filter(call => call.inputTokens === null || call.outputTokens === null).length,
          fallback: trace.stages.some(stage => stage.stage === 'FALLBACK'), eventNames,
          route: trace.stages.find(stage => stage.stage === 'ROUTE')?.reason })
        previous = selectEvidence(result.result)
      }
    }
  }
} finally {
  await admin.send('/governance/policy', { ...suite.shop, mode: initial.policy.mode, modelKey: initial.policy.modelKey }, 200, 'PUT')
}

function quantile(values, fraction) { return values.sort((a, b) => a - b)[Math.ceil(values.length * fraction) - 1] ?? null }
function average(group, read) { return Number((group.reduce((sum, row) => sum + read(row), 0) / group.length).toFixed(8)) }
const summary = strategies.map(({ name }) => {
  const group = rows.filter(row => row.strategy === name)
  return { strategy: name, tasks: group.length, completed: group.filter(row => row.pass).length,
    toolsCorrect: group.filter(row => row.tools).length, evidenceValid: group.filter(row => row.evidence).length,
    uiPassed: group.filter(row => row.ui === true).length, uiTasks: group.filter(row => row.ui !== null).length,
    requests: group.reduce((sum, row) => sum + row.calls, 0), meanTokens: average(group, row => row.input + row.output),
    meanCostCny: average(group, row => row.costCny), p50Ms: quantile(group.map(row => row.elapsedMs), .5),
    p95Ms: quantile(group.map(row => row.elapsedMs), .95), fallbackAttempts: group.filter(row => row.fallback).length,
    models: group.reduce((totals, row) => ({ ...totals, [row.model]: (totals[row.model] ?? 0) + 1 }), {}) }
})
const output = { version: suite.version, sha256: createHash('sha256').update(file).digest('hex'), simulated: true, runtime, summary, guards, rows }
await writeFile(`${evaluationPath}/routing-comparison.json`, JSON.stringify(output, null, 2))
console.table(summary.map(({ models, ...columns }) => columns))
console.log('未通过的验收项', rows.filter(row => !row.pass).map(row => [row.strategy, row.scenario, row.turn, row.evidence, row.ui, row.focus]))
