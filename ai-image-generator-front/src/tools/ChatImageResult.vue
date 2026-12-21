<script setup lang="ts">
import { computed, ref } from 'vue'

import UiIcon from '../UiIcon.vue'
import type { ApiRequest } from './api'
import { imagePath, imagePending, type ChatImage } from './chatImages'
import ImageLightbox from './ImageLightbox.vue'
import ProtectedImage from './ProtectedImage.vue'

const props = defineProps<{ image: ChatImage; request: ApiRequest; editingDisabled: boolean }>()
defineEmits<{ retry: [image: ChatImage] }>()
const lightbox = ref<InstanceType<typeof ImageLightbox>>()
const promptDialog = ref<HTMLDialogElement>()
const label = computed(() => ({
  QUEUED: '排队中',
  REWRITING: '优化提示词',
  GENERATING: '生成中',
  SAVING: '保存图片',
  COMPLETED: '',
  FAILED: '',
})[props.image.status])

function openImage() {
  lightbox.value?.open(imagePath(props.image.jobId, 'preview'), '生成图片', imagePath(props.image.jobId, 'original'))
}
</script>

<template>
  <div class="chat-image-result">
    <p v-if="imagePending(image)" class="with-icon chat-reply-progress" role="status"><span class="spinner"></span>{{ label }}</p>
    <p v-else-if="image.status === 'FAILED'" class="error">{{ image.error || '图片生成失败' }}</p>
    <button v-else class="chat-result-thumbnail" type="button" aria-label="预览生成图片" @click="openImage">
      <ProtectedImage :path="imagePath(image.jobId, 'thumbnail')" alt="生成图片" :request="request" />
    </button>
    <div v-if="!imagePending(image)" class="reply-actions chat-image-result-actions">
      <button v-if="image.status === 'FAILED'" class="icon-button" type="button" aria-label="重试图片生成" title="重试图片生成"
        :disabled="editingDisabled" @click="$emit('retry', image)"><UiIcon name="refresh" /></button>
      <a v-if="image.status === 'COMPLETED'" class="icon-button" :href="imagePath(image.jobId, 'original')" download
        aria-label="下载原图" title="下载原图"><UiIcon name="download" /></a>
      <button v-if="image.rewrittenPrompt" type="button" class="icon-button"
        aria-label="查看提示词" title="查看提示词" @click="promptDialog?.showModal()"><UiIcon name="file" /></button>
    </div>
    <ImageLightbox ref="lightbox" :request="request" />
    <dialog ref="promptDialog" class="chat-prompt-dialog" aria-label="实际提示词" @click.self="promptDialog?.close()">
      <div class="chat-prompt-content">
        <header class="page-title">
          <h2>实际提示词</h2>
          <button type="button" class="icon-button" aria-label="关闭提示词" autofocus
            @click="promptDialog?.close()"><UiIcon name="close" /></button>
        </header>
        <p>{{ image.rewrittenPrompt }}</p>
      </div>
    </dialog>
  </div>
</template>
