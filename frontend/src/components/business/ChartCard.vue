<script setup lang="ts">
defineProps<{ title: string; id: string }>()
</script>

<template>
  <section :id="id" class="surface-card chart-card" :aria-labelledby="id + '-title'" tabindex="-1">
    <header class="card-heading">
      <h2 :id="id + '-title'">{{ title }}</h2>
      <slot name="action" />
    </header>
    <slot />
  </section>
</template>
