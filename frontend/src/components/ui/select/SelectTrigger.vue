<script setup lang="ts">
import type { SelectTriggerProps } from "reka-ui"
import type { HTMLAttributes } from "vue"
import { reactiveOmit } from "@vueuse/core"
import { ChevronDown } from "lucide-vue-next"
import { SelectIcon, SelectTrigger, useForwardProps } from "reka-ui"
import { cn } from "@/shared/cn"

defineOptions({
  inheritAttrs: false,
})

const props = defineProps<SelectTriggerProps & { class?: HTMLAttributes["class"] }>()

const delegatedProps = reactiveOmit(props, "class")

const forwardedProps = useForwardProps(delegatedProps)
</script>

<template>
  <!-- type=button：触发器位于筛选表单内，回车确认选项时不能提交表单。 -->
  <SelectTrigger
    type="button"
    data-slot="select-trigger"
    v-bind="{ ...$attrs, ...forwardedProps }"
    :class="cn('flex w-full items-center justify-between gap-2 whitespace-nowrap rounded-lg border border-input bg-white px-2.5 py-2 text-sm text-foreground outline-none transition-colors disabled:cursor-not-allowed disabled:opacity-60', props.class)"
  >
    <slot />
    <SelectIcon as-child>
      <ChevronDown class="size-4 shrink-0 text-muted-foreground" />
    </SelectIcon>
  </SelectTrigger>
</template>
