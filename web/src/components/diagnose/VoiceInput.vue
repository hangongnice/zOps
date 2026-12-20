<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { transcribeSpeech } from '@/api/llm'
import { toUserMessage } from '@/api/http'
import { ElMessage } from '@/plugins/element-plus'
import workletUrl from '@/audio/voiceCapture.worklet.js?url&no-inline'
import { VOICE_SAMPLE_RATE, VoiceSegmenter, encodeVoiceWav } from '@/utils/voicePcm'
import ThinkingOrb from '@/components/leibox/thinking-orb/ThinkingOrb.vue'

const props = defineProps<{ enabled: boolean; settingsHref: string; loading?: boolean }>()
const opensSettings = computed(() => !props.enabled && !props.loading)
const emit = defineEmits<{ transcript: [text: string]; active: [value: boolean] }>()
const state = ref<'idle' | 'requesting' | 'recording' | 'processing'>('idle')
let stream: MediaStream | undefined
let context: AudioContext | undefined
let source: MediaStreamAudioSourceNode | undefined
let capture: AudioWorkletNode | undefined
let segmenter: VoiceSegmenter | undefined
// 粒子球逐帧读取普通对象，采样包不会触发整个输入区重新渲染。
const volume = { value: 0 }
let sampleRate = VOICE_SAMPLE_RATE
let pending: Float32Array[] = []
let receivedSamples = 0
let sending = false
let flushTimer: ReturnType<typeof setTimeout> | undefined
let timeout: ReturnType<typeof setTimeout> | undefined
let generation = 0
let upload: AbortController | undefined

function release() {
  volume.value = 0
  clearTimeout(timeout)
  clearTimeout(flushTimer)
  source?.disconnect()
  capture?.disconnect()
  if (capture) capture.port.onmessage = null
  capture?.port.close()
  source = undefined
  capture = undefined
  stream?.getTracks().forEach(track => track.stop())
  stream = undefined
  void context?.close().catch(() => {})
  context = undefined
}
function cancel() {
  generation++
  release()
  upload?.abort()
  upload = undefined
  pending = []
  segmenter = undefined
  sending = false
  state.value = 'idle'
  emit('active', false)
}
onBeforeUnmount(cancel)
watch(() => props.enabled, enabled => { if (!enabled) cancel() })

function complete() {
  if (state.value !== 'processing' || capture || sending || pending.length) return
  state.value = 'idle'
  emit('active', false)
}

// 单次只发一个请求。服务变慢时把尚未发送的PCM合成下一段，不并发、不重传旧音频。
async function drain(id: number) {
  if (sending || !pending.length || id !== generation) return
  const parts = pending
  pending = []
  sending = true
  const request = new AbortController()
  upload = request
  try {
    const res = await transcribeSpeech(encodeVoiceWav(parts, sampleRate), request.signal)
    if (id !== generation) return
    if (res.code === 422 && res.message?.includes('未识别到语音')) return
    if (res.code !== 0) throw new Error(res.message || '语音识别失败')
    const text = res.data.text?.trim()
    if (text) emit('transcript', text)
  } catch (error) {
    if (id !== generation) return
    cancel()
    ElMessage.error(toUserMessage(error, '语音识别失败，已保留识别出的文字'))
  } finally {
    if (id === generation) {
      sending = false
      if (upload === request) upload = undefined
      if (pending.length) void drain(id)
      else complete()
    }
  }
}

function enqueue(samples: Float32Array | null, id: number) {
  if (!samples?.length) return
  pending.push(samples)
  void drain(id)
}

function finishCapture(id: number) {
  if (id !== generation || !capture) return
  release()
  enqueue(segmenter?.flush() ?? null, id)
  segmenter = undefined
  complete()
}

async function begin() {
  if (state.value !== 'idle' || !props.enabled || props.loading) return
  if (!navigator.mediaDevices?.getUserMedia || typeof AudioContext === 'undefined' || typeof AudioWorkletNode === 'undefined') {
    ElMessage.warning('请使用支持 AudioWorklet 的浏览器，通过 HTTPS 或 localhost 打开页面')
    return
  }
  const id = ++generation
  state.value = 'requesting'
  emit('active', true)
  pending = []
  receivedSamples = 0
  try {
    const audio = new AudioContext({ sampleRate: VOICE_SAMPLE_RATE })
    context = audio
    // 在点击手势内恢复音频图，之后才等待设备权限和模块加载。
    await audio.resume()
    if (generation !== id) return
    const media = await navigator.mediaDevices.getUserMedia({ audio: { channelCount: 1 } })
    if (generation !== id) { media.getTracks().forEach(t => t.stop()); return }
    stream = media
    media.getTracks().forEach(track => track.addEventListener?.('ended', () => {
      if (id === generation && state.value === 'recording') {
        stop()
        ElMessage.warning('麦克风已断开，正在保留已识别的文字')
      }
    }, { once: true }))
    if (!audio.audioWorklet) throw new Error('当前浏览器不支持分段录音')
    await audio.audioWorklet.addModule(workletUrl)
    if (generation !== id) return
    sampleRate = audio.sampleRate
    segmenter = new VoiceSegmenter(sampleRate)
    const node = new AudioWorkletNode(audio, 'opsmind-voice-capture')
    capture = node
    source = audio.createMediaStreamSource(media)
    node.onprocessorerror = () => {
      if (id !== generation) return
      cancel()
      ElMessage.error('录音中断，请检查麦克风')
    }
    node.port.onmessage = (event: MessageEvent<{ type: string; samples?: Float32Array }>) => {
      if (id !== generation) return
      if (event.data.type === 'flushed') { finishCapture(id); return }
      if (event.data.type === 'samples' && event.data.samples && segmenter) {
        const frames = event.data.samples.subarray(0, Math.max(0, sampleRate * 120 - receivedSamples))
        receivedSamples += frames.length
        enqueue(segmenter.push(frames), id)
        if (segmenter) volume.value = segmenter.level
        if (receivedSamples >= sampleRate * 120) stop()
      }
    }
    source.connect(node)
    node.connect(audio.destination)
    state.value = 'recording'
    timeout = setTimeout(stop, 120000)
  } catch (e) {
    if (id !== generation) return
    cancel()
    ElMessage.error(e instanceof DOMException && e.name === 'NotAllowedError'
      ? '麦克风权限未开启，请在浏览器中允许录音' : '无法使用麦克风，请检查录音设备')
  }
}
function stop() {
  if (state.value !== 'recording' || !capture) return
  state.value = 'processing'
  clearTimeout(timeout)
  // 先让音频线程送完不足2048采样的尾部，再断开设备。
  source?.disconnect()
  const id = generation
  capture.port.postMessage({ type: 'flush' })
  flushTimer = setTimeout(() => {
    if (id !== generation || !capture) return
    cancel()
    ElMessage.error('录音收尾失败，已保留识别出的文字，请重试')
  }, 2000)
}
</script>
<template>
  <div class="voice-control">
    <component :is="opensSettings ? 'a' : 'button'" v-if="state === 'idle'" class="mic"
      :href="opensSettings ? settingsHref : undefined" :target="opensSettings ? '_blank' : undefined"
      :rel="opensSettings ? 'noopener' : undefined" :type="opensSettings ? undefined : 'button'" :disabled="loading || undefined"
      :title="opensSettings ? '语音输入未开启，点击打开语音设置（新标签页）' : '语音输入'"
      :aria-label="opensSettings ? '设置语音输入（新标签页）' : '开始语音输入'" @click="enabled && begin()">
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" aria-hidden="true"><rect x="9" y="2" width="6" height="13" rx="3"/><path d="M5 11a7 7 0 0 0 14 0M12 18v4m-3 0h6"/></svg>
    </component>
    <template v-else>
      <ThinkingOrb v-if="state === 'recording'" state="listening" :size="24" :level="volume" />
      <button v-if="state === 'recording'" type="button" class="stop-voice" @click="stop">结束录音</button>
      <span v-else role="status">{{ state === 'requesting' ? '等待麦克风' : '正在补齐文字' }}</span>
      <button type="button" title="取消语音输入" aria-label="取消语音输入" @click="cancel">×</button>
    </template>
  </div>
</template>
<style scoped>
.voice-control { display: inline-flex; align-items: center; color: var(--text-muted); font-size: var(--fs-xs); gap: 3px; }
.voice-control button, .mic {
  display: inline-flex; align-items: center; justify-content: center; min-width: 34px; height: 34px;
  padding: 0 7px; border: 0; border-radius: 999px; background: transparent; color: var(--text-muted);
  font: inherit; cursor: pointer;
}
.voice-control :is(button, a):hover { background: var(--bg-hover); color: var(--accent); }
.voice-control :focus-visible { outline: 2px solid var(--accent); }
.voice-control .stop-voice { gap: 6px; color: var(--danger); background: var(--danger-soft); white-space: nowrap; }
.stop-voice::before { content: ''; width: 8px; height: 8px; border-radius: 2px; background: currentColor; }
</style>
