// Reuse the web client's mono WAV format and upload limit.
const VOICE_WAV_LIMIT = 8 * 1024 * 1024
function writeAscii(view: DataView, at: number, text: string): void {
  for (let i = 0; i < text.length; i++) view.setUint8(at + i, text.charCodeAt(i))
}

/**
 * 把若干段单声道 PCM 按顺序编码成单个 16 位 WAV。
 *
 * 只接受 Float32 PCM 片段，不接受 WebM/Opus 之类的压缩容器；
 * 超过 8 MiB 直接抛中文错误，不悄悄截断。采样率按传入值写入文件头。
 */
export function encodeVoiceWav(parts: readonly Float32Array[], sampleRate: number): Blob {
  if (!Number.isFinite(sampleRate) || sampleRate <= 0) throw new Error('采样率必须为正数')
  const rate = Math.round(sampleRate)
  let samples = 0
  for (const part of parts) samples += part.length
  const dataBytes = samples * 2
  const totalBytes = 44 + dataBytes
  if (totalBytes > VOICE_WAV_LIMIT) {
    throw new Error('语音数据超过 8 MiB 上限，请缩短录音后重试')
  }

  const buffer = new ArrayBuffer(totalBytes)
  const view = new DataView(buffer)
  writeAscii(view, 0, 'RIFF')
  view.setUint32(4, totalBytes - 8, true)
  writeAscii(view, 8, 'WAVE')
  writeAscii(view, 12, 'fmt ')
  view.setUint32(16, 16, true)
  view.setUint16(20, 1, true) // PCM
  view.setUint16(22, 1, true) // 单声道
  view.setUint32(24, rate, true)
  view.setUint32(28, rate * 2, true) // 每秒字节数
  view.setUint16(32, 2, true) // 每个采样帧的字节数
  view.setUint16(34, 16, true) // 位深
  writeAscii(view, 36, 'data')
  view.setUint32(40, dataBytes, true)

  let offset = 44
  for (const part of parts) {
    for (let i = 0; i < part.length; i++) {
      const raw = part[i]!
      // 越界样本裁剪到 [-1, 1]：-1 落到 -32768，+1 落到 32767。
      const value = Number.isFinite(raw) ? Math.max(-1, Math.min(1, raw)) : 0
      const pcm = value <= -1 ? -32768 : value >= 1 ? 32767 : Math.round(value < 0 ? value * 32768 : value * 32767)
      view.setInt16(offset, pcm, true)
      offset += 2
    }
  }
  return new Blob([buffer], { type: 'audio/wav' })
}
