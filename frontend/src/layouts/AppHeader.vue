<script setup lang="ts">
import axios from 'axios'
import { useMediaQuery } from '@vueuse/core'
import { Bell, Building2, Check, ChevronDown, CircleHelp, CornerDownLeft, LogOut, PanelsTopLeft, Search, Store } from 'lucide-vue-next'
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/features/iam/authStore'
import { Button } from '@/components/ui/button'
import Avatar from '@/components/ui/avatar/Avatar.vue'
import AvatarFallback from '@/components/ui/avatar/AvatarFallback.vue'
import DropdownMenu from '@/components/ui/dropdown-menu/DropdownMenu.vue'
import DropdownMenuContent from '@/components/ui/dropdown-menu/DropdownMenuContent.vue'
import DropdownMenuItem from '@/components/ui/dropdown-menu/DropdownMenuItem.vue'
import DropdownMenuLabel from '@/components/ui/dropdown-menu/DropdownMenuLabel.vue'
import DropdownMenuTrigger from '@/components/ui/dropdown-menu/DropdownMenuTrigger.vue'

interface SearchHit { id: string; label: string; detail: string; target: string }

const props = withDefaults(defineProps<{ shop: string; results: SearchHit[]; title?: string; section?: string }>(),
  { section: '业务管理' })
const emit = defineEmits<{ navigate: [target: string] }>()
const auth = useAuthStore()
const router = useRouter()
const busy = ref(false)
const actionError = ref('')
const usernameMark = computed(() => auth.session?.displayName.slice(0, 1) || '运')
const query = ref('')
const searchOpen = ref(false)
const compactToolbar = useMediaQuery('(max-width: 620px)')
const searchRegion = ref<HTMLElement | null>(null)
const searchField = ref<HTMLInputElement | null>(null)
const matches = computed(() => {
  const term = query.value.trim().toLocaleLowerCase()
  return props.results.filter((result) =>
    (result.label + ' ' + result.detail).toLocaleLowerCase().includes(term)).slice(0, 6)
})

async function changeScope(tenantId: number, shopId?: number) {
  if (busy.value) return
  busy.value = true
  actionError.value = ''
  try {
    await auth.setScope(tenantId, shopId)
  } catch (error) {
    actionError.value = axios.isAxiosError(error) && error.response?.status === 403
      ? '所选范围已无访问权限。' : '切换失败，请重试。'
  } finally {
    busy.value = false
  }
}

function changeShop(shopId: number) {
  const tenantId = auth.session?.tenant?.id
  if (tenantId !== undefined) void changeScope(tenantId, shopId)
}

async function signOut() {
  if (busy.value) return
  busy.value = true
  actionError.value = ''
  try {
    await auth.logout()
    await router.replace({ name: 'login' })
  } catch {
    actionError.value = '退出未完成，请重试。'
  } finally {
    busy.value = false
  }
}

function choose(hit: SearchHit) {
  searchOpen.value = false
  query.value = ''
  emit('navigate', hit.target)
}

function chooseFirst() {
  const hit = matches.value[0]
  if (hit && searchOpen.value) choose(hit)
}

function focusFirst() {
  if (!searchOpen.value) searchOpen.value = true
  void nextTick(() => searchRegion.value?.querySelector<HTMLButtonElement>('.search-result')?.focus())
}

function closeSearch() {
  searchOpen.value = false
}

function closeOutside(event: PointerEvent) {
  if (event.target instanceof Node && !searchRegion.value?.contains(event.target)) closeSearch()
}

function shortcut(event: KeyboardEvent) {
  if (document.querySelector('dialog[open]')) return
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'k') {
    event.preventDefault()
    searchField.value?.focus()
  }
}

onMounted(() => {
  document.addEventListener('pointerdown', closeOutside)
  document.addEventListener('keydown', shortcut)
})
onBeforeUnmount(() => {
  document.removeEventListener('pointerdown', closeOutside)
  document.removeEventListener('keydown', shortcut)
})
</script>

<template>
  <header class="app-header" aria-label="全局工具栏">
    <span class="header-section">
      <PanelsTopLeft :size="17" aria-hidden="true" />
      <template v-if="title && section"><span class="header-parent">{{ section }}</span><span class="header-divider" aria-hidden="true">/</span></template>
      {{ title ?? '工作台' }}
    </span>
    <div ref="searchRegion" class="header-search" role="search" @keydown.esc.stop="closeSearch">
      <Search :size="18" />
      <input ref="searchField" v-model="query" type="search" autocomplete="off" aria-label="搜索工作台和模拟商品"
        aria-controls="workspace-search-results" :placeholder="compactToolbar && !searchOpen ? '搜索' : '搜索工作台或商品…'"
        @focus="searchOpen = true" @input="searchOpen = true" @keydown.enter.prevent="chooseFirst"
        @keydown.down.prevent="focusFirst" @keydown.tab="closeSearch">
      <kbd>Ctrl K</kbd>
      <div v-show="searchOpen" id="workspace-search-results" class="search-popup">
        <p>{{ query ? '搜索结果' : '工作台快捷定位' }}</p>
        <ul v-if="matches.length">
          <li v-for="hit in matches" :key="hit.id">
            <button type="button" class="search-result" @click="choose(hit)">
              <span>{{ hit.label }}</span><small>{{ hit.detail }}</small><CornerDownLeft :size="13" />
            </button>
          </li>
        </ul>
        <p v-else class="no-search-result">未找到匹配的区块或商品。</p>
      </div>
    </div>

    <div class="header-actions">
      <Button type="button" variant="ghost" size="icon" class="header-icon notification-button" aria-label="查看模拟异常提醒"
        title="查看模拟异常提醒" @click="$emit('navigate', 'dashboard-alerts')">
        <Bell :size="19" />
      </Button>

      <DropdownMenu :modal="false">
        <DropdownMenuTrigger as-child>
          <Button type="button" variant="ghost" size="icon" class="header-icon header-help" aria-label="工作台帮助" title="工作台帮助">
            <CircleHelp :size="19" />
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end" class="toolbar-menu">
          <DropdownMenuLabel>工作台帮助</DropdownMenuLabel>
          <DropdownMenuItem @select="$emit('navigate', 'dashboard-source')">查看数据口径</DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>

      <DropdownMenu v-if="auth.session" :modal="false">
        <DropdownMenuTrigger as-child>
          <Button type="button" variant="outline" class="shop-button tenant-button" aria-label="选择当前租户">
            <Building2 :size="16" /><span>{{ auth.session.tenant?.name ?? '未选租户' }}</span><ChevronDown :size="14" />
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end" class="toolbar-menu">
          <DropdownMenuLabel>可访问租户</DropdownMenuLabel>
          <DropdownMenuItem v-for="tenant in auth.session.tenants" :key="tenant.id"
            :disabled="busy || tenant.id === auth.session.tenant?.id" @select="changeScope(tenant.id)">
            {{ tenant.name }} <Check v-if="tenant.id === auth.session.tenant?.id" :size="14" />
          </DropdownMenuItem>
          <DropdownMenuItem v-if="!auth.session.tenants.length" disabled>暂无授权租户</DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>

      <DropdownMenu :modal="false">
        <DropdownMenuTrigger as-child>
          <Button type="button" variant="outline" class="shop-button" :aria-label="auth.session ? '选择当前店铺' : '当前演示店铺'">
            <Store :size="17" /><span>{{ shop }}</span><ChevronDown :size="15" />
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end" class="toolbar-menu">
          <template v-if="auth.session">
            <DropdownMenuLabel>可访问店铺</DropdownMenuLabel>
            <DropdownMenuItem v-for="option in auth.session.shops" :key="option.id"
              :disabled="busy || option.id === auth.session.shop?.id" @select="changeShop(option.id)">
              {{ option.name }} <Check v-if="option.id === auth.session.shop?.id" :size="14" />
            </DropdownMenuItem>
            <DropdownMenuItem v-if="!auth.session.shops.length" disabled>暂无授权店铺</DropdownMenuItem>
          </template>
          <template v-else>
            <DropdownMenuLabel>{{ shop }}</DropdownMenuLabel>
            <DropdownMenuItem disabled>当前仅提供一个模拟店铺</DropdownMenuItem>
          </template>
        </DropdownMenuContent>
      </DropdownMenu>

      <DropdownMenu :modal="false">
        <DropdownMenuTrigger as-child>
          <Button type="button" variant="ghost" class="profile-button" :aria-label="auth.session ? '当前用户菜单' : '演示用户菜单'">
            <Avatar class="demo-avatar"><AvatarFallback>{{ usernameMark }}</AvatarFallback></Avatar>
            <span class="profile-name">{{ auth.session?.displayName ?? '演示运营员' }}</span>
            <ChevronDown :size="15" />
          </Button>
        </DropdownMenuTrigger>
        <DropdownMenuContent align="end" class="toolbar-menu">
          <template v-if="auth.session">
            <DropdownMenuLabel>
              {{ auth.session.displayName }}
              <span class="profile-details">{{ auth.session.username }} · {{ auth.session.roles.map(role => role.name).join('、') || '暂无角色' }}</span>
            </DropdownMenuLabel>
            <DropdownMenuItem :disabled="busy" @select="signOut"><LogOut :size="15" />退出登录</DropdownMenuItem>
          </template>
          <template v-else>
            <DropdownMenuLabel>演示运营员</DropdownMenuLabel>
            <DropdownMenuItem disabled>账号与权限 · 规划中</DropdownMenuItem>
          </template>
        </DropdownMenuContent>
      </DropdownMenu>
    </div>
    <p v-if="actionError" class="header-action-error" role="alert">{{ actionError }}</p>
  </header>
</template>
