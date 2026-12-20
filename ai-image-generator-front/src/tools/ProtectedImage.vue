<script setup lang="ts">
import { ref, watch } from 'vue'

import type { ApiRequest } from './api'

const props = defineProps<{ path: string; alt: string; request: ApiRequest }>()
const src = ref('')

watch(() => props.path, async (path, _, cleanup) => {
  const loading = new AbortController()
  let image = ''
  src.value = ''
  cleanup(() => {
    loading.abort()
    if (image) URL.revokeObjectURL(image)
  })
  if (!path) return
  try {
    const response = await props.request(path, { signal: loading.signal })
    const blob = await response.blob()
    if (loading.signal.aborted) return
    image = URL.createObjectURL(blob)
    src.value = image
  } catch {
    // 图片失败时保留文字占位，列表与表单仍可操作。
  }
}, { immediate: true })
</script>

<template>
  <img v-if="src" :src="src" :alt="alt" />
  <span v-else class="image-placeholder">{{ alt }}</span>
</template>
