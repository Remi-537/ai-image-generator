<script setup lang="ts">
import { computed, useId } from 'vue'

import 'katex/dist/katex.min.css'
import 'highlight.js/styles/github.css'

import { renderChatMarkdown } from './chatMarkdown'

const props = defineProps<{ text: string; sources?: { url: string; title: string; endIndex: number }[] }>()
const rendered = computed(() => renderChatMarkdown(props.text, props.sources))
const instance = useId().replaceAll(':', '-')
let diagramSequence = 0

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
  <div class="chat-markdown" v-html="rendered.html" @click="action"></div>
</template>
