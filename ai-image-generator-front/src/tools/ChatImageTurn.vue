<script setup lang="ts">
import { computed, ref, watch } from 'vue'

import UiIcon from '../UiIcon.vue'
import type { ApiRequest } from './api'
import { imagePath, imagePending, isSendEnter, type ChatImage } from './chatImages'
import ChatImageResult from './ChatImageResult.vue'
import ImageLightbox from './ImageLightbox.vue'
import ProtectedImage from './ProtectedImage.vue'

const props = defineProps<{
  image: ChatImage
  versions: ChatImage[]
  request: ApiRequest
  disabled: boolean
}>()
const emit = defineEmits<{ edit: [image: ChatImage, text: string]; retry: [image: ChatImage] }>()
const chosen = ref('')
const draft = ref('')
const editor = ref<HTMLTextAreaElement>()
const lightbox = ref<InstanceType<typeof ImageLightbox>>()
const editing = ref(false)
const versions = computed(() => props.versions.length ? props.versions : [props.image])
const shown = computed(() => versions.value.find(image => image.jobId === chosen.value) ?? props.image)

watch(() => props.image.jobId, id => {
  chosen.value = id
  editing.value = false
}, { immediate: true })
watch(editor, value => value?.focus())

function edit() {
  draft.value = shown.value.prompt
  editing.value = true
}

function submit() {
  const text = draft.value.trim()
  if (!props.disabled && text) emit('edit', shown.value, text)
}

function keydown(event: KeyboardEvent) {
  if (isSendEnter(event)) submit()
}
</script>

<template>
  <div v-if="shown.baseJobId || shown.assetIds.length" class="message-attachments chat-image-refs">
    <button v-if="shown.baseJobId" type="button" class="attachment-card image-card" aria-label="查看本轮底图"
      @click="lightbox?.open(imagePath(shown.baseJobId, 'preview'), '本轮底图', imagePath(shown.baseJobId, 'original'))">
      <ProtectedImage :request="request" :path="imagePath(shown.baseJobId, 'thumbnail')" alt="本轮底图" />
    </button>
    <button v-for="asset in shown.assetIds" :key="asset" type="button" class="attachment-card image-card"
      aria-label="查看本轮参考图" @click="lightbox?.open('/assets/' + asset, '本轮参考图', '/api/assets/' + asset)">
      <ProtectedImage :request="request" :path="'/assets/' + asset" alt="本轮参考图" />
    </button>
  </div>
  <form v-if="editing" class="chat-turn-editor" @submit.prevent="submit">
    <textarea ref="editor" v-model="draft" aria-label="编辑本轮图片要求" maxlength="600" rows="3"
      :disabled="disabled" @keydown.enter="keydown"></textarea>
    <div class="actions dialog-actions">
      <button type="button" :disabled="disabled" @click="editing = false">取消</button>
      <button class="primary" :disabled="disabled || !draft.trim()">重新发送</button>
    </div>
  </form>
  <div v-else class="chat-image-question">
    <div class="chat-question"><p>{{ shown.prompt }}</p></div>
    <div class="chat-image-turn-actions">
      <button v-if="!imagePending(image)" type="button" class="icon-button" aria-label="编辑本轮图片要求"
        title="编辑本轮图片要求" :disabled="disabled" @click="edit"><UiIcon name="edit" /></button>
      <select v-if="versions.length > 1" v-model="chosen" aria-label="图片版本">
        <option v-for="(entry, index) in versions" :key="entry.jobId" :value="entry.jobId">
          第 {{ versions.length - index }} 版
        </option>
      </select>
    </div>
  </div>
  <ChatImageResult :image="shown" :request="request" :editing-disabled="disabled" @retry="emit('retry', shown)" />
  <ImageLightbox ref="lightbox" :request="request" />
</template>
