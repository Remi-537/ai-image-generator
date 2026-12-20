<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'

import UiIcon from '../UiIcon.vue'
import { errorText, json, payload, upload, type ApiRequest } from './api'
import ProtectedImage from './ProtectedImage.vue'

type Slot = 'sceneId' | 'fabricId' | 'sheerId'
type Region = { left: number; top: number; right: number; bottom: number }
type Job = {
  id: string; sceneId: string; fabricId?: string; sheerId?: string
  ratio: string; resolution: string; prompt: string; status: string; error?: string; createdAt: number; region?: Region
}

const props = defineProps<{ request: ApiRequest }>()
defineEmits<{ back: [] }>()
const slots: { key: Slot; label: string }[] = [
  { key: 'sceneId', label: '现场照片' }, { key: 'fabricId', label: '布帘' }, { key: 'sheerId', label: '纱帘' },
]
const ratioFamilies: Record<string, string> = { '3:4': '4:3', '9:16': '16:9', 'original-h': 'original', 'original-v': 'original' }
const assets = ref<Partial<Record<Slot, string>>>({})
const parent = ref<Job>()
const family = ref('original')
const orientation = ref('source')
const resolution = ref('1K')
const prompt = ref('')
const region = ref<Region>()
const jobs = ref<Job[]>([])
const tab = ref<'form' | 'history'>('form')
const error = ref('')
const saving = ref(false)
const uploading = ref<Slot>()
const refreshing = ref(false)
const more = ref(false)
const preview = ref<HTMLDialogElement>()
const previewPath = ref('')
const previewLabel = ref('')
const previewJob = ref<Job>()
const zoom = ref(1)
const selecting = ref(false)
const sketch = ref<Region>()
const start = ref<{ x: number; y: number }>()
const pending = (job: Job) => ['QUEUED', 'SUBMITTING', 'RUNNING', 'SAVING'].includes(job.status)

const ratio = computed(() => {
  if (family.value === 'original') return orientation.value === 'source' ? 'original'
    : orientation.value === 'portrait' ? 'original-v' : 'original-h'
  if (family.value === '1:1') return '1:1'
  return orientation.value === 'portrait' ? family.value.split(':').reverse().join(':') : family.value
})

watch(family, (value) => {
  if (value !== 'original' && value !== '1:1' && orientation.value === 'source') orientation.value = 'landscape'
})

function asset(id: string) {
  return '/assets/' + id
}

function image(job: Job, variant: 'thumbnail' | 'preview' | 'original') {
  return '/jobs/' + job.id + '/images/' + variant
}

async function choose(slot: Slot, event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  error.value = ''
  uploading.value = slot
  try {
    const result = await json<{ id: string }>(props.request, '/assets', upload(file))
    assets.value[slot] = result.id
    if (slot === 'sceneId') region.value = undefined
  } catch (cause) {
    error.value = errorText(cause)
  } finally {
    uploading.value = undefined
  }
}

function remove(slot: Slot) {
  delete assets.value[slot]
  if (slot === 'sceneId') region.value = undefined
}

async function refresh(before?: string) {
  if (refreshing.value) return
  refreshing.value = true
  try {
    const list = await json<Job[]>(props.request, '/jobs' + (before ? '?before=' + encodeURIComponent(before) : ''))
    if (before) {
      jobs.value.push(...list)
      more.value = list.length === 40
    } else {
      const ids = new Set(list.map(job => job.id))
      const older = jobs.value.filter(job => !ids.has(job.id))
      jobs.value = [...list, ...older]
      if (!older.length) more.value = list.length === 40
      const updates = await Promise.all(older.filter(pending).map(job => json<Job>(props.request, '/jobs/' + job.id)))
      for (const update of updates) {
        const index = jobs.value.findIndex(job => job.id === update.id)
        if (index >= 0) jobs.value[index] = update
      }
    }
  } catch (cause) {
    error.value = errorText(cause)
  } finally {
    refreshing.value = false
  }
}

async function generate() {
  if (!assets.value.sceneId || saving.value || uploading.value) return
  error.value = ''
  saving.value = true
  try {
    const job = await json<Job>(props.request, '/jobs', payload('POST', {
      ...assets.value, parentId: parent.value?.id, model: 'qwen', ratio: ratio.value,
      resolution: resolution.value, prompt: prompt.value, region: region.value,
    }))
    if (!jobs.value.some(existing => existing.id === job.id)) jobs.value.unshift(job)
    tab.value = 'history'
    void refresh()
  } catch (cause) {
    error.value = errorText(cause)
  } finally {
    saving.value = false
  }
}

function edit(job: Job) {
  parent.value = job.status === 'COMPLETED' ? job : undefined
  assets.value = { sceneId: job.sceneId, fabricId: job.fabricId, sheerId: job.sheerId }
  family.value = ratioFamilies[job.ratio] || job.ratio
  orientation.value = ['3:4', '9:16', 'original-v'].includes(job.ratio) ? 'portrait'
    : job.ratio === 'original' ? 'source' : 'landscape'
  resolution.value = ['2K', 'high'].includes(job.resolution) ? '2K' : '1K'
  prompt.value = job.prompt
  region.value = job.region
  tab.value = 'form'
  preview.value?.close()
}

function showImage(path: string, label: string, job?: Job, select = false) {
  previewPath.value = path
  previewLabel.value = label
  previewJob.value = job
  zoom.value = 1
  selecting.value = select
  sketch.value = select ? region.value : undefined
  start.value = undefined
  preview.value?.showModal()
}

function point(event: PointerEvent) {
  const image = (event.currentTarget as HTMLElement).querySelector('img')
  const box = image?.getBoundingClientRect()
  if (!box?.width || !box.height) return
  const bound = (value: number) => Math.min(1, Math.max(0, value))
  return { x: bound((event.clientX - box.left) / box.width), y: bound((event.clientY - box.top) / box.height) }
}

function beginRegion(event: PointerEvent) {
  if (!selecting.value) return
  start.value = point(event)
  if (start.value) (event.currentTarget as HTMLElement).setPointerCapture(event.pointerId)
}

function moveRegion(event: PointerEvent) {
  const from = start.value
  const to = point(event)
  if (!from || !to) return
  sketch.value = { left: Math.min(from.x, to.x), top: Math.min(from.y, to.y),
    right: Math.max(from.x, to.x), bottom: Math.max(from.y, to.y) }
}

function saveRegion() {
  if (sketch.value && sketch.value.right > sketch.value.left && sketch.value.bottom > sketch.value.top) {
    region.value = sketch.value
  }
  preview.value?.close()
}

async function download(job: Job) {
  try {
    const blob = await (await props.request(image(job, 'original'))).blob()
    const url = URL.createObjectURL(blob)
    const link = document.createElement('a')
    link.href = url
    link.download = 'curtain-' + job.id + (blob.type === 'image/png' ? '.png' : '.jpg')
    link.click()
    window.setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch (cause) {
    error.value = errorText(cause)
  }
}

let timer: number | undefined
onMounted(() => {
  void refresh()
  timer = window.setInterval(() => {
    if (jobs.value.some(pending)) void refresh()
  }, 4000)
})
onUnmounted(() => window.clearInterval(timer))
</script>

<template>
  <div class="workspace curtain-page">
    <header class="page-title">
      <div class="heading">
        <button type="button" class="icon-button" :aria-label="tab === 'history' ? '返回试装' : '返回工具'"
          :title="tab === 'history' ? '返回试装' : '返回工具'" @click="tab === 'history' ? tab = 'form' : $emit('back')">
          <UiIcon name="back" />
        </button>
        <h1>{{ tab === 'history' ? '历史记录' : '窗帘试装台' }}</h1>
      </div>
      <button v-if="tab === 'form'" type="button" class="with-icon" @click="tab = 'history'; refresh()">
        <UiIcon name="clock" />历史记录
      </button>
    </header>
    <p v-if="error" class="feedback error" role="alert">{{ error }}</p>
    <form v-if="tab === 'form'" class="fields tool-form" @submit.prevent="generate">
      <div class="upload-grid">
        <section v-for="slot in slots" :key="slot.key" class="upload-tile">
          <div class="photo-card" :class="{ filled: assets[slot.key] }" :aria-busy="uploading === slot.key">
            <button v-if="assets[slot.key]" type="button" class="photo-open" :aria-label="'查看' + slot.label"
              @click="showImage(asset(assets[slot.key]!), slot.label)">
              <ProtectedImage :path="asset(assets[slot.key]!)" :alt="slot.label" :request="request" />
            </button>
            <label v-if="!assets[slot.key] || slot.key !== 'sceneId' || !parent" class="file-button"
              :class="assets[slot.key] ? 'photo-replace' : 'photo-empty'"
              :title="(assets[slot.key] ? '更换' : '选择') + slot.label">
              <span v-if="uploading === slot.key" class="spinner" role="status" aria-label="正在处理"></span>
              <UiIcon v-else :name="assets[slot.key] ? 'replace' : 'plus'" />
              <input type="file" accept="image/jpeg,image/png"
                :aria-label="(assets[slot.key] ? '更换' : '选择') + slot.label" :disabled="!!uploading"
                @change="choose(slot.key, $event)" />
            </label>
            <button v-if="assets[slot.key] && (slot.key !== 'sceneId' || !parent)" class="icon-button photo-remove"
              type="button" :aria-label="'移除' + slot.label" @click="remove(slot.key)">
              <UiIcon name="close" />
            </button>
            <button v-if="slot.key === 'sceneId' && assets.sceneId" class="icon-button photo-crop" type="button"
              aria-label="框选窗户" title="框选窗户" @click="showImage(asset(assets.sceneId), '框选窗户', undefined, true)">
              <UiIcon name="crop" />
            </button>
          </div>
          <h2>{{ slot.label }}</h2>
        </section>
      </div>
      <div class="parameter-grid">
        <label>画幅<select v-model="family"><option value="original">沿用照片</option><option>1:1</option><option>4:3</option><option>16:9</option></select></label>
        <label>分辨率<select v-model="resolution"><option>1K</option><option>2K</option></select></label>
        <label>横竖屏<select v-model="orientation" :disabled="family === '1:1'">
          <option v-if="family === 'original'" value="source">跟随照片</option>
          <option value="landscape">横屏</option><option value="portrait">竖屏</option>
        </select></label>
      </div>
      <label>效果要求<textarea v-model="prompt" rows="3" maxlength="600"></textarea></label>
      <button class="primary" :disabled="!assets.sceneId || saving || !!uploading">
        <span v-if="saving" class="spinner" aria-hidden="true"></span>
        {{ saving ? '提交中…' : '生成效果图' }}
      </button>
    </form>
    <section v-else class="job-list">
      <p v-if="!jobs.length" class="empty">{{ refreshing ? '正在加载…' : '暂无历史记录' }}</p>
      <article v-for="job in jobs" :key="job.id" class="job-item">
        <button v-if="job.status === 'COMPLETED'" type="button" class="job-image"
          @click="showImage(image(job, 'preview'), '效果图', job)">
          <ProtectedImage :request="request" :path="image(job, 'thumbnail')" alt="效果图" />
        </button>
        <div>
          <strong>{{ job.prompt || '窗帘效果图' }}</strong>
          <p>{{ new Date(job.createdAt).toLocaleString('zh-CN') }} · {{ job.resolution }}</p>
          <p v-if="job.status === 'FAILED'" class="error">{{ job.error || '生成失败' }}</p>
          <p v-else-if="pending(job)" class="with-icon" role="status"><span class="spinner"></span>生成中…</p>
          <div v-else-if="job.status === 'COMPLETED'" class="tool-actions">
            <button type="button" class="text-button" @click="edit(job)">编辑</button>
            <button type="button" class="text-button" @click="download(job)">下载原图</button>
          </div>
          <button v-if="job.status === 'FAILED'" type="button" class="text-button" @click="edit(job)">修改后重试</button>
        </div>
      </article>
      <button v-if="more" type="button" :disabled="refreshing" @click="refresh(jobs.at(-1)?.id)">加载更多</button>
    </section>
    <dialog ref="preview" class="photo-dialog" :aria-label="previewLabel" @close="previewPath = ''">
      <div class="tool-actions">
        <button v-if="!selecting" type="button" aria-label="缩小" @click="zoom = Math.max(1, zoom - .25)">−</button>
        <button v-if="!selecting" type="button" aria-label="放大" @click="zoom = Math.min(3, zoom + .25)">+</button>
        <button v-if="previewJob" type="button" @click="download(previewJob)">下载原图</button>
        <button v-if="selecting" type="button" class="primary" @click="saveRegion">确认范围</button>
        <button type="button" @click="preview?.close()">关闭</button>
      </div>
      <div class="photo-canvas">
        <div v-if="previewPath" class="photo-stage" :class="{ selecting }" :style="{ width: (zoom * 100) + '%' }"
          @pointerdown="beginRegion" @pointermove="moveRegion" @pointerup="moveRegion($event); start = undefined"
          @pointercancel="start = undefined">
          <ProtectedImage :request="request" :path="previewPath" :alt="previewLabel" />
          <div v-if="sketch" class="marked-area" :style="{ left: sketch.left * 100 + '%', top: sketch.top * 100 + '%',
            width: (sketch.right-sketch.left) * 100 + '%', height: (sketch.bottom-sketch.top) * 100 + '%' }"></div>
        </div>
      </div>
    </dialog>
  </div>
</template>
