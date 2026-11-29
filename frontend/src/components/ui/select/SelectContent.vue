<script setup lang="ts">
import type { SelectContentEmits, SelectContentProps } from "reka-ui"
import type { HTMLAttributes } from "vue"
import { reactiveOmit } from "@vueuse/core"
import { SelectContent, SelectPortal, SelectViewport, useForwardPropsEmits } from "reka-ui"
import { cn } from "@/shared/cn"

defineOptions({
  inheritAttrs: false,
})

const props = withDefaults(
  defineProps<SelectContentProps & { class?: HTMLAttributes["class"] }>(),
  {
    position: "popper",
    sideOffset: 4,
  },
)
const emits = defineEmits<SelectContentEmits>()

const delegatedProps = reactiveOmit(props, "class")

const forwarded = useForwardPropsEmits(delegatedProps, emits)
</script>

<template>
  <!-- 通过 Portal 挂到 body，避免被表格卡片的 overflow 裁切。 -->
  <SelectPortal>
    <SelectContent
      data-slot="select-content"
      v-bind="{ ...$attrs, ...forwarded }"
      :class="cn('relative z-50 max-h-(--reka-select-content-available-height) min-w-[8rem] overflow-hidden rounded-[10px] border border-border bg-popover text-popover-foreground shadow-[0_10px_28px_rgba(29,45,68,0.14)]', props.class)"
    >
      <SelectViewport class="max-h-(--reka-select-content-available-height) overflow-y-auto p-1">
        <slot />
      </SelectViewport>
    </SelectContent>
  </SelectPortal>
</template>
