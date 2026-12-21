<script setup lang="ts">
import { computed, ref } from 'vue'

import UiIcon from '../UiIcon.vue'
import ChatMarkdown from './ChatMarkdown.vue'
import ChatSourceMarks from './ChatSourceMarks.vue'
import { pendingReply, replyProcess, type ProcessStep, type Reply, type Source } from './chatReply'

const props = defineProps<{ reply: Reply }>()
const emit = defineEmits<{ sources: [entries: Source[]] }>()
const steps = computed(() => replyProcess(props.reply))
const pending = computed(() => pendingReply(props.reply))
const thinking = computed(() => props.reply.thinking || steps.value.some(step => step.kind === 'thinking'))
const expanded = ref<boolean>()
const open = computed(() => expanded.value ?? pending.value)
const title = computed(() => {
  if (pending.value && !props.reply.text) {
    const last = steps.value.at(-1)
    if (last?.state === 'pending') return last.kind === 'browse' ? '正在浏览网页' : '正在搜索'
    return '正在思考'
  }
  const time = props.reply.thinkingMillis
  return time == null ? '已思考' : '已思考（用时 ' + Math.max(1, Math.round(time / 1000)) + ' 秒）'
})

function searchLabel(step: ProcessStep) {
  if (step.state === 'pending') return '正在搜索' + (step.text ? ' ' + step.text : '')
  if (step.state === 'failed') return '搜索失败'
  if (step.state === 'stopped') return '搜索已停止'
  return step.sources.length ? '搜索到 ' + step.sources.length + ' 个网页' : (step.text || '未找到网页')
}
</script>

<template>
  <section v-if="steps.length || (pending && thinking)" class="chat-process">
    <button v-if="thinking" type="button" class="chat-process-heading" :aria-expanded="open" @click="expanded = !open">
      <UiIcon name="thinking" />
      <span>{{ title }}</span>
      <UiIcon name="chevron" class="chat-process-chevron" :class="{ 'is-open': open }" />
    </button>
    <div v-if="open || !thinking" class="chat-process-items">
      <div v-for="(step, index) in steps" :key="index" class="chat-process-item"
        :class="['chat-process-' + step.kind, { 'is-current': pending && index === steps.length - 1 && !reply.text }]">
        <template v-if="step.kind === 'thinking'">
          <span class="chat-process-dot" aria-hidden="true"></span>
          <ChatMarkdown :text="step.text" :disable-links="true" />
        </template>
        <template v-else-if="step.kind === 'search'">
          <UiIcon name="magnifier" />
          <button v-if="step.sources.length && step.state !== 'pending'" type="button" class="chat-process-results"
            @click="emit('sources', step.sources)">
            {{ searchLabel(step) }}<ChatSourceMarks :sources="step.sources" />
          </button>
          <span v-else>{{ searchLabel(step) }}</span>
        </template>
        <template v-else>
          <UiIcon name="document" />
          <div class="chat-process-pages">
            <span>{{ step.state === 'pending' ? '正在浏览网页' : step.state === 'failed' ? '网页浏览失败'
              : step.state === 'stopped' ? '浏览已停止' : '浏览 ' + step.sources.length + ' 个页面' }}</span>
            <a v-for="page in step.sources" :key="page.url" :href="page.url" target="_blank" rel="noopener noreferrer">
              {{ page.title || page.url }}<UiIcon name="external" />
            </a>
          </div>
        </template>
      </div>
    </div>
  </section>
</template>
