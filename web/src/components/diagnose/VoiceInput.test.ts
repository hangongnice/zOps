import { afterEach, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import VoiceInput from './VoiceInput.vue'
import ThinkingOrb from '@/components/leibox/thinking-orb/ThinkingOrb.vue'

const api = vi.hoisted(() => ({ transcribe: vi.fn(), error: vi.fn(), warning: vi.fn() }))
vi.mock('@/api/llm', () => ({ transcribeSpeech: api.transcribe }))
vi.mock('@/plugins/element-plus', () => ({ ElMessage: { error: api.error, warning: api.warning } }))
const mounted: ReturnType<typeof mount>[] = []
afterEach(() => {
  mounted.splice(0).forEach(v => v.unmount())
  vi.unstubAllGlobals(); vi.restoreAllMocks(); vi.useRealTimers()
  api.transcribe.mockReset(); api.error.mockReset(); api.warning.mockReset()
})
function deferred<T>() { let resolve!: (value: T) => void; const promise = new Promise<T>(r => { resolve = r }); return { promise, resolve } }
function setupAudio() {
  const track = { stop: vi.fn(), addEventListener: vi.fn() }
  const media = { getTracks: () => [track] }
  const getUserMedia = vi.fn().mockResolvedValue(media)
  vi.stubGlobal('navigator', { mediaDevices: { getUserMedia } })
  const source = { connect: vi.fn(), disconnect: vi.fn() }
  const close = vi.fn().mockResolvedValue(undefined)
  const addModule = vi.fn().mockResolvedValue(undefined)
  const nodes: Node[] = []
  class Node {
    onprocessorerror?: () => void
    tail: Float32Array | null = null
    port = {
      onmessage: null as ((e: { data: { type: string; samples?: Float32Array } }) => void) | null,
      close: vi.fn(),
      postMessage: vi.fn(() => queueMicrotask(() => {
        if (this.tail) this.port.onmessage?.({ data: { type: 'samples', samples: this.tail } })
        this.port.onmessage?.({ data: { type: 'flushed' } })
      })),
    }
    connect = vi.fn()
    disconnect = vi.fn()
    constructor() { nodes.push(this) }
  }
  vi.stubGlobal('AudioWorkletNode', Node)
  vi.stubGlobal('AudioContext', class {
    sampleRate = 16000
    destination = {}
    audioWorklet = { addModule }
    resume = vi.fn().mockResolvedValue(undefined)
    close = close
    createMediaStreamSource() { return source }
  })
  const feed = (length: number, value = .1) => {
    for (let offset = 0; offset < length; offset += 2048) nodes.at(-1)!.port.onmessage?.({
      data: { type: 'samples', samples: new Float32Array(Math.min(2048, length - offset)).fill(value) },
    })
  }
  return { track, media, getUserMedia, nodes, feed, close, addModule }
}
function page() {
  const view = mount(VoiceInput, { props: { enabled: true, settingsHref: '/model-settings?tab=voice' } })
  mounted.push(view); return view
}
async function start(view: ReturnType<typeof page>) {
  await view.get('[aria-label="开始语音输入"]').trigger('click'); await flushPromises()
}
it('录音反馈读取实际采样，静音与取消时归零且不重复申请麦克风', async () => {
  const audio = setupAudio()
  const view = page()
  await start(view)
  const level = view.getComponent(ThinkingOrb).props('level')!
  audio.feed(2048, 0)
  expect(level.value).toBe(0)
  audio.feed(2048, .04)
  expect(level.value).toBeGreaterThan(0)
  audio.feed(2048, 1)
  expect(level.value).toBe(1)
  await view.get('[aria-label="取消语音输入"]').trigger('click')
  expect(level.value).toBe(0)
  expect(view.findComponent(ThinkingOrb).exists()).toBe(false)
  expect(audio.getUserMedia).toHaveBeenCalledOnce()
})
it('录音尚未结束就持续回填文字，上传真实单声道16位PCM WAV', async () => {
  const audio = setupAudio(); api.transcribe.mockResolvedValue({ code: 0, data: { text: '检查磁盘' } })
  const view = page(); await start(view); audio.feed(48000); await flushPromises()
  expect(view.emitted('transcript')).toEqual([['检查磁盘']])
  expect(view.find('.stop-voice').exists()).toBe(true)
  expect(audio.track.stop).not.toHaveBeenCalled()
  const blob = api.transcribe.mock.calls[0]![0] as Blob
  const bytes = await blob.arrayBuffer(); const header = new DataView(bytes)
  expect(blob.type).toBe('audio/wav'); expect(new TextDecoder().decode(bytes.slice(0,4))).toBe('RIFF')
  expect([header.getUint16(22,true),header.getUint32(24,true),header.getUint16(34,true)]).toEqual([1,16000,16])
  expect(bytes.byteLength).toBe(44 + 48000 * 2)
})
it('结束录音先接收worklet的不足整块尾段，再释放设备和落定文字', async () => {
  const audio = setupAudio(); api.transcribe.mockResolvedValue({ code: 0, data: { text: '尾部内容' } })
  const view = page(); await start(view); audio.feed(3200); audio.nodes[0]!.tail = new Float32Array(512).fill(.2)
  await view.get('.stop-voice').trigger('click'); await flushPromises()
  expect((api.transcribe.mock.calls[0]![0] as Blob).size).toBe(44 + 3712 * 2)
  expect(audio.track.stop).toHaveBeenCalledOnce(); expect(audio.close).toHaveBeenCalledOnce()
  expect(view.emitted('transcript')).toEqual([['尾部内容']])
  expect(view.emitted('active')).toEqual([[true],[false]])
  expect(view.find('.mic').exists()).toBe(true)
})
it('识别变慢时合并尚未发送的PCM，不并发、不重复发送旧音频', async () => {
  const audio = setupAudio(); const first = deferred<unknown>()
  api.transcribe.mockReturnValueOnce(first.promise).mockResolvedValue({ code: 0, data: { text: '后两段' } })
  const view = page(); await start(view); audio.feed(48000 * 3); await flushPromises()
  expect(api.transcribe).toHaveBeenCalledOnce()
  first.resolve({ code: 0, data: { text: '第一段' } }); await flushPromises()
  expect(api.transcribe).toHaveBeenCalledTimes(2)
  expect((api.transcribe.mock.calls[1]![0] as Blob).size).toBe(44 + 96000 * 2)
  expect(view.emitted('transcript')).toEqual([['第一段'],['后两段']])
})
it('取消时丢弃未识别音频并中止请求，晚到的结果不能回填', async () => {
  const audio = setupAudio(); const reply = deferred<unknown>(); api.transcribe.mockReturnValue(reply.promise)
  const view = page(); await start(view); audio.feed(48000); await flushPromises()
  const signal = api.transcribe.mock.calls[0]![1] as AbortSignal
  await view.get('[aria-label="取消语音输入"]').trigger('click'); reply.resolve({ code: 0, data: { text: '过期文字' } }); await flushPromises()
  expect(signal.aborted).toBe(true); expect(audio.track.stop).toHaveBeenCalledOnce()
  expect(view.emitted('transcript')).toBeUndefined(); expect(api.error).not.toHaveBeenCalled()
})
it('麦克风权限还未返回时取消，晚到的设备也立即释放', async () => {
  const audio = setupAudio(); const granted = deferred<unknown>(); audio.getUserMedia.mockReturnValue(granted.promise)
  const view = page(); await start(view)
  await view.get('[aria-label="取消语音输入"]').trigger('click')
  granted.resolve(audio.media); await flushPromises()
  expect(audio.track.stop).toHaveBeenCalledOnce(); expect(audio.nodes).toHaveLength(0)
  expect(api.transcribe).not.toHaveBeenCalled()
})
it('纯静音不请求识别，结束后恢复空闲', async () => {
  const audio = setupAudio(); const view = page(); await start(view); audio.feed(48000, 0)
  await view.get('.stop-voice').trigger('click'); await flushPromises()
  expect(api.transcribe).not.toHaveBeenCalled(); expect(view.find('.mic').exists()).toBe(true)
})
it('后续分段失败保留已回填文字，停止设备并具体报错', async () => {
  const audio = setupAudio(); api.transcribe.mockResolvedValueOnce({ code: 0, data: { text: '已识别内容' } })
    .mockResolvedValueOnce({ code: 502, message: 'DeepSeek 账户余额不足' })
  const view = page(); await start(view); audio.feed(48000); await flushPromises(); audio.feed(48000); await flushPromises()
  expect(view.emitted('transcript')).toEqual([['已识别内容']]); expect(audio.track.stop).toHaveBeenCalledOnce()
  expect(api.error).toHaveBeenCalledWith('DeepSeek 账户余额不足')
})
it('关闭语音开关会取消当前录音', async () => {
  const audio = setupAudio(); const view = page(); await start(view); await view.setProps({ enabled: false })
  expect(audio.track.stop).toHaveBeenCalledOnce(); expect(view.find('a.mic').exists()).toBe(true)
})
it('麦克风断开会结束采集并补齐尾段，不留在录音状态', async () => {
  const audio = setupAudio(); api.transcribe.mockResolvedValue({ code: 0, data: { text: '已经录入的内容' } })
  const view = page(); await start(view); audio.feed(3200)
  const ended = audio.track.addEventListener.mock.calls.find(call => call[0] === 'ended')![1] as () => void
  ended(); await flushPromises()
  expect(view.emitted('transcript')).toEqual([['已经录入的内容']])
  expect(audio.track.stop).toHaveBeenCalledOnce()
  expect(view.find('.mic').exists()).toBe(true)
  expect(api.warning).toHaveBeenCalledWith('麦克风已断开，正在保留已识别的文字')
})
