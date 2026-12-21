export type Source = {
  url: string
  title: string
  startIndex: number
  endIndex: number
  icon?: string
  siteName?: string
  snippet?: string
}

export type ProcessStep = {
  kind: 'thinking' | 'search' | 'browse'
  state: string
  text: string
  sources: Source[]
}

export type Reply = {
  replyId: string
  status: string
  text: string
  sources: Source[]
  errorCode?: string
  revision: number
  thinking?: boolean
  reasoningReceived?: boolean
  reasoning?: string
  thinkingMillis?: number
  canContinue?: boolean
  process?: ProcessStep[]
  steps?: { type: string; name: string; query: string; url: string }[]
}

export function pendingReply(reply: Reply) {
  return reply.status === 'QUEUED' || reply.status === 'RUNNING'
}

export function replyProcess(reply: Reply): ProcessStep[] {
  if (reply.process) return reply.process
  const process: ProcessStep[] = []
  if (reply.reasoning) process.push({ kind: 'thinking', state: '', text: reply.reasoning, sources: [] })
  for (const step of reply.steps ?? []) {
    const kind = step.name === 'deepseek_read_url' ? 'browse' : 'search'
    process.push({
      kind, state: step.type === 'call_started' ? 'pending' : 'completed', text: step.query,
      sources: /^https?:\/\//i.test(step.url) ? [{ url: step.url, title: '', startIndex: 0, endIndex: 0 }] : [],
    })
  }
  return process
}
