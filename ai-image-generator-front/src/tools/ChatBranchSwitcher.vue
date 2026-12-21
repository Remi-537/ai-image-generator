<script setup lang="ts">
import { computed } from 'vue'

import UiIcon from '../UiIcon.vue'

const props = defineProps<{ ids: string[]; active: string; label: string; disabled: boolean }>()
const emit = defineEmits<{ select: [id: string] }>()
const position = computed(() => props.ids.indexOf(props.active))
</script>

<template>
  <div v-if="ids.length > 1 && position >= 0" class="chat-branch-switcher" role="group" :aria-label="label">
    <button type="button" class="icon-button chat-branch-prev" :aria-label="'上一' + label" :title="'上一' + label"
      :disabled="disabled || position === 0" @click="emit('select', ids[position - 1]!)"><UiIcon name="chevron" /></button>
    <span>{{ position + 1 }}/{{ ids.length }}</span>
    <button type="button" class="icon-button" :aria-label="'下一' + label" :title="'下一' + label"
      :disabled="disabled || position === ids.length - 1" @click="emit('select', ids[position + 1]!)"><UiIcon name="chevron" /></button>
  </div>
</template>
