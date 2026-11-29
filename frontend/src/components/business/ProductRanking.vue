<script setup lang="ts">
import { Cable, Headphones, Keyboard, Mouse, Package, Speaker } from 'lucide-vue-next'
import type { RankedProduct } from '@/features/dashboard/contracts'
import { currency, quantity, signedChange } from './format'

defineProps<{ products: RankedProduct[]; showSku?: boolean }>()
const icons = { headphones: Headphones, keyboard: Keyboard, speaker: Speaker, mouse: Mouse, cable: Cable, package: Package }
</script>

<template>
  <section id="product-ranking" class="surface-card product-card" aria-labelledby="ranking-title" tabindex="-1">
    <header class="card-heading">
      <h2 id="ranking-title">热销商品排行</h2>
      <span class="card-meta">按支付销量 · 前 5 名</span>
    </header>
    <div v-if="products.length" class="table-scroll">
      <table class="ranking-table">
        <caption class="sr-only">模拟商品排名、支付销量、销售额和环比</caption>
        <thead>
          <tr><th scope="col">#</th><th scope="col">商品</th><th scope="col">销量</th><th scope="col">销售额</th><th scope="col">环比</th></tr>
        </thead>
        <tbody>
          <tr v-for="(product, index) in products" :id="'product-' + product.sku" :key="product.sku" tabindex="-1">
            <td>{{ index + 1 }}</td>
            <th scope="row">
              <div class="product-name">
                <span class="product-thumb"><component :is="icons[product.icon]" :size="16" /></span>
                <span class="ranked-product" :title="product.name + ' · ' + product.sku">
                  {{ product.name }}<small v-if="showSku" class="ranked-sku">{{ product.sku }}</small>
                </span>
              </div>
            </th>
            <td>{{ quantity(product.units) }}</td>
            <td :title="currency(product.amount, true)">{{ currency(product.amount, !Number.isInteger(product.amount)) }}</td>
            <td :class="{ favorable: (product.change ?? 0) > 0, unfavorable: (product.change ?? 0) < 0 }">
              {{ product.change === null ? '—' : signedChange(product.change) }}
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <p v-else class="card-empty">暂无热销商品数据。</p>
  </section>
</template>
