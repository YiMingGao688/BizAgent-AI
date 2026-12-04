<script setup lang="ts">
import {
  ArrowUp, Check, ChevronDown, ChevronRight, Clock3, Database, LoaderCircle, MessageSquare,
  PanelLeftClose, PanelLeftOpen, Pencil, Plus, RotateCcw, Sparkles, Square, Trash2,
} from 'lucide-vue-next'
import { computed, nextTick, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Button } from '@/components/ui/button'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '@/components/ui/select'
import AppHeader from '@/layouts/AppHeader.vue'
import AppSidebar from '@/layouts/AppSidebar.vue'
import ReplenishmentPreviewButton from '@/features/execution/ReplenishmentPreviewButton.vue'
import SchemaRenderer from './ui/SchemaRenderer.vue'
import { activeTask, prompts, toolLabels, type Conversation, type ModelState, type ToolStep } from './contracts'
import { useAssistantWorkspace } from './useAssistantWorkspace'

const route = useRoute()
const router = useRouter()
const {
  auth, scope, scopeKey, blocked, model, displayModel, modelOptions, selectedModel, modelReady, conversations, turns, pending, chosen, selectedTitle,
  error, question, canSend, loading, loadingList, submitting, presenting, stopping, link, olderTurns, moreConversations, paging,
  select, loadHistory, fetchList, fetchModel, newConversation, editConversation, send, stop, reconnect, present,
} = useAssistantWorkspace()
const collapsed = ref(false)
const historyCollapsed = ref(window.matchMedia('(max-width: 820px)').matches)
const composer = ref<HTMLTextAreaElement | null>(null)
const messageScroll = ref<HTMLElement | null>(null)
const editDialog = ref<HTMLDialogElement | null>(null)
const editInput = ref<HTMLInputElement | null>(null)
const picked = ref<Conversation | null>(null)
const editKind = ref<'rename' | 'delete'>('rename')
const titleInput = ref('')
const editing = ref(false)
const headerResults = [
  { id: 'assistant', label: 'AI 对话', detail: '输入经营或库存问题', target: 'assistant-question' },
  { id: 'dashboard', label: '经营工作台', detail: '查看经营指标和异常提醒', target: 'dashboard-intro' },
]
const samples = [
  { ...prompts[4], label: '查看库存' },
  { ...prompts[1], label: '了解销售表现' },
  { ...prompts[3], label: '定位销量变化' },
  { ...prompts[0], label: '分析近期经营' },
]
const problems: Record<string, string> = {
  TIMED_OUT: '分析超时。可以缩小查询范围后重试。',
  CANCELLED: '已停止生成。',
  INTERRUPTED: '服务重启时分析中断，可以重试。',
  DENIED: '本轮权限或店铺范围已变化。',
  REJECTED_TOOL: '本轮工具参数未通过校验，请修改问题。',
  TOOL_LIMIT: '本轮达到工具调用上限，请缩小查询范围。',
  INVALID_RESULT: '本轮证据未通过核验，请尝试换一种问法。',
  SKU_NOT_FOUND: '当前店铺没有找到该 SKU，请检查编码。',
  MODEL_UNAVAILABLE: '经营助手暂不可用，仍可在工作台查询经营数据。',
  MODEL_BUDGET_EXCEEDED: '当前模型预算不足，本次分析已停止。',
  CAPACITY: '分析请求较多，请稍后重试。',
}
const modelLabel = computed(() => {
  if (pending.value) return '分析中 · 结果标注实际模型'
  if (model.value?.mode === 'UNAVAILABLE' && auth.runtime?.modelMode === 'deepseek') return 'DeepSeek 暂不可用'
  return displayModel.value ? modelName(displayModel.value) : '正在读取模型'
})
const activityDate = new Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric', timeZone: 'Asia/Shanghai' })

function choose(text: string) {
  if (!scope.value || pending.value) return
  question.value = text
  composer.value?.focus()
}

function navigate(target: string) {
  if (target === 'assistant-question') composer.value?.focus()
  else void router.push({ name: 'dashboard', hash: '#' + target })
}

function foldOnMobile() {
  if (window.matchMedia('(max-width: 820px)').matches) historyCollapsed.value = true
}

async function startConversation() {
  await newConversation()
  foldOnMobile()
  await nextTick()
  composer.value?.focus()
}

function openEditor(item: Conversation, kind: 'rename' | 'delete') {
  picked.value = item
  titleInput.value = item.title
  editKind.value = kind
  editDialog.value?.showModal()
  if (kind === 'rename') void nextTick(() => editInput.value?.select())
}

async function applyEdit() {
  if (!picked.value || editing.value) return
  editing.value = true
  try {
    const changed = await editConversation(picked.value.id, editKind.value === 'rename' ? titleInput.value : undefined)
    if (changed) editDialog.value?.close()
  } finally {
    editing.value = false
  }
}

function toolRows(steps: ToolStep[]) {
  return [...new Map(steps.map(step => [step.invocation, step])).values()]
}

function modelName(current: ModelState) {
  return current.mode === 'CONTROLLED' ? `${current.name ?? '可控模型'} · 本地测试` : current.name ?? '模型不可用'
}

function restoreAccess() {
  window.location.reload()
}

watch([() => route.query.prompt, scopeKey], async ([key]) => {
  const sample = prompts.find(item => item.id === key)
  if (sample && scope.value && !chosen.value) {
    await nextTick()
    choose(sample.question)
  }
}, { immediate: true })

watch(scopeKey, () => editDialog.value?.close())
watch([chosen, turns], async ([id, rows], [previousId, previousRows]) => {
  const area = messageScroll.value
  const nearEnd = !area || area.scrollHeight - area.clientHeight - area.scrollTop < 90
  const newTurn = rows.at(-1)?.id !== previousRows.at(-1)?.id
  await nextTick()
  if (messageScroll.value && (id !== previousId || newTurn || nearEnd)) {
    messageScroll.value.scrollTop = messageScroll.value.scrollHeight
  }
}, { flush: 'pre' })
</script>

<template>
  <div class="app-shell assistant-shell" :class="{ 'rail-collapsed': collapsed }">
    <AppSidebar :collapsed="collapsed" @toggle="collapsed = !collapsed" @home="navigate('dashboard-intro')" />
    <div class="app-main assistant-main">
      <AppHeader title="AI 对话" section="" :shop="auth.session?.shop?.name ?? '未选店铺'"
        :results="headerResults" @navigate="navigate" />
      <main v-if="blocked" class="assistant-denied">
        <section class="surface-card denied-card" role="alert">
          <h1>当前范围的经营助手不可访问</h1>
          <p>请确认当前账号的租户、店铺与经营查询权限。</p>
          <div>
            <Button variant="outline" type="button" @click="restoreAccess">重新检查权限</Button>
            <RouterLink :to="{ name: 'dashboard' }">返回工作台</RouterLink>
          </div>
        </section>
      </main>
      <main v-else class="assistant-space" :class="{ 'history-collapsed': historyCollapsed }">
        <aside class="assistant-history" aria-label="历史对话">
          <div class="history-heading">
            <button class="icon-control history-toggle" type="button" :aria-expanded="!historyCollapsed"
              aria-controls="assistant-history-content" :aria-label="historyCollapsed ? '展开历史对话' : '折叠历史对话'"
              :title="historyCollapsed ? '展开历史对话' : '折叠历史对话'" @click="historyCollapsed = !historyCollapsed">
              <PanelLeftOpen v-if="historyCollapsed" :size="18" /><PanelLeftClose v-else :size="18" />
            </button>
            <span v-if="!historyCollapsed">历史对话</span>
          </div>
          <button type="button" class="history-new" :class="{ compact: historyCollapsed }" aria-label="新建对话"
            title="新建对话" :disabled="submitting" @click="startConversation">
            <Plus :size="17" aria-hidden="true" /><span v-if="!historyCollapsed">新建对话</span>
          </button>
          <div v-if="!historyCollapsed" id="assistant-history-content" class="history-scroll">
            <p v-if="loadingList && !conversations.length" class="history-empty" role="status">正在读取对话…</p>
            <p v-else-if="!conversations.length" class="history-empty">暂无历史对话</p>
            <ul v-else>
              <li v-for="item in conversations" :key="item.id" class="history-row" :class="{ selected: chosen === item.id }">
                <button class="history-item" type="button" :aria-current="chosen === item.id ? 'true' : undefined"
                  :title="item.title" @click="select(item.id); foldOnMobile()">
                  <MessageSquare :size="15" aria-hidden="true" />
                  <span class="history-name">{{ item.title }}</span>
                  <time v-if="chosen !== item.id" :datetime="item.updatedAt">{{ activityDate.format(new Date(item.updatedAt)) }}</time>
                </button>
                <div class="history-actions">
                  <button class="icon-control" type="button" :aria-label="'重命名 ' + item.title" title="重命名"
                    @click="openEditor(item, 'rename')"><Pencil :size="13" /></button>
                  <button class="icon-control history-delete" type="button" :aria-label="'删除 ' + item.title" title="删除"
                    @click="openEditor(item, 'delete')"><Trash2 :size="14" /></button>
                </div>
              </li>
            </ul>
            <button v-if="moreConversations" class="show-earlier" type="button" :disabled="loadingList" @click="fetchList(true)">更多对话</button>
          </div>
        </aside>

        <section class="chat-workspace" aria-label="AI 经营助手">
          <header class="chat-toolbar">
            <div class="chat-leading">
              <div class="mobile-chat-actions">
                <button class="icon-control" type="button" aria-label="展开历史对话" title="展开历史对话"
                  :aria-expanded="!historyCollapsed" @click="historyCollapsed = !historyCollapsed">
                  <PanelLeftOpen :size="17" />
                </button>
                <button class="icon-control" type="button" aria-label="新建对话" title="新建对话" :disabled="submitting"
                  @click="startConversation"><Plus :size="17" /></button>
              </div>
              <div class="chat-title">
                <h1>AI 经营助手</h1>
                <p v-if="chosen" class="current-title">{{ selectedTitle }}</p>
              </div>
            </div>
            <div class="chat-context">
              <span class="context-shop">{{ auth.session?.shop?.name }}</span>
              <span class="model-label" :title="auth.runtime ? '后端 ' + auth.runtime.version + ' · ' + auth.runtime.port : undefined">
                <span class="model-dot" :class="{ unavailable: model?.mode === 'UNAVAILABLE' }"></span>{{ modelLabel }}
              </span>
            </div>
          </header>
          <div ref="messageScroll" class="chat-scroll" aria-label="对话消息" tabindex="0">
            <div v-if="loading && !turns.length" class="chat-loading" role="status"><LoaderCircle :size="19" class="spinning" />正在读取会话</div>
            <div v-else-if="!turns.length && !olderTurns" class="chat-empty">
              <div class="assistant-mark"><Sparkles :size="23" aria-hidden="true" /></div>
              <h2>今天想了解哪些经营数据？</h2>
              <p>查询当前店铺的销售、商品变化或库存。</p>
              <div class="chat-samples">
                <button v-for="sample in samples" :key="sample.id" class="sample-button" type="button" @click="choose(sample.question)">
                  <span><strong>{{ sample.label }}</strong><span>{{ sample.question }}</span></span>
                  <ChevronRight :size="15" aria-hidden="true" />
                </button>
              </div>
            </div>
            <div v-else class="chat-thread" aria-live="polite">
              <button v-if="olderTurns" class="show-earlier" type="button" :disabled="paging || submitting" @click="loadHistory(true)">
                {{ paging ? '读取中…' : '加载更早消息' }}
              </button>
              <article v-for="turn in turns" :key="turn.id" class="chat-turn">
                <p class="user-message">{{ turn.question }}</p>
                <div class="assistant-message">
                  <span class="turn-mark" aria-hidden="true"><Sparkles :size="16" /></span>
                  <div class="assistant-message-body">
                    <div v-if="activeTask(turn)" class="task-progress" role="status">
                      <p><LoaderCircle :size="15" class="spinning" aria-hidden="true" />
                        {{ turn.status === 'ACCEPTED' ? '已受理，准备分析' : '正在分析问题' }}</p>
                      <ul v-if="turn.steps.length">
                        <li v-for="step in toolRows(turn.steps)" :key="step.invocation">
                          <Check v-if="step.completed" :size="14" aria-hidden="true" />
                          <LoaderCircle v-else :size="14" class="spinning" aria-hidden="true" />
                          {{ toolLabels[step.tool] }}{{ step.completed ? '已完成' : '查询中' }}
                        </li>
                      </ul>
                    </div>
                    <SchemaRenderer v-if="turn.result" :answer="turn.result" :latest="turn.id === turns.at(-1)?.id"
                      :presenting="presenting" @present="present(turn.id, $event)">
                      <p v-if="turn.result.status === 'ANSWER'" class="response-meta">
                        {{ turn.result.scope.shopName }} · 统计基准日 {{ turn.result.analysisDate }} · {{ modelName(turn.result.model) }}
                      </p>
                    </SchemaRenderer>
                    <ReplenishmentPreviewButton v-if="scope && turn.status === 'SUCCEEDED' &&
                      turn.result?.advice?.status === 'SUGGESTED' && auth.session?.permissions.includes('replenishment:submit')"
                      :key="scopeKey + turn.id" :scope="scope" :task-id="turn.id" />
                    <div v-if="!turn.result && !activeTask(turn)" class="task-outcome">
                      <p>{{ problems[turn.error ?? turn.status] ?? '分析暂时无法完成，请重试。' }}</p>
                      <button class="retry-button" type="button" :disabled="!!pending || submitting || !modelReady"
                        @click="send(turn.question)"><RotateCcw :size="14" aria-hidden="true" />重试</button>
                    </div>
                  </div>
                </div>
              </article>
            </div>
          </div>
          <footer class="composer-region">
            <p v-if="error" class="composer-error" role="alert">{{ error }}</p>
            <div v-if="link === 'recovering'" class="connection-notice" role="status">
              <Clock3 :size="15" aria-hidden="true" />正在恢复原任务连接
              <button type="button" @click="reconnect">立即恢复</button>
            </div>
            <div v-if="model?.mode === 'UNAVAILABLE'" class="connection-notice">
              模型暂不可用。<button type="button" @click="fetchModel">重新检查</button>
              <RouterLink :to="{ name: 'dashboard' }">返回工作台</RouterLink>
            </div>
            <form class="assistant-form" @submit.prevent="send()">
              <label class="sr-only" for="assistant-question">经营问题</label>
              <textarea id="assistant-question" ref="composer" v-model="question" rows="2" maxlength="400"
                placeholder="输入当前店铺的经营问题…" @keydown.ctrl.enter.prevent="send()" />
              <div class="composer-actions">
                <span class="composer-mode"><Database :size="14" aria-hidden="true" />数据库模拟数据</span>
                <Select v-if="modelOptions.length" v-model="selectedModel" :disabled="!!pending || submitting">
                  <SelectTrigger class="model-choice" aria-label="本次对话模型"><SelectValue /></SelectTrigger>
                  <SelectContent><SelectItem value="default">租户首选模型</SelectItem>
                    <SelectItem v-for="option in modelOptions" :key="option.key" :value="option.key">{{ option.name }}{{ option.simulated ? ' · 测试' : '' }}</SelectItem>
                  </SelectContent>
                </Select>
                <Button v-if="pending" type="button" variant="outline" :disabled="stopping" @click="stop">
                  <Square :size="14" aria-hidden="true" />停止生成
                </Button>
                <Button v-else type="submit" :disabled="!canSend">
                  <LoaderCircle v-if="submitting" :size="16" class="spinning" aria-hidden="true" />
                  <ArrowUp v-else :size="16" aria-hidden="true" />发送
                </Button>
              </div>
            </form>
          </footer>
        </section>
      </main>
    </div>

    <dialog ref="editDialog" class="conversation-dialog" aria-labelledby="conversation-dialog-title">
      <form @submit.prevent="applyEdit">
        <h2 id="conversation-dialog-title">{{ editKind === 'rename' ? '重命名对话' : '删除对话' }}</h2>
        <template v-if="editKind === 'rename'">
          <label for="conversation-title">对话名称</label>
          <input id="conversation-title" ref="editInput" v-model="titleInput" maxlength="80" required />
        </template>
        <p v-else>删除「{{ picked?.title }}」及其全部消息？</p>
        <p v-if="error" class="composer-error" role="alert">{{ error }}</p>
        <div class="dialog-actions">
          <Button type="button" variant="outline" @click="editDialog?.close()">取消</Button>
          <Button type="submit" :disabled="editing || (editKind === 'rename' && !titleInput.trim())">
            {{ editKind === 'rename' ? '保存' : '删除' }}
          </Button>
        </div>
      </form>
    </dialog>
  </div>
</template>

<style scoped>
.assistant-shell { height: 100dvh; min-height: 0; overflow: hidden; }
.assistant-main { min-height: 0; display: grid; grid-template: auto minmax(0, 1fr) / minmax(0, 1fr); }
.assistant-space {
  min-height: 0; min-width: 0; display: grid; grid-template-columns: clamp(200px, 18vw, 252px) minmax(0, 1fr); gap: 14px;
  padding: 14px; position: relative;
}
.assistant-space.history-collapsed { grid-template-columns: 54px minmax(0, 1fr); }
.assistant-history, .chat-workspace {
  min-height: 0; min-width: 0; border: 1px solid var(--line); border-radius: 16px; overflow: hidden;
}
.assistant-history { display: grid; grid-template-rows: auto auto minmax(0, 1fr); background: #f8faff; padding: 12px 10px 8px; }
.history-collapsed .assistant-history { padding-inline: 7px; }
.history-heading { display: flex; align-items: center; gap: 8px; color: var(--ink); font-size: var(--type-small); font-weight: 650; margin-bottom: 9px; }
.icon-control { display: grid; place-items: center; flex: none; width: 32px; height: 32px; border-radius: 8px; color: var(--muted); }
.icon-control:hover { background: var(--brand-soft); color: var(--brand-text); }
.history-new {
  display: flex; align-items: center; gap: 8px; width: 100%; min-height: 38px; padding: 5px 9px; background: white;
  border: 1px solid var(--line); border-radius: 9px; color: var(--text); font-weight: 600; margin-bottom: 10px;
}
.history-new:hover { border-color: var(--brand); color: var(--brand-text); }
.history-new.compact { justify-content: center; padding-inline: 0; }
.history-scroll { min-height: 0; overflow: auto; scrollbar-width: thin; }
.history-empty { color: var(--muted); font-size: var(--type-small); padding: 8px; }
.history-row { display: flex; align-items: center; min-width: 0; border: 1px solid transparent; border-radius: 8px; margin-bottom: 3px; }
.history-row:hover, .history-row:focus-within { background: white; }
.history-row.selected { background: #eaf0ff; border-color: #dce6ff; color: var(--brand-text); }
.history-item {
  display: flex; flex: 1; align-items: center; gap: 8px; min-width: 0; padding: 8px 6px;
  min-height: 36px; font-size: var(--type-small); text-align: left;
}
.history-item svg { flex: none; }
.history-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; flex: 1; }
.history-item time { color: var(--muted); font-size: .72rem; }
.history-actions { display: flex; width: 52px; visibility: hidden; }
.history-row:hover .history-actions, .history-row:focus-within .history-actions, .history-row.selected .history-actions { visibility: visible; }
.history-actions .icon-control { width: 25px; height: 29px; }
.history-delete:hover { color: var(--negative); background: #fff0f0; }
.show-earlier {
  justify-self: center; margin: 4px; padding: 4px 8px; border: 1px solid var(--line);
  border-radius: 6px; color: var(--brand-text); font-size: var(--type-small); background: white;
}
.chat-workspace { display: grid; grid-template-rows: auto minmax(0, 1fr) auto; background: var(--surface); box-shadow: 0 2px 10px #15295809; }
.chat-toolbar {
  min-width: 0; display: flex; justify-content: space-between; align-items: center; gap: 12px; min-height: 62px;
  padding: 9px clamp(12px, 2vw, 25px); border-bottom: 1px solid var(--line);
}
.chat-title { min-width: 0; }
.chat-leading { min-width: 0; display: flex; gap: 8px; align-items: center; }
.mobile-chat-actions { display: none; }
.chat-title h1 { font-size: 1.11rem; font-weight: 700; color: var(--ink); line-height: 1.32; }
.current-title { color: var(--muted); font-size: var(--type-small); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.chat-context { display: flex; align-items: center; justify-content: end; flex-wrap: wrap; gap: 5px 12px; flex: none; font-size: var(--type-small); }
.context-shop { color: var(--muted); }
.model-label { display: inline-flex; align-items: center; gap: 6px; padding: 3px 8px; border-radius: 7px; color: var(--brand-text); background: var(--brand-soft); font-variant-numeric: tabular-nums; }
.model-dot { width: 6px; height: 6px; border-radius: 50%; background: var(--brand); }
.model-dot.unavailable { background: var(--negative); }
.model-choice { width: auto; max-width: 190px; margin-inline-start: auto; }
.chat-scroll { overflow-y: auto; overflow-x: hidden; min-height: 0; overscroll-behavior: contain; scrollbar-width: thin; }
.chat-empty { margin: clamp(24px, 11vh, 110px) auto 24px; width: min(100% - 34px, 670px); text-align: center; }
.assistant-mark, .turn-mark {
  display: inline-grid; place-items: center; color: var(--brand-text); background: var(--brand-soft);
  border: 1px solid #dce6ff; border-radius: 13px;
}
.assistant-mark { width: 47px; height: 47px; margin-bottom: 15px; }
.chat-empty h2 { margin: 0 0 5px; font-size: clamp(1.28rem, 3.2vw, 2rem); font-weight: 700; letter-spacing: -.025em; color: var(--ink); }
.chat-empty > p { color: var(--muted); }
.chat-samples { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; text-align: left; margin-top: 25px; }
.sample-button {
  min-width: 0; display: flex; align-items: center; justify-content: space-between; gap: 9px;
  padding: 11px 13px; border: 1px solid var(--line); border-radius: 12px; background: #fcfdff; text-align: left;
}
.sample-button:hover { border-color: #b4c7fa; background: #f6f8ff; }
.sample-button strong { color: var(--ink); font-weight: 650; }
.sample-button span span { display: block; color: var(--muted); font-size: var(--type-small); margin-top: 2px; }
.sample-button svg { flex: none; color: var(--brand-text); }
.chat-loading { display: flex; align-items: center; justify-content: center; padding: 30px; gap: 8px; color: var(--muted); }
.chat-thread { display: grid; gap: 20px; width: min(100% - 32px, 790px); margin: auto; padding: 21px 0; }
.chat-turn { display: grid; min-width: 0; gap: 11px; }
.user-message {
  justify-self: end; max-width: min(92%, 620px); padding: 8px 13px; border-radius: 13px 13px 3px 13px;
  background: #edf2ff; color: #1e3974; white-space: pre-wrap; overflow-wrap: anywhere;
}
.assistant-message { display: grid; grid-template-columns: 32px minmax(0, 1fr); align-items: start; gap: 10px; }
.turn-mark { width: 32px; height: 32px; border-radius: 9px; }
.assistant-message-body { min-width: 0; display: grid; gap: 6px; padding-top: 2px; color: var(--ink); }
.response-meta { color: var(--muted); font-size: var(--type-small); }
.task-progress, .task-outcome { display: grid; gap: 5px; font-size: var(--type-small); color: var(--muted); }
.task-progress p, .task-progress li, .retry-button, .connection-notice { display: flex; align-items: center; gap: 7px; }
.task-progress ul { padding-left: 22px; }
.task-progress li svg { color: var(--brand-text); }
.retry-button, .connection-notice button, .connection-notice a { width: fit-content; color: var(--brand-text); font-weight: 600; }
.retry-button:disabled { color: var(--muted); }
.composer-region { width: min(100% - 30px, 790px); justify-self: center; padding: 8px 0 14px; }
.assistant-form { background: white; padding: 9px 12px; border: 1px solid var(--line-strong); border-radius: 15px; box-shadow: 0 2px 9px #1728500b; }
.assistant-form:focus-within { border-color: #7896ff; }
.assistant-form textarea { display: block; width: 100%; resize: none; line-height: 1.55; color: var(--ink); outline: none; padding: 1px 2px; }
.assistant-form textarea::placeholder { color: var(--muted); }
.composer-actions { display: flex; justify-content: space-between; align-items: center; gap: 8px; }
.composer-mode { display: flex; align-items: center; gap: 5px; font-size: var(--type-small); color: var(--muted); }
.connection-notice, .composer-error { font-size: var(--type-small); padding: 5px 2px; }
.connection-notice { color: var(--muted); flex-wrap: wrap; }
.composer-error { color: var(--negative); }
.spinning { animation: spin 1s linear infinite; }
@keyframes spin { to { transform: rotate(360deg); } }
.assistant-denied { padding: 20px; overflow: auto; }
.denied-card { padding: 20px; }
.denied-card h1 { font-size: 1.16rem; font-weight: 680; }
.denied-card p { color: var(--muted); margin: 5px 0 12px; }
.denied-card div { display: flex; gap: 10px; align-items: center; }
.denied-card a { color: var(--brand-text); }
.conversation-dialog { inset: 0; margin: auto; width: min(100% - 26px, 400px); border: 1px solid var(--line); border-radius: 16px; padding: 18px; background: white; color: var(--ink); }
.conversation-dialog::backdrop { background: #17234059; }
.conversation-dialog h2 { font-size: 1.12rem; font-weight: 680; margin-bottom: 10px; }
.conversation-dialog label { display: block; }
.conversation-dialog input { display: block; width: 100%; border: 1px solid var(--line-strong); padding: 7px 9px; border-radius: 7px; }
.dialog-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 14px; }
@media (max-width: 820px) {
  .assistant-space, .assistant-space.history-collapsed { grid-template-columns: minmax(0, 1fr); padding: 7px; gap: 6px; }
  .history-collapsed .assistant-history { display: none; }
  .assistant-space:not(.history-collapsed) .assistant-history {
    position: absolute; inset: 7px auto 7px 7px; width: min(265px, calc(100% - 14px)); box-shadow: 7px 0 25px #14264d1f;
    z-index: 5;
  }
  .chat-workspace { grid-column: 1; grid-row: 1; }
  .mobile-chat-actions { display: flex; gap: 2px; }
  .mobile-chat-actions .icon-control { width: 28px; height: 32px; }
  .history-actions { visibility: visible; }
}
@media (max-width: 500px) {
  .chat-toolbar { align-items: start; gap: 4px; padding-inline: 9px; }
  .chat-context { flex-direction: column; align-items: end; gap: 2px; }
  .context-shop { max-width: 8em; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
  .chat-samples { grid-template-columns: minmax(0, 1fr); margin-top: 15px; }
  .chat-thread { width: calc(100% - 14px); }
  .assistant-message { grid-template-columns: 23px minmax(0,1fr); gap: 5px; }
  .turn-mark { width: 23px; height: 23px; border-radius: 6px; }
  .turn-mark svg { width: 13px; }
  .composer-region { width: calc(100% - 14px); padding-bottom: 7px; }
  .composer-mode { font-size: .72rem; }
}
@media (prefers-reduced-motion: reduce) { .spinning { animation: none; } }
</style>

