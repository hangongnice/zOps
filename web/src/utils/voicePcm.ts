/**
 * 语音 PCM 工具：把连续的麦克风采样切成有界小段，再编码成 WAV。
 *
 * 使用链路：voiceCapture.worklet.js 每 2048 个采样推送一次 →
 * VoiceSegmenter 按「最长 3 秒 / 停顿 0.5 秒」落段 → encodeVoiceWav 编码上传。
 * 这里只做纯计算，不申请麦克风、不发请求，也不做二次整体识别。
 */

/** 语音转写统一使用的采样率。 */
export const VOICE_SAMPLE_RATE = 16000

/** 判定「有声音」的 RMS 阈值：保守取值，让静音与远场底噪都落在它下面。 */
const VOICE_RMS_THRESHOLD = 0.003
/** 单段最长时长（秒）：连续说话也按这个长度切开，保证任何一段都有界。 */
const VOICE_SEGMENT_SECONDS = 3
/** 停顿多少秒算一句话说完，可以提前落段。 */
const VOICE_PAUSE_SECONDS = 0.5
/** 至少积累多少音频才允许按停顿提前落段，避免把零星杂音当成一句话。 */
const VOICE_MIN_SECONDS = 0.8
/** WAV 大小上限 8 MiB：超过就明确拒绝，避免把超长录音塞给后端。 */
const VOICE_WAV_LIMIT = 8 * 1024 * 1024

interface PcmChunk {
  data: Float32Array
  /** 这一块里是否有超过阈值的样本；整段静音时直接丢弃，不浪费一次转写。 */
  loud: boolean
}

/** 计算均方根，用来判断一块采样是说话还是静音。 */
function rms(samples: Float32Array): number {
  if (samples.length === 0) return 0
  let sum = 0
  for (let i = 0; i < samples.length; i++) sum += samples[i]! * samples[i]!
  return Math.sqrt(sum / samples.length)
}

/**
 * 把连续的单声道 PCM 切成句子级小段。
 *
 * 规则：
 * - 一直说话：每攒满 3 秒落一段；
 * - 说到一半停住：末尾连续静音达到 0.5 秒、且已积累 0.8 秒以上，就提前落段；
 * - 整段都是静音：丢弃，不产生结果；
 * - 每次 push 最多返回一段，剩余采样留到下一次，绝不复用已输出的音频。
 */
export class VoiceSegmenter {
  readonly sampleRate: number
  /** 最近一块的归一化音量，仅用于本地录音反馈。 */
  level = 0
  private readonly maxSamples: number
  private readonly pauseSamples: number
  private readonly minSamples: number
  private chunks: PcmChunk[] = []
  private total = 0
  /** 缓冲区末尾连续静音的采样数，用来识别说话停顿。 */
  private silenceRun = 0

  constructor(sampleRate: number = VOICE_SAMPLE_RATE) {
    this.sampleRate = Number.isFinite(sampleRate) && sampleRate > 0 ? Math.round(sampleRate) : VOICE_SAMPLE_RATE
    this.maxSamples = Math.max(1, Math.round(this.sampleRate * VOICE_SEGMENT_SECONDS))
    this.pauseSamples = Math.max(1, Math.round(this.sampleRate * VOICE_PAUSE_SECONDS))
    this.minSamples = Math.max(1, Math.round(this.sampleRate * VOICE_MIN_SECONDS))
  }

  /** 送入一块 PCM。返回落定的一段，没有就返回 null。 */
  push(samples: Float32Array): Float32Array | null {
    if (samples.length === 0) return null
    const amplitude = rms(samples)
    const loud = amplitude >= VOICE_RMS_THRESHOLD
    this.level = loud ? Math.min(1, Math.sqrt(amplitude / 0.12)) : 0
    this.silenceRun = loud ? 0 : this.silenceRun + samples.length
    this.chunks.push({ data: Float32Array.from(samples), loud })
    this.total += samples.length
    // 一次推送最多落一段：先保证段长有界，再看能否按停顿提前收尾。
    if (this.total >= this.maxSamples) return this.emit(this.maxSamples)
    if (this.silenceRun >= this.pauseSamples && this.total >= this.minSamples) return this.emit(this.total)
    return null
  }

  /** 录音结束：把缓冲里剩下的尾部采样一次性交出去。没有内容或全是静音时返回 null。 */
  flush(): Float32Array | null {
    if (this.total === 0) return null
    return this.emit(this.total)
  }

  /** 从缓冲区头部取走 take 个采样，返回这一段（纯静音则丢弃并返回 null）。 */
  private emit(take: number): Float32Array | null {
    const wanted = Math.min(take, this.total)
    const out = new Float32Array(wanted)
    let filled = 0
    let loud = false
    while (filled < wanted) {
      const chunk = this.chunks[0]!
      const use = Math.min(wanted - filled, chunk.data.length)
      const head = chunk.data.subarray(0, use)
      out.set(head, filled)
      filled += use
      if (use === chunk.data.length) {
        this.chunks.shift()
        loud = loud || chunk.loud
      } else {
        // 只取走一部分：剩余部分留在队首，并重新判定它自己是否有声音。
        const rest = chunk.data.subarray(use)
        this.chunks[0] = { data: rest, loud: rms(rest) >= VOICE_RMS_THRESHOLD }
        loud = loud || rms(head) >= VOICE_RMS_THRESHOLD
      }
    }
    this.total -= wanted
    this.silenceRun = Math.min(this.silenceRun, this.total)
    // 纯静音没有转写价值，直接丢掉，同时避免静音越积越长。
    return loud ? out : null
  }
}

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
