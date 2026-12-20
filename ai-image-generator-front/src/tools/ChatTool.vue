<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'

import UiIcon from '../UiIcon.vue'
import { errorText, json, payload, requestId, upload, type ApiRequest } from './api'
import ProtectedImage from './ProtectedImage.vue'
import { recordWav, type Recording } from './voice'

type Conversation = { id: string; title: string }
type Attachment = { attachmentId: string; filename: string; thumbnailUrl?: string; downloadUrl: string }
type Source = { url: string; title: string }
type Reply = { replyId: string; status: string; text: string; sources: Source[]; errorCode?: string; revision: number }
type Message = { id: string; text: string; attachments: Attachment[]; activeReplyId: string; replies: Reply[] }
type Page<T> = { items: T[]; nextCursor?: string }

const props = defineProps<{ request: ApiRequest }>()
defineEmits<{ back: [] }>()
const conversations = ref<Conversation[]>([])
const nextCursor = ref<string>()
const messages = ref<Message[]>([])
const selected = ref('')
const text = ref('')
const attachments = ref<Attachment[]>([])
const thinking = ref(false)
const search = ref(false)
const busy = ref(false)
const uploading = ref(false)
const voice = ref<'idle' | 'opening' | 'recording' | 'processing'>('idle')
const error = ref('')
const copyId = ref('')
const thread = ref<HTMLElement>()
const desktop = window.matchMedia('(min-width: 768px)')
const historyOpen = ref(desktop.matches)
const title = computed(() => conversations.value.find(chat => chat.id === selected.value)?.title || 'AI 对话')
const running = computed(() => messages.value.flatMap(message => message.replies)
  .find(reply => reply.status === 'QUEUED' || reply.status === 'RUNNING'))
let watchReply: AbortController | undefined
let loadId = 0
let initialized = true
let recording: Recording | undefined
let voiceTimer: number | undefined
let lastDraft: { signature: string; requestId: string } | undefined
let lastRetry: { signature: string; requestId: string } | undefined

function scrollToEnd() {
  void nextTick(() => {
    if (thread.value) thread.value.scrollTop = thread.value.scrollHeight
  })
}

async function list(cursor?: string) {
  try {
    const page = await json<Page<Conversation>>(props.request,
      '/chat/conversations' + (cursor ? '?cursor=' + encodeURIComponent(cursor) : ''))
    conversations.value = cursor ? [...conversations.value, ...page.items] : page.items
    nextCursor.value = page.nextCursor
  } catch (cause) {
    error.value = errorText(cause)
  }
}

function newChat() {
  if (busy.value || uploading.value || voice.value !== 'idle') return
  if (!desktop.matches) historyOpen.value = false
  watchReply?.abort()
  loadId++
  selected.value = ''
  messages.value = []
  text.value = ''
  attachments.value = []
  error.value = ''
}

async function open(id: string, reset = true) {
  const currentLoad = ++loadId
  watchReply?.abort()
  selected.value = id
  if (reset) {
    if (!desktop.matches) historyOpen.value = false
    messages.value = []
    text.value = ''
    attachments.value = []
  }
  error.value = ''
  try {
    const page = await json<Page<Message>>(props.request, '/chat/conversations/' + id + '/messages')
    if (currentLoad !== loadId) return
    messages.value = [...page.items].reverse()
    scrollToEnd()
    if (running.value) void follow(running.value.replyId)
  } catch (cause) {
    if (currentLoad === loadId) error.value = errorText(cause)
  }
}

function applyEvent(event: string) {
  const lines = event.split('\n')
  const name = lines.find(line => line.startsWith('event:'))?.slice(6).trim()
  const data = lines.filter(line => line.startsWith('data:')).map(line => line.slice(5).trimStart()).join('\n')
  if (!data) return false
  if (name === 'error') throw new Error('无法读取回复，请刷新对话')
  const value = JSON.parse(data) as Reply
  const target = messages.value.flatMap(message => message.replies).find(reply => reply.replyId === value.replyId)
  if (!target || value.revision < target.revision) return false
  if (name === 'delta') {
    if (value.revision > target.revision) {
      target.text += value.text
      target.revision = value.revision
    }
  } else {
    Object.assign(target, value)
  }
  scrollToEnd()
  return target.status !== 'QUEUED' && target.status !== 'RUNNING'
}

async function follow(replyId: string) {
  watchReply?.abort()
  const controller = new AbortController()
  watchReply = controller
  for (let attempt = 0; attempt < 4 && !controller.signal.aborted; attempt++) {
    try {
      const response = await props.request('/chat/replies/' + replyId + '/events', {
        headers: { Accept: 'text/event-stream' }, signal: controller.signal,
      })
      if (!response.body) throw new Error('未收到流式回复')
      const reader = response.body.getReader()
      try {
        const decoder = new TextDecoder()
        let buffer = ''
        while (!controller.signal.aborted) {
          const { value, done } = await reader.read()
          if (done) break
          buffer += decoder.decode(value, { stream: true }).replace(/\r/g, '')
          let end: number
          while ((end = buffer.indexOf('\n\n')) >= 0) {
            const event = buffer.slice(0, end)
            buffer = buffer.slice(end + 2)
            if (applyEvent(event)) return
          }
        }
      } finally {
        await reader.cancel().catch(() => undefined)
      }
    } catch (cause) {
      if (attempt === 3 && !controller.signal.aborted) error.value = errorText(cause)
    }
    if (!controller.signal.aborted) await new Promise(resolve => window.setTimeout(resolve, 550))
  }
  if (!controller.signal.aborted && !error.value) error.value = '连接已断开，请刷新对话'
}

async function send() {
  if (busy.value || running.value || uploading.value || voice.value !== 'idle'
      || (!text.value.trim() && !attachments.value.length)) return
  busy.value = true
  error.value = ''
  try {
    if (!selected.value) {
      const created = await json<Conversation>(props.request, '/chat/conversations', payload('POST', {}))
      selected.value = created.id
      conversations.value.unshift(created)
    }
    const body = {
      text: text.value, attachmentIds: attachments.value.map(file => file.attachmentId),
      thinking: thinking.value, search: search.value,
    }
    const signature = JSON.stringify([selected.value, body])
    if (lastDraft?.signature !== signature) lastDraft = { signature, requestId: requestId() }
    await json(props.request, '/chat/conversations/' + selected.value + '/messages',
      payload('POST', { ...body, clientRequestId: lastDraft.requestId }))
    lastDraft = undefined
    text.value = ''
    attachments.value = []
    await open(selected.value, false)
    void list()
  } catch (cause) {
    error.value = errorText(cause)
  } finally {
    busy.value = false
  }
}

async function choose(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  if (!files.length) return
  if (files.length + attachments.value.length > 8) {
    error.value = '每条消息最多添加 8 个附件'
    return
  }
  uploading.value = true
  error.value = ''
  try {
    for (const file of files) {
      const attachment = await json<Attachment>(props.request, '/chat/attachments', upload(file))
      attachments.value.push(attachment)
    }
  } catch (cause) {
    error.value = errorText(cause)
  } finally {
    uploading.value = false
  }
}

async function retry(message: Message) {
  if (running.value || busy.value) return
  busy.value = true
  error.value = ''
  try {
    const body = { thinking: thinking.value, search: search.value }
    const signature = JSON.stringify([message.id, body])
    if (lastRetry?.signature !== signature) lastRetry = { signature, requestId: requestId() }
    await json(props.request, '/chat/messages/' + message.id + '/replies',
      payload('POST', { ...body, clientRequestId: lastRetry.requestId }))
    lastRetry = undefined
    await open(selected.value, false)
  } catch (cause) {
    error.value = errorText(cause)
  } finally {
    busy.value = false
  }
}

async function stop() {
  if (!running.value) return
  const currentStream = watchReply
  try {
    const result = await json<Reply>(props.request, '/chat/replies/' + running.value.replyId + '/stop', payload('POST', {}))
    const target = messages.value.flatMap(message => message.replies).find(reply => reply.replyId === result.replyId)
    if (target) Object.assign(target, result)
    currentStream?.abort()
  } catch (cause) {
    error.value = errorText(cause)
  }
}

function current(message: Message) {
  return message.replies.find(reply => reply.replyId === message.activeReplyId)
}

async function copy(reply: Reply) {
  try {
    await navigator.clipboard.writeText(reply.text)
    copyId.value = reply.replyId
    window.setTimeout(() => { if (copyId.value === reply.replyId) copyId.value = '' }, 1000)
  } catch {
    error.value = '复制失败'
  }
}

async function download(file: Attachment) {
  try {
    const blob = await (await props.request(file.downloadUrl)).blob()
    const objectUrl = URL.createObjectURL(blob)
    const button = document.createElement('a')
    button.href = objectUrl
    button.download = file.filename
    button.click()
    window.setTimeout(() => URL.revokeObjectURL(objectUrl), 1000)
  } catch (cause) {
    error.value = errorText(cause)
  }
}

async function voiceInput() {
  error.value = ''
  if (voice.value === 'recording' && recording) {
    voice.value = 'processing'
    window.clearTimeout(voiceTimer)
    const active = recording
    recording = undefined
    try {
      const audio = active.finish()
      const result = await json<{ text: string }>(props.request, '/chat/voice/transcriptions', upload(audio))
      text.value += (text.value.trim() && result.text ? '\n' : '') + result.text
    } catch (cause) {
      error.value = errorText(cause)
    } finally {
      voice.value = 'idle'
    }
  } else if (voice.value === 'idle') {
    voice.value = 'opening'
    try {
      const active = await recordWav()
      if (!initialized) { active.cancel(); return }
      recording = active
      voice.value = 'recording'
      voiceTimer = window.setTimeout(() => { void voiceInput() }, 115_000)
    } catch (cause) {
      error.value = errorText(cause)
      voice.value = 'idle'
    }
  }
}

onMounted(() => { void list() })
onUnmounted(() => {
  initialized = false
  loadId++
  watchReply?.abort()
  window.clearTimeout(voiceTimer)
  recording?.cancel()
})
</script>

<template>
  <div class="chat-workbench" :class="{ 'history-open': historyOpen }" @keydown.esc="historyOpen = false">
    <button v-if="historyOpen" class="chat-mask" type="button" aria-label="关闭历史对话" @click="historyOpen = false"></button>
    <aside id="chat-history" class="chat-history" aria-label="历史对话" :inert="!historyOpen">
      <header class="history-heading">
        <button class="icon-button" type="button" aria-label="收起历史对话" title="收起历史对话"
          @click="historyOpen = false"><UiIcon name="panel" /></button>
        <h2>历史对话</h2>
        <button class="icon-button new-chat" type="button" aria-label="新建对话" title="新建对话"
          :disabled="busy || uploading || voice !== 'idle'" @click="newChat"><UiIcon name="plus" /></button>
      </header>
      <button v-for="chat in conversations" :key="chat.id" type="button" class="history-item"
        :aria-current="selected === chat.id ? 'page' : undefined" :disabled="busy || uploading || voice !== 'idle'"
        @click="open(chat.id)">{{ chat.title }}</button>
      <button v-if="nextCursor" type="button" @click="list(nextCursor)">加载更多</button>
    </aside>
    <section class="chat-main" :class="{ 'chat-empty': !selected }">
      <header class="chat-title">
        <div class="heading">
          <button class="icon-button" type="button" aria-label="返回工具" title="返回工具" @click="$emit('back')">
            <UiIcon name="back" />
          </button>
          <button class="icon-button" type="button" aria-label="历史对话" title="历史对话" aria-controls="chat-history"
            :aria-expanded="historyOpen" @click="historyOpen = !historyOpen"><UiIcon name="panel" /></button>
          <h1 v-if="selected">{{ title }}</h1>
        </div>
        <button v-if="selected" type="button" class="icon-button" aria-label="刷新对话" title="刷新对话"
          :disabled="busy" @click="open(selected, false)"><UiIcon name="refresh" /></button>
      </header>
      <div ref="thread" class="chat-thread" aria-label="对话消息">
        <h1 v-if="!selected" class="chat-greeting">AI 对话</h1>
        <article v-for="message in messages" :key="message.id" class="chat-turn">
          <div v-if="message.attachments.length" class="message-attachments">
            <button v-for="file in message.attachments" :key="file.attachmentId" type="button"
              class="attachment-card" :class="{ 'image-card': file.thumbnailUrl }" :aria-label="'下载' + file.filename"
              :title="file.filename" @click="download(file)">
              <ProtectedImage v-if="file.thumbnailUrl" :request="request" :path="file.thumbnailUrl" :alt="file.filename" />
              <template v-else><UiIcon name="file" /><span>{{ file.filename }}</span></template>
            </button>
          </div>
          <div v-if="message.text" class="chat-question"><p>{{ message.text }}</p></div>
          <div v-if="current(message)" class="chat-answer">
            <p v-if="current(message)?.text">{{ current(message)?.text }}</p>
            <p v-if="(current(message)?.status === 'RUNNING' || current(message)?.status === 'QUEUED') && !current(message)?.text"
              class="with-icon" role="status"><span class="spinner"></span>正在生成…</p>
            <p v-if="current(message)?.status === 'FAILED'" class="error">生成失败</p>
            <p v-else-if="current(message)?.status === 'STOPPED'">已停止</p>
            <p v-else-if="current(message)?.status === 'INTERRUPTED'">生成已中断</p>
            <ul v-if="current(message)?.sources.length" class="chat-sources">
              <li v-for="source in current(message)?.sources" :key="source.url + source.title">
                <a :href="source.url" target="_blank" rel="noreferrer">{{ source.title || source.url }}</a>
              </li>
            </ul>
            <div class="reply-actions">
              <button v-if="current(message)?.text" type="button" class="icon-button"
                :aria-label="copyId === current(message)?.replyId ? '已复制' : '复制'"
                :title="copyId === current(message)?.replyId ? '已复制' : '复制'" @click="copy(current(message)!)">
                <UiIcon :name="copyId === current(message)?.replyId ? 'check' : 'copy'" />
              </button>
              <button v-if="!running" type="button" class="icon-button" aria-label="重新生成" title="重新生成"
                :disabled="busy" @click="retry(message)"><UiIcon name="refresh" /></button>
            </div>
          </div>
        </article>
      </div>
      <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
      <form class="chat-composer" @submit.prevent="send">
        <div v-if="attachments.length" class="draft-attachments">
          <div v-for="(file, index) in attachments" :key="file.attachmentId" class="attachment-card"
            :class="{ 'image-card': file.thumbnailUrl }">
            <ProtectedImage v-if="file.thumbnailUrl" :request="request" :path="file.thumbnailUrl" :alt="file.filename" />
            <template v-else><UiIcon name="file" /><span>{{ file.filename }}</span></template>
            <button type="button" class="icon-button attachment-remove" :aria-label="'移除' + file.filename"
              @click="attachments.splice(index, 1)"><UiIcon name="close" /></button>
          </div>
        </div>
        <textarea v-model="text" aria-label="消息" placeholder="请输入消息" :disabled="busy" rows="2"></textarea>
        <div class="composer-tools">
          <button type="button" class="with-icon" :aria-pressed="thinking" @click="thinking = !thinking">
            <UiIcon name="think" />深度思考
          </button>
          <button type="button" class="with-icon" :aria-pressed="search" @click="search = !search">
            <UiIcon name="search" />联网搜索
          </button>
          <label class="file-button icon-button attach-button" title="添加图片或文件">
            <span v-if="uploading" class="spinner" role="status" aria-label="正在处理附件"></span>
            <UiIcon v-else name="attach" />
            <input type="file" multiple aria-label="添加图片或文件" :disabled="uploading || busy" @change="choose" />
          </label>
          <button type="button" class="icon-button" :aria-pressed="voice === 'recording'"
            :aria-label="voice === 'recording' ? '结束录音' : '语音输入'" :title="voice === 'recording' ? '结束录音' : '语音输入'"
            :disabled="voice === 'opening' || voice === 'processing' || busy" @click="voiceInput">
            <span v-if="voice === 'processing' || voice === 'opening'" class="spinner" role="status" aria-label="正在处理语音"></span>
            <UiIcon v-else :name="voice === 'recording' ? 'stop' : 'mic'" />
          </button>
          <button v-if="running" type="button" class="primary icon-button send-button" aria-label="停止" title="停止"
            @click="stop"><UiIcon name="stop" /></button>
          <button v-else class="primary icon-button send-button" aria-label="发送" title="发送"
            :disabled="busy || uploading || voice !== 'idle' || (!text.trim() && !attachments.length)">
            <UiIcon name="send" />
          </button>
        </div>
      </form>
    </section>
  </div>
</template>
