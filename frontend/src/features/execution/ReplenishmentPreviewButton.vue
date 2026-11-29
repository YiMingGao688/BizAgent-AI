<script setup lang="ts">
import { FileCheck2, LoaderCircle } from 'lucide-vue-next'
import { onBeforeUnmount, ref, shallowRef } from 'vue'
import { useRouter } from 'vue-router'
import { Button } from '@/components/ui/button'
import ReplenishmentFacts from './ReplenishmentFacts.vue'
import { executionError, mutateDraft, stages, type Draft, type Scope } from './contracts'

const props = defineProps<{ taskId: string; scope: Scope }>()
const router = useRouter()
const modal = ref<HTMLDialogElement>()
const draft = shallowRef<Draft | null>(null)
const busy = ref(false)
const error = ref('')
let key: string | undefined
let active = true
onBeforeUnmount(() => { active = false; modal.value?.close() })

async function preview() {
  if (busy.value) return
  busy.value = true
  error.value = ''
  draft.value = null
  modal.value?.showModal()
  try {
    const result = await mutateDraft('/previews', props.scope, { taskId: props.taskId })
    if (active) draft.value = result
  } catch (cause) {
    if (active) error.value = executionError(cause, '暂时无法复核预览，请重试。')
  } finally {
    if (active) busy.value = false
  }
}

async function confirmDraft() {
  if (!draft.value?.actions.includes('SUBMIT') || busy.value) return
  busy.value = true
  error.value = ''
  try {
    key ??= crypto.randomUUID()
    const result = await mutateDraft('/' + draft.value.id + '/submit', props.scope, { clientKey: key })
    if (active) draft.value = result
  } catch (cause) {
    if (active) error.value = executionError(cause, '提交结果暂不可读。再次确认会复用本次提交编号。')
  } finally {
    if (active) busy.value = false
  }
}

function openDraft() {
  if (!draft.value) return
  modal.value?.close()
  void router.push({ name: 'execution', query: { draft: draft.value.id } })
}
</script>

<template>
  <div class="preview-entry">
    <Button type="button" variant="outline" size="sm" :disabled="busy" @click="preview">
      <FileCheck2 :size="16" />预览补货草案
    </Button>
    <dialog ref="modal" class="preview-modal" aria-label="补货草案预览" @cancel.prevent="!busy && modal?.close()">
      <header><h2>补货草案预览</h2><p>模拟补货 · 由同店独立主管审批</p></header>
      <p v-if="error" class="preview-error" role="alert">{{ error }}</p>
      <p v-if="busy" class="preview-status" role="status"><LoaderCircle :size="16" />正在核验草案…</p>
      <template v-if="draft">
        <ReplenishmentFacts :draft="draft" :scope="scope" />
        <p v-if="draft.state !== 'PREVIEW'" class="preview-status">{{ stages[draft.state] }} · {{ draft.id }}</p>
      </template>
      <footer>
        <Button type="button" variant="outline" :disabled="busy" @click="modal?.close()">关闭</Button>
        <Button v-if="draft?.actions.includes('SUBMIT')" type="button" :disabled="busy" @click="confirmDraft">确认提交审批</Button>
        <Button v-else-if="draft" type="button" :disabled="busy" @click="openDraft">查看草案</Button>
      </footer>
    </dialog>
  </div>
</template>

<style scoped>
.preview-entry { justify-self: start; }
.preview-modal { inset: 0; margin: auto; width: min(100% - 26px, 570px); max-height: 90dvh; overflow: auto;
  padding: 19px; border: 1px solid var(--line); border-radius: 16px; background: white; color: var(--ink); }
.preview-modal::backdrop { background: #17234059; }
header { margin-bottom: 13px; }
h2 { font-size: 1.12rem; font-weight: 670; }
header p, .preview-status { color: var(--muted); font-size: var(--type-small); }
.preview-status { display: flex; align-items: center; gap: 6px; margin-block: 9px; overflow-wrap: anywhere; }
.preview-error { margin-block: 8px; color: var(--negative); }
footer { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px; margin-top: 15px; }
</style>
