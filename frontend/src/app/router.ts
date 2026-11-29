import { createRouter, createWebHistory } from 'vue-router'

export const router = createRouter({
  history: createWebHistory(),
  routes: [
    { path: '/', name: 'dashboard', component: () => import('@/features/dashboard/DashboardView.vue') },
    { path: '/login', name: 'login', component: () => import('@/features/iam/LoginView.vue') },
    { path: '/ai', name: 'assistant', component: () => import('@/features/assistant/AssistantView.vue') },
    { path: '/knowledge', name: 'knowledge', component: () => import('@/features/knowledge/KnowledgeView.vue') },
    { path: '/execution', name: 'execution', component: () => import('@/features/execution/ReplenishmentView.vue') },
    { path: '/governance', name: 'governance', component: () => import('@/features/governance/GovernanceView.vue') },
    { path: '/settings/accounts', name: 'accounts', component: () => import('@/features/iam/TenantAccountsView.vue') },
    { path: '/business/products', name: 'products', component: () => import('@/features/business/BusinessLedgerView.vue'), props: { kind: 'products' } },
    { path: '/business/orders', name: 'orders', component: () => import('@/features/business/BusinessLedgerView.vue'), props: { kind: 'orders' } },
    { path: '/business/inventory', name: 'inventory', component: () => import('@/features/business/BusinessLedgerView.vue'), props: { kind: 'inventory' } },
  ],
})
