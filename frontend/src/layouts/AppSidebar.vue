<script setup lang="ts">
import { useMediaQuery } from '@vueuse/core'
import { Activity, BarChart3, BookOpen, Bot, Boxes, ChevronDown, ClipboardCheck, Database, LayoutDashboard, Menu,
  MessageSquareMore, Package, PanelLeftClose, PanelLeftOpen, RotateCcw, Settings, ShoppingBag, Warehouse, X } from 'lucide-vue-next'
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import BrandLockup from '@/components/BrandLockup.vue'
import { ledgers, type LedgerKind } from '@/features/business/ledger'
import { useAuthStore } from '@/features/iam/authStore'

const props = defineProps<{ collapsed: boolean }>()
const emit = defineEmits<{ toggle: []; home: [] }>()
const auth = useAuthStore()
const route = useRoute()
const router = useRouter()
const mobile = useMediaQuery('(max-width: 899px)')
const iconOnly = computed(() => props.collapsed && !mobile.value)
const navigation = ref<HTMLElement | null>(null)
const businessOpen = ref(true)
const planned = [
  { label: '经营分析', icon: BarChart3 },
  { label: '智能体中心', icon: Bot },
]
const canAsk = computed(() => auth.mode === 'local' && !!auth.session?.permissions.includes('dashboard:read'))
const canReadKnowledge = computed(() => auth.mode === 'local' && !!auth.session?.permissions.includes('knowledge:read'))
const canReadExecution = computed(() => auth.mode === 'local' && !!auth.session?.permissions.includes('replenishment:read'))
const canGovern = computed(() => auth.mode === 'local' && !!auth.session?.permissions.includes('governance:manage'))
const canManageAccounts = computed(() => auth.mode === 'local' && !!auth.session?.permissions.includes('iam:manage'))
const management = [
  { label: ledgers.products.title, kind: 'products', icon: Package },
  { label: ledgers.orders.title, kind: 'orders', icon: ShoppingBag },
  { label: ledgers.inventory.title, kind: 'inventory', icon: Warehouse },
] as const

function canOpen(kind: LedgerKind) {
  return auth.mode === 'local' && !!auth.session?.permissions.includes(ledgers[kind].permission)
}

// 窄屏使用原生模态导航；浏览器负责限制焦点并在关闭时还给菜单按钮。
function openMobile() {
  if (navigation.value instanceof HTMLDialogElement) navigation.value.showModal()
}

function closeMobile() {
  if (navigation.value instanceof HTMLDialogElement && navigation.value.open) navigation.value.close()
}

function clickBackdrop(event: MouseEvent) {
  if (event.target !== navigation.value || !(navigation.value instanceof HTMLDialogElement)) return
  const rect = navigation.value.getBoundingClientRect()
  if (event.clientX >= rect.right || event.clientY >= rect.bottom || event.clientY < rect.top) closeMobile()
}

function home() {
  closeMobile()
  emit('home')
}

function openLedger(kind: LedgerKind) {
  if (!canOpen(kind)) return
  closeMobile()
  void router.push({ name: kind })
}

/** 导航沿用已认证会话的经营权限，最终权限由接口复核。 */
function openAssistant() {
  if (!canAsk.value) return
  closeMobile()
  void router.push({ name: 'assistant' })
}

function openKnowledge() {
  if (!canReadKnowledge.value) return
  closeMobile()
  void router.push({ name: 'knowledge' })
}

function openExecution() {
  if (!canReadExecution.value) return
  closeMobile()
  void router.push({ name: 'execution' })
}

function openGovernance() {
  closeMobile()
  void router.push({ name: 'governance' })
}

/** 租户级设置不要求有经营权限，后端仍按当前租户复核。 */
function openAccounts() {
  closeMobile()
  void router.push({ name: 'accounts' })
}

function toggleBusiness() {
  if (iconOnly.value) {
    businessOpen.value = true
    emit('toggle')
  } else {
    businessOpen.value = !businessOpen.value
  }
}
</script>

<template>
  <button v-if="mobile" type="button" class="mobile-nav-toggle" aria-label="打开导航" aria-haspopup="dialog"
    aria-controls="workspace-navigation" @click="openMobile"><Menu :size="21" /></button>
  <component :is="mobile ? 'dialog' : 'aside'" id="workspace-navigation" ref="navigation" class="app-sidebar"
    :class="{ 'is-collapsed': iconOnly }" aria-label="工作空间导航" @click="clickBackdrop">
    <div class="sidebar-brand">
      <button type="button" class="brand-button" aria-label="返回 BizAgent AI 工作台" title="返回经营工作台" @click="home">
        <BrandLockup />
      </button>
      <button v-if="mobile" type="button" class="collapse-button" aria-label="关闭导航" @click="closeMobile"><X :size="19" /></button>
      <button v-else type="button" class="collapse-button" :aria-label="iconOnly ? '展开侧边栏' : '折叠侧边栏'"
        :title="iconOnly ? '展开侧边栏' : '折叠侧边栏'" :aria-expanded="!iconOnly" aria-controls="global-nav" @click="$emit('toggle')">
        <PanelLeftOpen v-if="iconOnly" :size="17" /><PanelLeftClose v-else :size="17" />
      </button>
    </div>

    <nav id="global-nav" class="sidebar-navigation" aria-label="全局导航">
      <button class="sidebar-link" :class="{ current: route.name === 'dashboard' }" type="button" aria-label="工作台"
        title="工作台" :aria-current="route.name === 'dashboard' ? 'page' : undefined" @click="home">
        <LayoutDashboard :size="19" /><span class="sidebar-link-label">工作台</span>
      </button>
      <button type="button" class="sidebar-link" :class="{ current: route.name === 'assistant' }"
        aria-label="AI 对话" :aria-current="route.name === 'assistant' ? 'page' : undefined" :disabled="!canAsk"
        :title="canAsk ? 'AI 对话' : 'AI 对话需要经营数据访问权限'" @click="openAssistant">
        <MessageSquareMore :size="19" /><span class="sidebar-link-label">AI 对话</span>
      </button>
      <button type="button" class="sidebar-link sidebar-disclosure" aria-label="业务管理分组" title="业务管理"
        :aria-expanded="businessOpen && !iconOnly" aria-controls="business-nav" @click="toggleBusiness">
        <Boxes :size="19" /><span class="sidebar-link-label">业务管理</span>
        <ChevronDown class="nav-chevron" :class="{ 'is-expanded': businessOpen }" :size="15" />
      </button>
      <ul v-show="businessOpen && !iconOnly" id="business-nav" class="sidebar-subnav">
        <li v-for="item in management" :key="item.kind">
          <button type="button" :disabled="!canOpen(item.kind)" :aria-label="item.label"
            :aria-current="route.name === item.kind ? 'page' : undefined" @click="openLedger(item.kind)">
            <component :is="item.icon" :size="17" /><span>{{ item.label }}</span>
            <small v-if="!canOpen(item.kind)" class="nav-state">{{ auth.mode === 'local' ? '无权限' : '规划中' }}</small>
          </button>
        </li>
        <li><button type="button" disabled title="售后管理（规划中）" aria-label="售后管理，规划中">
          <RotateCcw :size="17" /><span>售后管理</span><small class="nav-state">规划中</small>
        </button></li>
      </ul>

      <button type="button" class="sidebar-link" :class="{ current: route.name === 'knowledge' }"
        aria-label="知识中心" :aria-current="route.name === 'knowledge' ? 'page' : undefined"
        :disabled="!canReadKnowledge" title="知识中心" @click="openKnowledge">
        <BookOpen :size="19" /><span class="sidebar-link-label">知识中心</span>
      </button>
      <button v-if="canReadExecution" type="button" class="sidebar-link" :class="{ current: route.name === 'execution' }"
        aria-label="执行中心" :aria-current="route.name === 'execution' ? 'page' : undefined" @click="openExecution">
        <ClipboardCheck :size="19" /><span class="sidebar-link-label">执行中心</span>
      </button>
      <button v-if="canGovern" type="button" class="sidebar-link" :class="{ current: route.name === 'governance' }"
        aria-label="治理与观测" title="治理与观测" :aria-current="route.name === 'governance' ? 'page' : undefined" @click="openGovernance">
        <Activity :size="19" aria-hidden="true" /><span class="sidebar-link-label">治理与观测</span>
      </button>
      <button v-if="canManageAccounts" type="button" class="sidebar-link" :class="{ current: route.name === 'accounts' }"
        aria-label="账号与授权" title="账号与授权" :aria-current="route.name === 'accounts' ? 'page' : undefined" @click="openAccounts">
        <Settings :size="19" aria-hidden="true" /><span class="sidebar-link-label">账号与授权</span>
      </button>
      <div class="planned-section">
        <span class="nav-section-title">规划中</span>
        <button v-for="item in planned" :key="item.label" class="sidebar-link" type="button" disabled
          :aria-label="item.label + '，规划中'" :title="item.label + '（规划中）'">
          <component :is="item.icon" :size="18" /><span class="sidebar-link-label">{{ item.label }}</span>
        </button>
      </div>
    </nav>

    <div class="sidebar-note" :title="auth.runtime
      ? [auth.runtime.release ?? auth.runtime.version, auth.runtime.buildTime, auth.runtime.model.name ?? auth.runtime.modelMode, auth.runtime.embedding].filter(Boolean).join(' · ')
      : '应用运行信息'">
      <Database :size="17" />
      <span>{{ auth.mode === 'local' ? '本地开发环境' : '演示环境' }}<template v-if="auth.runtime"> · {{ auth.runtime.port }}</template></span>
    </div>
  </component>
</template>
