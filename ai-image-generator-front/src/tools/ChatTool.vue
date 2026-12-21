<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'

import UiIcon from '../UiIcon.vue'
import { errorText, json, payload, requestId, upload, type ApiRequest } from './api'
import { imagePending, isSendEnter, type ChatImage, type ChatMode, type ImageContext } from './chatImages'
import ChatBranchSwitcher from './ChatBranchSwitcher.vue'
import ChatImageTurn from './ChatImageTurn.vue'
import ChatMarkdown from './ChatMarkdown.vue'
import ImageLightbox from './ImageLightbox.vue'
import ProtectedImage from './ProtectedImage.vue'
import { recordWav, type Recording } from './voice'

type Conversation = { id: string; title: string }
type Attachment = { attachmentId: string; filename: string; thumbnailUrl?: string; downloadUrl: string }
type Source = { url: string; title: string; startIndex: number; endIndex: number }
type Reply = {
  replyId: string; status: string; text: string; sources: Source[]
  errorCode?: string; revision: number; reasoningReceived?: boolean
  reasoning?: string; canContinue?: boolean
  steps?: { type: string; name: string; query: string; url: string }[]
}
type Message = {
  id: string; text: string; attachments: Attachment[]; activeReplyId: string; replies: Reply[]
  image?: ChatImage; imageVersions?: ChatImage[]
  messageVersions?: { id: string; text: string }[]
}
type Page<T> = { items: T[]; nextCursor?: string }

const props = defineProps<{ request: ApiRequest; employeeId: string }>()
defineEmits<{ back: [] }>()
const conversations = ref<Conversation[]>([])
const nextCursor = ref<string>()
const olderCursor = ref<string>()
const loadingOlder = ref(false)
const messages = ref<Message[]>([])
const selected = ref('')
const text = ref('')
const attachments = ref<Attachment[]>([])
const mode = ref<ChatMode>('chat')
const imageAssets = ref<string[]>([])
const imageBusy = ref(false)
const imageSettings = ref(false)
const ratioFamily = ref('original')
const orientation = ref('source')
const resolution = ref<'1K' | '2K'>('1K')
const modeBusy = ref(false)
const loadingChat = ref(false)
const thinking = ref(false)
const search = ref(false)
const busy = ref(false)
const pendingFiles = ref<{ id: string; file: File; order: number; error: string; active: boolean }[]>([])
const fileRequests = new Map<string, AbortController>()
const uploadOrders = new Map<string, number>()
let nextUploadOrder = 1
const uploading = computed(() => pendingFiles.value.some(entry => entry.active))
const voice = ref<'idle' | 'opening' | 'recording' | 'processing'>('idle')
const error = ref('')
const copyId = ref('')
const thread = ref<HTMLElement>()
const composer = ref<HTMLTextAreaElement>()
const atEnd = ref(true)
const editedId = ref('')
const editedText = ref('')
const sources = ref<Source[]>([])
const sourceDialog = ref<HTMLDialogElement>()
const audioId = ref('')
const lightbox = ref<InstanceType<typeof ImageLightbox>>()
const desktop = window.matchMedia('(min-width: 768px)')
const historyOpen = ref(desktop.matches)
const activeChatKey = 'curtain-chat:' + props.employeeId
const drafts = new Map<string, { attachments: Attachment[]; assets: string[]; mode: ChatMode }>()
const title = computed(() => conversations.value.find(chat => chat.id === selected.value)?.title || 'AI 对话')
const running = computed(() => messages.value.flatMap(message => message.replies)
  .find(reply => reply.status === 'QUEUED' || reply.status === 'RUNNING'))
const imageMode = computed(() => mode.value === 'image')
const canSend = computed(() => !busy.value && !uploading.value && !modeBusy.value && !loadingChat.value
  && !pendingFiles.value.length && voice.value === 'idle' && (imageMode.value
    ? !imageBusy.value && !!text.value.trim()
    : !running.value && (!!text.value.trim() || !!attachments.value.length)))
const ratio = computed(() => {
  if (ratioFamily.value === 'original') return orientation.value === 'source' ? 'original'
    : orientation.value === 'portrait' ? 'original-v' : 'original-h'
  if (ratioFamily.value === '1:1') return '1:1'
  return orientation.value === 'portrait' ? ratioFamily.value.split(':').reverse().join(':') : ratioFamily.value
})
let watchReply: AbortController | undefined
let pictureTimer: number | undefined
let loadId = 0
let initialized = true
let recording: Recording | undefined
let voiceTimer: number | undefined
let lastDraft: { signature: string; requestId: string } | undefined
let lastRetry: { signature: string; requestId: string } | undefined
let playback: { request: AbortController; audio: AudioContext } | undefined
let voiceRequest: AbortController | undefined

function saveDraft() {
  drafts.set(selected.value, { attachments: [...attachments.value], assets: [...imageAssets.value], mode: mode.value })
}

function restoreDraft() {
  const draft = drafts.get(selected.value)
  text.value = sessionStorage.getItem(activeChatKey + ':draft:' + selected.value) ?? ''
  attachments.value = [...draft?.attachments ?? []]
  imageAssets.value = [...draft?.assets ?? []]
  pendingFiles.value = []
  mode.value = draft?.mode ?? 'chat'
}

watch(text, value => {
  const key = activeChatKey + ':draft:' + selected.value
  if (value) sessionStorage.setItem(key, value)
  else sessionStorage.removeItem(key)
  if (composer.value) {
    composer.value.style.height = 'auto'
    composer.value.style.height = Math.min(composer.value.scrollHeight, 180) + 'px'
  }
}, { flush: 'sync' })

function trackScroll() {
  const view = thread.value
  if (view) atEnd.value = view.scrollHeight - view.clientHeight - view.scrollTop < 56
}

function scrollToEnd() {
  atEnd.value = true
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
  if (busy.value || uploading.value || modeBusy.value || voice.value !== 'idle') return
  if (!desktop.matches) historyOpen.value = false
  watchReply?.abort()
  stopAudio()
  saveDraft()
  loadId++
  selected.value = ''
  localStorage.removeItem(activeChatKey)
  messages.value = []
  restoreDraft()
  editedId.value = ''
  imageBusy.value = false
  loadingChat.value = false
  olderCursor.value = undefined
  resetImageSettings()
  error.value = ''
}

async function open(id: string, reset = true, keepPosition = false, branchChanged = false) {
  const currentLoad = ++loadId
  watchReply?.abort()
  window.clearTimeout(pictureTimer)
  if (reset && selected.value !== id) {
    saveDraft()
    stopAudio()
    selected.value = id
    restoreDraft()
    editedId.value = ''
  } else {
    selected.value = id
  }
  localStorage.setItem(activeChatKey, id)
  if (reset) {
    if (!desktop.matches) historyOpen.value = false
    loadingChat.value = true
    messages.value = []
    olderCursor.value = undefined
    resetImageSettings()
  }
  error.value = ''
  try {
    const [page, context] = await Promise.all([
      json<Page<Message>>(props.request, '/chat/conversations/' + id + '/messages'),
      imageContext(id),
    ])
    if (currentLoad !== loadId) return
    const recent = [...page.items].reverse()
    const overlap = messages.value.findIndex(message => recent.some(item => item.id === message.id))
    const earlier = keepPosition && !branchChanged && overlap > 0 ? messages.value.slice(0, overlap) : []
    messages.value = [...earlier, ...recent]
    if (!earlier.length) olderCursor.value = page.nextCursor
    if (!reset || !drafts.has(id)) mode.value = context.mode
    imageBusy.value = context.generating
    if (context.generating || messages.value.some(message => message.image && imagePending(message.image))) {
      schedulePicturePoll(id, currentLoad)
    }
    if (!keepPosition) scrollToEnd()
    if (running.value) void follow(running.value.replyId)
  } catch (cause) {
    if (currentLoad === loadId) error.value = errorText(cause)
  } finally {
    if (currentLoad === loadId) loadingChat.value = false
  }
}

async function loadOlder() {
  if (!olderCursor.value || !selected.value || loadingOlder.value) return
  const currentLoad = loadId
  loadingOlder.value = true
  try {
    const page = await json<Page<Message>>(props.request,
      '/chat/conversations/' + selected.value + '/messages?before=' + encodeURIComponent(olderCursor.value))
    if (currentLoad !== loadId) return
    const height = thread.value?.scrollHeight ?? 0
    messages.value.unshift(...page.items.reverse())
    olderCursor.value = page.nextCursor
    await nextTick()
    if (thread.value) thread.value.scrollTop += thread.value.scrollHeight - height
  } catch (cause) {
    if (currentLoad === loadId) error.value = errorText(cause)
  } finally {
    loadingOlder.value = false
  }
}

function imageContext(id: string) {
  return json<ImageContext>(props.request, '/chat/conversations/' + id + '/image-context')
}

function schedulePicturePoll(id: string, currentLoad: number) {
  window.clearTimeout(pictureTimer)
  pictureTimer = window.setTimeout(async () => {
    try {
      const pending = messages.value.filter(message => message.image && imagePending(message.image))
      const [context, ...updates] = await Promise.all([
        imageContext(id),
        ...pending.map(message => json<ChatImage>(props.request, '/chat/images/' + message.image!.jobId)),
      ])
      if (currentLoad !== loadId) return
      imageBusy.value = context.generating
      updates.forEach((image, index) => {
        const message = pending[index]!
        message.image = image
        message.imageVersions = message.imageVersions?.map(version => version.jobId === image.jobId ? image : version)
      })
      if (atEnd.value) scrollToEnd()
      if (context.generating || updates.some(imagePending)) schedulePicturePoll(id, currentLoad)
    } catch (cause) {
      if (currentLoad === loadId) {
        error.value = errorText(cause)
        schedulePicturePoll(id, currentLoad)
      }
    }
  }, 2500)
}

async function selectMode(next: ChatMode) {
  if (next === mode.value) return true
  if (modeBusy.value || loadingChat.value) return false
  modeBusy.value = true
  error.value = ''
  try {
    if (selected.value) {
      await json(props.request, '/chat/conversations/' + selected.value + '/image-mode', payload('PUT', { mode: next }))
    }
    mode.value = next
    return true
  } catch (cause) {
    error.value = errorText(cause)
    return false
  } finally {
    modeBusy.value = false
  }
}

function resetImageSettings() {
  imageSettings.value = false
  ratioFamily.value = 'original'
  orientation.value = 'source'
  resolution.value = '1K'
}

function changeFamily() {
  if (ratioFamily.value !== 'original' && orientation.value === 'source') orientation.value = 'landscape'
}

async function sendImage(original?: ChatImage, revisedText?: string) {
  if (!selected.value) {
    const created = await json<Conversation>(props.request, '/chat/conversations', payload('POST', {}))
    selected.value = created.id
    localStorage.setItem(activeChatKey, created.id)
    conversations.value.unshift(created)
  }
  const body = {
    text: revisedText ?? original?.prompt ?? text.value,
    assetIds: original ? [] : imageAssets.value,
    editJobId: original?.jobId,
    ratio: original?.ratio || ratio.value,
    resolution: original?.resolution || resolution.value,
  }
  const signature = JSON.stringify([selected.value, body])
  if (lastDraft?.signature !== signature) lastDraft = { signature, requestId: requestId() }
  const submitted = await json<ChatImage>(props.request, '/chat/conversations/' + selected.value + '/images',
    payload('POST', { ...body, clientRequestId: lastDraft.requestId }))
  lastDraft = undefined
  if (original) {
    const message = messages.value.find(item => item.image?.jobId === original.jobId
      || item.imageVersions?.some(version => version.jobId === original.jobId))
    if (message?.image) {
      const existing = message.imageVersions?.length ? message.imageVersions : [message.image]
      message.imageVersions = [submitted, ...existing.filter(version => version.jobId !== submitted.jobId)]
      message.image = submitted
      message.text = submitted.prompt
    }
  } else {
    text.value = ''
    imageAssets.value = []
  }
  await open(selected.value, false, !!original)
  void list()
}

async function reviseImage(image: ChatImage, text?: string) {
  if (imageBusy.value || busy.value || uploading.value || modeBusy.value || loadingChat.value) return
  busy.value = true
  error.value = ''
  try {
    await sendImage(image, text)
  } catch (cause) {
    error.value = errorText(cause)
  } finally {
    busy.value = false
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
  if (atEnd.value) scrollToEnd()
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
  if (!canSend.value) return
  busy.value = true
  error.value = ''
  try {
    if (imageMode.value) {
      await sendImage()
      return
    }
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

function composerEnter(event: KeyboardEvent) {
  if (isSendEnter(event) && canSend.value) void send()
}

function choose(event: Event) {
  const input = event.target as HTMLInputElement
  const files = Array.from(input.files ?? [])
  input.value = ''
  addFiles(files)
}

function addFiles(files: File[]) {
  if (!files.length) return
  if (busy.value || loadingChat.value || modeBusy.value) return
  if (files.length + pendingFiles.value.length + (imageMode.value ? imageAssets.value.length : attachments.value.length) > 8) {
    error.value = '每条消息最多添加 8 个附件'
    return
  }
  error.value = ''
  for (const file of files) {
    pendingFiles.value.push({ id: requestId(), file, order: nextUploadOrder++, error: '', active: false })
    void uploadFile(pendingFiles.value[pendingFiles.value.length - 1]!)
  }
}

async function uploadFile(entry: typeof pendingFiles.value[number]) {
  const controller = new AbortController()
  fileRequests.set(entry.id, controller)
  entry.active = true
  entry.error = ''
  const options = { ...upload(entry.file), signal: controller.signal }
  try {
    if (imageMode.value) {
      const asset = await json<{ id: string }>(props.request, '/assets', options)
      if (!controller.signal.aborted) {
        uploadOrders.set(asset.id, entry.order)
        imageAssets.value.push(asset.id)
        imageAssets.value.sort((first, second) => (uploadOrders.get(first) ?? 0) - (uploadOrders.get(second) ?? 0))
      }
    } else {
      const attachment = await json<Attachment>(props.request, '/chat/attachments', options)
      if (!controller.signal.aborted) {
        uploadOrders.set(attachment.attachmentId, entry.order)
        attachments.value.push(attachment)
        attachments.value.sort((first, second) =>
          (uploadOrders.get(first.attachmentId) ?? 0) - (uploadOrders.get(second.attachmentId) ?? 0))
      }
    }
    removePendingFile(entry.id)
  } catch (cause) {
    if (!controller.signal.aborted) entry.error = errorText(cause)
  } finally {
    fileRequests.delete(entry.id)
    entry.active = false
  }
}

function removePendingFile(id: string) {
  fileRequests.get(id)?.abort()
  pendingFiles.value = pendingFiles.value.filter(entry => entry.id !== id)
}

function pasteFiles(event: ClipboardEvent) {
  const files = Array.from(event.clipboardData?.files ?? [])
  if (!files.length) return
  event.preventDefault()
  addFiles(files)
}

async function retry(message: Message) {
  const body = { thinking: thinking.value, search: search.value }
  const signature = JSON.stringify([message.id, body])
  if (lastRetry?.signature !== signature) lastRetry = { signature, requestId: requestId() }
  if (await changeTurn(message.id, message.id, () => json(props.request, '/chat/messages/' + message.id + '/replies',
    payload('POST', { ...body, clientRequestId: lastRetry?.requestId })))) lastRetry = undefined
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

function beginEdit(message: Message) {
  editedId.value = message.id
  editedText.value = message.text
  void nextTick(() => thread.value?.querySelector<HTMLTextAreaElement>('.chat-turn-editor textarea')?.focus())
}

async function changeTurn(anchorId: string, nextId: string, action: () => Promise<unknown>) {
  if (busy.value || running.value) return false
  const view = thread.value
  const selector = (id: string) => '[data-turn="' + CSS.escape(id) + '"]'
  const top = view?.querySelector(selector(anchorId))?.getBoundingClientRect().top
  busy.value = true
  error.value = ''
  stopAudio()
  try {
    const result = await action() as { messageId?: string } | undefined
    await open(selected.value, false, true, true)
    await nextTick()
    const next = view?.querySelector(selector(result?.messageId ?? nextId))
    if (view && next && top !== undefined) view.scrollTop += next.getBoundingClientRect().top - top
    trackScroll()
    return true
  } catch (cause) {
    error.value = errorText(cause)
    return false
  } finally {
    busy.value = false
  }
}

function selectVersion(message: Message, id: string, replyId?: string) {
  void changeTurn(message.id, id, () =>
    json(props.request, '/chat/messages/' + id + '/selection', payload('PUT', { replyId })))
}

async function editMessage(message: Message) {
  if (!editedText.value.trim() && !message.attachments.length) return
  const body = { text: editedText.value, editMessageId: message.id, thinking: thinking.value, search: search.value }
  const signature = JSON.stringify([selected.value, body])
  if (lastDraft?.signature !== signature) lastDraft = { signature, requestId: requestId() }
  if (await changeTurn(message.id, message.id, () =>
    json(props.request, '/chat/conversations/' + selected.value + '/messages',
      payload('POST', { ...body, clientRequestId: lastDraft?.requestId })))) {
    editedId.value = ''
    lastDraft = undefined
  }
}

async function continueReply(message: Message, reply: Reply) {
  const signature = reply.replyId + ':continue'
  if (lastRetry?.signature !== signature) lastRetry = { signature, requestId: requestId() }
  if (await changeTurn(message.id, message.id, () =>
    json(props.request, '/chat/replies/' + reply.replyId + '/continue',
      payload('POST', { clientRequestId: lastRetry?.requestId })))) lastRetry = undefined
}

function openSources(entries: Source[]) {
  sources.value = entries
  sourceDialog.value?.showModal()
}

function stopAudio() {
  if (playback) {
    playback.request.abort()
    void playback.audio.close()
    playback = undefined
  }
  audioId.value = ''
}

async function readAloud(reply: Reply) {
  const playing = audioId.value === reply.replyId
  stopAudio()
  if (playing) return
  const stream = { request: new AbortController(), audio: new AudioContext() }
  playback = stream
  audioId.value = reply.replyId
  try {
    await stream.audio.resume()
    const response = await props.request('/chat/replies/' + reply.replyId + '/audio', { signal: stream.request.signal })
    const reader = response.body?.getReader()
    if (!reader) throw new Error('未收到朗读音频')
    let startAt = stream.audio.currentTime
    let pending = new Uint8Array(0)
    try {
      while (!stream.request.signal.aborted) {
        const { done, value } = await reader.read()
        if (done) break
        const pcm = new Uint8Array(pending.length + value.length)
        pcm.set(pending)
        pcm.set(value, pending.length)
        pending = pcm.slice(pcm.length - pcm.length % 2)
        const frames = Math.floor(pcm.length / 2)
        if (!frames) continue
        const data = new DataView(pcm.buffer)
        const buffer = stream.audio.createBuffer(1, frames, 24000)
        const samples = buffer.getChannelData(0)
        for (let i = 0; i < frames; i++) samples[i] = data.getInt16(i * 2, true) / 32768
        const output = stream.audio.createBufferSource()
        output.buffer = buffer
        output.connect(stream.audio.destination)
        startAt = Math.max(startAt, stream.audio.currentTime)
        output.start(startAt)
        startAt += buffer.duration
      }
    } finally {
      await reader.cancel().catch(() => undefined)
    }
    if (playback === stream) window.setTimeout(() => { if (playback === stream) stopAudio() },
      Math.max(0, startAt - stream.audio.currentTime) * 1000)
  } catch (cause) {
    if (playback === stream) {
      error.value = errorText(cause)
      stopAudio()
    }
  }
}

async function copy(id: string, content: string) {
  try {
    await navigator.clipboard.writeText(content)
    copyId.value = id
    window.setTimeout(() => { if (copyId.value === id) copyId.value = '' }, 1000)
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
      const request = new AbortController()
      voiceRequest = request
      const result = await json<{ text: string }>(props.request, '/chat/voice/transcriptions',
        { ...upload(audio), signal: request.signal })
      if (voiceRequest !== request) return
      const input = composer.value
      const start = input?.selectionStart ?? text.value.length
      const end = input?.selectionEnd ?? start
      text.value = text.value.slice(0, start) + result.text + text.value.slice(end)
      await nextTick()
      input?.focus()
      input?.setSelectionRange(start + result.text.length, start + result.text.length)
    } catch (cause) {
      if (!voiceRequest?.signal.aborted) error.value = errorText(cause)
    } finally {
      voiceRequest = undefined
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

function cancelVoice() {
  recording?.cancel()
  recording = undefined
  window.clearTimeout(voiceTimer)
  if (voice.value === 'recording') voice.value = 'idle'
  voiceRequest?.abort()
}

onMounted(() => {
  const remembered = localStorage.getItem(activeChatKey)
  void list()
  if (remembered) void open(remembered)
  else restoreDraft()
})
onUnmounted(() => {
  initialized = false
  loadId++
  watchReply?.abort()
  window.clearTimeout(pictureTimer)
  window.clearTimeout(voiceTimer)
  cancelVoice()
  stopAudio()
  fileRequests.forEach(request => request.abort())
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
          :disabled="busy || uploading || modeBusy || voice !== 'idle'" @click="newChat"><UiIcon name="plus" /></button>
      </header>
      <button v-for="chat in conversations" :key="chat.id" type="button" class="history-item"
        :aria-current="selected === chat.id ? 'page' : undefined" :disabled="busy || uploading || modeBusy || voice !== 'idle'"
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
      <div ref="thread" class="chat-thread" aria-label="对话消息" @scroll.passive="trackScroll">
        <h1 v-if="!selected" class="chat-greeting">AI 对话</h1>
        <button v-if="olderCursor" class="text-button chat-older" type="button" :disabled="loadingOlder" @click="loadOlder">
          {{ loadingOlder ? '加载中…' : '加载更早的消息' }}
        </button>
        <article v-for="message in messages" :key="message.id" :data-turn="message.id" class="chat-turn">
          <ChatImageTurn v-if="message.image" :image="message.image" :versions="message.imageVersions ?? []"
            :request="request" :disabled="imageBusy || busy || uploading || modeBusy || voice !== 'idle'"
            @edit="reviseImage" @retry="reviseImage" />
          <div v-if="message.attachments.length" class="message-attachments">
            <button v-for="file in message.attachments" :key="file.attachmentId" type="button"
              class="attachment-card" :class="{ 'image-card': file.thumbnailUrl }"
              :aria-label="(file.thumbnailUrl ? '查看' : '下载') + file.filename" :title="file.filename"
              @click="file.thumbnailUrl ? lightbox?.open(file.downloadUrl, file.filename, file.downloadUrl) : download(file)">
              <ProtectedImage v-if="file.thumbnailUrl" :request="request" :path="file.thumbnailUrl" :alt="file.filename" />
              <template v-else><UiIcon name="file" /><span>{{ file.filename }}</span></template>
            </button>
          </div>
          <template v-if="!message.image">
            <form v-if="editedId === message.id" class="chat-turn-editor" @submit.prevent="editMessage(message)">
              <textarea v-model="editedText" aria-label="编辑提问" maxlength="32000" rows="3"
                @keydown.enter="event => { if (isSendEnter(event)) editMessage(message) }"></textarea>
              <div class="actions dialog-actions">
                <button type="button" :disabled="busy" @click="editedId = ''">取消</button>
                <button class="primary" :disabled="busy || (!editedText.trim() && !message.attachments.length)">重新发送</button>
              </div>
            </form>
            <template v-else>
              <div v-if="message.text" class="chat-question"><p>{{ message.text }}</p></div>
              <div class="chat-image-turn-actions chat-message-actions" :class="{ 'is-latest': message.id === messages.at(-1)?.id }">
                <button v-if="message.text" type="button" class="icon-button"
                  :title="copyId === message.id ? '已复制' : '复制提问'" :aria-label="copyId === message.id ? '已复制' : '复制提问'"
                  @click="copy(message.id, message.text)"><UiIcon :name="copyId === message.id ? 'check' : 'copy'" /></button>
                <button type="button" class="icon-button" title="编辑提问" aria-label="编辑提问"
                  :disabled="!!running || busy" @click="beginEdit(message)"><UiIcon name="edit" /></button>
                <ChatBranchSwitcher :ids="message.messageVersions?.map(version => version.id) ?? []" :active="message.id"
                  label="提问版本" :disabled="!!running || busy" @select="id => selectVersion(message, id)" />
              </div>
            </template>
          </template>
          <div v-for="reply in [current(message)].filter((item): item is Reply => !!item)" :key="reply.replyId" class="chat-answer">
            <details v-if="reply.reasoning || reply.steps?.length" class="chat-process">
              <summary>{{ reply.reasoning ? '深度思考' : '联网过程' }}</summary>
              <ChatMarkdown v-if="reply.reasoning" :text="reply.reasoning" />
              <ul v-if="reply.steps?.length">
                <li v-for="(step, index) in reply.steps" :key="index">
                  {{ step.name === 'deepseek_read_url' ? '阅读链接' : '联网搜索' }} {{ step.query || step.url }}
                </li>
              </ul>
            </details>
            <ChatMarkdown v-if="reply.text" :text="reply.text" :sources="reply.sources" />
            <p v-if="(current(message)?.status === 'RUNNING' || current(message)?.status === 'QUEUED') && !current(message)?.text"
              class="with-icon chat-reply-progress" :class="{ 'is-reasoning': current(message)?.reasoningReceived }" role="status">
              <UiIcon v-if="reply.reasoningReceived" name="think" />
              <span v-else class="chat-waiting" aria-hidden="true"><i></i><i></i><i></i></span>
              {{ reply.reasoningReceived ? '深度思考中…' : '等待回复…' }}
            </p>
            <p v-if="current(message)?.status === 'FAILED'" class="error">生成失败</p>
            <p v-else-if="current(message)?.status === 'STOPPED'">已停止</p>
            <p v-else-if="current(message)?.status === 'INTERRUPTED'">生成已中断</p>
            <button v-if="reply.sources.length" type="button" class="with-icon chat-source-summary" aria-label="来源"
              @click="openSources(reply.sources)"><UiIcon name="search" />{{ reply.sources.length }} 个来源</button>
            <div v-if="reply.status !== 'QUEUED' && reply.status !== 'RUNNING'" class="reply-actions chat-message-actions"
              :class="{ 'is-latest': message.id === messages.at(-1)?.id }">
              <ChatBranchSwitcher :ids="message.replies.map(version => version.replyId)" :active="reply.replyId"
                label="回答版本" :disabled="busy || !!running" @select="id => selectVersion(message, message.id, id)" />
              <button v-if="current(message)?.text" type="button" class="icon-button"
                :aria-label="copyId === current(message)?.replyId ? '已复制' : '复制'"
                :title="copyId === reply.replyId ? '已复制' : '复制'" @click="copy(reply.replyId, reply.text)">
                <UiIcon :name="copyId === current(message)?.replyId ? 'check' : 'copy'" />
              </button>
              <button v-if="reply.text" type="button" class="icon-button"
                :aria-label="audioId === reply.replyId ? '停止朗读' : '朗读'" :title="audioId === reply.replyId ? '停止朗读' : '朗读'"
                @click="readAloud(reply)"><UiIcon :name="audioId === reply.replyId ? 'stop' : 'speaker'" /></button>
              <button v-if="!running" type="button" class="icon-button" aria-label="重新生成" title="重新生成"
                :disabled="busy" @click="retry(message)"><UiIcon name="refresh" /></button>
              <button v-if="reply.canContinue && message.id === messages.at(-1)?.id" type="button" class="chat-continue"
                :disabled="busy || !!running" @click="continueReply(message, reply)">继续生成</button>
            </div>
          </div>
        </article>
      </div>
      <button v-if="!atEnd && messages.length" type="button" class="icon-button chat-jump"
        aria-label="回到最新消息" title="回到最新消息" @click="scrollToEnd"><UiIcon name="down" /></button>
      <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
      <form class="chat-composer" @submit.prevent="send" @dragover.prevent @drop.prevent="addFiles(Array.from($event.dataTransfer?.files ?? []))">
        <div v-if="pendingFiles.length" class="draft-attachments">
          <div v-for="entry in pendingFiles" :key="entry.id" class="attachment-card chat-pending-file">
            <span v-if="entry.active" class="spinner" role="status" aria-label="正在上传"></span>
            <button v-else class="icon-button" type="button" aria-label="重试上传" :title="entry.error" @click="uploadFile(entry)">
              <UiIcon name="refresh" />
            </button>
            <span :title="entry.file.name">{{ entry.file.name }}</span>
            <button class="icon-button attachment-remove" type="button" aria-label="移除附件" @click="removePendingFile(entry.id)">
              <UiIcon name="close" />
            </button>
          </div>
        </div>
        <div v-if="imageMode && imageAssets.length" class="draft-attachments">
          <div v-for="(asset, index) in imageAssets" :key="asset" class="attachment-card image-card">
            <ProtectedImage :request="request" :path="'/assets/' + asset" alt="参考图" />
            <button type="button" class="icon-button attachment-remove" aria-label="移除参考图"
              @click="imageAssets.splice(index, 1)"><UiIcon name="close" /></button>
          </div>
        </div>
        <div v-if="!imageMode && attachments.length" class="draft-attachments">
          <div v-for="(file, index) in attachments" :key="file.attachmentId" class="attachment-card"
            :class="{ 'image-card': file.thumbnailUrl }">
            <ProtectedImage v-if="file.thumbnailUrl" :request="request" :path="file.thumbnailUrl" :alt="file.filename" />
            <template v-else><UiIcon name="file" /><span>{{ file.filename }}</span></template>
            <button type="button" class="icon-button attachment-remove" :aria-label="'移除' + file.filename"
              @click="attachments.splice(index, 1)"><UiIcon name="close" /></button>
          </div>
        </div>
        <textarea ref="composer" v-model="text" aria-label="消息" :placeholder="imageMode ? '描述要生成或修改的图片' : '请输入消息'"
          :maxlength="imageMode ? 600 : 32000" :disabled="busy || loadingChat" rows="2"
          @keydown.enter="composerEnter" @paste="pasteFiles"></textarea>
        <div v-if="imageMode && imageSettings" class="parameter-grid chat-image-settings">
          <label>画幅
            <select v-model="ratioFamily" @change="changeFamily">
              <option value="original">自动</option><option>1:1</option><option>4:3</option><option>16:9</option>
            </select>
          </label>
          <label>分辨率<select v-model="resolution"><option>1K</option><option>2K</option></select></label>
          <label>横竖屏
            <select v-model="orientation" :disabled="ratioFamily === '1:1'">
              <option v-if="ratioFamily === 'original'" value="source">自动</option>
              <option value="landscape">横屏</option><option value="portrait">竖屏</option>
            </select>
          </label>
        </div>
        <div class="composer-tools">
          <button v-if="!imageMode" type="button" class="with-icon chat-text-option" :aria-pressed="thinking"
            aria-label="深度思考" title="深度思考" @click="thinking = !thinking">
            <UiIcon name="think" /><span>深度思考</span>
          </button>
          <button v-if="!imageMode" type="button" class="with-icon chat-text-option" :aria-pressed="search"
            aria-label="联网搜索" title="联网搜索" @click="search = !search">
            <UiIcon name="search" /><span>联网搜索</span>
          </button>
          <button type="button" class="with-icon" aria-label="图片生成" :aria-pressed="imageMode"
            :disabled="busy || pendingFiles.length > 0 || loadingChat || modeBusy || voice !== 'idle'"
            @click="selectMode(imageMode ? 'chat' : 'image')">
            <UiIcon name="image" />图片生成
          </button>
          <button v-if="imageMode" type="button" class="icon-button" aria-label="图片参数" title="图片参数"
            :aria-expanded="imageSettings" @click="imageSettings = !imageSettings"><UiIcon name="settings" /></button>
          <label class="file-button icon-button attach-button" :title="imageMode ? '添加参考图' : '添加图片或文件'">
            <span v-if="uploading" class="spinner" role="status" aria-label="正在处理附件"></span>
            <UiIcon v-else name="attach" />
            <input type="file" multiple :accept="imageMode ? 'image/jpeg,image/png' : undefined"
              :aria-label="imageMode ? '添加参考图' : '添加图片或文件'"
              :disabled="busy || loadingChat || modeBusy" @change="choose" />
          </label>
          <button type="button" class="icon-button" :aria-pressed="voice === 'recording'"
            :aria-label="voice === 'recording' ? '结束录音' : '语音输入'" :title="voice === 'recording' ? '结束录音' : '语音输入'"
            :disabled="voice === 'opening' || voice === 'processing' || busy" @click="voiceInput">
            <span v-if="voice === 'processing' || voice === 'opening'" class="spinner" role="status" aria-label="正在处理语音"></span>
            <UiIcon v-else :name="voice === 'recording' ? 'stop' : 'mic'" />
          </button>
          <button v-if="voice === 'recording' || voice === 'processing'" type="button" class="icon-button"
            aria-label="取消语音" title="取消语音" @click="cancelVoice"><UiIcon name="close" /></button>
          <button v-if="running && !imageMode" type="button" class="primary icon-button send-button" aria-label="停止" title="停止"
            @click="stop"><UiIcon name="stop" /></button>
          <button v-else class="primary icon-button send-button" :aria-label="imageMode ? '生成图片' : '发送'"
            :title="imageMode ? '生成图片' : '发送'" :disabled="!canSend">
            <UiIcon name="send" />
          </button>
        </div>
      </form>
    </section>
    <ImageLightbox ref="lightbox" :request="request" />
    <dialog ref="sourceDialog" class="chat-source-dialog" @click.self="sourceDialog?.close()">
      <header><h2>来源</h2><button type="button" class="icon-button" aria-label="关闭" @click="sourceDialog?.close()"><UiIcon name="close" /></button></header>
      <ol class="chat-sources">
        <li v-for="(source, index) in sources" :key="index">
          <a :href="source.url" target="_blank" rel="noopener noreferrer">{{ source.title || source.url }}</a>
        </li>
      </ol>
    </dialog>
  </div>
</template>
