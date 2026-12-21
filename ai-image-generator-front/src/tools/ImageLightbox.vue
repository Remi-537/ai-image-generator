<script setup lang="ts">
import { ref } from 'vue'

import UiIcon from '../UiIcon.vue'
import type { ApiRequest } from './api'
import ProtectedImage from './ProtectedImage.vue'

defineProps<{ request: ApiRequest }>()
const dialog = ref<HTMLDialogElement>()
const photo = ref<{ path: string; alt: string; download?: string }>()
const zoom = ref(1)

function open(path: string, alt: string, download?: string) {
  photo.value = { path, alt, download }
  zoom.value = 1
  dialog.value?.showModal()
}

defineExpose({ open })
</script>

<template>
  <dialog ref="dialog" class="chat-lightbox" aria-label="图片预览" @close="photo = undefined" @click.self="dialog?.close()">
    <div class="chat-lightbox-actions">
      <button class="icon-button" type="button" aria-label="缩小" :disabled="zoom <= 1"
        @click="zoom = Math.max(1, zoom - .25)">−</button>
      <button class="icon-button" type="button" aria-label="放大" :disabled="zoom >= 3"
        @click="zoom = Math.min(3, zoom + .25)">+</button>
      <a v-if="photo?.download" class="icon-button" :href="photo.download" download
        aria-label="下载原图" title="下载原图"><UiIcon name="download" /></a>
      <button type="button" class="icon-button" aria-label="关闭图片预览" autofocus
        @click="dialog?.close()"><UiIcon name="close" /></button>
    </div>
    <div v-if="photo" class="chat-lightbox-canvas" @click.self="dialog?.close()">
      <div class="chat-lightbox-photo" :class="{ zoomed: zoom > 1 }"
        :style="{ minWidth: (zoom * 100) + '%', minHeight: (zoom * 100) + '%' }" @click.self="dialog?.close()">
        <ProtectedImage :path="photo.path" :alt="photo.alt" :request="request" />
      </div>
    </div>
  </dialog>
</template>
