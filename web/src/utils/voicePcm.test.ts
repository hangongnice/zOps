import { describe, expect, it } from 'vitest'
import { VOICE_SAMPLE_RATE, VoiceSegmenter, encodeVoiceWav } from './voicePcm'

const CHUNK = 2048
const WAV_LIMIT = 8 * 1024 * 1024

/** 生成一段确定性的「说话」信号：0.05 振幅的正弦，RMS 远高于 0.003。 */
function speech(length: number): Float32Array {
  const out = new Float32Array(length)
  for (let i = 0; i < length; i++) out[i] = 0.05 * Math.sin((2 * Math.PI * i) / 80)
  return out
}

function silence(length: number): Float32Array {
  return new Float32Array(length)
}

function ascii(view: DataView, at: number, length: number): string {
  let text = ''
  for (let i = 0; i < length; i++) text += String.fromCharCode(view.getUint8(at + i))
  return text
}

describe('WAV 编码', () => {
  it('写出标准 RIFF/WAVE 头，长度按实际样本计算', async () => {
    const blob = encodeVoiceWav([new Float32Array(3)], 8000)
    expect(blob.type).toBe('audio/wav')
    expect(blob.size).toBe(44 + 3 * 2)
    const view = new DataView(await blob.arrayBuffer())
    expect(ascii(view, 0, 4)).toBe('RIFF')
    expect(view.getUint32(4, true)).toBe(blob.size - 8)
    expect(ascii(view, 8, 4)).toBe('WAVE')
    expect(ascii(view, 12, 4)).toBe('fmt ')
    expect(view.getUint32(16, true)).toBe(16)
    expect(view.getUint16(20, true)).toBe(1) // PCM
    expect(view.getUint16(22, true)).toBe(1) // 单声道
    expect(view.getUint32(24, true)).toBe(8000) // 传入的实际采样率
    expect(view.getUint32(28, true)).toBe(8000 * 2)
    expect(view.getUint16(32, true)).toBe(2)
    expect(view.getUint16(34, true)).toBe(16)
    expect(ascii(view, 36, 4)).toBe('data')
    expect(view.getUint32(40, true)).toBe(6)
  })

  it('按顺序拼接多段，越界样本裁剪到 [-1, 1] 的整数边界', async () => {
    const parts = [
      new Float32Array([-1, 1, 0]),
      new Float32Array([0.5, -0.5]),
      new Float32Array([2, -2]),
    ]
    const blob = encodeVoiceWav(parts, VOICE_SAMPLE_RATE)
    expect(blob.size).toBe(44 + 7 * 2)
    const view = new DataView(await blob.arrayBuffer())
    expect(view.getUint32(40, true)).toBe(7 * 2)
    const pcm: number[] = []
    for (let i = 0; i < 7; i++) pcm.push(view.getInt16(44 + i * 2, true))
    expect(pcm).toEqual([-32768, 32767, 0, 16384, -16384, 32767, -32768])
  })

  it('多段之间保持先后顺序，不重排也不丢样本', async () => {
    const parts = [new Float32Array([-0.9, -0.8]), new Float32Array([0.4]), new Float32Array([0.7, 0.8])]
    const view = new DataView(await encodeVoiceWav(parts, VOICE_SAMPLE_RATE).arrayBuffer())
    const pcm = [0, 1, 2, 3, 4].map(i => view.getInt16(44 + i * 2, true))
    expect(pcm).toEqual([-29491, -26214, 13107, 22937, 26214])
  })

  it('采样率按传入值写入，默认语音采样率为 16000', async () => {
    expect(VOICE_SAMPLE_RATE).toBe(16000)
    for (const rate of [16000, 44100]) {
      const view = new DataView(await encodeVoiceWav([new Float32Array(2)], rate).arrayBuffer())
      expect(view.getUint32(24, true)).toBe(rate)
      expect(view.getUint32(28, true)).toBe(rate * 2)
    }
  })

  it('允许正好 8 MiB，超过则用中文错误明确拒绝', async () => {
    const maxSamples = (WAV_LIMIT - 44) / 2
    const exact = encodeVoiceWav([new Float32Array(maxSamples)], VOICE_SAMPLE_RATE)
    expect(exact.size).toBe(WAV_LIMIT)
    const view = new DataView(await exact.arrayBuffer())
    expect(view.getUint32(4, true)).toBe(WAV_LIMIT - 8)
    expect(view.getUint32(40, true)).toBe(WAV_LIMIT - 44)

    expect(() => encodeVoiceWav([new Float32Array(maxSamples + 1)], VOICE_SAMPLE_RATE))
      .toThrow('语音数据超过 8 MiB 上限')
  })
})

describe('PCM 分段', () => {
  it('连续说话每 3 秒输出一段，边界前后都不提前', () => {
    const source = speech(VOICE_SAMPLE_RATE * 3 + CHUNK)
    const seg = new VoiceSegmenter()
    for (let i = 0; i < 23; i++) {
      expect(seg.push(source.subarray(i * CHUNK, (i + 1) * CHUNK))).toBeNull()
    }
    const first = seg.push(source.subarray(23 * CHUNK, 24 * CHUNK))
    expect(first).not.toBeNull()
    expect(first!.length).toBe(3 * VOICE_SAMPLE_RATE)
    expect(first).toEqual(source.slice(0, 3 * VOICE_SAMPLE_RATE))
    // 已输出的采样不再保留，flush 只交尾部
    expect(seg.flush()).toEqual(source.slice(3 * VOICE_SAMPLE_RATE, 24 * CHUNK))
    expect(seg.flush()).toBeNull()
  })

  it('纯静音不产生结果，也不会把缓冲越积越长', () => {
    const seg = new VoiceSegmenter()
    for (let i = 0; i < 24; i++) expect(seg.push(silence(CHUNK))).toBeNull()
    expect(seg.flush()).toBeNull()
  })

  it('已有 0.8 秒以上音频时，连续 0.5 秒静音触发提前输出', () => {
    const oneSecond = speech(VOICE_SAMPLE_RATE)
    const seg = new VoiceSegmenter()
    for (let i = 0; i < 8; i++) {
      expect(seg.push(oneSecond.subarray(i * CHUNK, (i + 1) * CHUNK))).toBeNull()
    }
    for (let i = 0; i < 3; i++) expect(seg.push(silence(CHUNK))).toBeNull()
    const paused = seg.push(silence(CHUNK))
    expect(paused).not.toBeNull()
    expect(paused!.length).toBe(VOICE_SAMPLE_RATE + 4 * CHUNK)
    const expected = new Float32Array(VOICE_SAMPLE_RATE + 4 * CHUNK)
    expected.set(oneSecond, 0)
    expect(paused).toEqual(expected)
    expect(seg.flush()).toBeNull()
  })

  it('音频不足 0.8 秒时不按停顿提前输出', () => {
    const seg = new VoiceSegmenter()
    // 4 块静音已凑够 0.5 秒，但总时长还不到 0.8 秒
    for (let i = 0; i < 4; i++) expect(seg.push(silence(CHUNK))).toBeNull()
    expect(seg.push(silence(CHUNK))).toBeNull()
    expect(seg.push(silence(CHUNK))).toBeNull()
    // 第 7 块达到 0.8 秒，但整段都是静音，照样不输出
    expect(seg.push(silence(CHUNK))).toBeNull()
    expect(seg.flush()).toBeNull()
  })

  it('flush 交出不足 3 秒的尾段，之后变空', () => {
    const half = speech(VOICE_SAMPLE_RATE / 2)
    const seg = new VoiceSegmenter()
    expect(seg.push(half)).toBeNull()
    expect(seg.flush()).toEqual(half)
    expect(seg.flush()).toBeNull()
  })

  it('一次 push 最多返回一段，剩余采样留到下一次且不重叠', () => {
    const source = speech(VOICE_SAMPLE_RATE * 4)
    const seg = new VoiceSegmenter()
    const first = seg.push(source)
    expect(first).not.toBeNull()
    expect(first!.length).toBe(3 * VOICE_SAMPLE_RATE)
    const tail = seg.flush()
    expect(tail).not.toBeNull()
    expect(tail!.length).toBe(VOICE_SAMPLE_RATE)
    const joined = new Float32Array(source.length)
    joined.set(first!, 0)
    joined.set(tail!, first!.length)
    expect(joined).toEqual(source)
  })

  it('自定义采样率同样按 3 秒和 0.5 秒换算', () => {
    const seg = new VoiceSegmenter(8000)
    expect(seg.sampleRate).toBe(8000)
    const source = speech(8000 * 3 + 100)
    const first = seg.push(source)
    expect(first!.length).toBe(8000 * 3)
    expect(seg.flush()!.length).toBe(100)
  })
})
