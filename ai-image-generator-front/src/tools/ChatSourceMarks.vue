<script setup lang="ts">
import UiIcon from '../UiIcon.vue'
import type { Source } from './chatReply'

defineProps<{ sources: Source[] }>()
</script>

<template>
  <span class="chat-source-marks" aria-hidden="true">
    <span v-for="source in sources.slice(0, 4)" :key="source.url" class="chat-source-mark">
      <UiIcon name="link" />
      <img v-if="source.icon" :src="source.icon" alt="" loading="lazy" referrerpolicy="no-referrer"
        @error="event => { (event.target as HTMLImageElement).hidden = true }" />
    </span>
  </span>
</template>
