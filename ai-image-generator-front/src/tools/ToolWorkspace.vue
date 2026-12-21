<script setup lang="ts">
import { ref } from 'vue'

import type { ApiRequest } from './api'
import CurtainTool from './CurtainTool.vue'
import ChatTool from './ChatTool.vue'
import curtainIcon from './icons/curtain.svg'
import chatIcon from './icons/chat.svg'

defineProps<{ request: ApiRequest; employeeId: string }>()
const tool = ref<'curtain' | 'chat'>()
</script>

<template>
  <main class="tool-main">
    <Transition name="tool-slide" mode="out-in">
      <div v-if="!tool" class="tool-grid workspace" aria-label="工具">
        <button type="button" @click="tool = 'curtain'">
          <img :src="curtainIcon" alt="" />窗帘试装台
        </button>
        <button type="button" @click="tool = 'chat'">
          <img :src="chatIcon" alt="" />AI 对话
        </button>
      </div>
      <CurtainTool v-else-if="tool === 'curtain'" :request="request" @back="tool = undefined" />
      <ChatTool v-else :request="request" :employee-id="employeeId" @back="tool = undefined" />
    </Transition>
  </main>
</template>
