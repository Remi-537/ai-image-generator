<script setup lang="ts">
import { computed, ref, useId, watch } from 'vue'

import 'katex/dist/katex.min.css'
import 'highlight.js/styles/github.css'

import { renderChatMarkdown } from './chatMarkdown'
import type { Source } from './chatReply'

defineOptions({ inheritAttrs: false })
const props = defineProps<{ text: string; sources?: Source[]; disableLinks?: boolean }>()
const rendered = computed(() => renderChatMarkdown(props.text, props.sources, props.disableLinks))
const preview = ref<{ source: Source; left: number; bottom: number }>()
watch(rendered, () => { preview.value = undefined })
const instance = useId().replaceAll(':', '-')
let diagramSequence = 0

function showCitation(event: Event) {
  const link = (event.target as Element).closest<HTMLElement>('.chat-citation')
  const source = link && props.sources?.[Number(link.dataset.citation)]
  if (!link || !source) return
  const bounds = link.getBoundingClientRect()
  preview.value = {
    source,
    left: Math.max(8, Math.min(bounds.left, window.innerWidth - 300)),
    bottom: window.innerHeight - bounds.top + 6,
  }
}

async function action(event: MouseEvent) {
  const button = (event.target as Element).closest<HTMLButtonElement>('button')
  if (!button) return
  const copy = button.dataset.copyCode
  if (copy !== undefined) {
    try {
      await navigator.clipboard.writeText(rendered.value.code[Number(copy)] || '')
      button.textContent = '已复制'
      window.setTimeout(() => { button.textContent = '复制' }, 1000)
    } catch {
      button.textContent = '复制失败'
    }
    return
  }
  if (button.dataset.diagram === undefined) return
  const diagram = button.closest('section')?.querySelector<HTMLDivElement>('.chat-diagram')
  const code = button.closest('section')?.querySelector('pre')
  if (!diagram || !code) return
  if (!diagram.hidden) {
    diagram.hidden = true
    code.hidden = false
    return
  }
  try {
    const { default: mermaid } = await import('mermaid')
    mermaid.initialize({ startOnLoad: false, securityLevel: 'strict', theme: 'neutral' })
    const result = await mermaid.render(instance + '-' + ++diagramSequence, rendered.value.diagrams[Number(button.dataset.diagram)]!)
    if (!diagram.isConnected) return
    diagram.innerHTML = result.svg
    diagram.hidden = false
    code.hidden = true
  } catch {
    if (!diagram.isConnected) return
    diagram.textContent = '图表渲染失败'
    diagram.hidden = false
    code.hidden = false
  }
}
</script>

<template>
  <div class="chat-markdown" v-bind="$attrs" v-html="rendered.html" @click="action" @pointerover="showCitation" @focusin="showCitation"
    @pointerout="preview = undefined" @focusout="preview = undefined"></div>
  <Teleport to="body">
    <div v-if="preview" class="chat-citation-preview" aria-hidden="true"
      :style="{ left: preview.left + 'px', bottom: preview.bottom + 'px' }">
      <span>{{ preview.source.siteName || preview.source.url }}</span>
      <strong>{{ preview.source.title || preview.source.url }}</strong>
      <p v-if="preview.source.snippet">{{ preview.source.snippet }}</p>
    </div>
  </Teleport>
</template>
