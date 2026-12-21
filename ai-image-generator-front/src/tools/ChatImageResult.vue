<script setup lang="ts">
import { computed, ref } from 'vue'

import UiIcon from '../UiIcon.vue'
import type { ApiRequest } from './api'
import { imagePath, imagePending, type ChatImage } from './chatImages'
import ProtectedImage from './ProtectedImage.vue'

const props = defineProps<{ image: ChatImage; request: ApiRequest; editingDisabled: boolean }>()
defineEmits<{ edit: [image: ChatImage]; retry: [image: ChatImage] }>()
const dialog = ref<HTMLDialogElement>()
const preview = ref(false)
const zoom = ref(1)
const showPrompt = ref(false)
const label = computed(() => ({
  QUEUED: '排队中',
  REWRITING: '优化提示词',
  GENERATING: '生成中',
  SAVING: '保存图片',
  COMPLETED: '',
  FAILED: '',
})[props.image.status])

function open(prompt = false) {
  zoom.value = 1
  showPrompt.value = prompt
  preview.value = true
  dialog.value?.showModal()
}
</script>

<template>
  <div class="chat-image-result">
    <p v-if="imagePending(image)" class="with-icon" role="status"><span class="spinner"></span>{{ label }}</p>
    <p v-else-if="image.status === 'FAILED'" class="error">{{ image.error || '图片生成失败' }}</p>
    <button v-else class="chat-result-thumbnail" type="button" aria-label="预览生成图片" @click="open()">
      <ProtectedImage :path="imagePath(image.jobId, 'thumbnail')" alt="生成图片" :request="request" />
    </button>
    <div v-if="!imagePending(image)" class="reply-actions">
      <button class="icon-button" type="button" aria-label="编辑这条提示词" title="编辑这条提示词"
        :disabled="editingDisabled" @click="$emit('edit', image)"><UiIcon name="edit" /></button>
      <button v-if="image.status === 'FAILED'" class="icon-button" type="button" aria-label="重试图片生成" title="重试图片生成"
        :disabled="editingDisabled" @click="$emit('retry', image)"><UiIcon name="refresh" /></button>
      <a v-if="image.status === 'COMPLETED'" class="icon-button" :href="imagePath(image.jobId, 'original')" download
        aria-label="下载原图" title="下载原图"><UiIcon name="download" /></a>
      <button v-if="image.rewrittenPrompt && image.status === 'COMPLETED'" type="button" class="icon-button"
        aria-label="查看实际提示词" title="查看实际提示词" @click="open(true)"><UiIcon name="file" /></button>
    </div>
    <dialog ref="dialog" class="photo-dialog chat-photo-dialog" aria-label="生成图片" @close="preview = false">
      <div class="tool-actions">
        <button type="button" aria-label="缩小" @click="zoom = Math.max(1, zoom - .25)">−</button>
        <button type="button" aria-label="放大" @click="zoom = Math.min(3, zoom + .25)">+</button>
        <a :href="imagePath(image.jobId, 'original')" download>下载原图</a>
        <button type="button" class="icon-button" aria-label="关闭" @click="dialog?.close()"><UiIcon name="close" /></button>
      </div>
      <div v-if="preview" class="photo-canvas">
        <div class="photo-stage" :style="{ width: (zoom * 100) + '%' }">
          <ProtectedImage :path="imagePath(image.jobId, 'preview')" alt="生成图片" :request="request" />
        </div>
      </div>
      <details v-if="image.rewrittenPrompt" :open="showPrompt">
        <summary>实际提示词</summary>
        <p>{{ image.rewrittenPrompt }}</p>
      </details>
    </dialog>
  </div>
</template>
