export type ChatImage = {
  jobId: string
  status: 'QUEUED' | 'REWRITING' | 'GENERATING' | 'SAVING' | 'COMPLETED' | 'FAILED'
  prompt: string
  rewrittenPrompt?: string
  assetIds: string[]
  baseJobId?: string
  ratio: string
  resolution: '1K' | '2K'
  error?: string
}

export type ChatMode = 'chat' | 'image'

export type ImageContext = {
  mode: ChatMode
  generating: boolean
}

export const imagePath = (id: string, variant: 'thumbnail' | 'preview' | 'original') =>
  '/api/chat/images/' + id + '/' + variant

export const imagePending = (image: ChatImage) => image.status !== 'COMPLETED' && image.status !== 'FAILED'

export function isSendEnter(event: KeyboardEvent) {
  if (event.shiftKey || event.isComposing || event.keyCode === 229) return false
  event.preventDefault()
  return !event.repeat
}
