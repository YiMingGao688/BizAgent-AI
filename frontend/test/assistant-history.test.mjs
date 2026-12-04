import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createPinia } from 'pinia'
import { createServer } from 'vite'
import { createRenderer } from 'vue'
import { createMemoryHistory, createRouter } from 'vue-router'

const root = fileURLToPath(new URL('..', import.meta.url))
const conversationId = 'd18dbd41-470d-4bef-8e33-5a56a736e7f2'
const base = '/agent/conversations/' + conversationId
const model = { mode: 'CONTROLLED', name: '受控测试' }
let vite, http, useAuthStore, useAssistantWorkspace

before(async () => {
  vite = await createServer({
    root,
    configFile: false,
    resolve: { alias: { '@': fileURLToPath(new URL('../src', import.meta.url)) } },
    server: { middlewareMode: true, watch: null, ws: false },
  })
  ;({ http } = await vite.ssrLoadModule('/src/shared/http.ts'))
  ;({ useAuthStore } = await vite.ssrLoadModule('/src/features/iam/authStore.ts'))
  ;({ useAssistantWorkspace } = await vite.ssrLoadModule('/src/features/assistant/useAssistantWorkspace.ts'))
})
after(() => vite?.close())

function task(id) {
  return { id, conversationId, status: 'SUCCEEDED', model, question: id, steps: [], result: null, sequence: 2 }
}

async function mountWorkspace(t, withPresentation = false) {
  const records = Array.from({ length: 90 }, (_, index) => task('history-' + index))
  const bar = { version: 1, nodes: [{ type: 'bar', view: 'periodUnits', title: '两期支付销量', dataRef: 'same-source' }] }
  const table = { ...bar, nodes: bar.nodes.map(node => ({ ...node, type: 'table' })) }
  if (withPresentation) records[0].result = { ui: bar }
  const offsets = []
  const posted = Promise.withResolvers()
  const releasePost = Promise.withResolvers()
  const releasePage = Promise.withResolvers()
  const presentationRequested = Promise.withResolvers()
  const releasePresentation = Promise.withResolvers()
  const oldAdapter = http.defaults.adapter
  let submissions = 0
  http.defaults.adapter = async config => {
    const respond = (data, headers = {}) => ({ data, headers, status: 200, statusText: 'OK', config })
    switch (config.url) {
      case '/agent/status': return respond(model)
      case '/agent/conversations': return respond([])
      case '/auth/csrf': return respond({ headerName: 'X-CSRF-TOKEN', token: 'fixture' })
      case base + '/messages': {
        const { offset } = config.params
        offsets.push(offset)
        // 服务端先读取这一页，测试可令响应晚于后发的提问返回。
        const page = records.slice(offset, offset + 40)
        const next = offset + 40 < records.length ? { 'x-bizagent-next-offset': String(offset + 40) } : {}
        if (offset > 0) await releasePage.promise
        return respond(page, next)
      }
      case base + '/tasks': {
        submissions++
        posted.resolve()
        await releasePost.promise
        const created = task('new-turn')
        records.unshift(created)
        return respond(created)
      }
      case base + '/tasks/history-0/presentation/TABLE':
        presentationRequested.resolve(config.params)
        await releasePresentation.promise
        return respond(table)
      default: throw new Error('Unexpected request ' + config.url)
    }
  }
  const pinia = createPinia()
  const auth = useAuthStore(pinia)
  auth.mode = 'local'
  auth.session = { userId: 7, tenant: { id: 1 }, shop: { id: 11 }, permissions: ['dashboard:read'] }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/', name: 'assistant', component: { render: () => null } }],
  })
  await router.push('/')
  const host = createRenderer({ createComment: () => ({}), insert() {}, remove() {} })
  globalThis.window = { addEventListener() {}, removeEventListener() {} }
  let workspace
  const app = host.createApp({
    setup() {
      workspace = useAssistantWorkspace()
      return () => null
    },
  }).use(pinia).use(router)
  app.mount({})
  t.after(() => {
    app.unmount()
    delete globalThis.window
    http.defaults.adapter = oldAdapter
  })
  await workspace.select(conversationId)
  assert.equal(workspace.olderTurns.value, true)
  assert.equal(workspace.modelReady.value, true)
  return { workspace, offsets, posted, releasePost, releasePage, submissions: () => submissions,
    auth, presentationRequested, releasePresentation }
}

test('提问先发出时，历史分页等提交完成并使用已推进的游标', { timeout: 6_000 }, async t => {
  const { workspace, offsets, posted, releasePost, releasePage } = await mountWorkspace(t)
  const sending = workspace.send('库存有多少？')
  await posted.promise
  const earlier = workspace.loadHistory(true)
  releasePost.resolve()
  await sending
  releasePage.resolve()
  await earlier
  assert.deepEqual(offsets, [0])
  await workspace.loadHistory(true)
  assert.deepEqual(offsets, [0, 41])
  assert.equal(workspace.turns.value.length, 81)
  assert.equal(workspace.turns.value[0].id, 'history-79')
  assert.equal(workspace.turns.value.at(-1).id, 'new-turn')
})

test('历史分页先发出时，提问等分页结束并保留下一页位置', { timeout: 6_000 }, async t => {
  const { workspace, offsets, releasePost, releasePage, submissions } = await mountWorkspace(t)
  const earlier = workspace.loadHistory(true)
  await workspace.send('库存有多少？')
  assert.equal(submissions(), 0)
  releasePage.resolve()
  await earlier
  releasePost.resolve()
  await workspace.send('库存有多少？')
  await workspace.loadHistory(true)
  assert.equal(submissions(), 1)
  assert.deepEqual(offsets, [0, 40, 81])
  assert.equal(workspace.turns.value.length, 91)
  assert.equal(workspace.turns.value.at(-1).id, 'new-turn')
})

test('选店后丢弃旧范围返回的展示布局，即使重新打开同一条历史答复', { timeout: 6_000 }, async t => {
  const { workspace, auth, presentationRequested, releasePresentation } = await mountWorkspace(t, true)
  const switching = workspace.present('history-0', 'TABLE')
  assert.deepEqual(await presentationRequested.promise, { tenantId: 1, shopId: 11 })
  auth.session = { ...auth.session, shop: { id: 12 } }
  assert.equal(workspace.turns.value.length, 0)
  auth.session = { ...auth.session, shop: { id: 11 } }
  await workspace.select(conversationId)
  releasePresentation.resolve()
  await switching
  assert.equal(workspace.turns.value.at(-1).result.ui.nodes[0].type, 'bar')
  assert.equal(workspace.presenting.value, false)
})
