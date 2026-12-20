export type Recording = { finish: () => File; cancel: () => void }

export async function recordWav(): Promise<Recording> {
  if (!navigator.mediaDevices?.getUserMedia) throw new Error('当前环境无法使用麦克风')
  let stream: MediaStream
  try {
    stream = await navigator.mediaDevices.getUserMedia({ audio: { channelCount: 1, echoCancellation: true } })
  } catch {
    throw new Error('无法使用麦克风，请检查权限')
  }
  let context: AudioContext | undefined
  try {
    const audio = new AudioContext()
    context = audio
    await audio.resume()
    const source = audio.createMediaStreamSource(stream)
    const processor = audio.createScriptProcessor(4096, 1, 1)
    const silent = audio.createGain()
    const chunks: Float32Array[] = []
    let frames = 0
    silent.gain.value = 0
    processor.onaudioprocess = (event) => {
      const data = event.inputBuffer.getChannelData(0)
      if (frames + data.length > 120 * audio.sampleRate) return
      chunks.push(data.slice())
      frames += data.length
    }
    source.connect(processor)
    processor.connect(silent)
    silent.connect(audio.destination)
    const cancel = () => {
      processor.onaudioprocess = null
      processor.disconnect()
      source.disconnect()
      stream.getTracks().forEach(track => track.stop())
      void audio.close()
    }
    return {
      cancel,
      finish: () => {
        cancel()
        if (!frames) throw new Error('没有录到声音')
        return wavFile(chunks, frames, audio.sampleRate)
      },
    }
  } catch {
    stream.getTracks().forEach(track => track.stop())
    if (context) void context.close()
    throw new Error('录音初始化失败')
  }
}

function wavFile(chunks: Float32Array[], frames: number, sampleRate: number) {
  const source = new Float32Array(frames)
  let offset = 0
  for (const chunk of chunks) {
    source.set(chunk, offset)
    offset += chunk.length
  }
  const targetRate = 16_000
  const ratio = sampleRate / targetRate
  const count = Math.floor(source.length / ratio)
  const view = new DataView(new ArrayBuffer(44 + count * 2))
  const tag = (offset: number, value: string) => {
    for (let i = 0; i < value.length; i++) view.setUint8(offset + i, value.charCodeAt(i))
  }
  tag(0, 'RIFF')
  view.setUint32(4, 36 + count * 2, true)
  tag(8, 'WAVE')
  tag(12, 'fmt ')
  view.setUint32(16, 16, true)
  view.setUint16(20, 1, true)
  view.setUint16(22, 1, true)
  view.setUint32(24, targetRate, true)
  view.setUint32(28, targetRate * 2, true)
  view.setUint16(32, 2, true)
  view.setUint16(34, 16, true)
  tag(36, 'data')
  view.setUint32(40, count * 2, true)
  for (let frame = 0; frame < count; frame++) {
    const first = Math.floor(frame * ratio)
    const last = Math.max(first + 1, Math.floor((frame + 1) * ratio))
    let sum = 0
    for (let point = first; point < last; point++) sum += source[point] ?? 0
    const sample = Math.max(-1, Math.min(1, sum / (last - first)))
    view.setInt16(44 + frame * 2, sample * (sample < 0 ? 32768 : 32767), true)
  }
  return new File([view.buffer], 'recording.wav', { type: 'audio/wav' })
}
